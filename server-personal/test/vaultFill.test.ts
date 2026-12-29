import { expect, test } from "bun:test";
import { mkdtempSync, readdirSync, readFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { api, makeTestApp, registerUser, allowPolicy, TEST_SECRET } from "./helpers/app";
import { loadFixture } from "./helpers/fixtures";
import { createApproval, getApprovalRow } from "../src/policy/approvals";
import { PartnerIssuerAdapter } from "../src/vault/issuerAdapter";
import { createPaymentRequest } from "../src/vault/payment";
import { runVaultRelayWorker } from "../src/host/workers/vaultRelay";
import { createBackup, decryptBackup } from "../src/observability/backup";
import { Audit } from "../src/observability/audit";
import { createHost } from "../src/host/main";
import { createLogger } from "../src/shared/log";
import {
  clearAllEphemeralPayloads,
  clearEphemeralPayload,
  putEphemeralPayload,
  takeEphemeralPayload,
} from "../src/vault/relay";
import { saveBrowserProfile } from "../src/browser/profiles";

test("vault fill grant TTL/binding/biometric/consent, ephemeral canary never persisted/logged/backed up, result only filled bool, replay/revoke rejected, host worker zeroes buffer", async () => {
  const secretCanary = "super-secret-vault-canary-7711-password!";
  const hostSeen: string[] = [];
  const t = makeTestApp(undefined, {
    deps: {
      vaultFillHost: async ({ grant, payloadBase64 }) => {
        hostSeen.push(Buffer.from(payloadBase64, "base64").toString("utf8"));
        expect(grant.id).toBeTruthy();
        return { filled: true };
      },
    },
  });
  try {
    const owner = await registerUser(t.app, "vault-fill-owner@example.test");
    const other = await registerUser(t.app, "vault-fill-other@example.test");
    const session = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sessionId = session.json.session.id;
    const fixture = loadFixture<any>("vault_fill_grant");
    const base = {
      userId: owner.userId,
      deviceId: owner.deviceId,
      browserSessionId: sessionId,
      origin: fixture.origin,
      selector: fixture.selector,
      ttlSeconds: 60,
    };
    // missing biometric/consent rejected
    expect((await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, biometric: false, consent: true })).status).toBe(422);
    expect((await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, biometric: true, consent: false })).status).toBe(422);
    // binding mismatches denied
    expect((await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, biometric: true, consent: true, userId: other.userId })).status).toBe(403);
    expect((await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, biometric: true, consent: true, deviceId: other.deviceId })).status).toBe(403);
    expect((await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, biometric: true, consent: true, origin: "https://other.test" })).status).toBe(403);
    expect((await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, biometric: true, consent: true, ttlSeconds: 121 })).status).toBe(422);
    expect((await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, biometric: true, consent: true, browserSessionId: "bs_wrong" })).status).toBe(404);

    // create grant (no secret yet)
    const created = await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, biometric: true, consent: true });
    expect(created.status).toBe(201);
    const grantId = created.json.grant.id;
    expect(created.json.grant.grantId).toBe(grantId);
    expect(created.json.grant.selector).toBe("#password");
    expect(t.app.db.query("SELECT consent_at, state FROM vault_fill_grants WHERE id = ?").get(grantId) as any).toMatchObject({ state: "approved" });
    // wrong device/token cannot deliver
    expect((await api(t.app, "POST", `/v1/vault/fill/${grantId}/deliver`, other.token, { value: secretCanary })).status).toBe(404);
    // deliver ephemeral secret: host sees it in memory; response only filled bool
    const delivered = await api(t.app, "POST", `/v1/vault/fill/${grantId}/deliver`, owner.token, { secret: secretCanary, kind: "password" });
    expect(delivered.status).toBe(200);
    expect(delivered.json).toEqual({ grantId, filled: true });
    expect(delivered.text).not.toContain(secretCanary);
    expect(hostSeen).toContain(secretCanary);
    // replay grant rejected (single-use)
    const replay = await api(t.app, "POST", `/v1/vault/fill/${grantId}/deliver`, owner.token, { secret: "other" });
    expect([409, 410]).toContain(replay.status);
    // revoke invalidates new grant
    const created2 = await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, biometric: true, consent: true });
    const g2 = created2.json.grant.id;
    expect((await api(t.app, "POST", `/v1/vault/fill/${g2}/revoke`, owner.token, {})).status).toBe(200);
    const revokedDeliver = await api(t.app, "POST", `/v1/vault/fill/${g2}/deliver`, owner.token, { code: "123456" });
    expect(revokedDeliver.status).toBe(410);
    // TOTP code from phone also ephemeral, never stored/generated server (no digits in DB)
    const created3 = await api(t.app, "POST", "/v1/vault/fill", owner.token, { ...base, biometric: true, consent: true, kind: "totp" });
    const g3 = created3.json.grant.id;
    const totpRes = await api(t.app, "POST", `/v1/vault/fill/${g3}/deliver`, owner.token, { kind: "totp", code: "864209" });
    expect(totpRes.status).toBe(200);
    expect(totpRes.json.filled).toBe(true);

    // canary scan: DB, audit, logs, files, backup/restore decrypted archive
    const dbDump = JSON.stringify([
      t.app.db.query("SELECT * FROM vault_fill_grants").all(),
      t.app.db.query("SELECT * FROM browser_sessions").all(),
      t.app.db.query("SELECT * FROM audit").all(),
    ]);
    expect(dbDump).not.toContain(secretCanary);
    expect(t.logs.join("\n")).not.toContain(secretCanary);
    expect(hostSeen).toContain(secretCanary); // only in host fake memory
    const filesRoot = join(t.dir, "files");
    let fileText = "";
    try {
      for (const f of readdirSync(filesRoot, { recursive: true } as any)) {
        const full = join(filesRoot, String(f));
        try { fileText += readFileSync(full).toString("latin1"); } catch {}
      }
    } catch {}
    expect(fileText).not.toContain(secretCanary);
    const key = "backup-key-vault-canary-0123456789";
    const backup = createBackup(t.app.db, { dataDir: t.dir, key });
    const decrypted = decryptBackup(readFileSync(backup.path), key).toString("latin1");
    expect(decrypted).not.toContain(secretCanary);
    // only {filled} in response; no secret in audit events
    expect(Audit.list(t.app.db).some((e) => e.event === "vault.fill_executed")).toBe(true);
  } finally {
    await t.stop();
  }
});

