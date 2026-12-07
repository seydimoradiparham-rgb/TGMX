-- TGMX Stars: an internal, non-cash wallet with an immutable transaction ledger.
CREATE TABLE IF NOT EXISTS stars_wallets (
  user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  balance BIGINT NOT NULL DEFAULT 0 CHECK (balance >= 0),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS stars_ledger (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
  actor_id UUID REFERENCES users(id) ON DELETE SET NULL,
  delta BIGINT NOT NULL CHECK (delta <> 0),
  balance_after BIGINT NOT NULL CHECK (balance_after >= 0),
  reason TEXT NOT NULL CHECK (length(reason) BETWEEN 3 AND 240),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS stars_ledger_user_history_idx ON stars_ledger(user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS stars_ledger_actor_history_idx ON stars_ledger(actor_id, created_at DESC);
