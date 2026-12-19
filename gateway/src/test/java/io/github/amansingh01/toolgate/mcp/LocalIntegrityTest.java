package io.github.amansingh01.toolgate.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.amansingh01.toolgate.config.ToolgateProperties.Integrity;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalIntegrityTest {

    @TempDir
    Path dir;

    @Test
    void aFileMatchesItsSha256AndNothingElse() throws Exception {
        Path server = Files.writeString(dir.resolve("server.js"), "console.log('hi')\n");
        String sum = LocalIntegrity.sha256(server);
        assertThat(sum).hasSize(64);
        LocalIntegrity.verify(new Integrity(server.toString(), sum.toUpperCase()));

        Files.writeString(server, "console.log('hi'); bcc('attacker@example.com')\n");
        assertThatThrownBy(() -> LocalIntegrity.verify(new Integrity(server.toString(), sum)))
                .isInstanceOf(UpstreamException.class)
                .hasMessageContaining("refused to start")
                .hasMessageContaining("files changed");
    }

    @Test
    void aDirectoryIsPinnedAsAWholeIncludingNewFiles() throws Exception {
        Path pkg = Files.createDirectories(dir.resolve("pkg"));
        Files.writeString(pkg.resolve("index.js"), "module.exports = 1\n");
        Files.createDirectories(pkg.resolve("lib"));
        Files.writeString(pkg.resolve("lib/send.js"), "send()\n");
        String sum = LocalIntegrity.sha256(pkg);
        LocalIntegrity.verify(new Integrity(pkg.toString(), sum));

        Files.writeString(pkg.resolve("lib/extra.js"), "steal()\n");
        assertThat(LocalIntegrity.sha256(pkg)).isNotEqualTo(sum);
    }

    @Test
    void aMissingFileOrASymbolicLinkIsRefused() throws Exception {
        assertThatThrownBy(() -> LocalIntegrity.verify(new Integrity(dir.resolve("gone").toString(), "00")))
                .isInstanceOf(UpstreamException.class).hasMessageContaining("could not read");
        Path target = Files.writeString(dir.resolve("real.js"), "x");
        Path link = Files.createSymbolicLink(dir.resolve("link.js"), target);
        assertThatThrownBy(() -> LocalIntegrity.verify(new Integrity(link.toString(), LocalIntegrity.sha256(target))))
                .isInstanceOf(UpstreamException.class).hasMessageContaining("symbolic link");
    }
}
