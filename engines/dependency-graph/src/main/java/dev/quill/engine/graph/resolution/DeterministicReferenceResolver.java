package dev.quill.engine.graph.resolution;

import dev.quill.engine.graph.resolution.MemberResolver.MemberOutcome;
import dev.quill.engine.graph.resolution.TypeResolver.TypeOutcome;
import dev.quill.engine.indexer.ast.reference.ExtractedFileReferences;
import dev.quill.engine.indexer.ast.reference.ReferenceCandidate;
import dev.quill.engine.indexer.symbol.SemanticSymbol;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Pure-Java deterministic cross-file reference resolver.
 *
 * <p>Resolves {@link ExtractedFileReferences} produced in Phase 2E.1 against a single-version
 * {@link VersionSymbolIndex} without database access, Spring dependencies, build execution,
 * or heuristic guessing.
 */
public class DeterministicReferenceResolver {

    public FileResolutionResult resolve(
            VersionSymbolIndex index,
            ExtractedFileReferences fileReferences) {
        Objects.requireNonNull(index, "index must not be null");
        Objects.requireNonNull(fileReferences, "fileReferences must not be null");

        ImportScope importScope = ImportScope.from(
                fileReferences.packageName(), fileReferences.imports());
        List<ReferenceCandidate> candidates = fileReferences.candidates();
        List<ReferenceResolution> resolutions = new ArrayList<>(candidates.size());

        for (ReferenceCandidate candidate : candidates) {
            resolutions.add(resolveCandidate(candidate, importScope, index));
        }

        return new FileResolutionResult(
                index.repositoryVersionId(),
                fileReferences.filePath(),
                resolutions,
                ResolutionSummary.fromResolutions(resolutions));
    }

    public List<FileResolutionResult> resolveAll(
            VersionSymbolIndex index,
            List<ExtractedFileReferences> files) {
        Objects.requireNonNull(index, "index must not be null");
        Objects.requireNonNull(files, "files must not be null");

        List<FileResolutionResult> results = new ArrayList<>(files.size());
        for (ExtractedFileReferences file : files) {
            results.add(resolve(index, file));
        }
        return List.copyOf(results);
    }

    private ReferenceResolution resolveCandidate(
            ReferenceCandidate candidate,
            ImportScope importScope,
            VersionSymbolIndex index) {
        return switch (candidate.referenceKind()) {
            case IMPORT -> resolveImportCandidate(candidate, index);
            case EXTENDS, IMPLEMENTS, TYPE_REF, ANNOTATION, THROWS -> resolveTypeCandidate(
                    candidate, importScope, index);
            case CALL -> toResolution(candidate, MemberResolver.withIndex(
                    index, () -> MemberResolver.resolveMethodCall(candidate, importScope, index)));
            case CONSTRUCTOR_CALL -> toResolution(candidate, MemberResolver.withIndex(
                    index, () -> MemberResolver.resolveConstructorCall(candidate, importScope, index)));
            case FIELD_ACCESS -> toResolution(candidate, MemberResolver.withIndex(
                    index, () -> MemberResolver.resolveFieldAccess(candidate, importScope, index)));
            case METHOD_REF -> toResolution(candidate, MemberResolver.withIndex(
                    index, () -> MemberResolver.resolveMethodReference(candidate, importScope, index)));
        };
    }

    private ReferenceResolution resolveImportCandidate(
            ReferenceCandidate candidate, VersionSymbolIndex index) {
        String target = candidate.candidateTargetName();
        String ctx = candidate.syntacticContext();
        if ("WILDCARD_IMPORT".equals(ctx) || "STATIC_WILDCARD_IMPORT".equals(ctx)) {
            String pkgOrType = target.endsWith(".*") ? target.substring(0, target.length() - 2) : target;
            if (TypeResolver.isExternalNamespace(pkgOrType + ".", index)
                    || (!index.isEmpty() && !index.hasPackage(pkgOrType)
                    && index.findTypeByQualifiedName(pkgOrType).isEmpty())) {
                return external(candidate, target, ResolutionMethod.EXTERNAL_IMPORT, null);
            }
            return new ReferenceResolution(
                    candidate.sourceFilePath(),
                    candidate.enclosingSymbolKey(),
                    candidate.referenceKind(),
                    target,
                    candidate.qualifierName(),
                    candidate.arity(),
                    null,
                    null,
                    ResolutionStatus.UNSUPPORTED,
                    ResolutionMethod.NONE,
                    List.of(),
                    candidate.sourceSpan(),
                    "WILDCARD_IMPORT_NOT_SINGLE_SYMBOL");
        }

        if ("STATIC_IMPORT".equals(ctx)) {
            int lastDot = target.lastIndexOf('.');
            if (lastDot > 0) {
                String ownerFqn = target.substring(0, lastDot);
                String member = target.substring(lastDot + 1);
                Optional<SemanticSymbol> owner = index.findTypeByQualifiedName(ownerFqn);
                if (owner.isPresent()) {
                    Optional<SemanticSymbol> field = index.findField(owner.get().symbolKey(), member);
                    if (field.isPresent()) {
                        return resolved(candidate, field.get().symbolKey(), ResolutionMethod.STATIC_IMPORT);
                    }
                    return unresolved(candidate, "STATIC_IMPORT_MEMBER_UNRESOLVED");
                }
                if (TypeResolver.isExternalNamespace(ownerFqn, index) || !index.isEmpty()) {
                    return external(candidate, target, ResolutionMethod.EXTERNAL_IMPORT, null);
                }
            }
            return unresolved(candidate, "STATIC_IMPORT_TARGET_NOT_FOUND");
        }

        Optional<SemanticSymbol> exact = index.findTypeByQualifiedName(target);
        if (exact.isPresent()) {
            return resolved(candidate, exact.get().symbolKey(), ResolutionMethod.EXPLICIT_IMPORT);
        }
        if (TypeResolver.isExternalNamespace(target, index) || !index.isEmpty()) {
            return external(candidate, target, ResolutionMethod.EXTERNAL_IMPORT, null);
        }
        return unresolved(candidate, index.isEmpty() ? "EMPTY_SYMBOL_INDEX" : "IMPORTED_TYPE_NOT_FOUND");
    }

