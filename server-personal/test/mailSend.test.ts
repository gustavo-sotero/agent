import { expect, test } from "bun:test";
import { api, makeTestApp, registerUser } from "./helpers/app";
import { ASSISTANT_DISCLOSURE_LINE } from "../src/mail/drafts";

const AUTO_REVIEW_FETCH = (async () =>
  new Response(JSON.stringify({ choices: [{ message: { content: '{"decision":"allow","reason":"ok"}' } }] }), {
    status: 200,
    headers: { "content-type": "application/json" },
  })) as any;

test("drafts never send; reply-all expands recipients explicitly; cancel draft", async () => {
  let relayCalls = 0;
  const fakeFetch = (async () => {
    relayCalls += 1;
    return new Response(JSON.stringify({ id: "relay-1" }), { status: 200 });
  }) as any;
  const t = makeTestApp(
    {
      MAIL_EGRESS_URL: "https://relay.example.test/v1/send",
      MAIL_EGRESS_API_KEY: "relay-api-key-12345678",
      MAIL_EGRESS_FROM: "agent@example.test",
      MAIL_EGRESS_DKIM_DOMAIN: "example.test",
      MAIL_EGRESS_DKIM_SELECTOR: "s1",
    },
    { deps: { relayOverrides: { fetchImpl: fakeFetch } } },
  );
  try {
    const owner = await registerUser(t.app, "send-owner@example.test");
    await api(t.app, "PUT", "/v1/mail/identity", owner.token, {
      address: "agent@example.test",
      verifiedOwners: ["owner@example.test"],
      dailyLimit: 10,
    });
    // Seed an inbound thread with multiple recipients via ingest route.
    const raw = JSON.stringify({
      message_id: "<m1@example.test>",
      from: "alice@example.test",
      to: "bob@example.test, agent@example.test",
      cc: "carol@example.test",
      subject: "Plan",
      body: "Original body",
    });
    // Directly ingest with helper to control to/cc fields.
    const { ingestInboundMail } = await import("../src/mail/ingest");
    await ingestInboundMail(t.app.db, t.cfg, {
      message_id: "<m1@example.test>",
      from: "alice@example.test",
      to: "bob@example.test, agent@example.test",
      cc: "carol@example.test",
      subject: "Plan",
      body: "Original body",
    }, { userId: owner.userId });
    const threads = await api(t.app, "GET", "/v1/mail/threads", owner.token);
    const thread = await api(t.app, "GET", `/v1/mail/threads/${threads.json.threads[0].id}`, owner.token);
    const parentMessage = thread.json.thread.messages[0];

    const draftRes = await api(t.app, "POST", "/v1/mail/drafts", owner.token, {
      inReplyTo: parentMessage.messageId,
      replyAll: true,
      body: "Thanks all, will do.",
    }, { "idempotency-key": "draft-1" });
    expect(draftRes.status).toBe(201);
    const draft = draftRes.json.draft;
    expect(draft.state).toBe("draft");
    expect(draft.to).toEqual(["alice@example.test"]);
    expect(draft.cc).toEqual(expect.arrayContaining(["bob@example.test", "carol@example.test"]));
    expect(draft.bcc).toEqual([]);
    expect(relayCalls).toBe(0);
    // Idempotency on draft creation
    const dup = await api(t.app, "POST", "/v1/mail/drafts", owner.token, {
      inReplyTo: parentMessage.messageId,
      replyAll: true,
      body: "Thanks all, will do.",
    }, { "idempotency-key": "draft-1" });
    expect(dup.json.duplicate).toBe(true);
    expect(dup.json.draft.id).toBe(draft.id);
    // Cancel draft
    const cancel = await api(t.app, "DELETE", `/v1/mail/drafts/${draft.id}`, owner.token);
    expect(cancel.status).toBe(200);
    expect((await api(t.app, "GET", "/v1/mail/drafts", owner.token)).json.drafts.length).toBe(0);
    expect(relayCalls).toBe(0);
    void raw;
  } finally {
    await t.stop();
  }
});

