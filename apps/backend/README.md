# Quill Backend (`apps/backend`)

> **Status:** Phase 0 — Foundation & Architecture (Not yet implemented)

## Responsibility

The Spring Boot backend is the primary control plane and API server for Quill. It will be responsible for:

- Receiving and verifying GitHub App webhooks (pull requests, pushes, installations).
- Managing repository onboarding, installation metadata, and analysis job scheduling via Redis.
- Serving REST APIs for the Quill web dashboard (PR review findings, blast-radius graphs, indexing status, and telemetry).
- Enforcing authentication, authorization, and rate limiting.
- Coordinating review lifecycle persistence in PostgreSQL.

## Planned Stack

- Java 21 (LTS)
- Spring Boot 4.x (Spring Web, Spring Security, Spring Data JPA, Bean Validation, Spring Actuator)
- Maven
- JUnit 5, Mockito, Testcontainers

## Related Documentation

- [System Overview](../../docs/architecture/SYSTEM_OVERVIEW.md)
- [Engine Boundaries](../../docs/architecture/ENGINE_BOUNDARIES.md)
