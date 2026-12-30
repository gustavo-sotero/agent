/**
 * Shared browser snapshot/diff/refs/stale/dialog provider used by server browser session jobs
 * and sentinel browser collection. Mirrors the Android BrowserSnapshot/BrowserDialog contract
 * and is driven by `contracts/fixtures/browser_snapshot_contract.json`.
 */

export const MAX_REFS = 200;
export const MAX_TEXT = 20_000;
export const MAX_NODES = 10_000;
export const MAX_BYTES = 128 * 1024;
export const MAX_DIFF = 600;
export const FALLBACK_RATIO = 0.6;
export const MAX_CHARS = 14_000;
export const DIALOG_AUTO_DISMISS_MS = 30_000;
export const DIALOG_MESSAGE_MAX = 2_000;
export const DIALOG_DEFAULT_MAX = 1_000;
export const DIALOG_PROMPT_MAX = 4_000;
export const SNAPSHOT_MODES = new Set(["auto", "diff", "full"]);
export const DIALOG_ACTIONS = new Set(["accept", "dismiss"]);

export interface BrowserPageRef {
  ref: string;
  role: string;
  name: string;
  tag?: string;
  text?: string;
}

export interface BrowserPageSnapshot {
  url: string;
  title: string;
  els: string;
  text: string;
  refs: BrowserPageRef[];
}

export interface BrowserSnapshotDiff {
  added: BrowserPageRef[];
  changed: string[];
  removed: string[];
  unchanged: string[];
  wordChanges: number;
  fullFallback: boolean;
}

export interface PendingDialog {
  kind: string;
  message: string;
  defaultValue: string;
}

export interface BrowserSnapshotRender {
  url?: string;
  title?: string;
  text?: string;
  refs?: BrowserPageRef[];
  els?: string;
  diff?: {
    unchanged: string[];
    added: BrowserPageRef[];
    changed: string[];
    removed: string[];
    wordChanges: number;
  };
  staleRefs?: BrowserPageRef[];
  dialog?: PendingDialog;
  consent?: string;
  truncated?: boolean;
  refsTruncated?: boolean;
  error?: { code: string; message: string; ref?: string };
  [key: string]: unknown;
}

export const SNAPSHOT_JS = `(()=>{
  const vis=e=>{const r=e.getBoundingClientRect();const s=getComputedStyle(e);return r.width>1&&r.height>1&&s.visibility!=='hidden'&&s.display!=='none'&&s.opacity!=='0'};
  const sel='a[href],button,input:not([type=hidden]),textarea,select,[role=button],[role=link],[role=tab],[role=menuitem],[role=option],[role=checkbox],[role=radio],[role=switch],[role=combobox],[contenteditable=true],[tabindex]:not([tabindex="-1"]),summary,label[for],[onclick]';
  let n=window.__agentRefNext||0; const out=[]; const refs=[];
  const roots=[document]; const seen=new Set();
  const collect=(root)=>{
    root.querySelectorAll('*').forEach(e=>{ if(e.shadowRoot&&!seen.has(e.shadowRoot)){seen.add(e.shadowRoot);roots.push(e.shadowRoot)} if(e.tagName==='IFRAME'){try{const d=e.contentDocument;if(d&&!seen.has(d)){seen.add(d);roots.push(d)}}catch(_){}} });
  };
  for(let i=0;i<roots.length&&i<40;i++) collect(roots[i]);
  const cands=[];
  roots.forEach(r=>{ r.querySelectorAll(sel).forEach(e=>cands.push(e)); r.querySelectorAll('div,span,li').forEach(e=>{ if(getComputedStyle(e).cursor==='pointer'&&!e.closest(sel)&&e.innerText&&e.innerText.trim().length<60&&e.children.length<4) cands.push(e) }) });
  const inView=e=>{const r=e.getBoundingClientRect();return r.bottom>0&&r.top<(window.innerHeight||0)&&r.right>0&&r.left<(window.innerWidth||0)};
  cands.sort((a,b)=>(inView(b)?1:0)-(inView(a)?1:0));
  cands.forEach(e=>{ if(!vis(e)||refs.length>=200) return;
    let ref=e.getAttribute('data-agent-ref'); if(!ref){ ref=String(++n); e.setAttribute('data-agent-ref',ref); }
    const tag=e.tagName.toLowerCase(); const type=e.getAttribute('type');
    const label=(e.getAttribute('aria-label')||e.innerText||e.value||e.getAttribute('placeholder')||e.getAttribute('title')||e.getAttribute('name')||'').trim().replace(/\\s+/g,' ').slice(0,80);
    const text=(e.innerText||e.value||e.getAttribute('aria-label')||'').trim().replace(/\\s+/g,' ').slice(0,200);
    const href=tag==='a'?(' -> '+(e.getAttribute('href')||'').slice(0,80)):'';
    const off=(e.disabled||e.getAttribute('aria-disabled')==='true')?' (disabled)':'';
    const role=(e.getAttribute('role')||(tag==='a'?'link':(tag==='button'||type==='submit'||type==='button')?'button':(tag==='input'||tag==='textarea'||tag==='select')?tag:'option')).slice(0,40);
    refs.push({ref,role,name:label,tag,text});
    out.push('['+ref+'] '+tag+(type?'('+type+')':'')+' "'+label+'"'+href+off);
  });
  window.__agentRefNext=n;
  const text=(document.body?document.body.innerText:'').replace(/\\n{3,}/g,'\\n\\n').slice(0,20000);
  return {url:location.href,title:document.title,els:out.join('\\n'),text,refs};
})()`;

