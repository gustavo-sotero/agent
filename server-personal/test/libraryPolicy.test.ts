import { expect, test } from "bun:test";
import { api, allowPolicy, makeTestApp, registerUser } from "./helpers/app";
import { createLibraryItem } from "../src/library/items";
import { createLibraryShare } from "../src/library/share";
import { sha256Hex } from "../src/shared/ids";

function count(t: any, table: string, where = "", ...params: any[]): number {
  const sql = `SELECT COUNT(*) AS n FROM ${table}${where ? ` WHERE ${where}` : ""}`;
  return Number((t.app.db.query(sql).get(...params) as any).n);
}

test("library mutations default to policy ask with no side effects (no-policy, _gatePassed payload, heavy multipart)", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "lib-policy-ask@example.test");
    // Seed an item and share internally so delete/share/revoke/purge hit the gate, not 404.
    const seeded = await createLibraryItem(
      t.app.db,
      t.cfg,
      owner.userId,
      {
        title: "Seeded",
        origin: "email",
        data: Buffer.from("seeded library content alpha"),
      },
      { process: false },
    );
    const seededShare = createLibraryShare(t.app.db, t.cfg, owner.userId, seeded.item.id, { ttlSeconds: 3600 });
    const seededShareHash = sha256Hex(seededShare.token);

    const jsonCreate = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "Blocked",
      content: "blocked content canary",
    });
    expect(jsonCreate.status).toBe(202);
    expect(jsonCreate.json.approvalRequired).toBe(true);
    expect(jsonCreate.json.gate.decision).toBe("ask");
    expect(count(t, "library_items")).toBe(1);

    // Caller-supplied internal flags can never bypass the gate or enter a job payload.
    const spoofed = await api(t.app, "POST", "/v1/library/items?async=1", owner.token, {
      title: "Spoofed",
      content: "spoofed content",
      _gatePassed: true,
    });
    expect(spoofed.status).toBe(202);
    expect(spoofed.json.approvalRequired).toBe(true);
    expect(spoofed.json.jobId).toBeUndefined();
    expect(count(t, "library_items")).toBe(1);
    expect(count(t, "jobs")).toBe(0);

    const filesBefore = count(t, "files");
    const form = new FormData();
    form.set("file", new Blob(["x".repeat(1024 * 1024 + 32)], { type: "text/plain" }), "big.txt");
    form.set("title", "Big");
    form.set("origin", "upload");
    const multipart = await api(t.app, "POST", "/v1/library/items", owner.token, form);
    expect(multipart.status).toBe(202);
    expect(multipart.json.approvalRequired).toBe(true);
    expect(count(t, "library_items")).toBe(1);
    expect(count(t, "files")).toBe(filesBefore);
    expect(count(t, "jobs")).toBe(0);

    const del = await api(t.app, "DELETE", `/v1/library/items/${seeded.item.id}`, owner.token);
    expect(del.status).toBe(202);
    expect(del.json.approvalRequired).toBe(true);
    const share = await api(t.app, "POST", `/v1/library/items/${seeded.item.id}/share`, owner.token, { ttlSeconds: 3600 });
    expect(share.status).toBe(202);
    expect(share.json.approvalRequired).toBe(true);
    const revoke = await api(t.app, "DELETE", `/v1/library/shares/${seededShareHash}`, owner.token);
    expect(revoke.status).toBe(202);
    expect(revoke.json.approvalRequired).toBe(true);
    const purge = await api(t.app, "POST", "/v1/library/purge-by-origin", owner.token, { origin: "email" });
    expect(purge.status).toBe(202);
    expect(purge.json.approvalRequired).toBe(true);
    const retryDeletes = await api(t.app, "POST", "/v1/library/retry-deletes", owner.token, {});
    expect(retryDeletes.status).toBe(202);
    expect(retryDeletes.json.approvalRequired).toBe(true);

    // Nothing mutated: item/share still present and share still resolves publicly.
    expect(count(t, "library_items")).toBe(1);
    expect(count(t, "library_shares")).toBe(1);
    expect((await api(t.app, "GET", `/v1/library/items/${seeded.item.id}`, owner.token)).status).toBe(200);
    expect((await api(t.app, "GET", `/v1/library/content/${seededShare.token}`)).status).toBe(200);
  } finally {
    await t.stop();
  }
});

