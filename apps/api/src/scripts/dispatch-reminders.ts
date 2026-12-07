import "dotenv/config";
import { Pool } from "pg";

const databaseUrl = process.env.DATABASE_URL;
if (!databaseUrl) throw new Error("DATABASE_URL must be configured");
const pool = new Pool({ connectionString: databaseUrl });

try {
  const client = await pool.connect();
  try {
    await client.query("BEGIN");
    const due = await client.query<{
      event_id: string; user_id: string; title: string; body: string;
    }>(
      `SELECT r.event_id, r.user_id, e.title, e.body
       FROM event_reminders r JOIN platform_events e ON e.id = r.event_id
       WHERE r.delivered_at IS NULL AND r.remind_at <= now()
       ORDER BY r.remind_at ASC
       LIMIT 500 FOR UPDATE OF r SKIP LOCKED`
    );
    for (const reminder of due.rows) {
      await client.query(
        `INSERT INTO app_notifications(user_id, kind, title, body, payload)
         VALUES ($1, 'event', $2, $3, jsonb_build_object('eventId', $4))`,
        [reminder.user_id, `یادآوری رویداد: ${reminder.title}`, reminder.body, reminder.event_id]
      );
      await client.query(
        "UPDATE event_reminders SET delivered_at = now() WHERE event_id = $1 AND user_id = $2",
        [reminder.event_id, reminder.user_id]
      );
    }
    await client.query("COMMIT");
    console.log(`Delivered ${due.rowCount} event reminders`);
  } catch (error) {
    await client.query("ROLLBACK").catch(() => undefined);
    throw error;
  } finally { client.release(); }
} finally {
  await pool.end();
}
