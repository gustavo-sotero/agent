import type { Database } from "bun:sqlite";
import { createCipheriv, createDecipheriv, randomBytes, createHash } from "node:crypto";
import type { Config } from "../shared/config";
import { newId, randomToken } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { HttpError } from "../shared/http";
import { normalizeFilter, type WebhookFilter } from "./filters";
import { assertSafeHttpUrlSync, SsrfError } from "../security/ssrf";

export interface WebhookView {
  id: string;
  name: string | null;
  url: string | null;
  kind: string | null;
  enabled: boolean;
  filter: WebhookFilter | null;
  destinationUrl: string | null;
  createdAt: string;
  updatedAt: string;
  rotatedAt: string | null;
  disabledAt: string | null;
}

export interface WebhookRow {
  id: string;
  user_id: string;
  name: string | null;
  url: string | null;
  kind: string | null;
  enabled: number;
  created_at: string;
  updated_at: string;
  secret_ciphertext: string | null;
  secret_iv: string | null;
  secret_tag: string | null;
  filter_json: string | null;
  disabled_at: string | null;
  rotated_at: string | null;
  destination_url: string | null;
}

const SECRET_AAD = Buffer.from("webhook-secret-v1", "utf8");

function deriveKey(config: Config): Buffer {
  const material = config.genericSecretKey?.trim() || `webhook-fallback:${config.hostInternalSecret}`;
  return createHash("sha256").update(material, "utf8").digest();
}

export function encryptSecret(secret: string, config: Config): { ciphertext: string; iv: string; tag: string } {
  const iv = randomBytes(12);
  const cipher = createCipheriv("aes-256-gcm", deriveKey(config), iv);
  cipher.setAAD(SECRET_AAD);
  const ciphertext = Buffer.concat([cipher.update(secret, "utf8"), cipher.final()]);
  return {
    ciphertext: ciphertext.toString("base64"),
    iv: iv.toString("base64"),
    tag: cipher.getAuthTag().toString("base64"),
  };
}

export function decryptSecret(row: Pick<WebhookRow, "secret_ciphertext" | "secret_iv" | "secret_tag">, config: Config): string {
  if (!row.secret_ciphertext || !row.secret_iv || !row.secret_tag) {
    throw new HttpError(503, "webhook_secret_unavailable", "Webhook secret is not configured");
  }
  try {
    const decipher = createDecipheriv("aes-256-gcm", deriveKey(config), Buffer.from(row.secret_iv, "base64"));
    decipher.setAAD(SECRET_AAD);
    decipher.setAuthTag(Buffer.from(row.secret_tag, "base64"));
    return Buffer.concat([decipher.update(Buffer.from(row.secret_ciphertext, "base64")), decipher.final()]).toString("utf8");
  } catch {
    throw new HttpError(500, "webhook_secret_decrypt_failed", "Webhook secret could not be decrypted");
  }
}

function parseFilterJson(text: string | null): WebhookFilter | null {
  if (!text) return null;
  try {
    return normalizeFilter(JSON.parse(text));
  } catch {
    return null;
  }
}

export function webhookView(row: WebhookRow): WebhookView {
  return {
    id: row.id,
    name: row.name,
    url: row.url,
    kind: row.kind,
    enabled: Boolean(row.enabled),
    filter: parseFilterJson(row.filter_json),
    destinationUrl: row.destination_url ?? null,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
    rotatedAt: row.rotated_at ?? null,
    disabledAt: row.disabled_at ?? null,
  };
}

export function getWebhookRow(db: Database, id: string): WebhookRow | null {
  return (db.query("SELECT * FROM webhooks WHERE id = ?").get(id) as WebhookRow | null) ?? null;
}

export function getWebhook(db: Database, userId: string, id: string): WebhookRow | null {
  return (db.query("SELECT * FROM webhooks WHERE id = ? AND user_id = ?").get(id, userId) as WebhookRow | null) ?? null;
}

export function listWebhooks(db: Database, userId: string): WebhookView[] {
  const rows = db.query("SELECT * FROM webhooks WHERE user_id = ? ORDER BY created_at ASC, id ASC").all(userId) as WebhookRow[];
  return rows.map(webhookView);
}

export interface CreateWebhookInput {
  name?: unknown;
  url?: unknown;
  kind?: unknown;
  filter?: unknown;
  destinationUrl?: unknown;
  enabled?: unknown;
}

function cleanString(value: unknown, max: number): string | null {
  if (typeof value !== "string") return null;
  const trimmed = value.trim();
  if (!trimmed) return null;
  return trimmed.slice(0, max);
}

function cleanUrl(value: unknown, label: string, opts: { safeDestination?: boolean } = {}): string | null {
  const text = cleanString(value, 2048);
  if (!text) return null;
  let url: URL;
  try {
    url = new URL(text);
  } catch {
    throw new HttpError(422, "validation_error", `${label} must be a valid URL`);
  }
  if (url.protocol !== "http:" && url.protocol !== "https:") {
    throw new HttpError(422, "validation_error", `${label} must use http or https`);
  }
  if (opts.safeDestination) {
    try {
      assertSafeHttpUrlSync(url);
    } catch (err) {
      if (err instanceof SsrfError) {
        throw new HttpError(422, "validation_error", `${label} is blocked: ${err.code}`);
      }
      throw err;
    }
  }
  return url.toString();
}

