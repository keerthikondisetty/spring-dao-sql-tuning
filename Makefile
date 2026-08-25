SHELL := /usr/bin/env bash
.SHELLFLAGS := -eu -o pipefail -c
.DEFAULT_GOAL := help

DB_PORT ?= 55434
APP_PORT ?= 8083

# Use a local Maven if there is one, otherwise run it in a container. Built and
# tested on a machine with no JDK installed.
MVN_LOCAL := $(shell command -v mvn 2>/dev/null)
ifeq ($(MVN_LOCAL),)
  MVN := docker run --rm \
	-v "$(CURDIR)":/w -w /w \
	-v m2-cache:/root/.m2 \
	--add-host host.docker.internal:host-gateway \
	-e TEST_DATABASE_URL="jdbc:postgresql://host.docker.internal:$(DB_PORT)/orders" \
	maven:3.9-eclipse-temurin-21 mvn
else
  MVN := mvn
endif

.PHONY: help
help: ## Show this help
	@grep -hE '^[a-zA-Z_.-]+:.*?## ' $(MAKEFILE_LIST) \
		| awk 'BEGIN {FS = ":.*?## "}; {printf "  \033[36m%-10s\033[0m %s\n", $$1, $$2}'

.PHONY: test
test: db ## Run the tests
	@$(MVN) -B test

.PHONY: verify
verify: db ## Compile and run everything
	@$(MVN) -B verify

.PHONY: db
db: ## Start just the database
	@docker compose up -d db >/dev/null
	@# A counted loop rather than `timeout`, which is GNU coreutils and is
	@# not on macOS.
	@for i in $$(seq 1 30); do \
		docker compose exec -T db pg_isready -U orders >/dev/null 2>&1 && exit 0; \
		sleep 2; \
	done; \
	echo "postgres never became ready" >&2; exit 1

.PHONY: run
run: ## Start the app and the database
	@docker compose up -d --build
	@for i in $$(seq 1 60); do \
		curl -sf localhost:$(APP_PORT)/actuator/health >/dev/null 2>&1 && \
			{ echo "ready on http://localhost:$(APP_PORT)"; exit 0; }; \
		sleep 3; \
	done; \
	echo "the application never became ready" >&2; docker compose logs app | tail -30; exit 1

.PHONY: demo
demo: ## Show 51 queries become 1
	@./scripts/demo.sh

.PHONY: explain
explain: run ## Seed 200k rows and show the plan with and without the index
	@# Depends on run, not db, because Flyway owns the schema and Flyway
	@# runs when the application starts. A bare database has no tables.
	@./scripts/explain.sh

.PHONY: down
down: ## Stop everything
	@docker compose down -v

.PHONY: clean
clean:
	@rm -rf target
	@echo clean