test("vault fill host worker types via browser engine and zeroes payload", async () => {
  const calls: any[] = [];
  const engine = {
    async goto(url: string) { calls.push(["goto", url]); },
    async click() {},
    async type(selector: string, text: string) { calls.push(["type", selector, text]); },
    async waitFor() {},
    async text() { return ""; },
    async screenshot() { return "AA=="; },
    async close() { calls.push(["close"]); },
  };
  const payload = { grantId: "vg_worker", origin: "https://example.test", selector: "#pw", kind: "login", valueBase64: Buffer.from("worker-secret-canary").toString("base64") };
  const res = await runVaultRelayWorker({ payload, workspace: join(process.cwd(), ".tmp-vault-worker"), engine: engine as any });
  expect(res).toEqual({ filled: true });
  expect(payload.valueBase64).toBe("");
  expect(calls).toContainEqual(["type", "#pw", "worker-secret-canary"]);
  const res2 = await runVaultRelayWorker({ payload: { ...payload, valueBase64: "" }, workspace: "", engine: engine as any });
  expect(res2.filled).toBe(false);
});

test("vault payment request without issuer returns manual private form, rejects card fields, no PAN/CVV columns/routes; configured fake partner enforces single-use/ceiling/merchant/approval", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "vault-pay@example.test");
    await allowPolicy(t.app, owner.token);
    // no issuer -> manual descriptor, no card storage; default policy allows, still manual approval required
    const manual = await api(t.app, "POST", "/v1/vault/payment-request", owner.token, { merchant: "Example Store", value: 12.5, currency: "BRL" });
    expect(manual.status).toBe(200);
    expect(manual.json.invoice).toEqual(expect.objectContaining({ mode: "manual", privateForm: true, manualPurchase: true, approvalRequired: true, merchant: "Example Store", amountCents: 1250, currency: "BRL", total: "12.50 BRL" }));
    expect(manual.json.approvalRequired).toBe(true);
    for (const bad of [{ pan: "4111111111111111" }, { cvv: "123" }, { cardNumber: "4111111111111111" }, { card_number: "4111111111111111" }, { nested: { cvv: "123" } }]) {
      const res = await api(t.app, "POST", "/v1/vault/payment-request", owner.token, { merchant: "Example Store", value: 10, currency: "BRL", ...bad });
      expect(res.status).toBe(422);
      expect(res.json.error.code).toBe("card_data_forbidden");
    }
    // no PAN/CVV columns in any migration schema
    const cols = t.app.db.query("SELECT name FROM pragma_table_info('vault_fill_grants') UNION SELECT name FROM pragma_table_info('vault_items') UNION SELECT name FROM pragma_table_info('vault_origin_consents')").all() as any[];
    for (const c of cols) expect(c.name.toLowerCase()).not.toMatch(/^(pan|cvv|cvc|card.?number)$/);
    // no card storage route
    expect((await api(t.app, "POST", "/v1/vault/cards", owner.token, {})).status).toBe(404);
    // partner configured but no adapter -> partner_not_configured
    const tPartner = makeTestApp({ CARD_ISSUER_PARTNER: "acme_pay" });
    try {
      const u = await registerUser(tPartner.app, "vault-pay-partner@example.test");
      await allowPolicy(tPartner.app, u.token);
      const res = await api(tPartner.app, "POST", "/v1/vault/payment-request", u.token, {
        merchant: "Example Store",
        value: 10,
        currency: "BRL",
        biometric: true,
        paymentToken: "tok_123456789",
      });
      // configured partner without a registered adapter fails partner_not_configured (manual path only)
      expect(res.status).toBe(503);
      expect(res.json.error.code).toBe("partner_not_configured");
    } finally {
      await tPartner.stop();
    }
    // configured fake partner adapter enforces rules
    const partnerCfg = { partner: "acme_pay", ceilingCents: 5000, merchant: "Example Store", currency: "BRL" };
    const adapter = new PartnerIssuerAdapter(partnerCfg);
    const t2 = makeTestApp({ CARD_ISSUER_PARTNER: "acme_pay" });
    try {
      const u = await registerUser(t2.app, "vault-pay-fake@example.test");
      await allowPolicy(t2.app, u.token);
      // create approved single-use approval
      const partnerAction = (merchant: string, amountCents: number, currency: string) => ({
        mode: "partner",
        merchant,
        amountCents,
        currency,
        privateForm: false,
        manualPurchase: false,
      });
      const createdApr = createApproval(t2.app.db, { userId: u.userId, tool: "vault", action: "payment_request", scope: "vault", actionData: partnerAction("Example Store", 1250, "BRL"), key: t2.cfg.approvalHmacKey });
      t2.app.db.query("UPDATE approvals SET state='approved', decision='approve', decided_at=? WHERE id=?").run(new Date().toISOString(), createdApr.approval.id);
      const input = { merchant: "Example Store", value: 12.5, currency: "BRL", biometric: true, approvalId: createdApr.approval.id, paymentToken: "paytok_123456789" };
      const ok = await createPaymentRequest(t2.app.db, t2.cfg, u.userId, input, { now: new Date(), issuerAdapter: adapter, partnerConfig: partnerCfg, gate: () => ({ decision: "allow", status: "allowed", ruleId: "x", reason: "x", approvalRequired: false }) });
      expect(ok.ok).toBe(true);
      expect(ok.invoice?.mode).toBe("partner");
      expect(ok.invoice?.authorization?.status).toBe("authorized");
      // token reuse rejected (need fresh approval because approval consumed)
      const apr2 = createApproval(t2.app.db, { userId: u.userId, tool: "vault", action: "payment_request", scope: "vault", actionData: partnerAction("Example Store", 1250, "BRL"), key: t2.cfg.approvalHmacKey });
      t2.app.db.query("UPDATE approvals SET state='approved', decision='approve', decided_at=? WHERE id=?").run(new Date().toISOString(), apr2.approval.id);
      await expect(createPaymentRequest(t2.app.db, t2.cfg, u.userId, { ...input, approvalId: apr2.approval.id }, { issuerAdapter: adapter, partnerConfig: partnerCfg, gate: () => ({ decision: "allow", status: "allowed", ruleId: "x", reason: "x", approvalRequired: false }) })).rejects.toMatchObject({ code: "token_reused" });
      // ceiling exceeded
      const apr3 = createApproval(t2.app.db, { userId: u.userId, tool: "vault", action: "payment_request", scope: "vault", actionData: partnerAction("Example Store", 99900, "BRL"), key: t2.cfg.approvalHmacKey });
      t2.app.db.query("UPDATE approvals SET state='approved', decision='approve', decided_at=? WHERE id=?").run(new Date().toISOString(), apr3.approval.id);
      await expect(createPaymentRequest(t2.app.db, t2.cfg, u.userId, { ...input, value: 999, approvalId: apr3.approval.id }, { issuerAdapter: adapter, partnerConfig: partnerCfg, gate: () => ({ decision: "allow", status: "allowed", ruleId: "x", reason: "x", approvalRequired: false }) })).rejects.toMatchObject({ code: "ceiling_exceeded" });
      // merchant mismatch
      const apr4 = createApproval(t2.app.db, { userId: u.userId, tool: "vault", action: "payment_request", scope: "vault", actionData: partnerAction("Other", 1250, "BRL"), key: t2.cfg.approvalHmacKey });
      t2.app.db.query("UPDATE approvals SET state='approved', decision='approve', decided_at=? WHERE id=?").run(new Date().toISOString(), apr4.approval.id);
      await expect(createPaymentRequest(t2.app.db, t2.cfg, u.userId, { ...input, merchant: "Other", approvalId: apr4.approval.id }, { issuerAdapter: adapter, partnerConfig: partnerCfg, gate: () => ({ decision: "allow", status: "allowed", ruleId: "x", reason: "x", approvalRequired: false }) })).rejects.toMatchObject({ code: "merchant_mismatch" });
      // unapproved/pending approval blocked
      const apr5 = createApproval(t2.app.db, { userId: u.userId, tool: "vault", action: "payment_request", scope: "vault", actionData: partnerAction("Example Store", 1250, "BRL"), key: t2.cfg.approvalHmacKey });
      expect(getApprovalRow(t2.app.db, apr5.approval.id)?.state).toBe("pending");
      await expect(createPaymentRequest(t2.app.db, t2.cfg, u.userId, { ...input, approvalId: apr5.approval.id, paymentToken: "paytok_999999999" }, { issuerAdapter: adapter, partnerConfig: partnerCfg, gate: () => ({ decision: "allow", status: "allowed", ruleId: "x", reason: "x", approvalRequired: false }) })).rejects.toMatchObject({ code: "approval_not_approved" });
      // backup/log has no secret plaintext from vault items ciphertext
      const cipherCanary = Buffer.from("vault-cipher-backup-canary-0000").toString("base64");
      const nonce = Buffer.from("nonce-123456789012").toString("base64");
      await api(t2.app, "POST", "/v1/vault/items", u.token, { id: "v1", label: "l", origin: "https://example.test", ciphertext: cipherCanary, nonce, algorithm: "aes-256-gcm" });
      const key = "backup-key-payment-canary-0123456789";
      const backup = createBackup(t2.app.db, { dataDir: t2.dir, key });
      const decrypted = decryptBackup(readFileSync(backup.path), key).toString("latin1");
      expect(decrypted).toContain(cipherCanary);
      expect(decrypted).not.toContain("paytok_123456789");
      expect(t2.logs.join("\n")).not.toContain("paytok_123456789");
    } finally {
      await t2.stop();
    }
  } finally {
    await t.stop();
  }
});

