# Java Backend & Multi-Module Setup Guide

> **Status:** Phase 1B — Java Foundation (PostgreSQL & Redis connectivity + health checks)

---

## 1. Prerequisites

- **Java:** JDK 21+ (compiled with `--release 21` for Java 21 LTS bytecode compatibility).
  - Ensure `JAVA_HOME` is set to your JDK installation directory.
- **Maven:** Apache Maven 3.9+ or the included **Maven Wrapper** (`.\mvnw.cmd` on Windows, `./mvnw` on macOS/Linux).
- **Infrastructure:** PostgreSQL 17 (`pgvector`) and Redis 7 running (see [LOCAL_SETUP.md](LOCAL_SETUP.md)).

---

## 2. Module Architecture & Persistence

- See [MAVEN_MODULES.md](../architecture/MAVEN_MODULES.md) for the full dependency diagram across `quill-parent`, `apps/backend`, `apps/workers`, and `engines/*`.
- See [FLYWAY_MIGRATION_GUIDE.md](../database/FLYWAY_MIGRATION_GUIDE.md) and [PERSISTENCE_IMPLEMENTATION.md](../database/PERSISTENCE_IMPLEMENTATION.md) for Flyway `V1`–`V5` migrations and the JPA + JDBC persistence layer.

---

## 3. Build & Test Commands

### Windows PowerShell (Using Maven Wrapper)

```powershell
# Full build, unit tests, integration tests, and Checkstyle
.\mvnw.cmd clean verify

# Compile only
.\mvnw.cmd test-compile

# Unit tests only (*Test.java via Surefire)
.\mvnw.cmd test

# Integration tests (*IT.java via Failsafe; requires PostgreSQL & Redis)
.\mvnw.cmd verify -DskipUnitTests
```

### Make (macOS / Linux / Git Bash)

```bash
make build             # ./mvnw clean verify
make test              # ./mvnw verify
make test-unit         # ./mvnw test
make test-integration  # ./mvnw verify -DskipUnitTests
make clean             # ./mvnw clean
```

---

## 4. Running Backend & Workers

Ensure PostgreSQL (`5432`) and Redis (`6379`) are running first, and `.env` is configured from `.env.example`.

### Run Backend (`quill-backend` on port `8080`)

```powershell
.\mvnw.cmd -pl apps/backend spring-boot:run
# Or with Make:
make backend
```

Verify the health endpoint:
```powershell
Invoke-RestMethod http://localhost:8080/actuator/health
```

### Run Workers (`quill-workers`)

```powershell
.\mvnw.cmd -pl apps/workers spring-boot:run
# Or with Make:
make workers
```

---

## 5. Environment Configuration

Configuration is managed via `application.yml` (`local` profile active by default) and environment variables:

| Variable | Default (Local) | Purpose |
| :--- | :--- | :--- |
| `DATABASE_URL` | `jdbc:postgresql://localhost:5432/quill` | PostgreSQL JDBC URL |
| `POSTGRES_USER` | `quill_dev` | PostgreSQL username |
| `POSTGRES_PASSWORD` | `change_me_local_dev_only` | PostgreSQL password |
| `REDIS_HOST` | `localhost` | Redis host |
| `REDIS_PORT` | `6379` | Redis port |
| `BACKEND_PORT` | `8080` | Backend HTTP port |
| `SPRING_PROFILES_ACTIVE` | `local` | Active Spring profile (`local`, `test`) |
| `QUILL_LOG_LEVEL` | `INFO` | Root & `dev.quill` log level |

---

## 6. Troubleshooting

- **`JAVA_HOME not found in your environment`:**
  Set `$env:JAVA_HOME = "C:\Program Files\Java\jdk-21"` (or your installed JDK path) in PowerShell before running `.\mvnw.cmd`.
- **`postgresVector` health check `DOWN` (`pgvector: missing`):**
  Ensure `CREATE EXTENSION IF NOT EXISTS vector;` has been executed in the `quill` database.
- **Connection refused on `5432` or `6379`:**
  Confirm PostgreSQL and Redis are running (`docker compose ps` or local service status).
