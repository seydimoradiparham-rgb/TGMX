import "dotenv/config";
import argon2 from "argon2";
import { Pool } from "pg";

const phone = process.env.TGMX_ADMIN_PHONE;
const password = process.env.TGMX_ADMIN_PASSWORD;
const displayName = process.env.TGMX_ADMIN_NAME ?? "TGMX Administrator";
const databaseUrl = process.env.DATABASE_URL;

if (!phone || !/^\+[1-9][0-9]{7,14}$/.test(phone)) {
  throw new Error("Set TGMX_ADMIN_PHONE in E.164 format");
}
if (!password || password.length < 14) {
  throw new Error("Set TGMX_ADMIN_PASSWORD to a unique password of at least 14 characters");
}
if (!databaseUrl) throw new Error("DATABASE_URL must be configured");

const pool = new Pool({ connectionString: databaseUrl });
try {
  const passwordHash = await argon2.hash(password, {
    type: argon2.argon2id, memoryCost: 19456, timeCost: 2, parallelism: 1
  });
  const result = await pool.query(
    \`INSERT INTO users (phone_e164, display_name, password_hash, role, status)
     VALUES ($1, $2, $3, 'admin', 'active')
     ON CONFLICT (phone_e164) DO NOTHING RETURNING id, phone_e164\`,
    [phone, displayName, passwordHash]
  );
  if (result.rowCount !== 1) throw new Error("Account exists; no changes were made");
  console.log(\`Created TGMX admin account: \${result.rows[0].phone_e164}\`);
} finally { await pool.end(); }
