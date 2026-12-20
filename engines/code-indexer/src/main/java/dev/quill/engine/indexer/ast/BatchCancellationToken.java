package dev.quill.engine.indexer.ast;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Thread-safe cooperative cancellation token checked at batch orchestration,
 * Tree-sitter native progress callbacks, and CST traversal boundaries.
 */
public final class BatchCancellationToken {

    private final AtomicBoolean cancelled = new AtomicBoolean(false);

    public void cancel() {
        cancelled.set(true);
    }

    public boolean isCancelled() {
        return cancelled.get();
    }
}
