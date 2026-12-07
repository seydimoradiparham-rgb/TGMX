-- Track a gift's selected collectible upgrade and prevent repeated charges.
ALTER TABLE user_gifts
  ADD COLUMN IF NOT EXISTS current_option_id UUID,
  ADD COLUMN IF NOT EXISTS upgraded_at TIMESTAMPTZ;

DO $$ BEGIN
  ALTER TABLE user_gifts
    ADD CONSTRAINT user_gifts_current_option_fk
    FOREIGN KEY (gift_type_id, current_option_id)
    REFERENCES gift_upgrade_options(gift_type_id, id);
EXCEPTION WHEN duplicate_object THEN NULL; END $$;
