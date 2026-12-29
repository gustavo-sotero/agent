import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import type { ChangeNotifier } from "../shared/http";
import { HttpError } from "../shared/http";
import { newId, randomToken, sha256Hex } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { gateEffect, requireGrant, type GateDeps, type GateInput, type GateResult } from "../policy/gate";
import { ApprovalError, verifyApprovalToken } from "../policy/approvals";
import { createRelayFromConfig, formatRelayError } from "./transport/relay";
import {
  MailConfigError,
  MailDailyLimitError,
  MailTransportError,
  type OutboundTransport,
} from "./transport/outbound";
import { getMailIdentity } from "./identities";
import { reserveMailSend } from "./rateLimit";
import {
  ASSISTANT_DISCLOSURE_LINE,
  cancelMailDraft,
  createMailDraft,
  draftBody,
  draftView,
  getMailDraftRow,
  normalizeRecipients,
} from "./drafts";
import { createMailThread, recordThreadSync, touchThread } from "./threads";
import { insertMessage, messageView, parseJsonArray } from "./messages";

export interface SendMailOptions {
  now?: Date;
  metrics?: Metrics;
  notifier?: ChangeNotifier;
  relay?: OutboundTransport;
  relayOverrides?: any;
  gateDeps?: GateDeps;
  gate?: (input: GateInput) => Promise<GateResult> | GateResult;
  idempotencyKey?: string | null;
  notification?: boolean;
}

export type SendMailResult =
  | {
      ok: true;
      duplicate: boolean;
      message: ReturnType<typeof messageView>;
      thread: { id: string; subject: string; label: string; messageCount: number; ownerOnly: boolean };
      draftId: string | null;
      relayId: string | null;
      recipients: { to: string[]; cc: string[]; bcc: string[] };
    }
  | {
      ok: false;
      approvalRequired: boolean;
      status: string;
      reason: string;
      gate: GateResult;
      approvalId?: string;
      url?: string;
      actionHash?: string;
    };

function mapMailError(err: unknown): HttpError {
  const formatted = formatRelayError(err);
  if (err instanceof MailDailyLimitError) return new HttpError(429, formatted.code, formatted.message);
  if (err instanceof MailConfigError) return new HttpError(503, formatted.code, formatted.message);
  if (err instanceof MailTransportError) {
    if (err.code === "mail_validation_error") return new HttpError(422, formatted.code, formatted.message);
    if (err.code === "mail_relay_auth_error") return new HttpError(502, formatted.code, formatted.message);
    return new HttpError(502, formatted.code, formatted.message);
  }
  return new HttpError(502, "mail_error", formatted.message);
}

function appendDisclosure(body: string, enabled: boolean): string {
  if (!enabled) return body;
  if (body.includes(ASSISTANT_DISCLOSURE_LINE)) return body;
  return body.trimEnd() ? `${body.trimEnd()}\n\n${ASSISTANT_DISCLOSURE_LINE}` : ASSISTANT_DISCLOSURE_LINE;
}

