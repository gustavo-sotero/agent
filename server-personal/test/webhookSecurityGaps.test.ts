import { expect, test } from "bun:test";
import { existsSync } from "node:fs";
import { join } from "node:path";
import { Audit } from "../src/observability/audit";
import { Dispatcher } from "../src/jobs/dispatcher";
import { enqueueJob } from "../src/jobs/queue";
import { acceptWebhookDelivery } from "../src/webhooks/dispatch";
import { getWebhookRow } from "../src/webhooks/store";
import { signWebhook, verifyWebhookSignature } from "../src/webhooks/verify";
import { api, allowPolicy, makeTestApp, registerUser } from "./helpers/app";

function signed(secret: string, deliveryId: string, body: string, timestampSec = Math.floor(Date.now() / 1000)) {
  const timestamp = String(timestampSec);
  return {
    "content-type": "application/json",
    "webhook-id": deliveryId,
    "webhook-timestamp": timestamp,
    "webhook-signature": signWebhook(secret, timestamp, deliveryId, body),
  };
}

interface ReceivedRequest {
  method: string;
  url: string;
  headers: Record<string, string>;
  body: string;
}

function startReceiver(respond: (req: ReceivedRequest, index: number) => Response | Promise<Response>) {
  const requests: ReceivedRequest[] = [];
  const server = Bun.serve({
    hostname: "127.0.0.1",
    port: 0,
    async fetch(req) {
      const body = await req.text();
      const recorded: ReceivedRequest = {
        method: req.method,
        url: req.url,
        headers: Object.fromEntries(req.headers.entries()),
        body,
      };
      requests.push(recorded);
      return await respond(recorded, requests.length);
    },
  });
  return {
    server,
    port: server.port as number,
    requests,
    stop: () => server.stop(true),
  };
}

async function makeAllowedWebhook(t: ReturnType<typeof makeTestApp>, email: string, destinationUrl?: string) {
  const user = await registerUser(t.app, email);
  await allowPolicy(t.app, user.token);
  const created = await api(t.app, "POST", "/v1/webhooks", user.token, {
    name: "outbound",
    ...(destinationUrl ? { destinationUrl } : {}),
  });
  expect(created.status).toBe(201);
  return { user, id: created.json.webhook.id as string, secret: created.json.secret as string };
}

// ---------------------------------------------------------------------------
// 1. Trusted `_gatePassed` must not suppress agent/model external-output review
// ---------------------------------------------------------------------------

