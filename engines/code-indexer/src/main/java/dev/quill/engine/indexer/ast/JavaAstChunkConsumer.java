package dev.quill.engine.indexer.ast;

/**
 * Typed downstream handoff contract for consuming bounded Java AST extraction chunks
 * (to be implemented by Phase 2D symbol persistence).
 */
@FunctionalInterface
public interface JavaAstChunkConsumer {

    void accept(JavaAstExtractionContext context, BatchJavaParseResult batchResult);
}
