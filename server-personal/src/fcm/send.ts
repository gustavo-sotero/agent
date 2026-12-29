import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import type { Metrics } from "../observability/metrics";
import { Audit } from "../observability/audit";
import { clearPushToken, listPushDevices, type PushDevice } from "./register";

export interface FcmWakeResult {
  configured: boolean;
  sent: number;
  failed: number;
  removed: number;
  skipped?: string;
}

export interface FcmSendDeps {
  fetchImpl?: typeof fetch;
  now?: Date;
  metrics?: Metrics;
  sleep?: (ms: number) => Promise<void>;
  maxAttempts?: number;
  retryDelayMs?: number;
}

export function isFcmConfigured(config: Config): boolean {
  return Boolean(config.fcmServerKey?.trim());
}

function isLegacyFcm(config: Config): boolean {
  return !config.fcmEndpoint?.trim();
}

function fcmEndpoint(config: Config): string {
  if (config.fcmEndpoint?.trim()) return config.fcmEndpoint.trim();
  // FCM_SERVER_KEY is a legacy server key: use the legacy endpoint with key auth
  // instead of sending it as a Bearer token to HTTP v1 (which rejects server keys).
  return "https://fcm.googleapis.com/fcm/send";
}

interface SendOneResult {
  ok: boolean;
  invalidToken?: boolean;
  status?: number;
}

async function sendOne(
  config: Config,
  device: PushDevice,
  deps: FcmSendDeps,
): Promise<SendOneResult> {
  const endpoint = fcmEndpoint(config);
  const fetchFn = deps.fetchImpl ?? fetch;
  const key = config.fcmServerKey!.trim();
  const legacy = isLegacyFcm(config);
  const maxAttempts = Math.max(1, Math.min(4, deps.maxAttempts ?? 2));
  let last: SendOneResult = { ok: false };
  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 10_000);
    let res: Response;
    try {
      // Data-only sync hint: never includes command payloads, prompts, secrets or user content.
      res = await fetchFn(endpoint, {
        method: "POST",
        headers: {
          "content-type": "application/json",
          ...(legacy ? { authorization: `key=${key}` } : { authorization: `Bearer ${key}` }),
        },
        body: JSON.stringify(
          legacy
            ? { to: device.pushToken, data: { type: "sync" } }
            : {
                message: {
                  token: device.pushToken,
                  data: { type: "sync" },
                },
              },
        ),
        signal: controller.signal,
      });
    } catch (err) {
      clearTimeout(timer);
      last = { ok: false, status: 0 };
      if (attempt < maxAttempts) {
        if (deps.sleep) await deps.sleep(deps.retryDelayMs ?? 20);
        continue;
      }
      return last;
    }
    clearTimeout(timer);
    let body: any = null;
    try {
      body = await res.json();
    } catch {
      body = null;
    }
    if (res.ok) {
      // Legacy FCM reports per-token errors inside a 200 response.
      const legacyResult = legacy ? body?.results?.[0] : null;
      const legacyErr = typeof legacyResult?.error === "string" ? legacyResult.error : "";
      if (!legacyErr) return { ok: true, status: res.status };
      if (/UNREGISTERED|InvalidRegistration|NotRegistered|MismatchSenderId/i.test(legacyErr)) {
        return { ok: false, invalidToken: true, status: res.status };
      }
      return { ok: false, status: res.status };
    }
    const errorCode = String(body?.error?.status ?? body?.error?.code ?? body?.error ?? "");
    const invalidToken =
      res.status === 404 ||
      /UNREGISTERED|InvalidRegistration|NotRegistered|invalid.*token/i.test(errorCode) ||
      /UNREGISTERED|InvalidRegistration/i.test(JSON.stringify(body ?? {}));
    if (invalidToken) return { ok: false, invalidToken: true, status: res.status };
    if (res.status >= 500 || res.status === 429) {
      last = { ok: false, status: res.status };
      if (attempt < maxAttempts) {
        if (deps.sleep) await deps.sleep(deps.retryDelayMs ?? 20);
        continue;
      }
      return last;
    }
    return { ok: false, status: res.status };
  }
  return last;
}

/**
 * Sends an optional data-only FCM sync hint ({type:"sync"}) to the user's registered
 * devices. Unconfigured deployments return immediately with no network call. Errors are
 * swallowed and invalid tokens cleaned up so command/sync creation is never failed.
 */
export async function sendSyncWake(
  db: Database,
  config: Config,
  userId: string,
  deps: FcmSendDeps = {},
): Promise<FcmWakeResult> {
  if (!isFcmConfigured(config)) {
    return { configured: false, sent: 0, failed: 0, removed: 0, skipped: "unconfigured" };
  }
  let devices: PushDevice[];
  try {
    devices = listPushDevices(db, userId);
  } catch {
    return { configured: true, sent: 0, failed: 0, removed: 0, skipped: "no_devices" };
  }
  if (devices.length === 0) {
    return { configured: true, sent: 0, failed: 0, removed: 0, skipped: "no_devices" };
  }
  const now = deps.now ?? new Date();
  let sent = 0;
  let failed = 0;
  let removed = 0;
  for (const device of devices) {
    try {
      const res = await sendOne(config, device, deps);
      if (res.ok) {
        sent += 1;
        deps.metrics?.inc("fcm_sent_total");
      } else if (res.invalidToken) {
        clearedGuard: {
          if (clearPushToken(db, userId, device.id)) {
            removed += 1;
            deps.metrics?.inc("fcm_invalid_tokens_removed_total");
            Audit.record(db, { userId, event: "fcm.invalid_token_removed", target: device.id, meta: {} }, now);
          }
        }
      } else {
        failed += 1;
        deps.metrics?.inc("fcm_failed_total", { status: String(res.status ?? 0) });
      }
    } catch {
      failed += 1;
      deps.metrics?.inc("fcm_failed_total", { status: "exception" });
    }
  }
  if (sent > 0 || failed > 0) {
    Audit.record(db, { userId, event: "fcm.sync_wake", target: "sync", meta: { sent, failed, removed, payload: "data_only_sync" } }, now);
  }
  return { configured: true, sent, failed, removed };
}
