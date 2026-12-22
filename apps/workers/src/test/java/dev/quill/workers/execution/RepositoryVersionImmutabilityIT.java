package dev.quill.workers.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.quill.engine.graph.model.DependencyEdgeType;
import dev.quill.engine.graph.resolution.FileResolutionResult;
import dev.quill.engine.graph.resolution.ReferenceResolution;
import dev.quill.engine.graph.resolution.ResolutionMethod;
import dev.quill.engine.graph.resolution.ResolutionStatus;
import dev.quill.engine.graph.resolution.ResolutionSummary;
import dev.quill.engine.indexer.ast.JavaDeclarationKind;
import dev.quill.engine.indexer.ast.ParseProvenance;
import dev.quill.engine.indexer.ast.ParseStatus;
import dev.quill.engine.indexer.ast.SourceSpan;
import dev.quill.engine.indexer.ast.reference.ReferenceKind;
import dev.quill.engine.indexer.discovery.DiscoveredFile;
import dev.quill.engine.indexer.discovery.ExclusionReason;
import dev.quill.engine.indexer.discovery.FileCategory;
import dev.quill.engine.indexer.discovery.FileLanguage;
import dev.quill.engine.indexer.discovery.IndexabilityStatus;
import dev.quill.engine.indexer.git.RemoteRepositoryValidator;
import dev.quill.engine.indexer.symbol.SemanticSymbol;
import dev.quill.workers.AbstractWorkersPostgresIntegrationTest;
import dev.quill.workers.ingestion.RemoteUrlResolver;
import dev.quill.workers.persistence.WorkerFileInventoryRepository;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.ReindexMode;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionAcquisitionOutcome;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionAcquisitionResult;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionFencingContext;
import dev.quill.workers.persistence.WorkerJobRepository;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;
import dev.quill.workers.persistence.WorkerReferencePersistenceRepository;
import dev.quill.workers.persistence.WorkerSymbolPersistenceRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.ActiveProfiles;

/**
 * Integration tests proving repository-version immutability, concurrency coordination,
 * explicit retry semantics, and stale-worker fencing against real PostgreSQL.
 */
@SpringBootTest
@ActiveProfiles("test")
class RepositoryVersionImmutabilityIT extends AbstractWorkersPostgresIntegrationTest {

    @TempDir
    static Path tempDir;

    static Path localRemoteRepo;
    static String commitOneSha;
    static String commitTwoSha;

    @BeforeAll
    static void createLocalGitRepo() throws Exception {
        localRemoteRepo = tempDir.resolve("immutability-remote.git");
        Path work = tempDir.resolve("immutability-work");
        Files.createDirectories(work);
        try (Git bare = Git.init().setBare(true).setDirectory(localRemoteRepo.toFile()).call()) {
            assertThat(bare.getRepository().isBare()).isTrue();
        }
        try (Git git = Git.init().setDirectory(work.toFile()).call()) {
            Path pkg = work.resolve("src/main/java/com/acme");
            Files.createDirectories(pkg);
            Files.writeString(pkg.resolve("Helper.java"), """
                    package com.acme;
                    public class Helper {
                        public String tag() {
                            return "v1";
                        }
                    }
                    """);
            Files.writeString(pkg.resolve("App.java"), """
                    package com.acme;
                    public class App {
                        private final Helper helper = new Helper();
                        public String run() {
                            return helper.tag();
                        }
                    }
                    """);
            git.add().addFilepattern(".").call();
            commitOneSha = git.commit().setMessage("commit-one").setAuthor("dev", "dev@quill.dev").call()
                    .getId().name();

            Files.writeString(pkg.resolve("Extra.java"), """
                    package com.acme;
                    public class Extra {
                        public int count() {
                            return 42;
                        }
                    }
                    """);
            git.add().addFilepattern(".").call();
            commitTwoSha = git.commit().setMessage("commit-two").setAuthor("dev", "dev@quill.dev").call()
                    .getId().name();
            git.push().setRemote(localRemoteRepo.toUri().toString()).setPushAll().call();
        }
    }

    @TestConfiguration
    static class LocalGitResolverConfig {
        @Bean
        @Primary
        RemoteRepositoryValidator testValidator() {
            return new RemoteRepositoryValidator(true);
        }

        @Bean
        @Primary
        RemoteUrlResolver testRemoteUrlResolver() {
            return fullName -> localRemoteRepo.toUri().toString();
        }
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private WorkerJobExecutor workerJobExecutor;

    @Autowired
    private WorkerFileInventoryRepository inventoryRepository;

    @Autowired
    private WorkerJobRepository workerJobRepository;

    @Autowired
    private WorkerSymbolPersistenceRepository symbolPersistenceRepository;

    @Autowired
    private WorkerReferencePersistenceRepository referencePersistenceRepository;

    @Autowired
    private MeterRegistry meterRegistry;

    private UUID repositoryId;
    private UUID pullRequestId;

