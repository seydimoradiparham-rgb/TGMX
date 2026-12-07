-- Call session and WebRTC signalling metadata. Media transport still requires STUN/TURN deployment.
CREATE TABLE IF NOT EXISTS call_sessions (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  conversation_id UUID NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
  caller_id UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
  call_type TEXT NOT NULL CHECK (call_type IN ('audio', 'video')),
  state TEXT NOT NULL DEFAULT 'ringing' CHECK (state IN ('ringing', 'active', 'rejected', 'ended', 'missed')),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  accepted_at TIMESTAMPTZ,
  ended_at TIMESTAMPTZ
);
CREATE UNIQUE INDEX IF NOT EXISTS call_sessions_one_active_per_conversation
  ON call_sessions(conversation_id) WHERE state IN ('ringing', 'active');
CREATE TABLE IF NOT EXISTS call_participants (
  call_id UUID NOT NULL REFERENCES call_sessions(id) ON DELETE CASCADE,
  user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  joined_at TIMESTAMPTZ,
  left_at TIMESTAMPTZ,
  PRIMARY KEY(call_id, user_id)
);
CREATE INDEX IF NOT EXISTS call_participants_user_idx ON call_participants(user_id, call_id);
