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

  app.get("/v1/me/access", { preHandler: authenticate }, async (request) => {
    const result = await pool.query(
      `SELECT role, level, premium_unlimited AS "premiumUnlimited",
              stars_unlimited AS "starsUnlimited"
       FROM users WHERE id = $1 AND status = 'active'`,
      [request.user.sub]
    );
    return { access: result.rows[0] ?? null };
  });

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
      "UPDATE users SET level = $2, updated_at = now() WHERE id = $1 AND status <> 'pending_activation' RETURNING id, level",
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
};
