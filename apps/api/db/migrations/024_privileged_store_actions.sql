-- Idempotent privileged Stars/Premium store actions. No payment processing is involved.
ALTER TABLE stars_ledger ADD COLUMN IF NOT EXISTS idempotency_key UUID;
CREATE UNIQUE INDEX IF NOT EXISTS stars_ledger_user_idempotency_unique
  ON stars_ledger(user_id, idempotency_key) WHERE idempotency_key IS NOT NULL;

CREATE TABLE IF NOT EXISTS premium_grant_requests (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  plan_id UUID NOT NULL REFERENCES premium_plans(id) ON DELETE RESTRICT,
  idempotency_key UUID NOT NULL,
  subscription_id UUID REFERENCES premium_subscriptions(id) ON DELETE SET NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE(user_id, idempotency_key)
);

-- Store prices are display-only USD labels; no external checkout is configured.
ALTER TABLE premium_plans ALTER COLUMN currency SET DEFAULT 'USD';
UPDATE premium_plans SET currency = 'USD' WHERE currency = 'EUR';
