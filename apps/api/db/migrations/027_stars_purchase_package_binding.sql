-- Bind privileged Stars idempotency records to the exact catalog package.
ALTER TABLE stars_ledger
  ADD COLUMN IF NOT EXISTS package_id UUID REFERENCES stars_packages(id) ON DELETE SET NULL;
