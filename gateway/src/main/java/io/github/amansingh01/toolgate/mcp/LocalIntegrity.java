package io.github.amansingh01.toolgate.mcp;

import io.github.amansingh01.toolgate.config.ToolgateProperties.Integrity;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Checks a local server's files against the checksum they were pinned to, before toolgate starts
 * the server. A file is its SHA-256. A directory (an installed package) is the SHA-256 of a
 * listing of every regular file under it, sorted by path, one line each: the file's SHA-256, two
 * spaces and its path relative to the directory, with {@code /} between names, as
 * {@code sha256sum} prints it ({@code find . -type f -printf '%P\n' | LC_ALL=C sort | xargs sha256sum | sha256sum}
 * from inside the directory). Symbolic links are refused, so a link can't point the check at other files.
 */
public final class LocalIntegrity {

    private LocalIntegrity() {
    }

    /** Throws {@link UpstreamException} unless the files match. */
    public static void verify(Integrity integrity) {
        Path path = Path.of(integrity.file());
        String expected = integrity.sha256().strip().toLowerCase(Locale.ROOT);
        String actual;
        try {
            actual = sha256(path);
        } catch (IOException e) {
            throw new UpstreamException("refused to start the local MCP server: could not read " + path
                    + " to check its checksum (" + e.getMessage() + ")", e);
        }
        if (!actual.equals(expected)) {
            throw new UpstreamException("refused to start the local MCP server: " + path + " has SHA-256 " + actual
                    + ", not the pinned " + expected + "; its files changed since they were reviewed");
        }
    }

    static String sha256(Path path) throws IOException {
        if (Files.isSymbolicLink(path)) {
            throw new IOException(path + " is a symbolic link");
        }
        if (!Files.isDirectory(path)) {
            return hex(fileDigest(path));
        }
        List<Path> files;
        try (Stream<Path> walk = Files.walk(path)) {
            files = walk.filter(p -> !p.equals(path)).toList();
        }
        java.util.TreeMap<String, Path> regular = new java.util.TreeMap<>();
        for (Path file : files) {
            if (Files.isSymbolicLink(file)) {
                throw new IOException(file + " is a symbolic link");
            }
            if (Files.isRegularFile(file)) {
                regular.put(path.relativize(file).toString().replace(java.io.File.separatorChar, '/'), file);
            }
        }
        StringBuilder listing = new StringBuilder();
        for (var entry : regular.entrySet()) {
            listing.append(hex(fileDigest(entry.getValue()))).append("  ").append(entry.getKey()).append('\n');
        }
        return hex(digest().digest(listing.toString().getBytes(StandardCharsets.UTF_8)));
    }

    private static byte[] fileDigest(Path file) throws IOException {
        MessageDigest digest = digest();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
        }
        return digest.digest();
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }
}
