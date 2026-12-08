import "dotenv/config";
import { createHash, randomBytes } from "node:crypto";
import { hashActivationCode, safeHashEqual, isAdminRole, canManageTargetRole, isPhoneE164, PHONE_E164_PATTERN } from "./auth/activation-code.js";
import Fastify, { type FastifyReply, type FastifyRequest } from "fastify";
import jwt from "@fastify/jwt";
import rateLimit from "@fastify/rate-limit";
import websocket from "@fastify/websocket";
import argon2 from "argon2";
import { Pool } from "pg";
import { giftRoutes } from "./routes/gifts.js";
import { communityRoutes } from "./routes/community.js";
import { platformRoutes } from "./routes/platform.js";
import { mediaRoutes } from "./routes/media.js";
import { callRoutes } from "./routes/calls.js";
import { stickerRoutes } from "./routes/stickers.js";
import { emojiRoutes } from "./routes/emojis.js";
import { profileRoutes } from "./routes/profile.js";
import { walletRoutes } from "./routes/wallet.js";
import { moderationRoutes } from "./routes/moderation.js";

type Role = "user" | "admin" | "owner";
type JwtUser = { sub: string; role: Role; sid: string };

declare module "@fastify/jwt" {
  interface FastifyJWT {
    payload: JwtUser;
    user: JwtUser;
  }
}

const databaseUrl = process.env.DATABASE_URL;
const jwtSecret = process.env.JWT_SECRET;
if (!databaseUrl) throw new Error("DATABASE_URL must be configured");
if (!jwtSecret || Buffer.byteLength(jwtSecret) < 32) {
  throw new Error("JWT_SECRET must be set to a random secret of at least 32 bytes");
}

const pool = new Pool({ connectionString: databaseUrl });
const app = Fastify({
  logger: {
    level: process.env.LOG_LEVEL ?? "info",
    redact: [
      "req.headers.authorization", "req.headers.cookie",
      "*.password", "*.activationCode", "*.token", "*.code"
    ]
  },
  bodyLimit: 16 * 1024
});

await app.register(websocket);
await app.register(jwt, { secret: jwtSecret, sign: { expiresIn: "15m" } });
await app.register(rateLimit, { global: true, max: 120, timeWindow: "1 minute" });

const phonePattern = PHONE_E164_PATTERN;
const passwordSchema = { type: "string", minLength: 10, maxLength: 128 } as const;

async function issueSession(userId: string, role: Role, request?: FastifyRequest) {
  const refreshToken = randomBytes(48).toString("base64url");
  const tokenHash = createHash("sha256").update(refreshToken).digest("hex");
  const session = await pool.query<{ id: string }>(
    `INSERT INTO refresh_sessions(user_id, token_hash, expires_at, user_agent, ip_address)
     VALUES ($1, $2, now() + interval '30 days', $3, $4) RETURNING id`,
    [userId, tokenHash, request?.headers["user-agent"]?.slice(0, 512) ?? null, request?.ip ?? null]
  );
  return {
    accessToken: app.jwt.sign({ sub: userId, role, sid: session.rows[0]!.id }),
    refreshToken,
    tokenType: "Bearer",
    expiresIn: 900,
    refreshExpiresIn: 2592000
  };
}
async function authenticate(request: FastifyRequest, reply: FastifyReply): Promise<void> {
  try {
    await request.jwtVerify();
    const account = await pool.query<{ status: string }>(
      `SELECT u.status FROM users u
       JOIN refresh_sessions s ON s.user_id = u.id
       WHERE u.id = $1 AND s.id = $2 AND s.revoked_at IS NULL AND s.expires_at > now()`,
      [request.user.sub, request.user.sid]
    );
    if (!account.rowCount || account.rows[0]!.status !== "active") {
      await reply.code(401).send({ error: "unauthorized" });
    }
  } catch {
    if (!reply.sent) await reply.code(401).send({ error: "unauthorized" });
  }
}
async function requireAdmin(request: FastifyRequest, reply: FastifyReply): Promise<void> {
  await authenticate(request, reply);
  if (reply.sent) return;
  const account = await pool.query<{ role: Role }>(
    "SELECT role FROM users WHERE id = $1 AND status = 'active'", [request.user.sub]
  );
  if (!account.rowCount || !isAdminRole(account.rows[0]!.role)) {
    await reply.code(403).send({ error: "forbidden" });
    return;
  }
  request.user.role = account.rows[0]!.role;
}

// Optional one-time bootstrap: set OWNER_PHONE_E164 to the already-provisioned owner account.
if (process.env.OWNER_PHONE_E164) {
  const ownerPhone = process.env.OWNER_PHONE_E164;
  if (!isPhoneE164(ownerPhone)) throw new Error("OWNER_PHONE_E164 must be a valid E.164 phone");
  await pool.query(
    "UPDATE users SET role = 'owner', stars_unlimited = true, premium_unlimited = true, updated_at = now() WHERE phone_e164 = $1 AND status = 'active'",
    [ownerPhone]
  );
}
async function requireOwner(request: FastifyRequest, reply: FastifyReply): Promise<void> {
  await authenticate(request, reply);
  if (reply.sent) return;
  const account = await pool.query<{ role: Role }>(
    "SELECT role FROM users WHERE id = $1 AND status = 'active'", [request.user.sub]
  );
  if (!account.rowCount || account.rows[0]!.role !== "owner") {
    await reply.code(403).send({ error: "owner_only" });
    return;
  }
  request.user.role = "owner";
}

await app.register(giftRoutes, { pool, authenticate, requireAdmin });
await app.register(communityRoutes, { pool, authenticate });
await app.register(platformRoutes, { pool, authenticate, requireAdmin, requireOwner });
await app.register(walletRoutes, { pool, authenticate });
await app.register(moderationRoutes, { pool, authenticate, requireAdmin });
await app.register(mediaRoutes, { pool, authenticate });
await app.register(stickerRoutes, { pool, authenticate });
await app.register(emojiRoutes, { pool, authenticate });
await app.register(profileRoutes, { pool, authenticate });

app.get("/health", async () => ({
  status: "ok", service: "zxergram-api", timestamp: new Date().toISOString()
}));
app.get("/ready", async (_request, reply) => {
  try {
    await pool.query("SELECT 1");
    return { status: "ready", database: "reachable" };
  } catch {
    return reply.code(503).send({ status: "not_ready", database: "unreachable" });
  }
});

app.post<{ Body: { phone: string; code: string; displayName?: string } }>(
  "/v1/auth/verify-code",
  {
    config: { rateLimit: { max: 10, timeWindow: "15 minutes" } },
    schema: { body: { type: "object", additionalProperties: false, required: ["phone", "code"],
      properties: {
        phone: { type: "string", pattern: phonePattern, maxLength: 16 },
        code: { type: "string", pattern: "^[0-9]{8}$" },
        displayName: { type: "string", maxLength: 60 }
      } } }
  },
  async (request, reply) => {
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const accountResult = await client.query<{ id: string; status: string; role: Role; display_name: string }>(
        "SELECT id, status, role, display_name FROM users WHERE phone_e164 = $1 FOR UPDATE", [request.body.phone]
      );
      const account = accountResult.rows[0];
      if (!account || !["active", "pending_activation"].includes(account.status)) {
        await client.query("ROLLBACK");
        return reply.code(400).send({ error: "invalid_or_expired_code" });
      }
      const codeResult = await client.query<{ id: string; code_hash: string; attempts: number }>(
        `SELECT id, code_hash, attempts FROM activation_codes
         WHERE user_id = $1 AND consumed_at IS NULL AND expires_at > now()
         ORDER BY created_at DESC LIMIT 1 FOR UPDATE`, [account.id]
      );
      const stored = codeResult.rows[0];
      if (!stored || stored.attempts >= 5 || !safeHashEqual(stored.code_hash, hashActivationCode(request.body.code, jwtSecret!))) {
        if (stored) {
          await client.query(
            "UPDATE activation_codes SET attempts = attempts + 1, consumed_at = CASE WHEN attempts + 1 >= 5 THEN now() ELSE consumed_at END WHERE id = $1",
            [stored.id]
          );
        }
        await client.query("COMMIT");
        return reply.code(400).send({ error: "invalid_or_expired_code" });
      }
      await client.query("UPDATE activation_codes SET consumed_at = now() WHERE id = $1", [stored.id]);
      let canonicalDisplayName = account.display_name;
      if (account.status === "pending_activation") {
        const activated = await client.query<{ display_name: string }>(
          "UPDATE users SET status = 'active', display_name = COALESCE(NULLIF($2, ''), display_name), updated_at = now() WHERE id = $1 RETURNING display_name",
          [account.id, request.body.displayName ?? ""]
        );
        canonicalDisplayName = activated.rows[0]!.display_name;
      }
      await client.query(
        `INSERT INTO audit_events (actor_id, action, subject_type, subject_id, details)
         VALUES ($1, 'account.activation_code_verified', 'user', $1, '{}'::jsonb)`, [account.id]
      );
      await client.query("COMMIT");
      return {
        ...(await issueSession(account.id, account.role, request)),
        user: { id: account.id, phone: request.body.phone,
          displayName: canonicalDisplayName, role: account.role }
      };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Activation code verification failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  }
);

app.post<{ Body: { phone: string; password: string } }>(
  "/v1/auth/login",
  {
    config: { rateLimit: { max: 5, timeWindow: "15 minutes" } },
    schema: {
      body: {
        type: "object", additionalProperties: false, required: ["phone", "password"],
        properties: {
          phone: { type: "string", pattern: phonePattern, maxLength: 16 },
          password: passwordSchema
        }
      }
    }
  },
  async (request, reply) => {
    const { phone, password } = request.body;
    const result = await pool.query<{
      id: string; display_name: string; role: Role; status: string; password_hash: string | null
    }>(
      "SELECT id, display_name, role, status, password_hash FROM users WHERE phone_e164 = $1",
      [phone]
    );
    const user = result.rows[0];
    const valid = user?.password_hash
      ? await argon2.verify(user.password_hash, password).catch(() => false) : false;
    if (!user || user.status !== "active" || !isAdminRole(user.role) || !valid) {
      return reply.code(401).send({ error: "invalid_credentials" });
    }
    return {
      ...(await issueSession(user.id, user.role, request)),
      user: { id: user.id, phone, displayName: user.display_name, role: user.role }
    };
  }
);

