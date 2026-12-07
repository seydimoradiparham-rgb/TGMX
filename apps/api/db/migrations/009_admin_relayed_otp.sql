-- One-time TGMX login codes requested by users and relayed by an administrator.
ALTER TABLE activation_codes
  ADD COLUMN IF NOT EXISTS encrypted_code TEXT,
  ADD COLUMN IF NOT EXISTS attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
  ADD COLUMN IF NOT EXISTS revealed_at TIMESTAMPTZ;

CREATE INDEX IF NOT EXISTS activation_codes_admin_queue_idx
  ON activation_codes(created_at)
  WHERE consumed_at IS NULL AND revealed_at IS NULL;
