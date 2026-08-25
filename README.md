# spring-dao-sql-tuning

[![ci](https://github.com/keerthikondisetty/spring-dao-sql-tuning/actions/workflows/ci.yml/badge.svg)](https://github.com/keerthikondisetty/spring-dao-sql-tuning/actions/workflows/ci.yml) [![licence](https://img.shields.io/badge/licence-MIT-blue.svg)](LICENSE)

Three tables, one endpoint, and the query counts written down.

Every performance claim about JPA is easy to make and hard to check, so this
repository counts the statements Hibernate actually sent and asserts the
numbers in tests. When somebody reintroduces an N+1, CI goes red instead of
the service just getting slower for a quarter.

```bash
make run      # app plus Postgres on http://localhost:8083
make demo     # the same 50 orders fetched three ways, with query counts
make explain  # 200k rows, and what a missing index costs
make test     # 10 tests against a real Postgres
```

## The numbers

The same request, 50 orders with 3 items each:

| How | Statements |
|---|---|
| Walk a `@ManyToOne` with no fetch join | 51 |
| Walk a `@OneToMany` that has `@BatchSize(25)` | 3 |
| `join fetch` | 1 |
| Constructor projection, totals summed in SQL | 1 |

Those come from `OrderQueryCountTest`, which asserts them exactly rather than
"fewer than before". The exact shape is the lesson: the first row scales with
the number of rows returned, which is precisely why it is invisible on a dev
database with four orders and a disaster on a real one.

## Two things I had to correct while writing this

**`select distinct` is obsolete.** Every JPA tutorial tells you a collection
fetch join needs it, because the join genuinely returns one row per item and
Hibernate 5 handed you the duplicates. Hibernate 6 de-duplicates entity
results itself. The `distinct` now does nothing except emit a SQL `DISTINCT`,
which makes Postgres sort a result set that did not need sorting.

I wrote the test expecting 150 rows back. It returned 50, so the `distinct`
came out of the repository queries and the test now asserts the de-duplication
instead.

**`@BatchSize` had already fixed the N+1 I was trying to demonstrate.** The
first version of the naive test asserted 51 and got 3. Fifty orders in batches
of twenty five is two `where order_id in (?, ?, ...)` statements plus the
original query. So the classic 51 is now demonstrated on the `@ManyToOne`
side, which has no batch size, and the 3 gets its own test showing what the
safety net is worth.

That is why `@BatchSize` is on the collection at all. It is not the fix. The
fix is to fetch what you need explicitly. It is what stops a future code path
that forgets the fetch join from being an outage instead of a slow endpoint.

## The pagination trap

This is the one worth knowing, because the code looks correct:

```java
em.createQuery("select o from PurchaseOrder o join fetch o.items ...")
  .setMaxResults(10)
  .getResultList();
```

A collection fetch join cannot be paged in SQL. `LIMIT 10` would cut an order
in half, so Hibernate runs the query with no limit at all, pulls every
matching row into the JVM, and slices the list afterwards.

It works. The page has ten entries. The tests pass. Then the table reaches a
million rows and one request for page two takes the heap out, and there is
nothing in the code to point at. Hibernate does warn, at WARN level, in a log
nobody reads:

```
HHH90003004: firstResult/maxResults specified with collection fetch; applying in memory
```

`PaginationTrapTest` captures that logger and asserts the warning appears, so
the problem is demonstrated rather than described.

The fix is two queries. Page the ids, which is a plain query with a real
`LIMIT`, then fetch the items for exactly those ids:

```java
Page<Long> ids = orders.findOrderIds(customerId, pageable);
return orders.findAllByIdWithItems(ids.getContent());
```

Three statements including the count query, whatever the page size, and the
second test asserts no warning is logged.

## What a missing index costs

`make explain` seeds 200,000 orders and runs the plan both ways. Real output:

```
With the index (as shipped)
  Bitmap Heap Scan on purchase_orders  (cost=5.06..316.73 rows=99) (actual time=0.040..0.231 rows=104)
    ->  Bitmap Index Scan on idx_purchase_orders_customer_id (actual time=0.017..0.017 rows=104)
  Execution Time: 0.264 ms

Without it
  Seq Scan on purchase_orders  (cost=0.00..3971.00 rows=99) (actual time=0.004..5.287 rows=104)
    Rows Removed by Filter: 199896
  Execution Time: 5.310 ms
```

Postgres indexes primary keys and unique constraints for you. It does not
index foreign keys. That catches people coming from MySQL, where InnoDB
creates one automatically, and it is why `idx_order_items_order_id` is in the
migration by hand.

Twenty times slower at 200k rows, and it gets worse linearly while the index
scan barely moves.

**Column order in a composite index is the whole decision.**
`(customer_id, placed_at desc)` serves a filter on `customer_id`, and a filter
on `customer_id` sorted by date, because the index is already in that order.
It does not serve a filter on `placed_at` alone, since the index can only be
walked from its leading column. The script proves that too:

```
Parallel Seq Scan on purchase_orders
  Filter: (placed_at > (now() - '01:00:00'::interval))
```

CI asserts both plans, so "the index helps" is checked rather than claimed.

## Connection pool

```yaml
hikari:
  maximum-pool-size: 10
```

Ten, not two hundred. A pool larger than the database can usefully serve does
not add throughput, it moves the queue from the pool, where you can see it,
into Postgres, where you cannot. Postgres runs a process per connection, and
past roughly `cores * 2` they mostly contend with each other.

The number that actually matters is pool size times replica count against
`max_connections`. Ten replicas of a fifty connection pool is 500 connections
and the default `max_connections` is 100, so the ninth pod starts failing
health checks and nobody connects that to the pool setting.

## The other settings, and why

**`open-in-view: false`.** On by default in Spring Boot, and it keeps the
persistence context open for the whole request. A lazy association touched by
a Jackson serialiser then issues a query from the view layer. That is how an
N+1 gets into production without appearing anywhere in the repository code.

**`ddl-auto: validate`, with Flyway owning the schema.** `update` looks
convenient and silently diverges: it adds columns, never drops them, never
writes an index you did not annotate, and gives you no way to review what it
did before it does it in production.

**Entities never reach Jackson.** `OrderView` is a record. Serialising an
entity directly means Jackson walks lazy associations, and any field added to
the entity is published to the API by accident.

**`@ManyToOne(fetch = LAZY)` written out.** The JPA default is EAGER, which is
the wrong default and the one nobody overrides. Loading one item silently
loads its order, and loading the order loads whatever that eagerly points at.

**The entity is `PurchaseOrder`, not `Order`.** `ORDER` is reserved in SQL, so
the obvious name works until Hibernate generates `from order o1_0` and
Postgres refuses it.

## Layout

```
domain/            three entities, associations lazy and written out
repo/              the queries, each with the reason it is shaped that way
repo/QueryCounter  reads Hibernate's own statement counter
web/               the endpoints, plus /compare which runs all three
db/migration/      Flyway, including the indexes and why each exists
scripts/explain.sh 200k rows and the plans
```

## Running the tests

They need a real Postgres. There is no H2 here: its Postgres compatibility
mode accepts SQL that Postgres rejects, treats `TIMESTAMPTZ` differently, and
has never heard of `BIGSERIAL`. Those differences surface for the first time in
production, which is the worst possible place.

`PostgresTestBase` gets one of two ways. By default Testcontainers starts one.
If `TEST_DATABASE_URL` is set it uses that and starts nothing, which is how
`make test` works on a machine where Testcontainers cannot reach the Docker
daemon. Docker Desktop 29 answers `/info` with HTTP 400 when the call comes
from inside a container, so a build running in a Maven container fails with
"Could not find a valid Docker environment" while Docker is working fine.

## Licence

MIT.
