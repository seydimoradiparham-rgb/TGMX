-- Authentication support indexes and constraints.
-- Run after 001_initial.sql.
CREATE INDEX IF NOT EXISTS activation_codes_live_user_idx
  ON activation_codes(user_id, expires_at DESC)
  WHERE consumed_at IS NULL;
CREATE INDEX IF NOT EXISTS users_active_phone_idx
  ON users(phone_e164) WHERE status = 'active';
CREATE UNIQUE INDEX IF NOT EXISTS activation_codes_code_hash_unique
  ON activation_codes(code_hash);
