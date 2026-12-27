-- Indexes for the slow endpoints. Not in db/init on purpose: record the "before" numbers first, then
--   docker compose exec -T postgres psql -U lab -d lab < db/indexes.sql
-- To measure "before" again:
--   docker compose exec -T postgres psql -U lab -d lab -c 'DROP INDEX users_email_idx, orders_user_id_idx'

CREATE INDEX IF NOT EXISTS users_email_idx ON users (email);          -- GET /users?email=...
CREATE INDEX IF NOT EXISTS orders_user_id_idx ON orders (user_id);    -- GET /users/{id}/orders (the foreign key)

ANALYZE users, orders;
