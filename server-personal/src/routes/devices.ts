import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { Audit } from "../observability/audit";
import { createDevice, listDevices, revokeDevice } from "../devices/devices";

export function registerDeviceRoutes(router: Router): void {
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

  router.post("/v1/devices/revoke", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req);
    const deviceId = typeof body.deviceId === "string" ? body.deviceId.trim() : typeof body.id === "string" ? body.id.trim() : "";
    if (!deviceId) throw new HttpError(422, "validation_error", "deviceId is required");
    const result = revokeDevice(ctx.db, auth.userId, deviceId, new Date());
    if (!result.found) throw new HttpError(404, "device_not_found", "Device not found");
    Audit.record(ctx.db, { userId: auth.userId, event: "device.revoked", target: deviceId, ip: ctx.ip });
    ctx.metrics.inc("devices_revoked_total");
    return jsonResponse({ ok: true, deviceId, revokedAt: result.revokedAt });
  });
}
