import "dotenv/config";
import { DeleteObjectCommand, S3Client } from "@aws-sdk/client-s3";
import { Pool } from "pg";

const databaseUrl = process.env.DATABASE_URL;
const bucket = process.env.S3_BUCKET;
if (!databaseUrl) throw new Error("DATABASE_URL must be configured");
if (!bucket) throw new Error("S3_BUCKET must be configured");
const pool = new Pool({ connectionString: databaseUrl });
const s3 = new S3Client({
  region: process.env.S3_REGION ?? "us-east-1",
  endpoint: process.env.S3_ENDPOINT || undefined,
  forcePathStyle: process.env.S3_FORCE_PATH_STYLE === "true",
  credentials: process.env.S3_ACCESS_KEY_ID && process.env.S3_SECRET_ACCESS_KEY
    ? { accessKeyId: process.env.S3_ACCESS_KEY_ID, secretAccessKey: process.env.S3_SECRET_ACCESS_KEY }
    : undefined
});

try {
  const claimed = await pool.query<{ id: string; object_key: string }>(
    `UPDATE media_assets
     SET status = 'deleting'
     WHERE id IN (
       SELECT id FROM media_assets
       WHERE (status = 'pending' AND expires_at <= now())
          OR (status = 'deleting' AND created_at < now() - interval '5 minutes')
       ORDER BY created_at
       FOR UPDATE SKIP LOCKED LIMIT 100
     )
     RETURNING id, object_key`
  );
  let deleted = 0, failed = 0;
  for (const asset of claimed.rows) {
    try {
      await s3.send(new DeleteObjectCommand({ Bucket: bucket, Key: asset.object_key }));
      await pool.query("UPDATE media_assets SET status = 'expired' WHERE id = $1 AND status = 'deleting'", [asset.id]);
      deleted++;
    } catch (error) {
      failed++;
      console.error("Media cleanup failed for", asset.id, error instanceof Error ? error.message : "unknown error");
    }
  }
  console.log(JSON.stringify({ claimed: claimed.rowCount ?? 0, deleted, failed }));
} finally {
  await pool.end();
}
