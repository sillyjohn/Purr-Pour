BEGIN;
SELECT pg_advisory_xact_lock(771102);
ALTER TABLE coffee_orders ADD COLUMN IF NOT EXISTS latest_started_at timestamptz,
  ADD COLUMN IF NOT EXISTS first_ready_at timestamptz;
INSERT INTO coffee_migrations(version) VALUES(3) ON CONFLICT DO NOTHING;
COMMIT;
