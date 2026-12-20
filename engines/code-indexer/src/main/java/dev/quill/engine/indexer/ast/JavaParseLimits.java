package dev.quill.engine.indexer.ast;

/**
 * Immutable resource-limit configuration for bounded Java AST batch extraction.
 *
 * @param maxFileSizeBytes       maximum allowed source file size in bytes
 * @param maxTraversalDepth      maximum allowed nested type/CST depth
 * @param maxDeclarationsPerFile maximum total declarations (types, fields, methods, constructors) per file
 * @param parseTimeoutMillis     cooperative per-file parse and traversal timeout in milliseconds
 * @param maxConcurrency         maximum concurrent parser worker threads
 * @param maxPendingTasks        bounded executor queue capacity before caller-runs backpressure
 */
public record JavaParseLimits(
        int maxFileSizeBytes,
        int maxTraversalDepth,
        int maxDeclarationsPerFile,
        long parseTimeoutMillis,
        int maxConcurrency,
        int maxPendingTasks) {

    public static final int DEFAULT_MAX_FILE_SIZE_BYTES = 1_048_576;
    public static final int DEFAULT_MAX_TRAVERSAL_DEPTH = 64;
    public static final int DEFAULT_MAX_DECLARATIONS_PER_FILE = 2_000;
    public static final long DEFAULT_PARSE_TIMEOUT_MILLIS = 2_000L;
    public static final int DEFAULT_MAX_PENDING_TASKS = 64;

    public JavaParseLimits {
        if (maxFileSizeBytes <= 0) {
            throw new IllegalArgumentException("maxFileSizeBytes must be > 0");
        }
        if (maxTraversalDepth <= 0) {
            throw new IllegalArgumentException("maxTraversalDepth must be > 0");
        }
        if (maxDeclarationsPerFile <= 0) {
            throw new IllegalArgumentException("maxDeclarationsPerFile must be > 0");
        }
        if (parseTimeoutMillis <= 0) {
            throw new IllegalArgumentException("parseTimeoutMillis must be > 0");
        }
        if (maxConcurrency <= 0) {
            throw new IllegalArgumentException("maxConcurrency must be > 0");
        }
        if (maxPendingTasks <= 0) {
            throw new IllegalArgumentException("maxPendingTasks must be > 0");
        }
    }

    public static JavaParseLimits defaults() {
        int concurrency = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()));
        return new JavaParseLimits(
                DEFAULT_MAX_FILE_SIZE_BYTES,
                DEFAULT_MAX_TRAVERSAL_DEPTH,
                DEFAULT_MAX_DECLARATIONS_PER_FILE,
                DEFAULT_PARSE_TIMEOUT_MILLIS,
                concurrency,
                DEFAULT_MAX_PENDING_TASKS);
    }
}
