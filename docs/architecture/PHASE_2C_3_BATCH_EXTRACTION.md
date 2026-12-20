# Phase 2C.3 — Bounded Batch Java Extraction & Resource Safety

## 1. Batch Architecture

Phase 2C.3 extends `engines/code-indexer` (`dev.quill.engine.indexer.ast`) with bounded, deterministic, Spring-free batch Java AST extraction:

- [JavaBatchAstExtractor.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/JavaBatchAstExtractor.java): Orchestrates bounded parallel parsing across `List<JavaSourceInput>`, preserves exact input order, isolates per-file failures, and shuts down all worker threads before returning.
- [TreeSitterJavaAstParser.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/treesitter/TreeSitterJavaAstParser.java): Implements `parseControlled(JavaSourceInput, JavaParseLimits, BatchCancellationToken)` using `TSParser.parseWithOptions(...)` + `TSReader` + `TSParserProgress`.
- [TreeSitterJavaVisitor.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/treesitter/TreeSitterJavaVisitor.java): Enforces `maxTraversalDepth`, `maxDeclarationsPerFile`, `deadlineNanos`, and cooperative cancellation during CST traversal, with iterative `ArrayDeque` syntax-error counting.

---

## 2. API & Model Design

- [JavaSourceInput.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/JavaSourceInput.java): Immutable record (`filePath`, `contentHash`, defensively cloned `rawBytes`).
- [JavaParseLimits.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/JavaParseLimits.java): Immutable configuration record with defaults:
  - `maxFileSizeBytes`: `1_048_576` (1 MiB)
  - `maxTraversalDepth`: `64`
  - `maxDeclarationsPerFile`: `2_000`
  - `parseTimeoutMillis`: `2_000` ms
  - `maxConcurrency`: `Math.max(1, Math.min(4, availableProcessors))`
  - `maxPendingTasks`: `64`
- [BatchFileOutcome.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/BatchFileOutcome.java): Separate from `ParseStatus`: `PARSED`, `PARSED_WITH_ERRORS`, `SKIPPED_OVERSIZED`, `SKIPPED_DEPTH_LIMIT`, `SKIPPED_DECLARATION_LIMIT`, `TIMED_OUT`, `CANCELLED`, `FAILED`.
- [BatchFileResult.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/BatchFileResult.java): Per-file `filePath`, `outcome`, nullable `parsedFile`, `parseStatus`, `durationMillis`, `errorCategory`, `diagnosticMessage`.
- [BatchJavaParseResult.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/BatchJavaParseResult.java): Aggregate counts (`totalSubmitted`, `parsedCleanCount`, `parsedWithErrorsCount`, `failedCount`, `timedOutCount`, `cancelledCount`, `skippedResourceLimitCount`, `totalDurationMillis`) and ordered `results`.
- [BatchCancellationToken.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/BatchCancellationToken.java): Thread-safe `AtomicBoolean` cooperative cancellation token.

---

## 3. Concurrency & Backpressure Strategy

- **Single-file or `maxConcurrency == 1`**: Executes sequentially on the calling thread with zero extra threads created.
- **Multi-file parallel batches**: Uses a fixed-size `ThreadPoolExecutor(maxConcurrency, maxConcurrency, ..., new ArrayBlockingQueue<>(maxPendingTasks), daemonThreadFactory, new ThreadPoolExecutor.CallerRunsPolicy())`.
- **Backpressure**: When `maxPendingTasks` is full, `CallerRunsPolicy` throttles submission onto the caller thread rather than buffering unbounded tasks or spawning unbounded threads.
- **Deterministic Ordering & Shutdown**: Each task writes its `BatchFileResult` into `orderedResults[index]`; `executor.shutdownNow()` + `awaitTermination(5, SECONDS)` runs in `finally` so no `quill-ast-parser-*` threads leak.

---

## 4. Cancellation & Timeout Findings (Verified on `0.26.3`)

- **Empirical `TSParser.parseWithOptions` Verification**:
  - `TSParserProgress.progress(TSParseState)` returning `false` continues native parsing (`TSTree` returned).
  - Returning `true` immediately cancels native parsing and returns `null` `TSTree`.
- **Distinction Between Hard Guarantees and Best-Effort Protections**:
  - **Hard guarantees**: Pre-parse `maxFileSizeBytes` rejection, `maxTraversalDepth`, `maxDeclarationsPerFile`, per-batch thread count/queue bounds, and deterministic result ordering.
  - **Cooperative (best-effort) guarantees**: Native parse cancellation/timeout via `TSParserProgress` depends on Tree-sitter invoking the progress callback between parse chunks (`4096`-byte `TSReader` chunks) and does not preempt a stalled C call or protect against native `SIGSEGV`. Future stronger isolation would require out-of-process worker execution.
  - **No Unsafe Parser Reuse**: Each file creates a fresh `TSParser`; a cancelled `TSParser` is never reused.

---

## 5. Failure Isolation, Memory & Native Lifecycle

- **Per-File Isolation**: Exceptions, invalid UTF-8, syntax errors, oversized files, depth/declaration limits, and cancellations are caught per file and mapped to `BatchFileResult` without failing sibling files.
- **Native Lifecycle**: `TSParser` and `TSTree` do not implement `AutoCloseable` in `tree-sitter:0.26.3` and rely on `java.lang.ref.Cleaner` (non-deterministic GC timing). Native references are never retained in `ParsedJavaFile` or `BatchFileResult`.

---

## 6. Benchmark Methodology & Measured Results

Executed locally (`BatchAstBenchmark.java`) against compiled `quill-code-indexer` classes on **2,000** realistic Java files (`1,023,780` bytes total, ~512 bytes/file with generics, annotations, fields, constructors, methods, and nested interfaces):

| Concurrency | Files | Parsed Clean | Total Bytes | Duration (ms) | Throughput (files/sec) | Approx Heap Delta |
|---|---|---|---|---|---|---|
| `1` | 2,000 | 2,000 | 1,023,780 | 6,911 | 289.4 | 7,773 KiB |
| `4` | 2,000 | 2,000 | 1,023,780 | 1,370 | 1,459.9 | 12,634 KiB |

---

## 7. Validation Results

Executed `.\mvnw.cmd clean verify -T 1C`:
- **Build Status**: `BUILD SUCCESS` (`57.090 s` wall clock)
- **Total Tests**: **67 passed**, **0 failures**, **0 errors**, **0 skipped** (`quill-code-indexer`: 31, `quill-dependency-graph`: 3, `quill-hybrid-retrieval`: 2, `quill-review-engine`: 2, `quill-backend`: 22, `quill-workers`: 7)
- **Checkstyle Violations**: **0** across all 7 modules

---

## 8. Known Limitations & Deferred Work

- `TSParser`/`TSTree` native reclamation depends on JVM GC triggering `Cleaner`.
- In-process JNI parsing cannot prevent native crashes from adversarial inputs.
- **Deferred to Phase 2C.4**: Spring-wired `JavaAstExtractionService` in `apps/workers` using `PrWorkspaceLease`, Micrometer metrics, and `JavaAstExtractionServiceIT`.
- **Deferred to Phase 2D/2E**: Semantic symbol identity, `symbols` table persistence, and cross-file dependency resolution.
