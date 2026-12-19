package io.github.amansingh01.toolgate.agents;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * What one agent may do. {@code servers} names the upstreams it may reach ({@code *} for all);
 * {@code tools} lists the tools it may see and call as {@code server/tool} patterns, where
 * {@code *} matches any run of characters (so {@code *} alone, {@code notes/*}, or a
 * pattern that matches every tool starting with search_ on any server); {@code callsPerMinute} caps its tool calls across all servers (null: no cap).
 *
 * <p>Anything not listed is refused. An agent with no servers can sign in and do nothing.
 */
public record AgentRules(List<String> servers, List<String> tools, Integer callsPerMinute) {

    static final Pattern SERVER = Pattern.compile("\\*|[A-Za-z0-9._-]{1,100}");
    static final Pattern TOOL = Pattern.compile("[A-Za-z0-9._*/-]{1,300}");
    public static final AgentRules EVERYTHING = new AgentRules(List.of("*"), List.of("*"), null);

    public AgentRules {
        servers = servers == null ? List.of() : clean(servers);
        tools = tools == null || tools.isEmpty() ? List.of("*") : clean(tools);
        for (String s : servers) {
            if (!SERVER.matcher(s).matches()) {
                throw new IllegalArgumentException("server '" + s + "' is not a valid upstream name or *");
            }
        }
        for (String t : tools) {
            if (!TOOL.matcher(t).matches() || (!t.equals("*") && !t.contains("/"))) {
                throw new IllegalArgumentException("tool '" + t + "' must be * or server/tool, where either part "
                        + "may use * (for example notes/* or github/list_issues)");
            }
        }
        if (callsPerMinute != null && callsPerMinute <= 0) {
            throw new IllegalArgumentException("callsPerMinute must be at least 1, or left out for no limit");
        }
    }

    public boolean allowsServer(String server) {
        return servers.contains("*") || servers.contains(server);
    }

    public boolean allowsTool(String server, String tool) {
        if (!allowsServer(server)) {
            return false;
        }
        String name = server + "/" + tool;
        for (String pattern : tools) {
            if (pattern.equals("*") || glob(pattern, name)) {
                return true;
            }
        }
        return false;
    }

    /** {@code *} matches any run of characters, including slashes; everything else is literal. */
    static boolean glob(String pattern, String text) {
        int p = 0;
        int t = 0;
        int star = -1;
        int mark = 0;
        while (t < text.length()) {
            if (p < pattern.length() && pattern.charAt(p) == '*') {
                star = p++;
                mark = t;
            } else if (p < pattern.length() && pattern.charAt(p) == text.charAt(t)) {
                p++;
                t++;
            } else if (star >= 0) {
                p = star + 1;
                t = ++mark;
            } else {
                return false;
            }
        }
        while (p < pattern.length() && pattern.charAt(p) == '*') {
            p++;
        }
        return p == pattern.length();
    }

    private static List<String> clean(List<String> values) {
        List<String> out = new ArrayList<>();
        for (String v : values) {
            if (v != null && !v.isBlank() && !out.contains(v.strip())) {
                out.add(v.strip());
            }
        }
        return List.copyOf(out);
    }
}