test("vault relay is user-scoped and never overwrites; caller grantId ignored (no cross-user existence probe)", async () => {
  clearAllEphemeralPayloads();
  expect(putEphemeralPayload("vg_same", "user-a", Buffer.from("secret-a"))).toBe(8);
  expect(putEphemeralPayload("vg_same", "user-b", Buffer.from("secret-b"))).toBe(8);
  expect(takeEphemeralPayload("vg_same", "user-a")?.toString("utf8")).toBe("secret-a");
  expect(takeEphemeralPayload("vg_same", "user-a")).toBeNull();
  expect(putEphemeralPayload("vg_same", "user-a", Buffer.from("secret-a2"))).toBe(9);
  expect(putEphemeralPayload("vg_same", "user-a", Buffer.from("overwrite"))).toBe(0);
  expect(takeEphemeralPayload("vg_same", "user-a")?.toString("utf8")).toBe("secret-a2");
  expect(takeEphemeralPayload("vg_same", "user-b")?.toString("utf8")).toBe("secret-b");
  putEphemeralPayload("vg_clear", "user-a", "payload");
  clearEphemeralPayload("vg_clear", "user-b");
  expect(takeEphemeralPayload("vg_clear", "user-a")?.toString("utf8")).toBe("payload");
  clearAllEphemeralPayloads();

  const t = makeTestApp(undefined, {
    deps: { vaultFillHost: async () => ({ filled: true }) },
  });
  try {
    const a = await registerUser(t.app, "vault-grant-a@example.test");
    const b = await registerUser(t.app, "vault-grant-b@example.test");
    const sa = await api(t.app, "POST", "/v1/browser/sessions", a.token, { site: "https://example.test" });
    const sb = await api(t.app, "POST", "/v1/browser/sessions", b.token, { site: "https://example.test" });
    const body = (sessionId: string) => ({
      browserSessionId: sessionId,
      origin: "https://example.test",
      selector: "#password",
      biometric: true,
      consent: true,
      grantId: "caller_chosen_global_id",
    });
    const ga = await api(t.app, "POST", "/v1/vault/fill", a.token, body(sa.json.session.id));
    expect(ga.status).toBe(201);
    expect(ga.json.grant.id).not.toBe("caller_chosen_global_id");
    const gb = await api(t.app, "POST", "/v1/vault/fill", b.token, body(sb.json.session.id));
    expect(gb.status).toBe(201);
    expect(gb.json.grant.id).not.toBe(ga.json.grant.id);
    expect(gb.json.grant.userId).toBe(b.userId);
  } finally {
    await t.stop();
  }
});

