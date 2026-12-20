package dev.quill.engine.indexer.model;

import java.util.Objects;

/**
 * Immutable representation of an indexed source code symbol with syntactic span and optional SCIP identity.
 *
 * @param qualifiedName fully qualified symbol name
 * @param simpleName    short identifier name
 * @param kind          structural symbol kind
 * @param filePath      repository-relative file path
 * @param startLine     1-based inclusive start line
 * @param endLine       1-based inclusive end line
 * @param scipSymbol    canonical SCIP symbol identifier, or null when syntactic-only
 * @param isTest        true if declared in a test source root or annotated as a test
 */
public record IndexedSymbol(
        String qualifiedName,
        String simpleName,
        SymbolKind kind,
        String filePath,
        int startLine,
        int endLine,
        String scipSymbol,
        boolean isTest) {

    public IndexedSymbol {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            throw new IllegalArgumentException("qualifiedName must not be blank");
        }
        if (simpleName == null || simpleName.isBlank()) {
            throw new IllegalArgumentException("simpleName must not be blank");
        }
        Objects.requireNonNull(kind, "kind must not be null");
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("filePath must not be blank");
        }
        if (startLine < 1) {
            throw new IllegalArgumentException("startLine must be >= 1");
        }
        if (endLine < startLine) {
            throw new IllegalArgumentException("endLine must be >= startLine");
        }
    }

    public boolean spansLine(int lineNumber) {
        return lineNumber >= startLine && lineNumber <= endLine;
    }
}