app.post<{ Body: { refreshToken: string } }>("/v1/auth/refresh", {
  config: { rateLimit: { max: 20, timeWindow: "15 minutes" } },
  schema: { body: { type: "object", additionalProperties: false, required: ["refreshToken"],
    properties: { refreshToken: { type: "string", minLength: 40, maxLength: 128 } } } }
}, async (request, reply) => {
  const tokenHash = createHash("sha256").update(request.body.refreshToken).digest("hex");
  const client = await pool.connect();
  try {
    await client.query("BEGIN");
    const found = await client.query<{ id: string; user_id: string; revoked_at: string | null; expires_at: string; role: Role; status: string }>(
      `SELECT s.id, s.user_id, s.revoked_at, s.expires_at, u.role, u.status
       FROM refresh_sessions s JOIN users u ON u.id = s.user_id
       WHERE s.token_hash = $1 FOR UPDATE OF s`, [tokenHash]
    );
    const session = found.rows[0];
    if (!session) { await client.query("ROLLBACK"); return reply.code(401).send({ error: "invalid_refresh_token" }); }
    if (session.revoked_at) {
      await client.query("UPDATE refresh_sessions SET revoked_at = COALESCE(revoked_at, now()) WHERE user_id = $1", [session.user_id]);
      await client.query("COMMIT");
      return reply.code(401).send({ error: "refresh_token_reuse_detected" });
    }
    if (new Date(session.expires_at).getTime() <= Date.now() || session.status !== "active") {
      await client.query("UPDATE refresh_sessions SET revoked_at = now() WHERE id = $1", [session.id]);
      await client.query("COMMIT");
      return reply.code(401).send({ error: "refresh_token_expired" });
    }
    const refreshToken = randomBytes(48).toString("base64url");
    const nextHash = createHash("sha256").update(refreshToken).digest("hex");
    const next = await client.query<{ id: string }>(
      `INSERT INTO refresh_sessions(user_id, token_hash, expires_at, user_agent, ip_address)
       VALUES ($1, $2, now() + interval '30 days', $3, $4) RETURNING id`,
      [session.user_id, nextHash, request.headers["user-agent"]?.slice(0, 512) ?? null, request.ip]
    );
    await client.query("UPDATE refresh_sessions SET revoked_at = now(), replaced_by = $2 WHERE id = $1", [session.id, next.rows[0]!.id]);
    await client.query("COMMIT");
    return {
      accessToken: app.jwt.sign({ sub: session.user_id, role: session.role, sid: next.rows[0]!.id }),
      refreshToken, tokenType: "Bearer", expiresIn: 900, refreshExpiresIn: 2592000
    };
  } catch (error) {
    await client.query("ROLLBACK").catch(() => undefined);
    request.log.error({ err: error }, "Refresh token rotation failed");
    return reply.code(500).send({ error: "internal_error" });
  } finally { client.release(); }
});

app.post<{ Body: { refreshToken: string } }>("/v1/auth/logout", {
  schema: { body: { type: "object", additionalProperties: false, required: ["refreshToken"],
    properties: { refreshToken: { type: "string", minLength: 40, maxLength: 128 } } } }
}, async (request) => {
  const tokenHash = createHash("sha256").update(request.body.refreshToken).digest("hex");
  await pool.query("UPDATE refresh_sessions SET revoked_at = COALESCE(revoked_at, now()) WHERE token_hash = $1", [tokenHash]);
  return { loggedOut: true };
});

app.get("/v1/me/sessions", { preHandler: authenticate }, async (request) => {
  const result = await pool.query(
    `SELECT id, created_at AS "createdAt", expires_at AS "expiresAt",
            revoked_at AS "revokedAt", user_agent AS "userAgent", host(ip_address) AS "ipAddress",
            (id = $2::uuid) AS "isCurrent"
     FROM refresh_sessions WHERE user_id = $1 AND revoked_at IS NULL AND expires_at > now()
     ORDER BY created_at DESC LIMIT 50`,
    [request.user.sub, request.user.sid]
  );
  return { sessions: result.rows };
});

app.delete<{ Params: { id: string } }>("/v1/me/sessions/:id", {
  preHandler: authenticate,
  schema: { params: { type: "object", required: ["id"], properties: { id: { type: "string", format: "uuid" } } } }
}, async (request, reply) => {
  const result = await pool.query(
    "UPDATE refresh_sessions SET revoked_at = now() WHERE id = $1 AND user_id = $2 AND revoked_at IS NULL RETURNING id",
    [request.params.id, request.user.sub]
  );
  if (!result.rowCount) return reply.code(404).send({ error: "session_not_found" });
  for (const socket of liveSocketsBySession.get(request.params.id) ?? []) {
    if (socket.readyState === 1) socket.close(1008, "session_revoked");
  }
  return { revoked: true, sessionId: request.params.id };
});

app.post("/v1/me/sessions/revoke-all", { preHandler: authenticate }, async (request) => {
  const result = await pool.query<{ id: string }>(
    "UPDATE refresh_sessions SET revoked_at = now() WHERE user_id = $1 AND revoked_at IS NULL RETURNING id",
    [request.user.sub]
  );
  for (const row of result.rows) {
    for (const socket of liveSocketsBySession.get(row.id) ?? []) {
      if (socket.readyState === 1) socket.close(1008, "sessions_revoked");
    }
  }
  return { revokedCount: result.rowCount ?? 0 };
});

app.get("/v1/me", { preHandler: authenticate }, async (request, reply) => {
  const result = await pool.query<{
    id: string; phone_e164: string; display_name: string; role: Role; status: string; level: number;
    stars_unlimited: boolean; premium_unlimited: boolean;
    badge_verified: boolean; badge_major: boolean; badge_official: boolean; badge_creator: boolean
  }>(
    "SELECT id, phone_e164, display_name, role, status, level, stars_unlimited, premium_unlimited, badge_verified, badge_major, badge_official, badge_creator FROM users WHERE id = $1",
    [request.user.sub]
  );
  const user = result.rows[0];
  if (!user || user.status !== "active") return reply.code(401).send({ error: "unauthorized" });
  return { id: user.id, phone: user.phone_e164, displayName: user.display_name, role: user.role,
    level: user.level, starsUnlimited: user.stars_unlimited, premiumUnlimited: user.premium_unlimited,
    badges: { verified: user.badge_verified, major: user.badge_major, official: user.badge_official, creator: user.badge_creator } };
});

