package dev.quill.workers.ast;

import dev.quill.engine.indexer.ast.BatchCancellationToken;
import dev.quill.engine.indexer.ast.BatchFileOutcome;
import dev.quill.engine.indexer.ast.BatchFileResult;
import dev.quill.engine.indexer.ast.BatchJavaParseResult;
import dev.quill.engine.indexer.ast.JavaAstChunkConsumer;
import dev.quill.engine.indexer.ast.JavaAstExtractionContext;
import dev.quill.engine.indexer.ast.JavaBatchAstExtractor;
import dev.quill.engine.indexer.ast.JavaParseLimits;
import dev.quill.engine.indexer.ast.JavaSourceInput;
import dev.quill.engine.indexer.ast.ParseStatus;
import dev.quill.engine.indexer.discovery.DiscoveredFile;
import dev.quill.engine.indexer.discovery.FileLanguage;
import dev.quill.engine.indexer.discovery.IndexabilityStatus;
import dev.quill.engine.indexer.discovery.RepositoryInventory;
import dev.quill.engine.indexer.git.RepositoryIngestionException;
import dev.quill.engine.indexer.git.RepositoryIngestionException.FailureKind;
import dev.quill.engine.indexer.git.WorkspacePathGuard;
import dev.quill.workers.ast.AstExtractionSummary.AstFileDiagnostic;
import dev.quill.workers.ingestion.RepositoryIngestionService.PrWorkspaceLease;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Worker-side orchestration service that reads eligible Java files while holding an active
 * {@link PrWorkspaceLease}, parses them in bounded chunks via {@link JavaBatchAstExtractor},
 * and delivers results in deterministic order to a {@link JavaAstChunkConsumer}.
 */
@Service
public class JavaAstExtractionService {

    private static final Logger LOG = LoggerFactory.getLogger(JavaAstExtractionService.class);

    private final JavaBatchAstExtractor batchExtractor;
    private final JavaAstExtractionConfig config;
    private final MeterRegistry meterRegistry;

    public JavaAstExtractionService(
            JavaBatchAstExtractor batchExtractor,
            JavaAstExtractionConfig config,
            MeterRegistry meterRegistry) {
        this.batchExtractor = Objects.requireNonNull(batchExtractor, "batchExtractor must not be null");
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
    }

    public AstExtractionSummary extract(
            UUID jobId,
            UUID repositoryVersionId,
            PrWorkspaceLease lease,
            RepositoryInventory inventory,
            JavaAstChunkConsumer consumer) {
        return extract(jobId, repositoryVersionId, lease, inventory, consumer, new BatchCancellationToken());
    }

    public AstExtractionSummary extract(
            UUID jobId,
            UUID repositoryVersionId,
            PrWorkspaceLease lease,
            RepositoryInventory inventory,
            JavaAstChunkConsumer consumer,
            BatchCancellationToken cancellationToken) {
        return extractInternal(jobId, repositoryVersionId, lease, inventory, consumer, cancellationToken, false);
    }

    public AstExtractionSummary extractWithReferences(
            UUID jobId,
            UUID repositoryVersionId,
            PrWorkspaceLease lease,
            RepositoryInventory inventory,
            JavaAstChunkConsumer consumer) {
        return extractWithReferences(
                jobId, repositoryVersionId, lease, inventory, consumer, new BatchCancellationToken());
    }

    public AstExtractionSummary extractWithReferences(
            UUID jobId,
            UUID repositoryVersionId,
            PrWorkspaceLease lease,
            RepositoryInventory inventory,
            JavaAstChunkConsumer consumer,
            BatchCancellationToken cancellationToken) {
        return extractInternal(
                jobId, repositoryVersionId, lease, inventory, consumer, cancellationToken, true);
    }

