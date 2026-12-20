# Benchmarks (`benchmarks/`)

> **Status:** Phase 0 — Foundation & Architecture

## Responsibility

Houses evaluation harnesses, curated test datasets, and benchmark reports for measuring Quill's precision, recall, latency, and cost:

- `datasets/`: Curated Java repositories and labeled pull requests with known regressions and expected test impacts.
- `evaluation/`: Automated scoring scripts for retrieval quality (MRR, Recall@k), blast-radius accuracy, and review finding precision.
- `reports/`: Generated evaluation summaries and regression comparisons across model/retrieval iterations.
