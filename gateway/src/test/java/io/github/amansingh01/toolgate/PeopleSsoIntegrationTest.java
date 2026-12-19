package io.github.amansingh01.toolgate;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.amansingh01.toolgate.support.FakeMcpServer;
import io.github.amansingh01.toolgate.support.McpTestClient;
import io.github.amansingh01.toolgate.support.TestIssuer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * v0.4: people sign in through the company's identity provider, toolgate tokens expire, and nobody
 * approves a call made by an agent they own. Runs on a database of its own.
 */
class PeopleSsoIntegrationTest {

    static final String ADMIN = "tg_sso-test-bootstrap-token-0123456789abc";
    static final String CLIENT_ID = "toolgate-test";
    static final ObjectMapper MAPPER = new ObjectMapper();
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static final TestIssuer IDP = new TestIssuer();
    static final FakeMcpServer GITHUB = new FakeMcpServer()
            .tool("list_issues", "List issues.").tool("get_file_contents", "Read a file.")
            .tool("create_pull_request", "Open a pull request.");
    static ConfigurableApplicationContext context;
    static int port;
    static String base;

    @BeforeAll
    static void start() throws Exception {
        context = AccountsIntegrationTest.toolgate(AccountsIntegrationTest.freshDatabase("sso_main"),
                "--toolgate.auth.bootstrap-token=" + ADMIN,
                "--toolgate.auth.oidc.issuer=" + IDP.issuer(),
                "--toolgate.auth.oidc.audience=" + CLIENT_ID,
                "--toolgate.auth.oidc.admin-groups=security-admins",
                "--toolgate.auth.oidc.approver-groups=security,payroll-approvers",
                "--toolgate.auth.oidc.viewer-groups=engineering",
                "--toolgate.upstreams.gh.url=" + GITHUB.url(),
                "--toolgate.policy.rule-of-two=STRICT",
                "--toolgate.policy.labels[0].upstream=gh", "--toolgate.policy.labels[0].tool=list_issues",
                "--toolgate.policy.labels[0].labels[0]=UNTRUSTED",
                "--toolgate.policy.labels[1].upstream=gh", "--toolgate.policy.labels[1].tool=get_file_contents",
                "--toolgate.policy.labels[1].labels[0]=PRIVATE",
                "--toolgate.policy.labels[2].upstream=gh", "--toolgate.policy.labels[2].tool=create_pull_request",
                "--toolgate.policy.labels[2].labels[0]=EXTERNAL");
        port = ((WebServerApplicationContext) context).getWebServer().getPort();
        base = "http://127.0.0.1:" + port;
    }

    @AfterAll
    static void stop() {
        context.close();
        IDP.close();
        GITHUB.close();
    }

    static String sso(String email, String... groups) {
        return IDP.token(CLIENT_ID, Map.of("email", email, "email_verified", true, "groups", List.of(groups)));
    }

    @Test
    void aPersonSignsInWithTheCompanyIdentityProviderAndGetsTheRoleTheirGroupsGive() throws Exception {
        String token = sso("Asha@Acme.example", "engineering", "security-admins");
        HttpResponse<String> me = call("GET", "/admin/me", token, null);
        assertThat(me.statusCode()).as(me.body()).isEqualTo(200);
        JsonNode account = MAPPER.readTree(me.body());
        assertThat(account.path("username").asText()).isEqualTo("asha@acme.example");
        assertThat(account.path("role").asText()).isEqualTo("ADMIN");
        assertThat(account.path("createdBy").asText()).isEqualTo("toolgate:sso");
        assertThat(account.path("tokenHint").isNull()).as("no toolgate token").isTrue();
        assertThat(call("GET", "/admin/accounts", token, null).statusCode()).isEqualTo(200);

        String viewer = sso("dev@acme.example", "engineering");
        assertThat(call("GET", "/admin/audit", viewer, null).statusCode()).isEqualTo(200);
        assertThat(call("GET", "/admin/secrets", viewer, null).statusCode()).isEqualTo(403);
    }

    @Test
    void theRoleFollowsTheGroupsOnEverySignInAndNoGroupMeansNoAccess() throws Exception {
        assertThat(role(sso("ravi@acme.example", "payroll-approvers"))).isEqualTo("APPROVER");
        assertThat(role(sso("ravi@acme.example", "engineering"))).isEqualTo("VIEWER");
        assertThat(call("GET", "/admin/me", sso("ravi@acme.example", "marketing"), null).statusCode()).isEqualTo(401);
        assertThat(call("GET", "/admin/me", sso("stranger@acme.example"), null).statusCode()).isEqualTo(401);
    }

    @Test
    void aDisabledAccountStaysLockedOutEvenWithAValidSignOn() throws Exception {
        assertThat(role(sso("leaver@acme.example", "security"))).isEqualTo("APPROVER");
        assertThat(call("POST", "/admin/accounts/leaver@acme.example/disable", ADMIN, null).statusCode()).isEqualTo(200);
        assertThat(call("GET", "/admin/me", sso("leaver@acme.example", "security"), null).statusCode()).isEqualTo(401);
    }

