import { expect, test } from "bun:test";
import { join } from "node:path";
import { loadFixture } from "./helpers/fixtures";
import { api, allowPolicy, makeTestApp, registerUser } from "./helpers/app";
import {
  BrowserSnapshotProvider,
  DIALOG_AUTO_DISMISS_MS,
  MAX_BYTES,
  MAX_CHARS,
  MAX_DIFF,
  MAX_REFS,
  MAX_TEXT,
  clearAllSnapshotProviders,
  encodeWithin,
  parseSnapshot,
  renderSnapshot,
  snapshotProviderFor,
} from "../src/browser/snapshot";
import { runBrowserSessionJob } from "../src/browser/worker";
import { testProfileKeyFile } from "./helpers/profile";

const fixture = loadFixture<any>("browser_snapshot_contract");

test("browser_snapshot_contract fixture limits match server snapshot module", () => {
  expect(fixture.version).toBe(1);
  expect(fixture.limits.maxRefs).toBe(MAX_REFS);
  expect(fixture.limits.maxText).toBe(MAX_TEXT);
  expect(fixture.limits.maxDiff).toBe(MAX_DIFF);
  expect(fixture.limits.maxBytes).toBe(MAX_BYTES);
  expect(fixture.limits.maxChars).toBe(MAX_CHARS);
  expect(fixture.limits.dialogTimeoutMs).toBe(DIALOG_AUTO_DISMISS_MS);
});

test("browser snapshot vectors: refs/diff/full-fallback/invalid-mode match shared contract", () => {
  for (const c of fixture.snapshotCases) {
    const current = parseSnapshot(c.current);
    expect(current, c.name).not.toBeNull();
    const previous = c.previous ? parseSnapshot(c.previous) : null;
    const rendered = renderSnapshot(current!, previous, c.mode);
    const expected = c.expected;
    if (expected.errorCode) {
      expect(rendered.error?.code, c.name).toBe(expected.errorCode);
      continue;
    }
    if ("url" in expected) expect(rendered.url, c.name).toBe(expected.url);
    if ("title" in expected) expect(rendered.title, c.name).toBe(expected.title);
    if ("text" in expected) expect(rendered.text, c.name).toBe(expected.text);
    if ("refs" in expected) expect(rendered.refs, c.name).toEqual(expected.refs);
    if ("els" in expected) expect(rendered.els, c.name).toBe(expected.els);
    if (expected.hasDiff === false) expect(rendered.diff, c.name).toBeUndefined();
    if (expected.diff) expect(rendered.diff, c.name).toEqual(expected.diff);
    if (expected.hasEls === false) expect(rendered.els, c.name).toBeUndefined();
  }
});

test("browser snapshot vectors: stale ref rejection and dialog contract match shared vectors", async () => {
  for (const c of fixture.staleCases) {
    const provider = new BrowserSnapshotProvider();
    provider.recordSnapshot(parseSnapshot(c.snapshot)!);
    const res = provider.validateRef(c.attemptRef);
    if (c.expected.stale === null) {
      expect(res, c.name).toBeNull();
    } else {
      expect(res, c.name).toMatchObject({ ok: false, stale: true, ref: c.expected.ref });
      expect(res!.error.code, c.name).toBe(c.expected.errorCode);
      expect(res!.snapshot, c.name).toBeTruthy();
      provider.dispose();
    }
  }
  for (const c of fixture.dialogCases) {
    const provider = new BrowserSnapshotProvider({ dialogTimeoutMs: c.timeout ? 15 : DIALOG_AUTO_DISMISS_MS });
    if (c.pending) provider.queueDialog(c.pending.kind, c.pending.message, c.pending.defaultValue);
    if (c.replaceWith) provider.queueDialog(c.replaceWith.kind, c.replaceWith.message, c.replaceWith.defaultValue);
    if (c.timeout) await Bun.sleep(35);
    const res: any = provider.answerDialog(c.action, c.promptText);
    const expected = c.expected;
    if ("ok" in expected) expect(res.ok, c.name).toBe(expected.ok);
    if (expected.error) expect(res.error, c.name).toBe(expected.error);
    for (const key of ["answered", "kind", "action", "promptText", "result"]) {
      if (key in expected) expect(res[key], `${c.name}.${key}`).toEqual(expected[key]);
    }
    if ("pendingAfter" in expected) expect(provider.currentDialog, `${c.name}.pendingAfter`).toEqual(expected.pendingAfter);
    provider.dispose();
  }
});

test("snapshot limits clamp refs/text/encoded bytes and automatic dialog timeout never auto-accepts", () => {
  const manyRefs = Array.from({ length: MAX_REFS + 20 }, (_, i) => ({ ref: String(i + 1), role: "button", name: `B${i}` }));
  const parsed = parseSnapshot({ url: "https://example.test/", title: "T", text: "x".repeat(MAX_TEXT + 500), els: "", refs: manyRefs })!;
  expect(parsed.refs.length).toBe(MAX_REFS);
  expect(parsed.text.length).toBeLessThanOrEqual(MAX_TEXT);
  const big = renderSnapshot({ ...parsed, text: "y".repeat(MAX_TEXT) }, null, "full");
  const encoded = encodeWithin(big, 1_000);
  expect(encoded.length).toBeLessThanOrEqual(1_000);
  expect(JSON.parse(encoded)).toBeTruthy();

  const dismissed: string[] = [];
  const provider = new BrowserSnapshotProvider({
    dialogTimeoutMs: 10,
    onDialogFinish: (_pending, reason) => dismissed.push(reason),
  });
  provider.queueDialog("confirm", "Auto?");
  expect(provider.currentDialog?.kind).toBe("confirm");
  // Replacing a dialog dismisses the old one; only the newest remains answerable.
  provider.queueDialog("prompt", "Name?", "Sam");
  expect(dismissed).toContain("replaced");
  provider.clearDialogs("navigation");
  expect(provider.currentDialog).toBeNull();
  expect(dismissed).toContain("navigation");
  provider.dispose();
});

