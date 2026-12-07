import type { FastifyPluginAsync, preHandlerHookHandler } from "fastify";
import type { Pool } from "pg";

type CommunityOptions = { pool: Pool; authenticate: preHandlerHookHandler };

export const communityRoutes: FastifyPluginAsync<CommunityOptions> = async (app, { pool, authenticate }) => {
  app.patch<{ Body: { displayName?: string; username?: string | null; bio?: string; avatarUrl?: string | null } }>(
    "/v1/me/profile",
    {
      preHandler: authenticate,
      schema: { body: { type: "object", additionalProperties: false, minProperties: 1, properties: {
        displayName: { type: "string", minLength: 1, maxLength: 60 },
        username: { anyOf: [{ type: "string", pattern: "^[A-Za-z0-9_]{4,32}$" }, { type: "null" }] },
        bio: { type: "string", maxLength: 160 },
        avatarUrl: { anyOf: [{ type: "string", format: "uri", maxLength: 2048 }, { type: "null" }] }
      } } }
    },
    async (request, reply) => {
      const { displayName, username, bio, avatarUrl } = request.body;
      try {
        if (username) {
          const reserved = await pool.query<{ assigned_user_id: string | null }>(
            "SELECT assigned_user_id FROM reserved_usernames WHERE lower(username) = lower($1)",
            [username.trim()]
          );
          if (reserved.rowCount && reserved.rows[0]!.assigned_user_id !== request.user.sub) {
            return reply.code(403).send({ error: "username_reserved" });
          }
        }
        const result = await pool.query(
          `UPDATE users SET
             display_name = COALESCE($2, display_name),
             username = CASE WHEN $3::boolean THEN $4 ELSE username END,
             bio = COALESCE($5, bio),
             avatar_url = CASE WHEN $6::boolean THEN $7 ELSE avatar_url END,
             updated_at = now()
           WHERE id = $1
           RETURNING id, phone_e164 AS phone, display_name AS "displayName",
                     username, bio, avatar_url AS "avatarUrl",
                     badge_verified AS "verified", badge_major AS "major",
                     badge_official AS "official", badge_creator AS "creator"`,
          [request.user.sub, displayName ?? null, username !== undefined, username?.trim() || null,
           bio ?? null, avatarUrl !== undefined, avatarUrl ?? null]
        );
        return { profile: result.rows[0] };
      } catch (error) {
        if ((error as { code?: string }).code === "23505") return reply.code(409).send({ error: "username_taken" });
        request.log.error({ err: error }, "Profile update failed");
        return reply.code(500).send({ error: "internal_error" });
      }
    }
  );

  app.get("/v1/me/profile", { preHandler: authenticate }, async (request) => {
    const result = await pool.query(
      `SELECT id, phone_e164 AS phone, display_name AS "displayName",
              username, bio, avatar_url AS "avatarUrl", created_at AS "createdAt",
              badge_verified AS "verified", badge_major AS "major",
              badge_official AS "official", badge_creator AS "creator"
       FROM users WHERE id = $1 AND status = 'active'`,
      [request.user.sub]
    );
    return { profile: result.rows[0] ?? null };
  });

  app.post<{ Body: { title: string; slug: string; description?: string; visibility?: "public" | "private" } }>(
    "/v1/channels",
    {
      preHandler: authenticate,
      config: { rateLimit: { max: 5, timeWindow: "1 hour" } },
      schema: { body: { type: "object", additionalProperties: false, required: ["title", "slug"], properties: {
        title: { type: "string", minLength: 2, maxLength: 80 },
        slug: { type: "string", pattern: "^[a-z0-9_]{4,32}$" },
        description: { type: "string", maxLength: 500 },
        visibility: { type: "string", enum: ["public", "private"] }
      } } }
    },
    async (request, reply) => {
      const client = await pool.connect();
      try {
        await client.query("BEGIN");
        const conversation = await client.query<{ id: string }>(
          "INSERT INTO conversations (kind, title, created_by) VALUES ('channel', $1, $2) RETURNING id",
          [request.body.title.trim(), request.user.sub]
        );
        const id = conversation.rows[0]!.id;
        await client.query(
          "INSERT INTO channel_details (conversation_id, slug, description, visibility) VALUES ($1, $2, $3, $4)",
          [id, request.body.slug, request.body.description ?? "", request.body.visibility ?? "public"]
        );
        await client.query("INSERT INTO conversation_members (conversation_id, user_id) VALUES ($1, $2)", [id, request.user.sub]);
        await client.query("INSERT INTO channel_members (conversation_id, user_id, role) VALUES ($1, $2, 'owner')", [id, request.user.sub]);
        await client.query(
          "INSERT INTO audit_events (actor_id, action, subject_type, subject_id, details) VALUES ($1, 'channel.created', 'conversation', $2, jsonb_build_object('slug', $3))",
          [request.user.sub, id, request.body.slug]
        );
        await client.query("COMMIT");
        return reply.code(201).send({ channel: { id, title: request.body.title.trim(), slug: request.body.slug, visibility: request.body.visibility ?? "public" } });
      } catch (error) {
        await client.query("ROLLBACK").catch(() => undefined);
        if ((error as { code?: string }).code === "23505") return reply.code(409).send({ error: "channel_slug_taken" });
        request.log.error({ err: error }, "Channel creation failed");
        return reply.code(500).send({ error: "internal_error" });
      } finally { client.release(); }
    }
  );

  app.get<{ Querystring: { q?: string } }>("/v1/channels", {
    preHandler: authenticate,
    schema: { querystring: { type: "object", additionalProperties: false, properties: { q: { type: "string", maxLength: 40 } } } }
  }, async (request) => {
    const q = request.query.q?.trim() ?? "";
    const result = await pool.query(
      `SELECT c.id, c.title, d.slug, d.description,
              (SELECT count(*)::int FROM channel_members members
               WHERE members.conversation_id = d.conversation_id) AS "memberCount",
              mine.role AS "myRole"
       FROM channel_details d
       JOIN conversations c ON c.id = d.conversation_id
       LEFT JOIN channel_members mine
         ON mine.conversation_id = d.conversation_id AND mine.user_id = $2
       WHERE d.visibility = 'public'
         AND ($1 = '' OR c.title ILIKE '%' || $1 || '%' OR d.slug ILIKE '%' || $1 || '%')
       ORDER BY "memberCount" DESC, c.created_at DESC LIMIT 50`,
      [q, request.user.sub]
    );
    return { channels: result.rows };
  });

  app.get<{ Params: { slug: string } }>("/v1/channels/:slug", { preHandler: authenticate }, async (request, reply) => {
    const result = await pool.query(
      `SELECT c.id, c.title, d.slug, d.description, d.visibility,
              count(cm.user_id)::int AS "memberCount",
              bool_or(cm.user_id = $2) AS "isMember",
              max(CASE WHEN cm.user_id = $2 THEN cm.role END) AS "myRole"
       FROM channel_details d
       JOIN conversations c ON c.id = d.conversation_id
       LEFT JOIN channel_members cm ON cm.conversation_id = d.conversation_id
       WHERE d.slug = $1
       GROUP BY c.id, d.slug, d.description, d.visibility`,
      [request.params.slug, request.user.sub]
    );
    const channel = result.rows[0];
    if (!channel || (channel.visibility === "private" && !channel.isMember)) return reply.code(404).send({ error: "channel_not_found" });
    return { channel };
  });

  app.post<{ Params: { slug: string } }>("/v1/channels/:slug/join", {
    preHandler: authenticate,
    config: { rateLimit: { max: 20, timeWindow: "1 hour" } }
  }, async (request, reply) => {
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const found = await client.query<{ conversation_id: string; visibility: string; is_official: boolean }>(
        "SELECT conversation_id, visibility, is_official FROM channel_details WHERE slug = $1 FOR UPDATE",
        [request.params.slug]
      );
      const channel = found.rows[0];
      if (!channel || channel.visibility !== "public") {
        await client.query("ROLLBACK");
        return reply.code(404).send({ error: "public_channel_not_found" });
      }
      const joined = await client.query(
        "INSERT INTO conversation_members (conversation_id, user_id) VALUES ($1, $2) ON CONFLICT DO NOTHING RETURNING user_id",
        [channel.conversation_id, request.user.sub]
      );
      await client.query("INSERT INTO channel_members (conversation_id, user_id) VALUES ($1, $2) ON CONFLICT DO NOTHING", [channel.conversation_id, request.user.sub]);
      await client.query("COMMIT");
      if (joined.rowCount) {
        if (channel.is_official) {
          await client.query(
            `INSERT INTO app_notifications(user_id, kind, title, body, payload)
             VALUES ($1, 'channel_join', 'به کانال رسمی خوش آمدی', 'عضویت شما در کانال رسمی ثبت شد', jsonb_build_object('conversationId', $2))`,
            [request.user.sub, channel.conversation_id]
          );
        }
        await client.query(
          `INSERT INTO app_notifications(user_id, kind, title, body, payload)
           SELECT cm.user_id, 'channel_join', 'عضو جدید در کانال', 'یک کاربر جدید به کانال شما پیوست',
                  jsonb_build_object('conversationId', $1, 'newMemberId', $2)
           FROM channel_members cm
           WHERE cm.conversation_id = $1 AND cm.role IN ('owner', 'moderator') AND cm.user_id <> $2`,
          [channel.conversation_id, request.user.sub]
        );
      }
      const membership = await client.query<{ role: string }>(
        "SELECT role FROM channel_members WHERE conversation_id = $1 AND user_id = $2",
        [channel.conversation_id, request.user.sub]
      );
      return { joined: true, conversationId: channel.conversation_id, role: membership.rows[0]?.role ?? "subscriber" };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Channel join failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  });

  app.get<{ Params: { messageId: string } }>("/v1/messages/:messageId/reactions", { preHandler: authenticate }, async (request, reply) => {
    const result = await pool.query(
      `SELECT r.emoji, count(*)::int AS count,
              bool_or(r.user_id = $2) AS "reactedByMe"
       FROM message_reactions r
       JOIN messages m ON m.id = r.message_id
       JOIN conversation_members cm ON cm.conversation_id = m.conversation_id AND cm.user_id = $2
       WHERE r.message_id = $1 AND m.deleted_at IS NULL
       GROUP BY r.emoji ORDER BY count(*) DESC`,
      [request.params.messageId, request.user.sub]
    );
    const visible = await pool.query(
      "SELECT 1 FROM messages m JOIN conversation_members cm ON cm.conversation_id = m.conversation_id WHERE m.id = $1 AND cm.user_id = $2 AND m.deleted_at IS NULL",
      [request.params.messageId, request.user.sub]
    );
    if (!visible.rowCount) return reply.code(404).send({ error: "message_not_found" });
    return { reactions: result.rows };
  });

  app.put<{ Params: { messageId: string }; Body: { emoji: string } }>("/v1/messages/:messageId/reactions", {
    preHandler: authenticate,
    schema: { body: { type: "object", additionalProperties: false, required: ["emoji"], properties: {
      emoji: { type: "string", enum: ["👍","❤️","😂","😮","😢","🔥","👏","🎉"] }
    } } }
  }, async (request, reply) => {
    const visible = await pool.query(
      "SELECT 1 FROM messages m JOIN conversation_members cm ON cm.conversation_id = m.conversation_id WHERE m.id = $1 AND cm.user_id = $2 AND m.deleted_at IS NULL",
      [request.params.messageId, request.user.sub]
    );
    if (!visible.rowCount) return reply.code(404).send({ error: "message_not_found" });
    await pool.query(
      "INSERT INTO message_reactions (message_id, user_id, emoji) VALUES ($1, $2, $3) ON CONFLICT DO NOTHING",
      [request.params.messageId, request.user.sub, request.body.emoji]
    );
    return { added: true };
  });

  app.delete<{ Params: { messageId: string }; Querystring: { emoji: string } }>("/v1/messages/:messageId/reactions", {
    preHandler: authenticate,
    schema: { querystring: { type: "object", required: ["emoji"], properties: {
      emoji: { type: "string", enum: ["👍","❤️","😂","😮","😢","🔥","👏","🎉"] }
    } } }
  }, async (request, reply) => {
    const visible = await pool.query(
      "SELECT 1 FROM messages m JOIN conversation_members cm ON cm.conversation_id = m.conversation_id WHERE m.id = $1 AND cm.user_id = $2 AND m.deleted_at IS NULL",
      [request.params.messageId, request.user.sub]
    );
    if (!visible.rowCount) return reply.code(404).send({ error: "message_not_found" });
    await pool.query("DELETE FROM message_reactions WHERE message_id = $1 AND user_id = $2 AND emoji = $3",
      [request.params.messageId, request.user.sub, request.query.emoji]);
    return { removed: true };
  });
};
