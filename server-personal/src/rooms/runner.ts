import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import type { ChangeNotifier } from "../shared/http";
import { HttpError } from "../shared/http";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { isPaused } from "../policy/killswitch";
import { checkPolicyApproval, evaluatePolicy, policyApprovalHash, type EvaluatePolicyInput, type PolicyEvaluateResult } from "../policy/evaluate";
import type { GateDeps } from "../policy/gate";
import { writeHandoffResult } from "../jobs/handoffResult";
import { getRoomRow, recordRoomSummarySync, mapRoom, agentCountForRoom, type RoomView } from "./rooms";
import { mapAgent, type RoomAgentView } from "./agents";
import { createRoomTask, updateRoomTask, mapTask, type RoomTaskView } from "./tasks";
import { appendRoomMessage, listRoomMessages, mapMessage, type RoomMessageView } from "./messages";
import { listAgentMemory, memoryNamespace } from "./memory";
import { registerSharedFile } from "./workspace";
import { startRoomRun, finishRoomRun } from "./active";
import {
  LEADER_SYSTEM_PROMPT,
  SPECIALIST_SYSTEM_PROMPT,
  normalizeModelResponse,
  parseLeaderPlan,
  resolveOwnerAgent,
  type RoomModelProvider,
  type RoomModelRequest,
  type RoomModelResponse,
} from "./leader";
import { runSpecialist } from "./specialist";
import { runLeaderReview } from "./review";

export interface RunRoomTurnInput {
  prompt?: string;
  message?: string;
  modelProvider: RoomModelProvider;
  /** Hash-bound policy approval id returned by a previous `approval_required` response. */
  policyApprovalId?: string;
  approvalId?: string;
}

export interface RunRoomTurnOptions {
  now?: Date;
  metrics?: Metrics;
  notifier?: ChangeNotifier;
  gateDeps?: GateDeps;
  /** Injectable policy evaluator (defaults to the DB-backed evaluatePolicy). */
  policy?: (input: EvaluatePolicyInput) => PolicyEvaluateResult | Promise<PolicyEvaluateResult>;
}

export interface RunRoomTurnResult {
  ok: boolean;
  error?: string;
  room?: RoomView;
  leader?: RoomAgentView;
  tasks?: RoomTaskView[];
  messages?: RoomMessageView[];
  response?: string;
  costCents?: number;
  tokens?: number;
  handoffSeq?: number;
  modelCalls?: number;
  suppressed?: string[];
  approvalRequired?: boolean;
  approvalId?: string;
  approvalToken?: string;
  actionHash?: string;
  policyReason?: string;
}

function abortError(): Error {
  const err: any = new Error("room_aborted");
  err.name = "AbortError";
  return err;
}

async function callModel(
  provider: RoomModelProvider,
  req: RoomModelRequest,
  signal: AbortSignal,
): Promise<RoomModelResponse> {
  if (signal.aborted) throw abortError();
  let promise: Promise<RoomModelResponse | string>;
  try {
    promise = Promise.resolve(provider({ ...req, signal }));
  } catch (err) {
    throw err;
  }
  return await new Promise<RoomModelResponse>((resolve, reject) => {
    const onAbort = () => reject(abortError());
    signal.addEventListener("abort", onAbort, { once: true });
    promise.then(
      (value) => {
        signal.removeEventListener("abort", onAbort);
        resolve(normalizeModelResponse(value));
      },
      (err) => {
        signal.removeEventListener("abort", onAbort);
        reject(err);
      },
    );
  });
}

function recordUsage(
  db: Database,
  roomId: string,
  userId: string,
  agentId: string,
  usage: { tokens?: number; costCents?: number } | undefined,
  now: Date,
  metrics?: Metrics,
): { tokens: number; costCents: number } {
  const tokens = Math.max(0, Math.trunc(Number(usage?.tokens ?? 0) || 0));
  const costCents = Math.max(0, Math.trunc(Number(usage?.costCents ?? 0) || 0));
  db.query("UPDATE rooms SET spent_cents = spent_cents + ?, updated_at = ? WHERE id = ? AND user_id = ?").run(costCents, now.toISOString(), roomId, userId);
  db.query("UPDATE room_agents SET cost_cents = cost_cents + ?, tokens = tokens + ?, turns = turns + 1, updated_at = ? WHERE id = ? AND room_id = ? AND user_id = ?").run(
    costCents,
    tokens,
    now.toISOString(),
    agentId,
    roomId,
    userId,
  );
  db.query("UPDATE rooms SET turns_used = turns_used + 1, started_at = COALESCE(started_at, ?), updated_at = ? WHERE id = ? AND user_id = ?").run(
    now.toISOString(),
    now.toISOString(),
    roomId,
    userId,
  );
  try {
    db.query("INSERT INTO usage (user_id, kind, quantity, day, meta, created_at) VALUES (?, 'room_turn', 1, ?, ?, ?)").run(
      userId,
      now.toISOString().slice(0, 10),
      JSON.stringify({ roomId, agentId, cents: costCents, tokens }),
      now.toISOString(),
    );
  } catch {
    // usage visibility best-effort
  }
  metrics?.inc("room_model_calls_total");
  metrics?.inc("room_cost_cents_total", {}, costCents);
  return { tokens, costCents };
}

