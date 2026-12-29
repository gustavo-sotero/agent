export function wsUrl(base: string, path: string): string {
  return `${base.replace(/^http/, "ws")}${path}`;
}

export async function openWs(
  url: string,
  headers: Record<string, string> = {},
): Promise<{
  ws: WebSocket;
  messages: any[];
  closed: Promise<{ code: number; reason: string }>;
  waitFor: (pred: (m: any) => boolean, timeoutMs?: number) => Promise<any>;
}> {
  const ws = new WebSocket(url, Object.keys(headers).length > 0 ? ({ headers } as any) : undefined);
  const messages: any[] = [];
  let resolveClosed!: (v: { code: number; reason: string }) => void;
  const closed = new Promise<{ code: number; reason: string }>((resolve) => {
    resolveClosed = resolve;
  });
  const waiters: { pred: (m: any) => boolean; resolve: (m: any) => void }[] = [];
  const check = (m: any) => {
    for (const w of [...waiters]) {
      if (w.pred(m)) {
        const idx = waiters.indexOf(w);
        if (idx >= 0) waiters.splice(idx, 1);
        w.resolve(m);
      }
    }
  };
  ws.addEventListener("message", (ev: any) => {
    let parsed: any;
    try {
      parsed = JSON.parse(typeof ev.data === "string" ? ev.data : Buffer.from(ev.data).toString("utf8"));
    } catch {
      parsed = ev.data;
    }
    messages.push(parsed);
    check(parsed);
  });
  ws.addEventListener("close", (ev: any) => resolveClosed({ code: ev.code, reason: ev.reason ?? "" }));
  await new Promise<void>((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error("ws open timeout")), 4000);
    ws.addEventListener("open", () => {
      clearTimeout(timer);
      resolve();
    });
    ws.addEventListener("error", () => {
      clearTimeout(timer);
      reject(new Error("ws error"));
    });
  });
  const waitFor = (pred: (m: any) => boolean, timeoutMs = 4000) => {
    for (const m of messages) if (pred(m)) return Promise.resolve(m);
    return new Promise<any>((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error(`ws waitFor timeout; messages=${JSON.stringify(messages)}`)), timeoutMs);
      const wrapped = {
        pred,
        resolve: (m: any) => {
          clearTimeout(timer);
          resolve(m);
        },
      };
      waiters.push(wrapped);
    });
  };
  return { ws, messages, closed, waitFor };
}
