# TGMX API

## Requirements
- Node.js 22+
- PostgreSQL 15+

## Configure and run
From `apps/api` install dependencies:

```bash
npm install
Copy-Item ..\\..\\.env.example .env
```

Edit `apps/api/.env`: set a real PostgreSQL connection string, then generate a unique JWT secret of at least 32 random bytes. Keep this file private; it is ignored by Git.

Apply database migrations from `apps/api`:

```bash
npm run db:migrate
```

Create the first administrator once. Set `TGMX_ADMIN_PHONE`, `TGMX_ADMIN_PASSWORD` (at least 14 characters), and optionally `TGMX_ADMIN_NAME` in `apps/api/.env`, then run:

```bash
npm run admin:create
```

The command refuses to overwrite an existing account. Remove the bootstrap password from the environment after creation.

Start the API:

```bash
npm run dev
```

Default address: `http://127.0.0.1:3000`.

## Administrator endpoints\n- `GET /v1/admin/overview` — operational counts for users, pending orders, Premium, and outstanding Stars.\n- `GET /v1/admin/users` — searchable and filterable account list.\n- `PATCH /v1/admin/users/:id/status` — suspend/reactivate an activated account.\n- `GET /v1/admin/gifts`, `POST /v1/admin/gifts`, `PATCH /v1/admin/gifts/:id` — manage gift catalog entries.\n- `GET /v1/admin/marketplace/assets`, `PATCH /v1/admin/marketplace/assets/:id` — review inventory and enable/disable available assets.\n\n## Authentication endpoints
- `POST /v1/auth/activate` — consume a one-time activation code and set a password.
- `POST /v1/auth/login` — verify phone and password; returns a 15-minute bearer access token and a 30-day refresh token.
- `POST /v1/auth/refresh` — rotate a refresh token and issue a new access/refresh pair. Reuse of a revoked token revokes all active sessions for that account.
- `POST /v1/auth/logout` — revoke the supplied refresh token.
- `GET /v1/me` — return the authenticated account and public username.
- `PATCH /v1/me/profile` — update display name and/or claim an available username. Phone number is not editable through this endpoint.
- `POST /v1/admin/users` — administrator-only account provisioning; returns the activation code once.

Phone numbers use E.164 format (for example `+491234567890`). Passwords must be at least 10 characters; the initial admin password must be at least 14 characters.

## Messaging endpoints
- `POST /v1/conversations` — create a direct or group conversation.
- `GET /v1/conversations` — list the authenticated user's conversations.
- `GET /v1/conversations/:id/messages` — retrieve member-only message history.
- `POST /v1/conversations/:id/messages` — send a text message.
- `PATCH /v1/messages/:id` — edit the sender's message within 15 minutes.
- `DELETE /v1/messages/:id` — soft-delete the sender's message for the conversation.
- `PUT /v1/messages/:id/reaction` and `DELETE /v1/messages/:id/reaction?emoji=...` — add/remove one of the supported reactions.
- `POST /v1/conversations/:id/read` — advance the authenticated member's read cursor.
- `GET /v1/realtime` — authenticated WebSocket notifications for new/updated/deleted messages, reactions, and read cursors.

Run migrations with `npm run db:migrate`; the runner tracks applied migrations in `schema_migrations` and applies migrations 001 through 007, including the TGMX Stars ledger and message lifecycle tables.

## Marketplace and Premium endpoints
- `GET /v1/marketplace/assets` — list available assets.
- `POST /v1/marketplace/orders` — reserve an asset and create a pending manual-review order.
- `POST /v1/admin/marketplace/assets` — add a username, vanity number, or gift asset.
- `GET /v1/admin/marketplace/orders` — list orders for administrators.
- `POST /v1/admin/marketplace/orders/:id/review` — approve/reject an order and record ownership.
- `GET /v1/premium/plans` and `GET /v1/me/premium` — read plans and current entitlement.
- `POST /v1/admin/premium/plans` and `POST /v1/admin/users/:id/premium` — create plans and grant entitlements.

Orders are pending review; this API does not collect money or integrate a payment gateway. Administrators must verify any manual payment outside the API before approving an order.

## Security
Passwords use Argon2id. Activation codes are cryptographically random, stored only as SHA-256 hashes, expire (24 hours by default), and can be consumed once. Sensitive routes are rate-limited; admin authorization is checked server-side; sensitive request fields are redacted from logs.

This is an early authentication milestone, not a production-ready public service. Refresh tokens are stored as SHA-256 hashes, rotated on use, and revoked on logout; reuse detection revokes active sessions. Before public deployment, add account recovery, distributed rate limiting, TLS/reverse-proxy configuration, security tests, and an audited migration process. Do not expose this service publicly yet.


## TGMX Stars wallet

TGMX Stars are an internal, non-cash platform credit and are not connected to Telegram Stars.
- `GET /v1/me/stars` returns the authenticated user's balance and recent ledger entries.
- `GET /v1/admin/users/:id/stars` returns a user's balance and transaction history (admin only).
- `POST /v1/admin/users/:id/stars` adjusts a balance with a signed integer `delta` and a required reason (admin only).
- Every adjustment is transactional, prevents a negative balance, and writes an immutable ledger entry plus an audit event.
- No cash-out, payment processing, or real-money purchase is implemented.
- Apply migration `005_tgmx_stars.sql` before using these endpoints.
