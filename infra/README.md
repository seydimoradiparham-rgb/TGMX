# ZXERGRAM / TGMX API deployment (Docker Compose)

This is a small self-hosted **test/staging** deployment for the existing TGMX API and PostgreSQL database. It is not a production security review or a public deployment recipe.

## 1. Prepare secrets

Copy the root `.env.example` values into a private root `.env` file, then set:

- `POSTGRES_PASSWORD`: a long random URL-safe password (letters, digits, hyphens, underscores).
- `JWT_SECRET`: a separate random secret with at least 32 bytes.
- Keep both values out of Git and screenshots.

The Compose file binds the API only to `127.0.0.1:3000`. Put a properly configured HTTPS reverse proxy in front of it before remote Android devices connect. Do not expose port 3000 directly to the internet.

## 2. Start

From the repository root:

```bash
docker compose --env-file .env -f infra/docker-compose.yml up -d --build
docker compose --env-file .env -f infra/docker-compose.yml ps
docker compose --env-file .env -f infra/docker-compose.yml logs -f api
```

The API container waits for PostgreSQL, applies numbered SQL migrations, then starts the Fastify service. The database is stored in the named `tgmx-postgres` volume.

## 3. Check health

```bash
curl http://127.0.0.1:3000/health
curl http://127.0.0.1:3000/ready
```

Create the first administrator using the documented one-time `npm run admin:create` command from a secure Node.js environment with the same database connection. Do not put an administrator password in a committed file.

## 4. Android client

Set the Android Gradle property `TGMX_API_BASE_URL` to the HTTPS origin of the reverse proxy, for example:

```properties
TGMX_API_BASE_URL=https://api.your-domain.example
```

The app intentionally rejects plain HTTP URLs. The local Compose prototype can be built independently; a physical phone cannot use its own `127.0.0.1` to reach a server running on another computer.

## 5. Before production

Still required: TLS/reverse-proxy hardening, firewall rules, backups and restore drills, refresh-token rotation, durable realtime delivery, media object storage, push delivery, rate-limit storage shared across instances, monitoring, privacy/retention policy, security review, and signed Android release builds. The current WebSocket fan-out is process-local and is not horizontally scalable.
