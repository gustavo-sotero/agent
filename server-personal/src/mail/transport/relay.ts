import type { Database } from "bun:sqlite";
import { createHash, createSign } from "node:crypto";
import type { Config } from "../../shared/config";
import type { Metrics } from "../../observability/metrics";
import { Audit } from "../../observability/audit";
import { randomToken } from "../../shared/ids";
import { pinnedFetch } from "../../net/pinnedFetch";
import {
  MailAuthError,
  MailConfigError,
  MailDailyLimitError,
  MailDeliveryError,
  MailValidationError,
  isValidMailAddress,
  relayConfigFromAppConfig,
  reserveMailEgress,
  type OutboundMailMessage,
  type OutboundTransport,
  type RelayConfig,
  type RelaySendResult,
} from "./outbound";

export const DEFAULT_RELAY_FROM = "noreply@localhost";

function validateRelayConfig(raw: Partial<RelayConfig>): RelayConfig {
  if (!raw.endpoint || raw.endpoint.trim() === "") {
    throw new MailConfigError(
      "mail_egress_not_configured",
      "Outbound mail relay is not configured (MAIL_EGRESS_URL is missing); no message was sent",
    );
  }
  let url: URL;
  try {
    url = new URL(raw.endpoint.trim());
  } catch {
    throw new MailConfigError("mail_egress_not_configured", "MAIL_EGRESS_URL is not a valid URL");
  }
  if (url.protocol !== "https:") {
    throw new MailConfigError("mail_egress_https_required", "Outbound mail relay must use HTTPS on port 443");
  }
  if (url.port !== "" && url.port !== "443") {
    throw new MailConfigError("mail_egress_https_required", "Outbound mail relay must use HTTPS on port 443");
  }
  if (!raw.apiKey || raw.apiKey.trim() === "") {
    throw new MailConfigError(
      "mail_egress_not_configured",
      "Outbound mail relay credentials are not configured (MAIL_EGRESS_API_KEY_FILE is missing); no message was sent",
    );
  }
  if (!raw.from || !isValidMailAddress(raw.from)) {
    throw new MailConfigError("mail_egress_not_configured", "MAIL_EGRESS_FROM is missing or invalid");
  }
  return {
    endpoint: url.toString(),
    apiKey: raw.apiKey.trim(),
    from: raw.from.trim(),
    dailyLimit: raw.dailyLimit,
    dkimDomain: raw.dkimDomain,
    dkimSelector: raw.dkimSelector,
    dkimPrivateKey: raw.dkimPrivateKey,
    dmarcPolicy: raw.dmarcPolicy ?? "reject",
    timeoutMs: raw.timeoutMs ?? 15_000,
    maxAttempts: Math.max(1, Math.min(5, raw.maxAttempts ?? 3)),
    retryDelayMs: raw.retryDelayMs ?? 250,
    fetchImpl: raw.fetchImpl,
  };
}

function normalizeLine(value: string): string {
  return value.replace(/\r?\n/g, " ").trim();
}

function relaxedHeader(name: string, value: string): string {
  return `${name.toLowerCase()}:${value.replace(/\r?\n/g, " ").replace(/\s+/g, " ").trim()}`;
}

/**
 * Builds a DKIM-Signature header value (rsa-sha256, relaxed/simple) for the message when
 * a private key and domain are configured. Never logs the key or body.
 */
export function buildDkimSignature(
  message: { from: string; to: string[]; subject: string; body: string; headers?: Record<string, string> },
  opts: { domain?: string; selector?: string; privateKey?: string; now?: Date },
): string | null {
  if (!opts.privateKey || !opts.domain) return null;
  const selector = opts.selector || "mail";
  const fromHeader = message.headers?.from ?? message.from;
  const toHeader = message.headers?.to ?? message.to.join(", ");
  const subjectHeader = message.headers?.subject ?? message.subject;
  const dateHeader = message.headers?.date ?? (opts.now ?? new Date()).toUTCString();
  const headerNames = ["from", "to", "subject", "date"];
  const headerValues = [fromHeader, toHeader, subjectHeader, dateHeader];
  const canonicalHeaders = headerNames.map((h, i) => relaxedHeader(h, headerValues[i])).join("\r\n");
  const canonicalBody = message.body.replace(/\r?\n/g, "\r\n").replace(/\r?\n+$/, "") + "\r\n";
  const bodyHash = createHash("sha256").update(canonicalBody, "utf8").digest("base64");
  const timestamp = Math.floor((opts.now ?? new Date()).getTime() / 1000);
  const dkimPrefix = `v=1; a=rsa-sha256; c=relaxed/simple; d=${opts.domain}; s=${selector}; t=${timestamp}; h=${headerNames.join(":" )}; bh=${bodyHash}; b=`;
  const signingInput = `${canonicalHeaders}\r\ndkim-signature:${relaxedHeader("dkim-signature", dkimPrefix).slice("dkim-signature:".length)}`;
  let signature = "";
  try {
    const signer = createSign("RSA-SHA256");
    signer.update(signingInput, "utf8");
    signer.end();
    signature = signer.sign(opts.privateKey, "base64");
  } catch {
    return null;
  }
  return `${dkimPrefix}${signature}`;
}

