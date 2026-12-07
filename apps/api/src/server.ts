import "dotenv/config";
import { createHash, randomBytes, timingSafeEqual } from "node:crypto";
import Fastify, { type FastifyReply, type FastifyRequest } from "fastify";
import jwt from "@fastify/jwt";
import rateLimit from "@fastify/rate-limit";
import websocket from "@fastify/websocket";
import argon2 from "argon2";
import { Pool } from "pg";

type Role = "user" | "admin";
type JwtUser = { sub: string; role: Role };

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

const phonePattern = "^\\+[1-9][0-9]{7,14}$";
const passwordSchema = { type: "string", minLength: 10, maxLength: 128 } as const;

function hashActivationCode(code: string): string {
  return createHash("sha256").update(code, "utf8").digest("hex");
}
function safeHashEqual(left: string, right: string): boolean {
  const a = Buffer.from(left, "hex");
  const b = Buffer.from(right, "hex");
  return a.length === b.length && timingSafeEqual(a, b);
}
async function createAuthSession(userId: string, role: Role) {
  const refreshToken = randomBytes(48).toString("base64url");
  await pool.query(
    "INSERT INTO auth_refresh_tokens (user_id, token_hash, expires_at) VALUES ($1, $2, now() + interval '30 days')",
    [userId, hashActivationCode(refreshToken)]
  );
  return {
    accessToken: app.jwt.sign({ sub: userId, role }),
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
      "SELECT status FROM users WHERE id = $1", [request.user.sub]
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
  if (!account.rowCount || account.rows[0]!.role !== "admin") {
    await reply.code(403).send({ error: "forbidden" });
  }
}

app.get("/health", async () => ({
  status: "ok", service: "tgmx-api", timestamp: new Date().toISOString()
}));
app.get("/ready", async (_request, reply) => {
  try {
    await pool.query("SELECT 1");
    return { status: "ready", database: "reachable" };
  } catch {
    return reply.code(503).send({ status: "not_ready", database: "unreachable" });
  }
});

app.post<{ Body: { phone: string; activationCode: string; password: string; displayName?: string } }>(
  "/v1/auth/activate",
  {
    config: { rateLimit: { max: 5, timeWindow: "15 minutes" } },
    schema: {
      body: {
        type: "object", additionalProperties: false,
        required: ["phone", "activationCode", "password"],
        properties: {
          phone: { type: "string", pattern: phonePattern, maxLength: 16 },
          activationCode: { type: "string", minLength: 20, maxLength: 128 },
          password: passwordSchema,
          displayName: { type: "string", maxLength: 60 }
        }
      }
    }
  },
  async (request, reply) => {
    const { phone, activationCode, password, displayName } = request.body;
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const users = await client.query<{ id: string; status: string; password_hash: string | null; role: Role }>(
        "SELECT id, status, password_hash, role FROM users WHERE phone_e164 = $1 FOR UPDATE", [phone]
      );
      const user = users.rows[0];
      if (!user || user.status !== "pending_activation" || user.password_hash) {
        await client.query("ROLLBACK");
        return reply.code(400).send({ error: "invalid_or_expired_activation" });
      }
      const codes = await client.query<{ id: string; code_hash: string }>(
        `SELECT id, code_hash FROM activation_codes
         WHERE user_id = $1 AND consumed_at IS NULL AND expires_at > now()
         ORDER BY created_at DESC LIMIT 1 FOR UPDATE`, [user.id]
      );
      const stored = codes.rows[0];
      if (!stored || !safeHashEqual(stored.code_hash, hashActivationCode(activationCode))) {
        await client.query("ROLLBACK");
        return reply.code(400).send({ error: "invalid_or_expired_activation" });
      }
      const passwordHash = await argon2.hash(password, {
        type: argon2.argon2id, memoryCost: 19456, timeCost: 2, parallelism: 1
      });
      await client.query("UPDATE activation_codes SET consumed_at = now() WHERE id = $1", [stored.id]);
      await client.query(
        `UPDATE users SET password_hash = $2,
         display_name = COALESCE(NULLIF($3, ''), display_name),
         status = 'active', updated_at = now() WHERE id = $1`,
        [user.id, passwordHash, displayName ?? ""]
      );
      await client.query(
        `INSERT INTO audit_events (actor_id, action, subject_type, subject_id, details)
         VALUES ($1, 'account.activated', 'user', $1, '{}'::jsonb)`, [user.id]
      );
      await client.query("COMMIT");
      const session = await createAuthSession(user.id, user.role);
      return {
        ...session,
        user: { id: user.id, phone, displayName: displayName ?? "", role: user.role }
      };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Account activation failed");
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
    if (!user || user.status !== "active" || !valid) {
      return reply.code(401).send({ error: "invalid_credentials" });
    }
    const session = await createAuthSession(user.id, user.role);
    return {
      ...session,
      user: { id: user.id, phone, displayName: user.display_name, role: user.role }
    };
  }
);


app.post<{ Body: { refreshToken: string } }>("/v1/auth/refresh", {
  config: { rateLimit: { max: 10, timeWindow: "15 minutes" } },
  schema: { body: { type: "object", additionalProperties: false, required: ["refreshToken"], properties: {
    refreshToken: { type: "string", minLength: 40, maxLength: 128 }
  } } }
}, async (request, reply) => {
  const client = await pool.connect();
  try {
    await client.query("BEGIN");
    const stored = await client.query<{ id: string; user_id: string; expires_at: string; revoked_at: string | null }>(
      "SELECT id, user_id, expires_at, revoked_at FROM auth_refresh_tokens WHERE token_hash = $1 FOR UPDATE",
      [hashActivationCode(request.body.refreshToken)]
    );
    const token = stored.rows[0];
    if (!token) {
      await client.query("ROLLBACK");
      return reply.code(401).send({ error: "invalid_refresh_token" });
    }
    if (token.revoked_at) {
      // Reuse of a rotated token indicates possible theft: revoke every active session for this account.
      await client.query("UPDATE auth_refresh_tokens SET revoked_at = now() WHERE user_id = $1 AND revoked_at IS NULL", [token.user_id]);
      await client.query("COMMIT");
      return reply.code(401).send({ error: "refresh_token_reuse_detected" });
    }
    if (new Date(token.expires_at).getTime() <= Date.now()) {
      await client.query("UPDATE auth_refresh_tokens SET revoked_at = now() WHERE id = $1", [token.id]);
      await client.query("COMMIT");
      return reply.code(401).send({ error: "refresh_token_expired" });
    }
    const account = await client.query<{ role: Role; status: string }>(
      "SELECT role, status FROM users WHERE id = $1 FOR UPDATE", [token.user_id]
    );
    if (!account.rowCount || account.rows[0]!.status !== "active") {
      await client.query("UPDATE auth_refresh_tokens SET revoked_at = now() WHERE user_id = $1 AND revoked_at IS NULL", [token.user_id]);
      await client.query("COMMIT");
      return reply.code(401).send({ error: "account_unavailable" });
    }
    const refreshToken = randomBytes(48).toString("base64url");
    await client.query("UPDATE auth_refresh_tokens SET revoked_at = now(), last_used_at = now() WHERE id = $1", [token.id]);
    await client.query(
      "INSERT INTO auth_refresh_tokens (user_id, token_hash, expires_at) VALUES ($1, $2, now() + interval '30 days')",
      [token.user_id, hashActivationCode(refreshToken)]
    );
    await client.query("COMMIT");
    return {
      accessToken: app.jwt.sign({ sub: token.user_id, role: account.rows[0]!.role }),
      refreshToken,
      tokenType: "Bearer",
      expiresIn: 900,
      refreshExpiresIn: 2592000
    };
  } catch (error) {
    await client.query("ROLLBACK").catch(() => undefined);
    request.log.error({ err: error }, "Session refresh failed");
    return reply.code(500).send({ error: "internal_error" });
  } finally { client.release(); }
});

app.post<{ Body: { refreshToken: string } }>("/v1/auth/logout", {
  config: { rateLimit: { max: 10, timeWindow: "15 minutes" } },
  schema: { body: { type: "object", additionalProperties: false, required: ["refreshToken"], properties: {
    refreshToken: { type: "string", minLength: 40, maxLength: 128 }
  } } }
}, async (request) => {
  await pool.query(
    "UPDATE auth_refresh_tokens SET revoked_at = now() WHERE token_hash = $1 AND revoked_at IS NULL",
    [hashActivationCode(request.body.refreshToken)]
  );
  return { loggedOut: true };
});

app.get("/v1/me", { preHandler: authenticate }, async (request, reply) => {
  const result = await pool.query<{
    id: string; phone_e164: string; display_name: string; username: string | null; role: Role; status: string
  }>(
    "SELECT id, phone_e164, display_name, username, role, status FROM users WHERE id = $1",
    [request.user.sub]
  );
  const user = result.rows[0];
  if (!user || user.status !== "active") return reply.code(401).send({ error: "unauthorized" });
  return { id: user.id, phone: user.phone_e164, displayName: user.display_name, username: user.username, role: user.role };
});


app.patch<{ Body: { displayName?: string; username?: string } }>("/v1/me/profile", {
  preHandler: authenticate,
  schema: { body: {
    type: "object", additionalProperties: false, minProperties: 1,
    properties: {
      displayName: { type: "string", minLength: 1, maxLength: 60 },
      username: { type: "string", minLength: 4, maxLength: 32, pattern: "^[A-Za-z0-9_]+$" }
    }
  } }
}, async (request, reply) => {
  try {
    const result = await pool.query<{ id: string; phone_e164: string; display_name: string; username: string | null }>(
      `UPDATE users SET
         display_name = COALESCE($2, display_name),
         username = COALESCE($3, username),
         updated_at = now()
       WHERE id = $1 AND status = 'active'
       RETURNING id, phone_e164, display_name, username`,
      [request.user.sub, request.body.displayName?.trim() ?? null, request.body.username?.trim() ?? null]
    );
    if (!result.rowCount) return reply.code(404).send({ error: "user_not_found" });
    return { user: result.rows[0] };
  } catch (error) {
    if ((error as { code?: string }).code === "23505") return reply.code(409).send({ error: "username_already_taken" });
    request.log.error({ err: error }, "Profile update failed");
    return reply.code(500).send({ error: "internal_error" });
  }
});

app.post<{ Body: { phone: string; displayName?: string; activationTtlHours?: number } }>(
  "/v1/admin/users",
  {
    preHandler: requireAdmin,
    config: { rateLimit: { max: 20, timeWindow: "1 hour" } },
    schema: {
      body: {
        type: "object", additionalProperties: false, required: ["phone"],
        properties: {
          phone: { type: "string", pattern: phonePattern, maxLength: 16 },
          displayName: { type: "string", maxLength: 60 },
          activationTtlHours: { type: "integer", minimum: 1, maximum: 72 }
        }
      }
    }
  },
  async (request, reply) => {
    const { phone, displayName = "", activationTtlHours = 24 } = request.body;
    const activationCode = randomBytes(24).toString("base64url");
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
         VALUES ($1, $2, now() + ($3 * interval '1 hour'), $4)`,
        [userId, hashActivationCode(activationCode), activationTtlHours, request.user.sub]
      );
      await client.query(
        `INSERT INTO audit_events (actor_id, action, subject_type, subject_id, details)
         VALUES ($1, 'account.provisioned', 'user', $2, jsonb_build_object('phone', $3))`,
        [request.user.sub, userId, phone]
      );
      await client.query("COMMIT");
      return reply.code(201).send({
        user: { id: userId, phone, displayName, status: "pending_activation" },
        activationCode, expiresInHours: activationTtlHours,
        note: "This code is shown once. Share it securely with the account owner."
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


type MessageRow = { id: string; conversation_id: string; sender_id: string; body: string; created_at: string };
const liveSockets = new Map<string, Set<{ send: (data: string) => void; readyState: number }>>();
function publishToUser(userId: string, event: unknown): void {
  const sockets = liveSockets.get(userId);
  if (!sockets) return;
  const payload = JSON.stringify(event);
  for (const socket of sockets) if (socket.readyState === 1) socket.send(payload);
}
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
      `SELECT id, display_name, username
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
app.get("/v1/conversations", { preHandler: authenticate }, async (request) => {
  const result = await pool.query(
    "SELECT c.id, c.kind, CASE WHEN c.kind = 'direct' THEN COALESCE((SELECT u.display_name FROM conversation_members peer JOIN users u ON u.id = peer.user_id WHERE peer.conversation_id = c.id AND peer.user_id <> $1 LIMIT 1), c.title, 'گفتگوی TGMX') ELSE COALESCE(c.title, 'گروه TGMX') END AS title, c.created_at, (SELECT count(*)::int FROM conversation_members cm2 WHERE cm2.conversation_id = c.id) AS member_count, (SELECT jsonb_build_object('id', m.id, 'body', m.body, 'senderId', m.sender_id, 'createdAt', m.created_at) FROM messages m WHERE m.conversation_id = c.id AND m.deleted_at IS NULL ORDER BY m.created_at DESC LIMIT 1) AS last_message FROM conversations c JOIN conversation_members cm ON cm.conversation_id = c.id WHERE cm.user_id = $1 ORDER BY COALESCE((SELECT max(m2.created_at) FROM messages m2 WHERE m2.conversation_id = c.id), c.created_at) DESC LIMIT 100",
    [request.user.sub]
  );
  return { conversations: result.rows };
});
app.get<{ Params: { id: string }; Querystring: { before?: string; limit?: string } }>("/v1/conversations/:id/messages", { preHandler: authenticate }, async (request, reply) => {
  if (!await assertConversationMember(request.params.id, request.user.sub)) return reply.code(404).send({ error: "conversation_not_found" });
  const limit = Math.min(Math.max(Number(request.query.limit ?? 30), 1), 100);
  const before = request.query.before;
  if (before && Number.isNaN(Date.parse(before))) return reply.code(400).send({ error: "invalid_cursor" });
  const result = await pool.query<MessageRow>(
    `SELECT m.id, m.conversation_id, m.sender_id, m.body, m.created_at, m.edited_at,
       COALESCE((
         SELECT jsonb_agg(jsonb_build_object('emoji', r.emoji, 'count', r.reaction_count) ORDER BY r.emoji)
         FROM (
           SELECT emoji, count(*)::int AS reaction_count
           FROM message_reactions WHERE message_id = m.id GROUP BY emoji
         ) r
       ), '[]'::jsonb) AS reactions
     FROM messages m
     WHERE m.conversation_id = $1 AND m.deleted_at IS NULL
       AND ($2::timestamptz IS NULL OR m.created_at < $2::timestamptz)
     ORDER BY m.created_at DESC, m.id DESC LIMIT $3`,
    [request.params.id, before ?? null, limit]
  );
  return { messages: result.rows.reverse(), hasMore: result.rowCount === limit };
});
app.post<{ Params: { id: string }; Body: { body: string } }>("/v1/conversations/:id/messages", {
  preHandler: authenticate, config: { rateLimit: { max: 60, timeWindow: "1 minute" } },
  schema: { body: { type: "object", additionalProperties: false, required: ["body"], properties: { body: { type: "string", minLength: 1, maxLength: 4096 } } } }
}, async (request, reply) => {
  const client = await pool.connect();
  try {
    await client.query("BEGIN");
    const membership = await client.query("SELECT 1 FROM conversation_members WHERE conversation_id = $1 AND user_id = $2 FOR SHARE", [request.params.id, request.user.sub]);
    if (!membership.rowCount) { await client.query("ROLLBACK"); return reply.code(404).send({ error: "conversation_not_found" }); }
    const inserted = await client.query<MessageRow>("INSERT INTO messages (conversation_id, sender_id, body) VALUES ($1, $2, $3) RETURNING id, conversation_id, sender_id, body, created_at", [request.params.id, request.user.sub, request.body.body.trim()]);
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

app.patch<{ Params: { id: string }; Body: { body: string } }>("/v1/messages/:id", {
  preHandler: authenticate,
  config: { rateLimit: { max: 30, timeWindow: "1 minute" } },
  schema: { body: { type: "object", additionalProperties: false, required: ["body"], properties: {
    body: { type: "string", minLength: 1, maxLength: 4096 }
  } } }
}, async (request, reply) => {
  const result = await pool.query<{ id: string; conversation_id: string; sender_id: string; body: string; edited_at: string }>(
    `UPDATE messages SET body = $3, edited_at = now()
     WHERE id = $1 AND sender_id = $2 AND deleted_at IS NULL
       AND created_at > now() - interval '15 minutes'
     RETURNING id, conversation_id, sender_id, body, edited_at`,
    [request.params.id, request.user.sub, request.body.body.trim()]
  );
  if (!result.rowCount) return reply.code(404).send({ error: "message_not_found_or_edit_window_expired" });
  const message = result.rows[0]!;
  const members = await pool.query<{ user_id: string }>(
    "SELECT user_id FROM conversation_members WHERE conversation_id = $1 AND user_id <> $2",
    [message.conversation_id, request.user.sub]
  );
  for (const member of members.rows) publishToUser(member.user_id, { type: "message.updated", message });
  return { message };
});

app.delete<{ Params: { id: string } }>("/v1/messages/:id", {
  preHandler: authenticate,
  config: { rateLimit: { max: 30, timeWindow: "1 minute" } }
}, async (request, reply) => {
  const result = await pool.query<{ id: string; conversation_id: string; sender_id: string }>(
    `UPDATE messages SET deleted_at = now(), body = ''
     WHERE id = $1 AND sender_id = $2 AND deleted_at IS NULL
     RETURNING id, conversation_id, sender_id`,
    [request.params.id, request.user.sub]
  );
  if (!result.rowCount) return reply.code(404).send({ error: "message_not_found" });
  const message = result.rows[0]!;
  const members = await pool.query<{ user_id: string }>(
    "SELECT user_id FROM conversation_members WHERE conversation_id = $1",
    [message.conversation_id]
  );
  for (const member of members.rows) publishToUser(member.user_id, { type: "message.deleted", messageId: message.id, conversationId: message.conversation_id });
  return { deleted: true, messageId: message.id };
});

const allowedReactions = ["👍", "❤️", "😂", "😮", "😢", "🔥"] as const;
app.put<{ Params: { id: string }; Body: { emoji: typeof allowedReactions[number] } }>("/v1/messages/:id/reaction", {
  preHandler: authenticate,
  schema: { body: { type: "object", additionalProperties: false, required: ["emoji"], properties: {
    emoji: { type: "string", enum: [...allowedReactions] }
  } } }
}, async (request, reply) => {
  const message = await pool.query<{ conversation_id: string }>(
    "SELECT m.conversation_id FROM messages m JOIN conversation_members cm ON cm.conversation_id = m.conversation_id AND cm.user_id = $2 WHERE m.id = $1 AND m.deleted_at IS NULL",
    [request.params.id, request.user.sub]
  );
  if (!message.rowCount) return reply.code(404).send({ error: "message_not_found" });
  await pool.query(
    "INSERT INTO message_reactions (message_id, user_id, emoji) VALUES ($1, $2, $3) ON CONFLICT DO NOTHING",
    [request.params.id, request.user.sub, request.body.emoji]
  );
  const summary = await pool.query(
    "SELECT emoji, count(*)::int AS count FROM message_reactions WHERE message_id = $1 GROUP BY emoji ORDER BY emoji",
    [request.params.id]
  );
  const members = await pool.query<{ user_id: string }>(
    "SELECT user_id FROM conversation_members WHERE conversation_id = $1",
    [message.rows[0]!.conversation_id]
  );
  for (const member of members.rows) publishToUser(member.user_id, { type: "message.reactions", messageId: request.params.id, reactions: summary.rows });
  return { messageId: request.params.id, reactions: summary.rows };
});

app.delete<{ Params: { id: string }; Querystring: { emoji: string } }>("/v1/messages/:id/reaction", {
  preHandler: authenticate,
  schema: { querystring: { type: "object", additionalProperties: false, required: ["emoji"], properties: {
    emoji: { type: "string", enum: [...allowedReactions] }
  } } }
}, async (request, reply) => {
  const message = await pool.query<{ conversation_id: string }>(
    "SELECT m.conversation_id FROM messages m JOIN conversation_members cm ON cm.conversation_id = m.conversation_id AND cm.user_id = $2 WHERE m.id = $1 AND m.deleted_at IS NULL",
    [request.params.id, request.user.sub]
  );
  if (!message.rowCount) return reply.code(404).send({ error: "message_not_found" });
  await pool.query("DELETE FROM message_reactions WHERE message_id = $1 AND user_id = $2 AND emoji = $3", [request.params.id, request.user.sub, request.query.emoji]);
  const summary = await pool.query(
    "SELECT emoji, count(*)::int AS count FROM message_reactions WHERE message_id = $1 GROUP BY emoji ORDER BY emoji",
    [request.params.id]
  );
  const members = await pool.query<{ user_id: string }>(
    "SELECT user_id FROM conversation_members WHERE conversation_id = $1",
    [message.rows[0]!.conversation_id]
  );
  for (const member of members.rows) publishToUser(member.user_id, { type: "message.reactions", messageId: request.params.id, reactions: summary.rows });
  return { messageId: request.params.id, reactions: summary.rows };
});

app.post<{ Params: { id: string }; Body: { lastReadMessageId: string } }>("/v1/conversations/:id/read", {
  preHandler: authenticate,
  schema: { body: { type: "object", additionalProperties: false, required: ["lastReadMessageId"], properties: {
    lastReadMessageId: { type: "string", format: "uuid" }
  } } }
}, async (request, reply) => {
  const membership = await pool.query("SELECT 1 FROM conversation_members WHERE conversation_id = $1 AND user_id = $2", [request.params.id, request.user.sub]);
  if (!membership.rowCount) return reply.code(404).send({ error: "conversation_not_found" });
  const target = await pool.query(
    "SELECT id FROM messages WHERE id = $1 AND conversation_id = $2 AND deleted_at IS NULL",
    [request.body.lastReadMessageId, request.params.id]
  );
  if (!target.rowCount) return reply.code(400).send({ error: "message_not_in_conversation" });
  await pool.query(
    `INSERT INTO conversation_reads (conversation_id, user_id, last_read_message_id, read_at)
     VALUES ($1, $2, $3, now())
     ON CONFLICT (conversation_id, user_id) DO UPDATE
       SET last_read_message_id = EXCLUDED.last_read_message_id, read_at = now()
     WHERE conversation_reads.last_read_message_id IS NULL
        OR (SELECT created_at FROM messages WHERE id = EXCLUDED.last_read_message_id)
           >= (SELECT created_at FROM messages WHERE id = conversation_reads.last_read_message_id)`,
    [request.params.id, request.user.sub, request.body.lastReadMessageId]
  );
  const recipients = await pool.query<{ user_id: string }>(
    "SELECT user_id FROM conversation_members WHERE conversation_id = $1 AND user_id <> $2",
    [request.params.id, request.user.sub]
  );
  for (const recipient of recipients.rows) publishToUser(recipient.user_id, {
    type: "conversation.read", conversationId: request.params.id,
    userId: request.user.sub, lastReadMessageId: request.body.lastReadMessageId
  });
  return { read: true, lastReadMessageId: request.body.lastReadMessageId };
});

app.get("/v1/realtime", { preHandler: authenticate, websocket: true }, (socket, request) => {
  const userId = request.user.sub;
  const sockets = liveSockets.get(userId) ?? new Set();
  sockets.add(socket); liveSockets.set(userId, sockets);
  socket.send(JSON.stringify({ type: "connection.ready" }));
  const cleanup = () => { sockets.delete(socket); if (sockets.size === 0) liveSockets.delete(userId); };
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
  const result = await pool.query("SELECT s.id, p.code, p.title, s.starts_at, s.ends_at, s.status FROM premium_subscriptions s JOIN premium_plans p ON p.id = s.plan_id WHERE s.user_id = $1 AND s.status = 'active' AND s.ends_at > now() ORDER BY s.ends_at DESC LIMIT 1", [request.user.sub]);
  return { subscription: result.rows[0] ?? null };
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
      `SELECT id, phone_e164, display_name, role, status, created_at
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
    schema: { body: { type: "object", additionalProperties: false, required: ["status"], properties: {
      status: { type: "string", enum: ["active", "suspended"] }
    } } }
  },
  async (request, reply) => {
    if (request.params.id === request.user.sub && request.body.status === "suspended") {
      return reply.code(409).send({ error: "cannot_suspend_current_admin" });
    }
    const result = await pool.query<{ id: string; status: string }>(
      "UPDATE users SET status = $2, updated_at = now() WHERE id = $1 AND status <> 'pending_activation' RETURNING id, status",
      [request.params.id, request.body.status]
    );
    if (!result.rowCount) return reply.code(404).send({ error: "user_not_found_or_not_activated" });
    await pool.query(
      "INSERT INTO audit_events (actor_id, action, subject_type, subject_id, details) VALUES ($1, $2, 'user', $3, jsonb_build_object('status', $4))",
      [request.user.sub, request.body.status === "suspended" ? "account.suspended" : "account.reactivated", request.params.id, request.body.status]
    );
    return { user: result.rows[0] };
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
  const history = await pool.query(
    "SELECT id, delta, balance_after, reason, created_at FROM stars_ledger WHERE user_id = $1 ORDER BY created_at DESC LIMIT 30",
    [request.user.sub]
  );
  return { balance: result.rows[0]!.balance, currency: "TGMX_STARS", transactions: history.rows };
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
    preHandler: requireAdmin,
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