function byteLen(s: string): number {
  return Buffer.byteLength(s, "utf8");
}

/** Cut `s` so its UTF-8 form fits in maxBytes without splitting a code point. */
export function fitBytes(s: string, maxBytes: number): string {
  const input = String(s ?? "");
  if (!Number.isFinite(maxBytes) || maxBytes <= 0) return "";
  if (byteLen(input) <= maxBytes) return input;
  const suffix = "\n…(truncated)";
  const budget = Math.max(0, maxBytes - byteLen(suffix));
  let used = 0;
  let out = "";
  for (const ch of input) {
    const n = byteLen(ch);
    if (used + n > budget) break;
    out += ch;
    used += n;
  }
  return out + suffix;
}

export function fitLinesBytes(s: string, maxLines: number, maxBytes: number): string {
  const lines = String(s ?? "")
    .split(/\r?\n/)
    .slice(0, Math.max(0, maxLines));
  return fitBytes(lines.join("\n"), maxBytes);
}

function normalizeRef(raw: any): BrowserPageRef | null {
  if (!raw || typeof raw !== "object") return null;
  const ref = typeof raw.ref === "string" ? raw.ref.trim() : String(raw.ref ?? "").trim();
  if (!ref) return null;
  return {
    ref,
    role: String(raw.role ?? ""),
    name: String(raw.name ?? "").slice(0, 120),
    tag: String(raw.tag ?? "").slice(0, 40),
    text: String(raw.text ?? "").slice(0, 240),
  };
}

function refsJson(refs: BrowserPageRef[]): BrowserPageRef[] {
  return refs.slice(0, MAX_REFS).map((r) => ({
    ref: r.ref,
    role: r.role,
    name: r.name,
    ...(r.tag ? { tag: r.tag } : {}),
    ...(r.text ? { text: r.text } : {}),
  }));
}

