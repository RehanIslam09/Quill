package dev.quill.engine.retrieval.api;

import dev.quill.engine.retrieval.model.CodeChunk;
import dev.quill.engine.retrieval.model.RetrievalQuery;
import java.util.List;

/**
 * Contract for hybrid vector, lexical, and graph-expanded code retrieval.
 */
public interface HybridRetriever {

    /**
     * Retrieves ranked code chunks fitting within the query's token budget.
     *
     * @param query retrieval parameters and token budget
     * @return ranked code chunks
     */
    List<CodeChunk> retrieve(RetrievalQuery query);
}