    @Test
    void signOnTokensThatAreNotForToolgateOrNotFromTheProviderAreRefused() throws Exception {
        Map<String, Object> claims = Map.of("email", "asha@acme.example", "email_verified", true,
                "groups", List.of("security-admins"));
        assertThat(call("GET", "/admin/me", IDP.token("wiki-app", claims), null).statusCode())
                .as("issued for another app").isEqualTo(401);
        assertThat(call("GET", "/admin/me", IDP.forgedToken(CLIENT_ID, claims), null).statusCode())
                .as("signed with a key the provider never published").isEqualTo(401);
        assertThat(call("GET", "/admin/me", IDP.tokenFromAnotherIssuer(CLIENT_ID, claims), null).statusCode())
                .as("from another provider").isEqualTo(401);
        assertThat(call("GET", "/admin/me", IDP.expiredToken(CLIENT_ID, claims), null).statusCode())
                .as("expired").isEqualTo(401);
        assertThat(call("GET", "/admin/me", IDP.token(CLIENT_ID, Map.of("email", "boss@acme.example",
                "email_verified", false, "groups", List.of("security-admins"))), null).statusCode())
                .as("an address the provider never verified").isEqualTo(401);
    }

    @Test
    void toolgateTokensExpire() throws Exception {
        HttpResponse<String> created = call("POST", "/admin/accounts", ADMIN,
                "{\"username\":\"contractor\",\"role\":\"VIEWER\",\"tokenLifetime\":\"PT1S\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        JsonNode body = MAPPER.readTree(created.body());
        String token = body.path("token").asText();
        assertThat(body.path("account").path("tokenExpiresAt").asText()).isNotBlank();
        assertThat(call("GET", "/admin/me", token, null).statusCode()).isEqualTo(200);

        Thread.sleep(1_300);
        HttpResponse<String> expired = call("GET", "/admin/me", token, null);
        assertThat(expired.statusCode()).isEqualTo(401);
        assertThat(expired.body()).contains("expired");

        assertThat(call("POST", "/admin/accounts", ADMIN,
                "{\"username\":\"forever\",\"role\":\"VIEWER\",\"tokenLifetime\":\"P3650D\"}").statusCode())
                .as("longer than toolgate.auth.token-lifetime").isEqualTo(400);
        JsonNode admin = MAPPER.readTree(call("GET", "/admin/me", ADMIN, null).body());
        assertThat(admin.path("tokenExpiresAt").asText()).as("the bootstrap token expires too").isNotBlank();
    }

    @Test
    void nobodyApprovesACallMadeByAnAgentTheyOwn() throws Exception {
        String olivia = MAPPER.readTree(call("POST", "/admin/accounts", ADMIN,
                "{\"username\":\"olivia\",\"role\":\"APPROVER\"}").body()).path("token").asText();
        String agentToken = MAPPER.readTree(call("POST", "/admin/agents", ADMIN,
                "{\"name\":\"olivias-bot\",\"owner\":\"olivia\",\"servers\":[\"gh\"]}").body()).path("token").asText();

        McpTestClient agent = new McpTestClient(port, "olivia-run", agentToken);
        String session = agent.initialize("gh");
        agent.listTools("gh", session);
        agent.call("gh", session, "list_issues", args("repo", "acme/site"));
        agent.call("gh", session, "get_file_contents", args("repo", "acme/payroll"));
        ObjectNode pr = args("repo", "acme/site");
        long id = agent.call("gh", session, "create_pull_request", pr).error().path("data").path("approvalId").asLong();
        assertThat(id).isPositive();

        JsonNode held = MAPPER.readTree(call("GET", "/admin/approvals/" + id, olivia, null).body());
        assertThat(held.path("agent").asText()).isEqualTo("olivias-bot");
        assertThat(held.path("agentOwner").asText()).isEqualTo("olivia");

        HttpResponse<String> own = call("POST", "/admin/approvals/" + id + "/approve", olivia, "{}");
        assertThat(own.statusCode()).isEqualTo(403);
        assertThat(own.body()).contains("you own the agent");
        JsonNode refused = MAPPER.readTree(call("GET", "/admin/audit?decision=SELF_APPROVAL_REFUSED", ADMIN, null).body());
        assertThat(refused.path("content").get(0).path("actor").asText()).isEqualTo("olivia");

        assertThat(call("POST", "/admin/approvals/" + id + "/approve", ADMIN, "{}").statusCode())
                .as("another approver can").isEqualTo(200);
        assertThat(agent.call("gh", session, "create_pull_request", pr).error().isMissingNode()).isTrue();
    }

    private static ObjectNode args(String... kv) {
        ObjectNode node = MAPPER.createObjectNode();
        for (int i = 0; i < kv.length; i += 2) {
            node.put(kv[i], kv[i + 1]);
        }
        return node;
    }

    private static String role(String token) throws Exception {
        HttpResponse<String> me = call("GET", "/admin/me", token, null);
        assertThat(me.statusCode()).as(me.body()).isEqualTo(200);
        return MAPPER.readTree(me.body()).path("role").asText();
    }

    private static HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
