import type { FastifyPluginAsync, preHandlerHookHandler } from "fastify";
import type { Pool } from "pg";

type Options = { pool: Pool; authenticate: preHandlerHookHandler; requireAdmin: preHandlerHookHandler };

export const moderationRoutes: FastifyPluginAsync<Options> = async (app, { pool, authenticate, requireAdmin }) => {
  app.get("/v1/me/blocked-users", { preHandler: authenticate }, async (request) => {
    const result = await pool.query(
      `SELECT u.id, u.display_name AS "displayName", u.username, b.created_at AS "blockedAt"
       FROM user_blocks b JOIN users u ON u.id = b.blocked_id
       WHERE b.blocker_id = $1 ORDER BY b.created_at DESC LIMIT 500`,
      [request.user.sub]
    );
    return { users: result.rows };
  });

  app.post<{ Params: { id: string } }>("/v1/users/:id/block", {
    preHandler: authenticate,
    config: { rateLimit: { max: 30, timeWindow: "1 hour" } },
    schema: { params: { type: "object", required: ["id"], properties: { id: { type: "string", format: "uuid" } } } }
  }, async (request, reply) => {
    if (request.params.id === request.user.sub) return reply.code(400).send({ error: "cannot_block_self" });
    const target = await pool.query("SELECT 1 FROM users WHERE id = $1 AND status = 'active'", [request.params.id]);
    if (!target.rowCount) return reply.code(404).send({ error: "user_not_found" });
    await pool.query(
      "INSERT INTO user_blocks (blocker_id, blocked_id) VALUES ($1, $2) ON CONFLICT DO NOTHING",
      [request.user.sub, request.params.id]
    );
    return { blocked: true, userId: request.params.id };
  });

  app.delete<{ Params: { id: string } }>("/v1/users/:id/block", {
    preHandler: authenticate,
    schema: { params: { type: "object", required: ["id"], properties: { id: { type: "string", format: "uuid" } } } }
  }, async (request) => {
    const result = await pool.query(
      "DELETE FROM user_blocks WHERE blocker_id = $1 AND blocked_id = $2 RETURNING blocked_id",
      [request.user.sub, request.params.id]
    );
    return { blocked: false, removed: Boolean(result.rowCount) };
  });

  app.post<{ Params: { id: string }; Body: { reason: "spam" | "harassment" | "impersonation" | "scam" | "other"; details?: string } }>("/v1/users/:id/report", {
    preHandler: authenticate,
    config: { rateLimit: { max: 10, timeWindow: "1 hour" } },
    schema: {
      params: { type: "object", required: ["id"], properties: { id: { type: "string", format: "uuid" } } },
      body: { type: "object", additionalProperties: false, required: ["reason"], properties: {
        reason: { type: "string", enum: ["spam", "harassment", "impersonation", "scam", "other"] },
        details: { type: "string", maxLength: 2000 }
      } }
    }
  }, async (request, reply) => {
    if (request.params.id === request.user.sub) return reply.code(400).send({ error: "cannot_report_self" });
    const target = await pool.query("SELECT 1 FROM users WHERE id = $1 AND status = 'active'", [request.params.id]);
    if (!target.rowCount) return reply.code(404).send({ error: "user_not_found" });
    const result = await pool.query(
      `INSERT INTO user_reports (reporter_id, reported_user_id, reason, details)
       VALUES ($1, $2, $3, $4) RETURNING id, status, created_at AS "createdAt"`,
      [request.user.sub, request.params.id, request.body.reason, (request.body.details ?? "").trim()]
    );
    return reply.code(201).send({ report: result.rows[0] });
  });

  app.get<{ Querystring: { status?: "pending" | "reviewed" | "actioned" | "dismissed"; limit?: number } }>("/v1/admin/user-reports", {
    preHandler: [authenticate, requireAdmin],
    schema: { querystring: { type: "object", additionalProperties: false, properties: {
      status: { type: "string", enum: ["pending", "reviewed", "actioned", "dismissed"] },
      limit: { type: "integer", minimum: 1, maximum: 100 }
    } } }
  }, async (request) => {
    const result = await pool.query(
      `SELECT r.id, r.reason, r.details, r.status, r.created_at AS "createdAt",
              reporter.id AS "reporterId", reporter.display_name AS "reporterName",
              target.id AS "reportedUserId", target.display_name AS "reportedUserName",
              target.username AS "reportedUsername",
              reviewer.display_name AS "reviewedByName", r.reviewed_at AS "reviewedAt"
       FROM user_reports r
       JOIN users reporter ON reporter.id = r.reporter_id
       JOIN users target ON target.id = r.reported_user_id
       LEFT JOIN users reviewer ON reviewer.id = r.reviewed_by
       WHERE ($1::text IS NULL OR r.status = $1)
       ORDER BY CASE WHEN r.status = 'pending' THEN 0 ELSE 1 END, r.created_at DESC
       LIMIT $2`,
      [request.query.status ?? null, Math.min(100, Math.max(1, request.query.limit ?? 50))]
    );
    return { reports: result.rows };
  });

  app.patch<{ Params: { id: string }; Body: { status: "reviewed" | "actioned" | "dismissed" } }>("/v1/admin/user-reports/:id", {
    preHandler: [authenticate, requireAdmin],
    schema: {
      params: { type: "object", required: ["id"], properties: { id: { type: "string", format: "uuid" } } },
      body: { type: "object", additionalProperties: false, required: ["status"], properties: {
        status: { type: "string", enum: ["reviewed", "actioned", "dismissed"] }
      } }
    }
  }, async (request, reply) => {
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const updated = await client.query(
        `UPDATE user_reports SET status = $2, reviewed_by = $3, reviewed_at = now()
         WHERE id = $1 RETURNING id, reported_user_id, status`,
        [request.params.id, request.body.status, request.user.sub]
      );
      if (!updated.rowCount) { await client.query("ROLLBACK"); return reply.code(404).send({ error: "report_not_found" }); }
      const report = updated.rows[0]!;
      await client.query(
        `INSERT INTO audit_events (actor_id, action, subject_type, subject_id, details)
         VALUES ($1, 'user_report.reviewed', 'user_report', $2, $3::jsonb)`,
        [request.user.sub, report.id, JSON.stringify({ status: report.status, reportedUserId: report.reported_user_id })]
      );
      await client.query("COMMIT");
      return { report: { id: report.id, status: report.status } };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "User report review failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  });
};
