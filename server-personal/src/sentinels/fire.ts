import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import type { ChangeNotifier } from "../shared/http";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { insertChange } from "../sync/changes";
import { writeHandoffResult } from "../jobs/handoffResult";
import { gateEffect, requireGrant, type GateDeps, type GateInput, type GateResult } from "../policy/gate";
import { inQuietHours } from "../policy/evaluate";
import { mapTopic } from "./topics";
import { sha256Hex } from "../shared/ids";
import { getEvidenceRow, evidenceView, type WatchEvidenceView } from "./evidence";
import { validateCitationFields } from "./collect";

export interface FireOptions {
  now?: Date;
  metrics?: Metrics;
  notifier?: ChangeNotifier;
  gateDeps?: GateDeps;
  gate?: (input: GateInput) => Promise<GateResult> | GateResult;
  wakeCostCents?: number;
  /** Optional model/wake hook called only after relevance, budget, quiet hours and policy allow. */
  model?: (input: { topic: any; evidence: WatchEvidenceView; citations: any[] }) => Promise<unknown> | unknown;
  /** Optional email sender (e.g. sendMail); only invoked through the gate path with citations. */
  sendEmail?: (input: { userId?: string; to: string; subject: string; text: string; citations: any[] }) => Promise<unknown> | unknown;
  /** Optional single-use approval grant for the fire effect. */
  grantId?: string;
}

export interface FireResult {
  fired: boolean;
  deferred?: boolean;
  reason: string;
  decision?: string;
  evidence?: WatchEvidenceView;
  handoffSeq?: number;
  notificationSeq?: number;
  citations?: any[];
  costCents?: number;
  email?: "sent" | "blocked" | "none";
  emailDecision?: string;
  approvalId?: string;
  url?: string;
  actionHash?: string;
}

function updateTopicState(db: Database, userId: string, topicId: string, patch: Record<string, unknown>, now: Date): void {
  const row = db.query("SELECT state_json FROM watch_topics WHERE id = ? AND user_id = ?").get(topicId, userId) as any;
  if (!row) return;
  let state: any = {};
  try {
    state = JSON.parse(row.state_json ?? "{}");
  } catch {
    state = {};
  }
  const merged = { ...state, ...patch };
  db.query("UPDATE watch_topics SET state_json = ?, updated_at = ? WHERE id = ? AND user_id = ?").run(
    JSON.stringify(merged),
    now.toISOString(),
    topicId,
    userId,
  );
}

