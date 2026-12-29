import { SsrfError, assertSafeHttpUrl, type SsrfOptions } from "../security/ssrf";
import type { BrowserAction, BrowserEngine } from "../host/workers/browser";

export interface PageMonitorResult {
  ok: boolean;
  texts: string[];
  lastText: string | null;
  steps: number;
  error?: string;
  ssrf?: boolean;
  durationMs?: number;
}

export interface RunPageMonitorInput {
  actions: BrowserAction[];
  engine: BrowserEngine;
  timeoutMs?: number;
  lookup?: SsrfOptions["lookup"];
  allowLoopback?: boolean;
  allowPorts?: number[];
  nowMs?: () => number;
}

function remaining(deadline: number): number {
  const ms = deadline - Date.now();
  if (ms <= 0) {
    const err: any = new Error("timeout");
    err.code = "timeout";
    throw err;
  }
  return ms;
}

async function withDeadline<T>(promise: Promise<T>, deadline: number, label: string): Promise<T> {
  const ms = remaining(deadline);
  let timer: ReturnType<typeof setTimeout> | null = null;
  try {
    return await Promise.race([
      promise,
      new Promise<T>((_, reject) => {
        timer = setTimeout(() => reject(new Error(`timeout: ${label}`)), ms);
      }),
    ]);
  } finally {
    if (timer) clearTimeout(timer);
  }
}

/**
 * Page monitor action DSL: goto/click/type/waitFor/text over the browser worker engine.
 * Every goto URL is validated by the SSRF guard before navigation. The default Chromium
 * engine additionally routes connections through the pinned loopback proxy
 * (`src/browser/pinnedProxy.ts`), so DNS is not re-resolved with a rebinding TOCTOU.
 */
export async function runPageMonitor(input: RunPageMonitorInput): Promise<PageMonitorResult> {
  const nowMs = input.nowMs ?? (() => Date.now());
  const started = nowMs();
  const timeoutMs = Math.max(1, input.timeoutMs ?? 60_000);
  const deadline = Date.now() + timeoutMs;
  const texts: string[] = [];
  let steps = 0;
  try {
    if (!Array.isArray(input.actions) || input.actions.length === 0) {
      return { ok: false, texts, lastText: null, steps: 0, error: "invalid_actions" };
    }
    for (const action of input.actions) {
      steps += 1;
      switch (action.type) {
        case "goto": {
          if (typeof action.url !== "string" || action.url === "") throw new Error("invalid_action: goto requires url");
          const safe = await assertSafeHttpUrl(action.url, {
            lookup: input.lookup,
            allowLoopback: input.allowLoopback,
            allowPorts: input.allowPorts,
          });
          await withDeadline(input.engine.goto(safe.toString()), deadline, "goto");
          break;
        }
        case "click":
          if (typeof action.selector !== "string" || !action.selector) throw new Error("invalid_action: click requires selector");
          await withDeadline(input.engine.click(action.selector), deadline, "click");
          break;
        case "type":
          if (typeof action.selector !== "string" || !action.selector) throw new Error("invalid_action: type requires selector");
          if (typeof action.text !== "string") throw new Error("invalid_action: type requires text");
          await withDeadline(input.engine.type(action.selector, action.text), deadline, "type");
          break;
        case "waitFor":
          if (!action.selector && !action.text) throw new Error("invalid_action: waitFor requires selector or text");
          await withDeadline(
            input.engine.waitFor({
              selector: action.selector,
              text: action.text,
              timeoutMs: Math.min(action.timeoutMs ?? timeoutMs, timeoutMs),
            }),
            deadline,
            "waitFor",
          );
          break;
        case "text": {
          const value = await withDeadline(input.engine.text(action.selector), deadline, "text");
          texts.push(String(value ?? ""));
          break;
        }
        default:
          throw new Error(`invalid_action: unsupported page monitor action ${String((action as any).type)}`);
      }
    }
    const lastText = texts.length > 0 ? texts[texts.length - 1] : null;
    return { ok: true, texts, lastText, steps, durationMs: nowMs() - started };
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    if (err instanceof SsrfError) {
      return { ok: false, texts, lastText: null, steps, error: `${err.code}: ${err.message}`, ssrf: true, durationMs: nowMs() - started };
    }
    return { ok: false, texts, lastText: null, steps, error: message, durationMs: nowMs() - started };
  } finally {
    try {
      await input.engine.close();
    } catch {
      // context close is best effort
    }
  }
}