test("vault fill delivery rejects revoked/expired browser sessions and grant creation on expired session", async () => {
  let hostCalls = 0;
  const t = makeTestApp(undefined, {
    deps: { vaultFillHost: async () => { hostCalls += 1; return { filled: true }; } },
  });
  try {
    const owner = await registerUser(t.app, "vault-session-owner@example.test");
    const session = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const base = {
      browserSessionId: session.json.session.id,
      origin: "https://example.test",
      selector: "#password",
      biometric: true,
      consent: true,
    };
    const grant = await api(t.app, "POST", "/v1/vault/fill", owner.token, base);
    expect(grant.status).toBe(201);
    const rev = await api(t.app, "DELETE", `/v1/browser/sessions/${session.json.session.id}`, owner.token);
    expect(rev.status).toBe(200);
    const grantRow = t.app.db.query("SELECT state FROM vault_fill_grants WHERE id = ?").get(grant.json.grant.id) as any;
    expect(grantRow.state).toBe("revoked");
    const deliverRevoked = await api(t.app, "POST", `/v1/vault/fill/${grant.json.grant.id}/deliver`, owner.token, { secret: "s" });
    expect(deliverRevoked.status).toBe(410);
    expect(hostCalls).toBe(0);

    const session2 = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const base2 = { ...base, browserSessionId: session2.json.session.id };
    const grant2 = await api(t.app, "POST", "/v1/vault/fill", owner.token, base2);
    expect(grant2.status).toBe(201);
    t.app.db.query("UPDATE browser_sessions SET expires_at = '2000-01-01T00:00:00.000Z' WHERE id = ?").run(session2.json.session.id);
    const deliverExpired = await api(t.app, "POST", `/v1/vault/fill/${grant2.json.grant.id}/deliver`, owner.token, { secret: "s" });
    expect(deliverExpired.status).toBe(410);
    expect(hostCalls).toBe(0);
    const afterExpiry = await api(t.app, "POST", "/v1/vault/fill", owner.token, base2);
    expect(afterExpiry.status).toBe(410);
  } finally {
    await t.stop();
  }
});

