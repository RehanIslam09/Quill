# Representative SQL Query Design (Final — Phase 1C.2)

> **Status:** Phase 1C.2 — Queries match `MVP_SCHEMA_SPECIFICATION.md` (19 tables)

---

## 1. Atomic Worker Job Claim, Heartbeat & Unenqueued Sweeper
```sql
-- 1a. Atomic job claim (new or expired lease)
WITH candidate AS (
    SELECT id
    FROM analysis_jobs
    WHERE (
        (status = 'PENDING' AND next_attempt_at <= now())
        OR (status = 'RUNNING' AND lease_expires_at < now())
    )
      AND attempt_count < max_attempts
    ORDER BY created_at ASC
    LIMIT 1
    FOR UPDATE SKIP LOCKED
)
UPDATE analysis_jobs j
SET status = 'RUNNING',
    worker_id = :workerId,
    heartbeat_at = now(),
    lease_expires_at = now() + interval '5 minutes',
    started_at = COALESCE(j.started_at, now()),
    attempt_count = j.attempt_count + 1
FROM candidate
WHERE j.id = candidate.id
RETURNING j.id, j.repository_id, j.job_type, j.target_sha, j.pull_request_revision_id;

-- 1b. Lease heartbeat renewal
UPDATE analysis_jobs
SET heartbeat_at = now(),
    lease_expires_at = now() + interval '5 minutes'
WHERE id = :jobId
  AND worker_id = :workerId
  AND status = 'RUNNING';

-- 1c. Unenqueued sweeper (only jobs where Redis push never completed)
SELECT id, repository_id, job_type
FROM analysis_jobs
WHERE status = 'PENDING'
  AND enqueued_at IS NULL
  AND created_at < now() - interval '15 seconds'
ORDER BY created_at ASC
LIMIT 20;
```

---

## 2. Two-Hop Blast Radius (Recursive CTE)
```sql
WITH RECURSIVE blast_radius AS (
    SELECT
        e.repository_version_id,
        e.source_symbol_id AS impacted_symbol_id,
        e.edge_type,
        e.weight,
        1 AS hop_depth,
        ARRAY[e.target_symbol_id, e.source_symbol_id] AS visited_path
    FROM dependency_edges e
    WHERE e.repository_version_id = :repoVersionId
      AND e.target_symbol_id = ANY(:changedSymbolIds)
      AND e.edge_type IN ('CALLS', 'EXTENDS', 'IMPLEMENTS', 'TESTS')

    UNION ALL

    SELECT
        e.repository_version_id,
        e.source_symbol_id,
        e.edge_type,
        (br.weight * e.weight * 0.7)::REAL,
        br.hop_depth + 1,
        br.visited_path || e.source_symbol_id
    FROM dependency_edges e
    JOIN blast_radius br
      ON e.repository_version_id = br.repository_version_id
     AND e.target_symbol_id = br.impacted_symbol_id
    WHERE br.hop_depth < 2
      AND e.edge_type IN ('CALLS', 'EXTENDS', 'IMPLEMENTS', 'TESTS')
      AND NOT (e.source_symbol_id = ANY(br.visited_path))
)
SELECT
    s.id,
    s.qualified_name,
    f.file_path,
    s.is_test,
    MIN(br.hop_depth) AS min_hop_depth,
    MAX(br.weight) AS max_impact_weight
FROM blast_radius br
JOIN symbols s
  ON s.id = br.impacted_symbol_id
 AND s.repository_version_id = br.repository_version_id
JOIN files f
  ON f.id = s.file_id
 AND f.repository_version_id = s.repository_version_id
GROUP BY s.id, s.qualified_name, f.file_path, s.is_test
ORDER BY min_hop_depth ASC, max_impact_weight DESC;
```

---

