BEGIN;
CREATE TABLE IF NOT EXISTS coffee_shop (
    id integer PRIMARY KEY CHECK (id=1),
    subtitle text NOT NULL CHECK (length(btrim(subtitle)) BETWEEN 1 AND 80),
    version bigint NOT NULL DEFAULT 1 CHECK (version>=1)
);
INSERT INTO coffee_shop(id,subtitle) VALUES(1,'neighborhood counter, pickup only')
ON CONFLICT (id) DO NOTHING;
COMMIT;
