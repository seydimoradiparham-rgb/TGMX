import "dotenv/config";
import { readFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { Pool } from "pg";

const databaseUrl = process.env.DATABASE_URL;
if (!databaseUrl) throw new Error("DATABASE_URL must be configured");

const pool = new Pool({ connectionString: databaseUrl });
const migrations = [
  { id: "001_initial", file: new URL("../../db/migrations/001_initial.sql", import.meta.url) },
  { id: "002_auth_hardening", file: new URL("../../db/migrations/002_auth_hardening.sql", import.meta.url) },
  { id: "003_messaging_marketplace", file: new URL("../../db/migrations/003_messaging_marketplace.sql", import.meta.url) },
  { id: "004_marketplace_premium", file: new URL("../../db/migrations/004_marketplace_premium.sql", import.meta.url) },
  { id: "005_tgmx_stars", file: new URL("../../db/migrations/005_tgmx_stars.sql", import.meta.url) },
  { id: "006_gift_economy", file: new URL("../../db/migrations/006_gift_economy.sql", import.meta.url) },
  { id: "007_gift_upgrade_state", file: new URL("../../db/migrations/007_gift_upgrade_state.sql", import.meta.url) },
  { id: "008_message_edit_state", file: new URL("../../db/migrations/008_message_edit_state.sql", import.meta.url) },
  { id: "009_admin_relayed_otp", file: new URL("../../db/migrations/009_admin_relayed_otp.sql", import.meta.url) },
  { id: "010_community_channels_reactions", file: new URL("../../db/migrations/010_community_channels_reactions.sql", import.meta.url) },
  { id: "011_platform_roles_events_gift_transfer", file: new URL("../../db/migrations/011_platform_roles_events_gift_transfer.sql", import.meta.url) },
  { id: "012_private_media", file: new URL("../../db/migrations/012_private_media.sql", import.meta.url) },
  { id: "013_call_signaling", file: new URL("../../db/migrations/013_call_signaling.sql", import.meta.url) },
  { id: "014_profile_badges", file: new URL("../../db/migrations/014_profile_badges.sql", import.meta.url) },
  { id: "015_messaging_presence_receipts", file: new URL("../../db/migrations/015_messaging_presence_receipts.sql", import.meta.url) },
  { id: "016_refresh_token_rotation", file: new URL("../../db/migrations/016_refresh_token_rotation.sql", import.meta.url) },
  { id: "017_push_devices", file: new URL("../../db/migrations/017_push_devices.sql", import.meta.url) },
  { id: "018_push_outbox", file: new URL("../../db/migrations/018_push_outbox.sql", import.meta.url) },
  { id: "019_xp_progression", file: new URL("../../db/migrations/019_xp_progression.sql", import.meta.url) },
  { id: "020_media_quotas_cleanup", file: new URL("../../db/migrations/020_media_quotas_cleanup.sql", import.meta.url) },
  { id: "021_sticker_packs", file: new URL("../../db/migrations/021_sticker_packs.sql", import.meta.url) },
  { id: "022_emoji_packs", file: new URL("../../db/migrations/022_emoji_packs.sql", import.meta.url) },
  { id: "023_user_scoped_activation_codes", file: new URL("../../db/migrations/023_user_scoped_activation_codes.sql", import.meta.url) },
  { id: "024_privileged_store_actions", file: new URL("../../db/migrations/024_privileged_store_actions.sql", import.meta.url) },
  { id: "025_stars_store_catalog", file: new URL("../../db/migrations/025_stars_store_catalog.sql", import.meta.url) },
  { id: "026_user_safety_moderation", file: new URL("../../db/migrations/026_user_safety_moderation.sql", import.meta.url) },
  { id: "027_stars_purchase_package_binding", file: new URL("../../db/migrations/027_stars_purchase_package_binding.sql", import.meta.url) }
];

try {
  await pool.query(`CREATE TABLE IF NOT EXISTS schema_migrations (
    id TEXT PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT now()
  )`);
  for (const migration of migrations) {
    const alreadyApplied = await pool.query(
      "SELECT 1 FROM schema_migrations WHERE id = $1", [migration.id]
    );
    if (alreadyApplied.rowCount) {
      console.log(`Skipped ${migration.id} (already applied)`);
      continue;
    }
    const sql = await readFile(fileURLToPath(migration.file), "utf8");
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      await client.query(sql);
      await client.query("INSERT INTO schema_migrations (id) VALUES ($1)", [migration.id]);
      await client.query("COMMIT");
      console.log(`Applied ${migration.id}`);
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      throw error;
    } finally {
      client.release();
    }
  }
} finally {
  await pool.end();
}
