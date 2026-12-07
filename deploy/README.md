# ZXERGRAM deployment

This Compose stack runs PostgreSQL, private MinIO media storage, the Fastify API, and a Caddy HTTPS reverse proxy serving the admin panel on the same origin.

## Before starting

1. Point a domain's DNS A/AAAA records at the server.
2. Install Docker Engine and the Docker Compose plugin.
3. Copy `.env.example` to `.env` and set strong unique secrets. Replace every placeholder, including the PostgreSQL and MinIO credentials:
   - `ZXERGRAM_DOMAIN`: public domain only, no scheme or path.
   - `POSTGRES_PASSWORD`: alphanumeric password (URI-safe).
   - `MINIO_ROOT_USER` and `MINIO_ROOT_PASSWORD`: private storage credentials.
   - `JWT_SECRET`: at least 32 random bytes.
   - `TGMX_ADMIN_PHONE` and `TGMX_ADMIN_PASSWORD`: first admin account.
   - `OWNER_PHONE_E164`: optional phone of the activated account to promote to owner.
4. Keep `.env` private and never commit it.

## Start

From repository root:

```bash
docker compose up -d --build
docker compose ps
docker compose logs -f api
```

Caddy obtains and renews HTTPS certificates automatically when the domain resolves to this server and ports 80/443 are reachable. The API and admin panel share the same origin:

- API: `https://YOUR_DOMAIN/`
- Admin panel: `https://YOUR_DOMAIN/admin/`
- Readiness: `https://YOUR_DOMAIN/readyz`

The one-shot `admin-bootstrap` service applies database migrations and idempotently creates the initial administrator if it does not already exist. Its password is not passed to the long-running API service. The API also rechecks migrations on startup. Set `OWNER_PHONE_E164` only after that account has been activated.

## Scheduled jobs

Run these commands periodically from a trusted scheduler inside the API container:

```bash
docker compose exec -T api npm run events:dispatch
docker compose exec -T api npm run push:dispatch
docker compose exec -T api npm run media:cleanup
```

- Event reminders and abandoned media cleanup can run every minute.
- FCM delivery can run every minute after `FCM_SERVICE_ACCOUNT_JSON` has been configured.
- The FCM worker handles FCM tokens only; APNs delivery is not part of this deployment.

## Android configuration

Install the debug APK, enter the HTTPS API URL in the sign-in screen, then request a ZXERGRAM activation code. The admin retrieves the one-time code from the panel and privately relays it to the matching account owner.

For Android FCM registration, build with `FIREBASE_API_KEY`, `FIREBASE_APP_ID`, `FIREBASE_PROJECT_ID`, and `FIREBASE_SENDER_ID` Gradle environment variables. The app can still be used without FCM; in-app notifications remain available.

## Backups and operations

Back up PostgreSQL and the MinIO volume independently. Test restores. Configure host firewall rules, unattended security updates, disk monitoring, log rotation, object lifecycle policies, and external uptime monitoring. Do not expose PostgreSQL or MinIO directly to the public internet.

A Compose deployment does not by itself make the messenger production-ready. Full WebRTC calls, APNs delivery, media scanning/transcoding, distributed presence, offline sync, and release signing remain separate work.
