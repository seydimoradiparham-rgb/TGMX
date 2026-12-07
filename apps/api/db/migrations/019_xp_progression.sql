ALTER TABLE users ADD COLUMN IF NOT EXISTS level_locked BOOLEAN NOT NULL DEFAULT false;

CREATE TABLE IF NOT EXISTS user_xp_ledger (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  amount INTEGER NOT NULL CHECK (amount > 0),
  reason TEXT NOT NULL CHECK (length(reason) BETWEEN 2 AND 160),
  source_key TEXT UNIQUE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS user_xp_ledger_user_idx ON user_xp_ledger(user_id, created_at DESC);

CREATE TABLE IF NOT EXISTS user_xp_totals (
  user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  total_xp BIGINT NOT NULL DEFAULT 0 CHECK (total_xp >= 0),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE OR REPLACE FUNCTION award_message_xp() RETURNS trigger AS $$
DECLARE
  awarded INTEGER;
  total BIGINT;
BEGIN
  PERFORM pg_advisory_xact_lock(hashtext(NEW.sender_id::text));
  IF NEW.sender_id IS NULL OR length(btrim(NEW.body)) = 0 THEN
    RETURN NEW;
  END IF;
  IF EXISTS (
    SELECT 1 FROM user_xp_ledger
    WHERE user_id = NEW.sender_id AND created_at > now() - interval '30 seconds'
  ) THEN
    RETURN NEW;
  END IF;
  IF (
    SELECT count(*) FROM user_xp_ledger
    WHERE user_id = NEW.sender_id AND created_at >= date_trunc('day', now())
  ) >= 20 THEN
    RETURN NEW;
  END IF;
  INSERT INTO user_xp_ledger(user_id, amount, reason, source_key)
  VALUES (NEW.sender_id, 1, 'پیام روزانه', 'message:' || NEW.id::text)
  ON CONFLICT(source_key) DO NOTHING;
  GET DIAGNOSTICS awarded = ROW_COUNT;
  IF awarded = 0 THEN RETURN NEW; END IF;
  INSERT INTO user_xp_totals(user_id, total_xp)
  VALUES (NEW.sender_id, 1)
  ON CONFLICT(user_id) DO UPDATE
    SET total_xp = user_xp_totals.total_xp + 1, updated_at = now()
  RETURNING total_xp INTO total;
  UPDATE users SET level = LEAST(1000, floor(sqrt(total::numeric / 100.0))::integer + 1),
                   updated_at = now()
  WHERE id = NEW.sender_id AND level_locked = false;
  RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS messages_award_xp ON messages;
CREATE TRIGGER messages_award_xp
AFTER INSERT ON messages
FOR EACH ROW EXECUTE FUNCTION award_message_xp();
