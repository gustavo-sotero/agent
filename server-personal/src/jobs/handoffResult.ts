import type { Database } from "bun:sqlite";
import type { ChangeNotifier } from "../shared/http";
import type { Metrics } from "../observability/metrics";
import { Audit } from "../observability/audit";
import { insertChange } from "../sync/changes";
import { emitOutboundWebhookEvent } from "../webhooks/outbound";

export interface HandoffPayload {
  jobId: string;
  ref: string;
  title: string;
  state: string;
  result: string;
  host: string;
  endedAt: string;
}

export interface HandoffInput {
  jobId: string;
  ref?: string;
  title?: string;
  state: "done" | "failed" | "cancelled" | string;
  result?: unknown;
  host?: string;
  endedAt?: string | Date;
}

export interface WriteResultOptions {
  notifier?: ChangeNotifier;
  metrics?: Metrics;
  now?: Date;
}

export function resultToString(result: unknown): string {
  if (typeof result === "string") return result;
  if (result === null || result === undefined) return "";
  if (typeof result === "object" && typeof (result as any).result === "string") return (result as any).result;
  try {
    return JSON.stringify(result);
  } catch {
    return String(result);
  }
}

function endedAtString(value: string | Date | undefined, now: Date): string {
  if (value instanceof Date) return value.toISOString();
  if (typeof value === "string" && value.trim() !== "") return value;
  return now.toISOString();
}

/**
 * Writes a Phase A `handoff` sync change exactly in the shape read by
 * `HandoffClient.pull` / `Handoff(seq, jobId, ref, title, state, result, host, endedAt)`.
 */
export function writeHandoffResult(
  db: Database,
  userId: string,
  input: HandoffInput,
  opts: WriteResultOptions = {},
): { seq: number; id: string; payload: HandoffPayload; stamp: string } {
  if (!input.jobId || typeof input.jobId !== "string") throw new Error("jobId is required");
  const now = opts.now ?? new Date();
  const endedAt = endedAtString(input.endedAt, now);
  const payload: HandoffPayload = {
    jobId: input.jobId,
    ref: typeof input.ref === "string" && input.ref !== "" ? input.ref : input.jobId,
    title: typeof input.title === "string" && input.title !== "" ? input.title : "Server job",
    state: typeof input.state === "string" && input.state !== "" ? input.state : "done",
    result: resultToString(input.result),
    host: typeof input.host === "string" && input.host !== "" ? input.host : "server",
    endedAt,
  };
  const id = `handoff_${input.jobId}`;
  const seq = insertChange(
    db,
    userId,
    { entity: "handoff", id, deleted: false, stamp: endedAt, payload },
    now,
  );
  Audit.record(
    db,
    {
      userId,
      event: "handoff.result_written",
      target: input.jobId,
      meta: { jobId: input.jobId, state: payload.state, seq },
    },
    now,
  );
  opts.metrics?.inc("handoff_results_total", { state: payload.state });
  opts.notifier?.notify(userId);
  try {
    emitOutboundWebhookEvent(db, userId, "handoff.result", {
      jobId: payload.jobId,
      ref: payload.ref,
      title: payload.title,
      state: payload.state,
      host: payload.host,
      endedAt: payload.endedAt,
    }, { now, metrics: opts.metrics, deliveryId: `handoff:${payload.jobId}:${payload.state}:${endedAt}` });
  } catch {
    // outbound fan-out must never fail handoff result persistence
  }
  return { seq, id, payload, stamp: endedAt };
}

export interface CommandResultInput {
  commandId: string;
  state: "done" | "failed" | "expired" | string;
  result?: unknown;
  endedAt?: string | Date;
  routineId?: string | null;
}

export interface CommandResultPayload {
  commandId: string;
  state: string;
  result: string;
  endedAt: string;
  routineId?: string | null;
}

/** Phase B `command_result` entity matching contracts/fixtures/sync_push_command_result.json. */
export function writeCommandResult(
  db: Database,
  userId: string,
  input: CommandResultInput,
  opts: WriteResultOptions = {},
): { seq: number; id: string; payload: CommandResultPayload; stamp: string } {
  if (!input.commandId || typeof input.commandId !== "string") throw new Error("commandId is required");
  const now = opts.now ?? new Date();
  const endedAt = endedAtString(input.endedAt, now);
  const payload: CommandResultPayload = {
    commandId: input.commandId,
    state: typeof input.state === "string" && input.state !== "" ? input.state : "done",
    result: resultToString(input.result),
    endedAt,
  };
  if (input.routineId !== undefined) payload.routineId = input.routineId;
  const id = `command_result_${input.commandId}`;
  const seq = insertChange(
    db,
    userId,
    { entity: "command_result", id, deleted: false, stamp: endedAt, payload },
    now,
  );
  Audit.record(
    db,
    {
      userId,
      event: "command.result_written",
      target: input.commandId,
      meta: { commandId: input.commandId, state: payload.state, seq },
    },
    now,
  );
  opts.metrics?.inc("command_results_total", { state: payload.state });
  opts.notifier?.notify(userId);
  try {
    emitOutboundWebhookEvent(db, userId, "command.result", {
      commandId: payload.commandId,
      state: payload.state,
      endedAt: payload.endedAt,
      ...(payload.routineId !== undefined ? { routineId: payload.routineId } : {}),
    }, { now, metrics: opts.metrics, deliveryId: `command_result:${payload.commandId}:${payload.state}:${endedAt}` });
  } catch {
    // outbound fan-out must never fail command result persistence
  }
  return { seq, id, payload, stamp: endedAt };
}