## 3. Vector Similarity Retrieval (Active `embedding_models` Join)
```sql
SELECT
    c.id AS chunk_id,
    f.file_path,
    c.start_line,
    c.end_line,
    c.symbol_id,
    c.token_count,
    1.0 - (ce.embedding::vector(1536) <=> CAST(:queryVector AS vector(1536))) AS similarity
FROM code_embeddings ce
JOIN embedding_models em
  ON em.id = ce.embedding_model_id
 AND em.dimension = ce.embedding_dimension
JOIN code_chunks c
  ON c.id = ce.chunk_id
 AND c.repository_version_id = ce.repository_version_id
JOIN files f
  ON f.id = c.file_id
 AND f.repository_version_id = c.repository_version_id
WHERE em.status = 'ACTIVE'
  AND em.dimension = 1536
  AND ce.repository_version_id = :repoVersionId
  AND ce.status = 'INDEXED'
  AND ce.embedding_dimension = 1536
ORDER BY ce.embedding::vector(1536) <=> CAST(:queryVector AS vector(1536))
LIMIT :topK;
```

---

## 4. Cross-Snapshot Embedding Reuse (SQL Copy-Forward)
```sql
INSERT INTO code_embeddings (
    id, repository_version_id, chunk_id, embedding_model_id,
    embedding_dimension, status, embedding
)
SELECT
    gen_random_uuid(),
    new_c.repository_version_id,
    new_c.id,
    prev_e.embedding_model_id,
    prev_e.embedding_dimension,
    'INDEXED',
    prev_e.embedding
FROM code_chunks new_c
JOIN LATERAL (
    SELECT ce.embedding_model_id, ce.embedding_dimension, ce.embedding
    FROM code_chunks old_c
    JOIN code_embeddings ce
      ON ce.chunk_id = old_c.id
     AND ce.repository_version_id = old_c.repository_version_id
    WHERE old_c.content_hash = new_c.content_hash
      AND ce.embedding_model_id = :activeModelId
      AND ce.status = 'INDEXED'
    LIMIT 1
) prev_e ON true
WHERE new_c.repository_version_id = :newRepoVersionId
ON CONFLICT (chunk_id, embedding_model_id) DO NOTHING;
```

---

## 5. Full-Text Retrieval (`'simple'` FTS + GIN)
```sql
WITH q AS (
    SELECT websearch_to_tsquery('simple', :normalizedQueryText) AS tsq
)
SELECT
    c.id AS chunk_id,
    f.file_path,
    c.start_line,
    c.end_line,
    c.symbol_id,
    ts_rank(c.search_vector, q.tsq) AS fts_rank
FROM code_chunks c
JOIN files f
  ON f.id = c.file_id
 AND f.repository_version_id = c.repository_version_id
CROSS JOIN q
WHERE c.repository_version_id = :repoVersionId
  AND c.search_vector @@ q.tsq
ORDER BY fts_rank DESC
LIMIT :topK;
```

---

## 6. Authorized PR Findings & Evidence Lookup
```sql
SELECT
    rf.id AS finding_id,
    rf.severity,
    rf.category,
    rf.file_path,
    rf.start_line,
    rf.end_line,
    rf.title,
    rf.body,
    rf.suggested_fix,
    fe.file_path AS evidence_file,
    fe.start_line AS evidence_start,
    fe.end_line AS evidence_end,
    fe.evidence_type,
    fe.excerpt
FROM review_findings rf
JOIN pull_request_revisions rev
  ON rev.id = rf.pull_request_revision_id
 AND rev.repository_id = rf.repository_id
JOIN pull_requests pr
  ON pr.id = rev.pull_request_id
 AND pr.repository_id = rev.repository_id
JOIN repositories r
  ON r.id = pr.repository_id
JOIN github_installations gi
  ON gi.id = r.installation_id
JOIN repository_connections rc
  ON rc.repository_id = r.id
LEFT JOIN finding_evidence fe
  ON fe.finding_id = rf.id
 AND fe.repository_id = rf.repository_id
WHERE rc.user_id = :currentUserId
  AND r.status = 'ACTIVE'
  AND gi.status = 'ACTIVE'
  AND pr.id = :pullRequestId
  AND rev.id = pr.latest_revision_id
ORDER BY
    CASE rf.severity
        WHEN 'CRITICAL' THEN 1
        WHEN 'HIGH' THEN 2
        WHEN 'MEDIUM' THEN 3
        WHEN 'LOW' THEN 4
        ELSE 5
    END,
    rf.file_path,
    rf.start_line;
```
