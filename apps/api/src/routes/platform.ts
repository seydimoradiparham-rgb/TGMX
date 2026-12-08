import type { FastifyPluginAsync, preHandlerHookHandler } from "fastify";
import type { Pool } from "pg";

type PlatformOptions = {
  pool: Pool;
  authenticate: preHandlerHookHandler;
  requireAdmin: preHandlerHookHandler;
  requireOwner: preHandlerHookHandler;

};

export const platformRoutes: FastifyPluginAsync<PlatformOptions> = async (app, options) => {
  const { pool, authenticate, requireAdmin, requireOwner } = options;

  app.get("/v1/me/progression", { preHandler: authenticate }, async (request) => {
    const result = await pool.query<{ level: number; level_locked: boolean; total_xp: string }>(
      `SELECT u.level, u.level_locked, COALESCE(x.total_xp, 0)::text AS total_xp
       FROM users u LEFT JOIN user_xp_totals x ON x.user_id = u.id WHERE u.id = $1`,
      [request.user.sub]
    );
    const row = result.rows[0];
    if (!row) return { progression: null };
    const totalXp = Number(row.total_xp);
    const level = row.level;
    const floorXp = Math.max(0, (level - 1) ** 2 * 100);
    const nextLevelXp = level ** 2 * 100;
    return { progression: { level, totalXp, levelLocked: row.level_locked,
      xpInLevel: Math.max(0, totalXp - floorXp), xpForNextLevel: Math.max(0, nextLevelXp - floorXp),
      xpRemaining: Math.max(0, nextLevelXp - totalXp) } };
  });

  app.post<{ Params: { id: string }; Body: { amount: number; reason: string } }>("/v1/admin/users/:id/xp", {
    preHandler: requireAdmin,
    schema: { params: { type: "object", required: ["id"], properties: { id: { type: "string", format: "uuid" } } },
      body: { type: "object", additionalProperties: false, required: ["amount", "reason"], properties: {
        amount: { type: "integer", minimum: 1, maximum: 100000 },
        reason: { type: "string", minLength: 2, maxLength: 160 }
      } } }
  }, async (request, reply) => {
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const target = await client.query("SELECT id FROM users WHERE id = $1 AND status = 'active' FOR UPDATE", [request.params.id]);
      if (!target.rowCount) { await client.query("ROLLBACK"); return reply.code(404).send({ error: "user_not_found" }); }
      await client.query("INSERT INTO user_xp_ledger(user_id, amount, reason) VALUES ($1, $2, $3)",
        [request.params.id, request.body.amount, request.body.reason.trim()]);
      const total = await client.query<{ total_xp: string }>(
        `INSERT INTO user_xp_totals(user_id, total_xp) VALUES ($1, $2)
         ON CONFLICT(user_id) DO UPDATE SET total_xp = user_xp_totals.total_xp + EXCLUDED.total_xp, updated_at = now()
         RETURNING total_xp::text`,
        [request.params.id, request.body.amount]
      );
      await client.query(
        `UPDATE users SET level = LEAST(1000, floor(sqrt($2::numeric / 100.0))::integer + 1), updated_at = now()
         WHERE id = $1 AND level_locked = false`,
        [request.params.id, total.rows[0]!.total_xp]
      );
      await client.query(
        "INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'user.xp_granted', 'user', $2, jsonb_build_object('amount', $3, 'reason', $4))",
        [request.user.sub, request.params.id, request.body.amount, request.body.reason.trim()]
      );
      await client.query("COMMIT");
      return { userId: request.params.id, totalXp: total.rows[0]!.total_xp };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "XP grant failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  });

  app.patch<{ Params: { id: string }; Body: { automatic: boolean } }>("/v1/admin/users/:id/progression", {
    preHandler: requireAdmin,
    schema: { params: { type: "object", required: ["id"], properties: { id: { type: "string", format: "uuid" } } },
      body: { type: "object", additionalProperties: false, required: ["automatic"], properties: { automatic: { type: "boolean" } } } }
  }, async (request, reply) => {
    const result = await pool.query(
      `UPDATE users u SET level_locked = NOT $2,
         level = CASE WHEN $2 THEN LEAST(1000, floor(sqrt(COALESCE(x.total_xp, 0)::numeric / 100.0))::integer + 1) ELSE u.level END,
         updated_at = now()
       FROM (SELECT user_id, total_xp FROM user_xp_totals WHERE user_id = $1) x
       WHERE u.id = $1 AND u.status = 'active'
       RETURNING u.id, u.level, u.level_locked AS "levelLocked"`,
      [request.params.id, request.body.automatic]
    );
    if (!result.rowCount) {
      const fallback = await pool.query(
        `UPDATE users SET level_locked = NOT $2,
           level = CASE WHEN $2 THEN 1 ELSE level END, updated_at = now()
         WHERE id = $1 AND status = 'active' RETURNING id, level, level_locked AS "levelLocked"`,
        [request.params.id, request.body.automatic]
      );
      if (!fallback.rowCount) return reply.code(404).send({ error: "user_not_found" });
      return { user: fallback.rows[0] };
    }
    await pool.query(
      "INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'user.progression_mode_changed', 'user', $2, jsonb_build_object('automatic', $3))",
      [request.user.sub, request.params.id, request.body.automatic]
    );
    return { user: result.rows[0] };
  });

  app.get("/v1/me/access", { preHandler: authenticate }, async (request) => {
    const result = await pool.query(
      `SELECT role, level, premium_unlimited AS "premiumUnlimited",
              stars_unlimited AS "starsUnlimited"
       FROM users WHERE id = $1 AND status = 'active'`,
      [request.user.sub]
    );
    return { access: result.rows[0] ?? null };
  });

  // ZXERGRAM-native trust badges; never represent these as Telegram-issued verification.
  app.patch<{ Params: { id: string }; Body: { verified?: boolean; major?: boolean; official?: boolean; creator?: boolean } }>(
    "/v1/admin/users/:id/badges",
    {
      preHandler: requireAdmin,
      schema: {
        params: { type: "object", required: ["id"], properties: { id: { type: "string", format: "uuid" } } },
        body: { type: "object", additionalProperties: false, minProperties: 1, properties: {
          verified: { type: "boolean" }, major: { type: "boolean" },
          official: { type: "boolean" }, creator: { type: "boolean" }
        } }
      }
    },
    async (request, reply) => {
      const result = await pool.query(
        `UPDATE users SET
           badge_verified = COALESCE($2, badge_verified),
           badge_major = COALESCE($3, badge_major),
           badge_official = COALESCE($4, badge_official),
           badge_creator = COALESCE($5, badge_creator),
           updated_at = now()
         WHERE id = $1 AND status = 'active'
         RETURNING id, badge_verified AS "verified", badge_major AS "major",
                   badge_official AS "official", badge_creator AS "creator"`,
        [request.params.id, request.body.verified ?? null, request.body.major ?? null,
         request.body.official ?? null, request.body.creator ?? null]
      );
      if (!result.rowCount) return reply.code(404).send({ error: "user_not_found_or_not_activated" });
      await pool.query(
        "INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'user.badges_changed', 'user', $2, $3::jsonb)",
        [request.user.sub, request.params.id, JSON.stringify(request.body)]
      );
      return { user: result.rows[0] };
    }
  );

  app.get<{ Querystring: { limit?: string } }>("/v1/me/notifications", { preHandler: authenticate }, async (request) => {
    const limit = Math.min(Math.max(Number(request.query.limit ?? 50), 1), 100);
    const result = await pool.query(
      `SELECT id, kind, title, body, payload, read_at AS "readAt", created_at AS "createdAt"
       FROM app_notifications WHERE user_id = $1
       ORDER BY created_at DESC LIMIT $2`,
      [request.user.sub, limit]
    );
    return { notifications: result.rows };
  });

  app.patch<{ Params: { id: string } }>("/v1/me/notifications/:id/read", {
    preHandler: authenticate,
    schema: { params: { type: "object", required: ["id"], properties: { id: { type: "string", format: "uuid" } } } }
  }, async (request, reply) => {
    const result = await pool.query(
      "UPDATE app_notifications SET read_at = COALESCE(read_at, now()) WHERE id = $1 AND user_id = $2 RETURNING id",
      [request.params.id, request.user.sub]
    );
    if (!result.rowCount) return reply.code(404).send({ error: "notification_not_found" });
    return { read: true };
  });

  app.patch("/v1/me/notifications/read-all", { preHandler: authenticate }, async (request) => {
    const result = await pool.query(
      "UPDATE app_notifications SET read_at = COALESCE(read_at, now()) WHERE user_id = $1 AND read_at IS NULL RETURNING id",
      [request.user.sub]
    );
    return { markedRead: result.rowCount ?? 0 };
  });

  app.get("/v1/events", { preHandler: authenticate }, async (request) => {
    const result = await pool.query(
      `SELECT e.id, e.title, e.body, e.starts_at AS "startsAt", e.ends_at AS "endsAt",
              EXISTS(SELECT 1 FROM event_reminders r WHERE r.event_id = e.id AND r.user_id = $1) AS "reminderSet"
       FROM platform_events e WHERE e.ends_at IS NULL OR e.ends_at > now()
       ORDER BY e.starts_at ASC LIMIT 100`,
      [request.user.sub]
    );
    return { events: result.rows };
  });

  app.post<{ Params: { id: string }; Body: { remindAt?: string } }>("/v1/events/:id/reminder", {
    preHandler: authenticate,
    schema: {
      params: { type: "object", required: ["id"], properties: { id: { type: "string", format: "uuid" } } },
      body: { type: "object", additionalProperties: false, properties: { remindAt: { type: "string", format: "date-time" } } }
    }
  }, async (request, reply) => {
    const event = await pool.query<{ starts_at: string }>(
      "SELECT starts_at FROM platform_events WHERE id = $1 AND (ends_at IS NULL OR ends_at > now())",
      [request.params.id]
    );
    if (!event.rowCount) return reply.code(404).send({ error: "event_not_found" });
    const remindAt = request.body.remindAt ? new Date(request.body.remindAt) : new Date(event.rows[0]!.starts_at);
    if (Number.isNaN(remindAt.getTime()) || remindAt.getTime() < Date.now() + 30_000 || remindAt.getTime() > new Date(event.rows[0]!.starts_at).getTime()) {
      return reply.code(400).send({ error: "invalid_reminder_time" });
    }
    await pool.query(
      `INSERT INTO event_reminders(event_id, user_id, remind_at) VALUES ($1, $2, $3)
       ON CONFLICT(event_id, user_id) DO UPDATE SET remind_at = EXCLUDED.remind_at, delivered_at = NULL`,
      [request.params.id, request.user.sub, remindAt.toISOString()]
    );
    return { reminderSet: true, remindAt: remindAt.toISOString() };
  });

  app.delete<{ Params: { id: string } }>("/v1/events/:id/reminder", { preHandler: authenticate }, async (request) => {
    await pool.query("DELETE FROM event_reminders WHERE event_id = $1 AND user_id = $2", [request.params.id, request.user.sub]);
    return { reminderSet: false };
  });

  app.post<{ Body: { title: string; body?: string; startsAt: string; endsAt?: string | null } }>("/v1/admin/events", {
    preHandler: requireAdmin,
    schema: { body: { type: "object", additionalProperties: false, required: ["title", "startsAt"], properties: {
      title: { type: "string", minLength: 2, maxLength: 100 },
      body: { type: "string", maxLength: 2000 },
      startsAt: { type: "string", format: "date-time" },
      endsAt: { anyOf: [{ type: "string", format: "date-time" }, { type: "null" }] }
    } } }
  }, async (request, reply) => {
    const starts = new Date(request.body.startsAt);
    const ends = request.body.endsAt ? new Date(request.body.endsAt) : null;
    if (Number.isNaN(starts.getTime()) || (ends && (Number.isNaN(ends.getTime()) || ends <= starts))) {
      return reply.code(400).send({ error: "invalid_event_time" });
    }
    const result = await pool.query(
      `INSERT INTO platform_events(title, body, starts_at, ends_at, created_by)
       VALUES ($1, $2, $3, $4, $5) RETURNING id, title, starts_at AS "startsAt", ends_at AS "endsAt"`,
      [request.body.title.trim(), request.body.body ?? "", starts.toISOString(), ends?.toISOString() ?? null, request.user.sub]
    );
    const event = result.rows[0]!;
    await pool.query(
      `INSERT INTO app_notifications(user_id, kind, title, body, payload)
       SELECT id, 'event', $1, $2, jsonb_build_object('eventId', $3) FROM users
       WHERE status = 'active' AND id <> $4`,
      [`رویداد جدید: ${event.title}`, request.body.body ?? "", event.id, request.user.sub]
    );
    return reply.code(201).send({ event });
  });

  app.patch<{ Params: { id: string }; Body: { level: number } }>("/v1/admin/users/:id/level", {
    preHandler: requireAdmin,
    schema: { params: { type: "object", required: ["id"], properties: { id: { type: "string", format: "uuid" } } },
      body: { type: "object", additionalProperties: false, required: ["level"], properties: { level: { type: "integer", minimum: 1, maximum: 1000 } } } }
  }, async (request, reply) => {
    const result = await pool.query(
      "UPDATE users SET level = $2, level_locked = true, updated_at = now() WHERE id = $1 AND status <> 'pending_activation' RETURNING id, level, level_locked AS \"levelLocked\"",
      [request.params.id, request.body.level]
    );
    if (!result.rowCount) return reply.code(404).send({ error: "user_not_found_or_not_activated" });
    await pool.query(
      "INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'user.level_changed', 'user', $2, jsonb_build_object('level', $3))",
      [request.user.sub, request.params.id, request.body.level]
    );
    return { user: result.rows[0] };
  });

  app.patch<{ Params: { id: string }; Body: { role: "user" | "admin" } }>("/v1/owner/users/:id/role", {
    preHandler: requireOwner,
    schema: { params: { type: "object", required: ["id"], properties: { id: { type: "string", format: "uuid" } } },
      body: { type: "object", additionalProperties: false, required: ["role"], properties: { role: { type: "string", enum: ["user", "admin"] } } } }
  }, async (request, reply) => {
    if (request.params.id === request.user.sub) return reply.code(409).send({ error: "owner_role_is_immutable" });
    const result = await pool.query(
      `UPDATE users SET role = $2,
         stars_unlimited = ($2 = 'admin'),
         premium_unlimited = ($2 = 'admin'),
         updated_at = now()
       WHERE id = $1 AND status = 'active' AND role <> 'owner'
       RETURNING id, role, stars_unlimited AS "starsUnlimited", premium_unlimited AS "premiumUnlimited"`,
      [request.params.id, request.body.role]
    );
    if (!result.rowCount) return reply.code(404).send({ error: "user_not_found_or_owner" });
    await pool.query(
      "INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'user.role_changed', 'user', $2, jsonb_build_object('role', $3))",
      [request.user.sub, request.params.id, request.body.role]
    );
    return { user: result.rows[0] };
  });

  app.patch<{ Params: { id: string }; Body: { premiumUnlimited?: boolean; starsUnlimited?: boolean } }>("/v1/owner/users/:id/privileges", {
    preHandler: requireOwner,
    schema: { params: { type: "object", required: ["id"], properties: { id: { type: "string", format: "uuid" } } },
      body: { type: "object", additionalProperties: false, minProperties: 1, properties: {
        premiumUnlimited: { type: "boolean" }, starsUnlimited: { type: "boolean" }
      } } }
  }, async (request, reply) => {
    const result = await pool.query(
      `UPDATE users SET
         premium_unlimited = COALESCE($2, premium_unlimited),
         stars_unlimited = COALESCE($3, stars_unlimited),
         updated_at = now()
       WHERE id = $1 AND status = 'active'
       RETURNING id, role, premium_unlimited AS "premiumUnlimited", stars_unlimited AS "starsUnlimited"`,
      [request.params.id, request.body.premiumUnlimited ?? null, request.body.starsUnlimited ?? null]
    );
    if (!result.rowCount) return reply.code(404).send({ error: "user_not_found" });
    await pool.query(
      "INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'user.privileges_changed', 'user', $2, $3::jsonb)",
      [request.user.sub, request.params.id, JSON.stringify(request.body)]
    );
    return { user: result.rows[0] };
  });

  app.post<{ Params: { id: string } }>("/v1/owner/channels/:id/official", {
    preHandler: requireOwner,
    schema: { params: { type: "object", required: ["id"], properties: { id: { type: "string", format: "uuid" } } } }
  }, async (request, reply) => {
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const target = await client.query("SELECT conversation_id FROM channel_details WHERE conversation_id = $1 FOR UPDATE", [request.params.id]);
      if (!target.rowCount) { await client.query("ROLLBACK"); return reply.code(404).send({ error: "channel_not_found" }); }
      await client.query("UPDATE channel_details SET is_official = false WHERE is_official = true");
      await client.query("UPDATE channel_details SET is_official = true WHERE conversation_id = $1", [request.params.id]);
      await client.query("INSERT INTO audit_events(actor_id, action, subject_type, subject_id) VALUES ($1, 'channel.set_official', 'conversation', $2)", [request.user.sub, request.params.id]);
      await client.query("COMMIT");
      return { officialChannelId: request.params.id };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Official channel assignment failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  });

  app.get("/v1/channels/official", { preHandler: authenticate }, async (request, reply) => {
    const result = await pool.query(
      `SELECT c.id, c.title, d.slug, d.description,
              EXISTS(SELECT 1 FROM channel_members cm WHERE cm.conversation_id = c.id AND cm.user_id = $1) AS "isMember"
       FROM channel_details d JOIN conversations c ON c.id = d.conversation_id
       WHERE d.is_official = true LIMIT 1`,
      [request.user.sub]
    );
    if (!result.rowCount) return reply.code(404).send({ error: "official_channel_not_configured" });
    return { channel: result.rows[0] };
  });

  app.post<{ Body: { username: string; userId: string } }>("/v1/owner/usernames/assign", {
    preHandler: requireOwner,
    schema: { body: { type: "object", additionalProperties: false, required: ["username", "userId"], properties: {
      username: { type: "string", pattern: "^[A-Za-z0-9_]{4,32}$" },
      userId: { type: "string", format: "uuid" }
    } } }
  }, async (request, reply) => {
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const target = await client.query("SELECT id FROM users WHERE id = $1 AND status = 'active' FOR UPDATE", [request.body.userId]);
      if (!target.rowCount) { await client.query("ROLLBACK"); return reply.code(404).send({ error: "user_not_found" }); }
      await client.query("INSERT INTO reserved_usernames(username, created_by) VALUES ($1, $2) ON CONFLICT DO NOTHING", [request.body.username, request.user.sub]);
      const reservation = await client.query("SELECT assigned_user_id FROM reserved_usernames WHERE lower(username) = lower($1) FOR UPDATE", [request.body.username]);
      if (reservation.rows[0]?.assigned_user_id && reservation.rows[0].assigned_user_id !== request.body.userId) {
        await client.query("ROLLBACK");
        return reply.code(409).send({ error: "username_already_assigned" });
      }
      const updated = await client.query("UPDATE users SET username = $2, updated_at = now() WHERE id = $1 RETURNING id, username", [request.body.userId, request.body.username]);
      await client.query("UPDATE reserved_usernames SET assigned_user_id = $2, assigned_at = now() WHERE lower(username) = lower($1)", [request.body.username, request.body.userId]);
      await client.query("INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'username.reserved_assigned', 'user', $2, jsonb_build_object('username', $3))", [request.user.sub, request.body.userId, request.body.username]);
      await client.query("COMMIT");
      return { assignment: updated.rows[0] };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      if ((error as { code?: string }).code === "23505") return reply.code(409).send({ error: "username_taken" });
      request.log.error({ err: error }, "Reserved username assignment failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  });

  app.post<{ Params: { giftId: string }; Body: { recipientId: string } }>("/v1/gifts/:giftId/transfer", {
    preHandler: authenticate,
    config: { rateLimit: { max: 10, timeWindow: "1 hour" } },
    schema: { params: { type: "object", required: ["giftId"], properties: { giftId: { type: "string", format: "uuid" } } },
      body: { type: "object", additionalProperties: false, required: ["recipientId"], properties: { recipientId: { type: "string", format: "uuid" } } } }
  }, async (request, reply) => {
    if (request.body.recipientId === request.user.sub) return reply.code(400).send({ error: "cannot_transfer_to_self" });
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const recipient = await client.query("SELECT id FROM users WHERE id = $1 AND status = 'active' FOR SHARE", [request.body.recipientId]);
      if (!recipient.rowCount) { await client.query("ROLLBACK"); return reply.code(404).send({ error: "recipient_not_found" }); }
      const gift = await client.query("SELECT id FROM user_gifts WHERE id = $1 AND owner_id = $2 AND status = 'active' FOR UPDATE", [request.params.giftId, request.user.sub]);
      if (!gift.rowCount) { await client.query("ROLLBACK"); return reply.code(404).send({ error: "gift_not_owned_or_inactive" }); }
      await client.query("UPDATE user_gifts SET owner_id = $2, updated_at = now() WHERE id = $1", [request.params.giftId, request.body.recipientId]);
      const transfer = await client.query("INSERT INTO gift_transfers(gift_id, from_user_id, to_user_id) VALUES ($1, $2, $3) RETURNING id", [request.params.giftId, request.user.sub, request.body.recipientId]);
      await client.query("INSERT INTO app_notifications(user_id, kind, title, body, payload) VALUES ($1, 'gift_received', 'یک هدیه دریافت کردی', 'یک گیفت جدید به مجموعه‌ات اضافه شد', jsonb_build_object('giftId', $2, 'fromUserId', $3))", [request.body.recipientId, request.params.giftId, request.user.sub]);
      await client.query("INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'gift.transferred', 'user_gift', $2, jsonb_build_object('toUserId', $3, 'transferId', $4))", [request.user.sub, request.params.giftId, request.body.recipientId, transfer.rows[0]!.id]);
      await client.query("COMMIT");
      return { transferred: true, transferId: transfer.rows[0]!.id, giftId: request.params.giftId };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Gift transfer failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  });

  app.put<{ Body: { installationId: string; provider: "fcm" | "apns"; deviceToken: string; deviceLabel?: string } }>("/v1/me/push-devices", {
    preHandler: authenticate,
    config: { rateLimit: { max: 20, timeWindow: "1 hour" } },
    schema: { body: { type: "object", additionalProperties: false, required: ["installationId", "provider", "deviceToken"], properties: {
      installationId: { type: "string", format: "uuid" },
      provider: { type: "string", enum: ["fcm", "apns"] },
      deviceToken: { type: "string", minLength: 32, maxLength: 4096 },
      deviceLabel: { type: "string", maxLength: 100 }
    } } }
  }, async (request, reply) => {
    try {
      const result = await pool.query(
        `INSERT INTO push_devices(user_id, installation_id, provider, device_token, device_label)
         VALUES ($1, $2, $3, $4, $5)
         ON CONFLICT(user_id, installation_id) DO UPDATE
           SET provider = EXCLUDED.provider, device_token = EXCLUDED.device_token,
               device_label = EXCLUDED.device_label, updated_at = now(), last_seen_at = now()
         RETURNING id, provider, device_label AS "deviceLabel", last_seen_at AS "lastSeenAt"`,
        [request.user.sub, request.body.installationId, request.body.provider, request.body.deviceToken, request.body.deviceLabel ?? null]
      );
      return { device: result.rows[0] };
    } catch (error) {
      if ((error as { code?: string }).code === "23505") return reply.code(409).send({ error: "device_token_in_use" });
      request.log.error({ err: error }, "Push device registration failed");
      return reply.code(500).send({ error: "internal_error" });
    }
  });

  app.delete<{ Params: { installationId: string } }>("/v1/me/push-devices/:installationId", {
    preHandler: authenticate,
    schema: { params: { type: "object", required: ["installationId"], properties: { installationId: { type: "string", format: "uuid" } } } }
  }, async (request) => {
    const result = await pool.query(
      "DELETE FROM push_devices WHERE user_id = $1 AND installation_id = $2",
      [request.user.sub, request.params.installationId]
    );
    return { removed: (result.rowCount ?? 0) > 0 };
  });

};
