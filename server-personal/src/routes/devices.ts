import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { Audit } from "../observability/audit";
import { createDevice, listDevices, revokeDevice, updateDevicePush } from "../devices/devices";
import { closeDeviceStreams, defaultStreamHub, type StreamHub } from "../browser/stream";

export function registerDeviceRoutes(router: Router, deps: { streamHub?: StreamHub } = {}): void {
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
    const pushToken = typeof rawPush === "string" && rawPush.trim() ? rawPush.trim().slice(0, 4096) : null;
    const { device, token } = createDevice(ctx.db, auth.userId, { name, platform, pushToken });
    Audit.record(ctx.db, { userId: auth.userId, event: "device.created", target: device.id, ip: ctx.ip });
    ctx.metrics.inc("devices_created_total");
    return jsonResponse({ device, token }, 201);
  });

  // The signed-in phone updates its own push token (rotation or sign-out clearing); the token never appears in a response.
  router.patch("/v1/devices/me", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req);
    const rawPush = body.pushToken !== undefined ? body.pushToken : body.push_token;
    const opts: { pushToken?: string | null; platform?: string | null } = {};
    if (rawPush !== undefined) {
      if (rawPush === null || rawPush === "") opts.pushToken = null;
      else if (typeof rawPush === "string") opts.pushToken = rawPush;
      else throw new HttpError(422, "validation_error", "pushToken must be a string or null");
    }
    if (body.platform !== undefined) {
      if (body.platform === null) opts.platform = null;
      else if (typeof body.platform === "string") opts.platform = body.platform;
      else throw new HttpError(422, "validation_error", "platform must be a string or null");
    }
    const result = updateDevicePush(ctx.db, auth.userId, auth.deviceId, opts);
    if (!result.found) throw new HttpError(404, "device_not_found", "Device not found");
    Audit.record(ctx.db, {
      userId: auth.userId,
      event: "device.push_updated",
      target: auth.deviceId,
      ip: ctx.ip,
      meta: {
        registered: typeof opts.pushToken === "string" && opts.pushToken.trim().length > 0,
        cleared: opts.pushToken === null,
      },
    });
    ctx.metrics.inc("device_push_updated_total");
    return jsonResponse({ ok: true, device: result.device });
  });

  router.post("/v1/devices/revoke", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req);
    const deviceId = typeof body.deviceId === "string" ? body.deviceId.trim() : typeof body.id === "string" ? body.id.trim() : "";
    if (!deviceId) throw new HttpError(422, "validation_error", "deviceId is required");
    const result = revokeDevice(ctx.db, auth.userId, deviceId, new Date());
    if (!result.found) throw new HttpError(404, "device_not_found", "Device not found");
    // Close any open browser stream authorized by this device token immediately.
    try {
      closeDeviceStreams(deps.streamHub ?? defaultStreamHub, auth.userId, deviceId);
    } catch {
      // best-effort cleanup; per-message re-auth also rejects the revoked device
    }
    // Wake any long-poll waiters for this account so a revoked device re-authenticates
    // and is rejected immediately instead of waiting for the poll timeout.
    try {
      ctx.notifier?.notify(auth.userId);
    } catch {
      // best-effort wake
    }
    Audit.record(ctx.db, { userId: auth.userId, event: "device.revoked", target: deviceId, ip: ctx.ip });
    ctx.metrics.inc("devices_revoked_total");
    return jsonResponse({ ok: true, deviceId, revokedAt: result.revokedAt });
  });
}