export async function sendMail(
  db: Database,
  config: Config,
  userId: string,
  input: any,
  opts: SendMailOptions = {},
): Promise<SendMailResult> {
  const now = opts.now ?? new Date();
  if (!input || typeof input !== "object" || Array.isArray(input)) {
    throw new HttpError(422, "validation_error", "Request body must be a JSON object");
  }
  const identity = getMailIdentity(db, userId, config);
  if (!identity.enabled) throw new HttpError(403, "mail_disabled", "Mail identity is disabled");

  let draftRow: any;
  const draftIdInput = typeof input.draftId === "string" ? input.draftId.trim() : typeof input.draft_id === "string" ? input.draft_id.trim() : "";
  if (draftIdInput) {
    draftRow = getMailDraftRow(db, userId, draftIdInput);
    if (!draftRow) throw new HttpError(404, "mail_draft_not_found", "Draft not found");
    if (draftRow.state === "sent") {
      const sent = draftRow.sent_message_id
        ? db.query("SELECT * FROM mail_messages WHERE id = ? AND user_id = ?").get(draftRow.sent_message_id, userId)
        : null;
      if (sent) {
        const threadRow = db.query("SELECT * FROM mail_threads WHERE id = ?").get(sent.thread_id) as any;
        return {
          ok: true,
          duplicate: true,
          message: messageView(sent, config),
          thread: {
            id: threadRow.id,
            subject: threadRow.subject,
            label: threadRow.label,
            messageCount: Number(threadRow.message_count ?? 0),
            ownerOnly: Boolean(threadRow.owner_only),
          },
          draftId: draftRow.id,
          relayId: null,
          recipients: { to: parseJsonArray(draftRow.to_json), cc: parseJsonArray(draftRow.cc_json), bcc: parseJsonArray(draftRow.bcc_json) },
        };
      }
    }
    if (draftRow.state !== "draft") throw new HttpError(409, "mail_draft_not_draft", `Draft is ${draftRow.state}`);
  } else {
    // Composed send: persist a draft for idempotency and validation.
    const idem =
      typeof input.idempotencyKey === "string" && input.idempotencyKey.trim()
        ? input.idempotencyKey.trim()
        : typeof opts.idempotencyKey === "string" && opts.idempotencyKey.trim()
          ? opts.idempotencyKey.trim()
          : null;
    if (idem) {
      const existing = db.query("SELECT * FROM mail_drafts WHERE user_id = ? AND idempotency_key = ?").get(userId, idem) as any;
      if (existing?.state === "sent") {
        const sent = existing.sent_message_id
          ? db.query("SELECT * FROM mail_messages WHERE id = ? AND user_id = ?").get(existing.sent_message_id, userId)
          : null;
        if (sent) {
          const threadRow = db.query("SELECT * FROM mail_threads WHERE id = ?").get(sent.thread_id) as any;
          return {
            ok: true,
            duplicate: true,
            message: messageView(sent, config),
            thread: {
              id: threadRow.id,
              subject: threadRow.subject,
              label: threadRow.label,
              messageCount: Number(threadRow.message_count ?? 0),
              ownerOnly: Boolean(threadRow.owner_only),
            },
            draftId: existing.id,
            relayId: null,
            recipients: { to: parseJsonArray(existing.to_json), cc: parseJsonArray(existing.cc_json), bcc: parseJsonArray(existing.bcc_json) },
          };
        }
      } else if (existing?.state === "draft") {
        draftRow = existing;
      }
    }
    if (!draftRow) {
      const created = createMailDraft(db, config, userId, input, { now, metrics: opts.metrics, idempotencyKey: idem });
      draftRow = getMailDraftRow(db, userId, created.draft.id)!;
    }
  }

  const to = parseJsonArray(draftRow.to_json);
  const cc = parseJsonArray(draftRow.cc_json);
  const bcc = parseJsonArray(draftRow.bcc_json);
  const subject = String(draftRow.subject ?? "");
  if (to.length === 0) throw new HttpError(422, "validation_error", "At least one recipient is required");
  const disclosure = Boolean(draftRow.assistant_disclosure);
  const body = appendDisclosure(draftBody(draftRow, config), disclosure);
  const from = identity.address ?? config.mailEgressFrom ?? "";
  const idempotencyKey =
    draftRow.idempotency_key ||
    (typeof input.idempotencyKey === "string" && input.idempotencyKey.trim() ? input.idempotencyKey.trim() : "") ||
    (typeof opts.idempotencyKey === "string" && opts.idempotencyKey.trim() ? opts.idempotencyKey.trim() : "") ||
    `mail_${draftRow.id}`;
  const targetThread = draftRow.thread_id ?? undefined;

  const actionData = {
    from,
    to,
    cc,
    bcc,
    subject,
    bodySha256: sha256Hex(body),
    assistantDisclosure: disclosure,
  };

  let grantId: string | undefined;
  const approvalRef = input.grantId ?? input.approvalId ?? input.approvalToken ?? input.token;
  if (typeof approvalRef === "string" && approvalRef.trim() !== "") {
    if (/^apr_/.test(approvalRef.trim())) {
      grantId = approvalRef.trim();
    } else {
      try {
        const row = verifyApprovalToken(db, approvalRef.trim(), config.approvalHmacKey, { now, metrics: opts.metrics });
        if (row.user_id !== userId) throw new HttpError(403, "invalid_token", "Approval token is not owned by this user");
        grantId = row.id;
      } catch (err) {
        if (err instanceof ApprovalError) throw new HttpError(err.status, err.code, err.message);
        throw err;
      }
    }
  }

  const gateInput: GateInput = {
    userId,
    tool: "mail_send",
    action: "send",
    actionData,
    scope: "mail",
    target: targetThread ?? "send",
    context: {
      externalOutput: true,
      text: body || subject,
      context: { replyAllRecipients: { to, cc, bcc } },
      grantId,
      approvedActionHash: typeof input.approvedActionHash === "string" ? input.approvedActionHash : typeof input.actionHash === "string" ? input.actionHash : undefined,
    },
    now,
    metrics: opts.metrics,
  };
  const gate = opts.gate ? await opts.gate(gateInput) : await gateEffect(db, config, gateInput, opts.gateDeps ?? {});
  if (gate.decision !== "allow") {
    Audit.record(
      db,
      {
        userId,
        event: "mail.send_blocked",
        target: draftRow.id,
        meta: { decision: gate.decision, reason: gate.reason, approvalId: gate.approvalId ?? null },
      },
      now,
    );
    return {
      ok: false,
      approvalRequired: gate.decision === "ask",
      status: gate.status,
      reason: gate.reason,
      gate,
      approvalId: gate.approvalId,
      url: gate.url,
      actionHash: gate.actionHash,
    };
  }
  if (grantId) {
    const consumed = requireGrant(db, {
      grantId,
      actionHash: gate.actionHash ?? sha256Hex(`${JSON.stringify(actionData)}|mail`),
      userId,
      now,
      metrics: opts.metrics,
    });
    if (!consumed.ok) {
      return {
        ok: false,
        approvalRequired: false,
        status: "denied",
        reason: `grant_${consumed.reason ?? "invalid"}`,
        gate: { ...gate, decision: "deny", status: "denied", reason: `grant_${consumed.reason ?? "invalid"}` },
      };
    }
  }

  let reservation: { usageId: number; day: string; limit: number };
  try {
    reservation = reserveMailSend(db, config, userId, now);
  } catch (err) {
    if (err instanceof MailDailyLimitError) throw new HttpError(429, err.code, err.message);
    throw err;
  }

  const relay = opts.relay ?? createRelayFromConfig(config, opts.relayOverrides ?? {});
  if (!relay.isConfigured()) {
    updateUsageMeta(db, reservation.usageId, { status: "failed", error: "mail_egress_not_configured" });
    throw new HttpError(503, "mail_egress_not_configured", "Outbound mail relay is not configured; no message was sent");
  }
  const recipients = [...new Set([...to, ...cc, ...bcc])];
  const headers: Record<string, string> = {};
  if (cc.length) headers.Cc = cc.join(", ");
  // Bcc must not be exposed as a header to the relay/provider; recipients already include it.
  let relayResult: any;
  try {
    relayResult = await relay.send(
      db,
      userId,
      {
        from,
        to: recipients,
        subject,
        text: body,
        headers,
        idempotencyKey,
      },
      { now, metrics: opts.metrics },
    );
  } catch (err) {
    updateUsageMeta(db, reservation.usageId, { status: "failed", error: formatRelayError(err).code });
    throw mapMailError(err);
  }
  updateUsageMeta(db, reservation.usageId, { status: "sent", idempotencyKey, relayId: relayResult?.id ?? null });

  let threadId = draftRow.thread_id as string | null;
  let threadView: any;
  if (!threadId) {
    const created = createMailThread(db, userId, { subject, ownerOnly: true }, now);
    threadId = created.id;
    threadView = created;
  } else {
    const exists = db.query("SELECT id FROM mail_threads WHERE id = ? AND user_id = ?").get(threadId, userId);
    if (!exists) {
      const created = createMailThread(db, userId, { subject, ownerOnly: true }, now);
      threadId = created.id;
      threadView = created;
    }
  }
  const domain = (from.split("@")[1] || "agent.local").replace(/[^A-Za-z0-9.-]/g, "") || "agent.local";
  const messageId = `<${newId("out")}.${randomToken(6)}@${domain}>`;
  const row = insertMessage(db, {
    userId,
    threadId,
    messageId,
    direction: "outbound",
    from: from || null,
    to,
    cc,
    bcc,
    subject,
    body,
    attachments: [],
    references: draftRow.in_reply_to ? [draftRow.in_reply_to] : [],
    inReplyTo: draftRow.in_reply_to ?? null,
    headers,
    untrusted: false,
    ownerFlag: true,
    sentAt: now.toISOString(),
    now,
    config,
  });
  db.query("UPDATE mail_drafts SET state = 'sent', sent_message_id = ?, updated_at = ? WHERE id = ? AND user_id = ?").run(
    row.id,
    now.toISOString(),
    draftRow.id,
    userId,
  );
  const updatedThread = touchThread(db, userId, threadId, { lastMessageAt: now.toISOString() }, now);
  recordThreadSync(db, userId, updatedThread, now, false);
  Audit.record(
    db,
    {
      userId,
      event: "mail.sent",
      target: row.id,
      meta: {
        draftId: draftRow.id,
        recipients: recipients.length,
        cc: cc.length,
        bcc: bcc.length,
        relayId: relayResult?.id ?? null,
        idempotencyKey,
      },
    },
    now,
  );
  opts.metrics?.inc("mail_sent_total", { outcome: "sent" });
  opts.notifier?.notify(userId);
  return {
    ok: true,
    duplicate: false,
    message: messageView(row, config),
    thread: {
      id: updatedThread.id,
      subject: updatedThread.subject,
      label: updatedThread.label,
      messageCount: updatedThread.messageCount,
      ownerOnly: updatedThread.ownerOnly,
    },
    draftId: draftRow.id,
    relayId: relayResult?.id ?? null,
    recipients: { to, cc, bcc },
  };
}

function updateUsageMeta(db: Database, usageId: number, meta: Record<string, unknown>): void {
  try {
    db.query("UPDATE usage SET meta = ? WHERE id = ?").run(JSON.stringify(meta), usageId);
  } catch {
    // ignore
  }
}

export { cancelMailDraft };
