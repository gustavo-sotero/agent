import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import {
  CommandError,
  ackCommand,
  createCommand,
  getCommandRow,
  listCommands,
  commandView,
} from "../commands/commands";
import { sendSyncWake } from "../fcm/send";

export function registerCommandRoutes(router: Router): void {
  router.post("/v1/commands", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 512 * 1024);
    if (!body || typeof body !== "object" || Array.isArray(body)) {
      throw new HttpError(422, "validation_error", "Request body must be a JSON object");
    }
    let created;
    try {
      created = await createCommand(ctx.db, ctx.config, auth.userId, body, {
        now: new Date(),
        metrics: ctx.metrics,
        notifier: ctx.notifier,
      });
    } catch (err) {
      if (err instanceof CommandError) throw new HttpError(err.status, err.code, err.message);
      throw err;
    }
    if (!created.ok) {
      return jsonResponse(
        {
          ok: false,
          status: created.gate.status,
          approvalRequired: created.gate.approvalRequired,
          approvalId: created.gate.approvalId,
          url: created.gate.url,
          actionHash: created.gate.actionHash,
          reason: created.gate.reason,
        },
        created.gate.decision === "ask" ? 202 : 403,
      );
    }
    if (!created.duplicate) {
      try {
        await sendSyncWake(ctx.db, ctx.config, auth.userId, { now: new Date(), metrics: ctx.metrics });
      } catch {
        // FCM wake is optional and must never fail command creation.
      }
    }
    return jsonResponse({ ok: true, command: created.command, duplicate: Boolean(created.duplicate), seq: created.seq }, created.duplicate ? 200 : 201);
  });

  router.get("/v1/commands", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ commands: listCommands(ctx.db, auth.userId) });
  });

  router.get("/v1/commands/:id", (ctx) => {
    const auth = authenticate(ctx);
    const row = getCommandRow(ctx.db, auth.userId, ctx.params.id);
    if (!row) throw new HttpError(404, "command_not_found", "Command not found");
    return jsonResponse({ command: commandView(row) });
  });

  router.post("/v1/commands/:id/ack", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 64 * 1024);
    try {
      const commandRow = getCommandRow(ctx.db, auth.userId, ctx.params.id);
      const result = ackCommand(ctx.db, auth.userId, ctx.params.id, body ?? {}, ctx.config, {
        now: new Date(),
        metrics: ctx.metrics,
        notifier: ctx.notifier,
      });
      try {
        if (commandRow) {
          const payload = JSON.parse(commandRow.payload_json ?? "{}");
          if (payload?.type === "app_data_read" && typeof payload.dataType === "string" && result.ack?.state === "done") {
            let snapshotPayload: unknown = result.ack.result;
            try {
              snapshotPayload = JSON.parse(result.ack.result);
            } catch {
              snapshotPayload = result.ack.result;
            }
            const { storeAppDataSnapshot } = await import("../mcp/appData");
            storeAppDataSnapshot(ctx.db, auth.userId, payload.dataType, snapshotPayload, { ttlSeconds: 300, now: new Date() });
          }
        }
      } catch {
        // snapshot storage is additive and must never fail command ack
      }
      return jsonResponse({ ok: true, seq: result.seq, ack: result.ack, duplicate: result.duplicate });
    } catch (err) {
      if (err instanceof CommandError) {
        if (err.status === 410 && err.code === "command_expired") {
          return jsonResponse(
            { error: { code: err.code, message: err.message }, ack: err.ack ?? null },
            410,
          );
        }
        throw new HttpError(err.status, err.code, err.message);
      }
      throw err;
    }
  });
}
