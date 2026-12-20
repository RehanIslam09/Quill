package dev.quill.engine.review.model;

import java.util.Objects;

/**
 * Immutable evidence-backed pull request review finding.
 *
 * @param filePath  repository-relative file path
 * @param startLine 1-based start line
 * @param endLine   1-based end line
 * @param severity  finding severity
 * @param title     concise finding summary
 * @param body      detailed explanation and remediation guidance
 * @param verified  whether the finding passed evidence validation
 */
public record ReviewFinding(
        String filePath,
        int startLine,
        int endLine,
        FindingSeverity severity,
        String title,
        String body,
        boolean verified) {

    public ReviewFinding {
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("filePath must not be blank");
        }
        if (startLine < 1 || endLine < startLine) {
            throw new IllegalArgumentException("invalid line range: " + startLine + "-" + endLine);
        }
        Objects.requireNonNull(severity, "severity must not be null");
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("title must not be blank");
        }
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("body must not be blank");
        }
    }
}