test("explicit library allow rules proceed for create/retry/share/revoke/delete/purge and trusted async index job", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "lib-policy-allow@example.test");
    const put = await api(t.app, "PUT", "/v1/policies", owner.token, {
      version: 1,
      rules: [
        { id: "allow-create", tool: "library", action: "create", decision: "allow" },
        { id: "allow-retry", tool: "library", action: "retry", decision: "allow" },
        { id: "allow-share", tool: "library", action: "share", decision: "allow" },
        { id: "allow-revoke", tool: "library", action: "revoke", decision: "allow" },
        { id: "allow-delete", tool: "library", action: "delete", decision: "allow" },
        { id: "allow-purge", tool: "library", action: "purge", decision: "allow" },
        { id: "allow-retry-deletes", tool: "library", action: "retry_deletes", decision: "allow" },
      ],
    });
    expect(put.status).toBe(200);

    const created = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "Allowed",
      origin: "email",
      content: "allowed library content alpha",
    });
    expect(created.status).toBe(201);
    const itemId = created.json.item.id;
    const retry = await api(t.app, "POST", `/v1/library/items/${itemId}/retry`, owner.token, {});
    expect(retry.status).toBe(200);
    expect(retry.json.ok).toBe(true);
    const share = await api(t.app, "POST", `/v1/library/items/${itemId}/share`, owner.token, { ttlSeconds: 3600 });
    expect(share.status).toBe(201);
    const tokenHash = sha256Hex(share.json.token);
    const revoke = await api(t.app, "DELETE", `/v1/library/shares/${tokenHash}`, owner.token);
    expect(revoke.status).toBe(200);
    expect((await api(t.app, "GET", `/v1/library/content/${share.json.token}`)).status).toBe(410);
    const purge = await api(t.app, "POST", "/v1/library/purge-by-origin", owner.token, { origin: "email" });
    expect(purge.status).toBe(200);
    expect(purge.json.purged).toBe(1);

    const second = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "Delete me",
      origin: "upload",
      content: "delete allowed content",
    });
    expect(second.status).toBe(201);
    const del = await api(t.app, "DELETE", `/v1/library/items/${second.json.item.id}`, owner.token);
    expect(del.status).toBe(200);
    expect(del.json.deleted).toBe(true);
    const retryDel = await api(t.app, "POST", "/v1/library/retry-deletes", owner.token, {});
    expect(retryDel.status).toBe(200);
    expect(retryDel.json.ok).toBe(true);

    const asyncItem = await api(t.app, "POST", "/v1/library/items?async=1", owner.token, {
      title: "Async allowed",
      content: "async allowed content beta",
    });
    expect(asyncItem.status).toBe(202);
    expect(asyncItem.json.queued).toBe(true);
    const jobRow = t.app.db.query("SELECT * FROM jobs WHERE id = ?").get(asyncItem.json.jobId) as any;
    expect(jobRow).toBeTruthy();
    expect(jobRow.kind).toBe("index");
    const payload = JSON.parse(jobRow.payload);
    expect(payload.libraryItemId).toBe(asyncItem.json.item.id);
    // Only the server-created index job after the gate carries the trusted flag.
    expect(payload._gatePassed).toBe(true);
  } finally {
    await t.stop();
  }
});

