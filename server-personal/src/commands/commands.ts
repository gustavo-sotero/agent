import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import type { ChangeNotifier } from "../shared/http";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { insertChange } from "../sync/changes";
import { gateEffect, requireGrant, type GateDeps, type GateInput, type GateResult } from "../policy/gate";
import { withTransaction } from "../db/Db";
import { newId, randomToken } from "../shared/ids";
import { writeCommandResult } from "../jobs/handoffResult";

export const COMMAND_ID_RE = /^[A-Za-z0-9_.:-]{1,128}$/;

export interface CommandView {
  commandId: string;
  routineId: string | null;
  prompt: string | null;
  dueAt: string;
  payload: unknown;
  expiresAt: string;
  state: string;
  ackState: string | null;
  result: string | null;
  endedAt: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface CommandRow {
  id: string;
  user_id: string;
  command_id: string;
  routine_id: string | null;
  prompt: string | null;
  due_at: string;
  expires_at: string;
  payload_json: string;
  state: string;
  ack_state: string | null;
  result: string | null;
  ended_at: string | null;
  created_at: string;
  updated_at: string;
}

export interface CommandAck {
  commandId: string;
  state: string;
  /** Contract alias for the stored terminal state (`done` | `failed` | `expired`). */
  status: string;
  result: string;
  endedAt: string;
  ackedAt?: string;
  routineId?: string | null;
}

export class CommandError extends Error {
  status: number;
  code: string;
  ack?: CommandAck;
  constructor(status: number, code: string, message: string, ack?: CommandAck) {
    super(message);
    this.name = "CommandError";
    this.status = status;
    this.code = code;
    this.ack = ack;
  }
}

function parseJson(text: string | null): unknown {
  if (!text) return null;
  try {
    return JSON.parse(text);
  } catch {
    return text;
  }
}

export function commandView(row: CommandRow): CommandView {
  return {
    commandId: row.command_id,
    routineId: row.routine_id ?? null,
    prompt: row.prompt ?? null,
    dueAt: row.due_at,
    payload: parseJson(row.payload_json) ?? {},
    expiresAt: row.expires_at,
    state: row.state,
    ackState: row.ack_state ?? null,
    result: row.result ?? null,
    endedAt: row.ended_at ?? null,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export function getCommandRow(db: Database, userId: string, commandId: string): CommandRow | null {
  return (
    (db.query("SELECT * FROM commands WHERE user_id = ? AND command_id = ?").get(userId, commandId) as CommandRow | null) ??
    null
  );
}

export function listCommands(db: Database, userId: string, limit = 100): CommandView[] {
  const rows = db
    .query("SELECT * FROM commands WHERE user_id = ? ORDER BY created_at DESC, id DESC LIMIT ?")
    .all(userId, Math.max(1, Math.min(limit, 200))) as CommandRow[];
  return rows.map(commandView);
}

function parseIsoTime(value: unknown, label: string): string {
  if (typeof value !== "string" && typeof value !== "number") {
    throw new CommandError(422, "validation_error", `${label} is required`);
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) throw new CommandError(422, "validation_error", `${label} must be a valid timestamp`);
  return date.toISOString();
}

export interface CreateCommandInput {
  commandId?: unknown;
  routineId?: unknown;
  prompt?: unknown;
  dueAt?: unknown;
  payload?: unknown;
  expiresAt?: unknown;
  grantId?: unknown;
  approvalId?: unknown;
}

export interface CreateCommandOptions {
  now?: Date;
  metrics?: Metrics;
  notifier?: ChangeNotifier;
  gateDeps?: GateDeps;
  gate?: (input: GateInput) => Promise<GateResult> | GateResult;
}

export interface CreateCommandResult {
  ok: boolean;
  duplicate?: boolean;
  command?: CommandView;
  gate: GateResult;
  seq?: number;
}

export async function createCommand(
  db: Database,
  config: Config,
  userId: string,
  input: CreateCommandInput,
  opts: CreateCommandOptions = {},
): Promise<CreateCommandResult> {
  const now = opts.now ?? new Date();
  let commandId: string;
  if (input.commandId === undefined || input.commandId === null || input.commandId === "") {
    commandId = `cmd_${randomToken(12)}`;
  } else {
    if (typeof input.commandId !== "string" || !COMMAND_ID_RE.test(input.commandId)) {
      throw new CommandError(422, "validation_error", "commandId is invalid");
    }
    commandId = input.commandId;
  }
  // Idempotent replay: an existing commandId returns the original result before the
  // policy gate/grant check, so a consumed single-use grant retry is not turned into a refusal.
  const existingCommand = getCommandRow(db, userId, commandId);
  if (existingCommand) {
    return {
      ok: true,
      duplicate: true,
      command: commandView(existingCommand),
      gate: {
        decision: "allow",
        status: "allowed",
        ruleId: null,
        reason: "idempotent_replay",
        approvalRequired: false,
      },
      seq: undefined,
    };
  }
  const routineId =
    input.routineId === undefined || input.routineId === null
      ? null
      : typeof input.routineId === "string" && input.routineId.trim() !== "" && input.routineId.length <= 128
        ? input.routineId.trim()
        : (() => {
            throw new CommandError(422, "validation_error", "routineId is invalid");
          })();
  if (input.prompt !== undefined && input.prompt !== null && typeof input.prompt !== "string") {
    throw new CommandError(422, "validation_error", "prompt must be a string");
  }
  const prompt = typeof input.prompt === "string" ? input.prompt.slice(0, 16_000) : null;
  const dueAt = input.dueAt === undefined ? now.toISOString() : parseIsoTime(input.dueAt, "dueAt");
  const expiresAt =
    input.expiresAt === undefined
      ? new Date(now.getTime() + 60 * 60 * 1000).toISOString()
      : parseIsoTime(input.expiresAt, "expiresAt");
  if (Date.parse(expiresAt) <= Date.parse(dueAt)) {
    throw new CommandError(422, "validation_error", "expiresAt must be after dueAt");
  }
  const payload = input.payload === undefined ? {} : input.payload;
  if (JSON.stringify(payload).length > 512 * 1024) throw new CommandError(413, "payload_too_large", "payload is too large");

  const grantId =
    typeof input.grantId === "string" && input.grantId.trim()
      ? input.grantId.trim()
      : typeof input.approvalId === "string" && input.approvalId.trim()
        ? input.approvalId.trim()
        : undefined;
  const gateInput: GateInput = {
    userId,
    tool: "command",
    action: "create",
    actionData: { commandId, routineId, prompt, dueAt, payload, expiresAt },
    scope: "routine",
    target: routineId ?? undefined,
    context: { externalOutput: false, grantId },
    now,
    metrics: opts.metrics,
  };
  const gate = opts.gate ? await opts.gate(gateInput) : await gateEffect(db, config, gateInput, opts.gateDeps ?? {});
  if (gate.decision !== "allow") {
    return { ok: false, gate };
  }
  if (grantId) {
    const consumed = requireGrant(db, {
      grantId,
      actionHash: gate.actionHash ?? "",
      userId,
      now,
      metrics: opts.metrics,
    });
    if (!consumed.ok) {
      return {
        ok: false,
        gate: { ...gate, decision: "deny", status: "denied", reason: `grant_${consumed.reason ?? "invalid"}` },
      };
    }
  }

  const result = withTransaction(db, () => {
    const existing = getCommandRow(db, userId, commandId);
    if (existing) {
      return { duplicate: true as const, row: existing, seq: undefined as number | undefined };
    }
    const id = newId("cmdrow");
    const ts = now.toISOString();
    db.query(
      `INSERT INTO commands (id, user_id, command_id, routine_id, prompt, due_at, expires_at, payload_json, state, created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'pending', ?, ?)`,
    ).run(id, userId, commandId, routineId, prompt, dueAt, expiresAt, JSON.stringify(payload ?? {}), ts, ts);
    const seq = insertChange(
      db,
      userId,
      {
        entity: "command",
        id: commandId,
        deleted: false,
        stamp: ts,
        payload: {
          commandId,
          routineId,
          prompt,
          dueAt,
          payload: payload ?? {},
          expiresAt,
        },
      },
      now,
    );
    Audit.record(
      db,
      { userId, event: "command.created", target: commandId, meta: { commandId, routineId, dueAt, expiresAt } },
      now,
    );
    opts.metrics?.inc("commands_created_total");
    return { duplicate: false as const, row: getCommandRow(db, userId, commandId)!, seq };
  });
  if (!result.duplicate) opts.notifier?.notify(userId);
  return {
    ok: true,
    duplicate: result.duplicate,
    command: commandView(result.row),
    gate,
    seq: result.seq,
  };
}

function stringifyResult(result: unknown): string {
  if (typeof result === "string") return result;
  if (result === null || result === undefined) return "";
  try {
    return JSON.stringify(result);
  } catch {
    return String(result);
  }
}

interface AckRow {
  user_id: string;
  command_id: string;
  state: string;
  result: string | null;
  ended_at: string | null;
  acked_at: string;
}

function mapAck(row: AckRow): CommandAck {
  return {
    commandId: row.command_id,
    state: row.state,
    status: row.state,
    result: row.result ?? "",
    endedAt: row.ended_at ?? row.acked_at,
    ackedAt: row.acked_at,
  };
}

function getAckRow(db: Database, userId: string, commandId: string): AckRow | null {
  return (db.query("SELECT * FROM command_acks WHERE user_id = ? AND command_id = ?").get(userId, commandId) as AckRow | null) ?? null;
}

function writeResult(db: Database, userId: string, command: CommandRow, state: string, result: string, endedAt: string, now: Date, opts: CreateCommandOptions): number {
  const written = writeCommandResult(
    db,
    userId,
    {
      commandId: command.command_id,
      state,
      result,
      endedAt,
      ...(command.routine_id ? { routineId: command.routine_id } : {}),
    },
    { metrics: opts.metrics, now },
  );
  return written.seq;
}

export function expireCommands(
  db: Database,
  userId: string,
  now: Date = new Date(),
  opts: CreateCommandOptions = {},
): { expired: string[] } {
  const rows = db
    .query("SELECT * FROM commands WHERE user_id = ? AND state = 'pending' AND expires_at <= ?")
    .all(userId, now.toISOString()) as CommandRow[];
  const expired: string[] = [];
  for (const row of rows) {
    const didExpire = withTransaction(db, () => {
      const current = getCommandRow(db, userId, row.command_id);
      if (!current || current.state !== "pending") return false;
      const ts = now.toISOString();
      const res = db
        .query("UPDATE commands SET state = 'expired', ack_state = 'expired', result = 'expired', ended_at = ?, updated_at = ? WHERE user_id = ? AND command_id = ? AND state = 'pending'")
        .run(ts, ts, userId, row.command_id);
      if (res.changes !== 1) return false;
      writeResult(db, userId, current, "expired", "expired", ts, now, opts);
      Audit.record(db, { userId, event: "command.expired", target: row.command_id, meta: { commandId: row.command_id } }, now);
      opts.metrics?.inc("commands_expired_total");
      return true;
    });
    if (didExpire) expired.push(row.command_id);
  }
  if (expired.length > 0) opts.notifier?.notify(userId);
  return { expired };
}

export interface AckCommandInput {
  commandId?: unknown;
  state?: unknown;
  result?: unknown;
  endedAt?: unknown;
}

export interface AckCommandResult {
  ok: true;
  duplicate: boolean;
  ack: CommandAck;
  seq?: number;
}

export function ackCommand(
  db: Database,
  userId: string,
  commandId: string,
  input: AckCommandInput,
  config?: Config,
  opts: CreateCommandOptions = {},
): AckCommandResult {
  const now = opts.now ?? new Date();
  if (typeof commandId !== "string" || !COMMAND_ID_RE.test(commandId)) {
    throw new CommandError(422, "validation_error", "commandId is invalid");
  }
  if (input.commandId !== undefined && input.commandId !== commandId) {
    throw new CommandError(422, "validation_error", "body commandId does not match path");
  }
  const state = input.state;
  if (state !== "done" && state !== "failed" && state !== "expired") {
    throw new CommandError(422, "validation_error", "state must be done, failed or expired");
  }
  const command = getCommandRow(db, userId, commandId);
  if (!command) throw new CommandError(404, "command_not_found", "Command not found");
  const existingAck = getAckRow(db, userId, commandId);
  if (existingAck) {
    return { ok: true, duplicate: true, ack: mapAck(existingAck) };
  }
  const endedAt = input.endedAt === undefined ? now.toISOString() : parseIsoTime(input.endedAt, "endedAt");
  const result = stringifyResult(input.result);

  // Expired commands: writing a terminal done/failed ack is rejected with the expired state.
  const byTimeExpired = now.getTime() >= Date.parse(command.expires_at);
  if (command.state === "expired" && state !== "expired") {
    const ack: CommandAck = {
      commandId,
      state: "expired",
      status: "expired",
      result: command.result ?? "expired",
      endedAt: command.ended_at ?? now.toISOString(),
      ackedAt: command.ended_at ?? now.toISOString(),
    };
    throw new CommandError(410, "command_expired", "Command has expired", ack);
  }
  if (command.state === "pending" && byTimeExpired && state !== "expired") {
    const expiredAck = withTransaction(db, () => {
      const current = getCommandRow(db, userId, commandId)!;
      if (current.state !== "pending") return null;
      const ts = now.toISOString();
      db.query(
        "UPDATE commands SET state = 'expired', ack_state = 'expired', result = 'expired', ended_at = ?, updated_at = ? WHERE user_id = ? AND command_id = ? AND state = 'pending'",
      ).run(ts, ts, userId, commandId);
      writeResult(db, userId, current, "expired", "expired", ts, now, opts);
      Audit.record(db, { userId, event: "command.expired", target: commandId, meta: { commandId } }, now);
      opts.metrics?.inc("commands_expired_total");
      return { commandId, state: "expired", status: "expired", result: "expired", endedAt: ts, ackedAt: ts } as CommandAck;
    });
    if (expiredAck) opts.notifier?.notify(userId);
    throw new CommandError(410, "command_expired", "Command has expired", expiredAck ?? undefined);
  }
  if (command.state !== "pending") {
    const ack: CommandAck = {
      commandId,
      state: command.state,
      status: command.state,
      result: command.result ?? "",
      endedAt: command.ended_at ?? now.toISOString(),
      ackedAt: command.ended_at ?? now.toISOString(),
    };
    if (command.state === "expired" && state === "expired") {
      // Allow explicit expired ack to record idempotently.
      return recordAck(db, userId, command, state, result, endedAt, now, opts);
    }
    throw new CommandError(410, `command_${command.state}`, `Command is already ${command.state}`, ack);
  }
  return recordAck(db, userId, command, state, result, endedAt, now, opts);
}

function recordAck(
  db: Database,
  userId: string,
  command: CommandRow,
  state: "done" | "failed" | "expired",
  result: string,
  endedAt: string,
  now: Date,
  opts: CreateCommandOptions,
): AckCommandResult {
  const outcome = withTransaction(db, () => {
    const raced = getAckRow(db, userId, command.command_id);
    if (raced) return { duplicate: true as const, ack: mapAck(raced), seq: undefined };
    const ts = now.toISOString();
    if (command.state !== "pending") {
      // Already terminal (e.g. expired by pull/expiry scan): record the idempotent ack only,
      // reusing the stored terminal result and never duplicating the command_result sync change.
      const terminalState = command.state;
      const terminalResult = command.result ?? result;
      const terminalEndedAt = command.ended_at ?? endedAt;
      db.query(
        "INSERT INTO command_acks (user_id, command_id, state, result, ended_at, acked_at) VALUES (?, ?, ?, ?, ?, ?)",
      ).run(userId, command.command_id, terminalState, terminalResult, terminalEndedAt, ts);
      Audit.record(
        db,
        { userId, event: "command.acked", target: command.command_id, meta: { commandId: command.command_id, state: terminalState } },
        now,
      );
      opts.metrics?.inc("commands_acked_total", { state: terminalState });
      return { duplicate: false as const, ack: mapAck(getAckRow(db, userId, command.command_id)!), seq: undefined };
    }
    db.query(
      `UPDATE commands SET state = ?, ack_state = ?, result = ?, ended_at = ?, updated_at = ?
       WHERE user_id = ? AND command_id = ? AND state = 'pending'`,
    ).run(state, state, result, endedAt, ts, userId, command.command_id);
    const current = getCommandRow(db, userId, command.command_id);
    if (!current || current.state === "pending") {
      const prior = getAckRow(db, userId, command.command_id);
      if (prior) return { duplicate: true as const, ack: mapAck(prior), seq: undefined };
      throw new CommandError(409, "command_state_conflict", "Command state changed concurrently");
    }
    db.query(
      "INSERT INTO command_acks (user_id, command_id, state, result, ended_at, acked_at) VALUES (?, ?, ?, ?, ?, ?)",
    ).run(userId, command.command_id, state, result, endedAt, ts);
    const seq = writeResult(db, userId, command, state, result, endedAt, now, opts);
    Audit.record(
      db,
      { userId, event: "command.acked", target: command.command_id, meta: { commandId: command.command_id, state } },
      now,
    );
    opts.metrics?.inc("commands_acked_total", { state });
    return { duplicate: false as const, ack: mapAck(getAckRow(db, userId, command.command_id)!), seq };
  });
  if (!outcome.duplicate) opts.notifier?.notify(userId);
  return { ok: true, ...outcome };
}
