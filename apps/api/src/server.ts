import "dotenv/config";
import Fastify from "fastify";
import { Pool } from "pg";

const app = Fastify({
  logger: {
    level: process.env.LOG_LEVEL ?? "info",
    redact: [
      "req.headers.authorization",
      "req.headers.cookie",
      "*.password",
      "*.activationCode",
      "*.token"
    ]
  }
});

const pool = process.env.DATABASE_URL
  ? new Pool({ connectionString: process.env.DATABASE_URL })
  : null;

app.get("/health", async () => ({
  status: "ok",
  service: "tgmx-api",
  timestamp: new Date().toISOString()
}));

app.get("/ready", async (_request, reply) => {
  if (!pool) {
    return reply.code(503).send({ status: "not_ready", reason: "database_not_configured" });
  }

  try {
    await pool.query("SELECT 1");
    return { status: "ready", database: "reachable" };
  } catch {
    return reply.code(503).send({ status: "not_ready", database: "unreachable" });
  }
});

app.addHook("onClose", async () => {
  await pool?.end();
});

const port = Number(process.env.PORT ?? 3000);
const host = process.env.HOST ?? "127.0.0.1";

try {
  await app.listen({ port, host });
} catch (error) {
  app.log.error(error);
  process.exitCode = 1;
}
