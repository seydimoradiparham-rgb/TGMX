import type { FastifyPluginAsync, preHandlerHookHandler } from "fastify";
import type { Pool } from "pg";

type CallOptions = {
  pool: Pool;
  authenticate: preHandlerHookHandler;
  publishToUser: (userId: string, event: unknown) => void;
};

export const callRoutes: FastifyPluginAsync<CallOptions> = async (app, { pool, authenticate, publishToUser }) => {
  app.get("/v1/me/calls/active", { preHandler: authenticate }, async (request) => {
    const result = await pool.query(
      `SELECT cs.id AS "callId", cs.conversation_id AS "conversationId",
              c.kind AS "conversationKind", c.title AS "conversationTitle",
              cs.caller_id AS "callerId", cs.call_type AS "callType", cs.state,
              cs.created_at AS "createdAt",
              (cs.caller_id = $1) AS "outgoing"
       FROM call_sessions cs
       JOIN call_participants cp ON cp.call_id = cs.id AND cp.user_id = $1
       JOIN conversations c ON c.id = cs.conversation_id
       WHERE cs.state IN ('ringing', 'active')
       ORDER BY cs.created_at DESC LIMIT 10`,
      [request.user.sub]
    );
    return { calls: result.rows };
  });

  app.post<{ Params: { conversationId: string }; Body: { callType: "audio" | "video" } }>(
    "/v1/conversations/:conversationId/calls",
    {
      preHandler: authenticate,
      config: { rateLimit: { max: 5, timeWindow: "1 minute" } },
      schema: { params: { type: "object", required: ["conversationId"], properties: { conversationId: { type: "string", format: "uuid" } } },
        body: { type: "object", additionalProperties: false, required: ["callType"], properties: { callType: { type: "string", enum: ["audio", "video"] } } } }
    },
    async (request, reply) => {
      const client = await pool.connect();
      try {
        await client.query("BEGIN");
        const conversation = await client.query<{ kind: string }>(
          "SELECT c.kind FROM conversations c JOIN conversation_members cm ON cm.conversation_id = c.id WHERE c.id = $1 AND cm.user_id = $2",
          [request.params.conversationId, request.user.sub]
        );
        if (!conversation.rowCount || conversation.rows[0]!.kind === "channel") {
          await client.query("ROLLBACK");
          return reply.code(404).send({ error: "conversation_not_found" });
        }
        if (conversation.rows[0]!.kind === "direct") {
          const blocked = await client.query(
            `SELECT 1 FROM conversation_members other_member
             JOIN user_blocks b ON (b.blocker_id = $2 AND b.blocked_id = other_member.user_id)
               OR (b.blocker_id = other_member.user_id AND b.blocked_id = $2)
             WHERE other_member.conversation_id = $1 AND other_member.user_id <> $2 LIMIT 1`,
            [request.params.conversationId, request.user.sub]
          );
          if (blocked.rowCount) {
            await client.query("ROLLBACK");
            return reply.code(403).send({ error: "direct_calls_unavailable" });
          }
        }
        const recipients = await client.query<{ user_id: string }>(
          "SELECT user_id FROM conversation_members WHERE conversation_id = $1 AND user_id <> $2",
          [request.params.conversationId, request.user.sub]
        );
        if ((recipients.rowCount ?? 0) < 1) {
          await client.query("ROLLBACK");
          return reply.code(409).send({ error: "call_requires_other_participants" });
        }
        const created = await client.query<{ id: string }>(
          "INSERT INTO call_sessions(conversation_id, caller_id, call_type) VALUES ($1, $2, $3) RETURNING id",
          [request.params.conversationId, request.user.sub, request.body.callType]
        );
        const callId = created.rows[0]!.id;
        await client.query(
          "INSERT INTO call_participants(call_id, user_id) SELECT $1, user_id FROM conversation_members WHERE conversation_id = $2",
          [callId, request.params.conversationId]
        );
        await client.query(
          `INSERT INTO app_notifications(user_id, kind, title, body, payload)
           SELECT user_id, 'system', $1, $2, jsonb_build_object('callId', $3, 'conversationId', $4)
           FROM conversation_members WHERE conversation_id = $4 AND user_id <> $5`,
          [request.body.callType === "video" ? "تماس تصویری ورودی" : "تماس صوتی ورودی",
           "برای پاسخ دادن، برنامه را باز کن.", callId, request.params.conversationId, request.user.sub]
        );
        await client.query("COMMIT");
        const event = { type: "call.incoming", callId, conversationId: request.params.conversationId, callerId: request.user.sub, callType: request.body.callType };
        for (const recipient of recipients.rows) publishToUser(recipient.user_id, event);
        return reply.code(201).send({ callId, state: "ringing", callType: request.body.callType });
      } catch (error) {
        await client.query("ROLLBACK").catch(() => undefined);
        if ((error as { code?: string }).code === "23505") return reply.code(409).send({ error: "call_already_active" });
        request.log.error({ err: error }, "Call creation failed");
        return reply.code(500).send({ error: "internal_error" });
      } finally { client.release(); }
    }
  );

  app.post<{ Params: { id: string } }>("/v1/calls/:id/accept", {
    preHandler: authenticate,
    schema: { params: { type: "object", additionalProperties: false, required: ["id"], properties: { id: { type: "string", format: "uuid" } } } }
  }, async (request, reply) => {
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const call = await client.query<{ caller_id: string; state: string; conversation_id: string }>(
        `SELECT cs.caller_id, cs.state, cs.conversation_id FROM call_sessions cs
         JOIN call_participants cp ON cp.call_id = cs.id AND cp.user_id = $2
         WHERE cs.id = $1 FOR UPDATE`,
        [request.params.id, request.user.sub]
      );
      const item = call.rows[0];
      if (!item || item.caller_id === request.user.sub) {
        await client.query("ROLLBACK");
        return reply.code(404).send({ error: "call_not_found" });
      }
      const blocked = await client.query(
        `SELECT 1 FROM conversations c
         JOIN conversation_members peer ON peer.conversation_id = c.id AND peer.user_id <> $2
         JOIN user_blocks b ON (b.blocker_id = $2 AND b.blocked_id = peer.user_id)
           OR (b.blocker_id = peer.user_id AND b.blocked_id = $2)
         WHERE c.id = $1 AND c.kind = 'direct' LIMIT 1`,
        [item.conversation_id, request.user.sub]
      );
      if (blocked.rowCount) {
        await client.query("ROLLBACK");
        return reply.code(403).send({ error: "direct_calls_unavailable" });
      }
      if (item.state !== "ringing") {
        await client.query("ROLLBACK");
        return reply.code(409).send({ error: "call_not_ringing" });
      }
      await client.query("UPDATE call_sessions SET state = 'active', accepted_at = now() WHERE id = $1", [request.params.id]);
      await client.query("UPDATE call_participants SET joined_at = now() WHERE call_id = $1 AND user_id = $2", [request.params.id, request.user.sub]);
      const others = await client.query<{ user_id: string }>(
        "SELECT user_id FROM call_participants WHERE call_id = $1 AND user_id <> $2",
        [request.params.id, request.user.sub]
      );
      await client.query("COMMIT");
      for (const other of others.rows) publishToUser(other.user_id, { type: "call.accepted", callId: request.params.id, userId: request.user.sub });
      return { callId: request.params.id, state: "active" };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Call accept failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  });

  app.post<{ Params: { id: string }; Body: { reason?: "rejected" | "ended" } }>("/v1/calls/:id/close", {
    preHandler: authenticate,
    schema: {
      params: { type: "object", additionalProperties: false, required: ["id"], properties: { id: { type: "string", format: "uuid" } } },
      body: { type: "object", additionalProperties: false, properties: { reason: { type: "string", enum: ["rejected", "ended"] } } }
    }
  }, async (request, reply) => {
    const reason = request.body?.reason ?? "ended";
    const client = await pool.connect();
    try {
      await client.query("BEGIN");
      const participant = await client.query(
        "SELECT 1 FROM call_participants WHERE call_id = $1 AND user_id = $2 FOR SHARE",
        [request.params.id, request.user.sub]
      );
      if (!participant.rowCount) { await client.query("ROLLBACK"); return reply.code(404).send({ error: "call_not_found" }); }
      const updated = await client.query(
        "UPDATE call_sessions SET state = $2, ended_at = now() WHERE id = $1 AND state IN ('ringing', 'active') RETURNING id",
        [request.params.id, reason]
      );
      if (!updated.rowCount) { await client.query("ROLLBACK"); return reply.code(409).send({ error: "call_already_closed" }); }
      const others = await client.query<{ user_id: string }>(
        "SELECT user_id FROM call_participants WHERE call_id = $1 AND user_id <> $2",
        [request.params.id, request.user.sub]
      );
      await client.query("COMMIT");
      for (const other of others.rows) publishToUser(other.user_id, { type: reason === "rejected" ? "call.rejected" : "call.ended", callId: request.params.id, userId: request.user.sub });
      return { callId: request.params.id, state: reason };
    } catch (error) {
      await client.query("ROLLBACK").catch(() => undefined);
      request.log.error({ err: error }, "Call close failed");
      return reply.code(500).send({ error: "internal_error" });
    } finally { client.release(); }
  });

  app.post<{ Params: { id: string }; Body: { signalType: "offer" | "answer" | "ice"; payload: Record<string, unknown> } }>(
    "/v1/calls/:id/signals",
    {
      preHandler: authenticate,
      config: { rateLimit: { max: 120, timeWindow: "1 minute" } },
      schema: {
        params: { type: "object", additionalProperties: false, required: ["id"], properties: { id: { type: "string", format: "uuid" } } },
        body: { type: "object", additionalProperties: false, required: ["signalType", "payload"], properties: {
          signalType: { type: "string", enum: ["offer", "answer", "ice"] },
          payload: { type: "object", maxProperties: 24 }
        } }
      }
    },
    async (request, reply) => {
      const call = await pool.query<{ state: string; blocked: boolean }>(
        `SELECT cs.state,
                (c.kind = 'direct' AND EXISTS (
                  SELECT 1 FROM conversation_members peer
                  JOIN user_blocks b ON (b.blocker_id = $2 AND b.blocked_id = peer.user_id)
                    OR (b.blocker_id = peer.user_id AND b.blocked_id = $2)
                  WHERE peer.conversation_id = c.id AND peer.user_id <> $2
                )) AS blocked
         FROM call_sessions cs
         JOIN call_participants cp ON cp.call_id = cs.id AND cp.user_id = $2
         JOIN conversations c ON c.id = cs.conversation_id
         WHERE cs.id = $1`,
        [request.params.id, request.user.sub]
      );
      if (!call.rowCount || call.rows[0]!.state !== "active") return reply.code(404).send({ error: "active_call_not_found" });
      if (call.rows[0]!.blocked) return reply.code(403).send({ error: "direct_calls_unavailable" });
      const recipients = await pool.query<{ user_id: string }>(
        "SELECT user_id FROM call_participants WHERE call_id = $1 AND user_id <> $2 AND left_at IS NULL",
        [request.params.id, request.user.sub]
      );
      const event = { type: "call.signal", callId: request.params.id, fromUserId: request.user.sub,
        signalType: request.body.signalType, payload: request.body.payload };
      for (const recipient of recipients.rows) publishToUser(recipient.user_id, event);
      return { relayed: true, recipients: recipients.rowCount };
    }
  );
};