export function parseSnapshot(raw: string | object | null | undefined): BrowserPageSnapshot | null {
  let obj: any;
  if (typeof raw === "string") {
    try {
      obj = JSON.parse(raw);
    } catch {
      return null;
    }
  } else if (raw && typeof raw === "object" && !Array.isArray(raw)) {
    obj = raw;
  } else {
    return null;
  }
  if (!obj || typeof obj !== "object") return null;
  const els = fitLinesBytes(String(obj.els ?? ""), MAX_NODES, Math.trunc(MAX_BYTES / 2));
  const refs: BrowserPageRef[] = [];
  if (Array.isArray(obj.refs)) {
    for (const item of obj.refs.slice(0, MAX_REFS)) {
      const r = normalizeRef(item);
      if (r) refs.push(r);
    }
  } else {
    // Fallback for snapshots taken before refs were sent as JSON: "[3] button \"Save\"".
    const re = /^\[(\d+)]\s+(\S+)\s+"(.*)/gm;
    let m: RegExpExecArray | null;
    while ((m = re.exec(els)) !== null && refs.length < MAX_REFS) {
      refs.push({ ref: m[1], role: m[2], name: m[3].slice(0, 120), tag: "", text: "" });
    }
  }
  return {
    url: fitBytes(String(obj.url ?? ""), 2_048),
    title: fitBytes(String(obj.title ?? ""), 500),
    els,
    text: fitBytes(String(obj.text ?? ""), Math.max(MAX_TEXT, Math.trunc(MAX_BYTES / 2))).slice(0, MAX_TEXT),
    refs,
  };
}

function words(s: string): string[] {
  return String(s ?? "")
    .toLowerCase()
    .split(/\s+/)
    .filter((w) => w.length > 0);
}

function describe(r: BrowserPageRef): string {
  return `${r.ref} ${r.role} "${r.name}"`;
}

export function diffSnapshots(oldSnap: BrowserPageSnapshot, newSnap: BrowserPageSnapshot): BrowserSnapshotDiff {
  if (oldSnap.url !== newSnap.url) {
    return { added: [], changed: [], removed: [], unchanged: [], wordChanges: 0, fullFallback: true };
  }
  const oldByRef = new Map(oldSnap.refs.map((r) => [r.ref, r]));
  const newByRef = new Map(newSnap.refs.map((r) => [r.ref, r]));
  const added = newSnap.refs.filter((r) => !oldByRef.has(r.ref));
  const removed = oldSnap.refs.filter((r) => !newByRef.has(r.ref)).map(describe);
  const changed = newSnap.refs
    .map((n) => {
      const o = oldByRef.get(n.ref);
      if (!o) return null;
      return o.role !== n.role || o.name !== n.name || (o.tag ?? "") !== (n.tag ?? "") ? describe(n) : null;
    })
    .filter((v): v is string => Boolean(v));
  const unchanged = newSnap.refs
    .filter((n) => {
      const o = oldByRef.get(n.ref);
      return Boolean(o) && o!.role === n.role && o!.name === n.name && (o!.tag ?? "") === (n.tag ?? "");
    })
    .map((r) => r.ref);
  const oldWords = new Map<string, number>();
  const newWords = new Map<string, number>();
  for (const w of words(oldSnap.text)) oldWords.set(w, (oldWords.get(w) ?? 0) + 1);
  for (const w of words(newSnap.text)) newWords.set(w, (newWords.get(w) ?? 0) + 1);
  let changes = 0;
  for (const k of new Set([...oldWords.keys(), ...newWords.keys()])) {
    const d = Math.abs((oldWords.get(k) ?? 0) - (newWords.get(k) ?? 0));
    if (d > 0) changes += d;
    if (changes >= MAX_DIFF) {
      changes = MAX_DIFF;
      break;
    }
  }
  const total = Math.max(oldSnap.refs.length, newSnap.refs.length, 1);
  const touched = added.length + changed.length + removed.length;
  const totalWords = Math.max([...oldWords.values()].reduce((a, b) => a + b, 0), [...newWords.values()].reduce((a, b) => a + b, 0), 1);
  const textFallback = touched === 0 && changes > 0 && changes / totalWords > FALLBACK_RATIO;
  const fallback = textFallback || touched / total > FALLBACK_RATIO;
  return {
    added: added.slice(0, MAX_DIFF),
    changed: changed.slice(0, MAX_DIFF),
    removed: removed.slice(0, MAX_DIFF),
    unchanged: unchanged.slice(0, MAX_REFS),
    wordChanges: changes,
    fullFallback: fallback,
  };
}

