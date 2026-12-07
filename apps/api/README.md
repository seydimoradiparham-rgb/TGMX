# TGMX API

## Requirements
- Node.js 20+
- PostgreSQL 15+

## Configure and run
From \`apps/api\` run \`npm install\`. Copy the repository root \`.env.example\` to \`.env\`, set a real PostgreSQL URL, and generate a unique JWT secret of at least 32 random bytes. Keep \`.env\` private and out of Git.

Apply migrations in order to a development database:
\`\`\`bash
psql "$DATABASE_URL" -f db/migrations/001_initial.sql
psql "$DATABASE_URL" -f db/migrations/002_auth_hardening.sql
\`\`\`

Create the first administrator once with the bootstrap variables in \`.env\`:
\`\`\`bash
npm run admin:create
\`\`\`
The command refuses to overwrite an existing account. Remove the bootstrap password from the environment after creation.

Start the API with \`npm run dev\`. Default address: \`http://127.0.0.1:3000\`.

## Authentication endpoints
- \`POST /v1/auth/activate\` — consume a one-time activation code and set a password.
- \`POST /v1/auth/login\` — verify phone and password; returns a 15-minute bearer access token.
- \`GET /v1/me\` — return the authenticated account.
- \`POST /v1/admin/users\` — administrator-only account provisioning; returns the activation code once.

Phone numbers use E.164 format. Passwords must be at least 10 characters; the initial admin password must be at least 14 characters.

## Security
Passwords use Argon2id. Activation codes are cryptographically random, stored only as SHA-256 hashes, expire (24 hours by default), and can be consumed once. Sensitive routes are rate-limited; admin authorization is checked server-side; sensitive request fields are redacted from logs.

This is an early authentication milestone, not a production-ready public service. Before public deployment, add refresh-token rotation and revocation, account recovery, distributed rate limiting, TLS/reverse-proxy configuration, security tests, and an audited migration process. Do not expose this service publicly yet.
