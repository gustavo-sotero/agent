import net from "node:net";

let bridgePromise: Promise<string> | null = null;

export function sandboxProxyMode(): boolean {
  return process.env.AGENT_SANDBOX_PROXY_MODE === "proxy";
}

export function sandboxSkipDns(): boolean {
  return sandboxProxyMode() || process.env.AGENT_SANDBOX_SKIP_DNS === "1";
}

/**
 * Returns a loopback HTTP proxy URL usable inside a sandbox network namespace.
 * Production (Unix proxy socket) starts a tiny TCP->Unix relay in the guest and brings
 * loopback up; tests may inject AGENT_SANDBOX_PROXY_URL pointing at a host TCP listener.
 */
export async function ensureSandboxProxyBridge(): Promise<string> {
  if (process.env.AGENT_SANDBOX_PROXY_URL) return process.env.AGENT_SANDBOX_PROXY_URL;
  if (!sandboxProxyMode()) {
    throw new Error("sandbox_proxy_unavailable: proxy mode is not configured");
  }
  if (bridgePromise) return bridgePromise;
  bridgePromise = (async () => {
    if (process.platform === "linux") {
      // A fresh netns leaves loopback down; the guest needs it for local CDP and the relay.
      try {
        const ip = Bun.spawnSync(["ip", "link", "set", "lo", "up"], { stdout: "ignore", stderr: "ignore" });
        void ip;
      } catch {
        // best effort: environments that already configured loopback keep working
      }
    }
    const socketPath = process.env.AGENT_SANDBOX_PROXY_SOCKET || "/run/sandbox-proxy.sock";
    const server = net.createServer((client) => {
      const upstream = net.connect(socketPath);
      const closeBoth = () => {
        try {
          client.destroy();
        } catch {
          // ignore
        }
        try {
          upstream.destroy();
        } catch {
          // ignore
        }
      };
      client.once("error", closeBoth);
      upstream.once("error", closeBoth);
      client.once("close", () => upstream.destroy());
      upstream.once("close", () => client.destroy());
      client.pipe(upstream);
      upstream.pipe(client);
    });
    await new Promise<void>((resolvePromise, rejectPromise) => {
      server.once("error", rejectPromise);
      server.listen(0, "127.0.0.1", () => {
        server.off("error", rejectPromise);
        resolvePromise();
      });
    });
    const address = server.address();
    if (!address || typeof address !== "object") throw new Error("sandbox_proxy_bridge_failed");
    return `http://127.0.0.1:${address.port}`;
  })();
  return bridgePromise;
}

/** Reset cached bridge state (tests only). */
export function resetSandboxProxyBridgeForTest(): void {
  bridgePromise = null;
}
