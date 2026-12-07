import "dotenv/config";
import { createHash, randomBytes, timingSafeEqual } from "node:crypto";
import Fastify, { type FastifyReply, type FastifyRequest } from "fastify";
import jwt from "@fastify/jwt";
import rateLimit from "@fastify/rate-limit";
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

await app.register(jwt, { secret: jwtSecret, sign: { expiresIn: "15m" } });
await app.register(rateLimit, { global: true, max: 120, timeWindow: "1 minute" });

const phonePattern = "^\\\\+[1-9][0-9]{7,14}$";
const passwordSchema = { type: "string", minLength: 10, maxLength: 128 } as const;

function hashActivationCode(code: string): string {
  return createHash("sha256").update(code, "utf8").digest("hex");
}
function safeHashEqual(left: string, right: string): boolean {
  const a = Buffer.from(left, "hex");
  const b = Buffer.from(right, "hex");
  return a.length === b.length && timingSafeEqual(a, b);
}
async function authenticate(request: FastifyRequest, reply: FastifyReply): Promise<void> {
  try { await request.jwtVerify(); }
  catch { await reply.code(401).send({ error: "unauthorized" }); }
}
async function requireAdmin(request: FastifyRequest, reply: FastifyReply): Promise<void> {
  await authenticate(request, reply);
  if (reply.sent) return;
  if (request.user.role !== "admin") await reply.code(403).send({ error: "forbidden" });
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
      const users = await client.query<{ id: string; status: string; password_hash: string | null }>(
        "SELECT id, status, password_hash FROM users WHERE phone_e164 = $1 FOR UPDATE", [phone]
      );
      const user = users.rows[0];
      if (!user || user.status !== "pending_activation" || user.password_hash) {
        await client.query("ROLLBACK");
        return reply.code(400).send({ error: "invalid_or_expired_activation" });
      }
      const codes = await client.query<{ id: string; code_hash: string }>(
        \`SELECT id, code_hash FROM activation_codes
         WHERE user_id = $1 AND consumed_at IS NULL AND expires_at > now()
         ORDER BY created_at DESC LIMIT 1 FOR UPDATE\`, [user.id]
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
        \`UPDATE users SET password_hash = $2,
         display_name = COALESCE(NULLIF($3, ''), display_name),
         status = 'active', updated_at = now() WHERE id = $1\`,
        [user.id, passwordHash, displayName ?? ""]
      );
      await client.query(
        \`INSERT INTO audit_events (actor_id, action, subject_type, subject_id, details)
         VALUES ($1, 'account.activated', 'user', $1, '{}'::jsonb)\`, [user.id]
      );
      await client.query("COMMIT");
      return {
        accessToken: app.jwt.sign({ sub: user.id, role: "user" }),
        tokenType: "Bearer", expiresIn: 900,
        user: { id: user.id, phone, displayName: displayName ?? "", role: "user" }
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
    return {
      accessToken: app.jwt.sign({ sub: user.id, role: user.role }),
      tokenType: "Bearer", expiresIn: 900,
      user: { id: user.id, phone, displayName: user.display_name, role: user.role }
    };
  }
);

app.get("/v1/me", { preHandler: authenticate }, async (request, reply) => {
  const result = await pool.query<{
    id: string; phone_e164: string; display_name: string; role: Role; status: string
  }>(
    "SELECT id, phone_e164, display_name, role, status FROM users WHERE id = $1",
    [request.user.sub]
  );
  const user = result.rows[0];
  if (!user || user.status !== "active") return reply.code(401).send({ error: "unauthorized" });
  return { id: user.id, phone: user.phone_e164, displayName: user.display_name, role: user.role };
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
        \`INSERT INTO activation_codes (user_id, code_hash, expires_at, created_by)
         VALUES ($1, $2, now() + ($3 * interval '1 hour'), $4)\`,
        [userId, hashActivationCode(activationCode), activationTtlHours, request.user.sub]
      );
      await client.query(
        \`INSERT INTO audit_events (actor_id, action, subject_type, subject_id, details)
         VALUES ($1, 'account.provisioned', 'user', $2, jsonb_build_object('phone', $3))\`,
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

app.setErrorHandler((error, request, reply) => {
  if ("validation" in error) return reply.code(400).send({ error: "invalid_request" });
  request.log.error({ err: error }, "Unhandled request error");
  return reply.code(500).send({ error: "internal_error" });
});
app.addHook("onClose", async () => { await pool.end(); });

const port = Number(process.env.PORT ?? 3000);
const host = process.env.HOST ?? "127.0.0.1";
try { await app.listen({ port, host }); }
catch (error) { app.log.error(error); process.exitCode = 1; }
