import { randomUUID } from "node:crypto";
import { gunzipSync } from "node:zlib";
import type { FastifyPluginAsync, preHandlerHookHandler } from "fastify";
import type { Pool } from "pg";
import { S3Client, PutObjectCommand, HeadObjectCommand, GetObjectCommand, DeleteObjectCommand } from "@aws-sdk/client-s3";
import { getSignedUrl } from "@aws-sdk/s3-request-presigner";

type Options = { pool: Pool; authenticate: preHandlerHookHandler };
type PackRow = { id: string; title: string; short_name: string; description: string; visibility: string; is_published: boolean; owner_user_id: string; sticker_count?: number };
const bucket = process.env.S3_BUCKET;
const s3 = new S3Client({
  region: process.env.S3_REGION ?? "us-east-1",
  endpoint: process.env.S3_ENDPOINT || undefined,
  forcePathStyle: process.env.S3_FORCE_PATH_STYLE === "true",
  credentials: process.env.S3_ACCESS_KEY_ID && process.env.S3_SECRET_ACCESS_KEY
    ? { accessKeyId: process.env.S3_ACCESS_KEY_ID, secretAccessKey: process.env.S3_SECRET_ACCESS_KEY } : undefined
});
const maxStickerBytes = 5 * 1024 * 1024;
const allowed = new Set(["image/png", "image/jpeg", "image/webp", "application/x-tgsticker"]);
const safeName = (name: string) => name.replace(/[\\/]/g, "_").replace(/[\u0000-\u001f]/g, "_").slice(0, 180);

function validateSticker(bytes: Buffer, type: string) {
  if (type === "image/png") {
    if (bytes.length < 24 || bytes.subarray(0, 8).toString("hex") !== "89504e470d0a1a0a") throw new Error("invalid_png");
    return { width: bytes.readUInt32BE(16), height: bytes.readUInt32BE(20), durationMs: null };
  }
  if (type === "image/jpeg") {
    if (bytes.length < 4 || bytes[0] !== 0xff || bytes[1] !== 0xd8 || bytes[bytes.length-2] !== 0xff || bytes[bytes.length-1] !== 0xd9) throw new Error("invalid_jpeg");
    return { width: null, height: null, durationMs: null };
  }
  if (type === "image/webp") {
    if (bytes.length < 30 || bytes.toString("ascii", 0, 4) !== "RIFF" || bytes.toString("ascii", 8, 12) !== "WEBP") throw new Error("invalid_webp");
    return { width: null, height: null, durationMs: null };
  }
  if (bytes.length < 18 || bytes[0] !== 0x1f || bytes[1] !== 0x8b) throw new Error("invalid_tgs_gzip");
  let doc: any;
  try { doc = JSON.parse(gunzipSync(bytes, { maxOutputLength: 2 * 1024 * 1024 }).toString("utf8")); }
  catch { throw new Error("invalid_tgs_json"); }
  if (!doc || typeof doc !== "object" || typeof doc.v !== "string" || doc.w !== 512 || doc.h !== 512 ||
      !Number.isFinite(doc.fr) || !Number.isFinite(doc.ip) || !Number.isFinite(doc.op) ||
      doc.op <= doc.ip || doc.op - doc.ip > 1800 || !Array.isArray(doc.layers) || doc.layers.length > 100) {
    throw new Error("invalid_tgs_animation");
  }
  return { width: 512, height: 512, durationMs: Math.round((doc.op - doc.ip) / doc.fr * 1000) };
}

