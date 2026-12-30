import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { deleteVaultItem, getVaultItem, listVaultItems, storeVaultItem } from "../vault/items";
import { createFillGrant, getFillGrant, revokeFillGrant, type FillGrantView } from "../vault/grants";
import { executeEphemeralFill, hasEphemeralSecret } from "../vault/fill";
import { createPaymentRequest } from "../vault/payment";
import type { IssuerAdapter, PartnerConfig } from "../vault/issuerAdapter";
import { checkPolicyApproval, evaluatePolicy } from "../policy/evaluate";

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

  const runHostFill = async (grant: FillGrantView, payloadBase64: string): Promise<{ filled: boolean; error?: string }> => {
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
      });
    }
    return { filled: false, error: "host_unavailable" };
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
    const now = new Date();
    // Request-shape / phone-attestation checks stay independent from policy evaluation.
    if (body && typeof body === "object") {
      if (body.userId !== undefined && body.userId !== auth.userId) {
        throw new HttpError(403, "binding_mismatch", "Fill grant userId does not match authenticated user");
      }
      const inputDevice = body.deviceId ?? body.device_id;
      if (inputDevice !== undefined && inputDevice !== auth.deviceId) {
        throw new HttpError(403, "binding_mismatch", "Fill grant deviceId does not match authenticated device");
      }
      const biometricOk =
        body.biometric === true || body.biometrics === true || body.biometricConfirmed === true || body.biometric_confirmed === true;
      if (!biometricOk) throw new HttpError(422, "biometric_required", "Phone biometric confirmation is required");
      const consentOk = body.consent === true || body.firstUseConsent === true || body.first_use_consent === true;
      if (!consentOk) throw new HttpError(422, "consent_required", "Explicit first-use origin consent is required");
    }
    const rawSession = body?.browserSessionId ?? body?.browser_session_id;
    const sessionId = typeof rawSession === "string" ? rawSession.trim() : "";
    const rawOrigin = typeof body?.origin === "string" ? body.origin.trim() : "";
    let originForPolicy = rawOrigin;
    try {
      originForPolicy = new URL(rawOrigin).origin;
    } catch {
      // createFillGrant rejects invalid origins after the policy decision is recorded.
    }
    const rawTtl = body?.ttlSeconds !== undefined ? Number(body.ttlSeconds) : 60;
    const ttlSeconds = Number.isFinite(rawTtl) ? rawTtl : 60;
    const rawItemId = body?.itemId ?? body?.item_id;
    const itemId = typeof rawItemId === "string" && rawItemId.trim() ? rawItemId.trim() : null;
    const selector = typeof body?.selector === "string" ? body.selector.trim() : "";
    const presentedApproval =
      typeof body?.policyApprovalId === "string" && body.policyApprovalId.trim()
        ? body.policyApprovalId.trim()
        : typeof body?.policy_approval_id === "string" && body.policy_approval_id.trim()
          ? body.policy_approval_id.trim()
          : typeof body?.approvalId === "string" && body.approvalId.trim()
            ? body.approvalId.trim()
            : undefined;
    // Exact fields bound into the hash-bound server approval (phone biometric/consent stay phone attestations).
    const policyPayload = {
      userId: auth.userId,
      deviceId: auth.deviceId,
      sessionId,
      origin: originForPolicy,
      selector,
      itemId,
      ttlSeconds,
    };
    // Policy is evaluated outside the model; client `biometric:true` never overrides deny/ask.
    const policy = evaluatePolicy(
      ctx.db,
      {
        userId: auth.userId,
        tool: "vault",
        action: "fill",
        scope: "vault",
        target: originForPolicy || sessionId || "fill",
        payload: policyPayload,
        interactive: true,
        approvalId: presentedApproval,
        now,
      },
      { config: ctx.config, metrics: ctx.metrics, now },
    );
    if (policy.decision === "deny") {
      throw new HttpError(403, "policy_denied", `Vault fill blocked by policy: ${policy.reason}`);
    }
    if (policy.decision === "ask") {
      return jsonResponse(
        {
          ok: false,
          approvalRequired: true,
          status: "approval_required",
          approvalId: policy.approvalId,
          approvalToken: policy.approvalToken,
          actionHash: policy.actionHash,
          expiresAt: policy.expiresAt,
          reason: policy.reason,
        },
        202,
      );
    }
    // Validate the full request by creating the grant before consuming a policy approval; an invalid
    // payload must never burn an approved action.
    const grant = createFillGrant(
      ctx.db,
      ctx.config,
      auth.userId,
      auth.deviceId,
      { ...(body ?? {}), ...(presentedApproval ? { approvalId: presentedApproval } : {}) },
      { now, metrics: ctx.metrics },
    );
    if (presentedApproval) {
      const consumed = checkPolicyApproval(ctx.db, {
        userId: auth.userId,
        approvalId: presentedApproval,
        payload: policyPayload,
        scope: "vault",
        config: ctx.config,
        now,
        metrics: ctx.metrics,
        consume: true,
      });
      if (!consumed.ok) {
        revokeFillGrant(ctx.db, auth.userId, grant.id, now);
        const code = consumed.code ?? "approval_denied";
        const status = code === "approval_expired" ? 410 : code === "approval_reused" ? 409 : 403;
        throw new HttpError(status, code, "Vault fill approval is not valid for this request");
      }
    }
    if (hasEphemeralSecret(body)) {
      const secretInput = extractSecretInput(body);
      const result = await executeEphemeralFill(ctx.db, ctx.config, auth.userId, auth.deviceId, grant.id, secretInput, {
        now: new Date(),
        metrics: ctx.metrics,
        hostCall: ({ grant: g, payloadBase64 }) => runHostFill(g, payloadBase64),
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
      hostCall: ({ grant: g, payloadBase64 }: any) => runHostFill(g, payloadBase64),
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