test("H1 production vault fill path: server route -> InternalClient -> agent-host fake Chromium with session profile", async () => {
  const calls: any[] = [];
  let closed = 0;
  let appliedProfile: any = null;
  const fakeEngine = {
    async goto(url: string) { calls.push(["goto", url]); },
    async click() {},
    async type(selector: string, text: string) { calls.push(["type", selector, text]); },
    async waitFor() {},
    async text() { return ""; },
    async screenshot() { return "AA=="; },
    async applyProfile(profile: any) { appliedProfile = profile; calls.push(["applyProfile"]); },
    async exportProfile() { return { cookies: [], storage: {} }; },
    async close() { closed += 1; },
  };
  const host = createHost({
    port: 0,
    hostname: "127.0.0.1",
    dataDir: mkdtempSync(join(tmpdir(), "vault-h1-host-")),
    secret: TEST_SECRET,
    logger: createLogger({ sink: () => {}, level: "error" }),
    browserEngineFactory: async () => fakeEngine as any,
  });
  const t = makeTestApp(undefined, { hostUrl: host.url });
  try {
    const owner = await registerUser(t.app, "vault-h1@example.test");
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sessionId = created.json.session.id;
    const cookieCanary = "vault-h1-cookie-canary-12345";
    saveBrowserProfile(t.app.db, t.cfg, owner.userId, sessionId, {
      cookies: [{ name: "sid", value: cookieCanary, domain: "example.test" }],
      storage: { key: "value" },
    });
    const secretCanary = "vault-h1-secret-canary-987654";
    const response = await api(t.app, "POST", "/v1/vault/fill", owner.token, {
      browserSessionId: sessionId,
      origin: "https://example.test",
      selector: "#password",
      biometric: true,
      consent: true,
      secret: secretCanary,
    });
    expect(response.status).toBe(200);
    expect(response.json.filled).toBe(true);
    expect(response.text).not.toContain(secretCanary);
    expect(response.text).not.toContain(cookieCanary);
    expect(t.logs.join("\n")).not.toContain(secretCanary);
    expect(calls).toEqual([
      ["applyProfile"],
      ["goto", "https://example.test"],
      ["type", "#password", secretCanary],
    ]);
    expect(appliedProfile.cookies[0].value).toBe(cookieCanary);
    expect(closed).toBe(1);
    expect(t.app.db.query("SELECT filled, error_code FROM vault_fill_grants WHERE user_id = ?").get(owner.userId)).toMatchObject({
      filled: 1,
      error_code: null,
    });
  } finally {
    await t.stop();
    await host.stop();
  }
});