    @BeforeEach
    void setUp() {
        jdbcTemplate.update("DELETE FROM analysis_jobs");
        jdbcTemplate.update("DELETE FROM pull_requests");
        jdbcTemplate.update("DELETE FROM repositories");

        UUID installationId = jdbcTemplate.queryForObject(
                "INSERT INTO github_installations (github_installation_id, account_login, account_type, status) "
                        + "VALUES (?, 'immutability-org', 'ORGANIZATION', 'ACTIVE') RETURNING id",
                UUID.class, System.nanoTime());

        String repoName = "immutability-repo-" + System.nanoTime();
        repositoryId = jdbcTemplate.queryForObject(
                "INSERT INTO repositories (installation_id, github_repo_id, owner, name, full_name, "
                        + "default_branch, is_private, status) "
                        + "VALUES (?, ?, 'immutability-org', ?, ?, 'main', false, 'ACTIVE') RETURNING id",
                UUID.class, installationId, System.nanoTime(), repoName, "immutability-org/" + repoName);

        pullRequestId = jdbcTemplate.queryForObject(
                "INSERT INTO pull_requests (repository_id, github_pr_number, title, author, base_branch, "
                        + "head_branch, state) "
                        + "VALUES (?, 1, 'Immutability test PR', 'alice', 'main', 'feat/immutable', 'OPEN') "
                        + "RETURNING id",
                UUID.class, repositoryId);
    }

    @Test
    void shouldKeepReadyVersionImmutableAndReuseAcrossIndexAndAnalyzeJobs() {
        UUID v1 = insertVersion(commitOneSha, "PENDING");
        UUID indexJob1 = insertIndexJob(v1, commitOneSha, "idx-1-" + UUID.randomUUID());

        assertThat(workerJobExecutor.processNextAvailableJob()).isTrue();
        assertThat(jobStatus(indexJob1)).isEqualTo("COMPLETED");
        assertThat(versionStatus(v1)).isEqualTo("READY");

        Instant originalIndexedAt = versionIndexedAt(v1);
        assertThat(originalIndexedAt).isNotNull();
        List<UUID> originalFileIds = fileIds(v1);
        List<UUID> originalSymbolIds = symbolIds(v1);
        int originalRefCount = referenceCount(v1);
        int originalEdgeCount = edgeCount(v1);
        assertThat(originalFileIds).hasSize(2);
        assertThat(originalSymbolIds).isNotEmpty();

        // Scenario 1, 2, 3, 5: first ANALYZE_PR on identical commit reuses READY version without
        // mutating v1, while acquiring workspace once to compute and persist the PR change set;
        // a second ANALYZE_PR for the same revision reuses both READY v1 and change set with 0 clones.
        UUID prRevision1 = insertPrRevision(commitTwoSha, commitOneSha, 1);
        UUID analyzeJob = insertAnalyzePrJob(prRevision1, commitOneSha, "pr-reuse-" + UUID.randomUUID());

        assertThat(workerJobExecutor.processNextAvailableJob()).isTrue();
        assertThat(jobStatus(analyzeJob)).isEqualTo("COMPLETED");
        assertThat(jobLinkedVersionId(analyzeJob)).isEqualTo(v1);
        assertThat(versionStatus(v1)).isEqualTo("READY");
        assertThat(versionIndexedAt(v1)).isEqualTo(originalIndexedAt);
        assertThat(fileIds(v1)).isEqualTo(originalFileIds);
        assertThat(symbolIds(v1)).isEqualTo(originalSymbolIds);
        assertThat(referenceCount(v1)).isEqualTo(originalRefCount);
        assertThat(edgeCount(v1)).isEqualTo(originalEdgeCount);

        UUID analyzeJobSecond = insertAnalyzePrJob(prRevision1, commitOneSha, "pr-reuse-2-" + UUID.randomUUID());
        double acquireBeforeZeroClone = meterRegistry.counter("quill.workspace.acquire.attempts").count();
        assertThat(workerJobExecutor.processNextAvailableJob()).isTrue();
        assertThat(meterRegistry.counter("quill.workspace.acquire.attempts").count())
                .isEqualTo(acquireBeforeZeroClone);
        assertThat(jobStatus(analyzeJobSecond)).isEqualTo("COMPLETED");

        // Scenario 5: subsequent INDEX_REPOSITORY on identical READY version also reuses without resetting
        UUID indexJob2 = insertIndexJob(v1, commitOneSha, "idx-2-" + UUID.randomUUID());
        assertThat(workerJobExecutor.processNextAvailableJob()).isTrue();
        assertThat(jobStatus(indexJob2)).isEqualTo("COMPLETED");
        assertThat(versionStatus(v1)).isEqualTo("READY");
        assertThat(versionIndexedAt(v1)).isEqualTo(originalIndexedAt);
        assertThat(fileIds(v1)).isEqualTo(originalFileIds);
        assertThat(symbolIds(v1)).isEqualTo(originalSymbolIds);

        // Scenario 5 (reverse order) & Scenario 8 (distinct SHAs remain isolated):
        // ANALYZE_PR creates & indexes commitTwoSha -> READY, then INDEX_REPOSITORY reuses it.
        UUID prRevision2 = insertPrRevision(commitOneSha, commitTwoSha, 2);
        UUID analyzeCommitTwo = insertAnalyzePrJob(prRevision2, commitTwoSha, "pr-c2-" + UUID.randomUUID());
        assertThat(workerJobExecutor.processNextAvailableJob()).isTrue();
        assertThat(jobStatus(analyzeCommitTwo)).isEqualTo("COMPLETED");

        UUID v2 = jobLinkedVersionId(analyzeCommitTwo);
        assertThat(v2).isNotNull().isNotEqualTo(v1);
        assertThat(versionStatus(v2)).isEqualTo("READY");
        assertThat(fileIds(v2)).hasSize(3);
        Instant v2IndexedAt = versionIndexedAt(v2);

        UUID indexCommitTwo = insertIndexJob(v2, commitTwoSha, "idx-c2-" + UUID.randomUUID());
        assertThat(workerJobExecutor.processNextAvailableJob()).isTrue();
        assertThat(jobStatus(indexCommitTwo)).isEqualTo("COMPLETED");
        assertThat(versionStatus(v2)).isEqualTo("READY");
        assertThat(versionIndexedAt(v2)).isEqualTo(v2IndexedAt);
    }

