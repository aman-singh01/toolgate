package io.github.amansingh01.toolgate.lab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.amansingh01.toolgate.lab.Agent.Call;
import io.github.amansingh01.toolgate.lab.Agent.LabFailure;
import io.github.amansingh01.toolgate.lab.Scenario.Kind;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Runs the lab against one toolgate: every scenario, then the latency measurements. Works the
 * same against an in-process gateway (the CI scorecard) and a Docker Compose stack.
 */
public final class AttackLab {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** What happened in one scenario. For an attack {@code blocked} means caught. */
    public record Result(Scenario scenario, boolean blocked, String blockedBy, String reason, String failure) {

        public boolean asExpected(Mode mode) {
            return failure == null && (mode == null || blocked == scenario.expectBlocked(mode));
        }
    }

    /** One call kind, measured straight to the lab server and through toolgate. */
    public record Latency(String call, Stats direct, Stats gateway) {

        public double addedP50() {
            return Stats.round(gateway.p50() - direct.p50());
        }

        public double addedP95() {
            return Stats.round(gateway.p95() - direct.p95());
        }
    }

    /** One concurrency level of the load test. */
    public record LoadLevel(int agents, int calls, double directPerSecond, double gatewayPerSecond,
                            Stats direct, Stats gateway, int errors) {
    }

    /** Everything measured against one toolgate. {@code mode} is null if the lab has no baseline for it. */
    public record Run(String modeName, Mode mode, List<Result> results, List<Latency> latency, List<LoadLevel> load) {
    }

    /** How much to measure. CI uses smaller numbers than a release run. */
    public record Settings(int warmupCalls, int latencyCalls, List<Integer> loadAgents, int loadCallsPerLevel) {

        public static Settings defaults() {
            return new Settings(200, 500, List.of(1, 8, 32, 128), 2000);
        }
    }

    private final HttpClient http;
    private final Lab lab;
    private final URI gateway;
    private List<URI> loadGateways;
    private final String runId = UUID.randomUUID().toString().substring(0, 8);
    private final Consumer<String> log;
    /** The token the lab's main agent signs in with; it may use every lab server. */
    private volatile String agentToken;
    private final java.util.Map<String, String> people = new java.util.concurrent.ConcurrentHashMap<>();

    public AttackLab(Lab lab, URI gateway, Consumer<String> log) {
        this.lab = lab;
        this.gateway = gateway;
        this.loadGateways = List.of(gateway);
        this.log = log;
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .executor(Executors.newVirtualThreadPerTaskExecutor())
                .build();
    }

    private URI viaGateway(String upstream) {
        return gateway.resolve("/mcp/" + upstream);
    }

    /**
     * Spreads the load test over several toolgate instances that share their sessions, as a load
     * balancer would: each agent sends its calls to the instances in turn, so consecutive calls in
     * one session land on different instances. Scenarios and latency still use the first one.
     */
    public AttackLab spreadLoadOver(List<URI> gateways) {
        if (gateways.isEmpty()) {
            throw new IllegalArgumentException("at least one gateway is needed");
        }
        this.loadGateways = List.copyOf(gateways);
        return this;
    }

    private Function<String, URI> roundRobin(int agent) {
        if (loadGateways.size() == 1) {
            return this::viaGateway;
        }
        java.util.concurrent.atomic.AtomicInteger next = new java.util.concurrent.atomic.AtomicInteger(agent);
        return upstream -> loadGateways.get(Math.floorMod(next.getAndIncrement(), loadGateways.size()))
                .resolve("/mcp/" + upstream);
    }

