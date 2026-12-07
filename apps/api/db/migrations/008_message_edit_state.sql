-- Add edit timestamps while retaining the existing soft-delete model.
ALTER TABLE messages
  ADD COLUMN IF NOT EXISTS edited_at TIMESTAMPTZ;

CREATE INDEX IF NOT EXISTS messages_conversation_updated_idx
  ON messages (conversation_id, edited_at DESC)
  WHERE edited_at IS NOT NULL AND deleted_at IS NULL;
