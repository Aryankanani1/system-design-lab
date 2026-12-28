# Step 3: Postgres

## What I built

- Postgres 18 in Docker Compose with a named volume (`pgdata`), so the data survives restarts.
- `db/init/01-schema.sql` and `02-seed.sql`: `users` (100,000 rows), `orders` (1,000,000 rows, about 10 per user),
  `products` (1,000 rows). First start of an empty volume loads it in about 25 s. Only primary keys at first.
- `db/indexes.sql`: `users_email_idx` on `users(email)`, `orders_user_id_idx` on `orders(user_id)`. Built in 3.4 s, 13 MB.
- backend-service: the `Thread.sleep` is gone; every endpoint runs SQL through Spring's `JdbcClient` and the
  HikariCP pool (10 connections per backend by default, `DB_POOL_SIZE` to change it).

## Numbers: before and after the indexes

wrk through the L7 balancer, 50 connections, 10 s, random user per request, warm JVM. Apple M1, 8 cores,
everything on one laptop.

| Endpoint | Query | Before: req/s | p50 | p99 | After: req/s | p50 | p99 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `/users/{id}` | primary key | 5,581 | 7.6 ms | 26 ms | 5,472 | 7.7 ms | 33 ms |
| `/users?email=` | search by email | 498 | 95 ms | 194 ms | 6,033 | 7.1 ms | 24 ms |
| `/users/{id}/orders` | orders of one user | 56 | 796 ms | 1.65 s | 3,362 | 13 ms | 44 ms |
| `/stats/top-users` | totals over 1M orders | 4.8 | 9.1 s | 9.7 s | 6.0 | 6.3 s | 9.6 s |

`/stats/top-users` with a single connection (the query alone, no queueing): 3.7 req/s, p50 260 ms, p99 393 ms.
Before the indexes, 35 of its requests timed out after 10 s at 50 connections.

## EXPLAIN ANALYZE

| Query | Before | After |
| --- | --- | --- |
| `/users/{id}` | Index Scan on users_pkey, 0.2 ms | same |
| `/users?email=` | Seq Scan on users, 99,999 rows removed by filter, 14.8 ms | Index Scan on users_email_idx, 0.3 ms |
| `/users/{id}/orders` | Parallel Seq Scan on orders (3 processes), 999,990 rows removed, 79.5 ms | Bitmap Index Scan on orders_user_id_idx, 9 heap blocks, 1.5 ms |
| `/stats/top-users` | Seq Scan (1,000,000 rows), HashAggregate (99,993 groups), top-N sort, 392 ms | same plan, index not used, 594 ms (the aggregate spilled 240 kB to disk) |

## N+1

The first 50 users with their orders, 10 connections, indexes in place. Both return the same data.

| Strategy | Queries per request | req/s | p50 | p99 |
| --- | --- | --- | --- | --- |
| loop (`strategy=loop`) | 51 | 119 | 65 ms | 111 ms |
| JOIN (`strategy=join`) | 1 | 525 | 12 ms | 74 ms |

The JOIN's plan is a Nested Loop doing the same 50 index lookups (`loops=50` on orders_user_id_idx).

## Connection pool

200 connections at once to backend-1 (pool of 10), `/stats/top-users`, 40 s:
10.8 req/s, p50 17.5 s, p99 19.2 s. Postgres always had exactly 10 queries running and used 800-870% CPU;
backend-1 used 3-18% CPU. HikariCP logged `total=10, active=10, idle=0, waiting=189` and 4 requests failed
after waiting 30 s for a connection.

