#!/usr/bin/env bash
set -euo pipefail

# Shows what a missing foreign key index costs, on enough rows for it to
# matter. `make explain` brings the stack up first, because Flyway owns the
# schema and Flyway runs when the application starts.
#
# Postgres indexes primary keys and unique constraints for you. It does not
# index foreign keys, which catches people coming from MySQL, where InnoDB
# creates one automatically.

psql() { docker compose exec -T db psql -U orders -d orders -qtA "$@"; }

if ! psql -c "select to_regclass('public.order_items')" | grep -q order_items; then
    echo "no schema yet. the tables come from Flyway, which runs when the" >&2
    echo "application starts, so bring the stack up: make run" >&2
    exit 1
fi

echo "seeding 200k order rows. this takes a moment."

psql -c "
truncate order_items, purchase_orders, customers restart identity cascade;

insert into customers (name, email)
select 'Customer ' || i, 'c' || i || '@example.com'
from generate_series(1, 2000) i;

insert into purchase_orders (customer_id, status, placed_at)
select (random() * 1999)::int + 1, 'PLACED', now() - (i || ' minutes')::interval
from generate_series(1, 200000) i;

insert into order_items (order_id, sku, quantity, unit_price_cents)
select (random() * 199999)::int + 1, 'SKU-' || i, 1, 1000
from generate_series(1, 600000) i;

analyze;
" >/dev/null

rows=$(psql -c "select count(*) from purchase_orders")
echo "purchase_orders: ${rows} rows"

# A real order id, so the plan is for a query that returns something.
target=$(psql -c "select customer_id from purchase_orders limit 1")

printf '\n\033[1mWith the index (as shipped)\033[0m\n'
psql -c "explain analyze select * from purchase_orders where customer_id = ${target}" \
    | sed 's/^/  /'

printf '\n\033[1mWithout it\033[0m\n'
psql -c "drop index idx_orders_customer_placed; drop index idx_purchase_orders_customer_id;" >/dev/null
psql -c "explain analyze select * from purchase_orders where customer_id = ${target}" \
    | sed 's/^/  /'

printf '\n\033[1mPut it back\033[0m\n'
psql -c "
create index idx_purchase_orders_customer_id on purchase_orders (customer_id);
create index idx_orders_customer_placed on purchase_orders (customer_id, placed_at desc);
analyze purchase_orders;
" >/dev/null
echo "  done"

printf '\n\033[1mAnd the column order in the composite index\033[0m\n'
echo "  (customer_id, placed_at) serves a filter on customer_id."
echo "  It does not serve a filter on placed_at alone, because the index can"
echo "  only be walked from its leading column."
echo
psql -c "explain select * from purchase_orders where placed_at > now() - interval '1 hour'" \
    | sed 's/^/  /'
echo
