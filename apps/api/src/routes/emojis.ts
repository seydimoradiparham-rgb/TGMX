import type { FastifyPluginAsync, preHandlerHookHandler } from "fastify";
import type { Pool } from "pg";

type Options = { pool: Pool; authenticate: preHandlerHookHandler };
type EmojiPack = { id: string; title: string; short_name: string; emojis: string[]; visibility: string; is_published: boolean; emoji_count?: number };

function cleanEmojiList(values: unknown): string[] {
  if (!Array.isArray(values) || values.length < 1 || values.length > 100) throw new Error("emoji_list_invalid");
  const result = values.map(value => typeof value === "string" ? value.trim() : "");
  if (result.some(value => !value || value.length > 32 || /[\u0000-\u001f]/.test(value))) throw new Error("emoji_item_invalid");
  return [...new Set(result)];
}

export const emojiRoutes: FastifyPluginAsync<Options> = async (app, { pool, authenticate }) => {
  app.post<{ Body: { title: string; shortName: string; emojis: string[]; visibility?: "public" | "private" } }>(
    "/v1/emoji-packs", { preHandler: authenticate, schema: { body: {
      type: "object", additionalProperties: false, required: ["title", "shortName", "emojis"],
      properties: {
        title: { type: "string", minLength: 1, maxLength: 64 },
        shortName: { type: "string", pattern: "^[a-z0-9_]{4,40}$" },
        emojis: { type: "array", minItems: 1, maxItems: 100, items: { type: "string", minLength: 1, maxLength: 32 } },
        visibility: { type: "string", enum: ["public", "private"] }
      }
    } } }, async (request, reply) => {
      let emojis: string[];
      try { emojis = cleanEmojiList(request.body.emojis); }
      catch (error) { return reply.code(400).send({ error: error instanceof Error ? error.message : "emoji_list_invalid" }); }
      const result = await pool.query<EmojiPack>(
        `INSERT INTO emoji_packs(owner_user_id,title,short_name,emojis,visibility)
         VALUES($1,$2,$3,$4::jsonb,$5) RETURNING id,title,short_name,emojis,visibility,is_published`,
        [request.user.sub, request.body.title.trim(), request.body.shortName, JSON.stringify(emojis), request.body.visibility ?? "public"]);
      return reply.code(201).send({ pack: result.rows[0] });
    });

  app.get("/v1/me/emoji-packs", { preHandler: authenticate }, async request => {
    const result = await pool.query(
      `SELECT p.id,p.title,p.short_name,p.emojis,p.visibility,p.is_published,
        jsonb_array_length(p.emojis)::int AS emoji_count
       FROM emoji_packs p WHERE p.owner_user_id=$1 ORDER BY p.updated_at DESC`, [request.user.sub]);
    return { packs: result.rows };
  });

  app.get("/v1/emoji-packs", { preHandler: authenticate }, async request => {
    const result = await pool.query(
      `SELECT p.id,p.title,p.short_name,p.emojis,p.visibility,p.is_published,
        jsonb_array_length(p.emojis)::int AS emoji_count
       FROM emoji_packs p WHERE p.is_published=true AND p.visibility='public'
       ORDER BY p.updated_at DESC LIMIT 50`);
    return { packs: result.rows };
  });

  app.get("/v1/me/emoji-packs/installed", { preHandler: authenticate }, async request => {
    const result = await pool.query(
      `SELECT p.id,p.title,p.short_name,p.emojis,p.visibility,p.is_published,
        jsonb_array_length(p.emojis)::int AS emoji_count,i.installed_at
       FROM emoji_pack_installs i JOIN emoji_packs p ON p.id=i.pack_id
       WHERE i.user_id=$1 ORDER BY i.installed_at DESC`, [request.user.sub]);
    return { packs: result.rows };
  });

  app.post<{ Params: { packId: string } }>("/v1/emoji-packs/:packId/publish", { preHandler: authenticate }, async (request, reply) => {
    const result = await pool.query(
      `UPDATE emoji_packs SET is_published=true,updated_at=now()
       WHERE id=$1 AND owner_user_id=$2 AND is_published=false
       RETURNING id,title,short_name,emojis,visibility,is_published`,
      [request.params.packId, request.user.sub]);
    if (!result.rowCount) return reply.code(404).send({ error: "emoji_pack_not_found_or_published" });
    return { pack: result.rows[0] };
  });

  app.post<{ Params: { packId: string } }>("/v1/emoji-packs/:packId/install", { preHandler: authenticate }, async (request, reply) => {
    const pack = await pool.query("SELECT id FROM emoji_packs WHERE id=$1 AND is_published=true AND visibility='public'", [request.params.packId]);
    if (!pack.rowCount) return reply.code(404).send({ error: "emoji_pack_not_found" });
    await pool.query("INSERT INTO emoji_pack_installs(user_id,pack_id) VALUES($1,$2) ON CONFLICT DO NOTHING", [request.user.sub, request.params.packId]);
    return { installed: true };
  });

  app.delete<{ Params: { packId: string } }>("/v1/emoji-packs/:packId/install", { preHandler: authenticate }, async (request) => {
    await pool.query("DELETE FROM emoji_pack_installs WHERE user_id=$1 AND pack_id=$2", [request.user.sub, request.params.packId]);
    return { installed: false };
  });
};
