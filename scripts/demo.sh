#!/usr/bin/env bash
set -euo pipefail

# Runs one request three ways and reports what each cost in SQL statements.
# `make run` first.

PORT="${APP_PORT:-8083}"
BASE="http://localhost:${PORT}"

if ! curl -sf "${BASE}/actuator/health" >/dev/null 2>&1; then
    echo "nothing is listening on ${BASE}. run 'make run' first." >&2
    exit 1
fi

pretty() { python3 -m json.tool 2>/dev/null || cat; }

# Not hardcoded to 1. The tests run against this same database and move the
# sequence along, so the seeded customer is whatever id it ended up with.
CUSTOMER=$(docker compose exec -T db psql -U orders -d orders -qtA \
    -c "select id from customers order by id limit 1" | tr -d '[:space:]')

if [ -z "${CUSTOMER}" ]; then
    echo "no customers in the database. is SEED_ENABLED set?" >&2
    exit 1
fi
echo "customer ${CUSTOMER}"

printf '\n\033[1mThe same 50 orders, fetched three ways\033[0m\n\n'
curl -sf "${BASE}/customers/${CUSTOMER}/orders/compare" | pretty

printf '\n\033[1mThe paged endpoint, which is what the service actually uses\033[0m\n\n'
curl -sf "${BASE}/customers/${CUSTOMER}/orders?page=0&size=3" | pretty | head -30

printf '\n\033[1mThe projection, for a list view that only needs totals\033[0m\n\n'
curl -sf "${BASE}/customers/${CUSTOMER}/orders/summaries" | pretty | head -12
echo
