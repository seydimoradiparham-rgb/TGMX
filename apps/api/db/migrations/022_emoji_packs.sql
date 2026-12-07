CREATE TABLE IF NOT EXISTS emoji_packs (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  owner_user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  title TEXT NOT NULL CHECK (char_length(title) BETWEEN 1 AND 64),
  short_name TEXT NOT NULL UNIQUE CHECK (short_name ~ '^[a-z0-9_]{4,40}$'),
  emojis JSONB NOT NULL CHECK (jsonb_typeof(emojis) = 'array' AND jsonb_array_length(emojis) BETWEEN 1 AND 100),
  visibility TEXT NOT NULL DEFAULT 'public' CHECK (visibility IN ('public', 'private')),
  is_published BOOLEAN NOT NULL DEFAULT false,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS emoji_packs_owner_idx ON emoji_packs(owner_user_id, updated_at DESC);
CREATE INDEX IF NOT EXISTS emoji_packs_public_idx ON emoji_packs(is_published, visibility, title);
CREATE TABLE IF NOT EXISTS emoji_pack_installs (
  user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  pack_id UUID NOT NULL REFERENCES emoji_packs(id) ON DELETE CASCADE,
  installed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY(user_id, pack_id)
);
CREATE INDEX IF NOT EXISTS emoji_pack_installs_user_idx ON emoji_pack_installs(user_id, installed_at DESC);