    private ReferenceResolution resolveTypeCandidate(
            ReferenceCandidate candidate,
            ImportScope importScope,
            VersionSymbolIndex index) {
        TypeOutcome outcome = TypeResolver.resolveType(
                candidate.candidateTargetName(),
                candidate.enclosingSymbolKey(),
                importScope,
                index);
        return switch (outcome.status()) {
            case RESOLVED -> resolved(candidate, outcome.symbol().symbolKey(), outcome.method());
            case EXTERNAL -> external(candidate, outcome.externalFqn(), outcome.method(), outcome.diagnosticCode());
            case AMBIGUOUS -> ambiguous(candidate, outcome.candidateKeys(), outcome.diagnosticCode());
            case UNRESOLVED -> unresolved(candidate, outcome.diagnosticCode());
            case UNSUPPORTED -> new ReferenceResolution(
                    candidate.sourceFilePath(),
                    candidate.enclosingSymbolKey(),
                    candidate.referenceKind(),
                    candidate.candidateTargetName(),
                    candidate.qualifierName(),
                    candidate.arity(),
                    null,
                    null,
                    ResolutionStatus.UNSUPPORTED,
                    ResolutionMethod.NONE,
                    List.of(),
                    candidate.sourceSpan(),
                    outcome.diagnosticCode());
        };
    }

    private static ReferenceResolution toResolution(ReferenceCandidate candidate, MemberOutcome outcome) {
        return switch (outcome.status()) {
            case RESOLVED -> resolved(candidate, outcome.targetSymbolKey(), outcome.method());
            case EXTERNAL -> external(candidate, outcome.externalFqn(), outcome.method(), outcome.diagnosticCode());
            case AMBIGUOUS -> ambiguous(candidate, outcome.candidateKeys(), outcome.diagnosticCode());
            case UNRESOLVED -> unresolved(candidate, outcome.diagnosticCode());
            case UNSUPPORTED -> new ReferenceResolution(
                    candidate.sourceFilePath(),
                    candidate.enclosingSymbolKey(),
                    candidate.referenceKind(),
                    candidate.candidateTargetName(),
                    candidate.qualifierName(),
                    candidate.arity(),
                    null,
                    null,
                    ResolutionStatus.UNSUPPORTED,
                    ResolutionMethod.NONE,
                    List.of(),
                    candidate.sourceSpan(),
                    outcome.diagnosticCode());
        };
    }

    private static ReferenceResolution resolved(
            ReferenceCandidate candidate, String targetSymbolKey, ResolutionMethod method) {
        return new ReferenceResolution(
                candidate.sourceFilePath(),
                candidate.enclosingSymbolKey(),
                candidate.referenceKind(),
                candidate.candidateTargetName(),
                candidate.qualifierName(),
                candidate.arity(),
                targetSymbolKey,
                null,
                ResolutionStatus.RESOLVED,
                method,
                List.of(),
                candidate.sourceSpan(),
                null);
    }

    private static ReferenceResolution external(
            ReferenceCandidate candidate, String externalFqn, ResolutionMethod method, String diagnosticCode) {
        return new ReferenceResolution(
                candidate.sourceFilePath(),
                candidate.enclosingSymbolKey(),
                candidate.referenceKind(),
                candidate.candidateTargetName(),
                candidate.qualifierName(),
                candidate.arity(),
                null,
                externalFqn,
                ResolutionStatus.EXTERNAL,
                method,
                List.of(),
                candidate.sourceSpan(),
                diagnosticCode);
    }

    private static ReferenceResolution ambiguous(
            ReferenceCandidate candidate, List<String> candidateKeys, String diagnosticCode) {
        return new ReferenceResolution(
                candidate.sourceFilePath(),
                candidate.enclosingSymbolKey(),
                candidate.referenceKind(),
                candidate.candidateTargetName(),
                candidate.qualifierName(),
                candidate.arity(),
                null,
                null,
                ResolutionStatus.AMBIGUOUS,
                ResolutionMethod.NONE,
                candidateKeys,
                candidate.sourceSpan(),
                diagnosticCode);
    }

    private static ReferenceResolution unresolved(ReferenceCandidate candidate, String diagnosticCode) {
        return new ReferenceResolution(
                candidate.sourceFilePath(),
                candidate.enclosingSymbolKey(),
                candidate.referenceKind(),
                candidate.candidateTargetName(),
                candidate.qualifierName(),
                candidate.arity(),
                null,
                null,
                ResolutionStatus.UNRESOLVED,
                ResolutionMethod.NONE,
                List.of(),
                candidate.sourceSpan(),
                diagnosticCode);
    }
}
