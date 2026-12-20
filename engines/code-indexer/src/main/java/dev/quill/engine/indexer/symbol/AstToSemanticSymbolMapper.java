package dev.quill.engine.indexer.symbol;

import dev.quill.engine.indexer.ast.ExtractedField;
import dev.quill.engine.indexer.ast.ExtractedMethod;
import dev.quill.engine.indexer.ast.ExtractedType;
import dev.quill.engine.indexer.ast.JavaDeclarationKind;
import dev.quill.engine.indexer.ast.ParseStatus;
import dev.quill.engine.indexer.ast.ParsedJavaFile;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Maps syntactic {@link ParsedJavaFile} declarations into {@link SemanticSymbol} records
 * in parent-before-child order, enforcing per-file key deduplication.
 */
public class AstToSemanticSymbolMapper {

    public record MappingResult(
            List<SemanticSymbol> symbols,
            int duplicateIdentityConflicts,
            boolean skippedDueToParseStatus) {

        public MappingResult {
            symbols = List.copyOf(Objects.requireNonNull(symbols, "symbols must not be null"));
        }
    }

    public MappingResult map(ParsedJavaFile parsedFile) {
        Objects.requireNonNull(parsedFile, "parsedFile must not be null");
        if (parsedFile.status() != ParseStatus.PARSED
                && parsedFile.status() != ParseStatus.PARSED_WITH_ERRORS) {
            return new MappingResult(List.of(), 0, true);
        }

        List<SemanticSymbol> out = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        int[] conflicts = {0};

        for (ExtractedType type : parsedFile.types()) {
            mapTypeRecursive(parsedFile, type, null, seenKeys, out, conflicts);
        }
        return new MappingResult(out, conflicts[0], false);
    }

    private void mapTypeRecursive(
            ParsedJavaFile file,
            ExtractedType type,
            String parentSymbolKey,
            Set<String> seenKeys,
            List<SemanticSymbol> out,
            int[] conflicts) {
        String typeKey = JavaSymbolIdentityGenerator.typeKey(type);
        if (!seenKeys.add(typeKey)) {
            conflicts[0]++;
            return;
        }

        out.add(new SemanticSymbol(
                typeKey,
                JavaSymbolIdentityGenerator.IDENTITY_VERSION,
                parentSymbolKey,
                file.filePath(),
                type.syntacticQualifiedName(),
                type.simpleName(),
                type.kind(),
                JavaSymbolIdentityGenerator.canonicalTypeSignature(type),
                JavaSymbolIdentityGenerator.extractVisibility(type.modifiers()),
                type.modifiers(),
                type.annotations(),
                type.typeParameters(),
                null,
                type.extendsTypes(),
                type.implementsTypes(),
                List.of(),
                type.span().startLine(),
                type.span().endLine(),
                type.span().startByte(),
                type.span().endByte(),
                file.status(),
                file.provenance()));

        for (ExtractedField field : type.fields()) {
            String fieldKey = JavaSymbolIdentityGenerator.fieldKey(type.syntacticQualifiedName(), field);
            if (!seenKeys.add(fieldKey)) {
                conflicts[0]++;
                continue;
            }
            out.add(new SemanticSymbol(
                    fieldKey,
                    JavaSymbolIdentityGenerator.IDENTITY_VERSION,
                    typeKey,
                    file.filePath(),
                    type.syntacticQualifiedName() + "#" + field.name(),
                    field.name(),
                    JavaDeclarationKind.FIELD,
                    JavaSymbolIdentityGenerator.canonicalFieldSignature(field),
                    JavaSymbolIdentityGenerator.extractVisibility(field.modifiers()),
                    field.modifiers(),
                    field.annotations(),
                    List.of(),
                    field.declaredType(),
                    List.of(),
                    List.of(),
                    List.of(),
                    field.span().startLine(),
                    field.span().endLine(),
                    field.span().startByte(),
                    field.span().endByte(),
                    file.status(),
                    file.provenance()));
        }

        for (ExtractedMethod method : type.methods()) {
            String methodKey = JavaSymbolIdentityGenerator.methodKey(type.syntacticQualifiedName(), method);
            if (!seenKeys.add(methodKey)) {
                conflicts[0]++;
                continue;
            }
            JavaDeclarationKind kind = method.constructor()
                    ? JavaDeclarationKind.CONSTRUCTOR
                    : JavaDeclarationKind.METHOD;
            out.add(new SemanticSymbol(
                    methodKey,
                    JavaSymbolIdentityGenerator.IDENTITY_VERSION,
                    typeKey,
                    file.filePath(),
                    type.syntacticQualifiedName() + "#" + method.name(),
                    method.name(),
                    kind,
                    JavaSymbolIdentityGenerator.canonicalMethodSignature(method),
                    JavaSymbolIdentityGenerator.extractVisibility(method.modifiers()),
                    method.modifiers(),
                    method.annotations(),
                    method.typeParameters(),
                    method.returnType(),
                    List.of(),
                    List.of(),
                    method.throwsTypes(),
                    method.span().startLine(),
                    method.span().endLine(),
                    method.span().startByte(),
                    method.span().endByte(),
                    file.status(),
                    file.provenance()));
        }

        for (ExtractedType nested : type.nestedTypes()) {
            mapTypeRecursive(file, nested, typeKey, seenKeys, out, conflicts);
        }
    }
}
