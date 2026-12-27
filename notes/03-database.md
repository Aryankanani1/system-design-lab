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

## Why a bigger connection pool isn't always faster (in my own words)

## What surprised me
