import { join, resolve } from "node:path";

function rewriteValue(value: unknown, filesPrefix: string, hostDir: string | undefined, cwd: string): unknown {
  if (typeof value === "string") {
    let out = value;
    if (out === "/workspace") out = cwd;
    else if (out.startsWith("/workspace/")) out = join(cwd, out.slice("/workspace/".length));
    if (filesPrefix && hostDir) {
      if (out === filesPrefix) out = hostDir;
      else if (out.startsWith(`${filesPrefix}/`)) out = join(hostDir, out.slice(filesPrefix.length + 1));
    }
    return out;
  }
  if (Array.isArray(value)) return value.map((v) => rewriteValue(v, filesPrefix, hostDir, cwd));
  if (value && typeof value === "object") {
    const out: Record<string, unknown> = {};
    for (const [k, v] of Object.entries(value as Record<string, unknown>)) {
      out[k] = rewriteValue(v, filesPrefix, hostDir, cwd);
    }
    return out;
  }
  return value;
}

/**
 * Test-only passthrough for the bubblewrap spawn seam.
 *
 * Production always invokes bwrap with the namespace/mount argv built by
 * src/host/sandbox.ts and fails closed when bwrap is missing. Windows CI has no
 * bubblewrap, so host integration tests inject this seam that maps `/app` to the
 * server-personal root, `/workspace` to the real per-job workspace, and declared
 * `/data/files/<jobId>` paths to their staged host directory. It is never wired into
 * createHost defaults.
 */
export function passthroughSandboxOptions() {
  let spawnCalls = 0;
  const root = resolve(import.meta.dir, "../..");
  return {
    whichImpl: (bin: string) => (bin === "bwrap" || bin.endsWith("bwrap") ? "/usr/bin/bwrap" : null),
    spawnImpl: (argv: string[], opts: any) => {
      spawnCalls += 1;
      let sep = -1;
      for (let i = argv.length - 1; i >= 0; i -= 1) {
        if (argv[i] === "--") {
          sep = i;
          break;
        }
      }
      const command = sep >= 0 ? argv.slice(sep + 1) : argv;
      const cwd = String(opts?.cwd ?? process.cwd());
      let filesPrefix = "";
      let hostFilesDir: string | undefined;
      for (let i = 0; i < (sep >= 0 ? sep : argv.length) - 2; i += 1) {
        if ((argv[i] === "--ro-bind" || argv[i] === "--bind") && argv[i + 2].startsWith("/data/files/")) {
          hostFilesDir = argv[i + 1];
          filesPrefix = argv[i + 2];
        }
      }
      const mapped = command.map((arg) => {
        if (arg === "/workspace") return cwd;
        if (arg.startsWith("/workspace/")) return join(cwd, arg.slice("/workspace/".length));
        if (arg === "/app") return root;
        if (arg.startsWith("/app/")) return join(root, arg.slice("/app/".length));
        if (filesPrefix && (arg === filesPrefix || arg.startsWith(`${filesPrefix}/`))) {
          return arg === filesPrefix ? hostFilesDir! : join(hostFilesDir!, arg.slice(filesPrefix.length + 1));
        }
        return arg;
      });
      const env: Record<string, string> = { ...(opts?.env ?? {}) };
      if (process.platform === "win32") {
        for (const key of ["SYSTEMROOT", "COMSPEC", "PATHEXT", "WINDIR"]) {
          if (process.env[key] !== undefined && env[key] === undefined) env[key] = process.env[key]!;
        }
      }
      const wantsStdin = opts?.stdin === "pipe";
      const child = Bun.spawn(mapped, {
        cwd,
        env,
        stdin: wantsStdin ? "pipe" : "ignore",
        stdout: "pipe",
        stderr: "pipe",
      });
      if (!wantsStdin) return child;
      const stdin = (child as any).stdin;
      return {
        pid: (child as any).pid,
        stdout: (child as any).stdout,
        stderr: (child as any).stderr,
        exited: (child as any).exited,
        kill: (signal?: string) => (child as any).kill(signal),
        stdin: {
          write(data: string | Uint8Array) {
            let payload: string;
            if (typeof data === "string") payload = data;
            else payload = Buffer.from(data).toString("utf8");
            try {
              const parsed = JSON.parse(payload);
              payload = JSON.stringify(rewriteValue(parsed, filesPrefix, hostFilesDir, cwd));
            } catch {
              // non-JSON stdin is passed through unchanged
            }
            stdin.write(payload);
          },
          end() {
            stdin.end();
          },
          flush() {
            return stdin.flush?.();
          },
        },
      };
    },
    get spawnCalls() {
      return spawnCalls;
    },
  };
}
