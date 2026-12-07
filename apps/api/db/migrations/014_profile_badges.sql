ALTER TABLE users
  ADD COLUMN IF NOT EXISTS badge_verified BOOLEAN NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS badge_major BOOLEAN NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS badge_official BOOLEAN NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS badge_creator BOOLEAN NOT NULL DEFAULT false;

CREATE INDEX IF NOT EXISTS users_public_badges_idx
  ON users (badge_verified, badge_major, badge_official, badge_creator)
  WHERE status = 'active';