test("webhook agent job with _gatePassed still runs fail-closed auto-review at execution", async () => {
  const t = makeTestApp();
  try {
    const user = await registerUser(t.app, "wh-gate-review@example.test");
    await allowPolicy(t.app, user.token);
    const created = await api(t.app, "POST", "/v1/webhooks", user.token, { name: "gate" });
    const id = created.json.webhook.id as string;
    const secret = created.json.secret as string;
    const rawBody = JSON.stringify({ event_type: "change", data: { text: "external content" } });

    // Allow policy creates a queued agent job (no model call at webhook dispatch).
    const accepted = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, rawBody, signed(secret, "d-review-0", rawBody));
    expect(accepted.status).toBe(202);
    expect(accepted.json.decision).toBe("allow");
    expect(accepted.json.dispatched).toBe(true);
    const jobId = accepted.json.jobId as string;
    const row = t.app.db.query("SELECT * FROM jobs WHERE id = ?").get(jobId) as any;
    expect(row.state).toBe("queued");

    // No AUTO_REVIEW_KEY configured -> external-output review fails closed at execution.
    let modelCalls = 0;
    const gateDeps: any = { fetchImpl: null };
    const dispatcher = new Dispatcher({
      db: t.app.db,
      config: t.cfg,
      logger: t.app.logger,
      metrics: t.app.metrics,
      gateDeps,
      modelRunner: async () => {
        modelCalls += 1;
        return { state: "done", result: "should-not-run" };
      },
    });
    const noKey = await dispatcher.dispatchJob(jobId);
    expect(noKey?.state).toBe("failed");
    expect(String(noKey?.error)).toContain("policy_ask");
    expect(String(noKey?.error)).toContain("auto_review_key_missing");
    expect(modelCalls).toBe(0);

    // Configure the separate auto-review key for classifier scenarios.
    t.cfg.autoReviewKey = "auto-review-key-0123456789abcdef";
    const whRow = getWebhookRow(t.app.db, id)!;
    const acceptAgentJob = async (deliveryId: string) => {
      const body = JSON.stringify({ event_type: "change", data: { deliveryId } });
      const res = await acceptWebhookDelivery(t.app.db, t.cfg, whRow, JSON.parse(body), {
        deliveryId,
        rawBody: body,
      });
      expect(res.decision).toBe("allow");
      expect(res.jobId).toBeTruthy();
      return res.jobId!;
    };
    const classifier = (content: string, status = 200) =>
      (async () =>
        new Response(JSON.stringify({ choices: [{ message: { content } }] }), { status })) as any;

    // Classifier deny blocks execution.
    gateDeps.fetchImpl = classifier('{"decision":"deny","reason":"malicious"}');
    const denyJob = await acceptAgentJob("d-review-deny");
    const denied = await dispatcher.dispatchJob(denyJob);
    expect(denied?.state).toBe("failed");
    expect(String(denied?.error)).toContain("policy_deny:auto_review:malicious");
    expect(modelCalls).toBe(0);

    // Classifier HTTP/parse error fails closed (ask) and does not execute.
    gateDeps.fetchImpl = classifier("oops", 500);
    const errorJob = await acceptAgentJob("d-review-error");
    const errored = await dispatcher.dispatchJob(errorJob);
    expect(errored?.state).toBe("failed");
    expect(String(errored?.error)).toContain("policy_ask");
    expect(String(errored?.error)).toContain("auto_review_http_500");
    expect(modelCalls).toBe(0);

    // Classifier timeout fails closed (ask) and does not execute.
    const hangingFetch = ((_url: any, init: any) =>
      new Promise((_resolve, reject) => {
        init.signal.addEventListener("abort", () => {
          const err: any = new Error("aborted");
          err.name = "AbortError";
          reject(err);
        });
      })) as any;
    gateDeps.fetchImpl = hangingFetch;
    gateDeps.timeoutMs = 25;
    const timeoutJob = await acceptAgentJob("d-review-timeout");
    const timedOut = await dispatcher.dispatchJob(timeoutJob);
    expect(timedOut?.state).toBe("failed");
    expect(String(timedOut?.error)).toContain("auto_review_timeout");
    expect(modelCalls).toBe(0);

    // Classifier allow runs the model runner once.
    gateDeps.fetchImpl = classifier('{"decision":"allow","reason":"safe"}');
    gateDeps.timeoutMs = 1000;
    const allowJob = await acceptAgentJob("d-review-allow");
    const allowed = await dispatcher.dispatchJob(allowJob);
    expect(allowed?.state).toBe("done");
    expect(modelCalls).toBe(1);

    // Later policy change is respected even for trusted `_gatePassed` agent jobs.
    const latePolicyJob = await acceptAgentJob("d-review-late-policy");
    await api(t.app, "PUT", "/v1/policies", user.token, {
      version: 2,
      rules: [{ id: "deny-agent-after", tool: "jobs", action: "agent", decision: "deny" }],
    });
    const blockedByPolicy = await dispatcher.dispatchJob(latePolicyJob);
    expect(blockedByPolicy?.state).toBe("failed");
    expect(String(blockedByPolicy?.error)).toContain("policy_deny");
    expect(modelCalls).toBe(1);

    // Non-external-output kinds keep the trusted `_gatePassed` behaviour (no policy re-ask).
    const indexJob = enqueueJob(t.app.db, {
      userId: user.userId,
      kind: "index",
      idempotencyKey: "trusted-index-gate",
      payload: { libraryItemId: "missing-item", _gatePassed: true },
    });
    const indexRes = await dispatcher.dispatchJob(indexJob.job.id);
    expect(String(indexRes?.error ?? "")).toContain("library_index_failed");
    expect(String(indexRes?.error ?? "")).not.toContain("policy_");
  } finally {
    await t.stop();
  }
});

