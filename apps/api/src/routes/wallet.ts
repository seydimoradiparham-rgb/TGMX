import type { FastifyPluginAsync, preHandlerHookHandler } from "fastify";
import type { Pool } from "pg";

type WalletOptions = { pool: Pool; authenticate: preHandlerHookHandler };

export const walletRoutes: FastifyPluginAsync<WalletOptions> = async (app, { pool, authenticate }) => {
  app.get("/v1/me/access", { preHandler: authenticate }, async (request, reply) => {
    const result = await pool.query<{ role: string; status: string }>(
      "SELECT role, status FROM users WHERE id = $1", [request.user.sub]
    );
    if (!result.rowCount || result.rows[0]!.status !== "active") return reply.code(404).send({ error: "account_unavailable" });
    return { access: { role: result.rows[0]!.role, canPurchase: ["owner", "admin"].includes(result.rows[0]!.role) } };
  });

  app.post<{ Body: { amount: number; idempotencyKey: string } }>("/v1/me/stars/purchase", {
    preHandler: authenticate,
    config: { rateLimit: { max: 20, timeWindow: "1 hour" } },
    schema: { body: { type: "object", additionalProperties: false, required: ["amount", "idempotencyKey"], properties: {
      amount: { type: "integer", minimum: 1, maximum: 1000000000 },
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
      const prior = await client.query(
        "SELECT delta, balance_after FROM stars_ledger WHERE user_id = $1 AND idempotency_key = $2",
        [request.user.sub, request.body.idempotencyKey]
      );
      if (prior.rowCount) {
        await client.query("COMMIT");
        return { granted: prior.rows[0]!.delta, balance: prior.rows[0]!.balance_after, replayed: true };
      }
      await client.query("INSERT INTO stars_wallets(user_id) VALUES ($1) ON CONFLICT DO NOTHING", [request.user.sub]);
      const wallet = await client.query<{ balance: string }>(
        "UPDATE stars_wallets SET balance = balance + $2, updated_at = now() WHERE user_id = $1 RETURNING balance",
        [request.user.sub, request.body.amount]
      );
      await client.query(
        "INSERT INTO stars_ledger(user_id, actor_id, delta, balance_after, reason, idempotency_key) VALUES ($1, $1, $2, $3, $4, $5)",
        [request.user.sub, request.body.amount, wallet.rows[0]!.balance, "Privileged in-app Stars grant", request.body.idempotencyKey]
      );
      await client.query(
        "INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'stars.privileged_purchase_granted', 'user', $1, jsonb_build_object('amount', $2, 'balanceAfter', $3))",
        [request.user.sub, request.body.amount, wallet.rows[0]!.balance]
      );
      await client.query("COMMIT");
      return reply.code(201).send({ granted: request.body.amount, balance: wallet.rows[0]!.balance, replayed: false });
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
      const prior = await client.query(
        "SELECT subscription_id FROM premium_grant_requests WHERE user_id = $1 AND idempotency_key = $2",
        [request.user.sub, request.body.idempotencyKey]
      );
      if (prior.rowCount) {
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