    private AstExtractionSummary extractInternal(
            UUID jobId,
            UUID repositoryVersionId,
            PrWorkspaceLease lease,
            RepositoryInventory inventory,
            JavaAstChunkConsumer consumer,
            BatchCancellationToken cancellationToken,
            boolean includeReferences) {
        Objects.requireNonNull(jobId, "jobId must not be null");
        Objects.requireNonNull(repositoryVersionId, "repositoryVersionId must not be null");
        Objects.requireNonNull(lease, "lease must not be null");
        Objects.requireNonNull(inventory, "inventory must not be null");
        Objects.requireNonNull(consumer, "consumer must not be null");
        Objects.requireNonNull(cancellationToken, "cancellationToken must not be null");

        if (!lease.isOpen()) {
            throw new IllegalStateException("PrWorkspaceLease must remain open throughout AST extraction");
        }

        Timer.Sample timerSample = Timer.start(meterRegistry);
        long startNanos = System.nanoTime();

        List<DiscoveredFile> eligibleJava = inventory.files().stream()
                .filter(f -> f.indexabilityStatus() == IndexabilityStatus.INDEXABLE)
                .filter(f -> f.language() == FileLanguage.JAVA)
                .toList();

        if (eligibleJava.isEmpty()) {
            long durationMs = elapsedMillis(startNanos);
            timerSample.stop(meterRegistry.timer("quill.ast.extraction.duration"));
            LOG.info("AST extraction skipped; no eligible Java files jobId={} totalDiscovered={}",
                    jobId, inventory.totalDiscovered());
            return new AstExtractionSummary(
                    inventory.totalDiscovered(), 0, 0, 0, 0, 0, 0, 0, 0, 0,
                    cancellationToken.isCancelled(), durationMs, List.of());
        }

        Path workspaceRoot = lease.workspaceLease().workspace().workspaceDirectory()
                .toAbsolutePath().normalize();
        var pathGuard = new WorkspacePathGuard(workspaceRoot);
        JavaParseLimits limits = config.parseLimits();
        int chunkSize = config.chunkSize();
        int totalChunks = (eligibleJava.size() + chunkSize - 1) / chunkSize;

        int submitted = 0;
        int parsedClean = 0;
        int parsedWithErrors = 0;
        int resourceLimited = 0;
        int failed = 0;
        int cancelled = 0;
        int batchesProcessed = 0;
        int consumerFailures = 0;
        List<AstFileDiagnostic> diagnostics = new ArrayList<>();

        try {
            for (int chunkIdx = 0; chunkIdx < totalChunks; chunkIdx++) {
                if (cancellationToken.isCancelled()) {
                    break;
                }
                if (!lease.isOpen()) {
                    throw new IllegalStateException("PrWorkspaceLease closed during AST extraction");
                }

                int from = chunkIdx * chunkSize;
                int to = Math.min(eligibleJava.size(), from + chunkSize);
                List<DiscoveredFile> slice = eligibleJava.subList(from, to);

                List<JavaSourceInput> inputs = new ArrayList<>(slice.size());
                List<BatchFileResult> preRejected = new ArrayList<>();

                for (DiscoveredFile df : slice) {
                    if (cancellationToken.isCancelled()) {
                        preRejected.add(new BatchFileResult(
                                df.relativePath(), BatchFileOutcome.CANCELLED, null, null, 0L,
                                "CANCELLED", "Cancelled before reading source"));
                        continue;
                    }
                    readFileOrReject(workspaceRoot, pathGuard, df, limits, inputs, preRejected);
                }

                List<BatchFileResult> chunkResults = new ArrayList<>(slice.size());
                if (!inputs.isEmpty()) {
                    submitted += inputs.size();
                    meterRegistry.counter("quill.ast.files.submitted").increment(inputs.size());
                    BatchJavaParseResult parsedBatch = includeReferences
                            ? batchExtractor.extractBatchWithReferences(inputs, limits, cancellationToken)
                            : batchExtractor.extractBatch(inputs, limits, cancellationToken);
                    chunkResults.addAll(parsedBatch.results());
                }
                chunkResults.addAll(preRejected);

                int cClean = 0;
                int cErrors = 0;
                int cLimits = 0;
                int cFailed = 0;
                int cCancelled = 0;

                for (BatchFileResult r : chunkResults) {
                    meterRegistry.counter("quill.ast.files.outcome", "outcome", r.outcome().name()).increment();
                    switch (r.outcome()) {
                        case PARSED -> {
                            parsedClean++;
                            cClean++;
                        }
                        case PARSED_WITH_ERRORS -> {
                            parsedWithErrors++;
                            cErrors++;
                            diagnostics.add(toDiagnostic(r));
                        }
                        case SKIPPED_OVERSIZED, SKIPPED_DEPTH_LIMIT, SKIPPED_DECLARATION_LIMIT, TIMED_OUT -> {
                            resourceLimited++;
                            cLimits++;
                            diagnostics.add(toDiagnostic(r));
                        }
                        case FAILED -> {
                            failed++;
                            cFailed++;
                            diagnostics.add(toDiagnostic(r));
                        }
                        case CANCELLED -> {
                            cancelled++;
                            cCancelled++;
                            diagnostics.add(toDiagnostic(r));
                        }
                    }
                }

                var context = new JavaAstExtractionContext(
                        inventory.repositoryId(),
                        repositoryVersionId,
                        inventory.commitSha(),
                        chunkIdx,
                        totalChunks);

                var handoffBatch = new BatchJavaParseResult(
                        chunkResults.size(),
                        cClean,
                        cErrors,
                        cFailed,
                        0,
                        cCancelled,
                        cLimits,
                        0L,
                        chunkResults);

                try {
                    consumer.accept(context, handoffBatch);
                    batchesProcessed++;
                    meterRegistry.counter("quill.ast.batches.processed").increment();
                } catch (RuntimeException ex) {
                    consumerFailures++;
                    meterRegistry.counter("quill.ast.consumer.failures").increment();
                    LOG.error("AST chunk consumer failed jobId={} chunk={}/{} error={}",
                            jobId, chunkIdx + 1, totalChunks, ex.getClass().getSimpleName());
                    throw new AstConsumerException(
                            "CONSUMER_FAILED",
                            "AST chunk consumer failed at chunk " + chunkIdx,
                            ex);
                }
            }
        } finally {
            timerSample.stop(meterRegistry.timer("quill.ast.extraction.duration"));
        }

        long durationMs = elapsedMillis(startNanos);
        LOG.info("AST extraction finished jobId={} javaFiles={} batches={} parsed={} errors={} "
                        + "limited={} failed={} cancelled={} ms={}",
                jobId, eligibleJava.size(), batchesProcessed, parsedClean, parsedWithErrors,
                resourceLimited, failed, cancelled, durationMs);

        return new AstExtractionSummary(
                inventory.totalDiscovered(),
                eligibleJava.size(),
                submitted,
                parsedClean,
                parsedWithErrors,
                resourceLimited,
                failed,
                cancelled,
                batchesProcessed,
                consumerFailures,
                cancellationToken.isCancelled(),
                durationMs,
                diagnostics);
    }

