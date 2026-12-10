# ZXERGRAM API

Fastify + TypeScript backend for the independent ZXERGRAM messenger. It owns account authentication, messaging, internal Stars/gifts, community features, notifications, and private media metadata. It does not use Telegram APIs, MTProto, Telegram accounts, or Telegram verification codes.

## Requirements

- Node.js 22+
- PostgreSQL 15+
- S3-compatible private object storage for media
- Firebase service account only if remote FCM push is enabled

## Setup

From `apps/api`:

```bash
npm install
```

Copy the repository `.env.example` to `apps/api/.env`, then configure:

- `DATABASE_URL`: PostgreSQL connection string
- `JWT_SECRET`: random secret of at least 32 bytes
- `PORT` / `HOST`: API listener (defaults to `3000` and `0.0.0.0`, suitable for containers)
- `TGMX_ADMIN_PHONE`, `TGMX_ADMIN_PASSWORD`, `TGMX_ADMIN_NAME`: initial admin bootstrap
- `OWNER_PHONE_E164`: optional phone of the already-activated account to promote to owner at startup
- `S3_BUCKET`, `S3_REGION`, `S3_ENDPOINT`, `S3_ACCESS_KEY_ID`, `S3_SECRET_ACCESS_KEY`, `S3_FORCE_PATH_STYLE`: private media bucket
- `FCM_SERVICE_ACCOUNT_JSON`: Firebase service-account JSON in deployment secrets, never committed to Git

Apply all migrations:

```bash
npm run db:migrate
```

Create the first administrator:

```bash
npm run admin:create
```

If bootstrapping the owner, set `OWNER_PHONE_E164` to the phone of the active account and restart the API. Only the matching active account is promoted. Keep owner configuration private.

Start the development API:

```bash
npm run dev
```

## Production deployment

The `Dockerfile` in this directory builds a Node 22 production image and listens on `0.0.0.0:$PORT`. Set the platform build context/root directory to `apps/api`, configure `/readyz` as the health check, and run `npm run db:migrate:prod` as the pre-deploy migration command. The production image includes compiled migration scripts and SQL migration files; development-only TypeScript tooling is not needed at runtime.

Use `.env.example` as a variable-name reference only. Replace every placeholder in the hosting provider's secret manager; do not commit real credentials.

## Authentication

- `POST /v1/auth/login`: administrator/owner-only password login for the management panel; ordinary user accounts cannot use this route.
- `POST /v1/auth/verify-code`: consume the one-time code and receive a 15-minute access JWT and 30-day opaque refresh token.
- `POST /v1/auth/refresh`: rotate refresh token atomically; reuse of a revoked token revokes active refresh sessions.
- `POST /v1/auth/logout`: revoke a refresh session.
- `GET /v1/me`, `GET /v1/me/access`, `GET /v1/me/progression`: account, role, and progression data.
- `POST /v1/admin/users`: admin account provisioning with an administrator-assigned 8-digit activation code and configurable expiry (1–168 hours).
- `POST /v1/admin/users/:id/activation-code`: reset an account code, consume older codes, and revoke existing refresh sessions.

Phone codes are not SMS OTPs and are not Telegram login codes. The administrator enters the user's phone number and chooses the 8-digit activation code in the management panel; the user receives those credentials directly and enters them in the app. Only a keyed HMAC is stored for verification. The management-panel password endpoint rejects ordinary user roles. The Android app stores session tokens using Android Keystore encryption.

## Messaging and community

