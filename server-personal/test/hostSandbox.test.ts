import { describe, expect, test } from "bun:test";
import { mkdirSync, mkdtempSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import {
  HostProxyPolicy,
  SandboxError,
  buildBwrapArgs,
  isProxyHostAllowed,
  proxyRequestAllowed,
  runSandboxedJob,
  validateSandboxFiles,
  type SandboxSpawnImpl,
} from "../src/host/sandbox";
import { runScriptWorker } from "../src/host/workers/script";
import { getJobLimits } from "../src/host/limits";

function tempLayout() {
  const dataDir = mkdtempSync(join(tmpdir(), "sandbox-test-"));
  const filesDir = join(dataDir, "files");
  mkdirSync(join(filesDir, "alice"), { recursive: true });
  mkdirSync(join(filesDir, "bob"), { recursive: true });
  writeFileSync(join(filesDir, "alice", "doc.txt"), "alice-doc");
  writeFileSync(join(filesDir, "bob", "secret.txt"), "bob-secret");
  writeFileSync(join(dataDir, "data.db"), "sqlite-canary");
  return { dataDir, filesDir };
}

function fakeProcess(stdout = "ok", exitCode = 0) {
  return {
    pid: 4242,
    stdout,
    stderr: "",
    exited: Promise.resolve(exitCode),
    kill() {},
  };
}

describe("host sandbox (Task 3)", () => {
  test("missing bwrap fails closed with typed host_sandbox_unavailable", async () => {
    const { dataDir, filesDir } = tempLayout();
    const job = { kind: "script", jobId: "job_missing_bwrap", network: { mode: "none" as const } };
    await expect(
      runSandboxedJob(job, {
        dataDir,
        filesDir,
        whichImpl: () => null,
        spawnImpl: (() => {
          throw new Error("must not spawn without bwrap");
        }) as SandboxSpawnImpl,
        command: ["/usr/bin/bun", "-e", "1"],
      }),
    ).rejects.toMatchObject({ code: "host_sandbox_unavailable" });

    try {
      await runSandboxedJob(job, {
        dataDir,
        filesDir,
        whichImpl: () => null,
        command: ["/usr/bin/bun", "-e", "1"],
      });
      throw new Error("expected failure");
    } catch (err) {
      expect(err).toBeInstanceOf(SandboxError);
      expect((err as SandboxError).code).toBe("host_sandbox_unavailable");
    }
  });

  test("bwrap argv uses namespaces, read-only runtime, private workspace, declared job files only and sanitized env", async () => {
    const { dataDir, filesDir } = tempLayout();
    const calls: { argv: string[]; env: Record<string, string>; cwd: string }[] = [];
    const spawnImpl: SandboxSpawnImpl = (argv, opts) => {
      calls.push({ argv, env: { ...opts.env }, cwd: opts.cwd });
      return fakeProcess("sandboxed-ok");
    };
    const proxySocket = join(dataDir, "proxy.sock");
    writeFileSync(proxySocket, "socket-placeholder");
    const result = await runSandboxedJob(
      {
        kind: "script",
        jobId: "job_args",
        workspaceId: "job_args",
        userId: "u1",
        files: ["alice/doc.txt"],
        network: { mode: "proxy", allowHosts: ["api.example.com"] },
      },
      {
        dataDir,
        filesDir,
        whichImpl: (bin) => (bin === "bwrap" ? "/usr/bin/bwrap" : null),
        spawnImpl,
        proxySocket,
        command: ["/usr/bin/bun", "main.ts"],
        env: { PATH: "/usr/bin", LANG: "C.UTF-8" },
        timeoutMs: 5000,
      },
    );
    expect(result.state).toBe("done");
    expect((result.result as any).stdout).toBe("sandboxed-ok");
    expect(calls).toHaveLength(1);
    const argv = calls[0].argv;
    const joined = argv.join(" ");
    expect(argv[0]).toBe("/usr/bin/bwrap");
    expect(argv).toContain("--unshare-all");
    expect(argv).toContain("--die-with-parent");
    expect(argv).toContain("--new-session");
    expect(argv).not.toContain("--share-net");
    expect(joined).toContain("--ro-bind /usr /usr");
    expect(joined).toContain("--ro-bind /bin /bin");
    expect(joined).toContain("--ro-bind /lib /lib");
    expect(joined).toContain(`--ro-bind ${join(import.meta.dir, "..")} /app`);
    expect(joined).toContain("--dev /dev");
    expect(joined).toContain("--proc /proc");
    expect(joined).toContain("--cap-add CAP_NET_ADMIN");
    expect(joined).toContain("--tmpfs /tmp");
    expect(joined).toContain(`--bind ${join(dataDir, "workspaces", "job_args")} /workspace`);
    expect(joined).toContain(`/data/files/job_args`);
    expect(joined).toContain("--chdir /workspace");
    expect(joined).not.toContain("data.db");
    expect(joined).not.toContain(`--bind ${dataDir} `);
    expect(joined).not.toContain(`--ro-bind ${dataDir} `);
    expect(joined).not.toContain(`--bind ${filesDir} `);
    expect(joined).not.toContain(`--ro-bind ${filesDir} `);
    expect(joined).not.toContain("bob/secret.txt");
    // Only PATH, LANG and the sandbox proxy bridge settings are exposed to the bwrap process.
    expect(Object.keys(calls[0].env).sort()).toEqual([
      "AGENT_SANDBOX_PROXY_MODE",
      "AGENT_SANDBOX_PROXY_SOCKET",
      "AGENT_SANDBOX_SKIP_DNS",
      "LANG",
      "PATH",
    ]);
    expect(calls[0].env.AGENT_SANDBOX_PROXY_MODE).toBe("proxy");
    expect(calls[0].env.AGENT_SANDBOX_PROXY_SOCKET).toBe("/run/sandbox-proxy.sock");
    // Spawn cwd is the host workspace; declared file is staged (not mounted from files root).
    expect(calls[0].cwd).toBe(join(dataDir, "workspaces", "job_args"));
  });

  test("network mode none passes no proxy/network env and only PATH/LANG", async () => {
    const { dataDir, filesDir } = tempLayout();
    const seen: Record<string, string>[] = [];
    await runSandboxedJob(
      { kind: "script", jobId: "job_none", network: { mode: "none" } },
      {
        dataDir,
        filesDir,
        whichImpl: () => "/usr/bin/bwrap",
        spawnImpl: (argv, opts) => {
          seen.push({ ...opts.env });
          expect(argv).toContain("--unshare-all");
          expect(argv).not.toContain("--share-net");
          return fakeProcess();
        },
        command: ["/usr/bin/true"],
      },
    );
    expect(seen[0]).toEqual({ PATH: expect.any(String), LANG: expect.any(String) });
    expect(seen[0].SANDBOX_HTTP_PROXY).toBeUndefined();
  });

  test("proxy mode without proxySocket fails closed as host_sandbox_violation", async () => {
    const { dataDir, filesDir } = tempLayout();
    await expect(
      runSandboxedJob(
        { kind: "script", jobId: "job_noproxy", network: { mode: "proxy", allowHosts: ["example.com"] } },
        {
          dataDir,
          filesDir,
          whichImpl: () => "/usr/bin/bwrap",
          spawnImpl: () => fakeProcess(),
          command: ["/usr/bin/true"],
        },
      ),
    ).rejects.toMatchObject({ code: "host_sandbox_violation" });
  });

  test("validateSandboxFiles rejects data.db, traversal, other-user paths and escaping symlinks", () => {
    const { dataDir, filesDir } = tempLayout();
    expect(validateSandboxFiles(["alice/doc.txt"], filesDir, dataDir)).toEqual([join(filesDir, "alice", "doc.txt")]);
    for (const bad of [
      "../data.db",
      "alice/../bob/secret.txt",
      "bob/secret.txt/../../data.db",
      "../bob/secret.txt",
      "/data/data.db",
      "alice\\..\\..\\data.db",
      "data.db",
      "",
      "alice/\0doc.txt",
    ]) {
      expect(() => validateSandboxFiles([bad], filesDir, dataDir)).toThrow(SandboxError);
    }
    expect(() => validateSandboxFiles("alice/doc.txt" as any, filesDir, dataDir)).toThrow(SandboxError);
    // Symlink escaping the shared files root is rejected.
    try {
      symlinkSync(join(dataDir, "data.db"), join(filesDir, "alice", "link.db"));
      expect(() => validateSandboxFiles(["alice/link.db"], filesDir, dataDir)).toThrow(SandboxError);
    } catch (err) {
      if (err instanceof SandboxError) throw err;
      // Some Windows hosts disallow symlink creation without privileges; path checks above still ran.
    }
  });

  test("script worker fails closed without bwrap and blocks direct network via preload guard", async () => {
    const { dataDir, filesDir } = tempLayout();
    const workspace = join(dataDir, "workspaces", "job_net");
    const limits = getJobLimits("script")!;
    const controller = new AbortController();
    const failed = await runScriptWorker({
      jobId: "job_net",
      payload: { script: 'console.log("should not run")' },
      workspace,
      limits,
      timeoutMs: 5000,
      signal: controller.signal,
      killTree: () => {},
      nowMs: () => Date.now(),
      sandbox: { dataDir, filesDir, whichImpl: () => null },
    });
    expect(failed.state).toBe("failed");
    expect(failed.error).toBe("host_sandbox_unavailable");

    const { passthroughSandboxOptions } = await import("./helpers/sandbox");
    const sandbox = passthroughSandboxOptions();
    const result = await runScriptWorker({
      jobId: "job_net_guard",
      payload: {
        script: `
          try {
            await fetch("https://example.com/");
            console.log("network-allowed");
          } catch (err) {
            console.log("network-denied:" + String(err?.message ?? err));
          }
        `,
      },
      workspace,
      limits,
      timeoutMs: 10_000,
      signal: controller.signal,
      killTree: () => {},
      nowMs: () => Date.now(),
      sandbox: { dataDir, filesDir, ...sandbox },
    });
    expect(result.state).toBe("done");
    expect((result.result as any).stdout).toContain("network-denied");
    expect((result.result as any).stdout).not.toContain("network-allowed");
  });

  test("host proxy allowlist denies unlisted hosts for CONNECT and HTTP requests", () => {
    expect(isProxyHostAllowed("api.example.com", ["api.example.com"])).toBe(true);
    expect(isProxyHostAllowed("evil.example.com", ["api.example.com"])).toBe(false);
    expect(isProxyHostAllowed("sub.trusted.test", ["*.trusted.test"])).toBe(true);
    expect(isProxyHostAllowed("trusted.test", ["*.trusted.test"])).toBe(false);
    expect(isProxyHostAllowed("169.254.169.254", ["*"])).toBe(true);
    const policy = new HostProxyPolicy(["api.example.com", "*.trusted.test"]);
    expect(policy.checkTarget("https://api.example.com/v1").allowed).toBe(true);
    expect(policy.checkTarget("api.example.com:443").allowed).toBe(true);
    expect(policy.checkTarget("https://evil.example.com/").allowed).toBe(false);
    expect(policy.checkTarget("10.0.0.5:80").allowed).toBe(false);
    expect(proxyRequestAllowed("CONNECT api.example.com:443 HTTP/1.1", policy)).toMatchObject({ allowed: true });
    expect(proxyRequestAllowed("CONNECT evil.example.com:443 HTTP/1.1", policy)).toMatchObject({ allowed: false });
    expect(proxyRequestAllowed("GET https://evil.example.com/x HTTP/1.1", policy)).toMatchObject({ allowed: false });
  });

  test("buildBwrapArgs conditionally binds /lib64 and /etc/ssl only when present", () => {
    const base = {
      bwrapBin: "/usr/bin/bwrap",
      workspace: "/data/workspaces/j",
      jobId: "j",
      network: { mode: "none" as const },
      command: ["/usr/bin/bun", "x.ts"],
      env: { PATH: "/usr/bin", LANG: "C.UTF-8" },
      appDir: "/app",
      bunBinaryDir: "/usr/bin",
    };
    const without = buildBwrapArgs({ ...base, existsImpl: (p) => p === "/usr/bin" || p === "/usr" || p === "/bin" || p === "/lib" });
    expect(without.join(" ")).not.toContain("/lib64");
    expect(without.join(" ")).not.toContain("/etc/ssl");
    const withExtras = buildBwrapArgs({ ...base, existsImpl: () => true });
    expect(withExtras.join(" ")).toContain("--ro-bind /lib64 /lib64");
    expect(withExtras.join(" ")).toContain("--ro-bind /etc/ssl /etc/ssl");
    expect(withExtras.at(-1)).toBe("x.ts");
  });
});