    private static void readFileOrReject(
            Path workspaceRoot,
            WorkspacePathGuard pathGuard,
            DiscoveredFile df,
            JavaParseLimits limits,
            List<JavaSourceInput> inputs,
            List<BatchFileResult> preRejected) {
        Path candidate;
        try {
            candidate = resolveContainedRelativePath(workspaceRoot, pathGuard, df.relativePath());
        } catch (RepositoryIngestionException ex) {
            preRejected.add(new BatchFileResult(
                    df.relativePath(), BatchFileOutcome.FAILED, null, ParseStatus.FAILED, 0L,
                    "PATH_SECURITY_VIOLATION", ex.getMessage()));
            return;
        }

        if (Files.isSymbolicLink(candidate) || !Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
            preRejected.add(new BatchFileResult(
                    df.relativePath(), BatchFileOutcome.FAILED, null, ParseStatus.FAILED, 0L,
                    "SYMLINK_OR_MISSING", "File is missing or is a symbolic link"));
            return;
        }

        try {
            long actualSize = Files.size(candidate);
            if (actualSize > limits.maxFileSizeBytes()) {
                preRejected.add(new BatchFileResult(
                        df.relativePath(), BatchFileOutcome.SKIPPED_OVERSIZED, null,
                        ParseStatus.SKIPPED_RESOURCE_LIMIT, 0L,
                        "OVERSIZED_FILE", "File exceeds maxFileSizeBytes=" + limits.maxFileSizeBytes()));
                return;
            }
            byte[] bytes = Files.readAllBytes(candidate);
            if (bytes.length > limits.maxFileSizeBytes()) {
                preRejected.add(new BatchFileResult(
                        df.relativePath(), BatchFileOutcome.SKIPPED_OVERSIZED, null,
                        ParseStatus.SKIPPED_RESOURCE_LIMIT, 0L,
                        "OVERSIZED_FILE", "File exceeds maxFileSizeBytes=" + limits.maxFileSizeBytes()));
                return;
            }
            inputs.add(new JavaSourceInput(df.relativePath(), df.contentHash(), bytes));
        } catch (IOException ex) {
            preRejected.add(new BatchFileResult(
                    df.relativePath(), BatchFileOutcome.FAILED, null, ParseStatus.FAILED, 0L,
                    "IO_ERROR", "Failed reading file bytes"));
        }
    }

    private static Path resolveContainedRelativePath(
            Path workspaceRoot, WorkspacePathGuard pathGuard, String relativePath) {
        if (relativePath == null || relativePath.isBlank() || relativePath.startsWith("/")) {
            throw new RepositoryIngestionException(
                    FailureKind.PATH_SECURITY_VIOLATION, "Invalid repository-relative path");
        }
        String normalized = relativePath.replace('\\', '/');
        for (String seg : normalized.split("/")) {
            if ("..".equals(seg) || seg.isEmpty()) {
                throw new RepositoryIngestionException(
                        FailureKind.PATH_SECURITY_VIOLATION, "Path traversal segment rejected");
            }
        }
        Path candidate = workspaceRoot.resolve(normalized).normalize();
        pathGuard.assertStrictlyInsideRoot(candidate);
        return candidate;
    }

    private static AstFileDiagnostic toDiagnostic(BatchFileResult r) {
        return new AstFileDiagnostic(r.filePath(), r.outcome(), r.errorCategory(), r.diagnosticMessage());
    }

    private static long elapsedMillis(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }
}