export function renderSnapshot(
  newSnap: BrowserPageSnapshot,
  oldSnap: BrowserPageSnapshot | null,
  mode = "auto",
  opts: { dialog?: PendingDialog | null; consent?: string; staleRefs?: BrowserPageRef[]; maxChars?: number } = {},
): BrowserSnapshotRender {
  if (!SNAPSHOT_MODES.has(mode)) {
    return { error: { code: "invalid_input", message: "mode must be auto, diff or full" } };
  }
  const out: BrowserSnapshotRender = {
    url: fitBytes(newSnap.url, 2_048),
    title: fitBytes(newSnap.title, 500),
    refs: refsJson(newSnap.refs),
    text: fitBytes(newSnap.text, MAX_TEXT),
  };
  const d = oldSnap === null || mode === "full" ? null : diffSnapshots(oldSnap, newSnap);
  if (d && !d.fullFallback) {
    out.diff = {
      unchanged: d.unchanged,
      added: refsJson(d.added),
      changed: d.changed,
      removed: d.removed,
      wordChanges: d.wordChanges,
    };
  } else {
    out.els = fitLinesBytes(newSnap.els, MAX_NODES, Math.trunc(MAX_BYTES / 2));
  }
  if (opts.staleRefs && opts.staleRefs.length > 0) out.staleRefs = refsJson(opts.staleRefs);
  if (opts.dialog) out.dialog = { kind: opts.dialog.kind, message: opts.dialog.message, defaultValue: opts.dialog.defaultValue ?? "" };
  if (opts.consent !== undefined) out.consent = opts.consent;
  // Enforce serialized byte budget without cutting JSON mid-token.
  let serialized = JSON.stringify(out);
  if (byteLen(serialized) > MAX_BYTES) {
    const excess = byteLen(serialized) - MAX_BYTES + 256;
    const text = String(out.text ?? "");
    if (text) {
      out.text = fitBytes(text, Math.max(64, byteLen(text) - excess));
      out.truncated = true;
      serialized = JSON.stringify(out);
    }
  }
  if (byteLen(serialized) > MAX_BYTES) {
    const excess = byteLen(serialized) - MAX_BYTES + 256;
    const els = String(out.els ?? "");
    if (els) {
      out.els = fitBytes(els, Math.max(64, byteLen(els) - excess));
      out.truncated = true;
      serialized = JSON.stringify(out);
    }
  }
  if (byteLen(serialized) > MAX_BYTES) {
    out.refs = refsJson(newSnap.refs.slice(0, 20));
    out.refsTruncated = true;
  }
  return out;
}

/** Serialize a rendered snapshot so it fits maxChars characters and MAX_BYTES bytes, trimming model fields only. */
export function encodeWithin(input: BrowserSnapshotRender, maxChars = MAX_CHARS): string {
  if (input.error) return JSON.stringify(input);
  const out: BrowserSnapshotRender = JSON.parse(JSON.stringify(input));
  const tooBig = (s: string) => s.length > maxChars || byteLen(s) > MAX_BYTES;
  let s = JSON.stringify(out);
  if (!tooBig(s)) return s;
  const excess = Math.max(s.length - maxChars, byteLen(s) - MAX_BYTES);
  const text = String(out.text ?? "");
  if (text) {
    out.text = fitBytes(text, Math.max(0, byteLen(text) - excess - 128));
    out.truncated = true;
    s = JSON.stringify(out);
  }
  if (tooBig(s)) {
    const els = String(out.els ?? "");
    if (els) {
      const over = Math.max(s.length - maxChars, byteLen(s) - MAX_BYTES);
      out.els = fitBytes(els, Math.max(0, byteLen(els) - over - 128));
      out.truncated = true;
      s = JSON.stringify(out);
    }
  }
  if (tooBig(s) && Array.isArray(out.refs)) {
    out.refs = out.refs.slice(0, 10);
    out.refsTruncated = true;
    s = JSON.stringify(out);
  }
  if (tooBig(s)) {
    delete out.diff;
    delete out.els;
    out.text = "";
    out.truncated = true;
    s = JSON.stringify(out);
  }
  if (tooBig(s)) {
    const minimal: BrowserSnapshotRender = {
      truncated: true,
      url: fitBytes(String(out.url ?? ""), Math.max(16, Math.trunc(maxChars / 4))),
      title: fitBytes(String(out.title ?? ""), 80),
      ...(out.dialog ? { dialog: out.dialog } : {}),
      ...(out.consent !== undefined ? { consent: out.consent } : {}),
    };
    s = JSON.stringify(minimal);
  }
  return s;
}