function roomStatusPausedOrClosed(db: Database, userId: string, roomId: string): string | null {
  const row = db.query("SELECT status FROM rooms WHERE id = ? AND user_id = ?").get(roomId, userId) as { status: string } | null;
  if (!row) return "room_not_found";
  if (row.status === "paused") return "room_paused";
  if (row.status === "cancelled") return "room_cancelled";
  if (row.status === "closed") return "room_closed";
  return null;
}

function agentBudgetBlocked(
  db: Database,
  userId: string,
  roomId: string,
  agentId: string,
  now: Date,
  metrics?: Metrics,
): boolean {
  const row = db
    .query("SELECT budget_cents, cost_cents FROM room_agents WHERE id = ? AND room_id = ? AND user_id = ?")
    .get(agentId, roomId, userId) as { budget_cents: number | null; cost_cents: number | null } | null;
  if (!row) return false;
  const budget = Number(row.budget_cents ?? 0);
  const spent = Number(row.cost_cents ?? 0);
  if (budget > 0 && spent >= budget) {
    Audit.record(db, { userId, event: "room.agent_budget_blocked", target: agentId, meta: { roomId, budgetCents: budget, spentCents: spent } }, now);
    metrics?.inc("room_agent_budget_blocks_total");
    return true;
  }
  return false;
}

