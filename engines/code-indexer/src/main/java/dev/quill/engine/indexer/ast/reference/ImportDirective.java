package dev.quill.engine.indexer.ast.reference;

import dev.quill.engine.indexer.ast.SourceSpan;
import java.util.Objects;

/**
 * Immutable syntactic representation of a Java {@code import} declaration.
 *
 * @param importedName    normalized import target (e.g., {@code com.example.PaymentService} or
 *                        {@code com.example.repositories.*})
 * @param isStatic        {@code true} for {@code import static} declarations
 * @param isWildcard      {@code true} for {@code .*} wildcard imports
 * @param span            exact source span in original file coordinates
 * @param declarationText bounded normalized import declaration text
 */
public record ImportDirective(
        String importedName,
        boolean isStatic,
        boolean isWildcard,
        SourceSpan span,
        String declarationText) {

    public static final int MAX_DECLARATION_TEXT_LENGTH = 512;

    public ImportDirective {
        if (importedName == null || importedName.isBlank()) {
            throw new IllegalArgumentException("importedName must not be blank");
        }
        Objects.requireNonNull(span, "span must not be null");
        if (declarationText != null && declarationText.length() > MAX_DECLARATION_TEXT_LENGTH) {
            declarationText = declarationText.substring(0, MAX_DECLARATION_TEXT_LENGTH);
        }
    }
}
