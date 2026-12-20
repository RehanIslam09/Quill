.PHONY: help setup infra-up infra-down infra-logs infra-status infra-reset backend workers build test test-unit test-integration lint clean

SHELL := /bin/sh
MVN := ./mvnw

help: ## Show available Makefile targets
	@echo "Quill Monorepo — Phase 1B (Java Multi-Module Foundation)"
	@echo ""
	@echo "Available targets:"
	@grep -E '^[a-zA-Z0-9_-]+:.*?## .*$$' $(MAKEFILE_LIST) | awk 'BEGIN {FS = ":.*?## "}; {printf "  %-16s %s\n", $$1, $$2}'

setup: ## Initialize local .env from .env.example if missing
	@if [ ! -f .env ]; then cp .env.example .env && echo "Created .env from .env.example"; else echo ".env already exists"; fi

infra-up: ## Start local PostgreSQL (pgvector) and Redis containers
	docker compose up -d

infra-down: ## Stop local infrastructure containers (preserves volumes)
	docker compose down

infra-logs: ## Follow logs from PostgreSQL and Redis containers
	docker compose logs -f

infra-status: ## Show status and health of infrastructure containers
	docker compose ps

infra-reset: ## WARNING: Stop containers and DELETE all persistent Postgres/Redis volumes
	@echo "WARNING: This will permanently delete all local PostgreSQL and Redis data volumes!"
	@printf "Type 'yes' to continue: "; read ans; \
	if [ "$$ans" = "yes" ]; then \
		docker compose down -v --remove-orphans; \
		echo "Local infrastructure volumes removed."; \
	else \
		echo "Aborted. No volumes were deleted."; \
	fi

backend: ## Run Quill Spring Boot backend (port 8080)
	$(MVN) -pl apps/backend spring-boot:run

workers: ## Run Quill Spring Boot workers application
	$(MVN) -pl apps/workers spring-boot:run

build: ## Run full Maven clean verify across all modules
	$(MVN) clean verify

test: ## Run unit and integration tests across all modules
	$(MVN) verify

test-unit: ## Run unit tests only (*Test.java)
	$(MVN) test

test-integration: ## Run integration tests only (*IT.java)
	$(MVN) verify -DskipUnitTests

lint: ## Run Checkstyle static checks across all Java modules
	$(MVN) checkstyle:check

clean: ## Clean Maven target directories
	$(MVN) clean
