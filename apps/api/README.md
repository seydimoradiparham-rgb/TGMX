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
- `POST /v1/auth/login` — verify phone and password; returns a 15-minute bearer access token.
- `GET /v1/me` — return the authenticated account.
- `POST /v1/admin/users` — administrator-only account provisioning; returns the activation code once.

Phone numbers use E.164 format (for example `+491234567890`). Passwords must be at least 10 characters; the initial admin password must be at least 14 characters.

## Messaging endpoints
- `GET /v1/conversations` — list conversations for the authenticated member, with peer summaries and latest message preview.
- `POST /v1/conversations` — create a direct or group conversation.
- `GET /v1/conversations` — list the authenticated user's conversations.
- `GET /v1/conversations/:id/messages` — retrieve member-only message history.
- `POST /v1/conversations/:id/messages` — send a text message.
- `PATCH /v1/conversations/:id/messages/:messageId` — edit a message authored by the authenticated user; emits `message.updated`.
- `DELETE /v1/conversations/:id/messages/:messageId` — soft-delete a message authored by the authenticated user; emits `message.deleted`.
- `GET /v1/realtime` — authenticated WebSocket notifications (`message.new`).

Run migrations with `npm run db:migrate`; the runner tracks applied migrations in `schema_migrations`. Migration `008_message_edit_state.sql` adds the edit timestamp used by message edit responses.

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

This is an early authentication milestone, not a production-ready public service. Before public deployment, add refresh-token rotation and revocation, account recovery, distributed rate limiting, TLS/reverse-proxy configuration, security tests, and an audited migration process. Do not expose this service publicly yet.


## TGMX Stars wallet

TGMX Stars are an internal, non-cash platform credit and are not connected to Telegram Stars.
- `GET /v1/me/stars` returns the authenticated user's balance and recent ledger entries.
- `GET /v1/admin/users/:id/stars` returns a user's balance and transaction history (admin only).
- `POST /v1/admin/users/:id/stars` adjusts a balance with a signed integer `delta` and a required reason (admin only).
- Every adjustment is transactional, prevents a negative balance, and writes an immutable ledger entry plus an audit event.
- No cash-out, payment processing, or real-money purchase is implemented.
- Apply migration `005_tgmx_stars.sql` before using these endpoints.


## Native TGMX gifts and collectible upgrades

Apply migrations `005_tgmx_stars.sql`, `006_gift_economy.sql`, and `007_gift_upgrade_state.sql` with `npm run db:migrate`. The upgrade-state migration records the selected collectible option and prevents charging for repeat upgrades. The migration runner applies them in order and records each applied migration.

User endpoints (Bearer token required):
- `GET /v1/gifts/catalog` — active native TGMX gift catalog and acquisition prices in internal TGMX Stars.
- `POST /v1/gifts/:giftTypeId/acquire` — acquire an active gift using an idempotency UUID.
- `GET /v1/me/gifts` — list the authenticated user's active gift collection.
- `GET /v1/me/gifts/:giftId/upgrades` — inspect available upgrades, exact price, and resulting model/backdrop/symbol before confirming.
- `POST /v1/me/gifts/:giftId/upgrades` — select one exact upgrade option and apply it with an idempotency UUID.

Administrator endpoints:
- `POST /v1/admin/gift-types` — create a draft gift type and acquisition price.
- `PATCH /v1/admin/gift-types/:id` — enable or disable a gift type.
- `POST /v1/admin/gift-types/:giftTypeId/upgrades` — define an explicit collectible appearance and its separate upgrade price.
- `POST /v1/admin/users/:userId/gifts/:giftTypeId/grant` — grant a gift to an account.

All balances, prices, ownership, and selected attributes are validated server-side in database transactions. Gift transactions are idempotent and recorded in a ledger; TGMX Stars deductions are recorded in the Stars ledger. Upgrade outcomes are explicitly selected and previewable—there is no paid random roll. The reveal animation is a client-side presentation step after the server confirms the transaction.

TGMX Stars are internal, non-cash credits. No cash-out or real-money top-up/payment flow is implemented. Real-money purchases remain disabled pending provider, legal, policy, and age-safety review.
