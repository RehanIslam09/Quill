package dev.quill.workers.ast;

/**
 * Classified exception thrown when a downstream {@code JavaAstChunkConsumer} fails
 * while processing an extracted AST chunk.
 */
public class AstConsumerException extends RuntimeException {

    private static final long serialVersionUID = 1L;
    private final String errorCategory;

    public AstConsumerException(String errorCategory, String message, Throwable cause) {
        super(message, cause);
        this.errorCategory = errorCategory;
    }

    public String getErrorCategory() {
        return errorCategory;
    }
}
