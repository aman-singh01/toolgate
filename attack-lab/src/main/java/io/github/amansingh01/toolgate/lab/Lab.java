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
    private final LabHttpServer http;
    private volatile String agentToken;

    private Lab(String host, int port) {
        this.http = new LabHttpServer(host, port, List.of(github, postmark, notes, files));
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
