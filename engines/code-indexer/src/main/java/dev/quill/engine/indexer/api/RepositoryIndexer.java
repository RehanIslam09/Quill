package dev.quill.engine.indexer.api;

import dev.quill.engine.indexer.model.IndexedSymbol;
import java.nio.file.Path;
import java.util.List;

/**
 * Contract for indexing a repository workspace into normalized symbols.
 */
public interface RepositoryIndexer {

    /**
     * Indexes the specified repository root at the given commit SHA.
     *
     * @param repositoryRoot local filesystem root of the checked-out repository
     * @param commitSha      target Git commit SHA
     * @return extracted symbols
     */
    List<IndexedSymbol> index(Path repositoryRoot, String commitSha);
}