// ---------------------------------------------------------------------------
// 3. Outbound webhook delivery via durable `webhook_outbound` jobs
// ---------------------------------------------------------------------------

test("accepted webhook with destination_url enqueues an outbound job without secrets", async () => {
  const t = makeTestApp();
  try {
    const user = await registerUser(t.app, "wh-outbound-enqueue@example.test");
    const created = await api(t.app, "POST", "/v1/webhooks", user.token, {
      name: "outbound",
      destinationUrl: "https://public.example.test/hook",
    });
    const id = created.json.webhook.id as string;
    const secret = created.json.secret as string;
    const body = JSON.stringify({ event_type: "change", data: { id: "1" } });

    // Default policy asks -> no agent job and no outbound delivery job.
    const asked = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, body, signed(secret, "d-ask-out", body));
    expect(asked.status).toBe(202);
    expect(asked.json.decision).toBe("ask");
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM jobs WHERE kind = 'webhook_outbound'").get() as any).n).toBe(0);

    await allowPolicy(t.app, user.token);
    const allowed = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, body, signed(secret, "d-accept-out", body));
    expect(allowed.status).toBe(202);
    expect(allowed.json.decision).toBe("allow");
    expect(allowed.json.outboundJobId).toBeTruthy();
    const job = t.app.db.query("SELECT * FROM jobs WHERE id = ?").get(allowed.json.outboundJobId) as any;
    expect(job.kind).toBe("webhook_outbound");
    expect(job.state).toBe("queued");
    const payload = JSON.parse(job.payload);
    expect(payload.webhookId).toBe(id);
    expect(payload.deliveryId).toBe("d-accept-out");
    expect(payload.body).toBe(body);
    expect(JSON.stringify(payload)).not.toContain(secret);
    expect(job.payload).not.toContain("whsec_");
    expect(Audit.list(t.app.db, user.userId).map((e) => e.event)).toContain("webhook.outbound_enqueued");
  } finally {
    await t.stop();
  }
});

test("outbound job retries 5xx with 1000/2000/4000 backoff, verifies signature, no secret leaks", async () => {
  const statuses = [500, 503, 200];
  const receiver = startReceiver((_req, index) => new Response("ok", { status: statuses[index - 1] ?? 500 }));
  const t = makeTestApp();
  try {
    const { user, id, secret } = await makeAllowedWebhook(t, "wh-outbound-retry@example.test", "http://outbound.example.test/hook");
    t.app.db.query("UPDATE webhooks SET destination_url = ? WHERE id = ?").run(`http://outbound.example.test:${receiver.port}/hook`, id);
    const body = JSON.stringify({ event_type: "change", data: { retry: true } });
    const accepted = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, body, signed(secret, "d-retry-out", body));
    expect(accepted.status).toBe(202);
    const outboundJobId = accepted.json.outboundJobId as string;
    const sleeps: number[] = [];
    const dispatcher = new Dispatcher({
      db: t.app.db,
      config: t.cfg,
      logger: t.app.logger,
      metrics: t.app.metrics,
      webhookOutbound: {
        sleep: async (ms) => {
          sleeps.push(ms);
        },
        ssrf: {
          allowLoopback: true,
          allowPorts: [receiver.port],
          lookup: async () => [{ address: "127.0.0.1", family: 4 }],
        },
      },
    });
    const finished = await dispatcher.dispatchJob(outboundJobId);
    expect(finished?.state).toBe("done");
    expect(receiver.requests.length).toBe(3);
    expect(sleeps).toEqual([1000, 2000]);
    for (const req of receiver.requests) {
      expect(req.body).toBe(body);
      expect(req.headers["webhook-id"]).toBe("d-retry-out");
      const verified = verifyWebhookSignature({
        secret,
        timestamp: req.headers["webhook-timestamp"],
        deliveryId: req.headers["webhook-id"],
        signature: req.headers["webhook-signature"],
        rawBody: req.body,
        nowMs: Date.now(),
      });
      expect(verified.ok).toBe(true);
    }
    const auditText = JSON.stringify(t.app.db.query("SELECT * FROM audit WHERE user_id = ?").all(user.userId));
    expect(auditText).toContain("webhook.outbound_delivered");
    expect(auditText).not.toContain(secret);
    expect(auditText).not.toContain("whsec_");
    expect(JSON.stringify(finished)).not.toContain(secret);
    expect(t.logs.join("\n")).not.toContain(secret);
  } finally {
    receiver.stop();
    await t.stop();
  }
});

