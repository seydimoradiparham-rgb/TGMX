CREATE TABLE IF NOT EXISTS push_outbox (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  notification_id UUID NOT NULL UNIQUE REFERENCES app_notifications(id) ON DELETE CASCADE,
  user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  status TEXT NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','sending','sent','failed')),
  attempts INTEGER NOT NULL DEFAULT 0,
  available_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  locked_at TIMESTAMPTZ,
  sent_at TIMESTAMPTZ,
  last_error TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS push_outbox_due_idx ON push_outbox(available_at, created_at)
  WHERE status IN ('pending','sending');

CREATE OR REPLACE FUNCTION enqueue_app_notification_push() RETURNS trigger AS $$
BEGIN
  INSERT INTO push_outbox(notification_id, user_id)
  VALUES (NEW.id, NEW.user_id)
  ON CONFLICT(notification_id) DO NOTHING;
  RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS app_notifications_push_enqueue ON app_notifications;
CREATE TRIGGER app_notifications_push_enqueue
AFTER INSERT ON app_notifications
FOR EACH ROW EXECUTE FUNCTION enqueue_app_notification_push();