export function createWebhook(
  db: Database,
  userId: string,
  input: CreateWebhookInput,
  config: Config,
  opts: { now?: Date; metrics?: Metrics } = {},
): { webhook: WebhookView; secret: string } {
  const now = opts.now ?? new Date();
  const ts = now.toISOString();
  const id = newId("wh");
  const name = cleanString(input.name, 120) ?? "Webhook";
  const url = cleanUrl(input.url, "url");
  const kind = cleanString(input.kind, 64) ?? "inbound";
  const destinationUrl = cleanUrl(input.destinationUrl ?? input.destination_url, "destinationUrl", { safeDestination: true });
  const filter = input.filter === undefined ? null : normalizeFilter(input.filter);
  let enabled = true;
  if (input.enabled !== undefined) {
    if (typeof input.enabled !== "boolean") throw new HttpError(422, "validation_error", "enabled must be a boolean");
    enabled = input.enabled;
  }
  const secret = `whsec_${randomToken(32)}`;
  const enc = encryptSecret(secret, config);
  db.query(
    `INSERT INTO webhooks (id, user_id, name, url, kind, enabled, created_at, updated_at,
       secret_ciphertext, secret_iv, secret_tag, filter_json, destination_url)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
  ).run(
    id,
    userId,
    name,
    url,
    kind,
    enabled ? 1 : 0,
    ts,
    ts,
    enc.ciphertext,
    enc.iv,
    enc.tag,
    filter ? JSON.stringify(filter) : null,
    destinationUrl,
  );
  Audit.record(db, { userId, event: "webhook.created", target: id, meta: { kind, enabled } }, now);
  opts.metrics?.inc("webhooks_created_total");
  return { webhook: webhookView(getWebhookRow(db, id)!), secret };
}

export interface UpdateWebhookInput {
  name?: unknown;
  url?: unknown;
  kind?: unknown;
  enabled?: unknown;
  filter?: unknown;
  destinationUrl?: unknown;
}

export function updateWebhook(
  db: Database,
  userId: string,
  id: string,
  input: UpdateWebhookInput,
  opts: { now?: Date; metrics?: Metrics } = {},
): WebhookView {
  const now = opts.now ?? new Date();
  const row = getWebhook(db, userId, id);
  if (!row) throw new HttpError(404, "webhook_not_found", "Webhook not found");
  const ts = now.toISOString();
  const name = input.name === undefined ? row.name : cleanString(input.name, 120) ?? row.name;
  const url = input.url === undefined ? row.url : cleanUrl(input.url, "url");
  const kind = input.kind === undefined ? row.kind : cleanString(input.kind, 64) ?? row.kind;
  const destinationUrl =
    input.destinationUrl === undefined ? row.destination_url : cleanUrl(input.destinationUrl, "destinationUrl", { safeDestination: true });
  let enabled = Boolean(row.enabled);
  if (input.enabled !== undefined) {
    if (typeof input.enabled !== "boolean") throw new HttpError(422, "validation_error", "enabled must be a boolean");
    enabled = input.enabled;
  }
  let filterJson = row.filter_json;
  if (input.filter !== undefined) {
    const filter = input.filter === null ? null : normalizeFilter(input.filter);
    filterJson = filter ? JSON.stringify(filter) : null;
  }
  const disabledAt = !enabled ? (row.disabled_at ?? ts) : input.enabled === true ? null : row.disabled_at;
  db.query(
    `UPDATE webhooks SET name = ?, url = ?, kind = ?, enabled = ?, disabled_at = ?, filter_json = ?,
       destination_url = ?, updated_at = ? WHERE id = ? AND user_id = ?`,
  ).run(name, url, kind, enabled ? 1 : 0, disabledAt, filterJson, destinationUrl, ts, id, userId);
  Audit.record(
    db,
    {
      userId,
      event: !enabled && row.enabled ? "webhook.disabled" : enabled && !row.enabled ? "webhook.enabled" : "webhook.updated",
      target: id,
    },
    now,
  );
  opts.metrics?.inc("webhooks_updated_total");
  return webhookView(getWebhookRow(db, id)!);
}

export function rotateWebhookSecret(
  db: Database,
  userId: string,
  id: string,
  config: Config,
  opts: { now?: Date; metrics?: Metrics } = {},
): { webhook: WebhookView; secret: string } {
  const now = opts.now ?? new Date();
  const row = getWebhook(db, userId, id);
  if (!row) throw new HttpError(404, "webhook_not_found", "Webhook not found");
  const secret = `whsec_${randomToken(32)}`;
  const enc = encryptSecret(secret, config);
  const ts = now.toISOString();
  db.query(
    `UPDATE webhooks SET secret_ciphertext = ?, secret_iv = ?, secret_tag = ?, rotated_at = ?, updated_at = ?
     WHERE id = ? AND user_id = ?`,
  ).run(enc.ciphertext, enc.iv, enc.tag, ts, ts, id, userId);
  Audit.record(db, { userId, event: "webhook.secret_rotated", target: id }, now);
  opts.metrics?.inc("webhooks_rotated_total");
  return { webhook: webhookView(getWebhookRow(db, id)!), secret };
}

export function deleteWebhook(db: Database, userId: string, id: string, opts: { now?: Date } = {}): boolean {
  const row = getWebhook(db, userId, id);
  if (!row) return false;
  db.query("DELETE FROM webhooks WHERE id = ? AND user_id = ?").run(id, userId);
  Audit.record(db, { userId, event: "webhook.deleted", target: id }, opts.now ?? new Date());
  return true;
}