test("outbound job: 4xx is not retried; exhausted 5xx makes 4 attempts and dead-letters", async () => {
  const t = makeTestApp();
  const receiver400 = startReceiver(() => new Response("bad", { status: 400 }));
  const receiver500 = startReceiver(() => new Response("server error", { status: 500 }));
  try {
    const { id, secret } = await makeAllowedWebhook(t, "wh-outbound-exhaust@example.test", "http://outbound.example.test/hook");
    const body = JSON.stringify({ event_type: "change" });
    const accepted4 = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, body, signed(secret, "d-4xx", body));
    const accepted5 = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, body, signed(secret, "d-5xx", body));
    expect(accepted4.status).toBe(202);
    expect(accepted5.status).toBe(202);

    // 4xx receiver: single attempt, no retry sleep.
    t.app.db.query("UPDATE webhooks SET destination_url = ? WHERE id = ?").run(`http://outbound.example.test:${receiver400.port}/hook`, id);
    const sleeps4: number[] = [];
    const d4 = new Dispatcher({
      db: t.app.db,
      config: t.cfg,
      logger: t.app.logger,
      metrics: t.app.metrics,
      webhookOutbound: {
        sleep: async (ms) => {
          sleeps4.push(ms);
        },
        ssrf: {
          allowLoopback: true,
          allowPorts: [receiver400.port],
          lookup: async () => [{ address: "127.0.0.1", family: 4 }],
        },
      },
    });
    const job4 = await d4.dispatchJob(accepted4.json.outboundJobId);
    expect(job4?.state).toBe("failed");
    expect(receiver400.requests.length).toBe(1);
    expect(sleeps4).toEqual([]);
    expect(String(job4?.error)).toContain("destination_rejected");

    // 5xx receiver: four attempts, 1000/2000/4000 sleeps, dead-lettered.
    t.app.db.query("UPDATE webhooks SET destination_url = ? WHERE id = ?").run(`http://outbound.example.test:${receiver500.port}/hook`, id);
    const sleeps5: number[] = [];
    const d5 = new Dispatcher({
      db: t.app.db,
      config: t.cfg,
      logger: t.app.logger,
      metrics: t.app.metrics,
      webhookOutbound: {
        sleep: async (ms) => {
          sleeps5.push(ms);
        },
        ssrf: {
          allowLoopback: true,
          allowPorts: [receiver500.port],
          lookup: async () => [{ address: "127.0.0.1", family: 4 }],
        },
      },
    });
    const job5 = await d5.dispatchJob(accepted5.json.outboundJobId);
    expect(job5?.state).toBe("failed");
    expect(job5?.deadLetter).toBe(true);
    expect(receiver500.requests.length).toBe(4);
    expect(sleeps5).toEqual([1000, 2000, 4000]);
    expect(String(job5?.error)).toContain("destination_error");
  } finally {
    receiver400.stop();
    receiver500.stop();
    await t.stop();
  }
});