export async function runRoomTurn(
  db: Database,
  config: Config,
  userId: string,
  roomId: string,
  input: RunRoomTurnInput,
  opts: RunRoomTurnOptions = {},
): Promise<RunRoomTurnResult> {
  const now = opts.now ?? new Date();
  const row = getRoomRow(db, userId, roomId);
  if (!row) return { ok: false, error: "room_not_found" };
  const statusError = roomStatusPausedOrClosed(db, userId, roomId);
  if (statusError) {
    Audit.record(db, { userId, event: "room.turn_blocked", target: roomId, meta: { reason: statusError } }, now);
    return { ok: false, error: statusError };
  }
  if (isPaused(db, userId, { routineId: roomId, agentId: roomId }).paused) {
    Audit.record(db, { userId, event: "room.turn_blocked", target: roomId, meta: { reason: "killswitch_paused" } }, now);
    return { ok: false, error: "killswitch_paused" };
  }
  if (Number(row.budget_cents ?? 0) > 0 && Number(row.spent_cents ?? 0) >= Number(row.budget_cents ?? 0)) {
    Audit.record(db, { userId, event: "room.budget_blocked", target: roomId, meta: { spentCents: Number(row.spent_cents), budgetCents: Number(row.budget_cents) } }, now);
    opts.metrics?.inc("room_budget_blocks_total");
    return { ok: false, error: "budget_exceeded" };
  }
  if (Number(row.max_turns ?? 0) > 0 && Number(row.turns_used ?? 0) >= Number(row.max_turns ?? 0)) {
    Audit.record(db, { userId, event: "room.turn_cap_blocked", target: roomId, meta: { turnsUsed: Number(row.turns_used), maxTurns: Number(row.max_turns) } }, now);
    return { ok: false, error: "turn_cap_exceeded" };
  }
  if (Number(row.time_limit_ms ?? 0) > 0 && row.started_at && now.getTime() - Date.parse(row.started_at) > Number(row.time_limit_ms)) {
    Audit.record(db, { userId, event: "room.time_limit_blocked", target: roomId, meta: {} }, now);
    return { ok: false, error: "time_limit_exceeded" };
  }
  const agentRows = db.query("SELECT * FROM room_agents WHERE room_id = ? AND user_id = ? AND status = 'active' ORDER BY created_at ASC, id ASC").all(roomId, userId) as any[];
  const agents = agentRows.map(mapAgent);
  if (agents.length === 0) return { ok: false, error: "no_agents" };
  const leader = agents.find((a) => a.role === "leader") ?? agents[0];
  const prompt = String(input.prompt ?? input.message ?? "").trim().slice(0, 8000) || "Review the room objective and continue.";
  // Policy gate outside the model: room.turn defaults to ask, explicit deny blocks before any model call.
  const policyPayload = {
    roomId,
    roomTitle: String(row.title ?? ""),
    objective: String(row.objective ?? ""),
    leaderAgentId: leader.id,
    prompt,
  };
  const policyScope = "room";
  const policyInput: EvaluatePolicyInput = {
    userId,
    tool: "rooms",
    action: "turn",
    scope: policyScope,
    target: roomId,
    payload: policyPayload,
    interactive: true,
    approvalId: input.policyApprovalId ?? input.approvalId,
    now,
  };
  let policyResult: PolicyEvaluateResult;
  try {
    policyResult = opts.policy
      ? await opts.policy(policyInput)
      : evaluatePolicy(db, policyInput, { config, now, metrics: opts.metrics });
  } catch (err) {
    policyResult = { decision: "deny", reason: `gate_error:${err instanceof Error ? err.message : "unknown"}`, ruleId: null };
  }
  if (policyResult.decision !== "allow") {
    const reason = policyResult.decision === "ask" ? "approval_required" : policyResult.reason || "policy_denied";
    Audit.record(
      db,
      {
        userId,
        event: "room.turn_blocked",
        target: roomId,
        meta: {
          reason,
          policyDecision: policyResult.decision,
          ruleId: policyResult.ruleId ?? null,
          approvalId: policyResult.approvalId ?? null,
        },
      },
      now,
    );
    if (policyResult.decision === "ask") {
      opts.metrics?.inc("room_policy_ask_total");
      return {
        ok: false,
        error: "approval_required",
        approvalRequired: true,
        approvalId: policyResult.approvalId,
        approvalToken: policyResult.approvalToken,
        actionHash: policyResult.actionHash,
        policyReason: policyResult.reason,
      };
    }
    opts.metrics?.inc("room_policy_denied_total");
    return {
      ok: false,
      error: reason === "approval_required" || reason.startsWith("approval_") ? reason : "policy_denied",
      approvalRequired: false,
      approvalId: policyResult.approvalId,
      policyReason: policyResult.reason,
    };
  }
  // Presented approvals are single-use and consumed atomically before the model effect.
  if (input.policyApprovalId ?? input.approvalId) {
    const approvalId = String(input.policyApprovalId ?? input.approvalId);
    const expectedHash = policyApprovalHash(policyPayload, policyScope, config);
    const consumed = checkPolicyApproval(db, {
      userId,
      approvalId,
      payload: policyPayload,
      scope: policyScope,
      config,
      now,
      metrics: opts.metrics,
      consume: true,
    });
    if (!consumed.ok || consumed.actionHash !== expectedHash) {
      const reason = consumed.code ?? "approval_required";
      Audit.record(db, { userId, event: "room.turn_blocked", target: roomId, meta: { reason, approvalId } }, now);
      opts.metrics?.inc("room_policy_denied_total");
      return { ok: false, error: reason, approvalRequired: false, approvalId, policyReason: policyResult.reason };
    }
  }
  if (agentBudgetBlocked(db, userId, roomId, leader.id, now, opts.metrics)) {
    return { ok: false, error: "agent_budget_exceeded" };
  }
  const controller = startRoomRun(roomId);
  const signal = controller.signal;
  const suppressed: string[] = [];
  let costCents = 0;
  let tokens = 0;
  let modelCalls = 0;
  try {
    const roomLite = { id: roomId, title: row.title as string, objective: (row.objective ?? "") as string };
    appendRoomMessage(db, userId, roomId, { senderType: "user", channel: "room", content: prompt }, { now, metrics: opts.metrics });
    const history = listRoomMessages(db, userId, roomId, { limit: 50 }).map((m) => ({
      role: m.senderType === "user" ? "user" : "assistant",
      content: m.content.slice(0, 4000),
    }));
    const leaderMemory = listAgentMemory(db, userId, roomId, leader.id);
    const leaderReq: RoomModelRequest = {
      room: roomLite,
      agent: leader,
      role: "leader",
      systemPrompt: `${LEADER_SYSTEM_PROMPT}\nLeader instructions: ${leader.instructions}\nMemory namespace: ${memoryNamespace(roomId, leader.id)}`,
      messages: history,
      memory: leaderMemory,
      memoryNamespace: memoryNamespace(roomId, leader.id),
      objective: roomLite.objective,
      untrusted: true,
      signal,
    };
    const leaderRes = await callModel(input.modelProvider, leaderReq, signal);
    modelCalls += 1;
    const lu = recordUsage(db, roomId, userId, leader.id, leaderRes.usage, now, opts.metrics);
    costCents += lu.costCents;
    tokens += lu.tokens;
    if (signal.aborted) throw abortError();
    const pausedCheck = roomStatusPausedOrClosed(db, userId, roomId);
    if (pausedCheck) return { ok: false, error: pausedCheck, costCents, tokens, modelCalls };
    if ((leaderRes as any).expandScope || (leaderRes as any).addAgents) suppressed.push("scope_expansion");

    const parsedPlan = parseLeaderPlan(leaderRes);
    const tasks: RoomTaskView[] = [];
    if (parsedPlan.length === 0) {
      const owner = resolveOwnerAgent(null, agents, leader, 0);
      tasks.push(
        createRoomTask(
          db,
          userId,
          roomId,
          { title: prompt.slice(0, 160), description: prompt, ownerAgentId: owner.id, createdByAgentId: leader.id },
          { now, metrics: opts.metrics },
        ),
      );
    } else {
      for (let i = 0; i < parsedPlan.length; i++) {
        const plan = parsedPlan[i];
        const owner = resolveOwnerAgent(plan.ownerRaw, agents, leader, i);
        tasks.push(
          createRoomTask(
            db,
            userId,
            roomId,
            { title: plan.title, description: plan.description, ownerAgentId: owner.id, createdByAgentId: leader.id },
            { now, metrics: opts.metrics },
          ),
        );
      }
    }
    const leaderText = leaderRes.text && parsedPlan.length === 0 ? leaderRes.text : `Decomposed into ${tasks.length} task(s) and assigned unique owners.`;
    appendRoomMessage(
      db,
      userId,
      roomId,
      { senderType: "agent", senderAgentId: leader.id, channel: "room", content: leaderText.slice(0, 8000), meta: { phase: "decompose", taskIds: tasks.map((t) => t.id) } },
      { now, metrics: opts.metrics },
    );

    // Specialists execute their assigned tasks and only ever write to the room channel.
    const reviewItems: { title: string; ownerName: string; result: string }[] = [];
    for (const task of tasks) {
      if (signal.aborted) throw abortError();
      const pausedNow = roomStatusPausedOrClosed(db, userId, roomId);
      if (pausedNow) return { ok: false, error: pausedNow, costCents, tokens, modelCalls };
      const owner = agents.find((a) => a.id === task.ownerAgentId) ?? leader;
      if (agentBudgetBlocked(db, userId, roomId, owner.id, now, opts.metrics)) {
        return { ok: false, error: "agent_budget_exceeded", costCents, tokens, modelCalls };
      }
      const memory = listAgentMemory(db, userId, roomId, owner.id);
      const res = await runSpecialist({
        room: roomLite,
        agent: owner,
        task: { title: task.title, description: task.description },
        messages: history,
        memory,
        memoryNamespace: memoryNamespace(roomId, owner.id),
        modelProvider: input.modelProvider,
        signal,
      });
      modelCalls += 1;
      const u = recordUsage(db, roomId, userId, owner.id, res.usage, now, opts.metrics);
      costCents += u.costCents;
      tokens += u.tokens;
      if (signal.aborted) throw abortError();
      const pausedAfter = roomStatusPausedOrClosed(db, userId, roomId);
      if (pausedAfter) return { ok: false, error: pausedAfter, costCents, tokens, modelCalls };
      const suppressedDirect = Boolean((res as any).toUser) || ((res as any).channel && (res as any).channel !== "room") || Boolean((res as any).handoff) || Boolean((res as any).notification);
      if (suppressedDirect) suppressed.push("specialist_direct_channel");
      if ((res as any).expandScope || (res as any).addAgents || (res as any).createRoom) suppressed.push("specialist_scope_expansion");
      if (Array.isArray(res.sharedFiles)) {
        for (const f of res.sharedFiles.slice(0, 5)) {
          if (!f || typeof f.name !== "string" || typeof f.content !== "string") continue;
          try {
            const shared = await registerSharedFile(db, config, userId, roomId, { name: f.name, data: f.content, agentId: owner.id, title: f.name }, { now, metrics: opts.metrics });
            appendRoomMessage(
              db,
              userId,
              roomId,
              { senderType: "agent", senderAgentId: owner.id, channel: "room", content: `Shared file ${shared.name} (sha256 ${shared.sha256.slice(0, 12)})`, meta: { phase: "shared_file", sharedFileId: shared.id, libraryItemId: shared.libraryItemId } },
              { now, metrics: opts.metrics },
            );
          } catch {
            suppressed.push("shared_file_failed");
          }
        }
      }
      const resultText = (res.text || "(no output)").slice(0, 8000);
      const updated = updateRoomTask(db, userId, roomId, task.id, { status: "done", result: resultText }, { now });
      tasks[tasks.findIndex((t) => t.id === task.id)] = updated;
      // Specialist message is forced into the room channel regardless of response fields.
      appendRoomMessage(
        db,
        userId,
        roomId,
        { senderType: "agent", senderAgentId: owner.id, channel: "room", content: resultText, meta: { phase: "specialist", taskId: task.id, ...(suppressedDirect ? { suppressedDirectChannel: true } : {}) } },
        { now, metrics: opts.metrics },
      );
      reviewItems.push({ title: task.title, ownerName: owner.name, result: resultText });
    }

    // Leader reviews specialist results and is the only path that responds to the user.
    if (agentBudgetBlocked(db, userId, roomId, leader.id, now, opts.metrics)) {
      return { ok: false, error: "agent_budget_exceeded", costCents, tokens, modelCalls };
    }
    const leaderMemoryFresh = listAgentMemory(db, userId, roomId, leader.id);
    const reviewRes = await runLeaderReview({
      room: roomLite,
      leader,
      tasks: reviewItems,
      messages: history,
      memory: leaderMemoryFresh,
      memoryNamespace: memoryNamespace(roomId, leader.id),
      modelProvider: input.modelProvider,
      signal,
    });
    modelCalls += 1;
    const ru = recordUsage(db, roomId, userId, leader.id, reviewRes.usage, now, opts.metrics);
    costCents += ru.costCents;
    tokens += ru.tokens;
    if (signal.aborted) throw abortError();
    const pausedFinal = roomStatusPausedOrClosed(db, userId, roomId);
    if (pausedFinal) return { ok: false, error: pausedFinal, costCents, tokens, modelCalls };
    if ((reviewRes as any).expandScope || (reviewRes as any).addAgents) suppressed.push("review_scope_expansion");
    const finalText = (reviewRes.text || reviewItems.map((r) => r.result).join("\n\n")).slice(0, 8000);
    appendRoomMessage(
      db,
      userId,
      roomId,
      { senderType: "agent", senderAgentId: leader.id, channel: "room", content: finalText, meta: { phase: "review" } },
      { now, metrics: opts.metrics },
    );
    const handoff = writeHandoffResult(
      db,
      userId,
      {
        jobId: `room_${roomId}_${now.getTime()}`,
        ref: roomId,
        title: `Room: ${roomLite.title}`,
        state: "done",
        result: JSON.stringify({ roomId, leader: leader.name, response: finalText, tasks: tasks.map((t) => ({ id: t.id, title: t.title, ownerAgentId: t.ownerAgentId, status: t.status })), costCents, tokens }),
        host: "server",
        endedAt: now,
      },
      { notifier: opts.notifier, metrics: opts.metrics, now },
    );
    const freshRoom = db.query("SELECT * FROM rooms WHERE id = ?").get(roomId) as any;
    recordRoomSummarySync(db, userId, freshRoom, now);
    Audit.record(
      db,
      {
        userId,
        event: "room.turn_completed",
        target: roomId,
        meta: { leader: leader.id, tasks: tasks.length, modelCalls, costCents, tokens, suppressed, handoffSeq: handoff.seq },
      },
      now,
    );
    return {
      ok: true,
      room: mapRoom(freshRoom, agentCountForRoom(db, roomId)),
      leader,
      tasks,
      messages: listRoomMessages(db, userId, roomId, { limit: 100 }),
      response: finalText,
      costCents,
      tokens,
      handoffSeq: handoff.seq,
      modelCalls,
      suppressed,
    };
  } catch (err) {
    if ((err as any)?.name === "AbortError" || signal.aborted) {
      Audit.record(db, { userId, event: "room.turn_cancelled", target: roomId, meta: { costCents, tokens, modelCalls } }, now);
      return { ok: false, error: "cancelled", costCents, tokens, modelCalls };
    }
    if (err instanceof HttpError) {
      Audit.record(db, { userId, event: "room.turn_failed", target: roomId, meta: { code: err.code } }, now);
      return { ok: false, error: err.code, costCents, tokens, modelCalls };
    }
    const message = err instanceof Error ? err.message : String(err);
    Audit.record(db, { userId, event: "room.turn_failed", target: roomId, meta: { error: message.slice(0, 120) } }, now);
    return { ok: false, error: "room_turn_failed", costCents, tokens, modelCalls };
  } finally {
    finishRoomRun(roomId, controller);
  }
}

export { mapAgent, mapTask, mapMessage };
