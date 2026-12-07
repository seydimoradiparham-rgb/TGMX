-- Native TGMX gifts with explicit, user-selectable collectible upgrades.
CREATE TABLE IF NOT EXISTS gift_types (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  code TEXT NOT NULL UNIQUE CHECK (code ~ '^[a-z0-9_]{2,48}$'),
  title TEXT NOT NULL CHECK (length(title) BETWEEN 1 AND 80),
  description TEXT NOT NULL DEFAULT '',
  artwork_key TEXT NOT NULL DEFAULT '',
  acquisition_price_stars BIGINT NOT NULL DEFAULT 0 CHECK (acquisition_price_stars >= 0),
  currency TEXT NOT NULL DEFAULT 'TGMX_STARS' CHECK (currency = 'TGMX_STARS'),
  is_active BOOLEAN NOT NULL DEFAULT false,
  created_by UUID REFERENCES users(id) ON DELETE SET NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS gift_upgrade_options (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  gift_type_id UUID NOT NULL REFERENCES gift_types(id) ON DELETE CASCADE,
  code TEXT NOT NULL CHECK (code ~ '^[a-z0-9_]{2,48}$'),
  title TEXT NOT NULL CHECK (length(title) BETWEEN 1 AND 80),
  description TEXT NOT NULL DEFAULT '',
  model_key TEXT NOT NULL,
  backdrop_key TEXT NOT NULL,
  symbol_key TEXT NOT NULL,
  preview_artwork_key TEXT NOT NULL DEFAULT '',
  upgrade_price_stars BIGINT NOT NULL CHECK (upgrade_price_stars >= 0),
  is_active BOOLEAN NOT NULL DEFAULT true,
  sort_order INTEGER NOT NULL DEFAULT 0,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (gift_type_id, code),
  UNIQUE (gift_type_id, id)
);

CREATE TABLE IF NOT EXISTS user_gifts (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  owner_id UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
  gift_type_id UUID NOT NULL REFERENCES gift_types(id) ON DELETE RESTRICT,
  serial_number BIGINT GENERATED ALWAYS AS IDENTITY UNIQUE,
  model_key TEXT,
  backdrop_key TEXT,
  symbol_key TEXT,
  status TEXT NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'transferred', 'revoked')),
  acquired_price_stars BIGINT NOT NULL DEFAULT 0 CHECK (acquired_price_stars >= 0),
  acquired_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS user_gifts_owner_history_idx ON user_gifts(owner_id, acquired_at DESC);
CREATE INDEX IF NOT EXISTS user_gifts_type_idx ON user_gifts(gift_type_id, status);

CREATE TABLE IF NOT EXISTS gift_transactions (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_gift_id UUID REFERENCES user_gifts(id) ON DELETE RESTRICT,
  gift_type_id UUID NOT NULL REFERENCES gift_types(id) ON DELETE RESTRICT,
  user_id UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
  actor_id UUID REFERENCES users(id) ON DELETE SET NULL,
  action TEXT NOT NULL CHECK (action IN ('acquire', 'upgrade', 'admin_grant', 'revoke', 'refund')),
  amount_stars BIGINT NOT NULL DEFAULT 0 CHECK (amount_stars >= 0),
  idempotency_key UUID,
  from_option_id UUID,
  to_option_id UUID,
  details JSONB NOT NULL DEFAULT '{}'::jsonb,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT gift_transaction_to_option_fk FOREIGN KEY (gift_type_id, to_option_id)
    REFERENCES gift_upgrade_options(gift_type_id, id),
  CONSTRAINT gift_transaction_from_option_fk FOREIGN KEY (gift_type_id, from_option_id)
    REFERENCES gift_upgrade_options(gift_type_id, id)
);
CREATE UNIQUE INDEX IF NOT EXISTS gift_transactions_idempotency_unique
  ON gift_transactions(user_id, idempotency_key) WHERE idempotency_key IS NOT NULL;
CREATE INDEX IF NOT EXISTS gift_transactions_user_history_idx ON gift_transactions(user_id, created_at DESC);