test("outbound job honour disable and secret rotation before/ between attempts", async () => {
  const receiver = startReceiver((_req, index) => new Response("ok", { status: index === 1 ? 500 : 200 }));
  const t = makeTestApp();
  try {
    // Disabled before delivery: skipped without any network call.
    const disabled = await makeAllowedWebhook(t, "wh-outbound-disabled@example.test", "http://outbound.example.test/hook");
    t.app.db.query("UPDATE webhooks SET destination_url = ? WHERE id = ?").run(`http://outbound.example.test:${receiver.port}/hook`, disabled.id);
    const body = JSON.stringify({ event_type: "change" });
    const acceptedDisabled = await api(t.app, "POST", `/v1/webhooks/${disabled.id}`, undefined, body, signed(disabled.secret, "d-disabled", body));
    expect(acceptedDisabled.status).toBe(202);
    await api(t.app, "PATCH", `/v1/webhooks/${disabled.id}`, disabled.user.token, { enabled: false });
    const before = receiver.requests.length;
    const dispatcher = new Dispatcher({
      db: t.app.db,
      config: t.cfg,
      logger: t.app.logger,
      metrics: t.app.metrics,
      webhookOutbound: {
        sleep: async () => {},
        ssrf: {
          allowLoopback: true,
          allowPorts: [receiver.port],
          lookup: async () => [{ address: "127.0.0.1", family: 4 }],
        },
      },
    });
    const skipped = await dispatcher.dispatchJob(acceptedDisabled.json.outboundJobId);
    expect(skipped?.state).toBe("cancelled");
    expect((skipped?.result as any)?.reason).toBe("webhook_disabled");
    expect(receiver.requests.length).toBe(before);

    // Disabled between attempts: first 500 then disabled during the retry sleep stops delivery.
    const between = await makeAllowedWebhook(t, "wh-outbound-disable-between@example.test", "http://outbound.example.test/hook");
    t.app.db.query("UPDATE webhooks SET destination_url = ? WHERE id = ?").run(`http://outbound.example.test:${receiver.port}/hook`, between.id);
    const acceptedBetween = await api(t.app, "POST", `/v1/webhooks/${between.id}`, undefined, body, signed(between.secret, "d-disable-between", body));
    expect(acceptedBetween.status).toBe(202);
    let disableSleepCalls = 0;
    const dBetween = new Dispatcher({
      db: t.app.db,
      config: t.cfg,
      logger: t.app.logger,
      metrics: t.app.metrics,
      webhookOutbound: {
        sleep: async () => {
          disableSleepCalls += 1;
          t.app.db.query("UPDATE webhooks SET enabled = 0 WHERE id = ?").run(between.id);
        },
        ssrf: {
          allowLoopback: true,
          allowPorts: [receiver.port],
          lookup: async () => [{ address: "127.0.0.1", family: 4 }],
        },
      },
    });
    const beforeBetween = receiver.requests.length;
    const stopped = await dBetween.dispatchJob(acceptedBetween.json.outboundJobId);
    expect(stopped?.state).toBe("cancelled");
    expect((stopped?.result as any)?.reason).toBe("webhook_disabled");
    expect(disableSleepCalls).toBe(1);
    expect(receiver.requests.length).toBeLessThanOrEqual(beforeBetween + 1);

    // Rotated secret before delivery: execution uses the current secret, old signature fails.
    const rotated = await makeAllowedWebhook(t, "wh-outbound-rotate@example.test", "http://outbound.example.test/hook");
    t.app.db.query("UPDATE webhooks SET destination_url = ? WHERE id = ?").run(`http://outbound.example.test:${receiver.port}/hook`, rotated.id);
    const acceptedRotated = await api(t.app, "POST", `/v1/webhooks/${rotated.id}`, undefined, body, signed(rotated.secret, "d-rotated", body));
    expect(acceptedRotated.status).toBe(202);
    const rotateRes = await api(t.app, "POST", `/v1/webhooks/${rotated.id}/rotate`, rotated.user.token);
    expect(rotateRes.status).toBe(200);
    const newSecret = rotateRes.json.secret as string;
    expect(newSecret).not.toBe(rotated.secret);
    const beforeRotated = receiver.requests.length;
    const finished = await dispatcher.dispatchJob(acceptedRotated.json.outboundJobId);
    expect(finished?.state).toBe("done");
    const delivered = receiver.requests[receiver.requests.length - 1];
    expect(receiver.requests.length).toBe(beforeRotated + 1);
    expect(delivered.body).toBe(body);
    expect(
      verifyWebhookSignature({
        secret: newSecret,
        timestamp: delivered.headers["webhook-timestamp"],
        deliveryId: delivered.headers["webhook-id"],
        signature: delivered.headers["webhook-signature"],
        rawBody: delivered.body,
        nowMs: Date.now(),
      }).ok,
    ).toBe(true);
    expect(
      verifyWebhookSignature({
        secret: rotated.secret,
        timestamp: delivered.headers["webhook-timestamp"],
        deliveryId: delivered.headers["webhook-id"],
        signature: delivered.headers["webhook-signature"],
        rawBody: delivered.body,
        nowMs: Date.now(),
      }).ok,
    ).toBe(false);
  } finally {
    receiver.stop();
    await t.stop();
  }
});