test("M8 manual payment always requires approval; configured partner without adapter returns 503 before creating approval", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "vault-m8-manual@example.test");
    await allowPolicy(t.app, owner.token);
    const before = (t.app.db.query("SELECT COUNT(*) AS n FROM approvals WHERE user_id = ?").get(owner.userId) as any).n;
    const manual = await api(t.app, "POST", "/v1/vault/payment-request", owner.token, {
      merchant: "Example Store",
      value: 12.5,
      currency: "BRL",
    });
    expect(manual.status).toBe(200);
    expect(manual.json.approvalRequired).toBe(true);
    expect(manual.json.approvalId).toBeTruthy();
    expect(manual.json.invoice.mode).toBe("manual");
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM approvals WHERE user_id = ?").get(owner.userId) as any).n).toBe(before + 1);
  } finally {
    await t.stop();
  }

  const tp = makeTestApp({ CARD_ISSUER_PARTNER: "acme_pay" });
  try {
    const owner = await registerUser(tp.app, "vault-m8-partner@example.test");
    await allowPolicy(tp.app, owner.token);
    const res = await api(tp.app, "POST", "/v1/vault/payment-request", owner.token, {
      merchant: "Example Store",
      value: 10,
      currency: "BRL",
      biometric: true,
      paymentToken: "tok_123456789",
    });
    expect(res.status).toBe(503);
    expect(res.json.error.code).toBe("partner_not_configured");
    const approvals = tp.app.db.query("SELECT COUNT(*) AS n FROM approvals WHERE user_id = ?").get(owner.userId) as any;
    expect(approvals.n).toBe(0);
  } finally {
    await tp.stop();
  }
});
