import type { Database } from "bun:sqlite";
import { existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import type { Config } from "../shared/config";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { sha256Hex } from "../shared/ids";
import { resolveConfined } from "../security/paths";
import { assertSafeHttpUrl, SsrfError, type SsrfOptions } from "../security/ssrf";
import { pinnedFetch } from "../net/pinnedFetch";
import { normalizeSnapshotText } from "./diff";
import { evaluateSemanticRelevance, type SemanticOptions } from "./semantic";
import { embedViaHost, type HostEmbeddingClient } from "../jobs/hostEmbeddings";
import { insertEvidence, type WatchCitation } from "./evidence";
import { mapTopic, type WatchTopicView, type WatchSource } from "./topics";
import { SNAPSHOT_JS } from "../browser/snapshot";

export type SentinelHostClient = HostEmbeddingClient;

export interface CollectOptions {
  now?: Date;
  metrics?: Metrics;
  fetchImpl?: typeof fetch;
  lookup?: SsrfOptions["lookup"];
  allowLoopback?: boolean;
  timeoutMs?: number;
  maxBytes?: number;
  costPerSource?: number;
  embed?: (text: string) => Promise<number[]> | number[];
  /** Internal host client used for read-only browser snapshot collection. */
  hostClient?: SentinelHostClient;
}

function isBrowserSource(source: WatchSource): boolean {
  return source.browser === true || source.kind === "browser";
}

async function collectBrowserSnapshot(
  source: WatchSource,
  topicId: string,
  now: Date,
  hostClient?: SentinelHostClient,
): Promise<{ text: string; finalUrl: string }> {
  if (!hostClient) throw new Error("host_unavailable");
  const jobId = `sentinel_${sha256Hex(`${topicId}:${source.url}`).slice(0, 16)}_${now.getTime()}`;
  const job = await hostClient.runJob({
    id: jobId,
    kind: "browser",
    payload: {
      actions: [
        { type: "goto", url: source.url },
        { type: "script", script: SNAPSHOT_JS },
      ],
    },
  });
  if (job.state !== "done") throw new Error(`browser_job_${String(job.state || "failed").slice(0, 32)}`);
  const result = job.result as any;
  const rawText =
    typeof result?.lastText === "string"
      ? result.lastText
      : Array.isArray(result?.texts) && result.texts.length > 0
        ? String(result.texts[result.texts.length - 1] ?? "")
        : "";
  let page: any = null;
  try {
    page = rawText ? JSON.parse(rawText) : null;
  } catch {
    page = null;
  }
  const bodyText =
    page && typeof page === "object"
      ? String(page.text ?? page.els ?? "")
      : rawText;
  if (!bodyText || !bodyText.trim()) throw new Error("empty_snapshot");
  const finalUrl =
    page && typeof page === "object" && typeof page.url === "string" && page.url
      ? page.url
      : typeof result?.nativeUrl === "string" && result.nativeUrl
        ? result.nativeUrl
        : source.url;
  return { text: bodyText, finalUrl };
}

export interface CollectSourceResult {
  url: string;
  ok: boolean;
  skipped?: string;
  error?: string;
  contentSha256?: string;
  changed?: boolean;
  evidenceId?: string | null;
  duplicate?: boolean;
  relevant?: boolean;
  relevance?: number;
}

export interface CollectTopicResult {
  topicId: string;
  sources: CollectSourceResult[];
  newEvidence: number;
  evidenceIds: string[];
  costCents: number;
  status: "ok" | "partial" | "error" | "budget_exhausted";
}

export function stripHtml(input: string): string {
  return String(input ?? "")
    .replace(/<script[\s\S]*?<\/script>/gi, " ")
    .replace(/<style[\s\S]*?<\/style>/gi, " ")
    .replace(/<[^>]+>/g, " ")
    .replace(/&nbsp;/gi, " ")
    .replace(/&amp;/gi, "&")
    .replace(/&lt;/gi, "<")
    .replace(/&gt;/gi, ">")
    .replace(/&quot;/gi, '"')
    .replace(/&#39;/gi, "'");
}

export function normalizeCollectedContent(raw: string, contentType?: string | null): string {
  const text = String(raw ?? "");
  if (/rss|xml/i.test(contentType ?? "") || /^\s*<\?xml|<rss|<feed/i.test(text)) {
    const items = extractRssItems(text);
    if (items.length > 0) return normalizeSnapshotText(items.join("\n"));
  }
  return normalizeSnapshotText(stripHtml(text));
}

export function extractRssItems(xml: string): string[] {
  const items: string[] = [];
  const blocks = xml.match(/<(item|entry)[\s\S]*?<\/\1>/gi) ?? [];
  for (const block of blocks.slice(0, 200)) {
    const title = /<title[^>]*>([\s\S]*?)<\/title>/i.exec(block)?.[1] ?? "";
    const link = /<link[^>]*>([\s\S]*?)<\/link>/i.exec(block)?.[1] ?? /<link[^>]*href=["']([^"']+)["']/i.exec(block)?.[1] ?? "";
    const desc = /<(description|summary)[^>]*>([\s\S]*?)<\/\1>/i.exec(block)?.[2] ?? "";
    const line = [stripHtml(title), stripHtml(link), stripHtml(desc)].map((s) => s.replace(/\s+/g, " ").trim()).filter(Boolean).join(" | ");
    if (line) items.push(line);
  }
  return items;
}

export function parseRobotsDisallow(text: string): string[] {
  const disallow: string[] = [];
  let applies = false;
  for (const rawLine of String(text ?? "").split(/\r?\n/)) {
    const line = rawLine.replace(/#.*$/, "").trim();
    if (!line) continue;
    const [keyRaw, ...rest] = line.split(":");
    const key = keyRaw.trim().toLowerCase();
    const value = rest.join(":").trim();
    if (key === "user-agent") {
      applies = value === "*";
    } else if (key === "disallow" && applies && value) {
      disallow.push(value);
    }
  }
  return disallow;
}

async function fetchSafeText(
  url: string,
  opts: { fetchImpl?: typeof fetch; lookup?: SsrfOptions["lookup"]; allowLoopback?: boolean; timeoutMs?: number; maxBytes?: number },
): Promise<{ text: string; status: number; contentType: string | null; finalUrl: string }> {
  const maxBytes = opts.maxBytes ?? 2 * 1024 * 1024;
  if (!opts.fetchImpl) {
    // Production default pins DNS and revalidates every redirect hop; no global fetch TOCTOU.
    const res = await pinnedFetch(
      url,
      { method: "GET", headers: { "user-agent": "agent-personal-sentinel/1.0 (read-only)" } },
      {
        lookup: opts.lookup,
        allowLoopback: opts.allowLoopback,
        timeoutMs: Math.max(1, opts.timeoutMs ?? 15_000),
        maxBytes,
      },
    );
    const text = await res.text();
    if (Buffer.byteLength(text, "utf8") > maxBytes) throw new Error("response_too_large");
    return { text, status: res.status, contentType: res.headers.get("content-type"), finalUrl: res.url || url };
  }
  const fetchFn = opts.fetchImpl;
  let current = await assertSafeHttpUrl(url, { lookup: opts.lookup, allowLoopback: opts.allowLoopback });
  for (let hop = 0; hop <= 5; hop++) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), Math.max(1, opts.timeoutMs ?? 15_000));
    let res: Response;
    try {
      res = await fetchFn(current.toString(), {
        method: "GET",
        redirect: "manual",
        headers: { "user-agent": "agent-personal-sentinel/1.0 (read-only)" },
        signal: controller.signal,
      });
    } finally {
      clearTimeout(timer);
    }
    if (res.status >= 300 && res.status < 400 && res.headers.get("location")) {
      try {
        await res.body?.cancel();
      } catch {
        // ignore
      }
      const next = new URL(res.headers.get("location")!, current);
      current = await assertSafeHttpUrl(next, { lookup: opts.lookup, allowLoopback: opts.allowLoopback });
      continue;
    }
    const declared = Number(res.headers.get("content-length") ?? "");
    if (Number.isFinite(declared) && declared > maxBytes) throw new Error("response_too_large");
    const text = await res.text();
    if (Buffer.byteLength(text, "utf8") > maxBytes) throw new Error("response_too_large");
    return { text, status: res.status, contentType: res.headers.get("content-type"), finalUrl: current.toString() };
  }
  throw new Error("too_many_redirects");
}

