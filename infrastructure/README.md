# Infrastructure (`infrastructure/`)

> **Status:** Phase 0 — Foundation & Architecture

## Responsibility

Contains container definitions, database initialization scripts, cache configuration, and observability setups for local development and deployment:

- `docker/`: Custom Dockerfiles and container build contexts.
- `postgres/`: PostgreSQL initialization SQL (e.g., `pgvector` extension enablement) and tuning configurations.
- `redis/`: Redis configuration for job queues and caching.
- `monitoring/`: Observability dashboards, metrics scraping, and alerting configurations (e.g., Prometheus/Grafana in later phases).

See the root [docker-compose.yml](../docker-compose.yml) for the initial local infrastructure scaffold.