test("send requires approval/auto-review fail-closed; with approval+allow sends once via DKIM relay; retry idempotent; daily limit; assistant disclosure; no body logs", async () => {
  const relayBodies: any[] = [];
  const fakeFetch = (async (url: any, init: any) => {
    const body = JSON.parse(init.body);
    relayBodies.push({ url: String(url), headers: init.headers, body });
    return new Response(JSON.stringify({ id: "relay-ok-1" }), { status: 200 });
  }) as any;
  const t = makeTestApp(
    {
      MAIL_EGRESS_URL: "https://relay.example.test/v1/send",
      MAIL_EGRESS_API_KEY: "relay-api-key-12345678",
      MAIL_EGRESS_FROM: "agent@example.test",
      MAIL_EGRESS_DAILY_LIMIT: "2",
      MAIL_EGRESS_DKIM_DOMAIN: "example.test",
      MAIL_EGRESS_DKIM_SELECTOR: "s1",
    },
    { deps: { relayOverrides: { fetchImpl: fakeFetch } } },
  );
  try {
    const owner = await registerUser(t.app, "send-owner2@example.test");
    await api(t.app, "PUT", "/v1/mail/identity", owner.token, {
      address: "agent@example.test",
      verifiedOwners: ["owner@example.test"],
      dailyLimit: 2,
      assistantDisclosure: true,
    });
    async function sendOnce(body: any) {
      // Mutable gateDeps per request are not exposed over HTTP; use policy + approval flow with deps configured below via direct module for auto-review success.
      return api(t.app, "POST", "/v1/mail/send", owner.token, body);
    }
    const bodyCanary = "Secret outgoing body canary 9911";
    const first = await sendOnce({ to: ["friend@example.test"], subject: "Hi", body: bodyCanary });
    // Without auto-review configuration the gate fails closed -> approval required, not sent.
    expect([202, 403]).toContain(first.status);
    expect(relayBodies.length).toBe(0);
    // No body in logs
    expect(t.logs.join("\n")).not.toContain(bodyCanary);

    // Now send through module with gateDeps allowing auto review (same DB/config).
    const { sendMail } = await import("../src/mail/send");
    const sendOpts = {
      gateDeps: { autoReviewKey: "review-key-0123456789abcdef", autoReviewDailyLimit: 100, fetchImpl: AUTO_REVIEW_FETCH },
      relayOverrides: { fetchImpl: fakeFetch, dkimPrivateKey: undefined },
    };
    // Allow policy for mail send? gateEffect default ask -> approve then resend with grant.
    const attempt = await sendMail(t.app.db, t.cfg, owner.userId, {
      to: ["friend@example.test"],
      subject: "Hi",
      body: bodyCanary,
      idempotencyKey: "idem-send-1",
    }, sendOpts);
    expect(attempt.ok).toBe(false);
    if (!attempt.ok) {
      expect(attempt.approvalRequired).toBe(true);
      expect(attempt.approvalId).toBeTruthy();
      const approve = await api(t.app, "POST", `/v1/approvals/${attempt.approvalId}/respond`, owner.token, { decision: "approve" });
      expect(approve.status).toBe(200);
      const sent = await sendMail(t.app.db, t.cfg, owner.userId, {
        to: ["friend@example.test"],
        subject: "Hi",
        body: bodyCanary,
        idempotencyKey: "idem-send-1",
        grantId: attempt.approvalId,
        approvedActionHash: attempt.actionHash,
      }, sendOpts);
      expect(sent.ok).toBe(true);
      if (sent.ok) {
        expect(sent.duplicate).toBe(false);
        expect(sent.message.body).toContain(bodyCanary);
        expect(sent.message.body).toContain(ASSISTANT_DISCLOSURE_LINE);
        expect(sent.recipients.to).toEqual(["friend@example.test"]);
        const messageId = sent.message.id;
        // Retry same idempotency key -> same message id, no second relay call.
        const retry = await sendMail(t.app.db, t.cfg, owner.userId, {
          to: ["friend@example.test"],
          subject: "Hi",
          body: bodyCanary,
          idempotencyKey: "idem-send-1",
        }, sendOpts);
        expect(retry.ok).toBe(true);
        if (retry.ok) {
          expect(retry.duplicate).toBe(true);
          expect(retry.message.id).toBe(messageId);
        }
        expect(relayBodies.length).toBe(1);
        expect(relayBodies[0].headers["idempotency-key"]).toBe("idem-send-1");
        expect(relayBodies[0].body.text).toContain(ASSISTANT_DISCLOSURE_LINE);
        // Daily limit (2): one more allowed, third blocked.
        const allowAll = await api(t.app, "PUT", "/v1/policies", owner.token, {
          version: 1,
          rules: [{ id: "allow", scope: "global", decision: "allow" }],
        });
        expect(allowAll.status).toBe(200);
        const second = await sendMail(t.app.db, t.cfg, owner.userId, { to: ["two@example.test"], subject: "Second", body: "two" }, sendOpts);
        expect(second.ok).toBe(true);
        expect(relayBodies.length).toBe(2);
        // After two reserved messages (dailyLimit 2), the third is blocked by 429.
        await expect(
          sendMail(t.app.db, t.cfg, owner.userId, { to: ["three@example.test"], subject: "Third", body: "three" }, sendOpts),
        ).rejects.toMatchObject({ status: 429, code: "mail_daily_limit" });
        expect(relayBodies.length).toBe(2);
      }
    }
  } finally {
    await t.stop();
  }
});
