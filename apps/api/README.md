# TGMX API

## Requirements

- Node.js 20+
- PostgreSQL 15+

## Run locally

From `apps/api`:

```bash
npm install
```

Copy the repository root `.env.example` to `.env` and set `DATABASE_URL`.

```bash
npm run dev
```

The service listens on `http://127.0.0.1:3000` by default.

- `GET /health` checks that the process is responding.
- `GET /ready` checks database connectivity.

## Database

Apply `db/migrations/001_initial.sql` to a development database using your preferred PostgreSQL migration workflow. A versioned migration runner will be added before production deployment.

This is an early foundation, not a production-ready public API. Authentication, rate limiting, request validation, CORS policy, and WebSocket authorization must be implemented and tested before exposing it to the internet.