export const stickerRoutes: FastifyPluginAsync<Options> = async (app, { pool, authenticate }) => {
  app.post<{ Body: { title: string; shortName: string; description?: string; visibility?: "public" | "private" } }>(
    "/v1/sticker-packs", { preHandler: authenticate, schema: { body: {
      type: "object", additionalProperties: false, required: ["title", "shortName"],
      properties: { title: { type: "string", minLength: 1, maxLength: 64 }, shortName: { type: "string", pattern: "^[a-z0-9_]{4,40}$" }, description: { type: "string", maxLength: 256 }, visibility: { type: "string", enum: ["public", "private"] } }
    } } }, async (request, reply) => {
      const result = await pool.query<PackRow>(
        `INSERT INTO sticker_packs(owner_user_id,title,short_name,description,visibility)
         VALUES($1,$2,$3,$4,$5) RETURNING *`,
        [request.user.sub, request.body.title.trim(), request.body.shortName, request.body.description ?? "", request.body.visibility ?? "public"]);
      return reply.code(201).send({ pack: result.rows[0] });
    });

  app.get("/v1/me/sticker-packs", { preHandler: authenticate }, async request => {
    const result = await pool.query(
      `SELECT p.id,p.title,p.short_name,p.description,p.visibility,p.is_published,p.created_at,
        count(s.id)::int AS sticker_count
       FROM sticker_packs p LEFT JOIN stickers s ON s.pack_id=p.id AND s.status='ready'
       WHERE p.owner_user_id=$1 GROUP BY p.id ORDER BY p.updated_at DESC`, [request.user.sub]);
    return { packs: result.rows };
  });

  app.get<{ Querystring: { q?: string } }>("/v1/sticker-packs", { preHandler: authenticate }, async request => {
    const result = await pool.query(
      `SELECT p.id,p.title,p.short_name,p.description,count(s.id)::int AS sticker_count
       FROM sticker_packs p LEFT JOIN stickers s ON s.pack_id=p.id AND s.status='ready'
       WHERE p.is_published=true AND p.visibility='public' AND ($1='' OR p.title ILIKE '%'||$1||'%' OR p.short_name ILIKE '%'||$1||'%')
       GROUP BY p.id ORDER BY p.updated_at DESC LIMIT 50`, [request.query.q?.trim() ?? ""]);
    return { packs: result.rows };
  });

  app.get<{ Params: { packId: string } }>("/v1/sticker-packs/:packId", { preHandler: authenticate }, async (request, reply) => {
    const found = await pool.query<PackRow>(
      "SELECT * FROM sticker_packs WHERE id=$1 AND (is_published=true AND visibility='public' OR owner_user_id=$2)",
      [request.params.packId, request.user.sub]);
    if (!found.rowCount) return reply.code(404).send({ error: "sticker_pack_not_found" });
    const items = await pool.query(
      "SELECT id,original_name,content_type,size_bytes,position,width,height,duration_ms FROM stickers WHERE pack_id=$1 AND status='ready' ORDER BY position",
      [request.params.packId]);
    return { pack: found.rows[0], stickers: items.rows };
  });

  app.post<{ Params: { packId: string }; Body: { filename: string; contentType: string; sizeBytes: number } }>(
    "/v1/sticker-packs/:packId/upload-intents", { preHandler: authenticate, schema: {
      params: { type: "object", required: ["packId"], properties: { packId: { type: "string", format: "uuid" } } },
      body: { type: "object", additionalProperties: false, required: ["filename","contentType","sizeBytes"], properties: {
        filename: { type: "string", minLength: 1, maxLength: 180 }, contentType: { type: "string" }, sizeBytes: { type: "integer", minimum: 1, maximum: maxStickerBytes }
      } }
    } }, async (request, reply) => {
      if (!bucket) return reply.code(503).send({ error: "media_storage_not_configured" });
      if (!allowed.has(request.body.contentType)) return reply.code(415).send({ error: "sticker_type_not_allowed" });
      const pack = await pool.query<PackRow>("SELECT * FROM sticker_packs WHERE id=$1 AND owner_user_id=$2 AND is_published=false", [request.params.packId, request.user.sub]);
      if (!pack.rowCount) return reply.code(404).send({ error: "editable_sticker_pack_not_found" });
      const count = await pool.query<{ count: string }>("SELECT count(*)::text AS count FROM stickers WHERE pack_id=$1", [request.params.packId]);
      if (Number(count.rows[0]?.count ?? 0) >= 120) return reply.code(409).send({ error: "sticker_pack_limit_reached" });
      const id = randomUUID(), key = `sticker-packs/${request.user.sub}/${request.params.packId}/${id}`;
      const position = Number(count.rows[0]?.count ?? 0);
      await pool.query(
        "INSERT INTO stickers(id,pack_id,object_key,original_name,content_type,size_bytes,position) VALUES($1,$2,$3,$4,$5,$6,$7)",
        [id, request.params.packId, key, safeName(request.body.filename), request.body.contentType, request.body.sizeBytes, position]);
      const uploadUrl = await getSignedUrl(s3, new PutObjectCommand({ Bucket: bucket, Key: key, ContentType: request.body.contentType, ContentLength: request.body.sizeBytes }), { expiresIn: 300 });
      return reply.code(201).send({ stickerId: id, uploadUrl, method: "PUT", requiredHeaders: { "Content-Type": request.body.contentType } });
    });

  app.post<{ Params: { stickerId: string } }>("/v1/stickers/:stickerId/complete", { preHandler: authenticate }, async (request, reply) => {
    if (!bucket) return reply.code(503).send({ error: "media_storage_not_configured" });
    const found = await pool.query<any>(
      `SELECT s.*,p.owner_user_id,p.is_published FROM stickers s JOIN sticker_packs p ON p.id=s.pack_id
       WHERE s.id=$1 AND p.owner_user_id=$2`, [request.params.stickerId, request.user.sub]);
    if (!found.rowCount || found.rows[0].is_published) return reply.code(404).send({ error: "sticker_not_found" });
    const item = found.rows[0];
    if (item.status === "ready") return { stickerId: item.id, ready: true };
    try {
      const head = await s3.send(new HeadObjectCommand({ Bucket: bucket, Key: item.object_key }));
      if (Number(head.ContentLength) !== Number(item.size_bytes) || head.ContentType !== item.content_type) return reply.code(400).send({ error: "uploaded_sticker_metadata_mismatch" });
      const object = await s3.send(new GetObjectCommand({ Bucket: bucket, Key: item.object_key }));
      const bytes = Buffer.from(await object.Body!.transformToByteArray());
      const meta = validateSticker(bytes, item.content_type);
      await pool.query("UPDATE stickers SET status='ready',width=$2,height=$3,duration_ms=$4 WHERE id=$1", [item.id, meta.width, meta.height, meta.durationMs]);
      await pool.query("UPDATE sticker_packs SET updated_at=now() WHERE id=$1", [item.pack_id]);
      return { stickerId: item.id, ready: true, ...meta };
    } catch (error) {
      request.log.warn({ err: error }, "Sticker upload validation failed");
      return reply.code(400).send({ error: error instanceof Error ? error.message : "sticker_validation_failed" });
    }
  });

  app.delete<{ Params: { stickerId: string } }>("/v1/stickers/:stickerId", { preHandler: authenticate }, async (request, reply) => {
    const result = await pool.query<any>(
      `DELETE FROM stickers s USING sticker_packs p WHERE s.pack_id=p.id AND s.id=$1 AND p.owner_user_id=$2 AND p.is_published=false RETURNING s.object_key,s.pack_id,s.position`,
      [request.params.stickerId, request.user.sub]);
    if (!result.rowCount) return reply.code(404).send({ error: "sticker_not_found" });
    if (bucket) await s3.send(new DeleteObjectCommand({ Bucket: bucket, Key: result.rows[0].object_key })).catch(() => undefined);
    await pool.query("UPDATE stickers SET position=position-1 WHERE pack_id=$1 AND position>$2", [result.rows[0].pack_id, result.rows[0].position]);
    return { deleted: true };
  });

  app.put<{ Params: { packId: string }; Body: { stickerIds: string[] } }>("/v1/sticker-packs/:packId/order", { preHandler: authenticate }, async (request, reply) => {
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const pack = await client.query("SELECT id FROM sticker_packs WHERE id=$1 AND owner_user_id=$2 AND is_published=false FOR UPDATE", [request.params.packId, request.user.sub]);
      if (!pack.rowCount) { await client.query("ROLLBACK"); return reply.code(404).send({ error: "sticker_pack_not_found" }); }
      const rows = await client.query<{id:string}>("SELECT id FROM stickers WHERE pack_id=$1 AND status='ready'", [request.params.packId]);
      const ids = request.body.stickerIds;
      if (ids.length !== rows.rowCount || new Set(ids).size !== ids.length || ids.some(id => !rows.rows.some(row => row.id === id))) {
        await client.query("ROLLBACK"); return reply.code(400).send({ error: "invalid_sticker_order" });
      }
      await client.query("UPDATE stickers SET position=position+1000 WHERE pack_id=$1", [request.params.packId]);
      for (let i=0;i<ids.length;i++) await client.query("UPDATE stickers SET position=$2 WHERE id=$1", [ids[i], i]);
      await client.query("COMMIT");
      return { ordered: true };
    } catch (error) { await client.query("ROLLBACK").catch(()=>undefined); throw error; }
    finally { client.release(); }
  });

  app.post<{ Params: { packId: string } }>("/v1/sticker-packs/:packId/publish", { preHandler: authenticate }, async (request, reply) => {
    const result = await pool.query(
      `UPDATE sticker_packs p SET is_published=true,updated_at=now()
       WHERE p.id=$1 AND p.owner_user_id=$2 AND p.is_published=false
       AND EXISTS(SELECT 1 FROM stickers s WHERE s.pack_id=p.id AND s.status='ready')
       AND NOT EXISTS(SELECT 1 FROM stickers s WHERE s.pack_id=p.id AND s.status<>'ready')
       RETURNING p.id,p.title,p.short_name,p.description,p.visibility,p.is_published`,
      [request.params.packId, request.user.sub]);
    if (!result.rowCount) return reply.code(409).send({ error: "pack_empty_or_uploads_pending" });
    return { pack: result.rows[0] };
  });

  app.post<{ Params: { packId: string } }>("/v1/sticker-packs/:packId/install", { preHandler: authenticate }, async (request, reply) => {
    const pack = await pool.query("SELECT id FROM sticker_packs WHERE id=$1 AND is_published=true AND visibility='public'", [request.params.packId]);
    if (!pack.rowCount) return reply.code(404).send({ error: "sticker_pack_not_found" });
    await pool.query("INSERT INTO sticker_pack_installs(user_id,pack_id) VALUES($1,$2) ON CONFLICT DO NOTHING", [request.user.sub, request.params.packId]);
    return { installed: true };
  });

  app.delete<{ Params: { packId: string } }>("/v1/sticker-packs/:packId/install", { preHandler: authenticate }, async (request) => {
    await pool.query("DELETE FROM sticker_pack_installs WHERE user_id=$1 AND pack_id=$2", [request.user.sub, request.params.packId]);
    return { installed: false };
  });

  app.get("/v1/me/sticker-packs/installed", { preHandler: authenticate }, async request => {
    const result = await pool.query(
      `SELECT p.id,p.title,p.short_name,p.description,p.visibility,p.is_published,count(s.id)::int AS sticker_count, i.installed_at
       FROM sticker_pack_installs i JOIN sticker_packs p ON p.id=i.pack_id
       LEFT JOIN stickers s ON s.pack_id=p.id AND s.status='ready'
       WHERE i.user_id=$1 GROUP BY p.id,i.installed_at ORDER BY i.installed_at DESC`, [request.user.sub]);
    return { packs: result.rows };
  });

  app.get<{ Params: { stickerId: string } }>("/v1/stickers/:stickerId/url", { preHandler: authenticate }, async (request, reply) => {
    if (!bucket) return reply.code(503).send({ error: "media_storage_not_configured" });
    const result = await pool.query<{object_key:string;content_type:string;original_name:string}>(
      `SELECT s.object_key,s.content_type,s.original_name FROM stickers s JOIN sticker_packs p ON p.id=s.pack_id
       WHERE s.id=$1 AND s.status='ready' AND (
         (p.is_published=true AND p.visibility='public')
         OR p.owner_user_id=$2
         OR EXISTS(SELECT 1 FROM sticker_pack_installs i WHERE i.pack_id=p.id AND i.user_id=$2)
         OR EXISTS(
           SELECT 1
           FROM messages m
           JOIN conversation_members cm ON cm.conversation_id=m.conversation_id
           WHERE cm.user_id=$2
             AND m.deleted_at IS NULL
             AND m.body='[[ZXERGRAM_STICKER:' || s.id::text || ']]'
         )
       )`,
      [request.params.stickerId, request.user.sub]);
    if (!result.rowCount) return reply.code(404).send({ error: "sticker_not_found" });
    const item=result.rows[0]!;
    const downloadUrl=await getSignedUrl(s3,new GetObjectCommand({Bucket:bucket,Key:item.object_key,ResponseContentType:item.content_type,ResponseContentDisposition:`inline; filename*=UTF-8''${encodeURIComponent(item.original_name)}`}),{expiresIn:300});
    return {downloadUrl,contentType:item.content_type,filename:item.original_name,expiresInSeconds:300};
  });
};
