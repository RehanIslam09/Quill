package dev.quill.workers.resolution;

import dev.quill.engine.graph.resolution.ReferenceResolution;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

/**
 * Generates deterministic, collision-resistant SHA-256 {@code reference_key} values
 * scoped to a repository version, including a deterministic occurrence discriminator
 * when multiple candidates share identical coordinates.
 */
public final class ReferenceKeyGenerator {

    private final Map<String, Integer> occurrenceCounters = new HashMap<>();

    public String nextKey(UUID repositoryVersionId, ReferenceResolution resolution) {
        String basePayload = repositoryVersionId
                + "|" + resolution.sourceFilePath()
                + "|" + resolution.referenceKind().name()
                + "|" + nullToEmpty(resolution.sourceSymbolKey())
                + "|" + resolution.candidateTargetName()
                + "|" + nullToEmpty(resolution.qualifierName())
                + "|" + (resolution.arity() != null ? resolution.arity() : "")
                + "|" + resolution.sourceSpan().startByte()
                + "|" + resolution.sourceSpan().endByte()
                + "|" + resolution.sourceSpan().startLine()
                + "|" + resolution.sourceSpan().endLine();

        int occurrence = occurrenceCounters.merge(basePayload, 1, Integer::sum) - 1;
        return sha256Hex(basePayload + "|" + occurrence);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
