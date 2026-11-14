BEGIN;
CREATE TABLE IF NOT EXISTS coffee_diagram_runs (
  id text PRIMARY KEY,
  owner_id text NOT NULL,
  request_id text NOT NULL,
  input jsonb NOT NULL,
  steps jsonb NOT NULL DEFAULT '[]',
  phase text NOT NULL DEFAULT 'queued',
  status text NOT NULL DEFAULT 'queued',
  version bigint NOT NULL DEFAULT 1,
  order_id text REFERENCES coffee_orders(id),
  receipt_acknowledged boolean NOT NULL DEFAULT false,
  next_at timestamptz NOT NULL DEFAULT now(),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(owner_id, request_id)
);
CREATE INDEX IF NOT EXISTS coffee_diagram_owner ON coffee_diagram_runs(owner_id,created_at DESC);
CREATE INDEX IF NOT EXISTS coffee_diagram_pending ON coffee_diagram_runs(next_at)
  WHERE status IN ('queued','running');
COMMIT;