app.post<{ Body: { phone: string; activationCode: string; displayName?: string; expiresInHours?: number } }>(
  "/v1/admin/users",
  {
    preHandler: requireAdmin,
    config: { rateLimit: { max: 20, timeWindow: "1 hour" } },
    schema: {
      body: {
        type: "object", additionalProperties: false, required: ["phone", "activationCode"],
        properties: {
          phone: { type: "string", pattern: phonePattern, maxLength: 16 },
          activationCode: { type: "string", pattern: "^[0-9]{8}$" },
          displayName: { type: "string", maxLength: 60 },
          expiresInHours: { type: "integer", minimum: 1, maximum: 168 },
        }
      }
    }
  },
  async (request, reply) => {
    const { phone, activationCode, displayName = "", expiresInHours = 24 } = request.body;
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const inserted = await client.query<{ id: string }>(
        "INSERT INTO users (phone_e164, display_name, status) VALUES ($1, $2, 'pending_activation') RETURNING id",
        [phone, displayName]
      );
      const userId = inserted.rows[0]!.id;
      await client.query(
        `INSERT INTO activation_codes (user_id, code_hash, expires_at, created_by)
         VALUES ($1, $2, now() + ($3::int * interval '1 hour'), $4)`,
        [userId, hashActivationCode(activationCode, jwtSecret!), expiresInHours, request.user.sub]
      );
      await client.query(
        `INSERT INTO audit_events (actor_id, action, subject_type, subject_id, details)
         VALUES ($1, 'account.provisioned', 'user', $2,
                 jsonb_build_object('phone', $3, 'activationExpiresInHours', $4))`,
        [request.user.sub, userId, phone, expiresInHours]
      );
      await client.query("COMMIT");
      return reply.code(201).send({
        user: { id: userId, phone, displayName, status: "pending_activation" },
        note: "The administrator assigned this one-time ZXERGRAM activation code. Give the phone number and code directly to the account owner."
      });
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      if ((error as { code?: string }).code === "23505") {
        return reply.code(409).send({ error: "phone_already_exists" });
      }
      request.log.error({ err: error }, "Admin account provisioning failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  }
);


type MessageRow = { id: string; conversation_id: string; sender_id: string; body: string; created_at: string; edited_at: string | null; attachments?: Array<{ id: string; filename: string; contentType: string; sizeBytes: string }> };
type LiveSocket = { send: (data: string) => void; close: (code?: number, reason?: string) => void; readyState: number };
const liveSockets = new Map<string, Set<LiveSocket>>();
const liveSocketsBySession = new Map<string, Set<LiveSocket>>();
function publishToUser(userId: string, event: unknown): void {
  const sockets = liveSockets.get(userId);
  if (!sockets) return;
  const payload = JSON.stringify(event);
  for (const socket of sockets) if (socket.readyState === 1) socket.send(payload);
}

await app.register(callRoutes, { pool, authenticate, publishToUser });
async function assertConversationMember(conversationId: string, userId: string): Promise<boolean> {
  const result = await pool.query("SELECT 1 FROM conversation_members WHERE conversation_id = $1 AND user_id = $2", [conversationId, userId]);
  return result.rowCount === 1;
}
app.get<{ Querystring: { q?: string } }>(
  "/v1/users/search",
  {
    preHandler: authenticate,
    config: { rateLimit: { max: 30, timeWindow: "1 minute" } },
    schema: { querystring: { type: "object", additionalProperties: false, properties: {
      q: { type: "string", minLength: 2, maxLength: 40 }
    } } }
  },
  async (request) => {
    const q = request.query.q?.trim() ?? "";
    if (q.length < 2) return { users: [] };
    const result = await pool.query(
      `SELECT id, display_name, username, badge_verified AS verified, badge_major AS major,
              badge_official AS official, badge_creator AS creator
       FROM users
       WHERE status = 'active' AND id <> $1
         AND (display_name ILIKE '%' || $2 || '%' OR username ILIKE '%' || $2 || '%')
       ORDER BY CASE WHEN lower(username) = lower($2) THEN 0 ELSE 1 END, display_name
       LIMIT 20`,
      [request.user.sub, q]
    );
    return { users: result.rows };
  }
);

app.get("/v1/conversations", { preHandler: authenticate }, async (request) => {
  const result = await pool.query(
    `SELECT
       c.id, c.kind, c.title, c.created_at,
       COALESCE(
         jsonb_agg(DISTINCT jsonb_build_object(
           'id', other_user.id,
           'displayName', other_user.display_name,
           'username', other_user.username,
           'verified', other_user.badge_verified, 'major', other_user.badge_major,
           'official', other_user.badge_official, 'creator', other_user.badge_creator
         )) FILTER (WHERE other_user.id IS NOT NULL),
         '[]'::jsonb
       ) AS members,
       (
         SELECT jsonb_build_object(
           'id', latest.id,
           'senderId', latest.sender_id,
           'body', latest.body,
           'createdAt', latest.created_at,
           'editedAt', latest.edited_at
         )
         FROM messages latest
         WHERE latest.conversation_id = c.id AND latest.deleted_at IS NULL
         ORDER BY latest.created_at DESC, latest.id DESC
         LIMIT 1
       ) AS last_message,
       COALESCE(
         (SELECT max(m.created_at) FROM messages m
          WHERE m.conversation_id = c.id AND m.deleted_at IS NULL),
         c.created_at
       ) AS activity_at,
       (
         SELECT count(*)::int
         FROM messages unread
         WHERE unread.conversation_id = c.id
           AND unread.sender_id <> $1
           AND unread.deleted_at IS NULL
           AND NOT EXISTS (
             SELECT 1 FROM message_read_receipts rr
             WHERE rr.message_id = unread.id AND rr.user_id = $1
           )
       ) AS unread_count,
       (c.kind = 'direct' AND EXISTS (
         SELECT 1 FROM conversation_members blocked_member
         JOIN user_blocks block_edge ON
           (block_edge.blocker_id = $1 AND block_edge.blocked_id = blocked_member.user_id)
           OR (block_edge.blocker_id = blocked_member.user_id AND block_edge.blocked_id = $1)
         WHERE blocked_member.conversation_id = c.id AND blocked_member.user_id <> $1
       )) AS is_blocked
     FROM conversations c
     JOIN conversation_members mine
       ON mine.conversation_id = c.id AND mine.user_id = $1
     LEFT JOIN conversation_members others
       ON others.conversation_id = c.id AND others.user_id <> $1
     LEFT JOIN users other_user
       ON other_user.id = others.user_id AND other_user.status = 'active'
     GROUP BY c.id
     ORDER BY activity_at DESC
     LIMIT 100`,
    [request.user.sub]
  );
  return { conversations: result.rows };
});

app.post<{ Body: { kind?: "direct" | "group"; title?: string; memberIds: string[] } }>("/v1/conversations", {
  preHandler: authenticate,
  schema: { body: { type: "object", additionalProperties: false, required: ["memberIds"], properties: {
    kind: { type: "string", enum: ["direct", "group"] }, title: { type: "string", minLength: 1, maxLength: 80 },
    memberIds: { type: "array", minItems: 1, maxItems: 99, items: { type: "string", format: "uuid" } }
  } } }
}, async (request, reply) => {
  const memberIds = [...new Set([request.user.sub, ...request.body.memberIds])];
  const kind = request.body.kind ?? (memberIds.length === 2 ? "direct" : "group");
  if (kind === "direct" && memberIds.length !== 2) return reply.code(400).send({ error: "direct_conversation_requires_two_members" });
  if (kind === "group" && memberIds.length < 2) return reply.code(400).send({ error: "group_requires_multiple_members" });
  const client = await pool.connect();
  try {
    await client.query("BEGIN");
    const active = await client.query("SELECT id FROM users WHERE id = ANY($1::uuid[]) AND status = 'active'", [memberIds]);
    if (active.rowCount !== memberIds.length) { await client.query("ROLLBACK"); return reply.code(400).send({ error: "one_or_more_members_unavailable" }); }
    if (kind === "direct") {
      const blocked = await client.query(
        "SELECT 1 FROM user_blocks WHERE (blocker_id = $1 AND blocked_id = $2) OR (blocker_id = $2 AND blocked_id = $1) LIMIT 1",
        memberIds
      );
      if (blocked.rowCount) { await client.query("ROLLBACK"); return reply.code(403).send({ error: "direct_messages_unavailable" }); }
    }
    if (kind === "direct") {
      const existing = await client.query<{ conversation_id: string }>(
        "SELECT cm1.conversation_id FROM conversation_members cm1 JOIN conversation_members cm2 ON cm2.conversation_id = cm1.conversation_id JOIN conversations c ON c.id = cm1.conversation_id WHERE c.kind = 'direct' AND cm1.user_id = $1 AND cm2.user_id = $2 GROUP BY cm1.conversation_id HAVING count(*) = 2 LIMIT 1", memberIds
      );
      if (existing.rows[0]) { await client.query("COMMIT"); return reply.send({ id: existing.rows[0].conversation_id, existing: true }); }
    }
    const created = await client.query<{ id: string }>("INSERT INTO conversations (kind, title, created_by) VALUES ($1, $2, $3) RETURNING id", [kind, request.body.title ?? null, request.user.sub]);
    const conversationId = created.rows[0]!.id;
    for (const memberId of memberIds) await client.query("INSERT INTO conversation_members (conversation_id, user_id) VALUES ($1, $2)", [conversationId, memberId]);
    await client.query("COMMIT");
    return reply.code(201).send({ id: conversationId, kind, memberIds });
  } catch (error) {
    await client.query("ROLLBACK").catch(() => undefined);
    request.log.error({ err: error }, "Conversation creation failed");
    return reply.code(500).send({ error: "internal_error" });
  } finally { client.release(); }
});
app.get<{ Params: { id: string }; Querystring: { before?: string; beforeId?: string; limit?: string } }>(
  "/v1/conversations/:id/messages",
  {
    preHandler: authenticate,
    schema: {
      params: {
        type: "object", additionalProperties: false, required: ["id"],
        properties: { id: { type: "string", format: "uuid" } }
      },
      querystring: {
        type: "object", additionalProperties: false,
        properties: {
          before: { type: "string", format: "date-time", maxLength: 40 },
          beforeId: { type: "string", format: "uuid" },
          limit: { type: "string", pattern: "^[0-9]{1,3}$" }
        }
      }
    }
  },
  async (request, reply) => {
  if (!await assertConversationMember(request.params.id, request.user.sub)) return reply.code(404).send({ error: "conversation_not_found" });
  const limit = Math.min(Math.max(Number(request.query.limit ?? 30), 1), 100);
  const before = request.query.before;
  const beforeId = request.query.beforeId;
  if (before && Number.isNaN(Date.parse(before))) return reply.code(400).send({ error: "invalid_cursor" });
  if (beforeId && !/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(beforeId)) {
    return reply.code(400).send({ error: "invalid_cursor" });
  }
  if (Boolean(before) !== Boolean(beforeId)) return reply.code(400).send({ error: "invalid_cursor" });
  const result = await pool.query<MessageRow>(
    `SELECT m.id, m.conversation_id, m.sender_id, m.body, m.created_at, m.edited_at,
            (SELECT count(*)::int FROM message_read_receipts rr WHERE rr.message_id = m.id) AS read_by_count,
            m.reply_to_message_id, m.forwarded_from_message_id,
            COALESCE((
              SELECT json_agg(json_build_object(
                'id', ma.id, 'filename', ma.original_name,
                'contentType', ma.content_type, 'sizeBytes', ma.size_bytes
              ) ORDER BY ma.created_at)
              FROM message_attachments att JOIN media_assets ma ON ma.id = att.media_id
              WHERE att.message_id = m.id AND ma.status = 'ready'
            ), '[]'::json) AS attachments
     FROM messages m
     WHERE m.conversation_id = $1 AND m.deleted_at IS NULL
       AND (
         $2::timestamptz IS NULL
         OR (m.created_at, m.id) < ($2::timestamptz, $3::uuid)
       )
     ORDER BY m.created_at DESC, m.id DESC LIMIT $4`,
    [request.params.id, before ?? null, beforeId ?? null, limit]
  );
  return { messages: result.rows.reverse(), hasMore: result.rowCount === limit };
});
app.post<{ Params: { id: string }; Body: { body: string; replyToMessageId?: string } }>("/v1/conversations/:id/messages", {
  preHandler: authenticate, config: { rateLimit: { max: 60, timeWindow: "1 minute" } },
  schema: { body: { type: "object", additionalProperties: false, required: ["body"], properties: { body: { type: "string", minLength: 1, maxLength: 4096 }, replyToMessageId: { type: "string", format: "uuid" } } } }
}, async (request, reply) => {
  const client = await pool.connect();
  try {
    await client.query("BEGIN");
    const membership = await client.query("SELECT 1 FROM conversation_members WHERE conversation_id = $1 AND user_id = $2 FOR SHARE", [request.params.id, request.user.sub]);
    if (!membership.rowCount) { await client.query("ROLLBACK"); return reply.code(404).send({ error: "conversation_not_found" }); }
    const blockedDirect = await client.query(
      `SELECT 1 FROM conversations c
       JOIN conversation_members other_member ON other_member.conversation_id = c.id AND other_member.user_id <> $2
       JOIN user_blocks b ON
         (b.blocker_id = $2 AND b.blocked_id = other_member.user_id)
         OR (b.blocker_id = other_member.user_id AND b.blocked_id = $2)
       WHERE c.id = $1 AND c.kind = 'direct' LIMIT 1`,
      [request.params.id, request.user.sub]
    );
    if (blockedDirect.rowCount) { await client.query("ROLLBACK"); return reply.code(403).send({ error: "direct_messages_unavailable" }); }
    const channelPermission = await client.query<{ role: string }>(
      "SELECT cm.role FROM channel_members cm JOIN channel_details cd ON cd.conversation_id = cm.conversation_id WHERE cm.conversation_id = $1 AND cm.user_id = $2",
      [request.params.id, request.user.sub]
    );
    if (channelPermission.rowCount && !["owner", "moderator"].includes(channelPermission.rows[0]!.role)) {
      await client.query("ROLLBACK");
      return reply.code(403).send({ error: "channel_post_permission_required" });
    }
    if (request.body.replyToMessageId) {
      const parent = await client.query(
        "SELECT 1 FROM messages WHERE id = $1 AND conversation_id = $2 AND deleted_at IS NULL",
        [request.body.replyToMessageId, request.params.id]
      );
      if (!parent.rowCount) { await client.query("ROLLBACK"); return reply.code(404).send({ error: "reply_target_not_found" }); }
    }
    const inserted = await client.query<MessageRow>(
      `INSERT INTO messages (conversation_id, sender_id, body, reply_to_message_id)
       VALUES ($1, $2, $3, $4)
       RETURNING id, conversation_id, sender_id, body, created_at, edited_at, reply_to_message_id`,
      [request.params.id, request.user.sub, request.body.body.trim(), request.body.replyToMessageId ?? null]
    );
    const recipients = await client.query<{ user_id: string }>("SELECT user_id FROM conversation_members WHERE conversation_id = $1 AND user_id <> $2", [request.params.id, request.user.sub]);
    await client.query("COMMIT");
    const message = inserted.rows[0]!;
    for (const recipient of recipients.rows) publishToUser(recipient.user_id, { type: "message.new", message });
    return reply.code(201).send({ message });
  } catch (error) {
    await client.query("ROLLBACK").catch(() => undefined);
    request.log.error({ err: error }, "Message send failed");
    return reply.code(500).send({ error: "internal_error" });
  } finally { client.release(); }
});
app.post<{ Params: { id: string }; Body: { sourceConversationId: string; sourceMessageId: string } }>(
  "/v1/conversations/:id/forward",
  {
    preHandler: authenticate,
    config: { rateLimit: { max: 30, timeWindow: "1 minute" } },
    schema: {
      params: { type: "object", required: ["id"], properties: { id: { type: "string", format: "uuid" } } },
      body: { type: "object", additionalProperties: false, required: ["sourceConversationId", "sourceMessageId"],
        properties: {
          sourceConversationId: { type: "string", format: "uuid" },
          sourceMessageId: { type: "string", format: "uuid" }
        } }
    }
  },
  async (request, reply) => {
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const destination = await client.query(
        "SELECT 1 FROM conversation_members WHERE conversation_id = $1 AND user_id = $2 FOR SHARE",
        [request.params.id, request.user.sub]
      );
      if (!destination.rowCount) {
        await client.query("ROLLBACK");
        return reply.code(404).send({ error: "destination_conversation_not_found" });
      }
      const blockedDirect = await client.query(
        `SELECT 1 FROM conversations c
         JOIN conversation_members other_member ON other_member.conversation_id = c.id AND other_member.user_id <> $2
         JOIN user_blocks b ON (b.blocker_id = $2 AND b.blocked_id = other_member.user_id)
           OR (b.blocker_id = other_member.user_id AND b.blocked_id = $2)
         WHERE c.id = $1 AND c.kind = 'direct' LIMIT 1`,
        [request.params.id, request.user.sub]
      );
      if (blockedDirect.rowCount) { await client.query("ROLLBACK"); return reply.code(403).send({ error: "direct_messages_unavailable" }); }
      const source = await client.query<{ id: string; body: string }>(
        `SELECT m.id, m.body FROM messages m
         JOIN conversation_members cm ON cm.conversation_id = m.conversation_id AND cm.user_id = $3
         WHERE m.id = $1 AND m.conversation_id = $2 AND m.deleted_at IS NULL`,
        [request.body.sourceMessageId, request.body.sourceConversationId, request.user.sub]
      );
      if (!source.rowCount) {
        await client.query("ROLLBACK");
        return reply.code(404).send({ error: "source_message_not_found" });
      }
      const channelPermission = await client.query<{ role: string }>(
        "SELECT cm.role FROM channel_members cm JOIN channel_details cd ON cd.conversation_id = cm.conversation_id WHERE cm.conversation_id = $1 AND cm.user_id = $2",
        [request.params.id, request.user.sub]
      );
      if (channelPermission.rowCount && !["owner", "moderator"].includes(channelPermission.rows[0]!.role)) {
        await client.query("ROLLBACK");
        return reply.code(403).send({ error: "channel_post_permission_required" });
      }
      const inserted = await client.query<MessageRow>(
        `INSERT INTO messages (conversation_id, sender_id, body, forwarded_from_message_id)
         VALUES ($1, $2, $3, $4)
         RETURNING id, conversation_id, sender_id, body, created_at, edited_at, forwarded_from_message_id`,
        [request.params.id, request.user.sub, source.rows[0]!.body, source.rows[0]!.id]
      );
      const recipients = await client.query<{ user_id: string }>(
        "SELECT user_id FROM conversation_members WHERE conversation_id = $1 AND user_id <> $2",
        [request.params.id, request.user.sub]
      );
      await client.query("COMMIT");
      const message = inserted.rows[0]!;
      for (const recipient of recipients.rows) publishToUser(recipient.user_id, { type: "message.new", message });
      return reply.code(201).send({ message });
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Message forward failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  }
);

app.post<{ Params: { id: string }; Body: { stickerId: string } }>(
  "/v1/conversations/:id/stickers",
  {
    preHandler: authenticate,
    config: { rateLimit: { max: 30, timeWindow: "1 minute" } },
    schema: {
      params: {
        type: "object", additionalProperties: false, required: ["id"],
        properties: { id: { type: "string", format: "uuid" } }
      },
      body: {
        type: "object", additionalProperties: false, required: ["stickerId"],
        properties: { stickerId: { type: "string", format: "uuid" } }
      }
    }
  },
  async (request, reply) => {
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const membership = await client.query(
        "SELECT 1 FROM conversation_members WHERE conversation_id = $1 AND user_id = $2 FOR SHARE",
        [request.params.id, request.user.sub]
      );
      if (!membership.rowCount) {
        await client.query("ROLLBACK");
        return reply.code(404).send({ error: "conversation_not_found" });
      }
      const blockedDirect = await client.query(
        `SELECT 1 FROM conversations c
         JOIN conversation_members other_member ON other_member.conversation_id = c.id AND other_member.user_id <> $2
         JOIN user_blocks b ON (b.blocker_id = $2 AND b.blocked_id = other_member.user_id)
           OR (b.blocker_id = other_member.user_id AND b.blocked_id = $2)
         WHERE c.id = $1 AND c.kind = 'direct' LIMIT 1`,
        [request.params.id, request.user.sub]
      );
      if (blockedDirect.rowCount) { await client.query("ROLLBACK"); return reply.code(403).send({ error: "direct_messages_unavailable" }); }
      const sticker = await client.query<{ id: string; title: string; short_name: string }>(
        `SELECT s.id, p.title, p.short_name
         FROM stickers s
         JOIN sticker_packs p ON p.id = s.pack_id
         WHERE s.id = $1 AND s.status = 'ready'
           AND (
             p.owner_user_id = $2
             OR (p.is_published = true AND p.visibility = 'public')
             OR EXISTS (
               SELECT 1 FROM sticker_pack_installs i
               WHERE i.pack_id = p.id AND i.user_id = $2
             )
           )`,
        [request.body.stickerId, request.user.sub]
      );
      if (!sticker.rowCount) {
        await client.query("ROLLBACK");
        return reply.code(404).send({ error: "sticker_not_available" });
      }
      const channelPermission = await client.query<{ role: string }>(
        "SELECT cm.role FROM channel_members cm JOIN channel_details cd ON cd.conversation_id = cm.conversation_id WHERE cm.conversation_id = $1 AND cm.user_id = $2",
        [request.params.id, request.user.sub]
      );
      if (channelPermission.rowCount && !["owner", "moderator"].includes(channelPermission.rows[0]!.role)) {
        await client.query("ROLLBACK");
        return reply.code(403).send({ error: "channel_post_permission_required" });
      }
      const body = `[[ZXERGRAM_STICKER:${sticker.rows[0]!.id}]]`;
      const inserted = await client.query<MessageRow>(
        `INSERT INTO messages (conversation_id, sender_id, body)
         VALUES ($1, $2, $3)
         RETURNING id, conversation_id, sender_id, body, created_at, edited_at`,
        [request.params.id, request.user.sub, body]
      );
      const recipients = await client.query<{ user_id: string }>(
        "SELECT user_id FROM conversation_members WHERE conversation_id = $1 AND user_id <> $2",
        [request.params.id, request.user.sub]
      );
      await client.query("COMMIT");
      const message = inserted.rows[0]!;
      for (const recipient of recipients.rows) {
        publishToUser(recipient.user_id, { type: "message.new", message });
      }
      return reply.code(201).send({
        message,
        sticker: { id: sticker.rows[0]!.id, title: sticker.rows[0]!.title, shortName: sticker.rows[0]!.short_name }
      });
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Sticker message send failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally {
      client.release();
    }
  }
);

app.patch<{ Params: { id: string; messageId: string }; Body: { body: string } }>(
  "/v1/conversations/:id/messages/:messageId",
  {
    preHandler: authenticate,
    config: { rateLimit: { max: 30, timeWindow: "1 minute" } },
    schema: {
      params: {
        type: "object", additionalProperties: false, required: ["id", "messageId"],
        properties: { id: { type: "string", format: "uuid" }, messageId: { type: "string", format: "uuid" } }
      },
      body: {
        type: "object", additionalProperties: false, required: ["body"],
        properties: { body: { type: "string", minLength: 1, maxLength: 4096 } }
      }
    }
  },
  async (request, reply) => {
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const membership = await client.query(
        "SELECT 1 FROM conversation_members WHERE conversation_id = $1 AND user_id = $2 FOR SHARE",
        [request.params.id, request.user.sub]
      );
      if (!membership.rowCount) {
        await client.query("ROLLBACK");
        return reply.code(404).send({ error: "message_not_found" });
      }
      const blockedDirect = await client.query(
        `SELECT 1 FROM conversations c
         JOIN conversation_members peer ON peer.conversation_id = c.id AND peer.user_id <> $2
         JOIN user_blocks b ON (b.blocker_id = $2 AND b.blocked_id = peer.user_id)
           OR (b.blocker_id = peer.user_id AND b.blocked_id = $2)
         WHERE c.id = $1 AND c.kind = 'direct' LIMIT 1`,
        [request.params.id, request.user.sub]
      );
      if (blockedDirect.rowCount) {
        await client.query("ROLLBACK");
        return reply.code(403).send({ error: "direct_messages_unavailable" });
      }
      const updated = await client.query<MessageRow>(
        `UPDATE messages
         SET body = $3, edited_at = now()
         WHERE id = $1 AND conversation_id = $2 AND sender_id = $4 AND deleted_at IS NULL
         RETURNING id, conversation_id, sender_id, body, created_at, edited_at`,
        [request.params.messageId, request.params.id, request.body.body.trim(), request.user.sub]
      );
      const message = updated.rows[0];
      if (!message) {
        await client.query("ROLLBACK");
        return reply.code(404).send({ error: "message_not_found" });
      }
      const recipients = await client.query<{ user_id: string }>(
        "SELECT user_id FROM conversation_members WHERE conversation_id = $1 AND user_id <> $2",
        [request.params.id, request.user.sub]
      );
      await client.query("COMMIT");
      for (const recipient of recipients.rows) {
        publishToUser(recipient.user_id, { type: "message.updated", message });
      }
      return { message };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Message edit failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  }
);

app.delete<{ Params: { id: string; messageId: string } }>(
  "/v1/conversations/:id/messages/:messageId",
  {
    preHandler: authenticate,
    config: { rateLimit: { max: 30, timeWindow: "1 minute" } },
    schema: {
      params: {
        type: "object", additionalProperties: false, required: ["id", "messageId"],
        properties: { id: { type: "string", format: "uuid" }, messageId: { type: "string", format: "uuid" } }
      }
    }
  },
  async (request, reply) => {
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const membership = await client.query(
        "SELECT 1 FROM conversation_members WHERE conversation_id = $1 AND user_id = $2 FOR SHARE",
        [request.params.id, request.user.sub]
      );
      if (!membership.rowCount) {
        await client.query("ROLLBACK");
        return reply.code(404).send({ error: "message_not_found" });
      }
      const deleted = await client.query<{ id: string }>(
        `UPDATE messages SET deleted_at = now()
         WHERE id = $1 AND conversation_id = $2 AND sender_id = $3 AND deleted_at IS NULL
         RETURNING id`,
        [request.params.messageId, request.params.id, request.user.sub]
      );
      if (!deleted.rowCount) {
        await client.query("ROLLBACK");
        return reply.code(404).send({ error: "message_not_found" });
      }
      const recipients = await client.query<{ user_id: string }>(
        "SELECT user_id FROM conversation_members WHERE conversation_id = $1 AND user_id <> $2",
        [request.params.id, request.user.sub]
      );
      await client.query("COMMIT");
      const event = { type: "message.deleted", conversationId: request.params.id, messageId: request.params.messageId };
      for (const recipient of recipients.rows) publishToUser(recipient.user_id, event);
      return { messageId: request.params.messageId, deleted: true };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Message delete failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  }
);


app.post<{ Params: { id: string } }>("/v1/conversations/:id/read", { preHandler: authenticate }, async (request, reply) => {
  if (!await assertConversationMember(request.params.id, request.user.sub)) return reply.code(404).send({ error: "conversation_not_found" });
  const result = await pool.query<{ sender_id: string; count: string }>(
    `WITH unread AS (
       SELECT id, sender_id FROM messages
       WHERE conversation_id = $1 AND sender_id <> $2 AND deleted_at IS NULL
     ), receipts AS (
       INSERT INTO message_read_receipts(message_id, user_id, read_at)
       SELECT id, $2, now() FROM unread
       ON CONFLICT(message_id, user_id) DO UPDATE SET read_at = EXCLUDED.read_at
       RETURNING message_id
     )
     SELECT u.sender_id, count(*)::text AS count
     FROM unread u JOIN receipts r ON r.message_id = u.id
     GROUP BY u.sender_id`,
    [request.params.id, request.user.sub]
  );
  for (const row of result.rows) publishToUser(row.sender_id, {
    type: "conversation.read", conversationId: request.params.id, readerId: request.user.sub
  });
  return { markedRead: result.rows.reduce((n, row) => n + Number(row.count), 0) };
});


const allowedMessageReactions = ["👍", "❤️", "😂", "😮", "😢", "🔥", "👏", "🎉"] as const;

app.get<{ Params: { messageId: string } }>(
  "/v1/messages/:messageId/reactions",
  {
    preHandler: authenticate,
    schema: {
      params: {
        type: "object", additionalProperties: false, required: ["messageId"],
        properties: { messageId: { type: "string", format: "uuid" } }
      }
    }
  },
  async (request, reply) => {
    const member = await pool.query(
      `SELECT 1
       FROM messages m
       JOIN conversation_members cm ON cm.conversation_id = m.conversation_id
       WHERE m.id = $1 AND m.deleted_at IS NULL AND cm.user_id = $2`,
      [request.params.messageId, request.user.sub]
    );
    if (!member.rowCount) return reply.code(404).send({ error: "message_not_found" });
    const result = await pool.query(
      `SELECT r.emoji, count(*)::int AS count,
              bool_or(r.user_id = $2) AS "reactedByMe"
       FROM message_reactions r
       WHERE r.message_id = $1
       GROUP BY r.emoji
       ORDER BY count DESC, r.emoji ASC`,
      [request.params.messageId, request.user.sub]
    );
    return { reactions: result.rows };
  }
);

app.put<{ Params: { messageId: string }; Body: { emoji: string } }>(
  "/v1/messages/:messageId/reactions",
  {
    preHandler: authenticate,
    config: { rateLimit: { max: 60, timeWindow: "1 minute" } },
    schema: {
      params: {
        type: "object", additionalProperties: false, required: ["messageId"],
        properties: { messageId: { type: "string", format: "uuid" } }
      },
      body: {
        type: "object", additionalProperties: false, required: ["emoji"],
        properties: { emoji: { type: "string", enum: [...allowedMessageReactions] } }
      }
    }
  },
  async (request, reply) => {
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const message = await client.query<{ conversation_id: string }>(
        `SELECT m.conversation_id
         FROM messages m
         JOIN conversation_members cm ON cm.conversation_id = m.conversation_id
         WHERE m.id = $1 AND m.deleted_at IS NULL AND cm.user_id = $2
         FOR SHARE OF m`,
        [request.params.messageId, request.user.sub]
      );
      if (!message.rowCount) {
        await client.query("ROLLBACK");
        return reply.code(404).send({ error: "message_not_found" });
      }
      const blockedDirect = await client.query(
        `SELECT 1 FROM conversations c
         JOIN conversation_members peer ON peer.conversation_id = c.id AND peer.user_id <> $2
         JOIN user_blocks b ON (b.blocker_id = $2 AND b.blocked_id = peer.user_id)
           OR (b.blocker_id = peer.user_id AND b.blocked_id = $2)
         WHERE c.id = $1 AND c.kind = 'direct' LIMIT 1`,
        [message.rows[0]!.conversation_id, request.user.sub]
      );
      if (blockedDirect.rowCount) {
        await client.query("ROLLBACK");
        return reply.code(403).send({ error: "direct_messages_unavailable" });
      }
      await client.query(
        `INSERT INTO message_reactions(message_id, user_id, emoji)
         VALUES ($1, $2, $3) ON CONFLICT DO NOTHING`,
        [request.params.messageId, request.user.sub, request.body.emoji]
      );
      const recipients = await client.query<{ user_id: string }>(
        "SELECT user_id FROM conversation_members WHERE conversation_id = $1",
        [message.rows[0]!.conversation_id]
      );
      await client.query("COMMIT");
      const event = {
        type: "message.reaction",
        conversationId: message.rows[0]!.conversation_id,
        messageId: request.params.messageId,
        emoji: request.body.emoji,
        userId: request.user.sub,
        added: true
      };
      for (const recipient of recipients.rows) publishToUser(recipient.user_id, event);
      return { added: true };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Message reaction add failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally {
      client.release();
    }
  }
);

app.delete<{ Params: { messageId: string }; Querystring: { emoji: string } }>(
  "/v1/messages/:messageId/reactions",
  {
    preHandler: authenticate,
    config: { rateLimit: { max: 60, timeWindow: "1 minute" } },
    schema: {
      params: {
        type: "object", additionalProperties: false, required: ["messageId"],
        properties: { messageId: { type: "string", format: "uuid" } }
      },
      querystring: {
        type: "object", additionalProperties: false, required: ["emoji"],
        properties: { emoji: { type: "string", enum: [...allowedMessageReactions] } }
      }
    }
  },
  async (request, reply) => {
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const message = await client.query<{ conversation_id: string }>(
        `SELECT m.conversation_id
         FROM messages m
         JOIN conversation_members cm ON cm.conversation_id = m.conversation_id
         WHERE m.id = $1 AND m.deleted_at IS NULL AND cm.user_id = $2
         FOR SHARE OF m`,
        [request.params.messageId, request.user.sub]
      );
      if (!message.rowCount) {
        await client.query("ROLLBACK");
        return reply.code(404).send({ error: "message_not_found" });
      }
      const removed = await client.query(
        "DELETE FROM message_reactions WHERE message_id = $1 AND user_id = $2 AND emoji = $3",
        [request.params.messageId, request.user.sub, request.query.emoji]
      );
      const recipients = await client.query<{ user_id: string }>(
        "SELECT user_id FROM conversation_members WHERE conversation_id = $1",
        [message.rows[0]!.conversation_id]
      );
      await client.query("COMMIT");
      if (removed.rowCount) {
        const event = {
          type: "message.reaction",
          conversationId: message.rows[0]!.conversation_id,
          messageId: request.params.messageId,
          emoji: request.query.emoji,
          userId: request.user.sub,
          added: false
        };
        for (const recipient of recipients.rows) publishToUser(recipient.user_id, event);
      }
      return { removed: Boolean(removed.rowCount) };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Message reaction removal failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally {
      client.release();
    }
  }
);

app.get<{ Params: { id: string } }>("/v1/conversations/:id/pin", { preHandler: authenticate }, async (request, reply) => {
  if (!await assertConversationMember(request.params.id, request.user.sub)) return reply.code(404).send({ error: "conversation_not_found" });
  const result = await pool.query(
    `SELECT p.message_id AS "messageId", p.pinned_at AS "pinnedAt",
            m.sender_id AS "senderId", m.body
     FROM conversation_pins p JOIN messages m ON m.id = p.message_id
     WHERE p.conversation_id = $1 AND m.deleted_at IS NULL`,
    [request.params.id]
  );
  return { pin: result.rows[0] ?? null };
});

app.put<{ Params: { id: string; messageId: string } }>("/v1/conversations/:id/pin/:messageId", { preHandler: authenticate }, async (request, reply) => {
  const client = await pool.connect();
  try {
    await client.query("BEGIN");
    const member = await client.query("SELECT 1 FROM conversation_members WHERE conversation_id = $1 AND user_id = $2 FOR SHARE", [request.params.id, request.user.sub]);
    if (!member.rowCount) { await client.query("ROLLBACK"); return reply.code(404).send({ error: "conversation_not_found" }); }
    const message = await client.query("SELECT 1 FROM messages WHERE id = $1 AND conversation_id = $2 AND deleted_at IS NULL", [request.params.messageId, request.params.id]);
    if (!message.rowCount) { await client.query("ROLLBACK"); return reply.code(404).send({ error: "message_not_found" }); }
    await client.query(
      `INSERT INTO conversation_pins(conversation_id, message_id, pinned_by)
       VALUES ($1, $2, $3)
       ON CONFLICT(conversation_id) DO UPDATE SET message_id = EXCLUDED.message_id, pinned_by = EXCLUDED.pinned_by, pinned_at = now()`,
      [request.params.id, request.params.messageId, request.user.sub]
    );
    await client.query("COMMIT");
    const recipients = await pool.query<{ user_id: string }>("SELECT user_id FROM conversation_members WHERE conversation_id = $1", [request.params.id]);
    for (const row of recipients.rows) publishToUser(row.user_id, { type: "message.pinned", conversationId: request.params.id, messageId: request.params.messageId });
    return { pinned: true };
  } catch (error) {
    await client.query("ROLLBACK").catch(() => undefined);
    request.log.error({ err: error }, "Pin message failed");
    return reply.code(500).send({ error: "internal_error" });
  } finally { client.release(); }
});

app.delete<{ Params: { id: string } }>("/v1/conversations/:id/pin", { preHandler: authenticate }, async (request, reply) => {
  if (!await assertConversationMember(request.params.id, request.user.sub)) return reply.code(404).send({ error: "conversation_not_found" });
  await pool.query("DELETE FROM conversation_pins WHERE conversation_id = $1", [request.params.id]);
  const recipients = await pool.query<{ user_id: string }>("SELECT user_id FROM conversation_members WHERE conversation_id = $1", [request.params.id]);
  for (const row of recipients.rows) publishToUser(row.user_id, { type: "message.unpinned", conversationId: request.params.id });
  return { unpinned: true };
});

app.post("/v1/presence/heartbeat", { preHandler: authenticate }, async (request) => {
  await pool.query(
    `INSERT INTO user_presence(user_id, last_seen_at, is_online, updated_at)
     VALUES ($1, now(), true, now())
     ON CONFLICT(user_id) DO UPDATE SET last_seen_at = now(), is_online = true, updated_at = now()`,
    [request.user.sub]
  );
  return { online: true };
});

app.get<{ Params: { userId: string } }>("/v1/users/:userId/presence", { preHandler: authenticate }, async (request, reply) => {
  const shared = await pool.query(
    `SELECT 1 FROM conversation_members mine
     JOIN conversation_members theirs ON theirs.conversation_id = mine.conversation_id
     WHERE mine.user_id = $1 AND theirs.user_id = $2 LIMIT 1`,
    [request.user.sub, request.params.userId]
  );
  if (!shared.rowCount) return reply.code(404).send({ error: "user_not_found" });
  const result = await pool.query(
    "SELECT is_online AS online, last_seen_at AS \"lastSeenAt\" FROM user_presence WHERE user_id = $1",
    [request.params.userId]
  );
  return { presence: result.rows[0] ?? { online: false, lastSeenAt: null } };
});

app.get("/v1/realtime", { preHandler: authenticate, websocket: true }, (socket, request) => {
  const userId = request.user.sub;
  const sessionId = request.user.sid;
  const sockets = liveSockets.get(userId) ?? new Set<LiveSocket>();
  const sessionSockets = liveSocketsBySession.get(sessionId) ?? new Set<LiveSocket>();
  sockets.add(socket); liveSockets.set(userId, sockets);
  sessionSockets.add(socket); liveSocketsBySession.set(sessionId, sessionSockets);
  socket.send(JSON.stringify({ type: "connection.ready" }));
  void pool.query(
    `INSERT INTO user_presence(user_id, last_seen_at, is_online, updated_at)
     VALUES ($1, now(), true, now())
     ON CONFLICT(user_id) DO UPDATE SET is_online = true, last_seen_at = now(), updated_at = now()`,
    [userId]
  );
  socket.on("message", (raw: unknown) => {
    try {
      const rawText = Buffer.isBuffer(raw) ? raw.toString("utf8") : String(raw);
      const event = JSON.parse(rawText) as { type?: string; conversationId?: string };
      if (!["typing.start", "typing.stop"].includes(event.type ?? "") || !event.conversationId) return;
      void (async () => {
        if (!await assertConversationMember(event.conversationId!, userId)) return;
        const blockedDirect = await pool.query(
          `SELECT 1 FROM conversations c
           JOIN conversation_members peer ON peer.conversation_id = c.id AND peer.user_id <> $2
           JOIN user_blocks b ON (b.blocker_id = $2 AND b.blocked_id = peer.user_id)
             OR (b.blocker_id = peer.user_id AND b.blocked_id = $2)
           WHERE c.id = $1 AND c.kind = 'direct' LIMIT 1`,
          [event.conversationId, userId]
        );
        if (blockedDirect.rowCount) return;
        const recipients = await pool.query<{ user_id: string }>(
          "SELECT user_id FROM conversation_members WHERE conversation_id = $1 AND user_id <> $2",
          [event.conversationId, userId]
        );
        for (const recipient of recipients.rows) publishToUser(recipient.user_id, {
          type: event.type, conversationId: event.conversationId, userId
        });
      })().catch(error => request.log.warn({ err: error }, "Typing event rejected"));
    } catch { /* Ignore malformed realtime client events. */ }
  });
  const cleanup = () => {
    sockets.delete(socket);
    sessionSockets.delete(socket);
    if (sessionSockets.size === 0) liveSocketsBySession.delete(sessionId);
    if (sockets.size === 0) {
      liveSockets.delete(userId);
      void pool.query(
        "UPDATE user_presence SET is_online = false, last_seen_at = now(), updated_at = now() WHERE user_id = $1",
        [userId]
      );
    }
  };
  socket.on("close", cleanup); socket.on("error", cleanup);
});


app.get("/v1/marketplace/assets", { preHandler: authenticate }, async () => {
  const result = await pool.query("SELECT id, asset_type, asset_code, title, description, price_minor, currency, status FROM marketplace_assets WHERE status = 'available' ORDER BY asset_type, price_minor LIMIT 200");
  return { assets: result.rows };
});
app.post<{ Body: { assetId: string; paymentReference?: string } }>("/v1/marketplace/orders", {
  preHandler: authenticate, config: { rateLimit: { max: 5, timeWindow: "1 hour" } },
  schema: { body: { type: "object", additionalProperties: false, required: ["assetId"], properties: {
    assetId: { type: "string", format: "uuid" }, paymentReference: { type: "string", maxLength: 120 }
  } } }
}, async (request, reply) => {
  const client = await pool.connect();
  try {
    await client.query("BEGIN");
    const result = await client.query<{ id: string; price_minor: string; currency: string; status: string }>(
      "SELECT id, price_minor, currency, status FROM marketplace_assets WHERE id = $1 FOR UPDATE", [request.body.assetId]
    );
    const asset = result.rows[0];
    if (!asset || asset.status !== "available") {
      await client.query("ROLLBACK");
      return reply.code(409).send({ error: "asset_unavailable" });
    }
    const order = await client.query<{ id: string }>(
      "INSERT INTO marketplace_orders (buyer_id, asset_id, amount_minor, currency, payment_reference) VALUES ($1, $2, $3, $4, $5) RETURNING id",
      [request.user.sub, asset.id, asset.price_minor, asset.currency, request.body.paymentReference ?? null]
    );
    await client.query("UPDATE marketplace_assets SET status = 'reserved', updated_at = now() WHERE id = $1", [asset.id]);
    await client.query(
      "INSERT INTO audit_events (actor_id, action, subject_type, subject_id, details) VALUES ($1, 'marketplace.order_created', 'marketplace_order', $2, jsonb_build_object('assetId', $3))",
      [request.user.sub, order.rows[0]!.id, asset.id]
    );
    await client.query("COMMIT");
    return reply.code(201).send({ orderId: order.rows[0]!.id, status: "pending_review", amountMinor: asset.price_minor, currency: asset.currency });
  } catch (error) {
    await client.query("ROLLBACK").catch(() => undefined);
    request.log.error({ err: error }, "Marketplace order creation failed");
    return reply.code(500).send({ error: "internal_error" });
  } finally { client.release(); }
});
app.post<{ Body: { assetType: "username" | "vanity_number" | "gift"; assetCode: string; title: string; description?: string; priceMinor: number; currency?: string; giftId?: string } }>("/v1/admin/marketplace/assets", {
  preHandler: requireAdmin,
  schema: { body: { type: "object", additionalProperties: false, required: ["assetType", "assetCode", "title", "priceMinor"], properties: {
    assetType: { type: "string", enum: ["username", "vanity_number", "gift"] },
    assetCode: { type: "string", minLength: 3, maxLength: 32, pattern: "^[A-Za-z0-9_]+$" },
    title: { type: "string", minLength: 1, maxLength: 80 }, description: { type: "string", maxLength: 500 },
    priceMinor: { type: "integer", minimum: 0, maximum: 100000000 },
    currency: { type: "string", minLength: 3, maxLength: 3 }, giftId: { type: "string", format: "uuid" }
  } } }
}, async (request, reply) => {
  const { assetType, assetCode, title, description = "", priceMinor, currency = "EUR", giftId } = request.body;
  if (assetType === "username" && (assetCode.length < 4 || assetCode.length > 32)) return reply.code(400).send({ error: "username_must_be_4_to_32_characters" });
  if (assetType === "vanity_number" && !/^[0-9]{3,16}$/.test(assetCode)) return reply.code(400).send({ error: "invalid_vanity_number" });
  if (assetType === "gift" && !giftId) return reply.code(400).send({ error: "gift_id_required" });
  try {
    const result = await pool.query<{ id: string }>(
      "INSERT INTO marketplace_assets (asset_type, asset_code, title, description, price_minor, currency, status, gift_id, created_by) VALUES ($1, $2, $3, $4, $5, $6, 'available', $7, $8) RETURNING id",
      [assetType, assetCode, title, description, priceMinor, currency.toUpperCase(), giftId ?? null, request.user.sub]
    );
    await pool.query(
      "INSERT INTO audit_events (actor_id, action, subject_type, subject_id, details) VALUES ($1, 'marketplace.asset_created', 'marketplace_asset', $2, jsonb_build_object('assetType', $3, 'assetCode', $4))",
      [request.user.sub, result.rows[0]!.id, assetType, assetCode]
    );
    return reply.code(201).send({ id: result.rows[0]!.id, status: "available" });
  } catch (error) {
    if ((error as { code?: string }).code === "23505") return reply.code(409).send({ error: "asset_code_already_exists" });
    request.log.error({ err: error }, "Marketplace asset creation failed");
    return reply.code(500).send({ error: "internal_error" });
  }
});
app.get("/v1/admin/marketplace/orders", { preHandler: requireAdmin }, async () => {
  const result = await pool.query("SELECT o.id, o.buyer_id, u.phone_e164, a.asset_type, a.asset_code, a.title, o.amount_minor, o.currency, o.status, o.payment_reference, o.created_at FROM marketplace_orders o JOIN users u ON u.id = o.buyer_id JOIN marketplace_assets a ON a.id = o.asset_id ORDER BY o.created_at DESC LIMIT 200");
  return { orders: result.rows };
});
app.post<{ Params: { id: string }; Body: { decision: "approve" | "reject" } }>("/v1/admin/marketplace/orders/:id/review", {
  preHandler: requireAdmin,
  schema: { body: { type: "object", additionalProperties: false, required: ["decision"], properties: { decision: { type: "string", enum: ["approve", "reject"] } } } }
}, async (request, reply) => {
  const client = await pool.connect();
  try {
    await client.query("BEGIN");
    const selected = await client.query<{ id: string; buyer_id: string; asset_id: string; status: string }>("SELECT id, buyer_id, asset_id, status FROM marketplace_orders WHERE id = $1 FOR UPDATE", [request.params.id]);
    const order = selected.rows[0];
    if (!order || order.status !== "pending_review") { await client.query("ROLLBACK"); return reply.code(409).send({ error: "order_not_pending_review" }); }
    const found = await client.query<{ id: string; asset_type: string; asset_code: string; gift_id: string | null; status: string }>("SELECT id, asset_type, asset_code, gift_id, status FROM marketplace_assets WHERE id = $1 FOR UPDATE", [order.asset_id]);
    const asset = found.rows[0];
    if (!asset || asset.status !== "reserved") { await client.query("ROLLBACK"); return reply.code(409).send({ error: "asset_reservation_invalid" }); }
    if (request.body.decision === "approve") {
      if (asset.asset_type === "username") {
        await client.query("UPDATE users SET username = $2, updated_at = now() WHERE id = $1", [order.buyer_id, asset.asset_code]);
      } else if (asset.asset_type === "vanity_number") {
        await client.query("UPDATE users SET vanity_number = $2, updated_at = now() WHERE id = $1", [order.buyer_id, asset.asset_code]);
      } else if (asset.asset_type === "gift" && asset.gift_id) {
        const grant = await client.query(
          "INSERT INTO gift_ownership (gift_id, owner_id, expires_at) SELECT id, $2, CASE WHEN duration_days IS NULL THEN NULL ELSE now() + duration_days * interval '1 day' END FROM gifts WHERE id = $1 RETURNING id",
          [asset.gift_id, order.buyer_id]
        );
        if (!grant.rowCount) throw new Error("Gift catalogue item not found");
      } else {
        await client.query("ROLLBACK");
        return reply.code(409).send({ error: "gift_asset_not_configured" });
      }
      await client.query("UPDATE marketplace_assets SET status = 'sold', current_owner_id = $2, updated_at = now() WHERE id = $1", [asset.id, order.buyer_id]);
      await client.query("UPDATE marketplace_orders SET status = 'approved', reviewed_by = $2, reviewed_at = now() WHERE id = $1", [order.id, request.user.sub]);
      await client.query("INSERT INTO marketplace_ownership_events (asset_id, owner_id, order_id, action, actor_id) VALUES ($1, $2, $3, 'assigned', $4)", [asset.id, order.buyer_id, order.id, request.user.sub]);
    } else {
      await client.query("UPDATE marketplace_assets SET status = 'available', updated_at = now() WHERE id = $1", [asset.id]);
      await client.query("UPDATE marketplace_orders SET status = 'rejected', reviewed_by = $2, reviewed_at = now() WHERE id = $1", [order.id, request.user.sub]);
    }
    const action = request.body.decision === "approve" ? "marketplace.order_approved" : "marketplace.order_rejected";
    await client.query("INSERT INTO audit_events (actor_id, action, subject_type, subject_id, details) VALUES ($1, $2, 'marketplace_order', $3, jsonb_build_object('assetId', $4))", [request.user.sub, action, order.id, asset.id]);
    await client.query("COMMIT");
    return { orderId: order.id, status: request.body.decision === "approve" ? "approved" : "rejected" };
  } catch (error) {
    await client.query("ROLLBACK").catch(() => undefined);
    if ((error as { code?: string }).code === "23505") return reply.code(409).send({ error: "asset_already_owned_or_username_taken" });
    request.log.error({ err: error }, "Marketplace order review failed");
    return reply.code(500).send({ error: "internal_error" });
  } finally { client.release(); }
});
app.get("/v1/premium/plans", { preHandler: authenticate }, async () => {
  const result = await pool.query("SELECT id, code, title, description, price_minor, currency, duration_days, features FROM premium_plans WHERE is_active = true ORDER BY price_minor");
  return { plans: result.rows };
});
app.get("/v1/me/gifts", { preHandler: authenticate }, async (request) => {
  const result = await pool.query(
    `SELECT go.id, g.code, g.title, go.expires_at
     FROM gift_ownership go
     JOIN gifts g ON g.id = go.gift_id
     WHERE go.owner_id = $1 AND (go.expires_at IS NULL OR go.expires_at > now())
     ORDER BY go.expires_at NULLS FIRST, g.title
     LIMIT 100`,
    [request.user.sub]
  );
  return { gifts: result.rows };
});

app.get("/v1/me/premium", { preHandler: authenticate }, async (request) => {
  const privileges = await pool.query<{ premium_unlimited: boolean }>(
    "SELECT premium_unlimited FROM users WHERE id = $1", [request.user.sub]
  );
  if (privileges.rows[0]?.premium_unlimited) return { unlimited: true, subscription: { code: "owner_admin", title: "دسترسی نامحدود", status: "active", ends_at: null } };
  const result = await pool.query("SELECT s.id, p.code, p.title, s.starts_at, s.ends_at, s.status FROM premium_subscriptions s JOIN premium_plans p ON p.id = s.plan_id WHERE s.user_id = $1 AND s.status = 'active' AND s.ends_at > now() ORDER BY s.ends_at DESC LIMIT 1", [request.user.sub]);
  return { unlimited: false, subscription: result.rows[0] ?? null };
});
app.post<{ Body: { code: string; title: string; description?: string; priceMinor: number; currency?: string; durationDays: number; features?: string[] } }>("/v1/admin/premium/plans", {
  preHandler: requireAdmin,
  schema: { body: { type: "object", additionalProperties: false, required: ["code", "title", "priceMinor", "durationDays"], properties: {
    code: { type: "string", pattern: "^[a-z0-9_-]{2,32}$" }, title: { type: "string", minLength: 1, maxLength: 80 },
    description: { type: "string", maxLength: 500 }, priceMinor: { type: "integer", minimum: 0, maximum: 100000000 },
    currency: { type: "string", minLength: 3, maxLength: 3 }, durationDays: { type: "integer", minimum: 1, maximum: 3650 },
    features: { type: "array", maxItems: 30, items: { type: "string", maxLength: 80 } }
  } } }
}, async (request, reply) => {
  try {
    const result = await pool.query<{ id: string }>(
      "INSERT INTO premium_plans (code, title, description, price_minor, currency, duration_days, features) VALUES ($1, $2, $3, $4, $5, $6, $7::jsonb) RETURNING id",
      [request.body.code, request.body.title, request.body.description ?? "", request.body.priceMinor, (request.body.currency ?? "EUR").toUpperCase(), request.body.durationDays, JSON.stringify(request.body.features ?? [])]
    );
    await pool.query("INSERT INTO audit_events (actor_id, action, subject_type, subject_id) VALUES ($1, 'premium.plan_created', 'premium_plan', $2)", [request.user.sub, result.rows[0]!.id]);
    return reply.code(201).send({ id: result.rows[0]!.id });
  } catch (error) {
    if ((error as { code?: string }).code === "23505") return reply.code(409).send({ error: "plan_code_exists" });
    request.log.error({ err: error }, "Premium plan creation failed");
    return reply.code(500).send({ error: "internal_error" });
  }
});
app.post<{ Params: { id: string }; Body: { planId: string } }>("/v1/admin/users/:id/premium", {
  preHandler: requireAdmin,
  schema: { body: { type: "object", additionalProperties: false, required: ["planId"], properties: { planId: { type: "string", format: "uuid" } } } }
}, async (request, reply) => {
  const client = await pool.connect();
  try {
    await client.query("BEGIN");
    await client.query("UPDATE premium_subscriptions SET status = 'expired' WHERE user_id = $1 AND status = 'active' AND ends_at <= now()", [request.params.id]);
    const existing = await client.query("SELECT 1 FROM premium_subscriptions WHERE user_id = $1 AND status = 'active' AND ends_at > now() FOR UPDATE", [request.params.id]);
    if (existing.rowCount) { await client.query("ROLLBACK"); return reply.code(409).send({ error: "user_already_has_active_premium" }); }
    const inserted = await client.query<{ id: string }>(
      "INSERT INTO premium_subscriptions (user_id, plan_id, ends_at, granted_by) SELECT $1, id, now() + duration_days * interval '1 day', $3 FROM premium_plans WHERE id = $2 AND is_active = true RETURNING id",
      [request.params.id, request.body.planId, request.user.sub]
    );
    if (!inserted.rowCount) { await client.query("ROLLBACK"); return reply.code(404).send({ error: "user_or_plan_not_found" }); }
    await client.query("INSERT INTO audit_events (actor_id, action, subject_type, subject_id) VALUES ($1, 'premium.subscription_granted', 'premium_subscription', $2)", [request.user.sub, inserted.rows[0]!.id]);
    await client.query("COMMIT");
    return reply.code(201).send({ subscriptionId: inserted.rows[0]!.id });
  } catch (error) {
    await client.query("ROLLBACK").catch(() => undefined);
    request.log.error({ err: error }, "Premium grant failed");
    return reply.code(500).send({ error: "internal_error" });
  } finally { client.release(); }
});



app.get("/v1/admin/overview", { preHandler: requireAdmin }, async () => {
  const [users, orders, premium, stars] = await Promise.all([
    pool.query("SELECT count(*)::int AS total, count(*) FILTER (WHERE status = 'active')::int AS active, count(*) FILTER (WHERE status = 'pending_activation')::int AS pending_activation, count(*) FILTER (WHERE status = 'suspended')::int AS suspended FROM users"),
    pool.query("SELECT count(*)::int AS pending FROM marketplace_orders WHERE status = 'pending_review'"),
    pool.query("SELECT count(*)::int AS active FROM premium_subscriptions WHERE status = 'active' AND ends_at > now()"),
    pool.query("SELECT COALESCE(sum(balance), 0)::text AS outstanding FROM stars_wallets")
  ]);
  return {
    users: users.rows[0],
    marketplace: orders.rows[0],
    premium: premium.rows[0],
    stars: { outstanding: stars.rows[0]!.outstanding, currency: "TGMX_STARS" }
  };
});

app.get<{ Querystring: { q?: string; status?: string; limit?: string; offset?: string } }>(
  "/v1/admin/users",
  { preHandler: requireAdmin },
  async (request, reply) => {
    const status = request.query.status;
    if (status && !["pending_activation", "active", "suspended"].includes(status)) {
      return reply.code(400).send({ error: "invalid_user_status_filter" });
    }
    const limit = Math.min(Math.max(Number(request.query.limit ?? 50), 1), 100);
    const offset = Math.max(Number(request.query.offset ?? 0), 0);
    const q = request.query.q?.trim() ?? "";
    const result = await pool.query(
      `SELECT id, phone_e164, display_name, role, status, created_at, level, level_locked AS "levelLocked", COALESCE((SELECT total_xp FROM user_xp_totals x WHERE x.user_id = users.id), 0)::text AS "totalXp", badge_verified AS verified, badge_major AS major, badge_official AS official, badge_creator AS creator
       FROM users
       WHERE ($1 = '' OR phone_e164 ILIKE '%' || $1 || '%' OR display_name ILIKE '%' || $1 || '%')
         AND ($2::text IS NULL OR status = $2)
       ORDER BY created_at DESC LIMIT $3 OFFSET $4`,
      [q, status ?? null, limit, offset]
    );
    return { users: result.rows, limit, offset };
  }
);

app.patch<{ Params: { id: string }; Body: { status: "active" | "suspended" } }>(
  "/v1/admin/users/:id/status",
  {
    preHandler: requireAdmin,
    schema: {
      params: { type: "object", additionalProperties: false, required: ["id"],
        properties: { id: { type: "string", format: "uuid" } } },
      body: { type: "object", additionalProperties: false, required: ["status"], properties: {
        status: { type: "string", enum: ["active", "suspended"] }
      } } }
  },
  async (request, reply) => {
    if (request.params.id === request.user.sub && request.body.status === "suspended") {
      return reply.code(409).send({ error: "cannot_suspend_current_admin" });
    }
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const target = await client.query<{ role: Role; status: string }>(
        "SELECT role, status FROM users WHERE id = $1 FOR UPDATE", [request.params.id]
      );
      if (!target.rowCount) {
        await client.query("ROLLBACK");
        return reply.code(404).send({ error: "user_not_found" });
      }
      if (!canManageTargetRole(request.user.role, target.rows[0]!.role)) {
        await client.query("ROLLBACK");
        return reply.code(403).send({ error: "owner_required_for_privileged_account" });
      }
      if (target.rows[0]!.status === "pending_activation") {
        await client.query("ROLLBACK");
        return reply.code(409).send({ error: "account_not_activated" });
      }
      const updated = await client.query<{ id: string; status: string }>(
        "UPDATE users SET status = $2, updated_at = now() WHERE id = $1 RETURNING id, status",
        [request.params.id, request.body.status]
      );
      if (request.body.status === "suspended") {
        await client.query(
          "UPDATE refresh_sessions SET revoked_at = COALESCE(revoked_at, now()) WHERE user_id = $1",
          [request.params.id]
        );
      }
      await client.query(
        "INSERT INTO audit_events (actor_id, action, subject_type, subject_id, details) VALUES ($1, $2, 'user', $3, jsonb_build_object('status', $4))",
        [request.user.sub, request.body.status === "suspended" ? "account.suspended" : "account.reactivated", request.params.id, request.body.status]
      );
      await client.query("COMMIT");
      return { user: updated.rows[0] };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Admin account status update failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  }
);

app.post<{ Params: { id: string }; Body: { activationCode: string; expiresInHours?: number } }>(
  "/v1/admin/users/:id/activation-code",
  {
    preHandler: requireAdmin,
    config: { rateLimit: { max: 10, timeWindow: "1 hour" } },
    schema: {
      params: { type: "object", additionalProperties: false, required: ["id"],
        properties: { id: { type: "string", format: "uuid" } } },
      body: { type: "object", additionalProperties: false, required: ["activationCode"],
        properties: {
          activationCode: { type: "string", pattern: "^[0-9]{8}$" },
          expiresInHours: { type: "integer", minimum: 1, maximum: 168 }
        } }
    }
  },
  async (request, reply) => {
    const expiresInHours = request.body.expiresInHours ?? 24;
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const account = await client.query<{ status: string; role: Role }>(
        "SELECT status, role FROM users WHERE id = $1 FOR UPDATE", [request.params.id]
      );
      if (!account.rowCount) {
        await client.query("ROLLBACK");
        return reply.code(404).send({ error: "user_not_found" });
      }
      if (!canManageTargetRole(request.user.role, account.rows[0]!.role)) {
        await client.query("ROLLBACK");
        return reply.code(403).send({ error: "owner_required_for_privileged_account" });
      }
      if (account.rows[0]!.status === "suspended") {
        await client.query("ROLLBACK");
        return reply.code(409).send({ error: "suspended_account" });
      }
      await client.query(
        "UPDATE activation_codes SET consumed_at = COALESCE(consumed_at, now()) WHERE user_id = $1 AND consumed_at IS NULL",
        [request.params.id]
      );
      await client.query(
        `INSERT INTO activation_codes (user_id, code_hash, expires_at, created_by)
         VALUES ($1, $2, now() + ($3::int * interval '1 hour'), $4)`,
        [request.params.id, hashActivationCode(request.body.activationCode, jwtSecret!), expiresInHours, request.user.sub]
      );
      await client.query(
        "UPDATE refresh_sessions SET revoked_at = COALESCE(revoked_at, now()) WHERE user_id = $1",
        [request.params.id]
      );
      await client.query(
        `INSERT INTO audit_events (actor_id, action, subject_type, subject_id, details)
         VALUES ($1, 'account.activation_code_reset', 'user', $2,
                 jsonb_build_object('expiresInHours', $3))`,
        [request.user.sub, request.params.id, expiresInHours]
      );
      await client.query("COMMIT");
      return { codeUpdated: true, expiresInHours };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Admin activation code reset failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  }
);

app.get("/v1/admin/gifts", { preHandler: requireAdmin }, async () => {
  const result = await pool.query("SELECT id, code, title, description, price_minor, currency, duration_days, is_active, created_at FROM gifts ORDER BY created_at DESC LIMIT 200");
  return { gifts: result.rows };
});
app.post<{ Body: { code: string; title: string; description?: string; priceMinor: number; currency?: string; durationDays?: number | null } }>(
  "/v1/admin/gifts",
  {
    preHandler: requireAdmin,
    schema: { body: { type: "object", additionalProperties: false, required: ["code", "title", "priceMinor"], properties: {
      code: { type: "string", pattern: "^[a-zA-Z0-9_-]{2,40}$" },
      title: { type: "string", minLength: 1, maxLength: 80 },
      description: { type: "string", maxLength: 500 },
      priceMinor: { type: "integer", minimum: 0, maximum: 100000000 },
      currency: { type: "string", pattern: "^[A-Za-z]{3}$" },
      durationDays: { anyOf: [{ type: "integer", minimum: 1, maximum: 3650 }, { type: "null" }] }
    } } }
  },
  async (request, reply) => {
    try {
      const result = await pool.query<{ id: string }>(
        "INSERT INTO gifts (code, title, description, price_minor, currency, duration_days) VALUES ($1, $2, $3, $4, $5, $6) RETURNING id",
        [request.body.code, request.body.title, request.body.description ?? "", request.body.priceMinor, (request.body.currency ?? "EUR").toUpperCase(), request.body.durationDays ?? null]
      );
      await pool.query("INSERT INTO audit_events (actor_id, action, subject_type, subject_id) VALUES ($1, 'gift.created', 'gift', $2)", [request.user.sub, result.rows[0]!.id]);
      return reply.code(201).send({ id: result.rows[0]!.id });
    } catch (error) {
      if ((error as { code?: string }).code === "23505") return reply.code(409).send({ error: "gift_code_exists" });
      request.log.error({ err: error }, "Gift creation failed");
      return reply.code(500).send({ error: "internal_error" });
    }
  }
);
app.patch<{ Params: { id: string }; Body: { isActive: boolean } }>(
  "/v1/admin/gifts/:id",
  {
    preHandler: requireAdmin,
    schema: { body: { type: "object", additionalProperties: false, required: ["isActive"], properties: { isActive: { type: "boolean" } } } }
  },
  async (request, reply) => {
    const result = await pool.query("UPDATE gifts SET is_active = $2, updated_at = now() WHERE id = $1 RETURNING id, is_active", [request.params.id, request.body.isActive]);
    if (!result.rowCount) return reply.code(404).send({ error: "gift_not_found" });
    await pool.query("INSERT INTO audit_events (actor_id, action, subject_type, subject_id, details) VALUES ($1, 'gift.status_changed', 'gift', $2, jsonb_build_object('isActive', $3))", [request.user.sub, request.params.id, request.body.isActive]);
    return { gift: result.rows[0] };
  }
);

app.get("/v1/admin/marketplace/assets", { preHandler: requireAdmin }, async () => {
  const result = await pool.query(
    "SELECT id, asset_type, asset_code, title, description, price_minor, currency, status, current_owner_id, created_at FROM marketplace_assets ORDER BY created_at DESC LIMIT 300"
  );
  return { assets: result.rows };
});
app.patch<{ Params: { id: string }; Body: { status: "available" | "disabled" } }>(
  "/v1/admin/marketplace/assets/:id",
  {
    preHandler: requireAdmin,
    schema: { body: { type: "object", additionalProperties: false, required: ["status"], properties: { status: { type: "string", enum: ["available", "disabled"] } } } }
  },
  async (request, reply) => {
    const result = await pool.query(
      "UPDATE marketplace_assets SET status = $2, updated_at = now() WHERE id = $1 AND status IN ('draft', 'available', 'disabled') RETURNING id, status",
      [request.params.id, request.body.status]
    );
    if (!result.rowCount) return reply.code(404).send({ error: "asset_not_found_or_reserved" });
    await pool.query("INSERT INTO audit_events (actor_id, action, subject_type, subject_id, details) VALUES ($1, 'marketplace.asset_status_changed', 'marketplace_asset', $2, jsonb_build_object('status', $3))", [request.user.sub, request.params.id, request.body.status]);
    return { asset: result.rows[0] };
  }
);

app.get("/v1/me/stars", { preHandler: authenticate }, async (request) => {
  const result = await pool.query<{ balance: string }>(
    "INSERT INTO stars_wallets (user_id) VALUES ($1) ON CONFLICT (user_id) DO UPDATE SET user_id = EXCLUDED.user_id RETURNING balance",
    [request.user.sub]
  );
  const privileges = await pool.query<{ stars_unlimited: boolean }>(
    "SELECT stars_unlimited FROM users WHERE id = $1", [request.user.sub]
  );
  const history = await pool.query(
    "SELECT id, delta, balance_after, reason, created_at FROM stars_ledger WHERE user_id = $1 ORDER BY created_at DESC LIMIT 30",
    [request.user.sub]
  );
  const unlimited = privileges.rows[0]?.stars_unlimited === true;
  return { balance: unlimited ? "unlimited" : result.rows[0]!.balance, unlimited, currency: "TGMX_STARS", transactions: history.rows };
});

app.get<{ Params: { id: string }; Querystring: { limit?: string } }>(
  "/v1/admin/users/:id/stars",
  { preHandler: requireAdmin },
  async (request, reply) => {
    const user = await pool.query("SELECT id, phone_e164, display_name FROM users WHERE id = $1", [request.params.id]);
    if (!user.rowCount) return reply.code(404).send({ error: "user_not_found" });
    const wallet = await pool.query<{ balance: string }>(
      "INSERT INTO stars_wallets (user_id) VALUES ($1) ON CONFLICT (user_id) DO UPDATE SET user_id = EXCLUDED.user_id RETURNING balance",
      [request.params.id]
    );
    const limit = Math.min(Math.max(Number(request.query.limit ?? 50), 1), 200);
    const ledger = await pool.query(
      "SELECT id, delta, balance_after, reason, actor_id, created_at FROM stars_ledger WHERE user_id = $1 ORDER BY created_at DESC LIMIT $2",
      [request.params.id, limit]
    );
    return { user: user.rows[0], balance: wallet.rows[0]!.balance, currency: "TGMX_STARS", transactions: ledger.rows };
  }
);

app.post<{ Params: { id: string }; Body: { delta: number; reason: string } }>(
  "/v1/admin/users/:id/stars",
  {
    preHandler: requireOwner,
    config: { rateLimit: { max: 30, timeWindow: "1 hour" } },
    schema: { body: { type: "object", additionalProperties: false, required: ["delta", "reason"], properties: {
      delta: { type: "integer", minimum: -1000000000, maximum: 1000000000, not: { const: 0 } },
      reason: { type: "string", minLength: 3, maxLength: 240 }
    } } }
  },
  async (request, reply) => {
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const target = await client.query("SELECT id FROM users WHERE id = $1 FOR UPDATE", [request.params.id]);
      if (!target.rowCount) { await client.query("ROLLBACK"); return reply.code(404).send({ error: "user_not_found" }); }
      await client.query("INSERT INTO stars_wallets (user_id) VALUES ($1) ON CONFLICT (user_id) DO NOTHING", [request.params.id]);
      const updated = await client.query<{ balance: string }>(
        "UPDATE stars_wallets SET balance = balance + $2, updated_at = now() WHERE user_id = $1 AND balance + $2 >= 0 RETURNING balance",
        [request.params.id, request.body.delta]
      );
      if (!updated.rowCount) { await client.query("ROLLBACK"); return reply.code(409).send({ error: "insufficient_stars_balance" }); }
      const entry = await client.query<{ id: string }>(
        "INSERT INTO stars_ledger (user_id, actor_id, delta, balance_after, reason) VALUES ($1, $2, $3, $4, $5) RETURNING id",
        [request.params.id, request.user.sub, request.body.delta, updated.rows[0]!.balance, request.body.reason.trim()]
      );
      await client.query(
        "INSERT INTO audit_events (actor_id, action, subject_type, subject_id, details) VALUES ($1, 'stars.balance_adjusted', 'user', $2, jsonb_build_object('delta', $3, 'reason', $4, 'ledgerId', $5))",
        [request.user.sub, request.params.id, request.body.delta, request.body.reason.trim(), entry.rows[0]!.id]
      );
      await client.query("COMMIT");
      return reply.code(201).send({ transactionId: entry.rows[0]!.id, balance: updated.rows[0]!.balance, delta: request.body.delta, currency: "TGMX_STARS" });
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "TGMX Stars adjustment failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  }
);

app.get("/healthz", async () => ({ status: "ok", service: "zxergram-api" }));
app.get("/readyz", async (request, reply) => {
  try {
    await pool.query("SELECT 1");
    const schema = await pool.query<{ count: string }>("SELECT count(*)::text AS count FROM schema_migrations");
    return { status: "ready", database: "connected", migrationsApplied: Number(schema.rows[0]?.count ?? 0) };
  } catch (error) {
    request.log.warn({ err: error }, "Readiness check failed");
    return reply.code(503).send({ status: "not_ready", database: "unavailable" });
  }
});

app.setErrorHandler((error, request, reply) => {
  if (typeof error === "object" && error !== null && "validation" in error) return reply.code(400).send({ error: "invalid_request" });
  request.log.error({ err: error }, "Unhandled request error");
  return reply.code(500).send({ error: "internal_error" });
});
app.addHook("onClose", async () => { await pool.end(); });

const port = Number(process.env.PORT ?? 3000);
const host = process.env.HOST ?? "127.0.0.1";
try { await app.listen({ port, host }); }
catch (error) { app.log.error(error); process.exitCode = 1; }

for (const signal of ["SIGINT", "SIGTERM"] as const) {
  process.once(signal, () => {
    void app.close().catch(error => {
      app.log.error({ err: error }, "Graceful shutdown failed");
      process.exitCode = 1;
    });
  });
}
