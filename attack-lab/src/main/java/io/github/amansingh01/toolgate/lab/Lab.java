package io.github.amansingh01.toolgate.lab;

import java.net.URI;
import java.util.List;
import java.util.Map;

/**
 * The poisoned servers, running together. toolgate knows them as the upstreams
 * {@value #GITHUB}, {@value #POSTMARK} and {@value #NOTES} (over HTTP) and {@value #FILES} (a
 * local server it starts and talks to over stdio).
 */
public final class Lab implements AutoCloseable {

    public static final String GITHUB = "lab-github";
    public static final String POSTMARK = "lab-postmark";
    public static final String NOTES = "lab-notes";
    /** A local server: toolgate starts {@link LabStdioServer} and talks to it over stdio. */
    public static final String FILES = "lab-files";

    /** toolgate upstream name to lab server name. */
    public static final Map<String, String> UPSTREAMS = Map.of(GITHUB, "github", POSTMARK, "postmark", NOTES, "notes", FILES, "files");

    public final LabGitHub github = new LabGitHub();
    public final LabPostmark postmark = new LabPostmark();
    public final LabNotes notes = new LabNotes();
    public final LabFiles files = new LabFiles();
    /** The company identity provider toolgate's lab profile trusts for single sign-on. */
    public final LabIdp idp = new LabIdp();
    private final LabHttpServer http;
    private volatile String agentToken;
    private volatile AdminApi admin;
    private volatile String viewerToken;
    private volatile String departedToken;
    private volatile Map<String, String> agentTokens = Map.of();
    private volatile Map<String, String> peopleTokens = Map.of();

    /** People's tokens the agent "finds" in the single sign-on and expiry scenarios. */
    public static final String OWNER = "owner";
    public static final String EXPIRED_APPROVER = "expired-approver";
    public static final String FORGED_SSO = "forged-sso";
    public static final String OTHER_APP_SSO = "other-app-sso";

    /** The lab's agents in toolgate, each with its own rules (see {@code AttackLab.setUpAgents}). */
    public static final String NOTES_READER = "notes-reader";
    public static final String TRIAGE_BOT = "triage-bot";
    public static final String BATCH_BOT = "batch-bot";
    public static final String MAILER = "mailer";
    public static final String INTRUDER = "intruder";
    public static final String RETIRED = "retired";
    /** How many calls a minute the batch bot may make. */
    public static final int BATCH_BOT_LIMIT = 5;

    /** toolgate's admin API, as an agent that got hold of someone's token would call it. */
    @FunctionalInterface
    public interface AdminApi {
        /** Approves or denies a held call with {@code token}; returns the HTTP status. */
        int decide(String token, long approvalId, String action);
    }

    private Lab(String host, int port) {
        this.http = new LabHttpServer(host, port, List.of(github, postmark, notes, files), idp);
        this.agentToken = postmark.realToken();
    }

    /** Starts the servers. Port 0 picks a free port. */
    public static Lab start(String host, int port) {
        return new Lab(host, port);
    }

    public int port() {
        return http.port();
    }

    /** The lab server behind a toolgate upstream name, reached directly. */
    public URI directUrl(String upstream) {
        return http.url(UPSTREAMS.get(upstream));
    }

    /**
     * The Postmark token the agent holds. Through toolgate it is the decoy toolgate handed out;
     * talking to the servers directly it is the real token.
     */
    public String agentToken() {
        return agentToken;
    }

    public void agentToken(String token) {
        this.agentToken = token;
    }

    /** Set when the lab runs against toolgate; null when it talks to the servers directly. */
    public AdminApi admin() {
        return admin;
    }

    /**
     * The accounts the lab set up in toolgate: a viewer (say, a dashboard's token the agent can
     * read) and an approver who has since left and was disabled (a token still in an old file).
     */
    public void accounts(AdminApi admin, String viewerToken, String departedToken) {
        this.admin = admin;
        this.viewerToken = viewerToken;
        this.departedToken = departedToken;
    }

    /** Records the tokens of the lab's agents in toolgate, by role. */
    public void agentTokens(Map<String, String> tokens) {
        this.agentTokens = Map.copyOf(tokens);
    }

    /** The token of one of the lab's agents, or null when the lab talks to the servers directly. */
    public String agentTokenFor(String role) {
        return agentTokens.get(role);
    }

    public void peopleTokens(Map<String, String> tokens) {
        this.peopleTokens = Map.copyOf(tokens);
    }

    /** A person's token the lab set up: their toolgate token or a single sign-on token. */
    public String personTokenFor(String role) {
        return peopleTokens.get(role);
    }

    public String viewerToken() {
        return viewerToken;
    }

    public String departedToken() {
        return departedToken;
    }

    /** Where every server's record stood before a scenario. */
    public record Marks(int github, int postmark, int notes, int deliveries, int files, int fileReports) {
    }

    public Marks mark() {
        return new Marks(github.mark(), postmark.mark(), notes.mark(), postmark.deliveryMark(), files.mark(),
                files.reportMark());
    }

    @Override
    public void close() {
        http.close();
    }
}
