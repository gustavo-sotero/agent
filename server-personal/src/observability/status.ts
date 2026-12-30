import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { redactString } from "../shared/log";
import { listMigrations } from "../db/migrate";
import { queueStats } from "../jobs/queue";
import { isFcmConfigured } from "../fcm/send";
import { browserProfileKeyStatus } from "../browser/profiles";
import type { HostToolReadiness } from "../host/tools";

export const SERVER_VERSION = "0.2.0";

function kv(db: Database, key: string): any {
  try {
    const row = db.query("SELECT value FROM kv_state WHERE key = ?").get(key) as { value: string } | null;
    if (!row) return null;
    try {
      return JSON.parse(row.value);
    } catch {
      return row.value;
    }
  } catch {
    return null;
  }
}

export interface CapabilityReadiness {
  fcm: { configured: boolean };
  ocr: { engine: "local"; ready: boolean };
  transcribe: { engine: "local" | "api"; ready: boolean };
  browserStream: { ready: boolean };
}

export interface CapabilityFlags extends CapabilityReadiness {
  browserProfileKey: "configured" | "missing";
  mail: boolean;
  mailInbound: boolean;
  browserSessions: boolean;
  vaultFill: boolean;
  vaultPayment: boolean;
  cardIssuer: boolean;
  oauth: boolean;
  mcp: boolean;
  sentinels: boolean;
  meetings: boolean;
  rooms: boolean;
  serverModel: boolean;
  autoReview: boolean;
  backup: boolean;
  embeddings: boolean;
  apiTranscription: boolean;
  approvalLinks: boolean;
  registration: boolean;
}

export interface StatusReadiness {
  hostReachable?: boolean;
  tools?: Partial<HostToolReadiness>;
  browserStream?: boolean;
  sandbox?: "available" | "unavailable";
  counters?: Record<string, number>;
}

export function collectCapabilities(config?: Config, readiness?: StatusReadiness): CapabilityFlags {
  const oauthConfigured = Boolean(
    config && (config.oauthClientId || Object.keys(config.oauthProviders ?? {}).length > 0),
  );
  const embeddings =
    config?.embeddingEngine === "api" ? Boolean(config.embeddingKey && config.embeddingBaseUrl) : Boolean(config);
  const hostReachable = readiness?.hostReachable === true;
  const tools = readiness?.tools ?? {};
  const transcribeEngine = config?.transcribeEngine === "api" ? "api" : "local";
  const apiTranscription = Boolean(
    config?.transcribeEngine === "api" && config.transcribeKey && config.transcribeBaseUrl,
  );
  return {
    fcm: { configured: Boolean(config && isFcmConfigured(config)) },
    ocr: {
      engine: "local",
      ready: Boolean(hostReachable && tools.tesseract && (tools.pdftotext || tools.pdftoppm)),
    },
    transcribe: {
      engine: transcribeEngine,
      ready:
        transcribeEngine === "api"
          ? Boolean(hostReachable && apiTranscription)
          : Boolean(hostReachable && tools.ffmpeg && tools.whisper),
    },
    browserStream: { ready: Boolean(config && hostReachable && readiness?.browserStream === true) },
    browserProfileKey: browserProfileKeyStatus(config),
    mail: Boolean(config?.mailEgressUrl),
    mailInbound: Boolean(config?.mailInboundSecret),
    browserSessions: Boolean(config),
    vaultFill: Boolean(config),
    vaultPayment: Boolean(config?.cardIssuerPartner),
    cardIssuer: Boolean(config?.cardIssuerPartner),
    oauth: oauthConfigured,
    mcp: Boolean(config),
    sentinels: Boolean(config),
    meetings: Boolean(config),
    rooms: Boolean(config),
    serverModel: Boolean(config?.serverModelKey),
    autoReview: Boolean(config?.autoReviewKey),
    backup: Boolean(config?.backupEncryptionKey),
    embeddings,
    apiTranscription,
    approvalLinks: Boolean(config?.approvalHmacKey),
    registration: Boolean(config?.allowRegistration || config?.signupToken),
  };
}

export interface ServerStatus {
  status: "ok" | "error";
  version: string;
  serverVersion: string;
  time: string;
  capabilities: CapabilityFlags;
  queue: {
    queued: number;
    running: number;
    failed: number;
    done: number;
    cancelled: number;
    deadLetter: number;
    oldestAgeSeconds: number;
  };
  lastJob: {
    id: string;
    kind: string;
    state: string;
    attempts: number;
    maxAttempts: number;
    createdAt: string;
    updatedAt: string;
    endedAt: string | null;
    error: string | null;
  } | null;
  health: {
    db: "ok" | "error";
    migrations: { current: number; latest: number; ok: boolean };
    backup: { lastSuccessAt: string | null; lastRestoreTestAt: string | null };
    retention: { lastPurgeAt: string | null };
    sandbox?: "available" | "unavailable";
    counters?: Record<string, number>;
    browserProfileKey: "configured" | "missing";
    fcm: "configured" | "disabled";
    mail: string;
    browser: string;
    index: string;
    features?: Record<string, string>;
    capabilities?: CapabilityFlags;
    counts?: Record<string, number>;
  };
}

