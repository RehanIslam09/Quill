package dev.quill.workers.execution;

import dev.quill.engine.indexer.ast.BatchCancellationToken;
import dev.quill.workers.persistence.WorkerJobRepository.ClaimedWorkerJob;

/**
 * Strategy contract for executing a single claimed {@code analysis_jobs} task by {@code job_type}.
 */
public interface WorkerJobHandler {

    String supportedJobType();

    void execute(ClaimedWorkerJob job, BatchCancellationToken cancellationToken);
}
