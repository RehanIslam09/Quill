# Local Development Infrastructure Setup

> **Status:** Phase 1A — Local Infrastructure (PostgreSQL 17 + `pgvector` and Redis 7)

This guide explains how to run Quill's local infrastructure services on **Windows (PowerShell)**, macOS, or Linux using Docker Desktop. WSL is **not** required on Windows.

---

## 1. Prerequisites

- **Docker Desktop** (with Docker Compose v2):
  - **Windows:** Install Docker Desktop for Windows (supports Hyper-V or WSL 2 backend—either works; WSL is not mandatory). Ensure Docker Desktop is running before executing `docker compose` commands.
  - **macOS / Linux:** Docker Desktop or Docker Engine + Compose v2 plugin.
- **Git** (for version control).
- **Make** *(optional)*: Windows does not ship `make` by default. Every `Makefile` target below has an equivalent **PowerShell / Docker Compose** command.

---

## 2. Environment Configuration

Copy `.env.example` to `.env` in the repository root. `.env` is gitignored and must **never** be committed.

**Windows PowerShell:**
```powershell
Copy-Item .env.example .env
```

**macOS / Linux (or Make):**
```bash
make setup
# or: cp .env.example .env
```

Review `.env` and ensure `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, `POSTGRES_PORT`, `REDIS_PORT`, `QUILL_ENV`, and `QUILL_LOG_LEVEL` match your local preferences. `docker-compose.yml` requires `POSTGRES_PASSWORD` to be set in `.env` and fails fast if it is missing.

---

## 3. Starting Infrastructure

Validates the Compose file and starts PostgreSQL (`quill-postgres`) and Redis (`quill-redis`) in the background on the isolated `quill-network` bridge network:

**Windows PowerShell:**
```powershell
docker compose config
docker compose up -d
docker compose ps
```

**Make:**
```bash
make infra-up
make infra-status
```

Wait until `docker compose ps` shows both `quill-postgres` and `quill-redis` as `(healthy)`.

---

## 4. Stopping Infrastructure

Stops and removes the containers while **preserving** the named persistent volumes (`quill-postgres-data` and `quill-redis-data`):

**Windows PowerShell:**
```powershell
docker compose down
```

**Make:**
```bash
make infra-down
```

---

## 5. Viewing Logs

**Windows PowerShell:**
```powershell
docker compose logs -f
# Or for a single service:
docker compose logs -f postgres
docker compose logs -f redis
```

**Make:**
```bash
make infra-logs
```

---

## 6. Database Connection & Verification (PostgreSQL 17 + `pgvector`)

Connect to PostgreSQL inside the running container using `psql` (using the default `quill_dev` user and `quill` database from `.env.example`):

**Windows PowerShell:**
```powershell
docker compose exec postgres psql -U quill_dev -d quill -c "SELECT version();"
docker compose exec postgres psql -U quill_dev -d quill -c "SELECT extname, extversion FROM pg_extension WHERE extname = 'vector';"
```

Expected:
- PostgreSQL version **17.x**.
- `vector` extension present (created automatically on first startup by `infrastructure/postgres/init/01-enable-pgvector.sql`).

For an interactive `psql` shell:
```powershell
docker compose exec postgres psql -U quill_dev -d quill
```

---

## 7. Redis Connection & Verification

Verify Redis is reachable and responds to `PING`:

**Windows PowerShell:**
```powershell
docker compose exec redis redis-cli ping
```

Expected output: `PONG`.

---

## 8. Persistence Verification

To verify that data survives container restarts:

```powershell
# 1. Write a test key to Redis
docker compose exec redis redis-cli SET quill:healthcheck "ok"

# 2. Restart services
docker compose restart

# 3. Confirm Redis retained the key and PostgreSQL still has pgvector
docker compose exec redis redis-cli GET quill:healthcheck
docker compose exec postgres psql -U quill_dev -d quill -c "SELECT extname FROM pg_extension WHERE extname = 'vector';"

# 4. Clean up the test key
docker compose exec redis redis-cli DEL quill:healthcheck
```

---

## 9. Resetting Local Data

> **WARNING:** Resetting local infrastructure **permanently deletes** all data stored in `quill-postgres-data` and `quill-redis-data` volumes.

**Windows PowerShell:**
```powershell
# Confirm you intend to delete all local database and Redis data, then run:
docker compose down -v --remove-orphans
```

**Make (prompts for `'yes'` confirmation):**
```bash
make infra-reset
```

---

## 10. Troubleshooting Common Errors

- **`POSTGRES_PASSWORD must be set in .env`:**
  You have not created `.env` from `.env.example`, or `POSTGRES_PASSWORD` is empty. Run `Copy-Item .env.example .env`.
- **Port `5432` or `6379` already in use:**
  Another local PostgreSQL or Redis instance is running on that port. Stop the conflicting service or change `POSTGRES_PORT` / `REDIS_PORT` in `.env`.
- **`pgvector` extension missing after editing init scripts:**
  Docker's `/docker-entrypoint-initdb.d` scripts only run when the `quill-postgres-data` volume is brand new. If an older volume exists without `vector`, either run `CREATE EXTENSION IF NOT EXISTS vector;` manually via `psql` or reset volumes (`docker compose down -v`) and run `docker compose up -d`.
- **Docker daemon not running (Windows):**
  Start **Docker Desktop** from the Start menu and wait for the engine status to turn green before running `docker compose`.

---

## 11. Security Limitations of Local Development Setup

This setup is designed strictly for **local development** and must **not** be used in production:

- Uses development-only credentials in `.env` (`change_me_local_dev_only`).
- Database and Redis traffic over `localhost` is unencrypted (no TLS).
- Redis runs without `requirepass` and with `protected-mode no` inside the isolated `quill-network` bridge for local convenience.
- Containers run unprivileged (`no-new-privileges:true`) without mounting the host Docker socket.
