-- Explicit development migration. Never run automatically at application startup.
BEGIN;
SELECT pg_advisory_xact_lock(771102);
CREATE TABLE IF NOT EXISTS coffee_migrations(version integer PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now());
DO $$ BEGIN
IF NOT EXISTS (SELECT 1 FROM coffee_migrations WHERE version=2) THEN
  LOCK TABLE coffee_orders, coffee_menu, coffee_outbox IN ACCESS EXCLUSIVE MODE;
  ALTER TABLE coffee_orders ADD COLUMN version bigint NOT NULL DEFAULT 1,
    ADD COLUMN legacy_collected boolean NOT NULL DEFAULT false,
    ADD COLUMN first_started_at timestamptz,
    ADD COLUMN latest_ready_at timestamptz;
  UPDATE coffee_orders SET legacy_collected=(status='collected');
  ALTER TABLE coffee_orders DROP CONSTRAINT coffee_orders_status_check;
  UPDATE coffee_orders SET status=CASE status WHEN 'accepted' THEN 'placed'
    WHEN 'preparing' THEN 'inprogress' WHEN 'ready' THEN 'complete' WHEN 'collected' THEN 'complete' ELSE status END;
  ALTER TABLE coffee_orders ADD CONSTRAINT coffee_orders_status_check CHECK(status IN ('placed','inprogress','complete','cancelled'));
  ALTER TABLE coffee_menu ADD COLUMN version bigint NOT NULL DEFAULT 1,
    ADD COLUMN archived_at timestamptz, ADD COLUMN created_at timestamptz NOT NULL DEFAULT now(),
    ADD COLUMN updated_at timestamptz NOT NULL DEFAULT now();
  CREATE TABLE coffee_revisions(id integer PRIMARY KEY CHECK(id=1),queue_version bigint NOT NULL DEFAULT 1,catalog_revision bigint NOT NULL DEFAULT 1);
  INSERT INTO coffee_revisions(id) VALUES(1);
  CREATE TABLE coffee_queue(order_id text PRIMARY KEY REFERENCES coffee_orders(id),rank bigint NOT NULL,
    CONSTRAINT coffee_queue_rank_key UNIQUE(rank) DEFERRABLE INITIALLY DEFERRED);
  INSERT INTO coffee_queue SELECT id,row_number() OVER(ORDER BY created_at,id) FROM coffee_orders WHERE status IN ('placed','inprogress');
  CREATE TABLE coffee_history(
    order_id text NOT NULL REFERENCES coffee_orders(id),version bigint NOT NULL,before_status text,
    status text NOT NULL,actor text NOT NULL,role text NOT NULL,reason text NOT NULL,
    request_id text NOT NULL,at timestamptz NOT NULL DEFAULT now(),PRIMARY KEY(order_id,version));
  INSERT INTO coffee_history(order_id,version,status,actor,role,reason,request_id,at)
    SELECT id,1,status,'migration','system','Legacy status mapped; original preparation and pickup times unknown','migration',updated_at FROM coffee_orders;
  CREATE TABLE coffee_order_lines(
    order_id text NOT NULL REFERENCES coffee_orders(id),line_number integer NOT NULL,
    menu_item_id text REFERENCES coffee_menu(id),name text NOT NULL,category text NOT NULL,
    quantity integer NOT NULL CHECK(quantity>0),unit_price_cents integer NOT NULL CHECK(unit_price_cents>=0),
    snapshot jsonb NOT NULL,PRIMARY KEY(order_id,line_number));
  -- Names alone do not prove stable attribution. Do not guess legacy item IDs.
  INSERT INTO coffee_order_lines
    SELECT o.id,l.ordinality,NULL,l.value->>'name','legacy-unknown',(l.value->>'quantity')::integer,
      (l.value->>'unitPriceCents')::integer,l.value || '{"menuItemId":null,"category":"legacy-unknown"}'::jsonb
    FROM coffee_orders o CROSS JOIN LATERAL jsonb_array_elements(o.lines) WITH ORDINALITY l(value,ordinality);
  UPDATE coffee_orders o SET lines=(SELECT jsonb_agg(l.snapshot ORDER BY l.line_number) FROM coffee_order_lines l WHERE l.order_id=o.id);
  CREATE TABLE coffee_requests(actor text NOT NULL,operation text NOT NULL,request_id text NOT NULL,
    fingerprint jsonb NOT NULL,response jsonb NOT NULL,created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(actor,operation,request_id));
  ALTER TABLE coffee_outbox ADD COLUMN attempts integer NOT NULL DEFAULT 0,
    ADD COLUMN next_attempt_at timestamptz NOT NULL DEFAULT now(),
    ADD COLUMN lease_until timestamptz, ADD COLUMN claim text;
  -- Legacy undelivered messages use an obsolete shape. Convert to safe invalidations.
  UPDATE coffee_outbox SET payload=jsonb_build_object('type','order.updated','aggregateId',payload->>'id',
    'aggregateVersion',1,'occurredAt',created_at,'data',jsonb_build_object('id',payload->>'id'));
  CREATE INDEX coffee_lines_report_idx ON coffee_order_lines(menu_item_id,category,order_id);
  CREATE INDEX coffee_menu_archive_idx ON coffee_menu(archived_at,(data->>'category'));
  CREATE INDEX coffee_outbox_delivery_idx ON coffee_outbox(next_attempt_at,lease_until,created_at);
  INSERT INTO coffee_migrations(version) VALUES(2);
END IF;
END $$;
COMMIT;
