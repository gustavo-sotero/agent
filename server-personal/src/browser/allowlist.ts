import type { Config } from "../shared/config";
import { SsrfError, assertSafeHttpUrl, assertSafeHttpUrlSync, type SsrfOptions } from "../security/ssrf";
import { HttpError } from "../shared/http";

export interface SiteAllowOptions extends SsrfOptions {
  allowlist?: string[];
}

export function parseSiteUrl(site: string): URL {
  let url: URL;
  try {
    url = new URL(String(site ?? "").trim());
  } catch {
    throw new HttpError(422, "validation_error", "site must be a valid URL");
  }
  if (url.protocol !== "http:" && url.protocol !== "https:") {
    throw new HttpError(422, "validation_error", "site must use http or https");
  }
  if (url.username || url.password) throw new HttpError(422, "validation_error", "site must not contain credentials");
  return new URL(url.origin);
}

export function siteMatchesAllowlist(url: URL, allowlist: string[] | undefined): boolean {
  if (!allowlist || allowlist.length === 0) return true;
  const host = url.hostname.toLowerCase().replace(/\.+$/, "");
  for (const raw of allowlist) {
    const entry = raw.trim().toLowerCase();
    if (!entry) continue;
    if (entry === host || host.endsWith(`.${entry}`)) return true;
    if (entry.startsWith("*.")) {
      const suffix = entry.slice(1); // ".example.com"
      if (host.endsWith(suffix) && host.length > suffix.length) return true;
      continue;
    }
    if (entry.includes("://")) {
      try {
        const parsed = new URL(entry);
        if (parsed.hostname.toLowerCase().replace(/\.+$/, "") === host) return true;
      } catch {
        // ignore invalid allowlist entry
      }
    }
  }
  return false;
}

export function assertAllowedSiteSync(site: string, config?: Pick<Config, "browserSiteAllowlist">, opts: SiteAllowOptions = {}): URL {
  let url: URL;
  try {
    url = parseSiteUrl(site);
    assertSafeHttpUrlSync(url, opts);
  } catch (err) {
    if (err instanceof HttpError) throw err;
    if (err instanceof SsrfError) throw new HttpError(422, err.code, err.message);
    throw new HttpError(422, "validation_error", err instanceof Error ? err.message : "invalid site");
  }
  const allowlist = opts.allowlist ?? config?.browserSiteAllowlist ?? [];
  if (!siteMatchesAllowlist(url, allowlist)) {
    throw new HttpError(403, "site_not_allowed", "Site is not in the browser allowlist");
  }
  return url;
}

export async function assertAllowedSite(site: string, config?: Pick<Config, "browserSiteAllowlist">, opts: SiteAllowOptions = {}): Promise<URL> {
  let url: URL;
  try {
    url = parseSiteUrl(site);
    if (opts.lookup || opts.allowLoopback) {
      url = await assertSafeHttpUrl(url, opts);
    } else {
      url = assertSafeHttpUrlSync(url, opts) as URL;
    }
  } catch (err) {
    if (err instanceof HttpError) throw err;
    if (err instanceof SsrfError) throw new HttpError(422, err.code, err.message);
    throw new HttpError(422, "validation_error", err instanceof Error ? err.message : "invalid site");
  }
  const allowlist = opts.allowlist ?? config?.browserSiteAllowlist ?? [];
  if (!siteMatchesAllowlist(url, allowlist)) {
    throw new HttpError(403, "site_not_allowed", "Site is not in the browser allowlist");
  }
  return url;
}