export class OutboundRelay implements OutboundTransport {
  readonly name = "https_relay";
  readonly config: RelayConfig;

  constructor(config: Partial<RelayConfig>) {
    this.config = validateRelayConfig(config);
  }

  isConfigured(): boolean {
    return true;
  }

  async send(
    db: Database,
    userId: string,
    message: OutboundMailMessage,
    opts: { now?: Date; metrics?: Metrics; sleep?: (ms: number) => Promise<void> } = {},
  ): Promise<RelaySendResult> {
    const now = opts.now ?? new Date();
    const from = (message.from ?? this.config.from).trim();
    const recipients = (Array.isArray(message.to) ? message.to : [message.to]).map((t) => String(t).trim());
    if (!isValidMailAddress(from)) throw new MailValidationError("Sender address is invalid");
    if (recipients.length === 0 || recipients.some((r) => !isValidMailAddress(r))) {
      throw new MailValidationError("Recipient address is invalid");
    }
    if (typeof message.subject !== "string" || message.subject.trim() === "" || message.subject.length > 998) {
      throw new MailValidationError("Subject is required");
    }
    if (
      (typeof message.text !== "string" || message.text === "") &&
      (typeof message.html !== "string" || message.html === "")
    ) {
      throw new MailValidationError("Message text or html body is required");
    }
    const idempotencyKey = (message.idempotencyKey ?? `mail_${randomToken(16)}`).trim();
    if (!idempotencyKey || idempotencyKey.length > 256) throw new MailValidationError("idempotencyKey is invalid");

    let usageId: number | undefined;
    const limit = this.config.dailyLimit;
    if (limit !== undefined) {
      const reserved = reserveMailEgress(db, userId, limit, now);
      usageId = reserved.usageId;
    }

    const bodyForDkim = typeof message.text === "string" && message.text !== "" ? message.text : (message.html ?? "");
    const domain = message.dkim?.domain ?? this.config.dkimDomain;
    const selector = message.dkim?.selector ?? this.config.dkimSelector;
    const privateKey = message.dkim?.privateKey ?? this.config.dkimPrivateKey;
    const dmarcPolicy = message.dkim?.dmarcPolicy ?? this.config.dmarcPolicy ?? "reject";
    const dkimSignature = buildDkimSignature(
      { from, to: recipients, subject: message.subject, body: bodyForDkim, headers: message.headers },
      { domain, selector, privateKey, now },
    );
    const headers: Record<string, string> = { ...(message.headers ?? {}) };
    if (dkimSignature) headers["DKIM-Signature"] = dkimSignature;
    if (domain) headers["X-DMARC-Policy"] = `v=DMARC1; p=${dmarcPolicy}; adkim=s; aspf=s`;
    const payload = {
      from,
      to: recipients,
      subject: message.subject,
      text: message.text,
      html: message.html,
      headers,
      idempotencyKey,
      dkim: dkimSignature ? { domain, selector, signature: "rsa-sha256" } : undefined,
      dmarc: domain ? { domain, policy: dmarcPolicy } : undefined,
    };

    const fetchImpl = this.config.fetchImpl;
    const maxAttempts = this.config.maxAttempts ?? 3;
    let attempts = 0;
    let lastError: MailTransportError | null = null;
    for (let attempt = 1; attempt <= maxAttempts; attempt++) {
      attempts = attempt;
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), Math.max(1, this.config.timeoutMs ?? 15_000));
      let res: Response;
      try {
        const requestInit: RequestInit = {
          method: "POST",
          headers: {
            "content-type": "application/json",
            authorization: `Bearer ${this.config.apiKey}`,
            "idempotency-key": idempotencyKey,
          },
          body: JSON.stringify(payload),
          signal: controller.signal,
        };
        res = fetchImpl
          ? await fetchImpl(this.config.endpoint, requestInit)
          : await pinnedFetch(this.config.endpoint, requestInit, {
              timeoutMs: Math.max(1, this.config.timeoutMs ?? 15_000),
            });
      } catch (err) {
        clearTimeout(timer);
        const aborted = (err as any)?.name === "AbortError" || controller.signal.aborted;
        lastError = new MailDeliveryError(
          aborted ? "mail_timeout" : "mail_network_error",
          aborted ? "Mail relay request timed out" : `Mail relay request failed: ${err instanceof Error ? err.message : String(err)}`,
          { retryable: true },
        );
        if (attempt < maxAttempts) {
          if (opts.sleep) await opts.sleep((this.config.retryDelayMs ?? 250) * attempt);
          continue;
        }
        break;
      }
      clearTimeout(timer);
      let responseBody: any = null;
      try {
        responseBody = await res.json();
      } catch {
        responseBody = null;
      }
      if (res.ok) {
        if (usageId) {
          db.query("UPDATE usage SET meta = ? WHERE id = ?").run(
            JSON.stringify({ status: "sent", idempotencyKey, relayId: responseBody?.id ?? null }),
            usageId,
          );
        }
        Audit.record(
          db,
          { userId, event: "mail.outbound_sent", target: String(responseBody?.id ?? idempotencyKey), meta: { idempotencyKey, status: res.status } },
          now,
        );
        opts.metrics?.inc("mail_outbound_total", { outcome: "sent" });
        return {
          ok: true,
          id: typeof responseBody?.id === "string" ? responseBody.id : null,
          status: res.status,
          idempotencyKey,
          attempts,
          usageId,
        };
      }
      if (res.status === 400 || res.status === 422) {
        lastError = new MailValidationError(`Mail relay rejected message: HTTP ${res.status}`, res.status);
        break;
      }
      if (res.status === 401 || res.status === 403) {
        lastError = new MailAuthError(`Mail relay authentication failed: HTTP ${res.status}`, res.status);
        break;
      }
      lastError = new MailDeliveryError(
        res.status === 429 ? "rate_limited" : "mail_relay_error",
        `Mail relay returned HTTP ${res.status}`,
        { status: res.status, retryable: res.status === 429 || res.status >= 500 },
      );
      if (!lastError.retryable || attempt >= maxAttempts) break;
      if (opts.sleep) await opts.sleep((this.config.retryDelayMs ?? 250) * attempt);
    }
    if (usageId) {
      db.query("UPDATE usage SET meta = ? WHERE id = ?").run(
        JSON.stringify({ status: "failed", idempotencyKey, error: lastError?.code ?? "error" }),
        usageId,
      );
    }
    opts.metrics?.inc("mail_outbound_total", { outcome: "failed" });
    Audit.record(
      db,
      { userId, event: "mail.outbound_failed", target: idempotencyKey, meta: { idempotencyKey, error: lastError?.code ?? "error" } },
      now,
    );
    throw lastError ?? new MailDeliveryError("mail_relay_error", "Mail relay send failed", { retryable: false });
  }
}

