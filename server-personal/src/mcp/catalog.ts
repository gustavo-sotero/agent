import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import type { Metrics } from "../observability/metrics";
import { listReceipts } from "../guardian/confirm";
import { getSubscription, listSubscriptions } from "../guardian/subscriptions";
import { listObligations } from "../guardian/obligations";
import { computeMonthlyForecast } from "../guardian/forecast";
import { listWatchTopics } from "../sentinels/topics";
import { listEvidence } from "../sentinels/evidence";
import { listRooms } from "../rooms/rooms";
import { listMeetings, getMeeting } from "../meetings/meetings";
import { searchLibrary } from "../library/search";
import { getLibraryItem } from "../library/items";
import { readAppDataForMcp } from "./appData";
import { gateEffect, requireGrant } from "../policy/gate";
import { createCommand } from "../commands/commands";
import { Audit } from "../observability/audit";
import type { HostEmbeddingClient } from "../jobs/hostEmbeddings";

export interface McpToolHandlerContext {
  db: Database;
  config: Config;
  userId: string;
  args: any;
  now: Date;
  metrics?: Metrics;
  gateDeps?: any;
  fetchImpl?: typeof fetch;
  hostClient?: HostEmbeddingClient;
}

export interface McpToolDef {
  name: string;
  description: string;
  inputSchema: Record<string, unknown>;
  scope: string;
  kind: "read" | "app_read" | "write" | "run";
  handler: (ctx: McpToolHandlerContext) => Promise<any> | any;
}

