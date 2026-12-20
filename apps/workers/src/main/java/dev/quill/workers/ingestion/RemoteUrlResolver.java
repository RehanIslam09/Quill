package dev.quill.workers.ingestion;

/**
 * Resolves the clone URI for a GitHub repository full name (e.g. {@code owner/repo}).
 */
@FunctionalInterface
public interface RemoteUrlResolver {

    String resolveCloneUrl(String repositoryFullName);
}
