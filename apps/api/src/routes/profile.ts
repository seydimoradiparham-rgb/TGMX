import type { FastifyPluginAsync, preHandlerHookHandler } from "fastify";
import type { Pool } from "pg";

type Options = { pool: Pool; authenticate: preHandlerHookHandler };
const usernamePattern = "^[A-Za-z0-9_]{4,32}$";

export const profileRoutes: FastifyPluginAsync<Options> = async (app, { pool, authenticate }) => {
  app.get("/v1/me/profile", { preHandler: authenticate }, async (request, reply) => {
    const result = await pool.query(
      `SELECT id, display_name AS "displayName", username,
              badge_verified AS verified, badge_major AS major,
              badge_official AS official, badge_creator AS creator,
              level, status
       FROM users WHERE id = $1 AND status = 'active'`,
      [request.user.sub]
    );
    if (!result.rowCount) return reply.code(404).send({ error: "profile_not_found" });
    return { profile: result.rows[0] };
  });

  app.patch<{ Body: { displayName?: string; username?: string } }>("/v1/me/profile", {
    preHandler: authenticate,
    config: { rateLimit: { max: 10, timeWindow: "1 hour" } },
    schema: {
      body: { type: "object", additionalProperties: false, minProperties: 1, properties: {
        displayName: { type: "string", minLength: 1, maxLength: 60 },
        username: { type: "string", pattern: usernamePattern }
      } }
    }
  }, async (request, reply) => {
    const displayName = request.body.displayName?.trim();
    const username = request.body.username?.trim();
    if (displayName !== undefined && !displayName.length) {
      return reply.code(400).send({ error: "display_name_required" });
    }
    try {
      const result = await pool.query(
        `UPDATE users SET
           display_name = COALESCE($2, display_name),
           username = COALESCE($3, username),
           updated_at = now()
         WHERE id = $1 AND status = 'active'
         RETURNING id, display_name AS "displayName", username,
                   badge_verified AS verified, badge_major AS major,
                   badge_official AS official, badge_creator AS creator, level`,
        [request.user.sub, displayName ?? null, username ?? null]
      );
      if (!result.rowCount) return reply.code(404).send({ error: "profile_not_found" });
      return { profile: result.rows[0] };
    } catch (error) {
      if ((error as { code?: string }).code === "23505") {
        return reply.code(409).send({ error: "username_already_taken" });
      }
      request.log.error({ err: error }, "Profile update failed");
      return reply.code(500).send({ error: "internal_error" });
    }
  });

  app.get<{ Params: { id: string } }>("/v1/users/:id", {
    preHandler: authenticate,
    schema: { params: { type: "object", required: ["id"], properties: {
      id: { type: "string", format: "uuid" }
    } } }
  }, async (request, reply) => {
    const result = await pool.query(
      `SELECT id, display_name AS "displayName", username,
              badge_verified AS verified, badge_major AS major,
              badge_official AS official, badge_creator AS creator, level
       FROM users WHERE id = $1 AND status = 'active'`,
      [request.params.id]
    );
    if (!result.rowCount) return reply.code(404).send({ error: "user_not_found" });
    return { user: result.rows[0] };
  });
};