export const MCP_CATALOG: McpToolDef[] = [
  {
    name: "library_search",
    description: "Search library",
    inputSchema: {
      type: "object",
      properties: { q: { type: "string" }, mode: { type: "string" }, topK: { type: "number" } },
      required: ["q"],
    },
    scope: "read:library",
    kind: "read",
    handler: async (ctx) => {
      const q = typeof ctx.args?.q === "string" ? ctx.args.q : "";
      if (!q.trim()) throw new HttpError(422, "validation_error", "q is required");
      const topK = Math.max(1, Math.min(20, Math.trunc(Number(ctx.args?.topK ?? 10)) || 10));
      const res = await searchLibrary(ctx.db, ctx.config, ctx.userId, q, {
        mode: typeof ctx.args?.mode === "string" ? ctx.args.mode : "hybrid",
        topK,
        fetchImpl: ctx.fetchImpl,
        hostClient: ctx.hostClient,
      });
      return { query: res.query, mode: res.mode, results: res.results.slice(0, topK) };
    },
  },
  {
    name: "library_get",
    description: "Get library item metadata and bounded excerpts",
    inputSchema: { type: "object", properties: { id: { type: "string" } }, required: ["id"] },
    scope: "read:library",
    kind: "read",
    handler: (ctx) => {
      if (typeof ctx.args?.id !== "string") throw new HttpError(422, "validation_error", "id is required");
      const item = getLibraryItem(ctx.db, ctx.userId, ctx.args.id);
      if (!item) throw new HttpError(404, "library_item_not_found", "Library item not found");
      const chunks = ctx.db
        .query("SELECT chunk_index, text FROM library_chunks WHERE user_id = ? AND item_id = ? AND text IS NOT NULL ORDER BY chunk_index ASC LIMIT 3")
        .all(ctx.userId, item.id) as { chunk_index: number; text: string }[];
      return {
        item,
        excerpts: chunks.map((c) => ({ chunkIndex: c.chunk_index, excerpt: String(c.text).slice(0, 280) })),
        citations: chunks.map((c) => ({ itemId: item.id, title: item.title, source: item.origin, chunkIndex: c.chunk_index })),
      };
    },
  },
  {
    name: "receipts_list",
    description: "List extracted receipts",
    inputSchema: { type: "object", properties: {} },
    scope: "read:guardian",
    kind: "read",
    handler: (ctx) => ({ receipts: listReceipts(ctx.db, ctx.config, ctx.userId) }),
  },
  {
    name: "receipt_get",
    description: "Get one receipt",
    inputSchema: { type: "object", properties: { id: { type: "string" } }, required: ["id"] },
    scope: "read:guardian",
    kind: "read",
    handler: (ctx) => {
      const receipt = listReceipts(ctx.db, ctx.config, ctx.userId).find((r) => r.id === ctx.args?.id);
      if (!receipt) throw new HttpError(404, "receipt_not_found", "Receipt not found");
      return { receipt };
    },
  },
  {
    name: "subscriptions_list",
    description: "List subscriptions and price history",
    inputSchema: { type: "object", properties: {} },
    scope: "read:guardian",
    kind: "read",
    handler: (ctx) => ({ subscriptions: listSubscriptions(ctx.db, ctx.config, ctx.userId) }),
  },
  {
    name: "subscription_get",
    description: "Get one subscription",
    inputSchema: { type: "object", properties: { id: { type: "string" } }, required: ["id"] },
    scope: "read:guardian",
    kind: "read",
    handler: (ctx) => {
      const sub = getSubscription(ctx.db, ctx.config, ctx.userId, String(ctx.args?.id ?? ""));
      if (!sub) throw new HttpError(404, "subscription_not_found", "Subscription not found");
      return { subscription: sub };
    },
  },
  {
    name: "obligations_list",
    description: "List subscription/receipt obligations",
    inputSchema: { type: "object", properties: { status: { type: "string" } } },
    scope: "read:guardian",
    kind: "read",
    handler: (ctx) => ({ obligations: listObligations(ctx.db, ctx.userId, { status: typeof ctx.args?.status === "string" ? ctx.args.status : undefined }) }),
  },
  {
    name: "guardian_forecast",
    description: "Deterministic monthly subscription forecast",
    inputSchema: { type: "object", properties: {} },
    scope: "read:guardian",
    kind: "read",
    handler: (ctx) => ({ forecast: computeMonthlyForecast(ctx.db, ctx.config, ctx.userId, ctx.now) }),
  },
  {
    name: "watch_topics_list",
    description: "List watch topics",
    inputSchema: { type: "object", properties: {} },
    scope: "read:sentinels",
    kind: "read",
    handler: (ctx) => ({ topics: listWatchTopics(ctx.db, ctx.userId) }),
  },
  {
    name: "watch_evidence_list",
    description: "List watch evidence with citations",
    inputSchema: { type: "object", properties: { topicId: { type: "string" } }, required: ["topicId"] },
    scope: "read:sentinels",
    kind: "read",
    handler: (ctx) => {
      if (typeof ctx.args?.topicId !== "string") throw new HttpError(422, "validation_error", "topicId is required");
      const topic = ctx.db.query("SELECT id FROM watch_topics WHERE id = ? AND user_id = ?").get(ctx.args.topicId, ctx.userId);
      if (!topic) throw new HttpError(404, "watch_topic_not_found", "Watch topic not found");
      return { evidence: listEvidence(ctx.db, ctx.userId, ctx.args.topicId) };
    },
  },
  {
    name: "room_summaries",
    description: "List rooms with agent/task summaries",
    inputSchema: { type: "object", properties: {} },
    scope: "read:rooms",
    kind: "read",
    handler: (ctx) => ({ rooms: listRooms(ctx.db, ctx.userId) }),
  },
  {
    name: "meetings_list",
    description: "List meetings",
    inputSchema: { type: "object", properties: {} },
    scope: "read:meetings",
    kind: "read",
    handler: (ctx) => ({ meetings: listMeetings(ctx.db, ctx.userId, ctx.config) }),
  },
  {
    name: "meeting_summary",
    description: "Get a meeting summary and suggestions",
    inputSchema: { type: "object", properties: { id: { type: "string" } }, required: ["id"] },
    scope: "read:meetings",
    kind: "read",
    handler: (ctx) => {
      const meeting = getMeeting(ctx.db, ctx.config, ctx.userId, String(ctx.args?.id ?? ""));
      if (!meeting) throw new HttpError(404, "meeting_not_found", "Meeting not found");
      return { meeting };
    },
  },
  {
    name: "app_data_read",
    description: "Read phone app data from an unexpired snapshot or queue a command",
    inputSchema: {
      type: "object",
      properties: { kind: { type: "string", enum: ["tasks", "people", "calendar", "inbox", "notes"] }, maxAgeSeconds: { type: "number" } },
      required: ["kind"],
    },
    scope: "read:app",
    kind: "app_read",
    handler: async (ctx) => {
      const kind = typeof ctx.args?.kind === "string" ? ctx.args.kind : "";
      if (!kind) throw new HttpError(422, "validation_error", "kind is required");
      const maxAgeSeconds = typeof ctx.args?.maxAgeSeconds === "number" ? ctx.args.maxAgeSeconds : undefined;
      return await readAppDataForMcp(ctx.db, ctx.config, ctx.userId, kind, { maxAgeSeconds }, { now: ctx.now, metrics: ctx.metrics });
    },
  },
  {
    name: "app_task_create",
    description: "Queue a policy-gated task creation command for the phone",
    inputSchema: {
      type: "object",
      properties: { title: { type: "string" }, notes: { type: "string" }, idempotencyKey: { type: "string" } },
      required: ["title"],
    },
    scope: "write:app",
    kind: "write",
    handler: async (ctx) => {
      const title = typeof ctx.args?.title === "string" ? ctx.args.title.trim().slice(0, 256) : "";
      if (!title) throw new HttpError(422, "validation_error", "title is required");
      const notes = typeof ctx.args?.notes === "string" ? ctx.args.notes.slice(0, 2000) : "";
      const actionData = { title, notes, kind: "task_create" };
      const grantId = typeof ctx.args?.grantId === "string" ? ctx.args.grantId : undefined;
      const gate = await gateEffect(
        ctx.db,
        ctx.config,
        {
          userId: ctx.userId,
          tool: "mcp",
          action: "app_task_create",
          actionData,
          scope: "mcp",
          target: "app_task_create",
          context: { externalOutput: false, grantId },
          now: ctx.now,
          metrics: ctx.metrics,
        },
        ctx.gateDeps ?? {},
      );
      if (gate.decision !== "allow") {
        return {
          ok: false,
          approvalRequired: gate.decision === "ask",
          status: gate.status,
          reason: gate.reason,
          approvalId: gate.approvalId,
          url: gate.url,
          actionHash: gate.actionHash,
        };
      }
      if (grantId) {
        const consumed = requireGrant(ctx.db, { grantId, actionHash: gate.actionHash ?? "", userId: ctx.userId, now: ctx.now });
        if (!consumed.ok) return { ok: false, status: "denied", reason: `grant_${consumed.reason ?? "invalid"}` };
      }
      const commandId = typeof ctx.args?.idempotencyKey === "string" && ctx.args.idempotencyKey.trim() ? ctx.args.idempotencyKey.trim() : `mcp_task_${ctx.now.getTime()}`;
      const created = await createCommand(
        ctx.db,
        ctx.config,
        ctx.userId,
        {
          commandId,
          prompt: `Create task: ${title}`,
          dueAt: ctx.now.toISOString(),
          expiresAt: new Date(ctx.now.getTime() + 3600 * 1000).toISOString(),
          payload: { type: "app_task_create", title, notes, source: "mcp" },
        },
        {
          now: ctx.now,
          metrics: ctx.metrics,
          gate: () => ({ decision: "allow", status: "allowed", ruleId: "mcp_write_after_gate", reason: "mcp_write_after_gate", approvalRequired: false }),
        },
      );
      Audit.record(ctx.db, { userId: ctx.userId, event: "mcp.app_write_queued", target: commandId, meta: { tool: "app_task_create" } }, ctx.now);
      return { ok: true, queued: true, commandId, state: created.command?.state ?? "pending" };
    },
  },
  {
    name: "run_routine",
    description: "Request a policy-gated routine run through the command queue",
    inputSchema: { type: "object", properties: { routineId: { type: "string" }, prompt: { type: "string" } }, required: ["routineId"] },
    scope: "run:routine",
    kind: "run",
    handler: async (ctx) => {
      const routineId = typeof ctx.args?.routineId === "string" ? ctx.args.routineId.trim() : "";
      if (!routineId) throw new HttpError(422, "validation_error", "routineId is required");
      const prompt = typeof ctx.args?.prompt === "string" ? ctx.args.prompt.slice(0, 4000) : "";
      const actionData = { routineId, prompt };
      const grantId = typeof ctx.args?.grantId === "string" ? ctx.args.grantId : undefined;
      const gate = await gateEffect(
        ctx.db,
        ctx.config,
        {
          userId: ctx.userId,
          tool: "mcp",
          action: "run_routine",
          actionData,
          scope: "routine",
          target: routineId,
          context: { externalOutput: false, grantId },
          now: ctx.now,
          metrics: ctx.metrics,
        },
        ctx.gateDeps ?? {},
      );
      if (gate.decision !== "allow") {
        return {
          ok: false,
          approvalRequired: gate.decision === "ask",
          status: gate.status,
          reason: gate.reason,
          approvalId: gate.approvalId,
          url: gate.url,
          actionHash: gate.actionHash,
        };
      }
      if (grantId) {
        const consumed = requireGrant(ctx.db, { grantId, actionHash: gate.actionHash ?? "", userId: ctx.userId, now: ctx.now });
        if (!consumed.ok) return { ok: false, status: "denied", reason: `grant_${consumed.reason ?? "invalid"}` };
      }
      const commandId = `mcp_run_${routineId}_${ctx.now.getTime()}`;
      const created = await createCommand(
        ctx.db,
        ctx.config,
        ctx.userId,
        {
          commandId,
          routineId,
          prompt: prompt || `Run routine ${routineId}`,
          dueAt: ctx.now.toISOString(),
          expiresAt: new Date(ctx.now.getTime() + 3600 * 1000).toISOString(),
          payload: { type: "mcp_run_routine", routineId, prompt },
        },
        {
          now: ctx.now,
          metrics: ctx.metrics,
          gate: () => ({ decision: "allow", status: "allowed", ruleId: "mcp_run_after_gate", reason: "mcp_run_after_gate", approvalRequired: false }),
        },
      );
      return { ok: true, queued: true, commandId, state: created.command?.state ?? "pending" };
    },
  },
];

export const FORBIDDEN_TOOL_PATTERNS =
  /(vault|secret|shell|system|exec|arbitrary.?file|read_file|write_file|phone|sms|call|contacts|powershell|terminal)/i;

export function catalogToolByName(name: string): McpToolDef | null {
  return MCP_CATALOG.find((t) => t.name === name) ?? null;
}

export function publicCatalog(scopes?: string[]): { name: string; description: string; inputSchema: Record<string, unknown> }[] {
  const defs = scopes ? MCP_CATALOG.filter((t) => scopes.some((s) => s === t.scope || s === `${t.scope.split(":")[0]}:*`)) : MCP_CATALOG;
  return defs.map((t) => ({ name: t.name, description: t.description, inputSchema: t.inputSchema }));
}
