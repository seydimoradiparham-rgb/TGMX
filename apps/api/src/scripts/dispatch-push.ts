import "dotenv/config";
import { cert, getApps, initializeApp } from "firebase-admin/app";
import { getMessaging } from "firebase-admin/messaging";
import { Pool } from "pg";

const databaseUrl = process.env.DATABASE_URL;
const rawCredentials = process.env.FCM_SERVICE_ACCOUNT_JSON;
if (!databaseUrl) throw new Error("DATABASE_URL must be configured");
if (!rawCredentials) throw new Error("FCM_SERVICE_ACCOUNT_JSON must be configured");
const serviceAccount = JSON.parse(rawCredentials) as {
  project_id: string; client_email: string; private_key: string;
};
if (!serviceAccount.project_id || !serviceAccount.client_email || !serviceAccount.private_key) {
  throw new Error("FCM_SERVICE_ACCOUNT_JSON is missing required service-account fields");
}
const app = getApps()[0] ?? initializeApp({ credential: cert({
  projectId: serviceAccount.project_id,
  clientEmail: serviceAccount.client_email,
  privateKey: serviceAccount.private_key.replace(/\\n/g, "\n")
}) });
const messaging = getMessaging(app);
const pool = new Pool({ connectionString: databaseUrl });

type Delivery = {
  id: string; notification_id: string; user_id: string;
  title: string; body: string; kind: string; payload: Record<string, unknown>;
};

async function claimBatch(): Promise<Delivery[]> {
  const client = await pool.connect();
  try {
    await client.query("BEGIN");
    const claimed = await client.query<{ id: string; notification_id: string; user_id: string }>(
      `SELECT o.id, o.notification_id, o.user_id
       FROM push_outbox o
       WHERE (o.status = 'pending' AND o.available_at <= now())
          OR (o.status = 'sending' AND o.locked_at < now() - interval '5 minutes')
       ORDER BY o.created_at
       FOR UPDATE SKIP LOCKED LIMIT 100`
    );
    if (!claimed.rowCount) { await client.query("COMMIT"); return []; }
    const ids = claimed.rows.map(row => row.id);
    await client.query(
      "UPDATE push_outbox SET status = 'sending', locked_at = now(), attempts = attempts + 1 WHERE id = ANY($1::uuid[])",
      [ids]
    );
    const result = await client.query<Delivery>(
      `SELECT o.id, o.notification_id, o.user_id, n.title, n.body, n.kind, n.payload
       FROM push_outbox o JOIN app_notifications n ON n.id = o.notification_id
       WHERE o.id = ANY($1::uuid[])`,
      [ids]
    );
    await client.query("COMMIT");
    return result.rows;
  } catch (error) {
    await client.query("ROLLBACK").catch(() => undefined);
    throw error;
  } finally { client.release(); }
}

async function deliver(item: Delivery): Promise<void> {
  const devices = await pool.query<{ id: string; device_token: string }>(
    "SELECT id, device_token FROM push_devices WHERE user_id = $1 AND provider = 'fcm'",
    [item.user_id]
  );
  if (!devices.rowCount) {
    await pool.query("UPDATE push_outbox SET status = 'sent', sent_at = now(), locked_at = NULL WHERE id = $1", [item.id]);
    return;
  }
  const payloadData: Record<string, string> = { notificationId: item.notification_id, kind: item.kind };
  for (const [key, value] of Object.entries(item.payload ?? {})) {
    if (typeof value === "string" || typeof value === "number" || typeof value === "boolean") payloadData[key] = String(value);
  }
  let delivered = 0;
  const invalid: string[] = [];
  for (let offset = 0; offset < devices.rows.length; offset += 500) {
    const batch = devices.rows.slice(offset, offset + 500);
    const response = await messaging.sendEachForMulticast({
      tokens: batch.map(device => device.device_token),
      notification: { title: item.title, body: item.body },
      data: payloadData,
      android: { priority: "high", notification: { channelId: "zxergram_messages" } }
    });
    delivered += response.successCount;
    response.responses.forEach((result, index) => {
      if (!result.success && ["messaging/invalid-registration-token", "messaging/registration-token-not-registered"].includes(result.error?.code ?? "")) {
        invalid.push(batch[index]!.id);
      }
    });
  }
  if (invalid.length) await pool.query("DELETE FROM push_devices WHERE id = ANY($1::uuid[])", [invalid]);
  if (delivered > 0) {
    await pool.query("UPDATE push_outbox SET status = 'sent', sent_at = now(), locked_at = NULL, last_error = NULL WHERE id = $1", [item.id]);
    return;
  }
  const attempt = await pool.query<{ attempts: number }>("SELECT attempts FROM push_outbox WHERE id = $1", [item.id]);
  const attempts = attempt.rows[0]?.attempts ?? 1;
  const terminal = attempts >= 8;
  await pool.query(
    `UPDATE push_outbox SET status = $2, locked_at = NULL,
       available_at = now() + ($3::text || ' seconds')::interval,
       last_error = $4
     WHERE id = $1`,
    [item.id, terminal ? "failed" : "pending", String(Math.min(3600, 15 * (2 ** Math.min(attempts, 8)))), "No FCM device accepted the notification"]
  );
}

try {
  const batch = await claimBatch();
  let sent = 0, failed = 0;
  for (const item of batch) {
    try { await deliver(item); sent++; }
    catch (error) {
      failed++;
      const message = error instanceof Error ? error.message.slice(0, 500) : "FCM delivery failed";
      await pool.query(
        `UPDATE push_outbox SET status = CASE WHEN attempts >= 8 THEN 'failed' ELSE 'pending' END,
         locked_at = NULL, available_at = now() + interval '1 minute', last_error = $2 WHERE id = $1`,
        [item.id, message]
      );
    }
  }
  console.log(JSON.stringify({ claimed: batch.length, processed: sent, failed }));
} finally {
  await pool.end();
}
