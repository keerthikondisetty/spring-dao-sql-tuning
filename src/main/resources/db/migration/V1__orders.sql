create table customers (
    id    bigserial primary key,
    name  text not null,
    email text not null unique
);

create table purchase_orders (
    id          bigserial primary key,
    customer_id bigint      not null references customers (id),
    status      text        not null,
    placed_at   timestamptz not null
);

create table order_items (
    id               bigserial primary key,
    order_id         bigint not null references purchase_orders (id) on delete cascade,
    sku              text   not null,
    quantity         int    not null check (quantity > 0),
    unit_price_cents int    not null check (unit_price_cents >= 0)
);

-- Postgres indexes a primary key and a unique constraint automatically. It
-- does not index a foreign key, which surprises people coming from MySQL,
-- where InnoDB creates one for you.
--
-- Without this, "the items for this order" is a sequential scan of the whole
-- table, and it stays fast in dev with 200 rows and falls over at 2 million.
create index idx_order_items_order_id on order_items (order_id);
create index idx_purchase_orders_customer_id on purchase_orders (customer_id);

-- Composite, and the column order is the whole decision. Postgres can use a
-- (customer_id, placed_at) index for a query filtering on customer_id alone,
-- but not for one filtering on placed_at alone, because it can only skip to a
-- position in the index by reading the leading column first.
--
-- Customer first because every query here filters by customer and only some
-- of them sort by date.
create index idx_orders_customer_placed on purchase_orders (customer_id, placed_at desc);