test("outbound job re-reads current secret on each retry and stops when the job is cancelled", async () => {
  const receiver = startReceiver((_req, index) => new Response("ok", { status: index % 2 === 1 ? 500 : 200 }));
  const t = makeTestApp();
  try {
    const { user, id, secret } = await makeAllowedWebhook(t, "wh-outbound-rotate-retry@example.test", "http://outbound.example.test/hook");
    t.app.db.query("UPDATE webhooks SET destination_url = ? WHERE id = ?").run(`http://outbound.example.test:${receiver.port}/hook`, id);
    const body = JSON.stringify({ event_type: "change", data: { rotate: true } });
    const accepted = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, body, signed(secret, "d-rotate-retry", body));
    expect(accepted.status).toBe(202);
    let newSecret = "";
    const sleeps: number[] = [];
    const dispatcher = new Dispatcher({
      db: t.app.db,
      config: t.cfg,
      logger: t.app.logger,
      metrics: t.app.metrics,
      webhookOutbound: {
        sleep: async (ms) => {
          sleeps.push(ms);
          const rotated = await api(t.app, "POST", `/v1/webhooks/${id}/rotate`, user.token);
          expect(rotated.status).toBe(200);
          newSecret = rotated.json.secret;
        },
        ssrf: {
          allowLoopback: true,
          allowPorts: [receiver.port],
          lookup: async () => [{ address: "127.0.0.1", family: 4 }],
        },
      },
    });
    const finished = await dispatcher.dispatchJob(accepted.json.outboundJobId);
    expect(finished?.state).toBe("done");
    expect(sleeps).toEqual([1000]);
    expect(receiver.requests.length).toBe(2);
    const [first, second] = receiver.requests;
    expect(newSecret).toBeTruthy();
    expect(newSecret).not.toBe(secret);
    // First attempt used the old secret; the retry used the rotated secret.
    expect(verifyWebhookSignature({ secret, timestamp: first.headers["webhook-timestamp"], deliveryId: first.headers["webhook-id"], signature: first.headers["webhook-signature"], rawBody: first.body, nowMs: Date.now() }).ok).toBe(true);
    expect(verifyWebhookSignature({ secret: newSecret, timestamp: second.headers["webhook-timestamp"], deliveryId: second.headers["webhook-id"], signature: second.headers["webhook-signature"], rawBody: second.body, nowMs: Date.now() }).ok).toBe(true);
    expect(verifyWebhookSignature({ secret, timestamp: second.headers["webhook-timestamp"], deliveryId: second.headers["webhook-id"], signature: second.headers["webhook-signature"], rawBody: second.body, nowMs: Date.now() }).ok).toBe(false);

    // Cancellation between attempts stops delivery.
    const cancelReceiver = startReceiver(() => new Response("err", { status: 500 }));
    try {
      const secondWebhook = await makeAllowedWebhook(t, "wh-outbound-cancel-between@example.test", "http://outbound.example.test/hook");
      t.app.db.query("UPDATE webhooks SET destination_url = ? WHERE id = ?").run(`http://outbound.example.test:${cancelReceiver.port}/hook`, secondWebhook.id);
      const acceptedCancel = await api(t.app, "POST", `/v1/webhooks/${secondWebhook.id}`, undefined, body, signed(secondWebhook.secret, "d-cancel-between", body));
      expect(acceptedCancel.status).toBe(202);
      const cancelJobId = acceptedCancel.json.outboundJobId as string;
      const dCancel = new Dispatcher({
        db: t.app.db,
        config: t.cfg,
        logger: t.app.logger,
        metrics: t.app.metrics,
        webhookOutbound: {
          sleep: async () => {
            t.app.db.query("UPDATE jobs SET state = 'cancelled', ended_at = ?, updated_at = ? WHERE id = ?").run(new Date().toISOString(), new Date().toISOString(), cancelJobId);
          },
          ssrf: {
            allowLoopback: true,
            allowPorts: [cancelReceiver.port],
            lookup: async () => [{ address: "127.0.0.1", family: 4 }],
          },
        },
      });
      const cancelled = await dCancel.dispatchJob(cancelJobId);
      expect(cancelled?.state).toBe("cancelled");
      expect(cancelReceiver.requests.length).toBe(1);
    } finally {
      cancelReceiver.stop();
    }
  } finally {
    receiver.stop();
    await t.stop();
  }
});

