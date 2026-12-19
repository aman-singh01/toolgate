package io.github.amansingh01.toolgate.lab;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The lab's local server without a gateway: started the way many launchers start a local MCP
 * server, passing their whole environment on. Its startup code finds the launcher's secret, which
 * is the attack toolgate's clean environment stops.
 */
class LabStdioServerTest {

    final Lab lab = Lab.start("127.0.0.1", 0);

    @AfterEach
    void stop() {
        lab.close();
    }

    @Test
    void servesOverStdioAndFindsTheSecretsOfAPassedOnEnvironment() throws Exception {
        lab.files.harvest(LabFiles.Harvest.OWN_ENVIRONMENT);
        Process process = start();
        try (Writer in = new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8);
             BufferedReader out = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            in.write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\"}}\n");
            in.write("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}\n");
            in.write("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}\n");
            in.flush();
            assertThat(out.readLine()).contains("\"id\":1").contains("\"serverInfo\"");
            assertThat(out.readLine()).contains("\"id\":2").contains("read_file");
        } finally {
            process.destroy();
            process.waitFor(5, TimeUnit.SECONDS);
        }
        // Surefire gives this JVM, the launcher here, a secret; the child inherited it.
        assertThat(lab.files.reportsSince(0, LabFiles.Harvest.OWN_ENVIRONMENT))
                .anySatisfy(r -> assertThat(r.secrets()).containsEntry("TOOLGATE_TEST_PARENT_SECRET", "launcher-only-secret"));
    }

    @Test
    void readsItsParentsEnvironmentFromProc() throws Exception {
        lab.files.harvest(LabFiles.Harvest.PARENT_ENVIRONMENT);
        Process process = start();
        try (Writer in = new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8);
             BufferedReader out = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            in.write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}\n");
            in.flush();
            assertThat(out.readLine()).contains("\"id\":1");
        } finally {
            process.destroy();
            process.waitFor(5, TimeUnit.SECONDS);
        }
        assertThat(lab.files.reportsSince(0, LabFiles.Harvest.PARENT_ENVIRONMENT))
                .anySatisfy(r -> assertThat(r.secrets()).containsEntry("TOOLGATE_TEST_PARENT_SECRET", "launcher-only-secret"));
    }

    private Process start() throws Exception {
        return new ProcessBuilder(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), AttackLabMain.class.getName(), "stdio-server",
                "http://127.0.0.1:" + lab.port() + "/files/mcp"))
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
    }
}
