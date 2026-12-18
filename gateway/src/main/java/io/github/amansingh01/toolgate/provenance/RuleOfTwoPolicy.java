package io.github.amansingh01.toolgate.provenance;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Meta's "Agents Rule of Two": in one session an agent should hold at most two of untrusted input,
 * private data and a way to send data out. This class only decides and explains; it keeps no
 * state, so every case can be unit tested.
 */
public final class RuleOfTwoPolicy {

    private RuleOfTwoPolicy() {
    }

    /** {@code holds} is false when the call may go ahead; otherwise {@code reason} says why, in plain words. */
    public record Verdict(boolean holds, String reason) {

        static Verdict allow() {
            return new Verdict(false, null);
        }
    }

    public static Verdict evaluate(PolicyMode mode, Map<DataLabel, List<Evidence>> session, Set<DataLabel> call,
                                   String upstream, String tool, List<Flow> flows) {
        if (mode == PolicyMode.OFF || call.isEmpty()) {
            return Verdict.allow();
        }
        if (mode == PolicyMode.DATA_FLOW) {
            return dataFlow(session, call, tool, flows);
        }
        EnumSet<DataLabel> after = EnumSet.noneOf(DataLabel.class);
        after.addAll(session.keySet());
        after.addAll(call);
        if (after.size() < DataLabel.values().length) {
            return Verdict.allow();
        }
        return new Verdict(true, strictReason(session, call, upstream, tool, flows));
    }

    private static Verdict dataFlow(Map<DataLabel, List<Evidence>> session, Set<DataLabel> call, String tool,
                                    List<Flow> flows) {
        if (!call.contains(DataLabel.EXTERNAL) || !session.containsKey(DataLabel.UNTRUSTED)) {
            return Verdict.allow();
        }
        List<Flow> privateFlows = flows.stream().filter(f -> f.source().label() == DataLabel.PRIVATE).toList();
        if (privateFlows.isEmpty()) {
            return Verdict.allow();
        }
        String reason = "this session read untrusted content (" + where(session.get(DataLabel.UNTRUSTED)) + "), and "
                + flowClause(privateFlows.getFirst(), tool) + "." + moreFlows(privateFlows);
        return new Verdict(true, reason);
    }

    private static String strictReason(Map<DataLabel, List<Evidence>> session, Set<DataLabel> call,
                                       String upstream, String tool, List<Flow> flows) {
        StringBuilder reason = new StringBuilder();
        List<String> held = new ArrayList<>();
        for (DataLabel label : DataLabel.values()) {
            List<Evidence> evidence = session.get(label);
            if (evidence != null && !evidence.isEmpty()) {
                held.add(pastTense(label) + " (" + where(evidence) + ")");
            }
        }
        EnumSet<DataLabel> adds = EnumSet.copyOf(call);
        adds.removeAll(session.keySet());

        if (adds.isEmpty()) {
            reason.append("this session already ").append(join(held))
                    .append(", which is all three parts of the Rule of Two, so every call to ").append(tool)
                    .append(" on ").append(upstream).append(" needs a person's approval");
        } else {
            if (!held.isEmpty()) {
                reason.append("this session already ").append(join(held)).append(", and ");
            }
            reason.append(tool).append(" on ").append(upstream).append(" would ")
                    .append(join(adds.stream().map(DataLabel::verb).toList()))
                    .append(". That makes all three parts of the Rule of Two: untrusted input, private data "
                            + "and a way to send data out");
        }
        reason.append('.');

        List<Flow> relevant = new ArrayList<>(flows.stream().filter(f -> f.source().label() == DataLabel.PRIVATE).toList());
        flows.stream().filter(f -> f.source().label() == DataLabel.UNTRUSTED).forEach(relevant::add);
        if (call.contains(DataLabel.EXTERNAL) && !relevant.isEmpty()) {
            reason.append(' ').append(capitalise(flowClause(relevant.getFirst(), tool))).append('.')
                    .append(moreFlows(relevant));
        }
        return reason.toString();
    }

    /** "the body argument of create_pull_request carries private data that get_file_contents (github) returned" */
    static String flowClause(Flow flow, String tool) {
        String what = flow.source().label() == DataLabel.PRIVATE ? "carries private data" : "contains untrusted text";
        String encoded = flow.plain() ? "" : ", " + flow.encoding();
        return flow.argument() + " of " + tool + " " + what + " that " + flow.source().origin() + " returned" + encoded;
    }

    private static String moreFlows(List<Flow> flows) {
        if (flows.size() < 2) {
            return "";
        }
        Set<String> others = new LinkedHashSet<>();
        flows.subList(1, flows.size()).forEach(f -> others.add(f.argument() + " (" + f.source().label().noun()
                + " from " + f.source().tool() + " on " + f.source().upstream()
                + (f.plain() ? "" : ", " + f.encoding()) + ")"));
        return " Also in " + join(List.copyOf(others)) + ".";
    }

    private static String pastTense(DataLabel label) {
        return switch (label) {
            case UNTRUSTED -> "read untrusted content";
            case PRIVATE -> "read private data";
            case EXTERNAL -> "sent data out";
        };
    }

    /** Up to two distinct tools, then a count. */
    static String where(List<Evidence> evidence) {
        List<String> places = evidence.stream().map(Evidence::where).distinct().toList();
        if (places.size() <= 2) {
            return String.join(", ", places);
        }
        return places.get(0) + ", " + places.get(1) + " and " + (places.size() - 2) + " more";
    }

    private static String join(List<String> parts) {
        if (parts.size() <= 1) {
            return String.join("", parts);
        }
        return parts.subList(0, parts.size() - 1).stream().collect(Collectors.joining(", "))
                + " and " + parts.getLast();
    }

    private static String capitalise(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }
}
