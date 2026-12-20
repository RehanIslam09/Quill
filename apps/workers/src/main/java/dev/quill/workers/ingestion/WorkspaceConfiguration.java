package dev.quill.workers.ingestion;

import dev.quill.engine.indexer.ast.JavaAstParser;
import dev.quill.engine.indexer.ast.JavaBatchAstExtractor;
import dev.quill.engine.indexer.ast.JavaParseLimits;
import dev.quill.engine.indexer.ast.treesitter.TreeSitterJavaAstParser;
import dev.quill.engine.indexer.symbol.AstToSemanticSymbolMapper;
import dev.quill.engine.indexer.discovery.FileContentHasher;
import dev.quill.engine.indexer.discovery.FileExclusionConfig;
import dev.quill.engine.indexer.discovery.FileLanguageDetector;
import dev.quill.engine.indexer.discovery.RepositoryFileScanner;
import dev.quill.engine.indexer.git.GitCredentialProvider;
import dev.quill.engine.indexer.git.GitRepositoryClient;
import dev.quill.engine.indexer.git.JGitRepositoryClient;
import dev.quill.engine.indexer.git.RemoteRepositoryValidator;
import dev.quill.engine.indexer.git.UnauthenticatedGitCredentialProvider;
import dev.quill.engine.indexer.git.WorkspacePathGuard;
import dev.quill.engine.indexer.workspace.FileChannelWorkspaceLockProvider;
import dev.quill.engine.indexer.workspace.RepositoryWorkspaceManager;
import dev.quill.engine.indexer.workspace.WorkspaceLockProvider;
import dev.quill.workers.ast.JavaAstExtractionConfig;
import java.nio.file.Path;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires workspace management and Git ingestion components for Quill workers.
 */
@Configuration
public class WorkspaceConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public RemoteRepositoryValidator remoteRepositoryValidator() {
        return new RemoteRepositoryValidator(false);
    }

    @Bean
    @ConditionalOnMissingBean
    public WorkspacePathGuard workspacePathGuard(
            @Value("${quill.workspace.root:${java.io.tmpdir}/quill-workspaces}") String workspaceRoot) {
        return new WorkspacePathGuard(Path.of(workspaceRoot));
    }

    @Bean
    @ConditionalOnMissingBean
    public GitCredentialProvider gitCredentialProvider() {
        return new UnauthenticatedGitCredentialProvider();
    }

    @Bean
    @ConditionalOnMissingBean
    public GitRepositoryClient gitRepositoryClient(RemoteRepositoryValidator validator) {
        return new JGitRepositoryClient(validator);
    }

    @Bean
    @ConditionalOnMissingBean
    public WorkspaceLockProvider workspaceLockProvider(WorkspacePathGuard pathGuard) {
        return new FileChannelWorkspaceLockProvider(pathGuard);
    }

    @Bean
    @ConditionalOnMissingBean
    public RepositoryWorkspaceManager repositoryWorkspaceManager(
            WorkspacePathGuard pathGuard,
            RemoteRepositoryValidator validator,
            GitRepositoryClient gitClient,
            GitCredentialProvider credentialProvider,
            WorkspaceLockProvider lockProvider,
            @Value("${quill.workspace.max-concurrent-operations:4}") int maxConcurrentOperations,
            @Value("${quill.workspace.lock-timeout-seconds:60}") long lockTimeoutSeconds) {
        return new RepositoryWorkspaceManager(
                pathGuard,
                validator,
                gitClient,
                credentialProvider,
                lockProvider,
                maxConcurrentOperations,
                Duration.ofSeconds(Math.max(1L, lockTimeoutSeconds)));
    }

    @Bean
    @ConditionalOnMissingBean
    public RepositoryFileScanner repositoryFileScanner(
            @Value("${quill.discovery.max-file-size-bytes:1048576}") long maxFileSizeBytes,
            @Value("${quill.discovery.respect-gitignore:true}") boolean respectGitIgnore) {
        var config = new FileExclusionConfig(
                maxFileSizeBytes, respectGitIgnore, java.util.Set.of(), java.util.Set.of());
        return new RepositoryFileScanner(new FileLanguageDetector(), new FileContentHasher(), config);
    }

    @Bean
    @ConditionalOnMissingBean
    public JavaAstParser javaAstParser() {
        return new TreeSitterJavaAstParser();
    }

    @Bean
    @ConditionalOnMissingBean
    public AstToSemanticSymbolMapper astToSemanticSymbolMapper() {
        return new AstToSemanticSymbolMapper();
    }

    @Bean
    @ConditionalOnMissingBean
    public JavaBatchAstExtractor javaBatchAstExtractor(JavaAstParser javaAstParser) {
        return new JavaBatchAstExtractor(javaAstParser);
    }

    @Bean
    @ConditionalOnMissingBean
    public JavaAstExtractionConfig javaAstExtractionConfig(
            @Value("${quill.ast.chunk-size:100}") int chunkSize,
            @Value("${quill.ast.max-file-size-bytes:1048576}") int maxFileSizeBytes,
            @Value("${quill.ast.max-traversal-depth:64}") int maxTraversalDepth,
            @Value("${quill.ast.max-declarations-per-file:2000}") int maxDeclarationsPerFile,
            @Value("${quill.ast.parse-timeout-millis:2000}") long parseTimeoutMillis,
            @Value("${quill.ast.max-concurrency:4}") int maxConcurrency,
            @Value("${quill.ast.max-pending-tasks:64}") int maxPendingTasks) {
        int boundedConcurrency = Math.max(1, Math.min(maxConcurrency, Runtime.getRuntime().availableProcessors()));
        var limits = new JavaParseLimits(
                maxFileSizeBytes,
                maxTraversalDepth,
                maxDeclarationsPerFile,
                parseTimeoutMillis,
                boundedConcurrency,
                maxPendingTasks);
        return new JavaAstExtractionConfig(chunkSize, limits);
    }

    @Bean
    @ConditionalOnMissingBean
    public RemoteUrlResolver remoteUrlResolver() {
        return fullName -> {
            if (fullName == null || !fullName.matches("^[a-zA-Z0-9_.-]+/[a-zA-Z0-9_.-]+$")) {
                throw new IllegalArgumentException("Invalid GitHub repository full name");
            }
            return "https://github.com/" + fullName + ".git";
        };
    }
}
