-- Fake data. The fixed seed gives every fresh volume the same rows, so numbers stay comparable.
SELECT setseed(0.42);

-- 100,000 users: user1@example.com ... user100000@example.com
INSERT INTO users (id, name, email, created_at)
SELECT n, 'User ' || n, 'user' || n || '@example.com', now() - n * interval '1 minute'
FROM generate_series(1, 100000) AS n;

-- 1,000 products with plenty of stock
INSERT INTO products (id, name, price_cents, stock)
SELECT n, 'Product ' || n, 100 + floor(random() * 9900)::int, 1000
FROM generate_series(1, 1000) AS n;

-- 1,000,000 orders spread over random users (about 10 each) and the last year
INSERT INTO orders (user_id, product_id, quantity, amount_cents, created_at)
SELECT user_id, product_id, quantity, quantity * unit_cents, created_at
FROM (
    SELECT 1 + floor(random() * 100000)::bigint     AS user_id,
           1 + floor(random() * 1000)::bigint       AS product_id,
           1 + floor(random() * 5)::int             AS quantity,
           100 + floor(random() * 9900)::int        AS unit_cents,
           now() - random() * interval '365 days'   AS created_at
    FROM generate_series(1, 1000000)
) AS t;

-- Fresh statistics for the planner, and a visibility map so index-only scans are possible.
VACUUM ANALYZE;
