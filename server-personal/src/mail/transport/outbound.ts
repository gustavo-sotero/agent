import type { Database } from "bun:sqlite";
import type { Config } from "../../shared/config";
import { reserveUsage } from "../../policy/limits";
import { Audit } from "../../observability/audit";
import type { Metrics } from "../../observability/metrics";

export class MailTransportError extends Error {
  code: string;
  status?: number;
  retryable: boolean;
  constructor(code: string, message: string, opts: { status?: number; retryable?: boolean } = {}) {
    super(message);
    this.name = "MailTransportError";
    this.code = code;
    this.status = opts.status;
    this.retryable = Boolean(opts.retryable);
  }
}

export class MailConfigError extends MailTransportError {
  constructor(code: string, message: string) {
    super(code, message, { retryable: false });
    this.name = "MailConfigError";
  }
}

export class MailValidationError extends MailTransportError {
  constructor(message: string, status?: number) {
    super("mail_validation_error", message, { status, retryable: false });
    this.name = "MailValidationError";
  }
}

export class MailAuthError extends MailTransportError {
  constructor(message: string, status?: number) {
    super("mail_relay_auth_error", message, { status, retryable: false });
    this.name = "MailAuthError";
  }
}

export class MailDailyLimitError extends MailTransportError {
  constructor(limit: number, used: number) {
    super("mail_daily_limit", `Daily mail egress limit (${limit}) reached (used ${used})`, { retryable: false });
    this.name = "MailDailyLimitError";
  }
}

export class MailDeliveryError extends MailTransportError {
  constructor(code: string, message: string, opts: { status?: number; retryable?: boolean } = {}) {
    super(code, message, opts);
    this.name = "MailDeliveryError";
  }
}

export interface OutboundMailMessage {
  from?: string;
  to: string | string[];
  subject: string;
  text?: string;
  html?: string;
  headers?: Record<string, string>;
  idempotencyKey?: string;
  dkim?: {
    domain?: string;
    selector?: string;
    privateKey?: string;
    dmarcPolicy?: string;
  };
}

export interface RelaySendResult {
  ok: true;
  id: string | null;
  status: number;
  idempotencyKey: string;
  attempts: number;
  usageId?: number;
}

export interface OutboundTransport {
  readonly name: string;
  isConfigured(): boolean;
  send(
    db: Database,
    userId: string,
    message: OutboundMailMessage,
    opts?: { now?: Date; metrics?: Metrics; sleep?: (ms: number) => Promise<void> },
  ): Promise<RelaySendResult>;
}

export function isValidMailAddress(addr: string): boolean {
  return typeof addr === "string" && addr.length <= 254 && /^[^\s@<>]+@[^\s@<>]+\.[^\s@<>]+$/.test(addr.trim());
}

export function reserveMailEgress(
  db: Database,
  userId: string,
  limit: number,
  now: Date,
): { usageId: number; day: string } {
  const day = now.toISOString().slice(0, 10);
  const res = reserveUsage(db, {
    userId,
    kind: "mail_outbound",
    limit,
    day,
    now,
    meta: { status: "reserved" },
  });
  if (!res.allowed) {
    Audit.record(db, { userId, event: "mail.outbound_refused", target: "mail_egress", meta: { reason: "daily_limit", limit, used: res.used } }, now);
    throw new MailDailyLimitError(limit, res.used);
  }
  return { usageId: res.usageId!, day };
}

export interface RelayConfig {
  endpoint: string;
  apiKey: string;
  from: string;
  dailyLimit?: number;
  dkimDomain?: string;
  dkimSelector?: string;
  dkimPrivateKey?: string;
  dmarcPolicy?: string;
  timeoutMs?: number;
  maxAttempts?: number;
  retryDelayMs?: number;
  fetchImpl?: typeof fetch;
}

export function relayConfigFromAppConfig(config: Config, overrides: Partial<RelayConfig> = {}): Partial<RelayConfig> {
  return {
    endpoint: config.mailEgressUrl,
    apiKey: config.mailEgressApiKey,
    from: config.mailEgressFrom,
    dailyLimit: config.mailEgressDailyLimit,
    dkimDomain: config.mailEgressDkimDomain,
    dkimSelector: config.mailEgressDkimSelector,
    dkimPrivateKey: config.mailEgressDkimKey,
    ...overrides,
  };
}