export interface DialogCheckResult {
  ok: boolean;
  answered?: boolean;
  kind?: string;
  action?: string;
  promptText?: string;
  result?: { answered: boolean };
  error?: string;
  message?: string;
}

/** Mirrors Android BrowserDialog.check: pending dialog required, promptText only for prompt, accept/dismiss only. */
export function checkDialog(action: string, promptText: string | null | undefined, pending: PendingDialog | null | undefined): DialogCheckResult {
  if (!DIALOG_ACTIONS.has(action)) return { ok: false, error: "invalid_input", message: "action must be accept or dismiss" };
  if (!pending) return { ok: false, error: "no_dialog", message: "No dialog is waiting on this page." };
  if (promptText !== null && promptText !== undefined && pending.kind !== "prompt") {
    return { ok: false, error: "invalid_input", message: "promptText only applies to a prompt dialog." };
  }
  if (action === "accept" && promptText !== null && promptText !== undefined && promptText.length > DIALOG_PROMPT_MAX) {
    return { ok: false, error: "invalid_input", message: "promptText is too long." };
  }
  const text = pending.kind === "prompt" && action === "accept" ? promptText ?? pending.defaultValue ?? "" : "";
  return { ok: true, answered: true, kind: pending.kind, action, promptText: text, result: { answered: true } };
}

export interface StaleRefResult {
  ok: false;
  stale: true;
  ref: string;
  error: { code: "stale_ref"; message: string; ref: string };
  snapshot?: BrowserSnapshotRender;
}

export function staleRefResult(ref: string, reason: string, freshSnapshot?: BrowserSnapshotRender): StaleRefResult {
  return {
    ok: false,
    stale: true,
    ref,
    error: { code: "stale_ref", message: reason, ref },
    ...(freshSnapshot ? { snapshot: freshSnapshot } : {}),
  };
}

export interface SnapshotProviderOptions {
  now?: () => number;
  dialogTimeoutMs?: number;
  /** Called when a pending dialog is auto-dismissed or replaced/cleared (reason metadata only). */
  onDialogFinish?: (pending: PendingDialog, reason: string) => void;
}

/**
 * Per-session snapshot/ref/dialog state machine. Refs stay stable via data-agent-ref in the page;
 * a ref missing from the last recorded snapshot is stale. Unanswered dialogs auto-dismiss (never auto-accept).
 */
export class BrowserSnapshotProvider {
  private last: BrowserPageSnapshot | null = null;
  private pendingDialog: PendingDialog | null = null;
  private dialogTimer: ReturnType<typeof setTimeout> | null = null;
  private readonly now: () => number;
  private readonly dialogTimeoutMs: number;
  private readonly onDialogFinish?: (pending: PendingDialog, reason: string) => void;
  private dialogFingerprint = 0;

  constructor(opts: SnapshotProviderOptions = {}) {
    this.now = opts.now ?? (() => Date.now());
    this.dialogTimeoutMs = Math.max(1, Math.trunc(opts.dialogTimeoutMs ?? DIALOG_AUTO_DISMISS_MS));
    this.onDialogFinish = opts.onDialogFinish;
  }

  get lastSnapshot(): BrowserPageSnapshot | null {
    return this.last;
  }

  get currentDialog(): PendingDialog | null {
    return this.pendingDialog;
  }

  dialogJson(): PendingDialog | null {
    return this.pendingDialog ? { ...this.pendingDialog } : null;
  }

  recordSnapshot(snapshot: BrowserPageSnapshot): BrowserPageSnapshot {
    this.last = snapshot;
    return snapshot;
  }

