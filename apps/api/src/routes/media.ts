import { randomUUID } from "node:crypto";
import type { FastifyPluginAsync, preHandlerHookHandler } from "fastify";
import type { Pool } from "pg";
import { S3Client, PutObjectCommand, HeadObjectCommand, GetObjectCommand } from "@aws-sdk/client-s3";
import { getSignedUrl } from "@aws-sdk/s3-request-presigner";

type MediaOptions = { pool: Pool; authenticate: preHandlerHookHandler };
const bucket = process.env.S3_BUCKET;
const s3 = new S3Client({
  region: process.env.S3_REGION ?? "us-east-1",
  endpoint: process.env.S3_ENDPOINT || undefined,
  forcePathStyle: process.env.S3_FORCE_PATH_STYLE === "true",
  credentials: process.env.S3_ACCESS_KEY_ID && process.env.S3_SECRET_ACCESS_KEY
    ? { accessKeyId: process.env.S3_ACCESS_KEY_ID, secretAccessKey: process.env.S3_SECRET_ACCESS_KEY }
    : undefined
});
const allowedTypes = new Set([
  "image/jpeg", "image/png", "image/webp", "image/gif",
  "video/mp4", "video/webm",
  "audio/mpeg", "audio/mp4", "audio/ogg", "audio/webm", "audio/wav"
]);
const maxBytes = 25 * 1024 * 1024;

