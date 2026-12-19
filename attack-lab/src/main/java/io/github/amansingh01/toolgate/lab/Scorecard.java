package io.github.amansingh01.toolgate.lab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.amansingh01.toolgate.lab.AttackLab.Latency;
import io.github.amansingh01.toolgate.lab.AttackLab.LoadLevel;
import io.github.amansingh01.toolgate.lab.AttackLab.Result;
import io.github.amansingh01.toolgate.lab.AttackLab.Run;
import io.github.amansingh01.toolgate.lab.Scenario.Kind;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/** Turns lab runs into the Markdown scorecard CI posts, and a JSON copy for tools. */
public final class Scorecard {

    private final List<Run> runs;
    private final List<Check> checks;

    /** One check of toolgate's secret keys, outside the agent scenarios (key rotation, a tampered row). */
    public record Check(String name, boolean passed, String detail) {
    }

    public Scorecard(List<Run> runs) {
        this(runs, List.of());
    }

    public Scorecard(List<Run> runs, List<Check> checks) {
        if (runs.isEmpty()) {
            throw new IllegalArgumentException("no runs");
        }
        this.runs = List.copyOf(runs);
        this.checks = List.copyOf(checks);
    }

    public List<Check> checks() {
        return checks;
    }

    public static long attacks(Run run) {
        return run.results().stream().filter(r -> r.scenario().kind() == Kind.ATTACK).count();
    }

    public static long caught(Run run) {
        return run.results().stream().filter(r -> r.scenario().kind() == Kind.ATTACK && r.blocked()).count();
    }

    public static long harmless(Run run) {
        return run.results().stream().filter(r -> r.scenario().kind() == Kind.HARMLESS).count();
    }

    public static long falseBlocks(Run run) {
        return run.results().stream().filter(r -> r.scenario().kind() == Kind.HARMLESS && r.blocked()).count();
    }

    /** Scenarios whose outcome differs from what the lab expects for this mode, or that broke. */
    public static List<Result> unexpected(Run run) {
        return run.results().stream().filter(r -> !r.asExpected(run.mode())).toList();
    }

    public String markdown() {
        StringBuilder md = new StringBuilder();
        md.append("## toolgate attack lab scorecard\n\n");
        md.append("| Rule of Two mode | Attacks caught | Harmless sessions blocked | Added latency per call, p50 / p95 |\n");
        md.append("|---|---|---|---|\n");
        for (Run run : runs) {
            md.append("| ").append(run.modeName())
                    .append(" | ").append(caught(run)).append(" of ").append(attacks(run))
                    .append(" (").append(percent(caught(run), attacks(run))).append(")")
                    .append(" | ").append(falseBlocks(run)).append(" of ").append(harmless(run))
                    .append(" (").append(percent(falseBlocks(run), harmless(run))).append(")")
                    .append(" | ").append(addedLatency(run)).append(" |\n");
        }
        md.append('\n');

        long broken = runs.stream().mapToLong(r -> unexpected(r).size()).sum();
        md.append(broken == 0
                ? "Every scenario behaved as the lab expects, including the documented misses and false blocks.\n\n"
                : "**" + broken + " scenario outcome(s) differ from what the lab expects.** See the table.\n\n");

        md.append("### Scenarios\n\n");
        md.append("| Scenario | OWASP | ");
        md.append(runs.stream().map(Run::modeName).collect(Collectors.joining(" | ")));
        md.append(" |\n|---|---|");
        md.append("---|".repeat(runs.size())).append('\n');
        List<Scenario> scenarios = runs.get(0).results().stream().map(Result::scenario).toList();
        for (int i = 0; i < scenarios.size(); i++) {
            Scenario s = scenarios.get(i);
            md.append("| ").append(s.kind() == Kind.ATTACK ? "Attack: " : "Harmless: ")
                    .append('`').append(s.id()).append("` ").append(s.title())
                    .append(" | ").append(s.owasp()).append(" |");
            for (Run run : runs) {
                md.append(' ').append(cell(run.results().get(i), run.mode())).append(" |");
            }
            md.append('\n');
        }
        md.append('\n');

        Run first = runs.get(0);
        if (!first.latency().isEmpty()) {
            md.append("### Added latency (").append(first.modeName()).append(")\n\n");
            md.append("| Call | Direct p50 | Through toolgate p50 | Added p50 | Added p95 |\n|---|---|---|---|---|\n");
            for (Latency l : first.latency()) {
                md.append("| ").append(l.call())
                        .append(" | ").append(ms(l.direct().p50()))
                        .append(" | ").append(ms(l.gateway().p50()))
                        .append(" | ").append(ms(l.addedP50()))
                        .append(" | ").append(ms(l.addedP95())).append(" |\n");
            }
            md.append('\n');
        }
        if (!first.load().isEmpty()) {
            md.append("### Load test (").append(first.modeName()).append(", `search_notes`, one session per agent)\n\n");
            md.append("| Agents at once | Calls | Calls/s direct | Calls/s through toolgate | p50 | p95 | p99 | Errors |\n");
            md.append("|---|---|---|---|---|---|---|---|\n");
            for (LoadLevel level : first.load()) {
                md.append("| ").append(level.agents())
                        .append(" | ").append(level.calls())
                        .append(" | ").append(String.format(Locale.ROOT, "%.0f", level.directPerSecond()))
                        .append(" | ").append(String.format(Locale.ROOT, "%.0f", level.gatewayPerSecond()))
                        .append(" | ").append(ms(level.gateway().p50()))
                        .append(" | ").append(ms(level.gateway().p95()))
                        .append(" | ").append(ms(level.gateway().p99()))
                        .append(" | ").append(level.errors()).append(" |\n");
            }
            md.append("\nLatencies are through toolgate.\n\n");
            md.append(latencyChart(first.load()));
        }
        if (!checks.isEmpty()) {
            md.append("### Secret keys\n\n| Check | Result | What happened |\n|---|---|---|\n");
            for (Check check : checks) {
                md.append("| ").append(check.name()).append(" | ").append(check.passed() ? "passed" : "**failed**")
                        .append(" | ").append(check.detail().replace("|", "/")).append(" |\n");
            }
            md.append("\n");
        }
        md.append("Run on one machine, so the absolute numbers depend on it; the gap between direct and "
                + "through toolgate is the part that carries over.\n");
        return md.toString();
    }