export async function fireSentinelEvidence(
  db: Database,
  config: Config,
  userId: string,
  topicId: string,
  evidenceId: string,
  opts: FireOptions = {},
): Promise<FireResult> {
  const now = opts.now ?? new Date();
  const topicRow = db.query("SELECT * FROM watch_topics WHERE id = ? AND user_id = ?").get(topicId, userId) as any;
  if (!topicRow) throw new Error("watch_topic_not_found");
  const topic = mapTopic(topicRow);
  const evRow = getEvidenceRow(db, userId, evidenceId);
  if (!evRow || evRow.topic_id !== topicId) throw new Error("watch_evidence_not_found");
  let evidence = evidenceView(evRow);
  if (evidence.fired) return { fired: false, reason: "already_fired", evidence };

  // Citations are mandatory for any fire path.
  const citationCheck = validateCitationFields(evidence.citations);
  if (!citationCheck.ok) {
    updateTopicState(db, userId, topicId, { lastRejectedEvidenceId: evidenceId, lastRejectedReason: citationCheck.reason, lastRejectedAt: now.toISOString() }, now);
    Audit.record(
      db,
      { userId, event: "sentinel.citation_rejected", target: evidenceId, meta: { topicId, reason: citationCheck.reason } },
      now,
    );
    opts.metrics?.inc("sentinel_citations_rejected_total", { reason: citationCheck.reason ?? "invalid" });
    return { fired: false, reason: citationCheck.reason ?? "citations_required", evidence };
  }
  const citations = citationCheck.citations;

  if (!evidence.changed) {
    updateTopicState(db, userId, topicId, { lastNoiseAt: now.toISOString(), lastNoiseEvidenceId: evidenceId }, now);
    opts.metrics?.inc("sentinel_noise_total", { reason: "unchanged" });
    return { fired: false, reason: "no_change", evidence };
  }

  // Relevance stored at collection time (or computed lazily with minimal lexical check).
  const threshold = evidence.threshold || Number(topic.filters?.threshold ?? 0.35);
  if (!evidence.relevant && (Number(topic.filters?.threshold ?? 0.35) > 0 || topic.objective.trim() !== "")) {
    updateTopicState(db, userId, topicId, { lastNoiseAt: now.toISOString(), lastNoiseEvidenceId: evidenceId, lastNoiseScore: evidence.relevance }, now);
    Audit.record(
      db,
      { userId, event: "sentinel.noise", target: evidenceId, meta: { topicId, score: evidence.relevance, threshold } },
      now,
    );
    opts.metrics?.inc("sentinel_noise_total", { reason: "below_threshold" });
    return { fired: false, reason: "not_relevant", evidence };
  }

  if (topic.quietHours && inQuietHours(topic.quietHours, now)) {
    updateTopicState(db, userId, topicId, { deferredEvidenceId: evidenceId, deferredAt: now.toISOString() }, now);
    Audit.record(db, { userId, event: "sentinel.deferred", target: evidenceId, meta: { topicId, reason: "quiet_hours" } }, now);
    opts.metrics?.inc("sentinel_deferred_total", { reason: "quiet_hours" });
    return { fired: false, deferred: true, reason: "quiet_hours", evidence };
  }

  const alertDay = now.toISOString().slice(0, 10);
  const alertsToday = topic.state?.alertDay === alertDay ? Number(topic.state?.alertsToday ?? 0) : 0;
  if (alertsToday >= topic.maxPerDay) {
    updateTopicState(db, userId, topicId, { lastFrequencyStopAt: now.toISOString(), lastFrequencyEvidenceId: evidenceId }, now);
    Audit.record(db, { userId, event: "sentinel.frequency_capped", target: topicId, meta: { evidenceId, alertsToday, maxPerDay: topic.maxPerDay } }, now);
    opts.metrics?.inc("sentinel_frequency_stops_total");
    return { fired: false, reason: "frequency_cap", evidence, citations };
  }

  const wakeCost = Math.max(0, Math.trunc(opts.wakeCostCents ?? 1));
  if (topic.budgetCents > 0 && topic.costCents + wakeCost > topic.budgetCents) {
    updateTopicState(db, userId, topicId, { lastBudgetStopAt: now.toISOString(), lastBudgetEvidenceId: evidenceId }, now);
    Audit.record(db, { userId, event: "sentinel.budget_exhausted", target: topicId, meta: { costCents: topic.costCents, budgetCents: topic.budgetCents } }, now);
    opts.metrics?.inc("sentinel_budget_stops_total");
    return { fired: false, reason: "budget_exhausted", evidence, citations };
  }

  const actionData = {
    topicId,
    evidenceId,
    objective: topic.objective,
    citations,
    untrusted: true,
    summary: evidence.summary,
  };
  const grantId = typeof opts.grantId === "string" && opts.grantId.trim() ? opts.grantId.trim() : undefined;
  const gateInput: GateInput = {
    userId,
    tool: "sentinel",
    action: "fire",
    actionData,
    scope: "watch_topic",
    target: topicId,
    context: { externalOutput: false, untrusted: true, grantId },
    now,
    metrics: opts.metrics,
  };
  const gate = opts.gate ? await opts.gate(gateInput) : await gateEffect(db, config, gateInput, opts.gateDeps ?? {});
  if (gate.decision !== "allow") {
    Audit.record(
      db,
      { userId, event: gate.decision === "ask" ? "sentinel.awaiting_approval" : "sentinel.denied", target: topicId, meta: { evidenceId, reason: gate.reason, approvalId: gate.approvalId ?? null } },
      now,
    );
    return { fired: false, reason: gate.reason, decision: gate.decision, evidence, citations, approvalId: gate.approvalId, url: gate.url, actionHash: gate.actionHash };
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
      Audit.record(
        db,
        { userId, event: "sentinel.denied", target: topicId, meta: { evidenceId, reason: `grant_${consumed.reason ?? "invalid"}` } },
        now,
      );
      return { fired: false, reason: `grant_${consumed.reason ?? "invalid"}`, decision: "deny", evidence, citations };
    }
  }

  let modelResult: unknown = null;
  if (opts.model) {
    try {
      modelResult = await opts.model({ topic, evidence, citations });
      opts.metrics?.inc("sentinel_model_calls_total");
    } catch {
      modelResult = null;
    }
  }

  const resultPayload = {
    type: "sentinel",
    topicId,
    topicName: topic.name,
    evidenceId,
    objective: topic.objective,
    citations,
    summary: evidence.summary,
    untrusted: true,
    modelResult: modelResult === undefined ? null : modelResult,
    firedAt: now.toISOString(),
  };
  const handoff = writeHandoffResult(
    db,
    userId,
    {
      jobId: `sentinel_${topicId}_${evidenceId}`,
      ref: topicId,
      title: `Sentinel: ${topic.name}`,
      state: "done",
      result: JSON.stringify(resultPayload),
      host: "server",
      endedAt: now,
    },
    { notifier: opts.notifier, metrics: opts.metrics, now },
  );
  const notificationId = `notification_sentinel_${evidenceId}`;
  const notificationSeq = insertChange(
    db,
    userId,
    {
      entity: "notification",
      id: notificationId,
      deleted: false,
      stamp: now.toISOString(),
      payload: {
        id: notificationId,
        title: `Sentinel: ${topic.name}`,
        body: (evidence.summary ?? "Relevant change detected").slice(0, 500),
        source: "sentinel",
        topicId,
        evidenceId,
        citations,
        untrusted: true,
        createdAt: now.toISOString(),
      },
    },
    now,
  );
  let emailResult: unknown = null;
  let emailStatus: FireResult["email"] = "none";
  let emailDecision: string | undefined;
  const emailTo = topic.filters && typeof topic.filters.email === "string" ? topic.filters.email : null;
  if (emailTo && opts.sendEmail) {
    const citationText = citations.map((c) => `- ${c.url} (${c.time}) sha256:${c.sha256} digest:${c.digest}`).join("\n");
    const emailSubject = `Sentinel: ${topic.name}`;
    const emailText = `${evidence.summary ?? "Relevant change detected"}\n\nCitations:\n${citationText}`;
    // External email output is a separate effect from the in-app card: it goes through its
    // own gate with externalOutput=true (auto-review/fail-closed) and never bypasses policy.
    const emailGateInput: GateInput = {
      userId,
      tool: "sentinel",
      action: "email",
      actionData: {
        topicId,
        evidenceId,
        to: emailTo,
        subject: emailSubject,
        textSha256: sha256Hex(emailText),
        citations,
        untrusted: true,
      },
      scope: "watch_topic",
      target: topicId,
      context: { externalOutput: true, text: `${emailSubject}\n${emailText}`, untrusted: true },
      now,
      metrics: opts.metrics,
    };
    const emailGate = opts.gate
      ? await opts.gate(emailGateInput)
      : await gateEffect(db, config, emailGateInput, opts.gateDeps ?? {});
    emailDecision = emailGate.decision;
    if (emailGate.decision === "allow") {
      try {
        emailResult = await opts.sendEmail({
          userId,
          to: emailTo,
          subject: emailSubject,
          text: emailText,
          citations,
        });
        emailStatus = "sent";
      } catch {
        emailResult = { ok: false };
        emailStatus = "blocked";
      }
    } else {
      emailStatus = "blocked";
      Audit.record(
        db,
        {
          userId,
          event: emailGate.decision === "ask" ? "sentinel.email_awaiting_approval" : "sentinel.email_denied",
          target: topicId,
          meta: { evidenceId, reason: emailGate.reason, approvalId: emailGate.approvalId ?? null },
        },
        now,
      );
    }
  }
  const costCents = topic.costCents + wakeCost;
  db.query("UPDATE watch_evidence SET relevant = 1, relevance = ?, fired = 1 WHERE id = ? AND user_id = ?").run(
    evidence.relevance || 1,
    evidenceId,
    userId,
  );
  const freshStateRow = db.query("SELECT state_json FROM watch_topics WHERE id = ? AND user_id = ?").get(topicId, userId) as
    | { state_json?: string | null }
    | null;
  let freshState: Record<string, any> = {};
  try {
    freshState = JSON.parse(freshStateRow?.state_json ?? "{}");
  } catch {
    freshState = {};
  }
  const freshAlertsToday = freshState.alertDay === alertDay ? Number(freshState.alertsToday ?? 0) : 0;
  db.query("UPDATE watch_topics SET cost_cents = ?, state_json = ?, updated_at = ? WHERE id = ? AND user_id = ?").run(
    costCents,
    JSON.stringify({
      ...freshState,
      alertDay,
      alertsToday: freshAlertsToday + 1,
      lastFiredAt: now.toISOString(),
      lastFiredEvidenceId: evidenceId,
    }),
    now.toISOString(),
    topicId,
    userId,
  );
  try {
    db.query("INSERT INTO usage (user_id, kind, quantity, day, meta, created_at) VALUES (?, 'sentinel_cost', ?, ?, ?, ?)").run(
      userId,
      wakeCost,
      now.toISOString().slice(0, 10),
      JSON.stringify({ topicId, evidenceId, cents: wakeCost, delivery: emailResult ? "card+handoff+email" : "card+handoff" }),
      now.toISOString(),
    );
  } catch {
    // usage best-effort
  }
  Audit.record(
    db,
    {
      userId,
      event: "sentinel.fired",
      target: topicId,
      meta: { evidenceId, handoffSeq: handoff.seq, notificationSeq, citations: citations.length, costCents, email: Boolean(emailTo && opts.sendEmail) },
    },
    now,
  );
  opts.metrics?.inc("sentinel_fires_total");
  opts.metrics?.inc("sentinel_cost_cents_total", {}, wakeCost);
  opts.metrics?.setGauge("sentinel_cost_cents", costCents, { topicId });
  // writeHandoffResult above already notifies once for the fired sentinel.
  evidence = evidenceView(getEvidenceRow(db, userId, evidenceId)!);
  return { fired: true, reason: "fired", decision: "allow", evidence, handoffSeq: handoff.seq, notificationSeq, citations, costCents, email: emailStatus, emailDecision };
}
