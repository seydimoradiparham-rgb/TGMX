import type { FastifyPluginAsync, preHandlerHookHandler } from "fastify";
import type { Pool } from "pg";

type GiftRoutesOptions = {
  pool: Pool;
  authenticate: preHandlerHookHandler;
  requireAdmin: preHandlerHookHandler;
};

export const giftRoutes: FastifyPluginAsync<GiftRoutesOptions> = async (app, options) => {
  const { pool, authenticate, requireAdmin } = options;

  app.get("/v1/gifts/catalog", { preHandler: authenticate }, async () => {
    const result = await pool.query(
      `SELECT id, code, title, description, artwork_key AS "artworkKey",
              acquisition_price_stars AS "acquisitionPriceStars", currency
       FROM gift_types WHERE is_active = true ORDER BY created_at DESC`
    );
    return { gifts: result.rows };
  });

  app.get("/v1/me/gifts", { preHandler: authenticate }, async (request) => {
    const result = await pool.query(
      `SELECT ug.id, ug.serial_number AS "serialNumber", ug.status,
              ug.model_key AS model, ug.backdrop_key AS backdrop, ug.symbol_key AS symbol,
              ug.acquired_at AS "acquiredAt",
              gt.id AS "giftTypeId", gt.code, gt.title, gt.artwork_key AS "artworkKey"
       FROM user_gifts ug JOIN gift_types gt ON gt.id = ug.gift_type_id
       WHERE ug.owner_id = $1 AND ug.status = 'active'
       ORDER BY ug.acquired_at DESC LIMIT 200`,
      [request.user.sub]
    );
    return { gifts: result.rows };
  });

  app.post<{ Params: { giftTypeId: string }; Body: { idempotencyKey: string } }>(
    "/v1/gifts/:giftTypeId/acquire",
    {
      preHandler: authenticate,
      config: { rateLimit: { max: 5, timeWindow: "1 hour" } },
      schema: { params: { type: "object", required: ["giftTypeId"], properties: { giftTypeId: { type: "string", format: "uuid" } } },
        body: { type: "object", additionalProperties: false, required: ["idempotencyKey"], properties: { idempotencyKey: { type: "string", format: "uuid" } } } }
    },
    async (request, reply) => {
      const client = await pool.connect();
      try {
        await client.query("BEGIN");
        const prior = await client.query(
          "SELECT id, user_gift_id FROM gift_transactions WHERE user_id = $1 AND idempotency_key = $2",
          [request.user.sub, request.body.idempotencyKey]
        );
        if (prior.rowCount) {
          await client.query("COMMIT");
          return { transactionId: prior.rows[0]!.id, giftId: prior.rows[0]!.user_gift_id, replayed: true };
        }
        const catalog = await client.query<{ id: string; acquisition_price_stars: string }>(
          "SELECT id, acquisition_price_stars FROM gift_types WHERE id = $1 AND is_active = true FOR UPDATE",
          [request.params.giftTypeId]
        );
        const type = catalog.rows[0];
        if (!type) { await client.query("ROLLBACK"); return reply.code(404).send({ error: "gift_not_found" }); }
        const price = BigInt(type.acquisition_price_stars);
        const privileges = await client.query<{ stars_unlimited: boolean }>(
          "SELECT stars_unlimited FROM users WHERE id = $1 AND status = 'active'",
          [request.user.sub]
        );
        const unlimited = privileges.rows[0]?.stars_unlimited === true;
        await client.query("INSERT INTO stars_wallets(user_id) VALUES ($1) ON CONFLICT DO NOTHING", [request.user.sub]);
        let balanceAfter = "0";
        if (unlimited) {
          const wallet = await client.query<{ balance: string }>(
            "SELECT balance FROM stars_wallets WHERE user_id = $1",
            [request.user.sub]
          );
          balanceAfter = wallet.rows[0]?.balance ?? "0";
        } else {
          const wallet = await client.query<{ balance: string }>(
            "UPDATE stars_wallets SET balance = balance - $2, updated_at = now() WHERE user_id = $1 AND balance >= $2 RETURNING balance",
            [request.user.sub, price.toString()]
          );
          if (!wallet.rowCount) { await client.query("ROLLBACK"); return reply.code(409).send({ error: "insufficient_stars_balance" }); }
          balanceAfter = wallet.rows[0]!.balance;
        }
        const chargedPrice = unlimited ? 0n : price;
        const owned = await client.query<{ id: string }>(
          "INSERT INTO user_gifts(owner_id, gift_type_id, acquired_price_stars) VALUES ($1, $2, $3) RETURNING id",
          [request.user.sub, type.id, chargedPrice.toString()]
        );
        const tx = await client.query<{ id: string }>(
          "INSERT INTO gift_transactions(user_gift_id, gift_type_id, user_id, actor_id, action, amount_stars, idempotency_key) VALUES ($1, $2, $3, $3, 'acquire', $4, $5) RETURNING id",
          [owned.rows[0]!.id, type.id, request.user.sub, chargedPrice.toString(), request.body.idempotencyKey]
        );
        if (chargedPrice > 0n) await client.query(
          "INSERT INTO stars_ledger(user_id, actor_id, delta, balance_after, reason) VALUES ($1, $1, $2, $3, $4)",
          [request.user.sub, (-chargedPrice).toString(), balanceAfter, "TGMX gift acquisition"]
        );
        await client.query(
          "INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'gift.acquired', 'user_gift', $2, jsonb_build_object('giftTypeId', $3, 'amountStars', $4, 'unlimitedStars', $5))",
          [request.user.sub, owned.rows[0]!.id, type.id, chargedPrice.toString(), unlimited]
        );
        await client.query("COMMIT");
        return reply.code(201).send({ transactionId: tx.rows[0]!.id, giftId: owned.rows[0]!.id, balance: balanceAfter, unlimitedStars: unlimited });
      } catch (error) {
        await client.query("ROLLBACK").catch(() => undefined);
        request.log.error({ err: error }, "Gift acquisition failed");
        return reply.code(500).send({ error: "internal_error" });
      } finally { client.release(); }
    }
  );

  app.get<{ Params: { giftId: string } }>(
    "/v1/me/gifts/:giftId/upgrades",
    { preHandler: authenticate, schema: { params: { type: "object", required: ["giftId"], properties: { giftId: { type: "string", format: "uuid" } } } } },
    async (request, reply) => {
      const owned = await pool.query<{ id: string; gift_type_id: string; upgraded_at: string | null }>(
        "SELECT id, gift_type_id, upgraded_at FROM user_gifts WHERE id = $1 AND owner_id = $2 AND status = 'active'",
        [request.params.giftId, request.user.sub]
      );
      if (!owned.rowCount) return reply.code(404).send({ error: "gift_not_found" });
      if (owned.rows[0]!.upgraded_at) return { giftId: request.params.giftId, canUpgrade: false, upgrades: [] };
      const result = await pool.query(
        `SELECT id, code, title, description, model_key AS model,
                backdrop_key AS backdrop, symbol_key AS symbol,
                preview_artwork_key AS "previewArtworkKey",
                upgrade_price_stars AS "upgradePriceStars"
         FROM gift_upgrade_options
         WHERE gift_type_id = $1 AND is_active = true
         ORDER BY sort_order, upgrade_price_stars, title`,
        [owned.rows[0]!.gift_type_id]
      );
      return { giftId: request.params.giftId, canUpgrade: true, upgrades: result.rows, outcomePolicy: "explicit_selection_no_random_roll" };
    }
  );

  app.post<{ Params: { giftId: string }; Body: { optionId: string; idempotencyKey: string } }>(
    "/v1/me/gifts/:giftId/upgrades",
    {
      preHandler: authenticate,
      config: { rateLimit: { max: 10, timeWindow: "1 hour" } },
      schema: {
        params: { type: "object", required: ["giftId"], properties: { giftId: { type: "string", format: "uuid" } } },
        body: { type: "object", additionalProperties: false, required: ["optionId", "idempotencyKey"], properties: {
          optionId: { type: "string", format: "uuid" }, idempotencyKey: { type: "string", format: "uuid" }
        } }
      }
    },
    async (request, reply) => {
      const client = await pool.connect();
      try {
        await client.query("BEGIN");
        const prior = await client.query(
          "SELECT id, user_gift_id FROM gift_transactions WHERE user_id = $1 AND idempotency_key = $2",
          [request.user.sub, request.body.idempotencyKey]
        );
        if (prior.rowCount) {
          await client.query("COMMIT");
          return { transactionId: prior.rows[0]!.id, giftId: prior.rows[0]!.user_gift_id, replayed: true };
        }
        const owned = await client.query<{ id: string; gift_type_id: string; current_option_id: string | null; upgraded_at: string | null }>(
          "SELECT id, gift_type_id, current_option_id, upgraded_at FROM user_gifts WHERE id = $1 AND owner_id = $2 AND status = 'active' FOR UPDATE",
          [request.params.giftId, request.user.sub]
        );
        if (!owned.rowCount) { await client.query("ROLLBACK"); return reply.code(404).send({ error: "gift_not_found" }); }
        if (owned.rows[0]!.upgraded_at) { await client.query("ROLLBACK"); return reply.code(409).send({ error: "gift_already_upgraded" }); }
        const option = await client.query<{ id: string; gift_type_id: string; model_key: string; backdrop_key: string; symbol_key: string; upgrade_price_stars: string }>(
          "SELECT id, gift_type_id, model_key, backdrop_key, symbol_key, upgrade_price_stars FROM gift_upgrade_options WHERE id = $1 AND gift_type_id = $2 AND is_active = true FOR SHARE",
          [request.body.optionId, owned.rows[0]!.gift_type_id]
        );
        if (!option.rowCount) { await client.query("ROLLBACK"); return reply.code(400).send({ error: "upgrade_option_unavailable" }); }
        const selected = option.rows[0]!;
        const price = BigInt(selected.upgrade_price_stars);
        const privileges = await client.query<{ stars_unlimited: boolean }>(
          "SELECT stars_unlimited FROM users WHERE id = $1 AND status = 'active'", [request.user.sub]
        );
        const unlimited = privileges.rows[0]?.stars_unlimited === true;
        await client.query("INSERT INTO stars_wallets(user_id) VALUES ($1) ON CONFLICT DO NOTHING", [request.user.sub]);
        let balanceAfter = "0";
        if (unlimited) {
          const wallet = await client.query<{ balance: string }>("SELECT balance FROM stars_wallets WHERE user_id = $1", [request.user.sub]);
          balanceAfter = wallet.rows[0]?.balance ?? "0";
        } else {
          const wallet = await client.query<{ balance: string }>(
            "UPDATE stars_wallets SET balance = balance - $2, updated_at = now() WHERE user_id = $1 AND balance >= $2 RETURNING balance",
            [request.user.sub, price.toString()]
          );
          if (!wallet.rowCount) { await client.query("ROLLBACK"); return reply.code(409).send({ error: "insufficient_stars_balance" }); }
          balanceAfter = wallet.rows[0]!.balance;
        }
        const chargedPrice = unlimited ? 0n : price;
        await client.query(
          "UPDATE user_gifts SET model_key = $2, backdrop_key = $3, symbol_key = $4, current_option_id = $5, upgraded_at = now(), updated_at = now() WHERE id = $1",
          [request.params.giftId, selected.model_key, selected.backdrop_key, selected.symbol_key, selected.id]
        );
        const tx = await client.query<{ id: string }>(
          "INSERT INTO gift_transactions(user_gift_id, gift_type_id, user_id, actor_id, action, amount_stars, idempotency_key, from_option_id, to_option_id, details) VALUES ($1, $2, $3, $3, 'upgrade', $4, $5, $6, $7, jsonb_build_object('model', $8, 'backdrop', $9, 'symbol', $10)) RETURNING id",
          [request.params.giftId, selected.gift_type_id, request.user.sub, chargedPrice.toString(), request.body.idempotencyKey, owned.rows[0]!.current_option_id, selected.id, selected.model_key, selected.backdrop_key, selected.symbol_key]
        );
        if (chargedPrice > 0n) await client.query(
          "INSERT INTO stars_ledger(user_id, actor_id, delta, balance_after, reason) VALUES ($1, $1, $2, $3, $4)",
          [request.user.sub, (-chargedPrice).toString(), balanceAfter, "TGMX gift upgrade"]
        );
        await client.query(
          "INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'gift.upgraded', 'user_gift', $2, jsonb_build_object('optionId', $3, 'amountStars', $4, 'unlimitedStars', $5))",
          [request.user.sub, request.params.giftId, selected.id, chargedPrice.toString(), unlimited]
        );
        await client.query("COMMIT");
        return reply.code(201).send({
          transactionId: tx.rows[0]!.id, giftId: request.params.giftId,
          result: { model: selected.model_key, backdrop: selected.backdrop_key, symbol: selected.symbol_key },
          balance: balanceAfter, unlimitedStars: unlimited, animation: { type: "collectible_reveal", skippable: true }
        });
      } catch (error) {
        await client.query("ROLLBACK").catch(() => undefined);
        request.log.error({ err: error }, "Gift upgrade failed");
        return reply.code(500).send({ error: "internal_error" });
      } finally { client.release(); }
    }
  );

  app.post<{ Body: { code: string; title: string; description?: string; artworkKey?: string; acquisitionPriceStars?: number } }>(
    "/v1/admin/gift-types",
    {
      preHandler: requireAdmin,
      schema: { body: { type: "object", additionalProperties: false, required: ["code", "title"], properties: {
        code: { type: "string", pattern: "^[a-z0-9_]{2,48}$" }, title: { type: "string", minLength: 1, maxLength: 80 },
        description: { type: "string", maxLength: 500 }, artworkKey: { type: "string", maxLength: 160 },
        acquisitionPriceStars: { type: "integer", minimum: 0, maximum: 1000000000 }
      } } }
    },
    async (request, reply) => {
      try {
        const result = await pool.query<{ id: string }>(
          "INSERT INTO gift_types(code, title, description, artwork_key, acquisition_price_stars, created_by) VALUES ($1, $2, $3, $4, $5, $6) RETURNING id",
          [request.body.code, request.body.title, request.body.description ?? "", request.body.artworkKey ?? "", request.body.acquisitionPriceStars ?? 0, request.user.sub]
        );
        await pool.query("INSERT INTO audit_events(actor_id, action, subject_type, subject_id) VALUES ($1, 'gift_type.created', 'gift_type', $2)", [request.user.sub, result.rows[0]!.id]);
        return reply.code(201).send({ id: result.rows[0]!.id, status: "draft" });
      } catch (error) {
        if ((error as { code?: string }).code === "23505") return reply.code(409).send({ error: "gift_code_exists" });
        request.log.error({ err: error }, "Gift type creation failed");
        return reply.code(500).send({ error: "internal_error" });
      }
    }
  );

  app.post<{ Params: { giftTypeId: string }; Body: { code: string; title: string; description?: string; model: string; backdrop: string; symbol: string; previewArtworkKey?: string; upgradePriceStars: number; sortOrder?: number } }>(
    "/v1/admin/gift-types/:giftTypeId/upgrades",
    {
      preHandler: requireAdmin,
      schema: { params: { type: "object", required: ["giftTypeId"], properties: { giftTypeId: { type: "string", format: "uuid" } } },
        body: { type: "object", additionalProperties: false, required: ["code", "title", "model", "backdrop", "symbol", "upgradePriceStars"], properties: {
          code: { type: "string", pattern: "^[a-z0-9_]{2,48}$" }, title: { type: "string", minLength: 1, maxLength: 80 },
          description: { type: "string", maxLength: 500 }, model: { type: "string", maxLength: 80 },
          backdrop: { type: "string", maxLength: 80 }, symbol: { type: "string", maxLength: 80 },
          previewArtworkKey: { type: "string", maxLength: 160 }, upgradePriceStars: { type: "integer", minimum: 0, maximum: 1000000000 },
          sortOrder: { type: "integer", minimum: 0, maximum: 10000 }
        } } }
    },
    async (request, reply) => {
      const exists = await pool.query("SELECT id FROM gift_types WHERE id = $1", [request.params.giftTypeId]);
      if (!exists.rowCount) return reply.code(404).send({ error: "gift_type_not_found" });
      try {
        const result = await pool.query<{ id: string }>(
          "INSERT INTO gift_upgrade_options(gift_type_id, code, title, description, model_key, backdrop_key, symbol_key, preview_artwork_key, upgrade_price_stars, sort_order) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10) RETURNING id",
          [request.params.giftTypeId, request.body.code, request.body.title, request.body.description ?? "", request.body.model, request.body.backdrop, request.body.symbol, request.body.previewArtworkKey ?? "", request.body.upgradePriceStars, request.body.sortOrder ?? 0]
        );
        await pool.query("INSERT INTO audit_events(actor_id, action, subject_type, subject_id) VALUES ($1, 'gift_upgrade_option.created', 'gift_upgrade_option', $2)", [request.user.sub, result.rows[0]!.id]);
        return reply.code(201).send({ id: result.rows[0]!.id });
      } catch (error) {
        if ((error as { code?: string }).code === "23505") return reply.code(409).send({ error: "gift_upgrade_code_exists" });
        request.log.error({ err: error }, "Gift upgrade option creation failed");
        return reply.code(500).send({ error: "internal_error" });
      }
    }
  );

  app.patch<{ Params: { id: string }; Body: { isActive: boolean } }>(
    "/v1/admin/gift-types/:id",
    { preHandler: requireAdmin, schema: { body: { type: "object", additionalProperties: false, required: ["isActive"], properties: { isActive: { type: "boolean" } } } } },
    async (request, reply) => {
      const result = await pool.query("UPDATE gift_types SET is_active = $2, updated_at = now() WHERE id = $1 RETURNING id, is_active", [request.params.id, request.body.isActive]);
      if (!result.rowCount) return reply.code(404).send({ error: "gift_type_not_found" });
      await pool.query("INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'gift_type.status_changed', 'gift_type', $2, jsonb_build_object('isActive', $3))", [request.user.sub, request.params.id, request.body.isActive]);
      return { giftType: result.rows[0] };
    }
  );

  app.post<{ Params: { userId: string; giftTypeId: string } }>(
    "/v1/admin/users/:userId/gifts/:giftTypeId/grant",
    { preHandler: requireAdmin, schema: { params: { type: "object", required: ["userId", "giftTypeId"], properties: {
      userId: { type: "string", format: "uuid" }, giftTypeId: { type: "string", format: "uuid" }
    } } } },
    async (request, reply) => {
      const client = await pool.connect();
      try {
        await client.query("BEGIN");
        const target = await client.query("SELECT id FROM users WHERE id = $1 AND status = 'active' FOR UPDATE", [request.params.userId]);
        const gift = await client.query("SELECT id FROM gift_types WHERE id = $1 FOR SHARE", [request.params.giftTypeId]);
        if (!target.rowCount || !gift.rowCount) { await client.query("ROLLBACK"); return reply.code(404).send({ error: "user_or_gift_not_found" }); }
        const owned = await client.query<{ id: string }>(
          "INSERT INTO user_gifts(owner_id, gift_type_id, acquired_price_stars) VALUES ($1, $2, 0) RETURNING id",
          [request.params.userId, request.params.giftTypeId]
        );
        await client.query(
          "INSERT INTO gift_transactions(user_gift_id, gift_type_id, user_id, actor_id, action, amount_stars, details) VALUES ($1, $2, $3, $4, 'admin_grant', 0, jsonb_build_object('reason', 'administrator_grant'))",
          [owned.rows[0]!.id, request.params.giftTypeId, request.params.userId, request.user.sub]
        );
        await client.query(
          "INSERT INTO audit_events(actor_id, action, subject_type, subject_id, details) VALUES ($1, 'gift.granted', 'user_gift', $2, jsonb_build_object('userId', $3))",
          [request.user.sub, owned.rows[0]!.id, request.params.userId]
        );
        await client.query("COMMIT");
        return reply.code(201).send({ giftId: owned.rows[0]!.id });
      } catch (error) {
        await client.query("ROLLBACK").catch(() => undefined);
        request.log.error({ err: error }, "Admin gift grant failed");
        return reply.code(500).send({ error: "internal_error" });
      } finally { client.release(); }
    }
  );
};