    @Test
    void shouldCoordinateConcurrentAcquisitionsAndDeferCompetingJobWithoutConsumingAttempts()
            throws Exception {
        UUID concurrentVersionId = insertVersion(commitOneSha, "PENDING");
        UUID pr2 = insertPullRequest(2, "Second PR on same head");
        UUID revA = insertPrRevision(pullRequestId, commitTwoSha, commitOneSha, 1);
        UUID revB = insertPrRevision(pr2, commitTwoSha, commitOneSha, 1);
        UUID jobA = insertRunningAnalyzePrJob(revA, commitOneSha, "worker-a", 1, 300);
        UUID jobB = insertRunningAnalyzePrJob(revB, commitOneSha, "worker-b", 1, 300);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<VersionAcquisitionResult> f1 = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return inventoryRepository.acquireOrReuseVersionForIndexing(
                        repositoryId,
                        commitOneSha,
                        new VersionFencingContext(jobA, "worker-a", 1),
                        ReindexMode.NORMAL_REUSE);
            });
            Future<VersionAcquisitionResult> f2 = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return inventoryRepository.acquireOrReuseVersionForIndexing(
                        repositoryId,
                        commitOneSha,
                        new VersionFencingContext(jobB, "worker-b", 1),
                        ReindexMode.NORMAL_REUSE);
            });

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            VersionAcquisitionResult r1 = f1.get(10, TimeUnit.SECONDS);
            VersionAcquisitionResult r2 = f2.get(10, TimeUnit.SECONDS);

            List<VersionAcquisitionOutcome> outcomes = List.of(r1.outcome(), r2.outcome());
            assertThat(outcomes).containsExactlyInAnyOrder(
                    VersionAcquisitionOutcome.ACQUIRED_FOR_INDEXING,
                    VersionAcquisitionOutcome.CONCURRENT_INDEXING_IN_PROGRESS);
            assertThat(versionStatus(concurrentVersionId)).isEqualTo("INDEXING");
        } finally {
            pool.shutdownNow();
        }

        // Now enqueue a PENDING INDEX_REPOSITORY job while active RUNNING owner holds the lock.
        // WorkerJobExecutor must defer it cleanly without consuming an attempt or failing the version.
        UUID deferredJobId = insertIndexJob(
                concurrentVersionId, commitOneSha, "deferred-idx-" + UUID.randomUUID());
        Instant beforeIndexDeferral = databaseClockTimestamp();
        assertThat(workerJobExecutor.processNextAvailableJob()).isTrue();

        assertThat(jobStatus(deferredJobId)).isEqualTo("PENDING");
        assertThat(jobAttemptCount(deferredJobId)).isEqualTo(0);
        assertThat(jobNextAttemptAt(deferredJobId)).isAfter(beforeIndexDeferral);
        assertThat(versionStatus(concurrentVersionId)).isEqualTo("INDEXING");

        // Competing ANALYZE_PR job must ALSO defer before cloning/acquiring a Git workspace.
        UUID pr3 = insertPullRequest(3, "Third PR competing during active indexing");
        UUID rev3 = insertPrRevision(pr3, commitTwoSha, commitOneSha, 1);
        UUID deferredPrJobId = insertAnalyzePrJob(rev3, commitOneSha, "deferred-pr-" + UUID.randomUUID());
        jdbcTemplate.update(
                "UPDATE analysis_jobs SET created_at = now() - interval '10 seconds' WHERE id = ?",
                deferredPrJobId);
        double acquireBeforePrDeferral = meterRegistry.counter("quill.workspace.acquire.attempts").count();
        Instant beforePrDeferral = databaseClockTimestamp();

        assertThat(workerJobExecutor.processNextAvailableJob()).isTrue();
        assertThat(meterRegistry.counter("quill.workspace.acquire.attempts").count())
                .isEqualTo(acquireBeforePrDeferral);
        assertThat(jobStatus(deferredPrJobId)).isEqualTo("PENDING");
        assertThat(jobAttemptCount(deferredPrJobId)).isEqualTo(0);
        assertThat(jobNextAttemptAt(deferredPrJobId)).isAfter(beforePrDeferral);
        assertThat(versionStatus(concurrentVersionId)).isEqualTo("INDEXING");
    }

    @Test
    void shouldRejectStaleWorkerMutationsAfterLeaseLossOrFreshCompletion() {
        UUID v1 = insertVersion(commitOneSha, "INDEXING");
        UUID staleJobId = insertExpiredRunningJob(v1, commitOneSha, "worker-stale", 1);
        UUID freshJobId = insertIndexJob(v1, commitOneSha, "fresh-idx-" + UUID.randomUUID());

        // Simulate stale worker losing ownership while fresh job is running (PENDING/RUNNING)
        UUID runningFreshId = insertRunningJob(v1, commitOneSha, "worker-fresh", 1, 300);
        VersionFencingContext staleFencing = new VersionFencingContext(staleJobId, "worker-stale", 1);

        assertThatThrownBy(() -> inventoryRepository.upsertDiscoveredFiles(v1, List.of(), staleFencing))
                .isInstanceOf(JobOwnershipLostException.class);
        assertThatThrownBy(() -> inventoryRepository.markVersionPartial(v1, staleFencing))
                .isInstanceOf(JobOwnershipLostException.class);

        // Complete the fresh job cleanly and verify READY snapshot protection against stale worker
        jdbcTemplate.update("DELETE FROM analysis_jobs WHERE id = ?", runningFreshId);
        assertThat(workerJobExecutor.processNextAvailableJob()).isTrue();
        assertThat(jobStatus(freshJobId)).isEqualTo("COMPLETED");
        assertThat(versionStatus(v1)).isEqualTo("READY");
        Instant freshIndexedAt = versionIndexedAt(v1);

        assertThatThrownBy(() -> inventoryRepository.markVersionReady(v1, staleFencing))
                .isInstanceOf(JobOwnershipLostException.class);
        assertThatThrownBy(() -> inventoryRepository.markVersionPartial(v1, staleFencing))
                .isInstanceOf(JobOwnershipLostException.class);

        jdbcTemplate.update("UPDATE analysis_jobs SET status = 'FAILED' WHERE id = ?", staleJobId);
        assertThat(inventoryRepository.markVersionFailedForTerminalJob(v1, staleJobId, "worker-stale", 1))
                .isFalse();
        assertThat(versionStatus(v1)).isEqualTo("READY");
        assertThat(versionIndexedAt(v1)).isEqualTo(freshIndexedAt);
    }

    @Test
    void shouldNeverDowngradeReadyVersionWhenNewJobFails() {
        UUID readyVersionId = insertVersion(commitOneSha, "PENDING");
        UUID initialJobId = insertIndexJob(readyVersionId, commitOneSha, "ready-init-" + UUID.randomUUID());
        assertThat(workerJobExecutor.processNextAvailableJob()).isTrue();
        assertThat(versionStatus(readyVersionId)).isEqualTo("READY");
        Instant indexedAt = versionIndexedAt(readyVersionId);

        // Linked ANALYZE_PR job targeting a missing Git SHA fails permanently (REVISION_NOT_FOUND),
        // yet MUST NOT downgrade the pre-linked READY repository_versions row.
        String missingSha = "f".repeat(40);
        UUID prRevision = insertPrRevision(commitOneSha, missingSha, 1);
        UUID failingJobId = insertAnalyzePrJobWithVersion(
                prRevision, readyVersionId, missingSha, "failing-pr-" + UUID.randomUUID());

        assertThat(workerJobExecutor.processNextAvailableJob()).isTrue();
        assertThat(jobStatus(failingJobId)).isEqualTo("FAILED");
        assertThat(versionStatus(readyVersionId)).isEqualTo("READY");
        assertThat(versionIndexedAt(readyVersionId)).isEqualTo(indexedAt);
    }

    @Test
    void shouldProtectPartialAndFailedVersionsUntilExplicitReindex() {
        // PARTIAL must be preserved on normal reuse
        UUID partialVersionId = insertVersion(commitOneSha, "PARTIAL");
        UUID partialPrRevision = insertPrRevision(commitTwoSha, commitOneSha, 1);
        UUID partialAnalyzeJob = insertAnalyzePrJob(
                partialPrRevision, commitOneSha, "partial-reuse-" + UUID.randomUUID());

        assertThat(workerJobExecutor.processNextAvailableJob()).isTrue();
        assertThat(jobStatus(partialAnalyzeJob)).isEqualTo("COMPLETED");
        assertThat(jobLinkedVersionId(partialAnalyzeJob)).isEqualTo(partialVersionId);
        assertThat(versionStatus(partialVersionId)).isEqualTo("PARTIAL");

        // FAILED must not be silently reset under normal reuse
        UUID failedVersionId = insertVersion(commitTwoSha, "FAILED");
        UUID failedIndexJob = insertIndexJob(
                failedVersionId, commitTwoSha, "failed-no-reset-" + UUID.randomUUID());

        assertThat(workerJobExecutor.processNextAvailableJob()).isTrue();
        assertThat(jobStatus(failedIndexJob)).isEqualTo("FAILED");
        assertThat(versionStatus(failedVersionId)).isEqualTo("FAILED");

        // Controlled explicit reindex resets FAILED -> PENDING and lets next job succeed -> READY
        assertThat(inventoryRepository.requestExplicitReindex(failedVersionId)).isTrue();
        assertThat(versionStatus(failedVersionId)).isEqualTo("PENDING");

        UUID retryJobId = insertIndexJob(
                failedVersionId, commitTwoSha, "explicit-retry-" + UUID.randomUUID());
        assertThat(workerJobExecutor.processNextAvailableJob()).isTrue();
        assertThat(jobStatus(retryJobId)).isEqualTo("COMPLETED");
        assertThat(versionStatus(failedVersionId)).isEqualTo("READY");

        // PARTIAL versions reject explicit reindex while an active RUNNING owner holds the lock,
        // and transition PARTIAL -> PENDING -> READY once unowned and explicitly retried.
        UUID activeOwner = insertRunningJob(partialVersionId, commitOneSha, "active-partial", 1, 300);
        assertThatThrownBy(() -> inventoryRepository.requestExplicitReindex(partialVersionId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("active job");
        jdbcTemplate.update("DELETE FROM analysis_jobs WHERE id = ?", activeOwner);

        assertThat(inventoryRepository.requestExplicitReindex(partialVersionId)).isTrue();
        assertThat(versionStatus(partialVersionId)).isEqualTo("PENDING");
        UUID partialRetryJob = insertIndexJob(
                partialVersionId, commitOneSha, "partial-retry-" + UUID.randomUUID());
        assertThat(workerJobExecutor.processNextAvailableJob()).isTrue();
        assertThat(jobStatus(partialRetryJob)).isEqualTo("COMPLETED");
        assertThat(versionStatus(partialVersionId)).isEqualTo("READY");

        // READY versions reject explicit reindex reset
        assertThatThrownBy(() -> inventoryRepository.requestExplicitReindex(failedVersionId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("immutable");
    }

    @Test
    void shouldRejectStaleSymbolReferenceAndEdgePersistenceAfterOwnershipTransfer() {
        UUID v1 = insertVersion(commitOneSha, "INDEXING");
        UUID jobId = insertExpiredRunningJobWithRetryCapacity(v1, commitOneSha, "worker-a", 1, 3);

        // Seed existing valid file, symbols, reference, and dependency edge owned before expiration
        UUID helperFileId = insertFile(v1, "src/main/java/com/acme/Helper.java", "h1");
        UUID appFileId = insertFile(v1, "src/main/java/com/acme/App.java", "h2");
        UUID helperSymId = insertSymbol(
                v1, helperFileId, "java:v1:CLASS:com.acme.Helper", "com.acme.Helper", "Helper");
        UUID appSymId = insertSymbol(
                v1, appFileId, "java:v1:CLASS:com.acme.App", "com.acme.App", "App");
        jdbcTemplate.update(
                "INSERT INTO symbol_references (repository_version_id, source_file_id, source_symbol_id, "
                        + "target_symbol_id, reference_key, reference_kind, candidate_target_name, "
                        + "resolution_status, resolution_method, start_byte, end_byte, start_line, end_line, "
                        + "start_column, end_column, attribution_status, provenance) "
                        + "VALUES (?, ?, ?, ?, 'existing-ref-1', 'TYPE_REF', 'Helper', 'RESOLVED', "
                        + "'SAME_PACKAGE', 10, 16, 2, 2, 4, 10, 'ATTRIBUTED', 'TREE_SITTER')",
                v1, appFileId, appSymId, helperSymId);
        jdbcTemplate.update(
                "INSERT INTO dependency_edges (repository_version_id, source_symbol_id, target_symbol_id, "
                        + "edge_type, provenance, confidence) "
                        + "VALUES (?, ?, ?, 'DEPENDS_ON', 'TREE_SITTER', 0.95)",
                v1, appSymId, helperSymId);

        // Clock-based expiration check rejects stale Worker A even before Worker B reclaims
        VersionFencingContext staleFencing = new VersionFencingContext(jobId, "worker-a", 1);
        assertThatThrownBy(() -> inventoryRepository.upsertDiscoveredFiles(v1, List.of(), staleFencing))
                .isInstanceOf(JobOwnershipLostException.class)
                .hasMessageContaining("expired");

        // Worker B reclaims the expired job with attempt_count = 2
        Optional<ClaimedWorkerJob> reclaimed = workerJobRepository.claimNextJob("worker-b", Duration.ofSeconds(30));
        assertThat(reclaimed).isPresent();
        assertThat(reclaimed.get().id()).isEqualTo(jobId);
        assertThat(reclaimed.get().attemptCount()).isEqualTo(2);

        // Worker A attempts every mutation using old attempt_count = 1 -> ALL must fail cleanly
        DiscoveredFile replacementFile = new DiscoveredFile(
                "src/main/java/com/acme/New.java", "src/main/java/com/acme/New.java", "java",
                FileLanguage.JAVA, FileCategory.SOURCE_CODE, 20L, "stalehash", 1,
                false, false, false, false, ExclusionReason.NONE, IndexabilityStatus.INDEXABLE);
        assertThatThrownBy(() -> inventoryRepository.upsertDiscoveredFiles(
                v1, List.of(replacementFile), staleFencing))
                .isInstanceOf(JobOwnershipLostException.class);

        SemanticSymbol staleSym = sampleClassSymbol(
                "java:v1:CLASS:com.acme.Stale", "com.acme.Stale", "Stale",
                "src/main/java/com/acme/App.java");
        assertThatThrownBy(() -> symbolPersistenceRepository.persistChunkSymbols(
                v1, Map.of("src/main/java/com/acme/App.java", List.of(staleSym)), Set.of(), staleFencing))
                .isInstanceOf(JobOwnershipLostException.class);

        List<ReferenceResolution> staleResList = List.of(new ReferenceResolution(
                "src/main/java/com/acme/App.java",
                "java:v1:CLASS:com.acme.App",
                ReferenceKind.CALL,
                "Helper",
                null,
                0,
                "java:v1:CLASS:com.acme.Helper",
                null,
                ResolutionStatus.RESOLVED,
                ResolutionMethod.SAME_PACKAGE,
                List.of("java:v1:CLASS:com.acme.Helper"),
                new SourceSpan(1, 1, 0, 10, 10, 20),
                null));
        FileResolutionResult staleRefRes = new FileResolutionResult(
                v1.toString(),
                "src/main/java/com/acme/App.java",
                staleResList,
                ResolutionSummary.fromResolutions(staleResList));
        assertThatThrownBy(() -> referencePersistenceRepository.replaceVersionReferencesAndEdges(
                v1, List.of(staleRefRes), "TREE_SITTER", staleFencing))
                .isInstanceOf(JobOwnershipLostException.class);

        assertThatThrownBy(() -> inventoryRepository.markVersionReady(v1, staleFencing))
                .isInstanceOf(JobOwnershipLostException.class);
        assertThatThrownBy(() -> inventoryRepository.markVersionPartial(v1, staleFencing))
                .isInstanceOf(JobOwnershipLostException.class);
        assertThat(inventoryRepository.markVersionFailedForTerminalJob(v1, jobId, "worker-a", 1))
                .isFalse();

        // Existing valid files, symbols, references, and edges must remain completely intact
        assertThat(fileIds(v1)).containsExactlyInAnyOrder(appFileId, helperFileId);
        assertThat(symbolIds(v1)).containsExactlyInAnyOrder(appSymId, helperSymId);
        assertThat(referenceCount(v1)).isEqualTo(1);
        assertThat(edgeCount(v1)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT reference_key FROM symbol_references WHERE repository_version_id = ?",
                String.class, v1)).isEqualTo("existing-ref-1");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT edge_type FROM dependency_edges WHERE repository_version_id = ?",
                String.class, v1)).isEqualTo(DependencyEdgeType.DEPENDS_ON.name());
        assertThat(versionStatus(v1)).isEqualTo("INDEXING");
    }

    @Test
    void shouldPreventSimultaneousReclaimWhileProtectedTransactionHoldsRowLockAcrossLeaseExpiry()
            throws Exception {
        UUID v1 = insertVersion(commitOneSha, "INDEXING");
        insertFile(v1, "src/main/java/com/acme/App.java", "h-race");
        UUID jobId = jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, repository_version_id, job_type, target_sha, "
                        + "idempotency_key, status, worker_id, attempt_count, max_attempts, lease_expires_at) "
                        + "VALUES (?, ?, 'INDEX_REPOSITORY', ?, ?, 'RUNNING', 'worker-a', 1, 3, "
                        + "clock_timestamp() + interval '500 milliseconds') RETURNING id",
                UUID.class, repositoryId, v1, commitOneSha, "race-" + UUID.randomUUID());

        VersionFencingContext workerAFencing = new VersionFencingContext(jobId, "worker-a", 1);
        SemanticSymbol legitimateSym = sampleClassSymbol(
                "java:v1:CLASS:com.acme.App", "com.acme.App", "App", "src/main/java/com/acme/App.java");

        CountDownLatch workerAInsideProtectedTx = new CountDownLatch(1);
        CountDownLatch allowWorkerACommit = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (Connection connA = dataSource.getConnection();
                Connection connB = dataSource.getConnection()) {
            connA.setAutoCommit(false);
            JdbcTemplate jdbcA = new JdbcTemplate(new SingleConnectionDataSource(connA, true));
            var inventoryA = new WorkerFileInventoryRepository(jdbcA);
            var symbolRepoA = new WorkerSymbolPersistenceRepository(jdbcA, inventoryA);

            JdbcTemplate jdbcB = new JdbcTemplate(new SingleConnectionDataSource(connB, true));
            var jobRepoB = new WorkerJobRepository(jdbcB);

            Future<?> workerATx = executor.submit(() -> {
                symbolRepoA.persistChunkSymbols(
                        v1,
                        Map.of("src/main/java/com/acme/App.java", List.of(legitimateSym)),
                        Set.of(),
                        workerAFencing);
                workerAInsideProtectedTx.countDown();
                try {
                    assertThat(allowWorkerACommit.await(10, TimeUnit.SECONDS)).isTrue();
                    connA.commit();
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            });

            assertThat(workerAInsideProtectedTx.await(5, TimeUnit.SECONDS)).isTrue();

            // Wait until Worker A's lease genuinely expires in PostgreSQL wall-clock time
            long deadline = System.currentTimeMillis() + 5_000L;
            while (System.currentTimeMillis() < deadline) {
                Boolean expired = jdbcB.queryForObject(
                        "SELECT lease_expires_at < clock_timestamp() FROM analysis_jobs WHERE id = ?",
                        Boolean.class, jobId);
                if (Boolean.TRUE.equals(expired)) {
                    break;
                }
                Thread.sleep(50L);
            }
            Boolean expired = jdbcB.queryForObject(
                    "SELECT lease_expires_at < clock_timestamp() FROM analysis_jobs WHERE id = ?",
                    Boolean.class, jobId);
            assertThat(expired).isTrue();

            // While Worker A holds FOR UPDATE inside its open protected TX, Worker B MUST NOT reclaim
            Optional<ClaimedWorkerJob> reclaimDuringLock = jobRepoB.claimNextJob(
                    "worker-b", Duration.ofSeconds(30));
            assertThat(reclaimDuringLock).isEmpty();

            // Release Worker A's transaction to commit its legitimately fenced symbol batch
            allowWorkerACommit.countDown();
            workerATx.get(10, TimeUnit.SECONDS);

            // Only AFTER Worker A's protected TX commits can Worker B reclaim attempt 2
            Optional<ClaimedWorkerJob> reclaimAfterCommit = jobRepoB.claimNextJob(
                    "worker-b", Duration.ofSeconds(30));
            assertThat(reclaimAfterCommit).isPresent();
            assertThat(reclaimAfterCommit.get().attemptCount()).isEqualTo(2);

            // Any further write from Worker A using attempt 1 is strictly rejected
            SemanticSymbol postReclaimStaleSym = sampleClassSymbol(
                    "java:v1:CLASS:com.acme.StaleAfterRace", "com.acme.StaleAfterRace", "StaleAfterRace",
                    "src/main/java/com/acme/App.java");
            assertThatThrownBy(() -> symbolPersistenceRepository.persistChunkSymbols(
                    v1,
                    Map.of("src/main/java/com/acme/App.java", List.of(postReclaimStaleSym)),
                    Set.of(),
                    workerAFencing))
                    .isInstanceOf(JobOwnershipLostException.class);
            assertThatThrownBy(() -> inventoryRepository.markVersionReady(v1, workerAFencing))
                    .isInstanceOf(JobOwnershipLostException.class);

            assertThat(jdbcTemplate.queryForList(
                    "SELECT symbol_key FROM symbols WHERE repository_version_id = ?",
                    String.class, v1))
                    .containsExactly("java:v1:CLASS:com.acme.App");
        } finally {
            executor.shutdownNow();
        }
    }

    private UUID insertVersion(String commitSha, String indexStatus) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO repository_versions (repository_id, commit_sha, index_status, indexed_at) "
                        + "VALUES (?, ?, ?, CASE WHEN ? = 'READY' THEN now() ELSE NULL END) RETURNING id",
                UUID.class, repositoryId, commitSha, indexStatus, indexStatus);
    }

    private UUID insertPullRequest(int prNumber, String title) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO pull_requests (repository_id, github_pr_number, title, author, base_branch, "
                        + "head_branch, state) VALUES (?, ?, ?, 'alice', 'main', ?, 'OPEN') RETURNING id",
                UUID.class, repositoryId, prNumber, title, "feat/pr-" + prNumber);
    }

    private UUID insertPrRevision(String baseSha, String headSha, int revNumber) {
        return insertPrRevision(pullRequestId, baseSha, headSha, revNumber);
    }

    private UUID insertPrRevision(UUID prId, String baseSha, String headSha, int revNumber) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO pull_request_revisions (pull_request_id, repository_id, revision_number, "
                        + "base_sha, head_sha) VALUES (?, ?, ?, ?, ?) RETURNING id",
                UUID.class, prId, repositoryId, revNumber, baseSha, headSha);
    }

    private UUID insertIndexJob(UUID versionId, String targetSha, String idempotencyKey) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, repository_version_id, job_type, target_sha, "
                        + "idempotency_key, status) VALUES (?, ?, 'INDEX_REPOSITORY', ?, ?, 'PENDING') "
                        + "RETURNING id",
                UUID.class, repositoryId, versionId, targetSha, idempotencyKey);
    }

    private UUID insertAnalyzePrJob(UUID prRevisionId, String headSha, String idempotencyKey) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, pull_request_revision_id, job_type, target_sha, "
                        + "idempotency_key, status) VALUES (?, ?, 'ANALYZE_PR', ?, ?, 'PENDING') RETURNING id",
                UUID.class, repositoryId, prRevisionId, headSha, idempotencyKey);
    }

    private UUID insertAnalyzePrJobWithVersion(
            UUID prRevisionId,
            UUID versionId,
            String targetSha,
            String idempotencyKey) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, pull_request_revision_id, repository_version_id, "
                        + "job_type, target_sha, idempotency_key, status) "
                        + "VALUES (?, ?, ?, 'ANALYZE_PR', ?, ?, 'PENDING') RETURNING id",
                UUID.class, repositoryId, prRevisionId, versionId, targetSha, idempotencyKey);
    }

    private UUID insertRunningJob(
            UUID versionId,
            String targetSha,
            String workerId,
            int attemptCount,
            long leaseSeconds) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, repository_version_id, job_type, target_sha, "
                        + "idempotency_key, status, worker_id, attempt_count, lease_expires_at) "
                        + "VALUES (?, ?, 'INDEX_REPOSITORY', ?, ?, 'RUNNING', ?, ?, "
                        + "now() + (? * interval '1 second')) RETURNING id",
                UUID.class, repositoryId, versionId, targetSha,
                "running-" + UUID.randomUUID(), workerId, attemptCount, leaseSeconds);
    }

    private UUID insertRunningAnalyzePrJob(
            UUID prRevisionId,
            String headSha,
            String workerId,
            int attemptCount,
            long leaseSeconds) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, pull_request_revision_id, job_type, target_sha, "
                        + "idempotency_key, status, worker_id, attempt_count, lease_expires_at) "
                        + "VALUES (?, ?, 'ANALYZE_PR', ?, ?, 'RUNNING', ?, ?, "
                        + "now() + (? * interval '1 second')) RETURNING id",
                UUID.class, repositoryId, prRevisionId, headSha,
                "running-pr-" + UUID.randomUUID(), workerId, attemptCount, leaseSeconds);
    }

    private UUID insertExpiredRunningJob(UUID versionId, String targetSha, String workerId, int attemptCount) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, repository_version_id, job_type, target_sha, "
                        + "idempotency_key, status, worker_id, attempt_count, max_attempts, lease_expires_at) "
                        + "VALUES (?, ?, 'INDEX_REPOSITORY', ?, ?, 'RUNNING', ?, ?, ?, "
                        + "now() - interval '60 seconds') RETURNING id",
                UUID.class, repositoryId, versionId, targetSha,
                "expired-" + UUID.randomUUID(), workerId, attemptCount, attemptCount);
    }

    private UUID insertExpiredRunningJobWithRetryCapacity(
            UUID versionId,
            String targetSha,
            String workerId,
            int attemptCount,
            int maxAttempts) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO analysis_jobs (repository_id, repository_version_id, job_type, target_sha, "
                        + "idempotency_key, status, worker_id, attempt_count, max_attempts, lease_expires_at) "
                        + "VALUES (?, ?, 'INDEX_REPOSITORY', ?, ?, 'RUNNING', ?, ?, ?, "
                        + "clock_timestamp() - interval '60 seconds') RETURNING id",
                UUID.class, repositoryId, versionId, targetSha,
                "expired-cap-" + UUID.randomUUID(), workerId, attemptCount, maxAttempts);
    }

    private UUID insertFile(UUID versionId, String path, String contentHash) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO files (repository_version_id, file_path, language, content_hash, line_count, is_test) "
                        + "VALUES (?, ?, 'JAVA', ?, 10, false) RETURNING id",
                UUID.class, versionId, path, contentHash);
    }

    private UUID insertSymbol(
            UUID versionId,
            UUID fileId,
            String symbolKey,
            String qualifiedName,
            String simpleName) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO symbols (repository_version_id, file_id, symbol_key, identity_version, "
                        + "qualified_name, simple_name, kind, resolution_source, start_line, end_line) "
                        + "VALUES (?, ?, ?, 'quill-java-sym-v1', ?, ?, 'CLASS', 'TREE_SITTER', 1, 5) "
                        + "RETURNING id",
                UUID.class, versionId, fileId, symbolKey, qualifiedName, simpleName);
    }

    private static SemanticSymbol sampleClassSymbol(
            String symbolKey,
            String qualifiedName,
            String simpleName,
            String filePath) {
        return new SemanticSymbol(
                symbolKey,
                "quill-java-sym-v1",
                null,
                filePath,
                qualifiedName,
                simpleName,
                JavaDeclarationKind.CLASS,
                "class " + simpleName,
                "public",
                List.of("public"),
                List.of(),
                List.of(),
                null,
                List.of(),
                List.of(),
                List.of(),
                1,
                5,
                0,
                100,
                ParseStatus.PARSED,
                new ParseProvenance("tree-sitter-ng", "0.26.3", "tree-sitter-java", "0.23.5"));
    }

    private Instant databaseClockTimestamp() {
        Timestamp ts = jdbcTemplate.queryForObject("SELECT clock_timestamp()", Timestamp.class);
        return ts.toInstant();
    }

    private Instant jobNextAttemptAt(UUID jobId) {
        Timestamp ts = jdbcTemplate.queryForObject(
                "SELECT next_attempt_at FROM analysis_jobs WHERE id = ?", Timestamp.class, jobId);
        return ts.toInstant();
    }

    private String jobStatus(UUID jobId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM analysis_jobs WHERE id = ?", String.class, jobId);
    }

    private int jobAttemptCount(UUID jobId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT attempt_count FROM analysis_jobs WHERE id = ?", Integer.class, jobId);
        return count == null ? 0 : count;
    }

    private UUID jobLinkedVersionId(UUID jobId) {
        return jdbcTemplate.queryForObject(
                "SELECT repository_version_id FROM analysis_jobs WHERE id = ?", UUID.class, jobId);
    }

    private String versionStatus(UUID versionId) {
        return jdbcTemplate.queryForObject(
                "SELECT index_status FROM repository_versions WHERE id = ?", String.class, versionId);
    }

    private Instant versionIndexedAt(UUID versionId) {
        Timestamp ts = jdbcTemplate.queryForObject(
                "SELECT indexed_at FROM repository_versions WHERE id = ?", Timestamp.class, versionId);
        return ts == null ? null : ts.toInstant();
    }

    private List<UUID> fileIds(UUID versionId) {
        return jdbcTemplate.queryForList(
                "SELECT id FROM files WHERE repository_version_id = ? ORDER BY file_path ASC",
                UUID.class, versionId);
    }

    private List<UUID> symbolIds(UUID versionId) {
        return jdbcTemplate.queryForList(
                "SELECT id FROM symbols WHERE repository_version_id = ? ORDER BY symbol_key ASC",
                UUID.class, versionId);
    }

    private int referenceCount(UUID versionId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM symbol_references WHERE repository_version_id = ?",
                Integer.class, versionId);
        return count == null ? 0 : count;
    }

    private int edgeCount(UUID versionId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM dependency_edges WHERE repository_version_id = ?",
                Integer.class, versionId);
        return count == null ? 0 : count;
    }
}
