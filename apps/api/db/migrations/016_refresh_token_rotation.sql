CREATE TABLE IF NOT EXISTS refresh_sessions (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  token_hash TEXT NOT NULL UNIQUE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  expires_at TIMESTAMPTZ NOT NULL,
  revoked_at TIMESTAMPTZ,
  replaced_by UUID REFERENCES refresh_sessions(id) ON DELETE SET NULL,
  user_agent TEXT,
  ip_address INET
);
CREATE INDEX IF NOT EXISTS refresh_sessions_user_active_idx
  ON refresh_sessions(user_id, expires_at DESC)
  WHERE revoked_at IS NULL;
