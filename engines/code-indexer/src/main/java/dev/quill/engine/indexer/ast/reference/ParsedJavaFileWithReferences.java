package dev.quill.engine.indexer.ast.reference;

import dev.quill.engine.indexer.ast.ParsedJavaFile;
import java.util.Objects;

/**
 * Combined result of single-pass Java AST declaration and reference candidate extraction.
 */
public record ParsedJavaFileWithReferences(
        ParsedJavaFile parsedFile,
        ExtractedFileReferences references) {

    public ParsedJavaFileWithReferences {
        Objects.requireNonNull(parsedFile, "parsedFile must not be null");
        Objects.requireNonNull(references, "references must not be null");
    }
}