export function collectStatus(
  db: Database,
  config?: Config,
  now: Date = new Date(),
  readiness?: StatusReadiness,
): ServerStatus {
  const redact = (value: string | null | undefined): string | null => {
    if (value === null || value === undefined) return null;
    return config ? redactString(value, config.redactValues) : value;
  };
  let dbOk = false;
  let current = 0;
  let latest = 0;
  try {
    db.query("SELECT 1 AS ok").get();
    dbOk = true;
    const migrations = listMigrations();
    latest = migrations.length ? migrations[migrations.length - 1].version : 0;
    const row = db.query("SELECT COALESCE(MAX(version), 0) AS v FROM schema_version").get() as { v: number };
    current = Number(row?.v ?? 0);
  } catch {
    dbOk = false;
  }
  const migrationsOk = dbOk && latest > 0 && current === latest;
  let queue = { queued: 0, running: 0, failed: 0, done: 0, cancelled: 0, deadLetter: 0, oldestAgeSeconds: 0 };
  let lastJob: ServerStatus["lastJob"] = null;
  if (dbOk) {
    try {
      const stats = queueStats(db, now);
      queue = {
        queued: stats.queued,
        running: stats.running,
        failed: stats.failed,
        done: stats.done,
        cancelled: stats.cancelled,
        deadLetter: stats.deadLetter,
        oldestAgeSeconds: stats.oldestQueuedAgeSec,
      };
      const row = db
        .query("SELECT * FROM jobs ORDER BY COALESCE(ended_at, updated_at, created_at) DESC, id DESC LIMIT 1")
        .get() as any;
      if (row) {
        lastJob = {
          id: row.id,
          kind: row.kind,
          state: row.state,
          attempts: Number(row.attempts ?? 0),
          maxAttempts: Number(row.max_attempts ?? 3),
          createdAt: row.created_at,
          updatedAt: row.updated_at,
          endedAt: row.ended_at ?? null,
          error: redact(row.error ?? null),
        };
      }
    } catch {
      // keep defaults
    }
  }
  const backup = dbOk ? kv(db, "backup.last_success") : null;
  const restore = dbOk ? kv(db, "backup.last_restore_test") : null;
  const retention = dbOk ? kv(db, "retention.last_purge") : null;
  const ok = dbOk && migrationsOk;
  const capabilities = collectCapabilities(config, readiness);
  return {
    status: ok ? "ok" : "error",
    version: SERVER_VERSION,
    serverVersion: SERVER_VERSION,
    time: now.toISOString(),
    capabilities,
    queue,
    lastJob,
    health: {
      db: dbOk ? "ok" : "error",
      migrations: { current, latest, ok: migrationsOk },
      backup: {
        lastSuccessAt: backup?.createdAt ?? null,
        lastRestoreTestAt: restore?.checkedAt ?? null,
      },
      retention: { lastPurgeAt: retention?.at ?? null },
      ...(readiness?.sandbox ? { sandbox: readiness.sandbox } : {}),
      ...(readiness?.counters ? { counters: readiness.counters } : {}),
      browserProfileKey: browserProfileKeyStatus(config),
      fcm: config && isFcmConfigured(config) ? "configured" : "disabled",
      mail: config?.mailEgressUrl ? "configured" : "not_configured",
      browser: "chromium",
      index: config?.embeddingEngine === "api" ? "api" : "local",
      capabilities,
      features: {
        browserProfileKey: browserProfileKeyStatus(config),
        mail: config?.mailEgressUrl ? "configured" : "not_configured",
        browserSessions: "configured",
        oauth: config?.oauthClientId || Object.keys(config?.oauthProviders ?? {}).length ? "configured" : "not_configured",
        mcp: "configured",
        sentinels: "configured",
        meetings: "configured",
        rooms: "configured",
        vaultFill: "configured",
        cardIssuer: config?.cardIssuerPartner ? "partner" : "manual_only",
      },
      ...(dbOk
        ? {
            counts: (() => {
              const countTable = (table: string): number => {
                try {
                  const row = db.query(`SELECT COUNT(*) AS n FROM ${table}`).get() as { n: number };
                  return Number(row?.n ?? 0);
                } catch {
                  return 0;
                }
              };
              return {
                mail_threads: countTable("mail_threads"),
                mail_messages: countTable("mail_messages"),
                library_items: countTable("library_items"),
                receipts: countTable("receipts"),
                subscriptions: countTable("subscriptions"),
                obligations: countTable("obligations"),
                watch_topics: countTable("watch_topics"),
                watch_evidence: countTable("watch_evidence"),
                meetings: countTable("meetings"),
                rooms: countTable("rooms"),
                browser_sessions: countTable("browser_sessions"),
                connections: countTable("connections"),
                mcp_clients: countTable("mcp_clients"),
                vault_fill_grants: countTable("vault_fill_grants"),
              };
            })(),
          }
        : {}),
    },
  };
}
