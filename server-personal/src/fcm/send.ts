import { readFileSync } from "node:fs";
import { pinnedFetch } from "../net/pinnedFetch";
import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import type { Metrics } from "../observability/metrics";
import { Audit } from "../observability/audit";
import { clearPushToken, listPushDevices, type PushDevice } from "./register";
import {
  createServiceAccountTokenProvider,
  parseServiceAccount,
  type FcmTokenProvider,
} from "./auth";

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
  tokenProvider?: FcmTokenProvider;
}

const providerCache = new WeakMap<Config, FcmTokenProvider>();

function defaultTokenProvider(config: Config, deps: FcmSendDeps): FcmTokenProvider {
  let provider = providerCache.get(config);
  if (!provider) {
    const raw = readFileSync(config.fcmServiceAccountFile!, "utf8");
    const account = parseServiceAccount(raw);
    provider = createServiceAccountTokenProvider(account, {
      fetchImpl: deps.fetchImpl,
      tokenUrl: config.fcmTokenUrl,
      now: deps.now ? () => deps.now!.getTime() : undefined,
    });
    providerCache.set(config, provider);
  }
  return provider;
}

export function isFcmConfigured(config: Config): boolean {
  return Boolean(config.fcmServiceAccountFile?.trim() && config.fcmProjectId?.trim());
}

function fcmEndpoint(config: Config): string {
  if (config.fcmEndpoint?.trim()) return config.fcmEndpoint.trim();
  return `https://fcm.googleapis.com/v1/projects/${encodeURIComponent(config.fcmProjectId!.trim())}/messages:send`;
}

interface SendOneResult {
  ok: boolean;
  invalidToken?: boolean;
  authRejected?: boolean;
  status?: number;
}

async function sendOne(
  config: Config,
  device: PushDevice,
  accessToken: string,
  deps: FcmSendDeps,
): Promise<SendOneResult> {
  const endpoint = fcmEndpoint(config);
  const fetchFn = deps.fetchImpl ?? pinnedFetch;
  // At most one retry after a transient 5xx/429/network failure (two attempts total).
  const maxAttempts = Math.max(1, Math.min(2, deps.maxAttempts ?? 2));
  let last: SendOneResult = { ok: false };
  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    const controller = new AbortController();
    let timer: ReturnType<typeof setTimeout> | undefined;
    const timeout = new Promise<never>((_, reject) => {
      timer = setTimeout(() => {
        controller.abort();
        reject(new Error("fcm_send_timeout"));
      }, 10_000);
    });
    let res: Response;
    try {
      // Data-only sync hint: never includes command payloads, prompts, secrets or user content.
      res = await Promise.race([
        fetchFn(endpoint, {
          method: "POST",
          headers: {
            "content-type": "application/json",
            authorization: `Bearer ${accessToken}`,
          },
          body: JSON.stringify({
            message: {
              token: device.pushToken,
              data: { type: "sync" },
            },
          }),
          signal: controller.signal,
        }),
        timeout,
      ]);
    } catch {
      if (timer) clearTimeout(timer);
      last = { ok: false, status: 0 };
      if (attempt < maxAttempts) {
        if (deps.sleep) await deps.sleep(deps.retryDelayMs ?? 20);
        continue;
      }
      return last;
    }
    let body: any = null;
    try {
      // Body read stays under the same 10s abort deadline.
      body = await Promise.race([res.json(), timeout]);
    } catch (err) {
      if (controller.signal.aborted) {
        if (timer) clearTimeout(timer);
        last = { ok: false, status: 0 };
        if (attempt < maxAttempts) {
          if (deps.sleep) await deps.sleep(deps.retryDelayMs ?? 20);
          continue;
        }
        return last;
      }
      body = null;
    }
    if (timer) clearTimeout(timer);
    if (res.ok) return { ok: true, status: res.status };
    if (res.status === 401 || res.status === 403) {
      return { ok: false, authRejected: true, status: res.status };
    }
    const errorCode = String(body?.error?.status ?? body?.error?.code ?? body?.error ?? "");
    const errorMessage = String(body?.error?.message ?? body?.error?.details?.[0]?.errorInfo?.message ?? "");
    const serialized = JSON.stringify(body ?? {});
    const invalidToken =
      /UNREGISTERED|InvalidRegistration|NotRegistered|invalid.*token/i.test(errorCode) ||
      /UNREGISTERED|InvalidRegistration|NotRegistered|registration token is not a valid|invalid.*registration.*token/i.test(
        `${errorMessage} ${serialized}`,
      );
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
    deps.metrics?.inc("fcm_failed_total", { status: "device_lookup_failed" });
    return { configured: true, sent: 0, failed: 0, removed: 0, skipped: "device_lookup_failed" };
  }
  if (devices.length === 0) {
    return { configured: true, sent: 0, failed: 0, removed: 0, skipped: "no_devices" };
  }
  const now = deps.now ?? new Date();
  let provider: FcmTokenProvider;
  let accessToken: string;
  try {
    provider = deps.tokenProvider ?? defaultTokenProvider(config, deps);
    accessToken = await provider.getAccessToken(now.getTime());
  } catch {
    deps.metrics?.inc("fcm_auth_failures_total");
    return { configured: true, sent: 0, failed: 0, removed: 0, skipped: "fcm_auth_failed" };
  }
  let sent = 0;
  let failed = 0;
  let removed = 0;
  let authRetried = false;
  for (const device of devices) {
    try {
      let res = await sendOne(config, device, accessToken, deps);
      if (res.authRejected && !authRetried && provider.invalidate) {
        // A cached OAuth token can be revoked before its nominal expiry; refresh once.
        authRetried = true;
        provider.invalidate();
        try {
          accessToken = await provider.getAccessToken(now.getTime());
          res = await sendOne(config, device, accessToken, deps);
        } catch {
          deps.metrics?.inc("fcm_auth_failures_total");
        }
      }
      if (res.ok) {
        sent += 1;
        deps.metrics?.inc("fcm_sent_total");
      } else if (res.invalidToken) {
        if (clearPushToken(db, userId, device.id)) {
          removed += 1;
          deps.metrics?.inc("fcm_invalid_tokens_removed_total");
          Audit.record(db, { userId, event: "fcm.invalid_token_removed", target: device.id, meta: {} }, now);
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
