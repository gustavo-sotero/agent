import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { deleteVaultItem, getVaultItem, listVaultItems, storeVaultItem } from "../vault/items";
import { createFillGrant, getFillGrant, revokeFillGrant, type FillGrantView } from "../vault/grants";
import { executeEphemeralFill, hasEphemeralSecret } from "../vault/fill";
import { createPaymentRequest } from "../vault/payment";
import type { IssuerAdapter, PartnerConfig } from "../vault/issuerAdapter";
import { getBrowserProfile } from "../browser/profiles";

export interface VaultRouteDeps {
  gateDeps?: any;
  hostClient?: {
    vaultFill?: (input: {
      grantId: string;
      userId: string;
      deviceId: string;
      browserSessionId: string;
      origin: string;
      selector: string;
      kind: string;
      valueBase64: string;
      profile?: { cookies: unknown[]; storage: Record<string, unknown> } | null;
    }) => Promise<{ filled: boolean; error?: string }>;
  };
  vaultFillHost?: (input: { grant: FillGrantView; payloadBase64: string }) => Promise<{ filled: boolean; error?: string }>;
  issuerAdapter?: IssuerAdapter;
  partnerConfig?: PartnerConfig;
}

function extractSecretInput(body: any): any {
  if (body === null || body === undefined) return null;
  if (typeof body === "string") return body;
  if (typeof body !== "object") return null;
  for (const key of ["secret", "value", "code", "totpCode", "totp_code", "passkey", "otp"]) {
    if (body[key] !== undefined) return { kind: typeof body.kind === "string" ? body.kind : undefined, [key]: body[key] };
  }
  return null;
}

export function registerVaultRoutes(router: Router, deps: VaultRouteDeps = {}): void {
  router.get("/v1/vault/items", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ items: listVaultItems(ctx.db, auth.userId) });
  });

  router.post("/v1/vault/items", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 256 * 1024);
    const item = storeVaultItem(ctx.db, auth.userId, body, { now: new Date(), metrics: ctx.metrics });
    return jsonResponse({ item }, 201);
  });

  router.get("/v1/vault/items/:id", (ctx) => {
    const auth = authenticate(ctx);
    const item = getVaultItem(ctx.db, auth.userId, ctx.params.id);
    if (!item) throw new HttpError(404, "vault_item_not_found", "Vault item not found");
    return jsonResponse({ item });
  });

  router.delete("/v1/vault/items/:id", (ctx) => {
    const auth = authenticate(ctx);
    const found = deleteVaultItem(ctx.db, auth.userId, ctx.params.id, { now: new Date(), metrics: ctx.metrics });
    if (!found) throw new HttpError(404, "vault_item_not_found", "Vault item not found");
    return jsonResponse({ ok: true, id: ctx.params.id });
  });

  const runHostFill = async (
    grant: FillGrantView,
    payloadBase64: string,
    profile?: { cookies: unknown[]; storage: Record<string, unknown> } | null,
  ): Promise<{ filled: boolean; error?: string }> => {
    if (deps.vaultFillHost) return deps.vaultFillHost({ grant, payloadBase64 });
    if (deps.hostClient?.vaultFill) {
      return deps.hostClient.vaultFill({
        grantId: grant.id,
        userId: grant.userId,
        deviceId: grant.deviceId,
        browserSessionId: grant.browserSessionId,
        origin: grant.origin,
        selector: grant.selector,
        kind: grant.kind,
        valueBase64: payloadBase64,
        profile: profile ?? null,
      });
    }
    return { filled: false, error: "host_unavailable" };
  };

  // Loads the session-bound encrypted profile and passes it to the host over the signed
  // internal channel only; profile contents never enter API responses, logs or the secret payload.
  const makeHostCall = (ctx: any) => async ({ grant, payloadBase64 }: { grant: FillGrantView; payloadBase64: string }) => {
    let profile: { cookies: unknown[]; storage: Record<string, unknown> } | null = null;
    try {
      const stored = getBrowserProfile(ctx.db, ctx.config, grant.userId, grant.browserSessionId);
      if (stored) {
        profile = {
          cookies: Array.isArray(stored.cookies) ? stored.cookies.slice(0, 500) : [],
          storage:
            stored.storage && typeof stored.storage === "object" && !Array.isArray(stored.storage) ? stored.storage : {},
        };
      }
    } catch {
      profile = null;
    }
    return runHostFill(grant, payloadBase64, profile);
  };

  router.get("/v1/vault/fill/:grantId", (ctx) => {
    const auth = authenticate(ctx);
    const grant = getFillGrant(ctx.db, auth.userId, ctx.params.grantId);
    if (!grant) throw new HttpError(404, "fill_grant_not_found", "Fill grant not found");
    return jsonResponse({ grant });
  });

  router.post("/v1/vault/fill", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 128 * 1024);
    const grant = createFillGrant(ctx.db, ctx.config, auth.userId, auth.deviceId, body ?? {}, {
      now: new Date(),
      metrics: ctx.metrics,
    });
    if (hasEphemeralSecret(body)) {
      const secretInput = extractSecretInput(body);
      const result = await executeEphemeralFill(ctx.db, ctx.config, auth.userId, auth.deviceId, grant.id, secretInput, {
        now: new Date(),
        metrics: ctx.metrics,
        hostCall: makeHostCall(ctx),
      });
      return jsonResponse({ grantId: grant.id, ...result, filled: Boolean(result.filled) });
    }
    return jsonResponse({ grant }, 201);
  });

  const deliverHandler = async (ctx: any) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 128 * 1024);
    const secretInput = extractSecretInput(body);
    if (!secretInput) throw new HttpError(422, "ephemeral_secret_required", "An ephemeral secret/code is required");
    const result = await executeEphemeralFill(ctx.db, ctx.config, auth.userId, auth.deviceId, ctx.params.grantId, secretInput, {
      now: new Date(),
      metrics: ctx.metrics,
      hostCall: makeHostCall(ctx),
    });
    return jsonResponse({ grantId: ctx.params.grantId, ...result, filled: Boolean(result.filled) });
  };
  router.post("/v1/vault/fill/:grantId/deliver", deliverHandler);
  router.post("/v1/vault/fill/:grantId/secret", deliverHandler);
  router.post("/v1/vault/fill/:grantId/complete", deliverHandler);

  const revokeHandler = (ctx: any) => {
    const auth = authenticate(ctx);
    const grant = revokeFillGrant(ctx.db, auth.userId, ctx.params.grantId, { now: new Date(), metrics: ctx.metrics });
    if (!grant) throw new HttpError(404, "fill_grant_not_found", "Fill grant not found");
    return jsonResponse({ ok: true, revoked: true, grant });
  };
  router.post("/v1/vault/fill/:grantId/revoke", revokeHandler);
  router.delete("/v1/vault/fill/:grantId", revokeHandler);

  router.post("/v1/vault/payment-request", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 64 * 1024);
    const result = await createPaymentRequest(ctx.db, ctx.config, auth.userId, body ?? {}, {
      now: new Date(),
      metrics: ctx.metrics,
      gateDeps: deps.gateDeps,
      issuerAdapter: deps.issuerAdapter,
      partnerConfig: deps.partnerConfig,
    });
    if (!result.ok) {
      return jsonResponse(
        {
          ok: false,
          status: result.status,
          approvalRequired: result.approvalRequired,
          approvalId: result.approvalId,
          url: result.url,
          actionHash: result.actionHash,
          reason: result.reason,
          invoice: result.invoice,
        },
        result.approvalRequired ? 202 : 403,
      );
    }
    return jsonResponse(result, 200);
  });
}