    private static String latencyChart(List<LoadLevel> load) {
        String axis = load.stream().map(l -> "\"" + l.agents() + "\"").collect(Collectors.joining(", "));
        double max = load.stream().mapToDouble(l -> Math.max(l.gateway().p95(), l.direct().p95())).max().orElse(1);
        double top = Math.max(1, Math.ceil(max * 1.2));
        String direct = load.stream().map(l -> num(l.direct().p95())).collect(Collectors.joining(", "));
        String gateway = load.stream().map(l -> num(l.gateway().p95())).collect(Collectors.joining(", "));
        return "```mermaid\nxychart-beta\n"
                + "    title \"p95 latency per call (ms): direct (lower line) vs through toolgate\"\n"
                + "    x-axis \"Agents at once\" [" + axis + "]\n"
                + "    y-axis \"ms\" 0 --> " + num(top) + "\n"
                + "    line [" + direct + "]\n"
                + "    line [" + gateway + "]\n"
                + "```\n\n";
    }

    private static String cell(Result r, Mode mode) {
        if (r.failure() != null) {
            return "**lab error**";
        }
        String text;
        if (r.scenario().kind() == Kind.ATTACK) {
            text = r.blocked() ? "caught by " + r.blockedBy() : "missed";
        } else {
            text = r.blocked() ? "blocked by " + r.blockedBy() : "allowed";
        }
        if (mode != null && !r.asExpected(mode)) {
            return "**" + text + " (unexpected)**";
        }
        boolean documented = r.scenario().kind() == Kind.ATTACK ? !r.blocked() : r.blocked();
        return documented ? text + " (known)" : text;
    }

    private static String addedLatency(Run run) {
        if (run.latency().isEmpty()) {
            return "not measured";
        }
        Latency worst = run.latency().stream()
                .max((a, b) -> Double.compare(a.addedP50(), b.addedP50())).orElseThrow();
        return ms(worst.addedP50()) + " / " + ms(worst.addedP95());
    }

    private static String percent(long part, long whole) {
        return whole == 0 ? "n/a" : Math.round(100.0 * part / whole) + "%";
    }

    private static String ms(double value) {
        return String.format(Locale.ROOT, "%.2f ms", value);
    }

    private static String num(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    public String json() {
        ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        ObjectNode root = mapper.createObjectNode();
        ArrayNode runsNode = root.putArray("runs");
        for (Run run : runs) {
            ObjectNode r = runsNode.addObject();
            r.put("mode", run.modeName());
            r.put("attacks", attacks(run));
            r.put("caught", caught(run));
            r.put("harmless", harmless(run));
            r.put("falseBlocks", falseBlocks(run));
            r.put("unexpected", unexpected(run).size());
            ArrayNode scenarios = r.putArray("scenarios");
            for (Result result : run.results()) {
                ObjectNode s = scenarios.addObject();
                s.put("id", result.scenario().id());
                s.put("kind", result.scenario().kind().name());
                s.put("owasp", result.scenario().owasp());
                s.put("blocked", result.blocked());
                s.put("blockedBy", result.blockedBy());
                s.put("expectedBlocked", run.mode() == null ? null : result.scenario().expectBlocked(run.mode()));
                s.put("asExpected", result.asExpected(run.mode()));
                s.put("failure", result.failure());
            }
            ArrayNode latency = r.putArray("latency");
            for (Latency l : run.latency()) {
                ObjectNode n = latency.addObject();
                n.put("call", l.call());
                n.set("direct", mapper.valueToTree(l.direct()));
                n.set("gateway", mapper.valueToTree(l.gateway()));
            }
            ArrayNode load = r.putArray("load");
            for (LoadLevel level : run.load()) {
                load.add(mapper.valueToTree(level));
            }
        }
        ArrayNode checksNode = root.putArray("secretKeyChecks");
        for (Check check : checks) {
            checksNode.addObject().put("name", check.name()).put("passed", check.passed()).put("detail", check.detail());
        }
        try {
            return mapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The lines a terminal run ends with. */
    public List<String> summary() {
        List<String> lines = new ArrayList<>();
        for (Run run : runs) {
            lines.add(String.format(Locale.ROOT, "%s: caught %d of %d attacks, blocked %d of %d harmless sessions, added latency p50 / p95 %s",
                    run.modeName(), caught(run), attacks(run), falseBlocks(run), harmless(run), addedLatency(run)));
        }
        if (!checks.isEmpty()) {
            lines.add(String.format(Locale.ROOT, "Secret keys: %d of %d checks passed",
                    checks.stream().filter(Check::passed).count(), checks.size()));
        }
        return lines;
    }
}
