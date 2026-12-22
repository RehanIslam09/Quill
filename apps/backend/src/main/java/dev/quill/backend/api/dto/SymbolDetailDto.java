package dev.quill.backend.api.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Complete persisted symbol metadata DTO scoped to a {@code repository_version_id}.
 */
public record SymbolDetailDto(
        UUID id,
        UUID repositoryVersionId,
        UUID fileId,
        String filePath,
        UUID parentSymbolId,
        String parentSymbolKey,
        String parentQualifiedName,
        String symbolKey,
        String identityVersion,
        String scipSymbol,
        String qualifiedName,
        String simpleName,
        String canonicalSignature,
        String signature,
        String kind,
        String visibility,
        String resolutionSource,
        String returnType,
        List<String> modifiers,
        List<String> annotations,
        List<String> typeParameters,
        List<String> extendsTypes,
        List<String> implementsTypes,
        List<String> throwsTypes,
        SourceSpanDto span,
        boolean isTest,
        String extractionStatus,
        Instant createdAt) {

    public SymbolDetailDto {
        modifiers = List.copyOf(modifiers);
        annotations = List.copyOf(annotations);
        typeParameters = List.copyOf(typeParameters);
        extendsTypes = List.copyOf(extendsTypes);
        implementsTypes = List.copyOf(implementsTypes);
        throwsTypes = List.copyOf(throwsTypes);
    }
}