test("library deny rules block delete/purge/share/revoke without side effects", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "lib-policy-deny@example.test");
    await allowPolicy(t.app, owner.token);
    const emailItem = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "Email doc",
      origin: "email",
      content: "email doc content",
    });
    const uploadItem = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "Upload doc",
      origin: "upload",
      content: "upload doc content",
    });
    expect(emailItem.status).toBe(201);
    expect(uploadItem.status).toBe(201);
    const share = await api(t.app, "POST", `/v1/library/items/${uploadItem.json.item.id}/share`, owner.token, { ttlSeconds: 3600 });
    expect(share.status).toBe(201);
    const tokenHash = sha256Hex(share.json.token);

    const put = await api(t.app, "PUT", "/v1/policies", owner.token, {
      version: 2,
      rules: [
        { id: "deny-delete", tool: "library", action: "delete", decision: "deny" },
        { id: "deny-share", tool: "library", action: "share", decision: "deny" },
        { id: "deny-revoke", tool: "library", action: "revoke", decision: "deny" },
        { id: "deny-purge", tool: "library", action: "purge", decision: "deny" },
        { id: "allow-rest", tool: "library", decision: "allow" },
      ],
    });
    expect(put.status).toBe(200);

    const del = await api(t.app, "DELETE", `/v1/library/items/${emailItem.json.item.id}`, owner.token);
    expect(del.status).toBe(403);
    expect(del.json.error.code).toBe("policy_denied");
    expect(count(t, "library_items")).toBe(2);

    const shareBlocked = await api(t.app, "POST", `/v1/library/items/${uploadItem.json.item.id}/share`, owner.token, { ttlSeconds: 3600 });
    expect(shareBlocked.status).toBe(403);
    expect(shareBlocked.json.error.code).toBe("policy_denied");
    expect(count(t, "library_shares")).toBe(1);

    const revokeBlocked = await api(t.app, "DELETE", `/v1/library/shares/${tokenHash}`, owner.token);
    expect(revokeBlocked.status).toBe(403);
    expect(revokeBlocked.json.error.code).toBe("policy_denied");
    expect((await api(t.app, "GET", `/v1/library/content/${share.json.token}`)).status).toBe(200);

    const purgeBlocked = await api(t.app, "POST", "/v1/library/purge-by-origin", owner.token, { origin: "email" });
    expect(purgeBlocked.status).toBe(403);
    expect(purgeBlocked.json.error.code).toBe("policy_denied");
    expect(count(t, "library_items")).toBe(2);
    expect((await api(t.app, "GET", `/v1/library/items/${emailItem.json.item.id}`, owner.token)).status).toBe(200);
  } finally {
    await t.stop();
  }
});

test("library kill-switch pause blocks create/delete/purge before policy or approval records are created", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "lib-policy-pause@example.test");
    await allowPolicy(t.app, owner.token);
    const existing = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "Existing",
      origin: "email",
      content: "existing content",
    });
    expect(existing.status).toBe(201);
    const paused = await api(t.app, "POST", "/v1/control/pause", owner.token, { scope: "global", reason: "library freeze" });
    expect(paused.status).toBe(200);
    const approvalsBefore = count(t, "approvals");
    const jobsBefore = count(t, "jobs");

    const create = await api(t.app, "POST", "/v1/library/items?async=1", owner.token, {
      title: "Paused",
      content: "should not be stored",
    });
    expect(create.status).toBe(403);
    expect(String(create.json.error.message)).toContain("killswitch_paused");
    const del = await api(t.app, "DELETE", `/v1/library/items/${existing.json.item.id}`, owner.token);
    expect(del.status).toBe(403);
    expect(String(del.json.error.message)).toContain("killswitch_paused");
    const purge = await api(t.app, "POST", "/v1/library/purge-by-origin", owner.token, { origin: "email" });
    expect(purge.status).toBe(403);
    expect(String(purge.json.error.message)).toContain("killswitch_paused");

    expect(count(t, "library_items")).toBe(1);
    expect(count(t, "approvals")).toBe(approvalsBefore);
    expect(count(t, "jobs")).toBe(jobsBefore);

    await api(t.app, "POST", "/v1/control/resume", owner.token, { scope: "global" });
    const resumed = await api(t.app, "DELETE", `/v1/library/items/${existing.json.item.id}`, owner.token);
    expect(resumed.status).toBe(200);
    expect(count(t, "library_items")).toBe(0);
  } finally {
    await t.stop();
  }
});