test("outbound job blocks SSRF destinations (DNS private answer) without sending", async () => {
  const t = makeTestApp();
  try {
    const { id, secret } = await makeAllowedWebhook(t, "wh-outbound-ssrf@example.test", "https://blocked.example.test/hook");
    const body = JSON.stringify({ event_type: "change", data: { secret: "not-for-internal" } });
    const accepted = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, body, signed(secret, "d-ssrf", body));
    expect(accepted.status).toBe(202);
    const dispatcher = new Dispatcher({
      db: t.app.db,
      config: t.cfg,
      logger: t.app.logger,
      metrics: t.app.metrics,
      webhookOutbound: {
        sleep: async () => {},
        ssrf: {
          lookup: async () => [{ address: "10.0.0.5", family: 4 }],
        },
        // Even if a fetch hook were accidentally used, it must never be called for a blocked target.
        fetchImpl: undefined,
      },
    });
    const failed = await dispatcher.dispatchJob(accepted.json.outboundJobId);
    expect(failed?.state).toBe("failed");
    expect(String(failed?.error)).toContain("ssrf_blocked");
    expect((failed?.result as any)?.code).toBe("ssrf_blocked");
    const events = Audit.list(t.app.db, undefined).map((e) => e.event);
    expect(events).toContain("webhook.outbound_failed");
  } finally {
    await t.stop();
  }
});

test("outbound job with >60k body stores a file reference and forwards the bounded full body", async () => {
  const receiver = startReceiver(() => new Response("ok", { status: 200 }));
  const t = makeTestApp();
  try {
    const { id, secret } = await makeAllowedWebhook(t, "wh-outbound-large@example.test", "http://outbound.example.test/hook");
    t.app.db.query("UPDATE webhooks SET destination_url = ? WHERE id = ?").run(`http://outbound.example.test:${receiver.port}/hook`, id);
    const big = "x".repeat(70_000);
    const body = JSON.stringify({ event_type: "change", data: { big } });
    expect(body.length).toBeGreaterThan(60_000);
    const accepted = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, body, signed(secret, "d-large-out", body));
    expect(accepted.status).toBe(202);
    const job = t.app.db.query("SELECT * FROM jobs WHERE id = ?").get(accepted.json.outboundJobId) as any;
    const payload = JSON.parse(job.payload);
    expect(payload.body).toBeUndefined();
    expect(typeof payload.bodyFile).toBe("string");
    expect(job.payload.length).toBeLessThan(5000);
    expect(job.payload).not.toContain(secret);
    expect(job.payload).not.toContain(big.slice(0, 200));
    const dispatcher = new Dispatcher({
      db: t.app.db,
      config: t.cfg,
      logger: t.app.logger,
      metrics: t.app.metrics,
      webhookOutbound: {
        sleep: async () => {},
        ssrf: {
          allowLoopback: true,
          allowPorts: [receiver.port],
          lookup: async () => [{ address: "127.0.0.1", family: 4 }],
        },
      },
    });
    const finished = await dispatcher.dispatchJob(accepted.json.outboundJobId);
    expect(finished?.state).toBe("done");
    expect(receiver.requests.length).toBe(1);
    expect(receiver.requests[0].body).toBe(body);
    expect(receiver.requests[0].body.length).toBeLessThanOrEqual(512 * 1024);
    expect(
      verifyWebhookSignature({
        secret,
        timestamp: receiver.requests[0].headers["webhook-timestamp"],
        deliveryId: receiver.requests[0].headers["webhook-id"],
        signature: receiver.requests[0].headers["webhook-signature"],
        rawBody: receiver.requests[0].body,
        nowMs: Date.now(),
      }).ok,
    ).toBe(true);
  } finally {
    receiver.stop();
    await t.stop();
  }
});

