# Phase 2C.4 — Worker-Side AST Extraction Orchestration

## 1. Orchestration Architecture

Phase 2C.4 connects Phase 2A (`PrWorkspaceLease`), Phase 2B (`RepositoryInventory`), and Phase 2C.3 (`JavaBatchAstExtractor`) inside `apps/workers` (`dev.quill.workers.ast`) while keeping AST extraction decoupled from Spring-free `engines/code-indexer` and database persistence.

```mermaid
flowchart LR
    Lease["PrWorkspaceLease<br/>(isOpen() guarded)"] --> Service["JavaAstExtractionService<br/>(apps/workers)"]
    Inv["RepositoryInventory<br/>(INDEXABLE + JAVA)"] --> Service
    Service --> Chunk["Bounded Chunk Reader<br/>(WorkspacePathGuard + NOFOLLOW_LINKS)"]
    Chunk --> Batch["JavaBatchAstExtractor<br/>(engines/code-indexer)"]
    Batch --> Consumer["JavaAstChunkConsumer<br/>(Phase 2D Handoff Contract)"]
    Service --> Summary["AstExtractionSummary<br/>+ Micrometer Metrics"]
```

### Live Worker Activation Status
**Intentionally Deferred**: `AnalyzePrPlaceholderHandler` does **not** invoke `JavaAstExtractionService` on live `ANALYZE_PR` jobs in Phase 2C.4 because Phase 2D's persistent `symbols` consumer does not exist yet. Running repository-wide AST extraction only to discard the output would waste CPU and memory. `JavaAstExtractionService` is Spring-wired and verified end-to-end via `JavaAstExtractionServiceIT`.

---

## 2. Service API & Result-Consumer Contract

- **Handoff Contract (`engines/code-indexer`, Spring-free)**:
  - [JavaAstExtractionContext.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/JavaAstExtractionContext.java): `repositoryId`, `repositoryVersionId`, `commitSha`, `chunkIndex`, `totalChunks`.
  - [JavaAstChunkConsumer.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/JavaAstChunkConsumer.java): `@FunctionalInterface void accept(JavaAstExtractionContext context, BatchJavaParseResult batchResult)`.
- **Worker Orchestration (`apps/workers`, `dev.quill.workers.ast`)**:
  - [JavaAstExtractionService.java](file:///C:/Users/rehan/Quill/apps/workers/src/main/java/dev/quill/workers/ast/JavaAstExtractionService.java): `AstExtractionSummary extract(UUID jobId, UUID repositoryVersionId, PrWorkspaceLease lease, RepositoryInventory inventory, JavaAstChunkConsumer consumer, BatchCancellationToken cancellationToken)`
  - [JavaAstExtractionConfig.java](file:///C:/Users/rehan/Quill/apps/workers/src/main/java/dev/quill/workers/ast/JavaAstExtractionConfig.java): `chunkSize` (default `100`) + `JavaParseLimits`.
  - [AstExtractionSummary.java](file:///C:/Users/rehan/Quill/apps/workers/src/main/java/dev/quill/workers/ast/AstExtractionSummary.java): Immutable aggregate counts + bounded `AstFileDiagnostic` list (no raw source code).
  - [AstConsumerException.java](file:///C:/Users/rehan/Quill/apps/workers/src/main/java/dev/quill/workers/ast/AstConsumerException.java): Classified exception (`errorCategory = "CONSUMER_FAILED"`) surfaced when `JavaAstChunkConsumer` fails.

---

## 3. Workspace Lease Lifecycle & File Safety

- [RepositoryIngestionService.java](file:///C:/Users/rehan/Quill/apps/workers/src/main/java/dev/quill/workers/ingestion/RepositoryIngestionService.java) (`PrWorkspaceLease`) tracks `isOpen()` via an `AtomicBoolean` cleared in `close()`.
- `JavaAstExtractionService.extract(...)` asserts `lease.isOpen()` before starting and before every chunk.
- Every `DiscoveredFile.relativePath()` is validated against `..`, empty segments, and leading `/`, resolved under `workspaceRoot`, checked via `WorkspacePathGuard.assertStrictlyInsideRoot(...)`, and verified with `Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)` and `!Files.isSymbolicLink(candidate)`.

---

## 4. File Selection, Chunking & Memory Bounds

- **Selection**: Filters `inventory.files()` strictly by `indexabilityStatus == INDEXABLE` and `language == FileLanguage.JAVA`, reusing Phase 2B discovery metadata and `contentHash` in deterministic order.
- **Chunking**: Processes eligible Java files in slices of `quill.ast.chunk-size` (default `100`). Source bytes are read only for the active chunk, checked against `maxFileSizeBytes` before `Files.readAllBytes`, parsed by `JavaBatchAstExtractor`, handed to `JavaAstChunkConsumer`, and eligible for GC immediately after the chunk finishes.
- **No Nested Thread Pools**: `JavaAstExtractionService` iterates chunks sequentially on the calling worker thread; `JavaBatchAstExtractor` owns the bounded `ThreadPoolExecutor`.

---

## 5. Cancellation, Failure Handling & Metrics

- **Cancellation**: `BatchCancellationToken` is checked before each chunk, before reading each file, inside `TSParserProgress`, and during CST traversal. Already-consumed chunks remain preserved; subsequent chunks are not submitted.
- **Consumer Failures**: Exceptions from `JavaAstChunkConsumer.accept(...)` increment `quill.ast.consumer.failures` and throw `AstConsumerException`, allowing `try (var lease = ...)` to release the workspace lock cleanly.
- **Micrometer Metrics (Bounded Labels Only)**:
  - `quill.ast.extraction.duration` (Timer)
  - `quill.ast.files.submitted` (Counter)
  - `quill.ast.files.outcome` (`outcome=<BatchFileOutcome>`) (Counter)
  - `quill.ast.batches.processed` (Counter)
  - `quill.ast.consumer.failures` (Counter)

---

## 6. Test Coverage & Maven Validation

- [JavaAstExtractionServiceTest.java](file:///C:/Users/rehan/Quill/apps/workers/src/test/java/dev/quill/workers/ast/JavaAstExtractionServiceTest.java): 3 tests covering chunked selection, 0/mixed/oversized/path-traversal files, between-chunk cancellation, consumer failure surfacing, closed-lease rejection, and bounded metric tags.
- [JavaAstExtractionServiceIT.java](file:///C:/Users/rehan/Quill/apps/workers/src/test/java/dev/quill/workers/ast/JavaAstExtractionServiceIT.java): End-to-end Spring Boot + Testcontainers PostgreSQL 17 + JGit `PrWorkspaceLease` test verifying lease hold/release on success and consumer failure plus deterministic repeat extraction.

Executed `.\mvnw.cmd clean verify -T 1C`:
- **Build Status**: `BUILD SUCCESS` (`39.724 s` wall clock)
- **Total Tests**: **71 passed**, **0 failures**, **0 errors**, **0 skipped** (`quill-code-indexer`: 31, `quill-dependency-graph`: 3, `quill-hybrid-retrieval`: 2, `quill-review-engine`: 2, `quill-backend`: 22, `quill-workers`: 11 [3 unit + 8 IT])
- **Checkstyle Violations**: **0** across all 7 modules

---

## 7. Known Limitations & Phase 2D Handoff

- Live `ANALYZE_PR` jobs do not run AST extraction until **Phase 2D** implements `JavaAstChunkConsumer` to persist semantic symbols into PostgreSQL `symbols`.
- Native `TSParser`/`TSTree` cleanup remains GC/`Cleaner`-driven as documented in Phase 2C.1–2C.3.