export const mediaRoutes: FastifyPluginAsync<MediaOptions> = async (app, { pool, authenticate }) => {
  app.post<{ Body: { conversationId: string; filename: string; contentType: string; sizeBytes: number } }>(
    "/v1/media/upload-intents",
    {
      preHandler: authenticate,
      config: { rateLimit: { max: 10, timeWindow: "1 hour" } },
      schema: { body: { type: "object", additionalProperties: false, required: ["conversationId", "filename", "contentType", "sizeBytes"], properties: {
        conversationId: { type: "string", format: "uuid" },
        filename: { type: "string", minLength: 1, maxLength: 180 },
        contentType: { type: "string", maxLength: 100 },
        sizeBytes: { type: "integer", minimum: 1, maximum: maxBytes }
      } } }
    },
    async (request, reply) => {
      if (!bucket) return reply.code(503).send({ error: "media_storage_not_configured" });
      if (!allowedTypes.has(request.body.contentType.toLowerCase())) return reply.code(415).send({ error: "media_type_not_allowed" });
      const membership = await pool.query(
        "SELECT 1 FROM conversation_members WHERE conversation_id = $1 AND user_id = $2",
        [request.body.conversationId, request.user.sub]
      );
      if (!membership.rowCount) return reply.code(404).send({ error: "conversation_not_found" });
      const usage = await pool.query<{ used_bytes: string; uploads_today: string }>(
        `SELECT
           COALESCE(sum(size_bytes) FILTER (WHERE status = 'ready' OR (status = 'pending' AND expires_at > now())), 0)::text AS used_bytes,
           count(*) FILTER (WHERE created_at >= now() - interval '24 hours' AND status <> 'expired')::text AS uploads_today
         FROM media_assets WHERE uploader_id = $1`,
        [request.user.sub]
      );
      if (Number(usage.rows[0]?.used_bytes ?? 0) + request.body.sizeBytes > 1024 * 1024 * 1024) {
        return reply.code(413).send({ error: "user_storage_quota_exceeded", quotaBytes: 1024 * 1024 * 1024 });
      }
      if (Number(usage.rows[0]?.uploads_today ?? 0) >= 50) {
        return reply.code(429).send({ error: "daily_upload_limit_reached" });
      }
      const id = randomUUID();
      const safeName = request.body.filename.replace(/[\\/]/g, "_").replace(/[\u0000-\u001f]/g, "_").slice(0, 180);
      const objectKey = `private/${request.body.conversationId}/${id}`;
      await pool.query(
        `INSERT INTO media_assets(id, conversation_id, uploader_id, object_key, original_name, content_type, size_bytes, expires_at)
         VALUES ($1, $2, $3, $4, $5, $6, $7, now() + interval '15 minutes')`,
        [id, request.body.conversationId, request.user.sub, objectKey, safeName, request.body.contentType, request.body.sizeBytes]
      );
      const command = new PutObjectCommand({
        Bucket: bucket, Key: objectKey, ContentType: request.body.contentType,
        ContentLength: request.body.sizeBytes, Metadata: { mediaid: id }
      });
      const uploadUrl = await getSignedUrl(s3, command, { expiresIn: 300 });
      return reply.code(201).send({
        mediaId: id, uploadUrl, method: "PUT", expiresInSeconds: 300,
        requiredHeaders: { "Content-Type": request.body.contentType }
      });
    }
  );

  app.post<{ Params: { id: string } }>("/v1/media/:id/complete", {
    preHandler: authenticate,
    schema: { params: { type: "object", required: ["id"], properties: { id: { type: "string", format: "uuid" } } } }
  }, async (request, reply) => {
    if (!bucket) return reply.code(503).send({ error: "media_storage_not_configured" });
    const asset = await pool.query<{ object_key: string; size_bytes: string; content_type: string; status: string; expires_at: string | null }>(
      "SELECT object_key, size_bytes, content_type, status, expires_at FROM media_assets WHERE id = $1 AND uploader_id = $2",
      [request.params.id, request.user.sub]
    );
    if (!asset.rowCount) return reply.code(404).send({ error: "media_not_found" });
    if (asset.rows[0]!.status === "ready") return { mediaId: request.params.id, ready: true };
    if (asset.rows[0]!.status !== "pending" || !asset.rows[0]!.expires_at || new Date(asset.rows[0]!.expires_at).getTime() <= Date.now()) {
      await pool.query("UPDATE media_assets SET status = 'expired' WHERE id = $1 AND status = 'pending'", [request.params.id]);
      return reply.code(410).send({ error: "media_upload_intent_expired" });
    }
    try {
      const head = await s3.send(new HeadObjectCommand({ Bucket: bucket, Key: asset.rows[0]!.object_key }));
      if (Number(head.ContentLength) !== Number(asset.rows[0]!.size_bytes) ||
          head.ContentType !== asset.rows[0]!.content_type) {
        return reply.code(400).send({ error: "uploaded_media_metadata_mismatch" });
      }
      await pool.query("UPDATE media_assets SET status = 'ready', ready_at = now(), expires_at = NULL WHERE id = $1", [request.params.id]);
      return { mediaId: request.params.id, ready: true };
    } catch (error) {
      request.log.warn({ err: error }, "Media object not present at completion");
      return reply.code(409).send({ error: "media_upload_not_found" });
    }
  });

  app.post<{ Params: { conversationId: string; messageId: string }; Body: { mediaId: string } }>(
    "/v1/conversations/:conversationId/messages/:messageId/attachments",
    {
      preHandler: authenticate,
      schema: {
        params: { type: "object", required: ["conversationId", "messageId"], properties: {
          conversationId: { type: "string", format: "uuid" }, messageId: { type: "string", format: "uuid" }
        } },
        body: { type: "object", additionalProperties: false, required: ["mediaId"], properties: { mediaId: { type: "string", format: "uuid" } } }
      }
    },
    async (request, reply) => {
      const message = await pool.query(
        "SELECT id FROM messages WHERE id = $1 AND conversation_id = $2 AND sender_id = $3 AND deleted_at IS NULL",
        [request.params.messageId, request.params.conversationId, request.user.sub]
      );
      if (!message.rowCount) return reply.code(404).send({ error: "message_not_found" });
      const asset = await pool.query(
        "SELECT id FROM media_assets WHERE id = $1 AND conversation_id = $2 AND uploader_id = $3 AND status = 'ready'",
        [request.body.mediaId, request.params.conversationId, request.user.sub]
      );
      if (!asset.rowCount) return reply.code(404).send({ error: "media_not_ready_or_not_owned" });
      await pool.query(
        "INSERT INTO message_attachments(message_id, media_id, attached_by) VALUES ($1, $2, $3)",
        [request.params.messageId, request.body.mediaId, request.user.sub]
      );
      return reply.code(201).send({ attached: true, mediaId: request.body.mediaId });
    }
  );

  app.get("/v1/me/storage", { preHandler: authenticate }, async (request) => {
    const result = await pool.query<{ used_bytes: string; files_count: string }>(
      `SELECT COALESCE(sum(size_bytes) FILTER (WHERE status = 'ready'), 0)::text AS used_bytes,
              count(*) FILTER (WHERE status = 'ready')::text AS files_count
       FROM media_assets WHERE uploader_id = $1`,
      [request.user.sub]
    );
    return { usedBytes: Number(result.rows[0]?.used_bytes ?? 0),
      filesCount: Number(result.rows[0]?.files_count ?? 0), quotaBytes: 1024 * 1024 * 1024 };
  });

  app.get<{ Params: { conversationId: string; mediaId: string } }>(
    "/v1/conversations/:conversationId/media/:mediaId/url",
    { preHandler: authenticate },
    async (request, reply) => {
      if (!bucket) return reply.code(503).send({ error: "media_storage_not_configured" });
      const visible = await pool.query<{ object_key: string; original_name: string; content_type: string }>(
        `SELECT ma.object_key, ma.original_name, ma.content_type
         FROM media_assets ma
         JOIN message_attachments att ON att.media_id = ma.id
         JOIN messages m ON m.id = att.message_id
         JOIN conversation_members cm ON cm.conversation_id = m.conversation_id AND cm.user_id = $3
         WHERE ma.id = $1 AND ma.conversation_id = $2 AND ma.status = 'ready' AND m.deleted_at IS NULL`,
        [request.params.mediaId, request.params.conversationId, request.user.sub]
      );
      if (!visible.rowCount) return reply.code(404).send({ error: "media_not_found" });
      const item = visible.rows[0]!;
      const downloadUrl = await getSignedUrl(s3, new GetObjectCommand({
        Bucket: bucket, Key: item.object_key, ResponseContentType: item.content_type,
        ResponseContentDisposition: `inline; filename*=UTF-8''${encodeURIComponent(item.original_name)}`
      }), { expiresIn: 300 });
      return { downloadUrl, expiresInSeconds: 300, contentType: item.content_type, filename: item.original_name };
    }
  );
};
