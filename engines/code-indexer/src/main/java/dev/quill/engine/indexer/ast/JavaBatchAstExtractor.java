package dev.quill.engine.indexer.ast;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bounded, deterministic batch extractor for Java source files.
 *
 * <p>Uses a fixed-size thread pool backed by a bounded {@link ArrayBlockingQueue} and
 * {@link ThreadPoolExecutor.CallerRunsPolicy} for explicit backpressure without Spring
 * dependencies. All executor threads are shut down before {@link #extractBatch} returns.
 */
public class JavaBatchAstExtractor {

    private final JavaAstParser parser;

    public JavaBatchAstExtractor(JavaAstParser parser) {
        this.parser = Objects.requireNonNull(parser, "parser must not be null");
    }

    public BatchJavaParseResult extractBatch(List<JavaSourceInput> inputs, JavaParseLimits limits) {
        return extractBatch(inputs, limits, new BatchCancellationToken());
    }

    public BatchJavaParseResult extractBatch(
            List<JavaSourceInput> inputs,
            JavaParseLimits limits,
            BatchCancellationToken cancellationToken) {
        return extractBatchInternal(inputs, limits, cancellationToken, false);
    }

    public BatchJavaParseResult extractBatchWithReferences(
            List<JavaSourceInput> inputs,
            JavaParseLimits limits,
            BatchCancellationToken cancellationToken) {
        return extractBatchInternal(inputs, limits, cancellationToken, true);
    }

    private BatchJavaParseResult extractBatchInternal(
            List<JavaSourceInput> inputs,
            JavaParseLimits limits,
            BatchCancellationToken cancellationToken,
            boolean includeReferences) {
        Objects.requireNonNull(inputs, "inputs must not be null");
        Objects.requireNonNull(limits, "limits must not be null");
        Objects.requireNonNull(cancellationToken, "cancellationToken must not be null");

        long batchStartNanos = System.nanoTime();
        if (inputs.isEmpty()) {
            return new BatchJavaParseResult(0, 0, 0, 0, 0, 0, 0, 0L, List.of());
        }

        int size = inputs.size();
        BatchFileResult[] orderedResults = new BatchFileResult[size];

        if (size == 1 || limits.maxConcurrency() == 1) {
            for (int i = 0; i < size; i++) {
                orderedResults[i] = safeExecute(inputs.get(i), limits, cancellationToken, includeReferences);
            }
        } else {
            runBoundedParallel(inputs, limits, cancellationToken, includeReferences, orderedResults);
        }

        long totalDurationMs = (System.nanoTime() - batchStartNanos) / 1_000_000L;
        return summarize(Arrays.asList(orderedResults), totalDurationMs);
    }

    private void runBoundedParallel(
            List<JavaSourceInput> inputs,
            JavaParseLimits limits,
            BatchCancellationToken cancellationToken,
            boolean includeReferences,
            BatchFileResult[] orderedResults) {
        int size = inputs.size();
        var latch = new CountDownLatch(size);
        AtomicInteger threadCounter = new AtomicInteger(1);
        ThreadFactory threadFactory = r -> {
            Thread t = new Thread(r, "quill-ast-parser-" + threadCounter.getAndIncrement());
            t.setDaemon(true);
            return t;
        };

        var executor = new ThreadPoolExecutor(
                limits.maxConcurrency(),
                limits.maxConcurrency(),
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(limits.maxPendingTasks()),
                threadFactory,
                new ThreadPoolExecutor.CallerRunsPolicy());

        try {
            for (int i = 0; i < size; i++) {
                final int index = i;
                final JavaSourceInput input = inputs.get(i);
                executor.execute(() -> {
                    try {
                        orderedResults[index] = safeExecute(input, limits, cancellationToken, includeReferences);
                    } finally {
                        latch.countDown();
                    }
                });
            }
            try {
                latch.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                cancellationToken.cancel();
                for (int i = 0; i < size; i++) {
                    if (orderedResults[i] == null) {
                        orderedResults[i] = new BatchFileResult(
                                inputs.get(i).filePath(),
                                BatchFileOutcome.CANCELLED,
                                null,
                                null,
                                0L,
                                "INTERRUPTED",
                                "Batch interrupted while awaiting completion");
                    }
                }
            }
        } finally {
            executor.shutdownNow();
            try {
                executor.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private BatchFileResult safeExecute(
            JavaSourceInput input,
            JavaParseLimits limits,
            BatchCancellationToken cancellationToken,
            boolean includeReferences) {
        long startNanos = System.nanoTime();
        try {
            return includeReferences
                    ? parser.parseControlledWithReferences(input, limits, cancellationToken)
                    : parser.parseControlled(input, limits, cancellationToken);
        } catch (RuntimeException ex) {
            long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
            return new BatchFileResult(
                    input.filePath(),
                    BatchFileOutcome.FAILED,
                    null,
                    ParseStatus.FAILED,
                    durationMs,
                    "PARSER_EXCEPTION",
                    ex.getClass().getSimpleName());
        }
    }

    private static BatchJavaParseResult summarize(List<BatchFileResult> results, long totalDurationMs) {
        int clean = 0;
        int withErrors = 0;
        int failed = 0;
        int timedOut = 0;
        int cancelled = 0;
        int skippedLimits = 0;

        for (BatchFileResult r : results) {
            switch (r.outcome()) {
                case PARSED -> clean++;
                case PARSED_WITH_ERRORS -> withErrors++;
                case FAILED -> failed++;
                case TIMED_OUT -> timedOut++;
                case CANCELLED -> cancelled++;
                case SKIPPED_OVERSIZED, SKIPPED_DEPTH_LIMIT, SKIPPED_DECLARATION_LIMIT -> skippedLimits++;
            }
        }

        return new BatchJavaParseResult(
                results.size(),
                clean,
                withErrors,
                failed,
                timedOut,
                cancelled,
                skippedLimits,
                totalDurationMs,
                results);
    }
}