- `GET/POST /v1/conversations`: member inbox and direct/group conversation creation.
- `GET/POST /v1/conversations/:id/messages`: history and sending.
- `PATCH/DELETE /v1/conversations/:id/messages/:messageId`: sender-owned edit and soft delete.
- `POST /v1/conversations/:id/read`: read receipts.
- `PUT/GET/DELETE /v1/conversations/:id/pin`: pinned message controls.
- `POST /v1/conversations/:id/forward`: text forwarding between conversations where the user is a member.
- `GET /v1/users/:userId/presence`: privacy-scoped online/last-seen data.
- `GET /v1/realtime`: authenticated WebSocket for message and typing events.
- `/v1/me/profile`, `/v1/users/search`: profile and contact discovery.
- `/v1/channels`: create, discover, join, and manage channel posts.
- `GET /v1/messages/:messageId/reactions`: aggregate counts and whether the current member reacted with each emoji.
- `PUT /v1/messages/:messageId/reactions` with `{ "emoji": "👍" }`: add the authenticated member's reaction (idempotent).
- `DELETE /v1/messages/:messageId/reactions?emoji=👍`: remove only the authenticated member's matching reaction.

Reaction reads and writes require active conversation membership and a non-deleted message. Supported reactions are 👍 ❤️ 😂 😮 😢 🔥 👏 🎉. Add/remove operations publish `message.reaction` events to conversation members; writes are rate-limited.

The current presence store is process-local and needs a distributed adapter before multi-instance production use.

## Roles, badges, levels, Stars, and gifts

- Admins can manage user badges, events, and manual levels; owner-only endpoints appoint admins, reserve usernames, select the official channel, and issue internal Stars.
- Badges are ZXERGRAM-native labels (verified, major, official, creator), not Telegram-issued badges.
- Message activity can award XP with a 30-second per-user cooldown and a 20 XP-awarding-message daily cap. Automatic levels use `floor(sqrt(total_xp / 100)) + 1`, capped at 1000. Admins can lock a manual level, grant XP, or switch progression mode.
- TGMX Stars are internal, non-cash credits. Premium and gift ownership are platform entitlements. No real-money payment, cash-out, Fragment, or Telegram Stars integration is enabled.
- Gift acquisition, explicit selectable upgrades, transfers, and ledger/audit records are transactional. No paid random-roll mechanic is implemented.

## Notifications and scheduled workers

In-app notifications are stored in PostgreSQL. Migration 018 adds a durable push outbox. Run the workers from a trusted scheduler:

```bash
npm run events:dispatch
npm run push:dispatch
npm run media:cleanup
```

- `events:dispatch`: deliver due event reminders into the in-app inbox.
- `push:dispatch`: send queued notifications to registered FCM devices, retry transient failures, and remove invalid FCM tokens. Requires `FCM_SERVICE_ACCOUNT_JSON`. APNs delivery is not implemented.
- `media:cleanup`: remove expired pending upload objects from the private S3 bucket and mark their metadata expired.

The Android client can optionally register an FCM token when Firebase build configuration is supplied. End-to-end push requires both Android Firebase configuration and the API service account.

## Private media

Media uploads use presigned S3-compatible URLs. API authorization checks conversation membership and uploader ownership. Limits are 25 MiB per file, 1 GiB per account, and 50 upload intents per rolling 24-hour period. Upload intents expire after 15 minutes; the cleanup worker removes abandoned objects. Metadata stays in PostgreSQL; bytes stay in a private bucket.

Malware scanning, transcoding, thumbnails, CDN, moderation, and richer media retention policies remain to be implemented.

## Calls

The API supports authenticated call sessions, active-call recovery, group participant signaling, and offer/answer/ICE relay events. This is signaling only: the Android WebRTC media engine, camera/microphone call UI, TURN infrastructure, reconnect behavior, and end-to-end device testing are not yet integrated. Do not present calls as a working voice/video feature yet.

## Health checks and operations

- `GET /healthz`: process liveness.
- `GET /readyz`: PostgreSQL readiness and migration count.
- API closes gracefully on SIGINT/SIGTERM.
- Keep secrets in the deployment secret manager; never commit production credentials.
- Configure TLS termination, database backups, S3 lifecycle, monitoring, rate limits, abuse protection, and tested restore procedures before public release.

## Validation

GitHub Actions runs PostgreSQL migrations, TypeScript typecheck/build, Android debug assembly, and pinned upstream source/license checks. A successful debug APK artifact is a CI test build, not a signed release.