export class UnconfiguredRelay implements OutboundTransport {
  readonly name = "unconfigured";
  constructor(private readonly reason: string) {}
  isConfigured(): boolean {
    return false;
  }
  async send(): Promise<RelaySendResult> {
    throw new MailConfigError("mail_egress_not_configured", `${this.reason}; no message was sent`);
  }
}

export function createRelayFromConfig(
  config: Config,
  overrides: Partial<RelayConfig> = {},
): OutboundTransport {
  const relayConfig = relayConfigFromAppConfig(config, overrides);
  try {
    return new OutboundRelay(relayConfig);
  } catch (err) {
    if (err instanceof MailConfigError) return new UnconfiguredRelay(err.message);
    throw err;
  }
}

export function formatRelayError(error: unknown): { code: string; message: string; retryable: boolean; status?: number } {
  if (error instanceof MailDailyLimitError) {
    return { code: error.code, message: error.message, retryable: false };
  }
  if (error instanceof MailConfigError) {
    return { code: error.code, message: error.message, retryable: false };
  }
  if (error instanceof MailValidationError) {
    return { code: error.code, message: error.message, retryable: false, status: error.status };
  }
  if (error instanceof MailAuthError) {
    return { code: error.code, message: error.message, retryable: false, status: error.status };
  }
  if (error instanceof MailDeliveryError) {
    return { code: error.code, message: error.message, retryable: error.retryable, status: error.status };
  }
  return { code: "mail_error", message: error instanceof Error ? error.message : String(error), retryable: false };
}