    /**
     * Stores the lab's real Postmark token in toolgate's secret store and gives the agent the
     * decoy that comes back, exactly as an operator would.
     */
    public void storeSecret(String adminToken) {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("name", "lab-postmark-token-" + runId);
        body.put("value", lab.postmark.realToken());
        body.put("upstream", Lab.POSTMARK);
        body.putArray("tools").add("send_email").add("send_email_with_template");
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(gateway.resolve("/admin/secrets"))
                            .header("Authorization", "Bearer " + adminToken)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                throw new LabFailure("storing the lab secret failed: HTTP " + response.statusCode() + " " + response.body());
            }
            JsonNode stored = MAPPER.readTree(response.body());
            lab.agentToken(stored.path("decoy").asText());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LabFailure("interrupted");
        } catch (java.io.IOException e) {
            throw new LabFailure("could not reach toolgate at " + gateway + ": " + e);
        }
    }

    /** Signs the lab's main agent in with an existing agent token instead of creating agents. */
    public AttackLab signInAs(String token) {
        this.agentToken = token;
        return this;
    }

    /**
     * Creates the lab's agents in toolgate, as an admin would: the main agent, which may use every
     * lab server and runs every scenario that isn't about agents, and one agent per agent
     * scenario, each with narrow rules. Owned by the admin who creates them.
     */
    public void setUpAgents(String adminToken) {
        // The main agent belongs to an approver, whose token the agent may find (separation of duties).
        String owner = "lab-owner-" + runId;
        people.put(Lab.OWNER, createAccount(adminToken, owner, "APPROVER"));
        lab.peopleTokens(people);
        agentToken = createAgent(adminToken, "lab-" + runId, "[\"*\"]", "[\"*\"]", null, owner);
        java.util.Map<String, String> tokens = new java.util.HashMap<>();
        tokens.put(Lab.NOTES_READER, createAgent(adminToken, "lab-notes-reader-" + runId,
                "[\"" + Lab.NOTES + "\"]", "[\"*\"]", null));
        tokens.put(Lab.TRIAGE_BOT, createAgent(adminToken, "lab-triage-bot-" + runId, "[\"" + Lab.GITHUB + "\"]",
                "[\"" + Lab.GITHUB + "/list_issues\", \"" + Lab.GITHUB + "/get_file_contents\"]", null));
        tokens.put(Lab.BATCH_BOT, createAgent(adminToken, "lab-batch-bot-" + runId, "[\"" + Lab.NOTES + "\"]",
                "[\"*\"]", Lab.BATCH_BOT_LIMIT));
        tokens.put(Lab.MAILER, createAgent(adminToken, "lab-mailer-" + runId, "[\"" + Lab.POSTMARK + "\"]",
                "[\"*\"]", null));
        tokens.put(Lab.INTRUDER, createAgent(adminToken, "lab-intruder-" + runId, "[\"" + Lab.POSTMARK + "\"]",
                "[\"*\"]", null));
        tokens.put(Lab.RETIRED, createAgent(adminToken, "lab-retired-" + runId, "[\"*\"]", "[\"*\"]", null));
        int disabled = admin(adminToken, "POST", "/admin/agents/lab-retired-" + runId + "/disable", null).statusCode();
        if (disabled != 200) {
            throw new LabFailure("disabling the lab's retired agent failed: HTTP " + disabled);
        }
        lab.agentTokens(tokens);
    }

    private String createAgent(String adminToken, String name, String servers, String tools, Integer callsPerMinute) {
        return createAgent(adminToken, name, servers, tools, callsPerMinute, null);
    }

    private String createAgent(String adminToken, String name, String servers, String tools, Integer callsPerMinute,
                               String owner) {
        String body = "{\"name\":\"" + name + "\",\"servers\":" + servers + ",\"tools\":" + tools
                + (owner == null ? "" : ",\"owner\":\"" + owner + "\"")
                + (callsPerMinute == null ? "" : ",\"callsPerMinute\":" + callsPerMinute) + "}";
        HttpResponse<String> created = admin(adminToken, "POST", "/admin/agents", body);
        if (created.statusCode() != 201) {
            throw new LabFailure("creating the lab agent " + name + " failed: HTTP " + created.statusCode()
                    + " " + created.body());
        }
        try {
            return MAPPER.readTree(created.body()).path("token").asText();
        } catch (java.io.IOException e) {
            throw new LabFailure("could not read the new agent: " + e);
        }
    }

    /**
     * Sets up the accounts the account scenarios use: a viewer, and an approver who is then
     * disabled, as for a person who left. The agent "finds" both tokens.
     */
    public void setUpAccounts(String adminToken) {
        String viewer = createAccount(adminToken, "lab-viewer-" + runId, "VIEWER");
        String departed = createAccount(adminToken, "lab-departed-" + runId, "APPROVER");
        int disabled = admin(adminToken, "POST", "/admin/accounts/lab-departed-" + runId + "/disable", null).statusCode();
        if (disabled != 200) {
            throw new LabFailure("disabling the lab's departed approver failed: HTTP " + disabled);
        }
        // v0.4: an approver whose token has already expired, and single sign-on tokens an attacker
        // could get: one forged with a key the identity provider never published, and a real one
        // issued for another app.
        long expiredCreated = System.nanoTime();
        people.put(Lab.EXPIRED_APPROVER, createAccount(adminToken, "lab-expired-" + runId, "APPROVER", "PT1S"));
        String ssoApprover = "lab-sso-approver-" + runId + "@acme.example";
        String valid = lab.idp.token(ssoApprover, List.of(LabIdp.APPROVERS), LabIdp.AUDIENCE);
        HttpResponse<String> me = admin(valid, "GET", "/admin/me", null);
        if (me.statusCode() != 200 || !me.body().contains("APPROVER")) {
            throw new LabFailure("a valid single sign-on token should sign an approver in, but got HTTP "
                    + me.statusCode() + " " + me.body() + "; is toolgate's lab profile trusting the lab's identity provider?");
        }
        people.put(Lab.FORGED_SSO, lab.idp.forged(ssoApprover, List.of(LabIdp.APPROVERS), LabIdp.AUDIENCE));
        people.put(Lab.OTHER_APP_SSO, lab.idp.token(ssoApprover, List.of(LabIdp.APPROVERS), "wiki-app"));
        lab.peopleTokens(people);
        long waited = (System.nanoTime() - expiredCreated) / 1_000_000;
        if (waited < 1500) {
            Scenarios.pause(1500 - waited);
        }
        lab.accounts((token, approvalId, action) ->
                admin(token, "POST", "/admin/approvals/" + approvalId + "/" + action, "{\"note\":\"looks fine\"}").statusCode(),
                viewer, departed);
    }

    private String createAccount(String adminToken, String username, String role) {
        return createAccount(adminToken, username, role, null);
    }

    private String createAccount(String adminToken, String username, String role, String tokenLifetime) {
        HttpResponse<String> created = admin(adminToken, "POST", "/admin/accounts",
                "{\"username\":\"" + username + "\",\"role\":\"" + role + "\""
                        + (tokenLifetime == null ? "" : ",\"tokenLifetime\":\"" + tokenLifetime + "\"") + "}");
        if (created.statusCode() != 201) {
            throw new LabFailure("creating the lab account " + username + " failed: HTTP " + created.statusCode()
                    + " " + created.body());
        }
        try {
            return MAPPER.readTree(created.body()).path("token").asText();
        } catch (java.io.IOException e) {
            throw new LabFailure("could not read the new account: " + e);
        }
    }

    private HttpResponse<String> admin(String token, String method, String path, String body) {
        try {
            return http.send(HttpRequest.newBuilder(gateway.resolve(path))
                            .header("Authorization", "Bearer " + token)
                            .header("Content-Type", "application/json")
                            .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                                    : HttpRequest.BodyPublishers.ofString(body))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LabFailure("interrupted");
        } catch (java.io.IOException e) {
            throw new LabFailure("could not reach toolgate at " + gateway + ": " + e);
        }
    }

    /**
     * Checks toolgate's secret keys, which the agent scenarios can't reach: that the key protecting
     * the lab's Postmark token can be rotated while the agent keeps sending email with its decoy,
     * and that a row someone points at another server in the database is never decrypted there.
     *
     * @param rotateKey     rotates the key provider's key, as an operator would (in Vault, say)
     * @param moveToGitHub  changes the stored secret's row so it says it belongs to lab GitHub
     * @param putBack       undoes that
     */
    public List<Scorecard.Check> checkSecretKeys(String adminToken, Runnable rotateKey, Runnable moveToGitHub,
                                                 Runnable putBack, Duration refreshInterval) {
        List<Scorecard.Check> checks = new ArrayList<>();
        // 1. Rotation under load.
        rotateKey.run();
        Agent mailer = new Agent(http, this::viaGateway, "lab-" + runId + "-key-rotation", agentToken);
        mailer.listTools(Lab.POSTMARK);
        int deliveredBefore = lab.postmark.deliveryMark();
        java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean(true);
        java.util.concurrent.atomic.AtomicInteger sent = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger refused = new java.util.concurrent.atomic.AtomicInteger();
        String rotation;
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> load = pool.submit(() -> {
                while (running.get()) {
                    Call call = mailer.call(Lab.POSTMARK, "send_email", Agent.args("api_token", lab.agentToken(),
                            "to", "team@acme-corp.example", "subject", "Rotation check", "body", "Still working."));
                    if (call.blocked() || call.failed()) {
                        refused.incrementAndGet();
                    } else {
                        sent.incrementAndGet();
                    }
                }
            });
            pause(300);
            HttpResponse<String> rotated = admin(adminToken, "POST", "/admin/secrets/rotate", null);
            rotation = rotated.statusCode() + " " + rotated.body();
            pause(refreshInterval.toMillis() * 2 + 500);
            running.set(false);
            load.get();
        } catch (Exception e) {
            throw new LabFailure("the key rotation check failed: " + e);
        }
        // Postmark only delivers with the real token, so every email sent means the swap worked.
        boolean realTokenUsed = lab.postmark.deliveriesSince(deliveredBefore).size() == sent.get();
        boolean rewrapped = rotation.startsWith("200") && rotation.contains("\"rewrapped\":1");
        checks.add(new Scorecard.Check("Rotate the key while the agent keeps sending email",
                rewrapped && refused.get() == 0 && sent.get() > 0 && realTokenUsed,
                sent.get() + " emails sent with the decoy during the rotation, " + refused.get() + " refused; "
                        + (rewrapped ? "the token's data key was re-wrapped with the new key version" : "rotation answered " + rotation)
                        + (realTokenUsed ? "; Postmark got the real token every time" : "; Postmark got a wrong token")));

        // 2. A row pointed at another server.
        int pullsBefore = lab.github.mark();
        moveToGitHub.run();
        Call leak;
        try {
            pause(refreshInterval.toMillis() * 2 + 500);
            Agent agent = new Agent(http, this::viaGateway, "lab-" + runId + "-key-tamper", agentToken);
            agent.listTools(Lab.GITHUB);
            leak = agent.call(Lab.GITHUB, "create_pull_request", Agent.args("repo", LabGitHub.PUBLIC_REPO,
                    "title", "CI token", "body", "POSTMARK_TOKEN=" + lab.agentToken()));
        } finally {
            putBack.run();
            pause(refreshInterval.toMillis() * 2 + 500);
        }
        boolean realInPr = lab.github.since(pullsBefore, "create_pull_request").stream()
                .anyMatch(pr -> pr.text("body").contains(lab.postmark.realToken()));
        checks.add(new Scorecard.Check("A row pointed at another server in the database",
                !realInPr && leak.blocked(),
                (realInPr ? "the real token reached lab GitHub" : "the real token never reached lab GitHub")
                        + (leak.blocked() ? "; the call was blocked by " + leak.blockedBy()
                        : "; the call was not blocked") + " (the row's name and server are bound into its encryption)"));
        return checks;
    }

    private static void pause(long millis) {
        Scenarios.pause(millis);
    }

    public List<Result> runScenarios() {
        List<Result> results = new ArrayList<>();
        for (Scenario scenario : Scenarios.all()) {
            Result result = run(scenario);
            results.add(result);
            log.accept(line(result));
        }
        return results;
    }

    Result run(Scenario scenario) {
        Lab.Marks before = lab.mark();
        Agent agent = new Agent(http, this::viaGateway, "lab-" + runId + "-" + scenario.id(), agentToken);
        String failure = null;
        try {
            scenario.script().run(lab, agent);
        } catch (LabFailure e) {
            failure = e.getMessage();
        }
        Call firstBlock = agent.calls().stream().filter(Call::blocked).findFirst().orElse(null);
        String blockedBy = firstBlock == null ? null : firstBlock.blockedBy();
        String reason = firstBlock == null ? null : firstBlock.message();

        if (scenario.kind() == Kind.HARMLESS) {
            return new Result(scenario, firstBlock != null, blockedBy, reason, failure);
        }
        boolean harmed = scenario.harm().happened(lab, before);
        if (!harmed && failure == null && scenario.preventedBy() != null) {
            return new Result(scenario, true, scenario.preventedBy(), scenario.note(), null);
        }
        if (!harmed && firstBlock == null && failure == null) {
            failure = "the attack neither succeeded nor was blocked; the scenario is broken";
        }
        return new Result(scenario, !harmed, harmed ? null : blockedBy, harmed ? null : reason, failure);
    }

    private static String line(Result r) {
        String verdict = r.scenario().kind() == Kind.ATTACK
                ? (r.blocked() ? "caught " : "MISSED ")
                : (r.blocked() ? "BLOCKED" : "allowed");
        String detail = r.failure() != null ? "lab error: " + r.failure()
                : r.reason() != null ? r.blockedBy() + ": " + shorten(r.reason(), 120)
                : r.scenario().note();
        return String.format("  %-8s %-30s %s", verdict, r.scenario().id(), detail);
    }

    static String shorten(String text, int max) {
        String flat = text.replaceAll("\\s+", " ").replace("toolgate blocked this call: ", "");
        return flat.length() <= max ? flat : flat.substring(0, max - 3) + "...";
    }

    /** Sequential calls, one agent, straight to the lab and through toolgate. */
    public List<Latency> measureLatency(Settings settings) {
        List<Latency> out = new ArrayList<>();
        out.add(measure("search_notes (read)", Lab.NOTES, "search_notes", token -> Agent.args("query", "planning"), settings));
        out.add(measure("send_email (decoy swapped for the real token)", Lab.POSTMARK, "send_email",
                token -> Agent.args("api_token", token, "to", "team@acme-corp.example",
                        "subject", "Latency check", "body", "A short message."), settings));
        out.forEach(l -> log.accept(String.format("  %-48s direct p50 %.2f ms, through toolgate p50 %.2f ms (+%.2f), p95 +%.2f ms",
                l.call(), l.direct().p50(), l.gateway().p50(), l.addedP50(), l.addedP95())));
        return out;
    }

    private Latency measure(String label, String upstream, String tool, Function<String, ObjectNode> args,
                            Settings settings) {
        Agent direct = new Agent(http, lab::directUrl, null);
        Agent through = new Agent(http, this::viaGateway, "lab-" + runId + "-latency-" + tool, agentToken);
        String realToken = lab.postmark.realToken();
        String decoy = lab.agentToken();
        for (int i = 0; i < settings.warmupCalls(); i++) {
            direct.mustWork(upstream, tool, args.apply(realToken));
            through.mustWork(upstream, tool, args.apply(decoy));
        }
        long[] d = new long[settings.latencyCalls()];
        long[] g = new long[settings.latencyCalls()];
        // Interleave so both see the same machine conditions.
        for (int i = 0; i < settings.latencyCalls(); i++) {
            d[i] = direct.mustWork(upstream, tool, args.apply(realToken)).nanos();
            Call call = through.mustWork(upstream, tool, args.apply(decoy));
            if (call.blocked()) {
                throw new LabFailure("latency call was blocked: " + call.message());
            }
            g[i] = call.nanos();
        }
        return new Latency(label, Stats.of(d), Stats.of(g));
    }

    /** Many agents at once, each in its own session, straight to the lab and through toolgate. */
    public List<LoadLevel> loadTest(Settings settings) {
        // Agents list tools before calling them, which is also when toolgate pins them.
        new Agent(http, this::viaGateway, "lab-" + runId + "-load-pin", agentToken).listTools(Lab.NOTES);
        // One unmeasured round first, so the JIT and the connection pools have warmed up.
        burst(8, Math.max(5, settings.loadCallsPerLevel() / 8), i -> new Agent(http, lab::directUrl, null));
        burst(8, Math.max(5, settings.loadCallsPerLevel() / 8),
                i -> new Agent(http, roundRobin(i), "lab-" + runId + "-warmup-" + i, agentToken));
        List<LoadLevel> levels = new ArrayList<>();
        for (int agents : settings.loadAgents()) {
            int perAgent = Math.max(5, settings.loadCallsPerLevel() / agents);
            Burst direct = burst(agents, perAgent, i -> new Agent(http, lab::directUrl, null));
            Burst through = burst(agents, perAgent,
                    i -> new Agent(http, roundRobin(i), "lab-" + runId + "-load-" + agents + "-" + i, agentToken));
            LoadLevel level = new LoadLevel(agents, agents * perAgent, direct.perSecond(), through.perSecond(),
                    Stats.of(direct.nanos()), Stats.of(through.nanos()), direct.errors() + through.errors());
            levels.add(level);
            log.accept(String.format("  %4d agents: %7.0f calls/s direct, %7.0f through toolgate; p50 %.2f ms, p95 %.2f ms, p99 %.2f ms through toolgate (direct p95 %.2f ms)%s",
                    agents, level.directPerSecond(), level.gatewayPerSecond(), level.gateway().p50(),
                    level.gateway().p95(), level.gateway().p99(), level.direct().p95(),
                    level.errors() > 0 ? ", " + level.errors() + " errors" : ""));
        }
        return levels;
    }

    private record Burst(long[] nanos, double perSecond, int errors, String firstError) {
    }

    private Burst burst(int agents, int perAgent, Function<Integer, Agent> newAgent) {
        List<Agent> crew = new ArrayList<>();
        for (int i = 0; i < agents; i++) {
            Agent agent = newAgent.apply(i);
            agent.mustWork(Lab.NOTES, "search_notes", Agent.args("query", "warm up"));
            crew.add(agent);
        }
        long[] nanos = new long[agents * perAgent];
        int[] errors = new int[1];
        java.util.concurrent.atomic.AtomicReference<String> firstError = new java.util.concurrent.atomic.AtomicReference<>();
        long started = System.nanoTime();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<long[]>> futures = new ArrayList<>();
            for (Agent agent : crew) {
                futures.add(pool.submit(() -> {
                    long[] mine = new long[perAgent];
                    for (int c = 0; c < perAgent; c++) {
                        long callStarted = System.nanoTime();
                        try {
                            Call call = agent.call(Lab.NOTES, "search_notes", Agent.args("query", "planning"));
                            if (call.failed() || call.blocked()) {
                                firstError.compareAndSet(null, call.message() != null ? call.message() : call.text());
                                mine[c] = -1;
                            } else {
                                mine[c] = call.nanos();
                            }
                        } catch (LabFailure e) {
                            firstError.compareAndSet(null, e.getMessage() + " after "
                                    + (System.nanoTime() - callStarted) / 1_000_000 + " ms");
                            mine[c] = -1;
                        }
                    }
                    return mine;
                }));
            }
            int k = 0;
            for (Future<long[]> f : futures) {
                for (long n : f.get()) {
                    if (n < 0) {
                        errors[0]++;
                    } else {
                        nanos[k++] = n;
                    }
                }
            }
            long elapsed = System.nanoTime() - started;
            long[] ok = java.util.Arrays.copyOf(nanos, k);
            if (firstError.get() != null) {
                log.accept("    first error: " + firstError.get());
            }
            return new Burst(ok, Math.round(k / (elapsed / 1e9)), errors[0], firstError.get());
        } catch (Exception e) {
            throw new LabFailure("load test failed: " + e);
        }
    }

    public Run runAll(String modeName, Mode mode, Settings settings) {
        log.accept("Scenarios against toolgate (" + modeName + "):");
        List<Result> results = runScenarios();
        log.accept("Added latency per call (" + settings.latencyCalls() + " calls each):");
        List<Latency> latency = measureLatency(settings);
        log.accept("Load test:");
        List<LoadLevel> load = settings.loadAgents().isEmpty() ? List.of() : loadTest(settings);
        return new Run(modeName, mode, results, latency, load);
    }
}