async function robotsAllows(
  url: string,
  opts: { fetchImpl?: typeof fetch; lookup?: SsrfOptions["lookup"]; allowLoopback?: boolean; timeoutMs?: number },
): Promise<{ allowed: boolean; disallow: string[] }> {
  const target = new URL(url);
  const robotsUrl = `${target.origin}/robots.txt`;
  try {
    const res = await fetchSafeText(robotsUrl, { ...opts, maxBytes: 128 * 1024, timeoutMs: Math.min(opts.timeoutMs ?? 5000, 5000) });
    if (res.status >= 400) return { allowed: true, disallow: [] };
    const disallow = parseRobotsDisallow(res.text);
    const path = `${target.pathname}${target.search}`;
    for (const rule of disallow) {
      if (rule === "/" || path.startsWith(rule)) return { allowed: false, disallow };
    }
    return { allowed: true, disallow };
  } catch (err) {
    if (err instanceof SsrfError) throw err;
    // Missing/unreachable robots.txt does not block normal public pages.
    return { allowed: true, disallow: [] };
  }
}

function snapshotPathFor(config: Config, topicId: string, sourceUrl: string, contentSha256: string): { rel: string; abs: string; dir: string } {
  const safeTopic = /^[A-Za-z0-9_-]{1,128}$/.test(topicId) ? topicId : sha256Hex(topicId).slice(0, 32);
  const root = join(config.dataDir, "watch", safeTopic);
  const dir = resolveConfined(join(config.dataDir, "watch"), safeTopic);
  const file = `${sha256Hex(sourceUrl).slice(0, 12)}-${contentSha256}.txt`;
  const abs = resolveConfined(join(root, "snapshots"), file);
  return { rel: join("watch", safeTopic, "snapshots", file).split("\\").join("/"), abs, dir };
}

