-- Server-authoritative Stars catalog. Prices are display metadata in USD; no payment processor.
CREATE TABLE IF NOT EXISTS stars_packages (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  code TEXT NOT NULL UNIQUE CHECK (code ~ '^[a-z0-9_]{2,48}$'),
  title TEXT NOT NULL CHECK (length(title) BETWEEN 1 AND 80),
  amount BIGINT NOT NULL CHECK (amount BETWEEN 1 AND 1000000000),
  price_minor BIGINT NOT NULL CHECK (price_minor >= 0),
  currency CHAR(3) NOT NULL DEFAULT 'USD' CHECK (currency = 'USD'),
  is_active BOOLEAN NOT NULL DEFAULT true,
  created_by UUID REFERENCES users(id) ON DELETE SET NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS stars_packages_active_idx ON stars_packages(is_active, amount);
