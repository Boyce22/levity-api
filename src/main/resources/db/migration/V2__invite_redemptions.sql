-- Ledger of invite quota. current_uses on workspace_invites stays the balance;
-- each successful accept inserts one row in the same transaction.
-- A job can rebuild current_uses from this table (see architecture/ownership.json).
-- TRUNCATE of either table, or session_replication_role = replica, desynchronizes the counter.

CREATE TABLE invite_redemptions (
  id uuid NOT NULL,
  invite_id uuid NOT NULL,
  user_id uuid NOT NULL,
  redeemed_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_invite_redemptions PRIMARY KEY (id),
  CONSTRAINT fk_invite_redemptions_invite FOREIGN KEY (invite_id) REFERENCES workspace_invites (id) ON DELETE CASCADE,
  CONSTRAINT fk_invite_redemptions_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
);
CREATE INDEX idx_invite_redemptions_invite ON invite_redemptions (invite_id, redeemed_at, id);
