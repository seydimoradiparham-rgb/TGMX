ALTER TABLE media_assets ADD COLUMN IF NOT EXISTS expires_at TIMESTAMPTZ;
UPDATE media_assets SET expires_at = created_at + interval '15 minutes'
WHERE status = 'pending' AND expires_at IS NULL;
ALTER TABLE media_assets DROP CONSTRAINT IF EXISTS media_assets_status_check;
ALTER TABLE media_assets ADD CONSTRAINT media_assets_status_check
  CHECK (status IN ('pending', 'ready', 'rejected', 'expired', 'deleting'));
CREATE INDEX IF NOT EXISTS media_assets_pending_expiry_idx
  ON media_assets(expires_at) WHERE status = 'pending';
CREATE INDEX IF NOT EXISTS media_assets_uploader_usage_idx
  ON media_assets(uploader_id, created_at DESC);
