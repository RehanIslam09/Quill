package dev.quill.workers.ingestion;

import dev.quill.engine.indexer.git.RepositoryIngestionException;
import dev.quill.engine.indexer.git.RepositoryIngestionException.FailureKind;
import dev.quill.engine.indexer.workspace.RepositoryWorkspaceManager;
import dev.quill.engine.indexer.workspace.RepositoryWorkspaceManager.AcquiredWorkspace;
import dev.quill.workers.persistence.WorkerJobRepository;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;
import dev.quill.workers.persistence.WorkerJobRepository.PrIngestionContext;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Orchestrates Phase 2A repository acquisition and exact base/head SHA verification for ANALYZE_PR jobs.
 */
@Service
public class RepositoryIngestionService {

    /**
     * Auto-closeable lease holding the per-repository workspace lock while Phase 2B readers
     * inspect the checked-out files or switch between base and head revisions.
     */
    public static final class PrWorkspaceLease implements AutoCloseable {

        private final AcquiredWorkspace acquiredWorkspace;
        private final RepositoryIngestionResult result;
        private final AtomicBoolean open = new AtomicBoolean(true);

        private PrWorkspaceLease(AcquiredWorkspace acquiredWorkspace, RepositoryIngestionResult result) {
            this.acquiredWorkspace = acquiredWorkspace;
            this.result = result;
        }

        public AcquiredWorkspace workspaceLease() {
            return acquiredWorkspace;
        }

        public RepositoryIngestionResult result() {
            return result;
        }

        public boolean isOpen() {
            return open.get();
        }

        @Override
        public void close() {
            if (open.compareAndSet(true, false)) {
                acquiredWorkspace.close();
            }
        }
    }

    private static final Logger LOG = LoggerFactory.getLogger(RepositoryIngestionService.class);

    private final WorkerJobRepository jobRepository;
    private final RepositoryWorkspaceManager workspaceManager;
    private final RemoteUrlResolver remoteUrlResolver;
    private final MeterRegistry meterRegistry;

    public RepositoryIngestionService(
            WorkerJobRepository jobRepository,
            RepositoryWorkspaceManager workspaceManager,
            RemoteUrlResolver remoteUrlResolver,
            MeterRegistry meterRegistry) {
        this.jobRepository = Objects.requireNonNull(jobRepository, "jobRepository must not be null");
        this.workspaceManager = Objects.requireNonNull(workspaceManager, "workspaceManager must not be null");
        this.remoteUrlResolver = Objects.requireNonNull(remoteUrlResolver, "remoteUrlResolver must not be null");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
    }

    public RepositoryIngestionResult ingestForPullRequestJob(ClaimedWorkerJob job) {
        try (var lease = acquireForPullRequestJob(job)) {
            return lease.result();
        }
    }

    public PrWorkspaceLease acquireForPullRequestJob(ClaimedWorkerJob job) {
        if (job.pullRequestRevisionId() == null) {
            throw new RepositoryIngestionException(
                    FailureKind.REVISION_NOT_FOUND,
                    "ANALYZE_PR job missing pull_request_revision_id");
        }

        PrIngestionContext ctx = jobRepository.loadPrIngestionContext(job.pullRequestRevisionId())
                .orElseThrow(() -> new RepositoryIngestionException(
                        FailureKind.REVISION_NOT_FOUND,
                        "Pull request revision not found: " + job.pullRequestRevisionId()));

        String cloneUrl;
        try {
            cloneUrl = remoteUrlResolver.resolveCloneUrl(ctx.repositoryFullName());
        } catch (IllegalArgumentException ex) {
            throw new RepositoryIngestionException(
                    FailureKind.INVALID_REMOTE_URL, "Invalid repository full name", ex);
        }

        meterRegistry.counter("quill.workspace.acquire.attempts").increment();
        Timer.Sample sample = Timer.start(meterRegistry);

        AcquiredWorkspace lease = null;
        try {
            lease = workspaceManager.acquireWorkspace(ctx.repositoryId(), cloneUrl);
            if (lease.workspace().reused()) {
                meterRegistry.counter("quill.workspace.reused").increment();
            }
            String verifiedBaseSha = lease.ensureRevisionAvailable(ctx.baseSha());
            String verifiedHeadSha = lease.checkoutExactRevision(ctx.headSha());
            meterRegistry.counter("quill.workspace.checkout.success").increment();
            LOG.info(
                    "Acquired workspace and verified revisions repositoryId={} revisionId={} reused={}",
                    ctx.repositoryId(), ctx.revisionId(), lease.workspace().reused());

            var result = new RepositoryIngestionResult(
                    ctx.repositoryId(),
                    ctx.revisionId(),
                    verifiedBaseSha,
                    verifiedHeadSha,
                    lease.workspace().reused());
            return new PrWorkspaceLease(lease, result);
        } catch (RepositoryIngestionException ex) {
            if (lease != null) {
                lease.markFailed();
                lease.close();
            }
            meterRegistry.counter("quill.workspace.acquire.failure",
                    "kind", ex.getFailureKind().name()).increment();
            throw ex;
        } catch (RuntimeException ex) {
            if (lease != null) {
                lease.markFailed();
                lease.close();
            }
            throw ex;
        } finally {
            sample.stop(meterRegistry.timer("quill.workspace.acquire.duration"));
        }
    }
}