  render(raw: string | object, mode = "auto", opts: { consent?: string; staleRefs?: BrowserPageRef[]; maxChars?: number } = {}): string {
    const parsed = parseSnapshot(raw);
    if (!parsed) return JSON.stringify({ error: { code: "snapshot_failed", message: "page did not answer" } });
    const old = this.last;
    const staleRefs =
      opts.staleRefs ??
      (old ? old.refs.filter((r) => !parsed.refs.some((n) => n.ref === r.ref)) : []);
    this.last = parsed;
    const rendered = renderSnapshot(parsed, old, mode, { dialog: this.pendingDialog, consent: opts.consent, staleRefs });
    return encodeWithin(rendered, opts.maxChars ?? MAX_CHARS);
  }

  /** Returns a stale_ref response when ref was not present in the last recorded snapshot. */
  validateRef(ref: string): StaleRefResult | null {
    if (!ref) return null;
    if (!this.last) return staleRefResult(ref, "No snapshot has been recorded for this page; read a fresh snapshot before acting.");
    if (!this.last.refs.some((r) => r.ref === ref)) {
      return staleRefResult(
        ref,
        `Ref ${ref} was not in the last snapshot for this page; read the fresh snapshot and retry with a current ref.`,
        renderSnapshot(this.last, null, "full", { dialog: this.pendingDialog }),
      );
    }
    return null;
  }

  queueDialog(kind: string, message: string, defaultValue = ""): PendingDialog {
    const k = ["alert", "confirm", "prompt"].includes(String(kind)) ? String(kind) : "alert";
    const pending: PendingDialog = {
      kind: k,
      message: String(message ?? "").slice(0, DIALOG_MESSAGE_MAX),
      defaultValue: String(defaultValue ?? "").slice(0, DIALOG_DEFAULT_MAX),
    };
    // A new dialog on the same tab replaces the old one: old result is dismissed, never left blocking JS.
    if (this.pendingDialog) this.finishDialog("replaced");
    this.pendingDialog = pending;
    const token = ++this.dialogFingerprint;
    this.dialogTimer = setTimeout(() => {
      if (this.dialogFingerprint === token && this.pendingDialog) this.finishDialog("timeout");
    }, this.dialogTimeoutMs);
    (this.dialogTimer as any)?.unref?.();
    return { ...pending };
  }

  answerDialog(action: string, promptText?: string | null): DialogCheckResult {
    const check = checkDialog(action, promptText, this.pendingDialog);
    if (!check.ok) return check;
    this.clearDialogTimer();
    const finished = this.pendingDialog;
    this.pendingDialog = null;
    if (finished && this.onDialogFinish) {
      try {
        this.onDialogFinish(finished, "agent");
      } catch {
        // observer is best effort
      }
    }
    return check;
  }

  /** Navigation/popup close/destroy clears any pending dialog (dismiss, never accept). */
  clearDialogs(reason = "navigation"): boolean {
    if (!this.pendingDialog) return false;
    this.finishDialog(reason);
    return true;
  }

  private finishDialog(reason: string): void {
    this.clearDialogTimer();
    const pending = this.pendingDialog;
    this.pendingDialog = null;
    this.dialogFingerprint += 1;
    if (pending && this.onDialogFinish) {
      try {
        this.onDialogFinish(pending, reason);
      } catch {
        // observer is best effort
      }
    }
  }

  private clearDialogTimer(): void {
    if (this.dialogTimer) {
      clearTimeout(this.dialogTimer);
      this.dialogTimer = null;
    }
  }

  dispose(): void {
    this.clearDialogTimer();
    this.pendingDialog = null;
  }
}

const providers = new Map<string, BrowserSnapshotProvider>();

export function snapshotProviderFor(sessionId: string): BrowserSnapshotProvider {
  const key = String(sessionId || "default");
  let provider = providers.get(key);
  if (!provider) {
    provider = new BrowserSnapshotProvider();
    providers.set(key, provider);
  }
  return provider;
}

export function clearSnapshotProvider(sessionId: string): void {
  const provider = providers.get(String(sessionId || "default"));
  if (provider) provider.dispose();
  providers.delete(String(sessionId || "default"));
}

export function clearAllSnapshotProviders(): void {
  for (const provider of providers.values()) provider.dispose();
  providers.clear();
}