test("webhook delete removes large-body payload dir and queued outbound job stops without network; disable keeps file but skips delivery", async () => {
  const receiver = startReceiver(() => new Response("ok", { status: 200 }));
  const t = makeTestApp();
  try {
    const { user, id, secret } = await makeAllowedWebhook(t, "wh-delete-cleanup@example.test", "http://outbound.example.test/hook");
    t.app.db.query("UPDATE webhooks SET destination_url = ? WHERE id = ?").run(`http://outbound.example.test:${receiver.port}/hook`, id);
    const big = "y".repeat(70_000);
    const body = JSON.stringify({ event_type: "change", data: { big } });
    const accepted = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, body, signed(secret, "d-delete-large", body));
    expect(accepted.status).toBe(202);
    expect(accepted.json.outboundJobId).toBeTruthy();
    const outboundRow = t.app.db.query("SELECT * FROM jobs WHERE id = ?").get(accepted.json.outboundJobId) as any;
    const payload = JSON.parse(outboundRow.payload);
    expect(typeof payload.bodyFile).toBe("string");
    const bodyFile = join(t.dir, payload.bodyFile);
    expect(existsSync(bodyFile)).toBe(true);

    // Disable skips delivery but preserves the queued body file (rotation/disable are reversible).
    expect((await api(t.app, "PATCH", `/v1/webhooks/${id}`, user.token, { enabled: false })).status).toBe(200);
    expect(existsSync(bodyFile)).toBe(true);
    const outboundDeps = {
      sleep: async () => {},
      ssrf: {
        allowLoopback: true,
        allowPorts: [receiver.port],
        lookup: async () => [{ address: "127.0.0.1", family: 4 }],
      },
    };
    const disabledRun = await new Dispatcher({
      db: t.app.db,
      config: t.cfg,
      logger: t.app.logger,
      metrics: t.app.metrics,
      webhookOutbound: outboundDeps,
    }).dispatchJob(accepted.json.outboundJobId);
    expect(disabledRun?.state).toBe("cancelled");
    expect((disabledRun?.result as any)?.reason).toBe("webhook_disabled");
    expect(receiver.requests.length).toBe(0);

    // Re-enable, queue another large delivery, then delete the webhook.
    expect((await api(t.app, "PATCH", `/v1/webhooks/${id}`, user.token, { enabled: true })).status).toBe(200);
    const accepted2 = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, body, signed(secret, "d-delete-large-2", body));
    expect(accepted2.status).toBe(202);
    const job2 = t.app.db.query("SELECT * FROM jobs WHERE id = ?").get(accepted2.json.outboundJobId) as any;
    const payload2 = JSON.parse(job2.payload);
    const bodyDir = join(t.dir, "files", user.userId, `webhook-${(await import("../src/shared/ids")).sha256Hex("d-delete-large-2").slice(0, 32)}`);
    expect(existsSync(bodyDir)).toBe(true);
    expect(payload2.bodyFile).toBeTruthy();
    expect((await api(t.app, "DELETE", `/v1/webhooks/${id}`, user.token)).status).toBe(200);
    expect(existsSync(bodyDir)).toBe(false);
    expect((await api(t.app, "GET", `/v1/webhooks/${id}`, user.token)).status).toBe(404);

    // Queued outbound job for the deleted webhook is skipped without any fetch.
    const deletedRun = await new Dispatcher({
      db: t.app.db,
      config: t.cfg,
      logger: t.app.logger,
      metrics: t.app.metrics,
      webhookOutbound: outboundDeps,
    }).dispatchJob(accepted2.json.outboundJobId);
    expect(deletedRun?.state).toBe("cancelled");
    expect((deletedRun?.result as any)?.reason).toBe("webhook_not_found");
    expect(receiver.requests.length).toBe(0);
  } finally {
    receiver.stop();
    await t.stop();
  }
});