Pool size on backend-1, 50 connections, 15 s (time in Postgres = queries running ÷ req/s, Little's law):

| Pool size | req/s | p50 | Postgres CPU (800% = 8 cores) | Time per query in Postgres |
| --- | --- | --- | --- | --- |
| 2 | 5.6 | 6.8 s | 205% | 357 ms |
| 5 | 8.2 | 4.9 s | 501% | 610 ms |
| 10 | 9.3 | 4.5 s | 837% | 1,075 ms |
| 20 | 7.4 | 5.0 s | 823% | 2,703 ms |
| 40 | 8.4 | 4.8 s | 828% | 4,762 ms |

All three backends through L7 (30 connections in total) reached 6.0 req/s on the same endpoint.

## Transaction

`POST /orders` inserts the order and lowers the stock in one `@Transactional` method.

| Request | HTTP | orders | stock of product 5 |
| --- | --- | --- | --- |
| start | | 1,000,000 | 1,000 |
| order 2 items | 201 | 1,000,001 | 998 |
| same, `?simulateFailure=true` (fails after both writes) | 500 | 1,000,001 | 998 |
| 5,000 items (more than the stock) | 409 | 1,000,001 | 998 |
| unknown user | 400 | 1,000,001 | 998 |

## How to read a plan (in my own words)

`EXPLAIN` shows the plan Postgres picked; `EXPLAIN (ANALYZE, BUFFERS)` also runs the query and shows what
really happened (careful with writes: ANALYZE executes them). A plan is a tree, and the most indented line runs
first: each node feeds its rows to the node above it.

What I look at on each node:

- **The node type.** `Seq Scan` reads every row of the table. `Index Scan` uses an index to jump to the rows it
  needs, `Bitmap Index Scan` + `Bitmap Heap Scan` does the same for a handful of rows spread over the table,
  and `Index Only Scan` answers from the index without touching the table.
- **`actual time=A..B`**: milliseconds until the first row and until the last row of that node.
- **`rows=`**: how many rows the node actually produced. With **`loops=N`** the node ran N times, so multiply.
- **`Rows Removed by Filter`**: rows read and thrown away. This is wasted work.
- **`Buffers: shared hit=... read=...`**: 8 kB pages found in memory (hit) or read from disk (read).
- **`Execution Time`** at the bottom: the whole query.

How I decide what to do:

1. A `Seq Scan` that removes almost every row and returns a few is a missing index. `/users?email=` read
   100,000 rows to return 1 (14.8 ms); with an index on `email` it became an Index Scan (0.3 ms).
   `/users/{id}/orders` read 1,000,000 orders to return 9 (79.5 ms) because a foreign key is not an index;
   with an index on `user_id` it became a Bitmap Index Scan (1.5 ms).
2. A `Seq Scan` that keeps almost every row can't be fixed with an index. `/stats/top-users` has to add up all
   1,000,000 orders, so the plan stayed the same with or without indexes (about 400-600 ms). The fix is to do the
   work less often: a cache (Step 4) or a precomputed summary table.
3. `Disk Usage` on a Sort or HashAggregate means it ran out of `work_mem` and spilled to disk. The top-users
   aggregate spilled 240 kB.
4. A node with `loops=50` is the same small lookup 50 times. In the JOIN for the N+1 test that was fine (each
   loop was an index lookup inside Postgres); the slow part of N+1 is doing those 50 lookups as 50 separate
   round trips from the application.

## Why a bigger connection pool isn't always faster (in my own words)

A bigger pool doesn't mean more throughput. The database has a limited number of CPU cores, and connections
don't add cores. A good starting point is connections = (cores × 2) + effective spindle count: 8 × 2 + 0 = 16
for my Postgres, since the data fits in memory, and my measurements peaked at 10. Past that limit the queries
compete for the same cores, memory and caches. Each query gets slower (about 1 s at pool 10, 4.8 s at pool 40)
while throughput stays flat (9.3 vs 8.4 req/s).

## What surprised me

More connections didn't mean faster output. I expected a bigger pool to finish more queries, but the extra
connections only ended up waiting. Where they waited depended on the pool size:

- Pool of 2: requests waited in HikariCP's queue while 6 of Postgres's 8 cores sat idle (205% CPU, 5.6 req/s).
- Pool of 10: all 8 cores busy (837% CPU), the peak at 9.3 req/s.
- Pool of 40: nothing idle, but 40 queries took turns on 8 cores, so each took 4.8 s instead of about 1 s (8.4 req/s).

Throughput is capped by the database's CPU. The best pool size keeps those cores busy and stops there. Above that,
extra connections don't do more work; they make every query slower and move the waiting from the pool, where it
is cheap, into Postgres, where it costs memory and CPU.
