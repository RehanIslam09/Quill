package dev.quill.engine.indexer.discovery;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Streams file bytes to compute deterministic SHA-256 hashes, line counts, and binary detection
 * without loading entire large files into memory.
 */
public class FileContentHasher {

    private static final int BUFFER_SIZE = 8192;

    public record HashAndStats(
            String sha256Hex,
            int lineCount,
            boolean binaryDetected,
            long bytesRead,
            boolean sizeLimitExceeded) {
    }

    public HashAndStats hashFile(Path file) throws IOException {
        return hashFile(file, Long.MAX_VALUE);
    }

    public HashAndStats hashFile(Path file, long maxFileSizeBytes) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }

        byte[] buffer = new byte[BUFFER_SIZE];
        int lines = 0;
        long totalBytes = 0;
        byte lastByte = 0;
        boolean binary = false;
        boolean firstChunk = true;

        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                totalBytes += read;
                if (totalBytes > maxFileSizeBytes) {
                    return new HashAndStats(null, 0, false, totalBytes, true);
                }
                digest.update(buffer, 0, read);
                for (int i = 0; i < read; i++) {
                    byte b = buffer[i];
                    if (firstChunk && b == 0) {
                        binary = true;
                    }
                    if (b == '\n') {
                        lines++;
                    }
                    lastByte = b;
                }
                firstChunk = false;
            }
        }

        if (totalBytes > 0 && lastByte != '\n') {
            lines++;
        }

        String hex = HexFormat.of().formatHex(digest.digest());
        return new HashAndStats(hex, binary ? 0 : lines, binary, totalBytes, false);
    }
}
