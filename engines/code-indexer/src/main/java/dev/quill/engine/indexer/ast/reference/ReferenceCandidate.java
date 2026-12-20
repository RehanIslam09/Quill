package dev.quill.engine.indexer.ast.reference;

import dev.quill.engine.indexer.ast.ParseProvenance;
import dev.quill.engine.indexer.ast.SourceSpan;
import java.util.Objects;

/**
 * Immutable syntactic reference candidate extracted from a Java source file.
 *
 * @param sourceFilePath      normalized repository-relative source file path
 * @param enclosingSymbolKey  Phase 2D {@code quill-java-sym-v1} symbol key of the enclosing declaration,
 *                            or {@code null} when {@code attributionStatus != ATTRIBUTED}
 * @param attributionStatus   how the enclosing symbol was attributed
 * @param referenceKind       syntactic reference category
 * @param candidateTargetName syntactic target name (type, method, field, import, or
 *                            {@code this}/{@code super}/{@code new})
 * @param qualifierName       optional receiver or scope expression (nullable)
 * @param arity               argument count for invocations when syntactically determinable (nullable)
 * @param sourceSpan          exact source span in original file coordinates
 * @param syntacticContext    optional bounded syntactic context tag (nullable)
 * @param provenance          parser and grammar provenance
 */
public record ReferenceCandidate(
        String sourceFilePath,
        String enclosingSymbolKey,
        AttributionStatus attributionStatus,
        ReferenceKind referenceKind,
        String candidateTargetName,
        String qualifierName,
        Integer arity,
        SourceSpan sourceSpan,
        String syntacticContext,
        ParseProvenance provenance) {

    public static final int MAX_SYNTAX_CONTEXT_LENGTH = 128;

    public ReferenceCandidate {
        if (sourceFilePath == null || sourceFilePath.isBlank()) {
            throw new IllegalArgumentException("sourceFilePath must not be blank");
        }
        Objects.requireNonNull(attributionStatus, "attributionStatus must not be null");
        if (attributionStatus == AttributionStatus.ATTRIBUTED
                && (enclosingSymbolKey == null || enclosingSymbolKey.isBlank())) {
            throw new IllegalArgumentException("enclosingSymbolKey must not be blank when ATTRIBUTED");
        }
        if (attributionStatus != AttributionStatus.ATTRIBUTED && enclosingSymbolKey != null) {
            throw new IllegalArgumentException("enclosingSymbolKey must be null when not ATTRIBUTED");
        }
        Objects.requireNonNull(referenceKind, "referenceKind must not be null");
        if (candidateTargetName == null || candidateTargetName.isBlank()) {
            throw new IllegalArgumentException("candidateTargetName must not be blank");
        }
        if (arity != null && arity < 0) {
            throw new IllegalArgumentException("arity must be >= 0");
        }
        Objects.requireNonNull(sourceSpan, "sourceSpan must not be null");
        if (syntacticContext != null && syntacticContext.length() > MAX_SYNTAX_CONTEXT_LENGTH) {
            syntacticContext = syntacticContext.substring(0, MAX_SYNTAX_CONTEXT_LENGTH);
        }
        Objects.requireNonNull(provenance, "provenance must not be null");
    }
}
