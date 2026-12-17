import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { loadFixture } from "./helpers/fixtures";
import { loadConfig } from "../src/shared/config";
import { createServer } from "../src/server/main";

function makeApp() {
  const dir = mkdtempSync(join(tmpdir(), "contracts-"));
  const cfg = loadConfig({
    DATA_DIR: dir,
    HOST_INTERNAL_SECRET: "host-internal-secret-0123456789abcdef",
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
  });
  return createServer(cfg, { port: 0 });
}

async function call(app: any, method: string, path: string, token?: string, body?: any) {
  const headers: Record<string, string> = {};
  if (token) headers.authorization = `Bearer ${token}`;
  if (body !== undefined) headers["content-type"] = "application/json";
  const res = await fetch(`${app.url}${path}`, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  return { res, body: await res.json() as any };
}

test("sync_pull_handoff fixture roundtrips through push and pull with HandoffClient-compatible shape", async () => {
  const fixture = loadFixture<any>("sync_pull_handoff");
  const expectedRow = fixture.response.changes[0];
  const app = makeApp();
  try {
    const reg = await call(app, "POST", "/v1/auth/register", undefined, {
      email: "handoff@example.com",
      password: "correct-horse-1",
      deviceName: "phone",
    });
    expect(reg.res.status).toBe(201);
    const token = reg.body.token;

    const pushed = await call(app, "POST", "/v1/sync/push", token, {
      device: "phone",
      changes: [
        {
          entity: expectedRow.entity,
          id: expectedRow.id,
          deleted: expectedRow.deleted,
          stamp: expectedRow.stamp,
          payload: expectedRow.payload,
        },
      ],
    });
    expect(pushed.res.status).toBe(200);
    expect(pushed.body.changes[0].seq).toBe(expectedRow.seq);

    const q = fixture.query;
    const pulled = await call(app, "GET", `/v1/sync/pull?since=${q.since}&entity=${q.entity}&wait=0`, token);
    expect(pulled.res.status).toBe(200);
    expect(Object.keys(pulled.body).sort()).toEqual(Object.keys(fixture.response).sort());
    expect(pulled.body.cursor).toBe(fixture.response.cursor);
    expect(pulled.body.changes.length).toBe(1);
    const row = pulled.body.changes[0];
    expect(Object.keys(row).sort()).toEqual(Object.keys(expectedRow).sort());
    expect(row.seq).toBe(expectedRow.seq);
    expect(row.id).toBe(expectedRow.id);
    expect(row.entity).toBe("handoff");
    expect(row.deleted).toBe(false);
    expect(row.stamp).toBe(expectedRow.stamp);
    expect(typeof row.payload).toBe("object");
    expect(row.payload).toEqual(expectedRow.payload);

    // Mimic HandoffClient.pull parsing from handoff/Handoff.kt: payload must be an object,
    // id falls back to payload.jobId, deleted rows are skipped, coordinates come from payload.
    const p = row.payload;
    expect(p.jobId).toBe("job-1");
    expect(p.ref).toBe("ref-1");
    expect(p.title).toBe("Morning brief");
    expect(p.state).toBe("done");
    expect(p.result).toBe("All clear");
    expect(p.host).toBe("phone");
    expect(p.endedAt).toBe("2026-12-16T10:00:00Z");
    for (const k of ["jobId", "ref", "title", "state", "result", "host", "endedAt"]) {
      expect(typeof p[k]).toBe("string");
    }
    expect(row.id || p.jobId).toBe("chg-1");
  } finally {
    await app.stop();
  }
});
