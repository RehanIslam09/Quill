package dev.quill.backend.common;

/**
 * Thrown when a requested domain resource does not exist in PostgreSQL.
 */
public class ResourceNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ResourceNotFoundException(String message) {
        super(message);
    }
}