export function validateCitationFields(citations: unknown): { ok: boolean; citations: WatchCitation[]; reason?: string } {
  if (!Array.isArray(citations) || citations.length === 0) return { ok: false, citations: [], reason: "citations_required" };
  const normalized: WatchCitation[] = [];
  for (const item of citations) {
    if (!item || typeof item !== "object") return { ok: false, citations: [], reason: "invalid_citation" };
    const c = item as any;
    const source = typeof c.source === "string" ? c.source.trim() : "";
    const urlRaw = typeof c.url === "string" ? c.url.trim() : "";
    const url = urlRaw || (/^https?:\/\//i.test(source) ? source : "");
    const time = typeof c.time === "string" ? c.time.trim() : "";
    const sha256 = typeof c.sha256 === "string" ? c.sha256.trim() : "";
    const digest = typeof c.digest === "string" ? c.digest.trim() : "";
    if (!source || !url || !time || !sha256 || !digest) {
      const missing: string[] = [];
      if (!source) missing.push("source");
      if (!url) missing.push("url");
      if (!time) missing.push("time");
      if (!sha256) missing.push("sha256");
      if (!digest) missing.push("digest");
      return { ok: false, citations: [], reason: `citation_missing:${missing.join(",")}` };
    }
    normalized.push({ source, url, time, sha256, digest });
  }
  return { ok: true, citations: normalized };
}

export function readSnapshotText(config: Config, snapshotRel: string | null | undefined): string | null {
  if (!snapshotRel) return null;
  try {
    const abs = resolveConfined(config.dataDir, snapshotRel);
    if (!existsSync(abs)) return null;
    return readFileSync(abs, "utf8");
  } catch {
    return null;
  }
}

export async function collectTopic(
  db: Database,
  config: Config,
  userId: string,
  topicId: string,
  opts: CollectOptions = {},
): Promise<CollectTopicResult> {
  const now = opts.now ?? new Date();
  const row = db.query("SELECT * FROM watch_topics WHERE id = ? AND user_id = ?").get(topicId, userId) as any;
  if (!row) throw new Error("watch_topic_not_found");
  const topic = mapTopic(row);
  const results: CollectSourceResult[] = [];
  const evidenceIds: string[] = [];
  let newEvidence = 0;
  let costCents = Number(topic.costCents ?? 0);
  const state: Record<string, any> = { ...(topic.state ?? {}) };
  const lastBySource: Record<string, { sha256: string; snapshotPath: string | null }> = { ...(state.lastBySource ?? {}) };
  const costPerSource = Number.isFinite(opts.costPerSource) ? Number(opts.costPerSource) : 1;
  let budgetExhausted = false;
  // Production relevance embeddings always go through agent-host (never localEmbed in agent-server).
  const semanticEmbedOpts: SemanticOptions = opts.embed
    ? { embed: opts.embed }
    : {
        embedBatch: async (texts: string[]) => {
          const { vectors } = await embedViaHost(opts.hostClient, texts, {
            userId,
            jobId: "sentinel_embed",
          });
          return vectors;
        },
      };

  for (const source of topic.sources) {
    if (topic.budgetCents > 0 && costCents >= topic.budgetCents) {
      budgetExhausted = true;
      results.push({ url: source.url, ok: false, skipped: "budget_exhausted" });
      continue;
    }
    try {
      let fetched: { text: string; status: number; contentType: string | null; finalUrl: string };
      if (isBrowserSource(source)) {
        const snapshot = await collectBrowserSnapshot(source, topicId, now, opts.hostClient);
        fetched = { text: snapshot.text, status: 200, contentType: "text/plain", finalUrl: snapshot.finalUrl };
      } else {
        const safe = await assertSafeHttpUrl(source.url, { lookup: opts.lookup, allowLoopback: opts.allowLoopback });
        const robots = await robotsAllows(safe.toString(), {
          fetchImpl: opts.fetchImpl,
          lookup: opts.lookup,
          allowLoopback: opts.allowLoopback,
          timeoutMs: opts.timeoutMs,
        });
        if (!robots.allowed) {
          results.push({ url: source.url, ok: false, skipped: "robots_disallowed" });
          continue;
        }
        fetched = await fetchSafeText(safe.toString(), {
          fetchImpl: opts.fetchImpl,
          lookup: opts.lookup,
          allowLoopback: opts.allowLoopback,
          timeoutMs: opts.timeoutMs,
          maxBytes: opts.maxBytes,
        });
        if (fetched.status >= 400) {
          results.push({ url: source.url, ok: false, error: `http_${fetched.status}` });
          continue;
        }
      }
      const content = normalizeCollectedContent(fetched.text, fetched.contentType);
      const contentSha256 = sha256Hex(content || fetched.text);
      const previous = lastBySource[source.url];
      const prevText = readSnapshotText(config, previous?.snapshotPath) ?? null;
      const changed = !previous || previous.sha256 !== contentSha256 || (prevText !== null && prevText !== content);
      const semantic = await evaluateSemanticRelevance(
        prevText,
        content || fetched.text,
        topic.objective,
        topic.filters ?? {},
        semanticEmbedOpts,
      );
      const { rel, abs, dir } = snapshotPathFor(config, topicId, source.url, contentSha256);
      mkdirSync(dir + "/snapshots", { recursive: true });
      writeFileSync(abs, content || fetched.text, { encoding: "utf8", mode: 0o600 });
      const capturedAt = now.toISOString();
      const digest = semantic.diff.digest;
      const citation: WatchCitation = {
        source: fetched.finalUrl,
        url: fetched.finalUrl,
        time: capturedAt,
        sha256: contentSha256,
        digest,
      };
      const inserted = insertEvidence(db, userId, {
        topicId,
        sourceUrl: fetched.finalUrl,
        contentSha256,
        changed: semantic.diff.changed,
        relevant: semantic.relevant,
        relevance: semantic.score,
        threshold: semantic.threshold,
        snapshotPath: rel,
        snapshotDigest: digest,
        citations: [citation],
        summary: `changed=${semantic.diff.changed} relevant=${semantic.relevant} score=${semantic.score}`,
        capturedAt,
        now,
        metrics: opts.metrics,
      });
      if (!inserted.duplicate) {
        newEvidence += 1;
        evidenceIds.push(inserted.evidence.id);
      }
      lastBySource[source.url] = { sha256: contentSha256, snapshotPath: rel };
      costCents += costPerSource;
      results.push({
        url: source.url,
        ok: true,
        contentSha256,
        changed: semantic.diff.changed,
        evidenceId: inserted.evidence.id,
        duplicate: inserted.duplicate,
        relevant: semantic.relevant,
        relevance: semantic.score,
      });
    } catch (err) {
      const code = err instanceof SsrfError ? err.code : err instanceof Error ? err.message : "collect_failed";
      results.push({ url: source.url, ok: false, error: code.slice(0, 120) });
    }
  }

  state.lastBySource = lastBySource;
  state.lastCollectedAt = now.toISOString();
  const allOk = results.every((r) => r.ok);
  const someOk = results.some((r) => r.ok);
  const status = budgetExhausted && !someOk ? "budget_exhausted" : allOk ? "ok" : someOk ? "partial" : "error";
  db.query("UPDATE watch_topics SET cost_cents = ?, state_json = ?, updated_at = ? WHERE id = ? AND user_id = ?").run(
    costCents,
    JSON.stringify(state),
    now.toISOString(),
    topicId,
    userId,
  );
  Audit.record(
    db,
    {
      userId,
      event: "watch_topic.collected",
      target: topicId,
      meta: { sources: results.length, newEvidence, costCents, status },
    },
    now,
  );
  opts.metrics?.inc("watch_topic_collect_total", { status });
  opts.metrics?.setGauge("watch_topic_cost_cents", costCents, { topicId });
  return { topicId, sources: results, newEvidence, evidenceIds, costCents, status };
}

export function removeWatchFiles(config: Config, topicId: string): { removed: boolean; files: number } {
  const safeTopic = /^[A-Za-z0-9_-]{1,128}$/.test(topicId) ? topicId : sha256Hex(topicId).slice(0, 32);
  try {
    const dir = resolveConfined(join(config.dataDir, "watch"), safeTopic);
    if (!existsSync(dir)) return { removed: false, files: 0 };
    let files = 0;
    const { readdirSync } = require("node:fs");
    const walk = (d: string) => {
      for (const e of readdirSync(d, { withFileTypes: true })) {
        if (e.isDirectory()) walk(join(d, e.name));
        else files += 1;
      }
    };
    walk(dir);
    rmSync(dir, { recursive: true, force: true });
    return { removed: true, files };
  } catch {
    return { removed: false, files: 0 };
  }
}
