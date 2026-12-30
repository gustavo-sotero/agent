import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { makeTestApp, TEST_SECRET } from "./app";
import { createHost } from "../../src/host/main";
import { InternalClient } from "../../src/jobs/internalClient";
import { createLogger } from "../../src/shared/log";
import { passthroughSandboxOptions } from "./sandbox";

const silentLogger = createLogger({ sink: () => {}, level: "error", service: "test" });

/**
 * Test helper that starts a real agent-host on a temp directory sharing the app's
 * agent-files dir and wires agent-server (dispatcher + lazy meeting/monitor routes via
 * AGENT_HOST_URL) to it. Used by library/meeting tests after the Task 4 host boundary.
 */
export async function makeHostedApp(
  extraEnv: Record<string, string> = {},
  opts: {
    app?: Record<string, any>;
    ocrEngine?: any;
    transcribeAdapter?: any;
    hostEnv?: Record<string, string | undefined>;
    hostFetchImpl?: typeof fetch;
    baseDir?: string;
  } = {},
) {
  const dir = opts.baseDir ?? mkdtempSync(join(tmpdir(), "agent-hosted-"));
  const host = createHost({
    port: 0,
    hostname: "127.0.0.1",
    dataDir: dir,
    filesDir: join(dir, "files"),
    secret: TEST_SECRET,
    logger: silentLogger,
    ocrEngine: opts.ocrEngine,
    transcribeAdapter: opts.transcribeAdapter,
    env: opts.hostEnv,
    fetchImpl: opts.hostFetchImpl,
    sandbox: passthroughSandboxOptions(),
  });
  const t = makeTestApp(
    { ...extraEnv, AGENT_HOST_URL: host.url },
    {
      ...(opts.app ?? {}),
      baseDir: dir,
      hostUrl: host.url,
      hostClient: new InternalClient({ baseUrl: host.url, secret: TEST_SECRET }),
    },
  );
  const stopApp = t.stop;
  t.stop = async () => {
    await stopApp();
    await host.stop();
  };
  return t;
}