test("server browser session job wires snapshot/dialog actions, stale refs and nativeUrl/capturedAt provenance", async () => {
  clearAllSnapshotProviders();
  const t = makeTestApp({ BROWSER_PROFILE_KEY_FILE: testProfileKeyFile() });
  try {
    const owner = await registerUser(t.app, "browser-snapshot-job@example.test");
    await allowPolicy(t.app, owner.token);
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sessionId = created.json.session.id as string;
    const snapshot1 = {
      url: "https://example.test/cart",
      title: "Cart",
      els: "[1] link \"More\"\n[2] button \"Go\"\n[4] link \"A\"\n[5] link \"B\"",
      text: "Example Domain old",
      refs: [
        { ref: "1", role: "link", name: "More" },
        { ref: "2", role: "button", name: "Go" },
        { ref: "4", role: "link", name: "A" },
        { ref: "5", role: "link", name: "B" },
      ],
    };
    const snapshot2 = {
      url: "https://example.test/cart",
      title: "Cart",
      els: "[1] link \"More\"\n[3] button \"Save\"\n[4] link \"A\"\n[5] link \"B\"",
      text: "Example Domain new",
      refs: [
        { ref: "1", role: "link", name: "More" },
        { ref: "3", role: "button", name: "Save" },
        { ref: "4", role: "link", name: "A" },
        { ref: "5", role: "link", name: "B" },
      ],
    };
    let current = snapshot1;
    const calls: any[] = [];
    const fakeEngine = {
      async goto(url: string) { calls.push(["goto", url]); },
      async click() {},
      async type() {},
      async waitFor() {},
      async text() { return ""; },
      async screenshot() { return "AA=="; },
      async evaluate(script: string) {
        calls.push(["evaluate", script.slice(0, 40)]);
        if (script === "location.href") return "https://example.test/cart";
        return JSON.stringify(current);
      },
      async close() {},
    };
    const opts = {
      workspace: join(t.dir, "workspaces", "snap-job"),
      engineFactory: async () => fakeEngine as any,
      lookup: async () => [{ address: "93.184.216.34", family: 4 }],
    };
    const first = await runBrowserSessionJob(t.app.db, t.cfg, owner.userId, sessionId, [{ type: "snapshot", mode: "full" }] as any, opts);
    expect(first.state).toBe("done");
    const snapOut1 = JSON.parse(first.result!.lastText!);
    expect(snapOut1.url).toBe("https://example.test/cart");
    expect(snapOut1.title).toBe("Cart");
    expect(snapOut1.refs.length).toBe(4);
    expect(snapOut1.els).toContain("[2] button");
    expect(snapOut1.diff).toBeUndefined();
    expect(first.result!.nativeUrl).toBe("https://example.test/cart");
    expect(typeof first.result!.capturedAt).toBe("string");
    expect(typeof first.result!.nativeCapturedAt).toBe("number");

    current = snapshot2;
    const second = await runBrowserSessionJob(t.app.db, t.cfg, owner.userId, sessionId, [{ type: "snapshot", mode: "auto" }] as any, opts);
    const snapOut2 = JSON.parse(second.result!.lastText!);
    expect(snapOut2.diff).toEqual({
      unchanged: ["1", "4", "5"],
      added: [{ ref: "3", role: "button", name: "Save" }],
      changed: [],
      removed: ['2 button "Go"'],
      wordChanges: 2,
    });
    expect(snapOut2.els).toBeUndefined();

    // Server-side stale ref check against the last snapshot state for this session.
    const provider = snapshotProviderFor(sessionId);
    expect(provider.validateRef("3")).toBeNull();
    expect(provider.validateRef("9")?.error.code).toBe("stale_ref");

    // Dialog action with no pending dialog returns structured no_dialog instead of pretending success.
    const dialog = await runBrowserSessionJob(t.app.db, t.cfg, owner.userId, sessionId, [{ type: "dialog", action: "accept" }] as any, opts);
    expect(dialog.state).toBe("done");
    expect(JSON.parse(dialog.result!.lastText!)).toEqual(expect.objectContaining({ ok: false, error: "no_dialog" }));

    // Invalid snapshot mode is rejected by action validation before the engine is touched.
    calls.length = 0;
    const badMode = await runBrowserSessionJob(t.app.db, t.cfg, owner.userId, sessionId, [{ type: "snapshot", mode: "bogus" }] as any, opts);
    expect(badMode.state).toBe("failed");
    expect(String(badMode.error)).toContain("snapshot mode");
    expect(calls.some((c) => c[0] === "goto")).toBe(false);
    clearAllSnapshotProviders();
  } finally {
    await t.stop();
  }
});
