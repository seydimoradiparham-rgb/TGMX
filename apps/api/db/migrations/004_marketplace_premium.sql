-- Additional marketplace ownership and TGMX Premium support.
ALTER TABLE users ADD COLUMN IF NOT EXISTS vanity_number TEXT;
DO $$ BEGIN
  ALTER TABLE users ADD CONSTRAINT users_vanity_number_format CHECK (vanity_number IS NULL OR vanity_number ~ '^[0-9]{3,16}$');
EXCEPTION WHEN duplicate_object THEN NULL; END $$;
CREATE UNIQUE INDEX IF NOT EXISTS users_vanity_number_unique ON users(vanity_number) WHERE vanity_number IS NOT NULL;
ALTER TABLE marketplace_assets ADD COLUMN IF NOT EXISTS current_owner_id UUID REFERENCES users(id) ON DELETE SET NULL;
ALTER TABLE marketplace_assets ADD COLUMN IF NOT EXISTS gift_id UUID REFERENCES gifts(id) ON DELETE RESTRICT;
CREATE TABLE IF NOT EXISTS premium_plans (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(), code TEXT NOT NULL UNIQUE,
  title TEXT NOT NULL, description TEXT NOT NULL DEFAULT '',
  price_minor BIGINT NOT NULL CHECK (price_minor >= 0), currency CHAR(3) NOT NULL DEFAULT 'EUR',
  duration_days INTEGER NOT NULL CHECK (duration_days > 0),
  features JSONB NOT NULL DEFAULT '[]'::jsonb, is_active BOOLEAN NOT NULL DEFAULT true,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(), updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS premium_subscriptions (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  plan_id UUID NOT NULL REFERENCES premium_plans(id) ON DELETE RESTRICT,
  starts_at TIMESTAMPTZ NOT NULL DEFAULT now(), ends_at TIMESTAMPTZ NOT NULL,
  status TEXT NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'expired', 'revoked')),
  granted_by UUID REFERENCES users(id) ON DELETE SET NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(), CHECK (ends_at > starts_at)
);
CREATE UNIQUE INDEX IF NOT EXISTS premium_one_active_per_user ON premium_subscriptions(user_id) WHERE status = 'active';
CREATE INDEX IF NOT EXISTS premium_subscriptions_expiry_idx ON premium_subscriptions(ends_at) WHERE status = 'active';
