import { expect, test } from "bun:test";
import { api, allowPolicy, makeTestApp, registerUser } from "./helpers/app";
import { putPolicy } from "../src/policy/store";
import { Audit } from "../src/observability/audit";
import { testProfileKeyFile } from "./helpers/profile";

test("vault fill policy gate: deny/ask/approved/expired/used/hash binding; client biometric boolean never overrides", async () => {
  const hostCalls: any[] = [];
  const t = makeTestApp({ BROWSER_PROFILE_KEY_FILE: testProfileKeyFile() }, {
    deps: {
      vaultFillHost: async ({ grant, payloadBase64 }) => {
        hostCalls.push({ grantId: grant.id, length: Buffer.from(payloadBase64, "base64").byteLength });
        return { filled: true };
      },
    },
  });
  try {
    const owner = await registerUser(t.app, "vault-policy-owner@example.test");
    const session = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sessionId = session.json.session.id;
    const base = {
      browserSessionId: sessionId,
      origin: "https://example.test",
      selector: "#password",
      ttlSeconds: 60,
      biometric: true,
      consent: true,
    };
    const countGrants = () => (t.app.db.query("SELECT COUNT(*) AS n FROM vault_fill_grants").get() as any).n as number;

    // Default policy asks; biometric:true is only phone attestation and cannot override ask.
    const askDefault = await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, biometric: true });
    expect(askDefault.status).toBe(202);
    expect(askDefault.json.approvalRequired).toBe(true);
    expect(askDefault.json.approvalId).toBeTruthy();
    expect(askDefault.json.actionHash).toBeTruthy();
    expect(countGrants()).toBe(0);

    // Explicit deny blocks even with biometric/approval fields present.
    putPolicy(t.app.db, owner.userId, { version: 1, rules: [{ id: "deny-vault", tool: "vault", action: "fill", decision: "deny" }] });
    const denied = await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, biometric: true, approvalId: "apr_whatever" });
    expect(denied.status).toBe(403);
    expect(denied.json.error.code).toBe("policy_denied");
    expect(countGrants()).toBe(0);
    expect(hostCalls.length).toBe(0);
    expect(Audit.list(t.app.db, owner.userId).some((e: any) => e.event === "policy.denied" && e.target === "vault")).toBe(true);

    // Ask rule -> approve -> hash-bound retry creates one grant and consumes the approval.
    putPolicy(t.app.db, owner.userId, { version: 2, rules: [{ id: "ask-vault", tool: "vault", action: "fill", decision: "ask", on_timeout: "cancel" }] });
    const asked = await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, itemId: "vi_1" });
    expect(asked.status).toBe(202);
    expect(asked.json.approvalRequired).toBe(true);
    const approvalId = asked.json.approvalId as string;
    expect(asked.json.approvalToken).toBeTruthy();
    const approve = await api(t.app, "POST", `/v1/approvals/${approvalId}/respond`, owner.token, { decision: "approve" });
    expect(approve.status).toBe(200);
    const approved = await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, itemId: "vi_1", policyApprovalId: approvalId });
    expect(approved.status).toBe(201);
    expect(approved.json.grant.id).toBeTruthy();
    expect(countGrants()).toBe(1);
    const grantRow = t.app.db.query("SELECT approval_id, biometric_at FROM vault_fill_grants WHERE id = ?").get(approved.json.grant.id) as any;
    expect(grantRow.approval_id).toBe(approvalId);
    expect(grantRow.biometric_at).toBeTruthy();
    // Single-use: replaying the same approval is rejected and does not create another grant.
    const reused = await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, itemId: "vi_1", policyApprovalId: approvalId });
    expect([403, 409]).toContain(reused.status);
    expect(countGrants()).toBe(1);

    // Hash binding: approval for selector #password cannot fill #other.
    const asked2 = await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, itemId: "vi_1", selector: "#password" });
    expect(asked2.status).toBe(202);
    await api(t.app, "POST", `/v1/approvals/${asked2.json.approvalId}/respond`, owner.token, { decision: "approve" });
    const mismatch = await api(t.app, "POST", "/v1/vault/fill", owner.token, {
      ...base,
      selector: "#other",
      policyApprovalId: asked2.json.approvalId,
    });
    expect([403, 409]).toContain(mismatch.status);
    expect(countGrants()).toBe(1);

    // Denied approval fails closed.
    const asked3 = await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, selector: "#password" });
    expect(asked3.status).toBe(202);
    await api(t.app, "POST", `/v1/approvals/${asked3.json.approvalId}/respond`, owner.token, { decision: "deny" });
    const approvalDenied = await api(t.app, "POST", "/v1/vault/fill", owner.token, {
      ...base,
      selector: "#password",
      policyApprovalId: asked3.json.approvalId,
    });
    expect([403, 409]).toContain(approvalDenied.status);
    expect(countGrants()).toBe(1);

    // Expired approval (even already approved) fails closed and never executes a fill.
    const asked4 = await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, selector: "#password" });
    expect(asked4.status).toBe(202);
    await api(t.app, "POST", `/v1/approvals/${asked4.json.approvalId}/respond`, owner.token, { decision: "approve" });
    t.app.db.query("UPDATE approvals SET expires_at = '2000-01-01T00:00:00.000Z' WHERE id = ?").run(asked4.json.approvalId);
    const expired = await api(t.app, "POST", "/v1/vault/fill", owner.token, {
      ...base,
      selector: "#password",
      policyApprovalId: asked4.json.approvalId,
      secret: "ephemeral-secret-canary-1",
    });
    expect(expired.status).toBe(403);
    expect(countGrants()).toBe(1);
    expect(hostCalls.length).toBe(0);
    expect(t.logs.join("\n")).not.toContain("ephemeral-secret-canary-1");

    // Explicit allow works without an approval and still requires phone biometric/consent.
    await allowPolicy(t.app, owner.token, [{ id: "allow-all", scope: "global", decision: "allow" }], 3);
    const allowed = await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, selector: "#password", secret: "ephemeral-secret-canary-2" });
    expect(allowed.status).toBe(200);
    expect(allowed.json.filled).toBe(true);
    expect(countGrants()).toBe(2);
    const noBio = await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, biometric: false, secret: "x" });
    expect(noBio.status).toBe(422);
  } finally {
    await t.stop();
  }
});
