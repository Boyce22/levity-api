-- Receipt of Idempotency-Key, written in the same transaction as the effect.
-- Cleanup is a leader job by keyset on expires_at. Retention is 24 hours (see IdempotencyStore).

CREATE TABLE idempotency_receipts (
  actor_id uuid NOT NULL,
  idempotency_key varchar(128) NOT NULL,
  request_hash char(64) NOT NULL,
  status_code int NOT NULL,
  response_body text,
  created_at timestamptz NOT NULL DEFAULT now(),
  expires_at timestamptz NOT NULL,
  CONSTRAINT pk_idempotency_receipts PRIMARY KEY (actor_id, idempotency_key)
);
CREATE INDEX idx_idempotency_receipts_expires ON idempotency_receipts (expires_at, actor_id, idempotency_key);
