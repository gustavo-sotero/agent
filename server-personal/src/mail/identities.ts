import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { isValidMailAddress } from "./transport/outbound";
import { listOwners, normalizeAddress, setOwners } from "./owners";
import { newId } from "../shared/ids";

export interface MailIdentityView {
  address: string | null;
  aliases: { alias: string; context: string | null }[];
  context: string | null;
  verifiedOwners: string[];
  dailyLimit: number;
  assistantDisclosure: boolean;
  enabled: boolean;
  updatedAt: string | null;
}

function parseStringArray(text: string | null | undefined): string[] {
  if (!text) return [];
  try {
    const parsed = JSON.parse(text);
    return Array.isArray(parsed) ? parsed.filter((v) => typeof v === "string") : [];
  } catch {
    return [];
  }
}

export function getMailIdentity(db: Database, userId: string, config?: Config): MailIdentityView {
  const row = db.query("SELECT * FROM mail_identities WHERE user_id = ?").get(userId) as any;
  if (!row) {
    return {
      address: config?.mailEgressFrom ?? null,
      aliases: [],
      context: null,
      verifiedOwners: [],
      dailyLimit: config?.mailEgressDailyLimit ?? 50,
      assistantDisclosure: true,
      enabled: true,
      updatedAt: null,
    };
  }
  const aliases = db.query("SELECT alias, context FROM mail_aliases WHERE user_id = ? ORDER BY alias ASC").all(userId).map((r: any) => ({
    alias: r.alias,
    context: r.context ?? null,
  }));
  const verifiedOwners = listVerifiedOwners(db, userId);
  return {
    address: row.address ?? null,
    aliases: aliases.length ? aliases : parseStringArray(row.aliases_json).map((alias) => ({ alias, context: null })),
    context: row.context ?? null,
    verifiedOwners,
    dailyLimit: Number(row.daily_limit ?? 50),
    assistantDisclosure: Boolean(row.assistant_disclosure),
    enabled: Boolean(row.enabled),
    updatedAt: row.updated_at,
  };
}

function listVerifiedOwners(db: Database, userId: string): string[] {
  const rows = db.query("SELECT address FROM mail_owners WHERE user_id = ? ORDER BY address ASC").all(userId) as { address: string }[];
  return rows.map((r) => r.address);
}

export function putMailIdentity(
  db: Database,
  config: Config,
  userId: string,
  input: any,
  opts: { now?: Date; metrics?: Metrics } = {},
): MailIdentityView {
  if (!input || typeof input !== "object" || Array.isArray(input)) {
    throw new HttpError(422, "validation_error", "Request body must be a JSON object");
  }
  const now = opts.now ?? new Date();
  const ts = now.toISOString();
  const existing = getMailIdentity(db, userId, config);
  let address: string | null = existing.address;
  if (input.address !== undefined) {
    if (input.address === null || input.address === "") {
      address = null;
    } else if (typeof input.address === "string") {
      const normalized = normalizeAddress(input.address);
      if (!normalized) throw new HttpError(422, "validation_error", "address must be a valid email address");
      address = normalized;
    } else {
      throw new HttpError(422, "validation_error", "address must be a valid email address");
    }
  }
  const aliasesInput = input.aliases === undefined ? existing.aliases : input.aliases;
  if (!Array.isArray(aliasesInput)) throw new HttpError(422, "validation_error", "aliases must be an array");
  if (aliasesInput.length > 100) throw new HttpError(422, "validation_error", "too many aliases");
  const aliases: { alias: string; context: string | null }[] = [];
  for (const item of aliasesInput) {
    if (typeof item === "string") {
      const alias = item.trim();
      if (!alias || alias.length > 128) throw new HttpError(422, "validation_error", "alias is invalid");
      aliases.push({ alias, context: null });
    } else if (item && typeof item === "object" && typeof item.alias === "string") {
      const alias = item.alias.trim();
      if (!alias || alias.length > 128) throw new HttpError(422, "validation_error", "alias is invalid");
      aliases.push({ alias, context: typeof item.context === "string" ? item.context.slice(0, 512) : null });
    } else {
      throw new HttpError(422, "validation_error", "alias entry is invalid");
    }
  }
  // A partial update must not wipe verified owners when verifiedOwners is omitted.
  const ownersInput = input.verifiedOwners === undefined ? listOwners(db, userId) : input.verifiedOwners;
  if (!Array.isArray(ownersInput)) throw new HttpError(422, "validation_error", "verifiedOwners must be an array");
  const owners: string[] = [];
  for (const item of ownersInput) {
    const normalized = normalizeAddress(item);
    if (!normalized) throw new HttpError(422, "validation_error", "verifiedOwners contains an invalid address");
    owners.push(normalized);
  }
  let dailyLimit = existing.dailyLimit;
  if (input.dailyLimit !== undefined) {
    if (typeof input.dailyLimit !== "number" || !Number.isInteger(input.dailyLimit) || input.dailyLimit < 1 || input.dailyLimit > 10000) {
      throw new HttpError(422, "validation_error", "dailyLimit must be a positive integer");
    }
    dailyLimit = input.dailyLimit;
  }
  let assistantDisclosure = existing.assistantDisclosure;
  if (input.assistantDisclosure !== undefined) {
    if (typeof input.assistantDisclosure !== "boolean") throw new HttpError(422, "validation_error", "assistantDisclosure must be a boolean");
    assistantDisclosure = input.assistantDisclosure;
  }
  let enabled = existing.enabled;
  if (input.enabled !== undefined) {
    if (typeof input.enabled !== "boolean") throw new HttpError(422, "validation_error", "enabled must be a boolean");
    enabled = input.enabled;
  }
  const context =
    input.context === undefined
      ? existing.context
      : typeof input.context === "string"
        ? input.context.slice(0, 2000)
        : null;
  db.query(
    `INSERT INTO mail_identities (user_id, address, aliases_json, context, verified_owners_json, daily_limit, assistant_disclosure, enabled, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(user_id) DO UPDATE SET address = excluded.address, aliases_json = excluded.aliases_json, context = excluded.context,
       verified_owners_json = excluded.verified_owners_json, daily_limit = excluded.daily_limit,
       assistant_disclosure = excluded.assistant_disclosure, enabled = excluded.enabled, updated_at = excluded.updated_at`,
  ).run(
    userId,
    address,
    JSON.stringify(aliases.map((a) => a.alias)),
    context,
    JSON.stringify(owners),
    dailyLimit,
    assistantDisclosure ? 1 : 0,
    enabled ? 1 : 0,
    ts,
    ts,
  );
  db.query("DELETE FROM mail_aliases WHERE user_id = ?").run(userId);
  try {
    for (const entry of aliases) {
      db.query("INSERT INTO mail_aliases (id, user_id, alias, context, created_at) VALUES (?, ?, ?, ?, ?)").run(
        newId("al"),
        userId,
        entry.alias,
        entry.context,
        ts,
      );
    }
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    if (/unique|constraint/i.test(message)) {
      throw new HttpError(422, "validation_error", "alias is already in use");
    }
    throw err;
  }
  setOwners(db, userId, owners, now);
  Audit.record(db, { userId, event: "mail.identity_updated", target: "identity", meta: { hasAddress: Boolean(address), aliases: aliases.length, owners: owners.length, enabled } }, now);
  opts.metrics?.inc("mail_identity_updates_total");
  return getMailIdentity(db, userId, config);
}
