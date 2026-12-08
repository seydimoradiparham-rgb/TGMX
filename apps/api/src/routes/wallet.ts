import type { FastifyPluginAsync, preHandlerHookHandler } from "fastify";
import type { Pool } from "pg";

type WalletOptions = { pool: Pool; authenticate: preHandlerHookHandler };

export const walletRoutes: FastifyPluginAsync<WalletOptions> = async (app, { pool, authenticate }) => {
  app.get<{ Querystring: { limit?: number; before?: string; beforeId?: string; action?: string } }>("/v1/admin/audit-events", {
    preHandler: authenticate,
    schema: { querystring: { type: "object", additionalProperties: false, properties: {
      limit: { type: "integer", minimum: 1, maximum: 100 },
      before: { type: "string", format: "date-time" },
      beforeId: { type: "string", format: "uuid" },
      action: { type: "string", minLength: 2, maxLength: 100 }
    } } }
  }, async (request, reply) => {
    const actor = await pool.query<{ role: string; status: string }>(
      "SELECT role, status FROM users WHERE id = $1", [request.user.sub]
    );
    if (!actor.rowCount || actor.rows[0]!.status !== "active" || !["owner", "admin"].includes(actor.rows[0]!.role)) {
      return reply.code(403).send({ error: "forbidden" });
    }
    const limit = Math.min(100, Math.max(1, request.query.limit ?? 50));
    const result = await pool.query(
      `SELECT a.id, a.action, a.subject_type AS "subjectType", a.subject_id AS "subjectId",
              a.details, a.created_at AS "createdAt",
              u.display_name AS "actorName", u.username AS "actorUsername"
       FROM audit_events a LEFT JOIN users u ON u.id = a.actor_id
       WHERE ($1::timestamptz IS NULL OR (a.created_at, a.id) < ($1::timestamptz, $2::uuid))
         AND ($3::text IS NULL OR a.action = $3)
       ORDER BY a.created_at DESC, a.id DESC LIMIT $4`,
      [request.query.before ?? null, request.query.beforeId ?? null, request.query.action ?? null, limit]
    );
    const last = result.rows[result.rows.length - 1] as { createdAt?: string; id?: string } | undefined;
    return { events: result.rows, nextBefore: last?.createdAt ?? null, nextBeforeId: last?.id ?? null };
  });

  app.get("/v1/me/access", { preHandler: authenticate }, async (request, reply) => {
    const result = await pool.query<{ role: string; status: string }>(
      "SELECT role, status FROM users WHERE id = $1", [request.user.sub]
    );
    if (!result.rowCount || result.rows[0]!.status !== "active") return reply.code(404).send({ error: "account_unavailable" });
    return { access: { role: result.rows[0]!.role, canPurchase: ["owner", "admin"].includes(result.rows[0]!.role) } };
  });

  app.get("/v1/me/stars/packages", { preHandler: authenticate }, async () => {
    const result = await pool.query(
      "SELECT id, code, title, amount, price_minor, currency FROM stars_packages WHERE is_active = true ORDER BY amount ASC"
    );
    return { packages: result.rows };
  });

  app.post<{ Body: { code: string; title: string; amount: number; priceMinor: number } }>("/v1/admin/stars/packages", {
    preHandler: authenticate,
    schema: { body: { type: "object", additionalProperties: false, required: ["code", "title", "amount", "priceMinor"], properties: {
      code: { type: "string", pattern: "^[a-z0-9_]{2,48}$" },
      title: { type: "string", minLength: 1, maxLength: 80 },
      amount: { type: "integer", minimum: 1, maximum: 1000000000 },
      priceMinor: { type: "integer", minimum: 0, maximum: 1000000000 }
    } } }
  }, async (request, reply) => {
    const actor = await pool.query<{ role: string; status: string }>(
      "SELECT role, status FROM users WHERE id = $1", [request.user.sub]
    );
    if (!actor.rowCount || actor.rows[0]!.status !== "active" || !["owner", "admin"].includes(actor.rows[0]!.role)) {
      return reply.code(403).send({ error: "forbidden" });
    }
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const result = await client.query(
        "INSERT INTO stars_packages(code, title, amount, price_minor, currency, created_by) VALUES ($1, $2, $3, $4, 'USD', $5) RETURNING id, code, title, amount, price_minor, currency, is_active",
        [request.body.code, request.body.title, request.body.amount, request.body.priceMinor, request.user.sub]
      );
      await client.query(
        "INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'stars.package_created', 'stars_package', $2, jsonb_build_object('code', $3, 'amount', $4, 'priceMinor', $5))",
        [request.user.sub, result.rows[0]!.id, request.body.code, request.body.amount, request.body.priceMinor]
      );
      await client.query("COMMIT");
      return reply.code(201).send({ package: result.rows[0] });
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Stars package creation failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  });

  app.post<{ Body: { code: string; title: string; description?: string; priceMinor: number; durationDays: number; features?: string[] } }>("/v1/admin/premium/plans", {
    preHandler: authenticate,
    schema: { body: { type: "object", additionalProperties: false, required: ["code", "title", "priceMinor", "durationDays"], properties: {
      code: { type: "string", pattern: "^[a-z0-9_]{2,48}$" },
      title: { type: "string", minLength: 1, maxLength: 80 },
      description: { type: "string", maxLength: 1000 },
      priceMinor: { type: "integer", minimum: 0, maximum: 1000000000 },
      durationDays: { type: "integer", minimum: 1, maximum: 3650 },
      features: { type: "array", maxItems: 30, items: { type: "string", maxLength: 160 } }
    } } }
  }, async (request, reply) => {
    const actor = await pool.query<{ role: string; status: string }>(
      "SELECT role, status FROM users WHERE id = $1", [request.user.sub]
    );
    if (!actor.rowCount || actor.rows[0]!.status !== "active" || !["owner", "admin"].includes(actor.rows[0]!.role)) {
      return reply.code(403).send({ error: "forbidden" });
    }
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const result = await client.query(
        "INSERT INTO premium_plans(code, title, description, price_minor, currency, duration_days, features) VALUES ($1, $2, $3, $4, 'USD', $5, $6::jsonb) RETURNING id, code, title, description, price_minor, currency, duration_days, features, is_active",
        [request.body.code, request.body.title, request.body.description ?? "", request.body.priceMinor, request.body.durationDays, JSON.stringify(request.body.features ?? [])]
      );
      await client.query(
        "INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'premium.plan_created', 'premium_plan', $2, jsonb_build_object('code', $3, 'durationDays', $4, 'priceMinor', $5))",
        [request.user.sub, result.rows[0]!.id, request.body.code, request.body.durationDays, request.body.priceMinor]
      );
      await client.query("COMMIT");
      return reply.code(201).send({ plan: result.rows[0] });
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Premium plan creation failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  });

  app.get("/v1/admin/stars/packages", { preHandler: authenticate }, async (request, reply) => {
    const actor = await pool.query<{ role: string; status: string }>(
      "SELECT role, status FROM users WHERE id = $1", [request.user.sub]
    );
    if (!actor.rowCount || actor.rows[0]!.status !== "active" || !["owner", "admin"].includes(actor.rows[0]!.role)) {
      return reply.code(403).send({ error: "forbidden" });
    }
    const result = await pool.query(
      "SELECT id, code, title, amount, price_minor, currency, is_active FROM stars_packages ORDER BY amount ASC"
    );
    return { packages: result.rows };
  });

  app.patch<{ Params: { id: string }; Body: { title?: string; amount?: number; priceMinor?: number; isActive?: boolean } }>("/v1/admin/stars/packages/:id", {
    preHandler: authenticate,
    schema: { params: { type: "object", required: ["id"], properties: { id: { type: "string", format: "uuid" } } },
      body: { type: "object", additionalProperties: false, minProperties: 1, properties: {
        title: { type: "string", minLength: 1, maxLength: 80 },
        amount: { type: "integer", minimum: 1, maximum: 1000000000 },
        priceMinor: { type: "integer", minimum: 0, maximum: 1000000000 },
        isActive: { type: "boolean" }
      } } }
  }, async (request, reply) => {
    const actor = await pool.query<{ role: string; status: string }>("SELECT role, status FROM users WHERE id = $1", [request.user.sub]);
    if (!actor.rowCount || actor.rows[0]!.status !== "active" || !["owner", "admin"].includes(actor.rows[0]!.role)) return reply.code(403).send({ error: "forbidden" });
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const result = await client.query(
        `UPDATE stars_packages SET title = COALESCE($2, title), amount = COALESCE($3, amount),
         price_minor = COALESCE($4, price_minor), is_active = COALESCE($5, is_active), updated_at = now()
         WHERE id = $1 RETURNING id, code, title, amount, price_minor, currency, is_active`,
        [request.params.id, request.body.title?.trim() ?? null, request.body.amount ?? null, request.body.priceMinor ?? null, request.body.isActive ?? null]
      );
      if (!result.rowCount) {
        await client.query("ROLLBACK");
        return reply.code(404).send({ error: "stars_package_not_found" });
      }
      await client.query(
        "INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'stars.package_updated', 'stars_package', $2, $3::jsonb)",
        [request.user.sub, request.params.id, JSON.stringify(request.body)]
      );
      await client.query("COMMIT");
      return { package: result.rows[0] };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Stars package update failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  });

  app.get("/v1/admin/premium/plans", { preHandler: authenticate }, async (request, reply) => {
    const actor = await pool.query<{ role: string; status: string }>("SELECT role, status FROM users WHERE id = $1", [request.user.sub]);
    if (!actor.rowCount || actor.rows[0]!.status !== "active" || !["owner", "admin"].includes(actor.rows[0]!.role)) return reply.code(403).send({ error: "forbidden" });
    const result = await pool.query("SELECT id, code, title, description, price_minor, currency, duration_days, features, is_active FROM premium_plans ORDER BY price_minor");
    return { plans: result.rows };
  });

  app.patch<{ Params: { id: string }; Body: { title?: string; description?: string; priceMinor?: number; durationDays?: number; features?: string[]; isActive?: boolean } }>("/v1/admin/premium/plans/:id", {
    preHandler: authenticate,
    schema: { params: { type: "object", required: ["id"], properties: { id: { type: "string", format: "uuid" } } },
      body: { type: "object", additionalProperties: false, minProperties: 1, properties: {
        title: { type: "string", minLength: 1, maxLength: 80 },
        description: { type: "string", maxLength: 1000 },
        priceMinor: { type: "integer", minimum: 0, maximum: 1000000000 },
        durationDays: { type: "integer", minimum: 1, maximum: 3650 },
        features: { type: "array", maxItems: 30, items: { type: "string", maxLength: 160 } },
        isActive: { type: "boolean" }
      } } }
  }, async (request, reply) => {
    const actor = await pool.query<{ role: string; status: string }>("SELECT role, status FROM users WHERE id = $1", [request.user.sub]);
    if (!actor.rowCount || actor.rows[0]!.status !== "active" || !["owner", "admin"].includes(actor.rows[0]!.role)) return reply.code(403).send({ error: "forbidden" });
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const result = await client.query(
        `UPDATE premium_plans SET title = COALESCE($2, title), description = COALESCE($3, description),
         price_minor = COALESCE($4, price_minor), duration_days = COALESCE($5, duration_days),
         features = COALESCE($6::jsonb, features), is_active = COALESCE($7, is_active), updated_at = now()
         WHERE id = $1 RETURNING id, code, title, description, price_minor, currency, duration_days, features, is_active`,
        [request.params.id, request.body.title?.trim() ?? null, request.body.description ?? null, request.body.priceMinor ?? null,
         request.body.durationDays ?? null, request.body.features ? JSON.stringify(request.body.features) : null, request.body.isActive ?? null]
      );
      if (!result.rowCount) {
        await client.query("ROLLBACK");
        return reply.code(404).send({ error: "premium_plan_not_found" });
      }
      await client.query(
        "INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'premium.plan_updated', 'premium_plan', $2, $3::jsonb)",
        [request.user.sub, request.params.id, JSON.stringify(request.body)]
      );
      await client.query("COMMIT");
      return { plan: result.rows[0] };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Premium plan update failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  });

  app.post<{ Body: { packageId: string; idempotencyKey: string } }>("/v1/me/stars/purchase", {
    preHandler: authenticate,
    config: { rateLimit: { max: 20, timeWindow: "1 hour" } },
    schema: { body: { type: "object", additionalProperties: false, required: ["packageId", "idempotencyKey"], properties: {
      packageId: { type: "string", format: "uuid" },
      idempotencyKey: { type: "string", format: "uuid" }
    } } }
  }, async (request, reply) => {
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const actor = await client.query<{ role: string; status: string }>(
        "SELECT role, status FROM users WHERE id = $1 FOR UPDATE", [request.user.sub]
      );
      if (!actor.rowCount || actor.rows[0]!.status !== "active") {
        await client.query("ROLLBACK"); return reply.code(403).send({ error: "account_unavailable" });
      }
      if (!["owner", "admin"].includes(actor.rows[0]!.role)) {
        await client.query("ROLLBACK"); return reply.code(403).send({ error: "purchase_unavailable_for_members" });
      }
      const prior = await client.query<{ delta: string; balance_after: string; package_id: string | null }>(
        "SELECT delta, balance_after, package_id FROM stars_ledger WHERE user_id = $1 AND idempotency_key = $2",
        [request.user.sub, request.body.idempotencyKey]
      );
      if (prior.rowCount) {
        if (prior.rows[0]!.package_id !== request.body.packageId) {
          await client.query("ROLLBACK");
          return reply.code(409).send({ error: "idempotency_key_reused" });
        }
        await client.query("COMMIT");
        return { granted: prior.rows[0]!.delta, balance: prior.rows[0]!.balance_after, replayed: true };
      }
      const selectedPackage = await client.query<{ amount: string; title: string }>(
        "SELECT amount, title FROM stars_packages WHERE id = $1 AND is_active = true FOR SHARE",
        [request.body.packageId]
      );
      if (!selectedPackage.rowCount) {
        await client.query("ROLLBACK"); return reply.code(404).send({ error: "stars_package_not_found" });
      }
      const amount = Number(selectedPackage.rows[0]!.amount);
      await client.query("INSERT INTO stars_wallets(user_id) VALUES ($1) ON CONFLICT DO NOTHING", [request.user.sub]);
      const wallet = await client.query<{ balance: string }>(
        "UPDATE stars_wallets SET balance = balance + $2, updated_at = now() WHERE user_id = $1 RETURNING balance",
        [request.user.sub, amount]
      );
      await client.query(
        "INSERT INTO stars_ledger(user_id, actor_id, delta, balance_after, reason, idempotency_key, package_id) VALUES ($1, $1, $2, $3, $4, $5, $6)",
        [request.user.sub, amount, wallet.rows[0]!.balance, "Privileged in-app Stars package: " + selectedPackage.rows[0]!.title, request.body.idempotencyKey, request.body.packageId]
      );
      await client.query(
        "INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'stars.privileged_purchase_granted', 'user', $1, jsonb_build_object('packageId', $2, 'packageTitle', $3, 'amount', $4, 'balanceAfter', $5))",
        [request.user.sub, request.body.packageId, selectedPackage.rows[0]!.title, amount, wallet.rows[0]!.balance]
      );
      await client.query("COMMIT");
      return reply.code(201).send({ granted: amount, balance: wallet.rows[0]!.balance, replayed: false });
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Privileged Stars grant failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  });

  app.post<{ Body: { planId: string; idempotencyKey: string } }>("/v1/me/premium/purchase", {
    preHandler: authenticate,
    config: { rateLimit: { max: 10, timeWindow: "1 hour" } },
    schema: { body: { type: "object", additionalProperties: false, required: ["planId", "idempotencyKey"], properties: {
      planId: { type: "string", format: "uuid" }, idempotencyKey: { type: "string", format: "uuid" }
    } } }
  }, async (request, reply) => {
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const actor = await client.query<{ role: string; status: string }>(
        "SELECT role, status FROM users WHERE id = $1 FOR UPDATE", [request.user.sub]
      );
      if (!actor.rowCount || actor.rows[0]!.status !== "active") {
        await client.query("ROLLBACK"); return reply.code(403).send({ error: "account_unavailable" });
      }
      if (!["owner", "admin"].includes(actor.rows[0]!.role)) {
        await client.query("ROLLBACK"); return reply.code(403).send({ error: "purchase_unavailable_for_members" });
      }
      const prior = await client.query<{ plan_id: string; subscription_id: string | null }>(
        "SELECT plan_id, subscription_id FROM premium_grant_requests WHERE user_id = $1 AND idempotency_key = $2",
        [request.user.sub, request.body.idempotencyKey]
      );
      if (prior.rowCount) {
        if (prior.rows[0]!.plan_id !== request.body.planId) {
          await client.query("ROLLBACK");
          return reply.code(409).send({ error: "idempotency_key_reused" });
        }
        await client.query("COMMIT");
        return { subscriptionId: prior.rows[0]!.subscription_id, replayed: true };
      }
      const plan = await client.query<{ id: string; duration_days: number }>(
        "SELECT id, duration_days FROM premium_plans WHERE id = $1 AND is_active = true FOR SHARE",
        [request.body.planId]
      );
      if (!plan.rowCount) {
        await client.query("ROLLBACK"); return reply.code(404).send({ error: "premium_plan_not_found" });
      }
      await client.query(
        "UPDATE premium_subscriptions SET status = 'expired' WHERE user_id = $1 AND status = 'active' AND ends_at <= now()",
        [request.user.sub]
      );
      const active = await client.query(
        "SELECT id FROM premium_subscriptions WHERE user_id = $1 AND status = 'active' AND ends_at > now() FOR UPDATE",
        [request.user.sub]
      );
      if (active.rowCount) {
        await client.query("ROLLBACK"); return reply.code(409).send({ error: "premium_already_active" });
      }
      const subscription = await client.query<{ id: string; ends_at: string }>(
        "INSERT INTO premium_subscriptions(user_id, plan_id, starts_at, ends_at, status, granted_by) VALUES ($1, $2, now(), now() + ($3::integer * interval '1 day'), 'active', $1) RETURNING id, ends_at",
        [request.user.sub, plan.rows[0]!.id, plan.rows[0]!.duration_days]
      );
      await client.query(
        "INSERT INTO premium_grant_requests(user_id, plan_id, idempotency_key, subscription_id) VALUES ($1, $2, $3, $4)",
        [request.user.sub, plan.rows[0]!.id, request.body.idempotencyKey, subscription.rows[0]!.id]
      );
      await client.query(
        "INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'premium.privileged_purchase_granted', 'premium_subscription', $2, jsonb_build_object('planId', $3, 'endsAt', $4))",
        [request.user.sub, subscription.rows[0]!.id, plan.rows[0]!.id, subscription.rows[0]!.ends_at]
      );
      await client.query("COMMIT");
      return reply.code(201).send({ subscriptionId: subscription.rows[0]!.id, endsAt: subscription.rows[0]!.ends_at, replayed: false });
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Privileged Premium grant failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  });
};
