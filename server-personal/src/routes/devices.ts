import type { Router, RequestContext } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { Audit } from "../observability/audit";
import {
  createDevice,
  getDevice,
  listDevices,
  revokeDevice,
  updateDevicePushToken,
  updateSelfPushToken,
  validateDevicePlatform,
  validatePushToken,
} from "../devices/devices";
import { RateLimiter } from "../shared/rateLimit";

export interface DeviceRouteDeps {
  onDeviceRevoked?: (userId: string, deviceId: string) => void;
}

export function registerDeviceRoutes(router: Router, deps: DeviceRouteDeps = {}): void {
  const selfPushLimiter = new RateLimiter(60, 60_000);
  router.get("/v1/devices", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ devices: listDevices(ctx.db, auth.userId) });
  });

  router.post("/v1/devices", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req);
    const name = typeof body.name === "string" && body.name.trim() ? body.name.trim() : typeof body.deviceName === "string" ? body.deviceName.trim() : undefined;
    const platform = typeof body.platform === "string" && body.platform.trim() ? body.platform.trim().slice(0, 64) : null;
    const rawPush = body.pushToken ?? body.push_token;
    let pushToken: string | null = null;
    if (rawPush !== undefined && rawPush !== null) {
      if (typeof rawPush !== "string") throw new HttpError(422, "invalid_push_token", "pushToken must be a string");
      const trimmed = rawPush.trim();
      if (trimmed !== "") {
        try {
          pushToken = validatePushToken(trimmed);
        } catch (err) {
          const message = err instanceof HttpError ? err.message : "Invalid push token";
          throw new HttpError(422, "invalid_push_token", message);
        }
      }
    }
    const { device, token } = createDevice(ctx.db, auth.userId, { name, platform, pushToken });
    Audit.record(ctx.db, { userId: auth.userId, event: "device.created", target: device.id, ip: ctx.ip });
    ctx.metrics.inc("devices_created_total");
    return jsonResponse({ device, token }, 201);
  });

  router.post("/v1/devices/revoke", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req);
    const deviceId = typeof body.deviceId === "string" ? body.deviceId.trim() : typeof body.id === "string" ? body.id.trim() : "";
    if (!deviceId) throw new HttpError(422, "validation_error", "deviceId is required");
    const result = revokeDevice(ctx.db, auth.userId, deviceId, new Date());
    if (!result.found) throw new HttpError(404, "device_not_found", "Device not found");
    const nowIso = new Date().toISOString();
    ctx.db
      .query(
        "UPDATE browser_input_grants SET state = 'revoked', revoked_at = ?, updated_at = ? WHERE user_id = ? AND device_id = ? AND state = 'active'",
      )
      .run(nowIso, nowIso, auth.userId, deviceId);
    deps.onDeviceRevoked?.(auth.userId, deviceId);
    Audit.record(ctx.db, { userId: auth.userId, event: "device.revoked", target: deviceId, ip: ctx.ip });
    ctx.metrics.inc("devices_revoked_total");
    return jsonResponse({ ok: true, deviceId, revokedAt: result.revokedAt });
  });

  router.put("/v1/devices/self/push-token", async (ctx) => {
    const auth = authenticate(ctx);
    const limited = selfPushLimiter.hit(auth.deviceId);
    if (!limited.allowed) {
      throw new HttpError(429, "rate_limited", "Too many push token updates", {
        "retry-after": String(limited.retryAfterSec),
      });
    }
    const body = await readJson<any>(ctx.req, 32 * 1024);
    if (!body || typeof body !== "object" || Array.isArray(body) || !Object.prototype.hasOwnProperty.call(body, "pushToken")) {
      throw new HttpError(422, "invalid_push_token", "pushToken is required");
    }
    const raw = body.pushToken;
    let token: string | null;
    if (raw === null) {
      token = null;
    } else if (typeof raw !== "string") {
      throw new HttpError(422, "invalid_push_token", "pushToken must be a string or null");
    } else {
      const trimmed = raw.trim();
      if (trimmed === "") {
        token = null;
      } else {
        try {
          token = validatePushToken(trimmed);
        } catch (err) {
          const message = err instanceof HttpError ? err.message : "Invalid push token";
          throw new HttpError(422, "invalid_push_token", message);
        }
      }
    }
    const now = new Date();
    const result = updateSelfPushToken(ctx.db, auth.userId, auth.deviceId, token, now);
    Audit.record(
      ctx.db,
      {
        userId: auth.userId,
        event: "device.push_token_updated",
        target: auth.deviceId,
        ip: ctx.ip,
        meta: { hasToken: result.hasToken },
      },
      now,
    );
    ctx.metrics.inc("devices_push_token_updated_total");
    return jsonResponse(result);
  });

  const updatePushToken = async (ctx: RequestContext) => {
    const auth = authenticate(ctx);
    const deviceId = typeof ctx.params.id === "string" ? ctx.params.id.trim() : "";
    if (!deviceId) throw new HttpError(422, "validation_error", "deviceId is required");
    if (deviceId !== auth.deviceId) {
      const target = getDevice(ctx.db, auth.userId, deviceId);
      if (!target) throw new HttpError(404, "device_not_found", "Device not found");
      throw new HttpError(403, "device_binding_mismatch", "A device can only update its own push token");
    }
    const body = await readJson<any>(ctx.req, 32 * 1024);
    if (!body || typeof body !== "object" || Array.isArray(body)) {
      throw new HttpError(422, "validation_error", "Request body must be a JSON object");
    }
    const rawToken = body.token !== undefined ? body.token : body.pushToken !== undefined ? body.pushToken : body.push_token;
    const token = validatePushToken(rawToken);
    const platform = validateDevicePlatform(body.platform);
    const now = new Date();
    const result = updateDevicePushToken(ctx.db, auth.userId, deviceId, { token, platform }, now);
    Audit.record(
      ctx.db,
      {
        userId: auth.userId,
        event: "device.push_token_updated",
        target: deviceId,
        ip: ctx.ip,
        meta: { platform: result.platform, tokenLength: result.tokenLength },
      },
      now,
    );
    ctx.metrics.inc("devices_push_token_updated_total");
    return jsonResponse({ ok: true, deviceId: result.deviceId });
  };
  router.put("/v1/devices/:id/push-token", updatePushToken);
  router.patch("/v1/devices/:id/push-token", updatePushToken);
}
