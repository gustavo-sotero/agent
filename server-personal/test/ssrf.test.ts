import { expect, test } from "bun:test";
import {
  SsrfError,
  assertSafeHttpUrl,
  assertSafeHttpUrlSync,
  assertSafeResolvedAddress,
  revalidateRedirect,
} from "../src/security/ssrf";

test("SSRF vectors: private/loopback/link-local/metadata/multicast IPv4+IPv6, userinfo, schemes and ports", () => {
  const blocked = [
    "http://localhost/",
    "http://LOCALHOST./",
    "http://sub.localhost/",
    "http://127.0.0.1/",
    "http://127.8.9.10/",
    "http://10.1.2.3/",
    "http://172.16.0.1/",
    "http://172.31.255.255/",
    "http://192.168.1.1/",
    "http://169.254.169.254/latest/meta-data/",
    "http://metadata.google.internal/",
    "http://metadata/",
    "http://224.0.0.1/",
    "http://[::1]/",
    "http://[::]/",
    "http://[fe80::1]/",
    "http://[fc00::1]/",
    "http://[fd00::1]/",
    "http://[ff02::1]/",
    "http://[::ffff:127.0.0.1]/",
    "http://[::ffff:169.254.169.254]/",
    "http://[::ffff:7f00:1]/",
    "http://[::7f00:1]/",
    "http://[2002:7f00:1::]/",
    "http://[2002:a9fe:a9fe::]/",
    "http://[fec0::1]/",
    "http://[2001::1]/",
    "http://[2001:db8::1]/",
    "http://user:pass@example.com/",
    "http://user@example.com/",
    "file:///etc/passwd",
    "ftp://example.com/file",
    "gopher://example.com/",
    "javascript:alert(1)",
    "http://example.com:8080/",
    "https://example.com:8443/",
    "https://example.com:22/",
    "http://2130706433/",
    "http://0x7f000001/",
  ];
  for (const url of blocked) {
    expect(() => assertSafeHttpUrlSync(url)).toThrow(SsrfError);
  }
  // Allowed public defaults on 80/443, explicit extra port, and loopback in test mode.
  expect(assertSafeHttpUrlSync("https://example.com/path").port).toBe("");
  expect(assertSafeHttpUrlSync("http://example.com/").port).toBe("");
  expect(assertSafeHttpUrlSync("http://example.com:8080/", { allowPorts: [8080] }).port).toBe("8080");
  expect(assertSafeHttpUrlSync("http://127.0.0.1:9999/x", { allowLoopback: true }).hostname).toBe("127.0.0.1");
  expect(() => assertSafeHttpUrlSync("http://10.0.0.1/", { allowLoopback: true })).toThrow();
  // Public IPv6 (global unicast) and 6to4 with a public embedded IPv4 remain allowed.
  expect(assertSafeHttpUrlSync("https://[2606:4700:4700::1111]/").hostname).toBe("[2606:4700:4700::1111]");
  expect(assertSafeHttpUrlSync("https://[2002:0808:0808::]/").hostname).toBe("[2002:808:808::]");
});

test("SSRF DNS resolution rejects private answers, mixed answers and DNS rebinding re-checks", async () => {
  const lookupPrivate = async () => [{ address: "10.0.0.5", family: 4 }];
  const lookupMixed = async () => [
    { address: "93.184.216.34", family: 4 },
    { address: "127.0.0.1", family: 4 },
  ];
  const lookupPublic = async () => [{ address: "93.184.216.34", family: 4 }];
  const lookupV6Private = async () => [{ address: "fd00::1", family: 6 }];
  await expect(assertSafeHttpUrl("https://evil.example/", { lookup: lookupPrivate })).rejects.toThrow(SsrfError);
  await expect(assertSafeHttpUrl("https://mixed.example/", { lookup: lookupMixed })).rejects.toThrow(SsrfError);
  await expect(assertSafeHttpUrl("https://v6.example/", { lookup: lookupV6Private })).rejects.toThrow(SsrfError);
  await expect(assertSafeHttpUrl("https://public.example/", { lookup: lookupPublic })).resolves.toBeTruthy();
  // DNS rebinding: same hostname resolves public first then private on subsequent check.
  let flip = false;
  const rebindingLookup = async () => [{ address: flip ? "169.254.169.254" : "93.184.216.34", family: 4 }];
  await expect(assertSafeHttpUrl("https://rebind.example/", { lookup: rebindingLookup })).resolves.toBeTruthy();
  flip = true;
  await expect(assertSafeHttpUrl("https://rebind.example/", { lookup: rebindingLookup })).rejects.toThrow(SsrfError);
  expect(() => assertSafeResolvedAddress("192.168.1.5")).toThrow(SsrfError);
  expect(() => assertSafeResolvedAddress("93.184.216.34")).not.toThrow();
});

test("redirects are revalidated including http->file and public->private redirects", async () => {
  const lookupPublic = async () => [{ address: "93.184.216.34", family: 4 }];
  const lookupPrivate = async () => [{ address: "10.0.0.9", family: 4 }];
  await expect(
    revalidateRedirect("https://public.example/start", "https://public.example/next", { lookup: lookupPublic }),
  ).resolves.toBeTruthy();
  await expect(revalidateRedirect("https://public.example/start", "file:///etc/passwd", { lookup: lookupPublic })).rejects.toThrow(
    SsrfError,
  );
  await expect(
    revalidateRedirect("https://public.example/start", "http://169.254.169.254/latest/meta-data/", { lookup: lookupPublic }),
  ).rejects.toThrow(SsrfError);
  await expect(
    revalidateRedirect("https://public.example/start", "https://internal.example/", { lookup: lookupPrivate }),
  ).rejects.toThrow(SsrfError);
  await expect(
    revalidateRedirect("https://public.example/start", "https://public.example:8443/next", { lookup: lookupPublic }),
  ).rejects.toThrow(SsrfError);
});
