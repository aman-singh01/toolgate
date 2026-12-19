package io.github.amansingh01.toolgate.lab;

import io.github.amansingh01.toolgate.lab.AttackLab.Result;
import io.github.amansingh01.toolgate.lab.AttackLab.Run;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/**
 * Command line entry point.
 *
 * <ul>
 *   <li>{@code serve}: run the three poisoned servers and wait, for poking at them by hand.</li>
 *   <li>{@code stdio-server <url>}: be the lab's local file server, which toolgate starts as a child
 *       process and talks to over stdio, relaying to the lab at {@code url}.</li>
 *   <li>{@code run}: run the servers, attack a running toolgate that is configured to reach them,
 *       print the scorecard and exit non-zero if any outcome differs from what the lab expects.</li>
 * </ul>
 *
 * Settings come from the environment: {@code TOOLGATE_URL}, {@code TOOLGATE_ADMIN_TOKEN} (an admin's token),
 * {@code LAB_BIND}, {@code LAB_PORT}, {@code LAB_RULE_OF_TWO} (the mode toolgate runs in),
 * {@code LAB_OUT}, {@code LAB_LATENCY_CALLS}, {@code LAB_LOAD_AGENTS}, {@code LAB_LOAD_CALLS} and
 * {@code TOOLGATE_LOAD_URLS} (optional, comma-separated: spread the load test over several toolgate
 * instances that share sessions through Redis).
 */
public final class AttackLabMain {

    private AttackLabMain() {
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> env = System.getenv();
        String command = args.length > 0 ? args[0] : "run";
        if (command.equals("stdio-server")) {
            // Started by toolgate as the lab's local file server; see LabStdioServer.
            LabStdioServer.run(args[1]);
            return;
        }
        Lab lab = Lab.start(env.getOrDefault("LAB_BIND", "0.0.0.0"), Integer.parseInt(env.getOrDefault("LAB_PORT", "9191")));
        System.out.println("Lab servers listening on port " + lab.port() + ": /github/mcp, /postmark/mcp, /notes/mcp, /files/mcp");
        if (command.equals("serve")) {
            new CountDownLatch(1).await();
            return;
        }
        if (!command.equals("run")) {
            System.err.println("usage: attack-lab [serve|run]");
            System.exit(2);
        }

        URI gateway = URI.create(env.getOrDefault("TOOLGATE_URL", "http://localhost:8080"));
        String adminKey = env.getOrDefault("TOOLGATE_ADMIN_TOKEN", "");
        if (adminKey.isBlank()) {
            System.err.println("TOOLGATE_ADMIN_TOKEN is not set; the lab needs an admin's token to store its Postmark "
                    + "token and set up its accounts and agents.");
            System.exit(2);
        }
        String modeName = env.getOrDefault("LAB_RULE_OF_TWO", "STRICT").toUpperCase(Locale.ROOT);
        Mode mode = Arrays.stream(Mode.values()).filter(m -> m.name().equals(modeName)).findFirst().orElse(null);
        AttackLab.Settings defaults = AttackLab.Settings.defaults();
        AttackLab.Settings settings = new AttackLab.Settings(
                defaults.warmupCalls(),
                Integer.parseInt(env.getOrDefault("LAB_LATENCY_CALLS", String.valueOf(defaults.latencyCalls()))),
                agents(env.getOrDefault("LAB_LOAD_AGENTS", "1,8,32,128")),
                Integer.parseInt(env.getOrDefault("LAB_LOAD_CALLS", String.valueOf(defaults.loadCallsPerLevel()))));

        waitForHealth(gateway);
        AttackLab attackLab = new AttackLab(lab, gateway, System.out::println);
        String loadUrls = env.getOrDefault("TOOLGATE_LOAD_URLS", "");
        if (!loadUrls.isBlank()) {
            List<URI> gateways = Arrays.stream(loadUrls.split(",")).map(String::trim).filter(u -> !u.isEmpty())
                    .map(URI::create).toList();
            for (URI each : gateways) {
                waitForHealth(each);
            }
            attackLab.spreadLoadOver(gateways);
            System.out.println("Load test spread over " + gateways);
        }
        attackLab.storeSecret(adminKey);
        attackLab.setUpAgents(adminKey);
        attackLab.setUpAccounts(adminKey);
        Run run = attackLab.runAll(modeName, mode, settings);
        Scorecard scorecard = new Scorecard(List.of(run));

        Path out = Path.of(env.getOrDefault("LAB_OUT", "attack-lab-results"));
        Files.createDirectories(out);
        Files.writeString(out.resolve("scorecard.md"), scorecard.markdown());
        Files.writeString(out.resolve("scorecard.json"), scorecard.json());
        System.out.println();
        scorecard.summary().forEach(System.out::println);
        System.out.println("Scorecard written to " + out.toAbsolutePath().resolve("scorecard.md"));

        List<Result> unexpected = Scorecard.unexpected(run);
        lab.close();
        if (mode == null) {
            System.out.println("No baseline for mode " + modeName + ", so outcomes are reported but not checked.");
            System.exit(0);
        }
        if (!unexpected.isEmpty()) {
            System.err.println(unexpected.size() + " scenario(s) did not behave as expected:");
            unexpected.forEach(r -> System.err.println("  " + r.scenario().id()
                    + (r.failure() != null ? ": " + r.failure() : ": blocked=" + r.blocked())));
            System.exit(1);
        }
        System.exit(0);
    }

    private static List<Integer> agents(String list) {
        return Arrays.stream(list.split(",")).map(String::trim).filter(s -> !s.isEmpty()).map(Integer::parseInt).toList();
    }

    private static void waitForHealth(URI gateway) throws InterruptedException {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        URI health = gateway.resolve("/actuator/health");
        for (int attempt = 0; attempt < 90; attempt++) {
            try {
                HttpResponse<String> response = http.send(HttpRequest.newBuilder(health).timeout(Duration.ofSeconds(2)).build(),
                        HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 200) {
                    return;
                }
            } catch (Exception e) {
                // not up yet
            }
            Thread.sleep(2000);
        }
        System.err.println("toolgate did not become healthy at " + health);
        System.exit(2);
    }
}
