import { expect, test } from "bun:test";
import { SsrfError } from "../src/security/ssrf";
import { PinnedFetchError, pinnedFetch } from "../src/net/pinnedFetch";

test("pinnedFetch rejects private/loopback/link-local/metadata IPv4+IPv6 and bad schemes before network", async () => {
  const blocked = [
    "http://127.0.0.1/",
    "http://localhost/",
    "http://10.0.0.1/",
    "http://172.16.0.1/",
    "http://192.168.1.1/",
    "http://169.254.169.254/latest/meta-data/",
    "http://metadata.google.internal/",
    "http://[::1]/",
    "http://[::]/",
    "http://[fe80::1]/",
    "http://[fd00::1]/",
    "http://[::ffff:169.254.169.254]/",
    "file:///etc/passwd",
    "http://user:pass@example.com/",
  ];
  for (const url of blocked) {
    await expect(pinnedFetch(url)).rejects.toThrow(SsrfError);
  }
});

test("pinnedFetch resolves once, validates every answer and pins the connection to the first IP", async () => {
  let calls = 0;
  let flip = false;
  const resolver = async () => {
    calls += 1;
    return [{ address: flip ? "169.254.169.254" : "93.184.216.34", family: 4 }];
  };
  const seen: string[] = [];
  const request = async (_url: URL, _opts: any, _init: any, pinned: { address: string }) => {
    seen.push(pinned.address);
    return new Response("ok", { status: 200 });
  };
  const first = await pinnedFetch("https://rebind.example/a", {}, { resolver, request });
  expect(await first.text()).toBe("ok");
  expect(calls).toBe(1);
  expect(seen).toEqual(["93.184.216.34"]);

  // DNS rebinding: a later request resolving to metadata is rejected before connecting.
  flip = true;
  await expect(pinnedFetch("https://rebind.example/b", {}, { resolver, request })).rejects.toThrow(SsrfError);
  expect(seen).toEqual(["93.184.216.34"]);

  // Mixed public/private DNS answers fail closed.
  await expect(
    pinnedFetch("https://mixed.example/", {}, {
      resolver: async () => [
        { address: "93.184.216.34", family: 4 },
        { address: "10.0.0.5", family: 4 },
      ],
      request,
    }),
  ).rejects.toThrow(SsrfError);
  await expect(
    pinnedFetch("https://v6.example/", {}, { resolver: async () => [{ address: "fd00::1", family: 6 }], request }),
  ).rejects.toThrow(SsrfError);
});

test("pinnedFetch revalidates redirects and blocks redirects to private/metadata targets", async () => {
  let calls = 0;
  const resolver = async (host: string) => {
    calls += 1;
    if (host === "private.example") return [{ address: "10.0.0.9", family: 4 }];
    return [{ address: "93.184.216.34", family: 4 }];
  };
  const request = async (url: URL, _opts: any, _init: any, pinned: { address: string }) => {
    expect(pinned.address).toBe("93.184.216.34");
    if (url.pathname === "/start") return new Response(null, { status: 302, headers: { location: "https://private.example/secret" } });
    if (url.pathname === "/meta") return new Response(null, { status: 302, headers: { location: "http://169.254.169.254/latest/meta-data/" } });
    if (url.pathname === "/ok") return new Response("next", { status: 200 });
    return new Response("start", { status: 200 });
  };
  await expect(pinnedFetch("https://public.example/meta", {}, { resolver, request })).rejects.toThrow(SsrfError);
  await expect(pinnedFetch("https://public.example/start", {}, { resolver, request })).rejects.toThrow(SsrfError);

  const redirectLoop = async (url: URL) =>
    new Response(null, { status: 302, headers: { location: `https://public.example/${url.pathname === "/a" ? "b" : "a"}` } });
  await expect(pinnedFetch("https://public.example/a", {}, { resolver, request: redirectLoop, maxRedirects: 2 })).rejects.toThrow(
    PinnedFetchError,
  );
  expect(calls).toBeGreaterThan(0);
});

test("pinnedFetch connects to loopback in explicit test mode, follows safe redirects and enforces maxBytes/timeout", async () => {
  const server = Bun.serve({
    port: 0,
    hostname: "127.0.0.1",
    async fetch(req) {
      const url = new URL(req.url);
      if (url.pathname === "/ok") return Response.json({ hello: "world" });
      if (url.pathname === "/redir-ok") return Response.redirect("/ok", 302);
      if (url.pathname === "/redir-bad") return Response.redirect("http://169.254.169.254/latest/meta-data/", 302);
      if (url.pathname === "/big") return new Response("x".repeat(4096), { status: 200 });
      if (url.pathname === "/slow") {
        await Bun.sleep(250);
        return new Response("late");
      }
      return new Response("missing", { status: 404 });
    },
  });
  try {
    const base = `http://127.0.0.1:${server.port}`;
    // Default mode blocks loopback even on explicit URL.
    await expect(pinnedFetch(`${base}/ok`)).rejects.toThrow(SsrfError);
    const ok = await pinnedFetch(`${base}/ok`, {}, { allowLoopback: true });
    expect(ok.status).toBe(200);
    expect(await ok.json()).toEqual({ hello: "world" });

    const redirected = await pinnedFetch(`${base}/redir-ok`, {}, { allowLoopback: true });
    expect(await redirected.json()).toEqual({ hello: "world" });
    await expect(pinnedFetch(`${base}/redir-bad`, {}, { allowLoopback: true })).rejects.toThrow(SsrfError);

    await expect(pinnedFetch(`${base}/big`, {}, { allowLoopback: true, maxBytes: 64 })).rejects.toThrow(/response_too_large/);
    await expect(pinnedFetch(`${base}/slow`, {}, { allowLoopback: true, timeoutMs: 30 })).rejects.toMatchObject({ name: "AbortError" });

    // Custom resolver mapping a hostname to loopback works with allowLoopback test mode.
    let resolvedHost = "";
    const viaResolver = await pinnedFetch(`http://pinned.test:${server.port}/ok`, {}, {
      allowLoopback: true,
      allowPorts: [server.port],
      resolver: async (host) => {
        resolvedHost = host;
        return [{ address: "127.0.0.1", family: 4 }];
      },
    });
    expect(resolvedHost).toBe("pinned.test");
    expect(await viaResolver.json()).toEqual({ hello: "world" });
  } finally {
    await server.stop(true);
  }
});
