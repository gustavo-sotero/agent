import { pinnedFetch } from "../net/pinnedFetch";

export interface ServiceAccount {
  client_email: string;
  private_key: string;
  project_id: string;
}

export interface FcmTokenProvider {
  getAccessToken(nowMs: number): Promise<string>;
  /** Drops any cached token (used when FCM rejects it with 401/403). */
  invalidate?(): void;
}

export interface ServiceAccountTokenProviderDeps {
  fetchImpl?: typeof fetch;
  tokenUrl?: string;
  now?: () => number;
  timeoutMs?: number;
}

export const DEFAULT_FCM_TOKEN_URL = "https://oauth2.googleapis.com/token";
const FCM_SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
const TOKEN_REFRESH_SKEW_MS = 60_000;
const MIN_RSA_MODULUS_BYTES = 256; // 2048-bit minimum

export class FcmAuthError extends Error {
  readonly code = "fcm_auth_failed";
  constructor(message = "fcm_auth_failed") {
    super(message);
    this.name = "FcmAuthError";
  }
}

interface DerElement {
  tag: number;
  contentStart: number;
  contentEnd: number;
  next: number;
}

function readDer(buf: Buffer, offset: number): DerElement {
  if (offset >= buf.length) throw new Error("truncated DER");
  const tag = buf[offset];
  let pos = offset + 1;
  if (pos >= buf.length) throw new Error("truncated DER");
  let len = buf[pos++];
  if (len & 0x80) {
    const count = len & 0x7f;
    if (count === 0 || count > 4 || pos + count > buf.length) throw new Error("invalid DER length");
    len = 0;
    for (let i = 0; i < count; i++) len = (len << 8) | buf[pos++];
  }
  const contentStart = pos;
  const contentEnd = pos + len;
  if (contentEnd > buf.length) throw new Error("truncated DER");
  return { tag, contentStart, contentEnd, next: contentEnd };
}

function derChildren(buf: Buffer, el: DerElement): DerElement[] {
  const out: DerElement[] = [];
  let pos = el.contentStart;
  while (pos < el.contentEnd) {
    const child = readDer(buf, pos);
    if (child.next > el.contentEnd) throw new Error("invalid DER nesting");
    out.push(child);
    pos = child.next;
  }
  return out;
}

function assertStrongPkcs8Rsa(der: Buffer): void {
  // PKCS#8 PrivateKeyInfo ::= SEQUENCE { version, AlgorithmIdentifier, privateKey OCTET STRING }
  const top = readDer(der, 0);
  if (top.tag !== 0x30 || top.next !== der.length) throw new Error("private key is not valid PKCS#8 DER");
  const kids = derChildren(der, top);
  if (kids.length < 3 || kids[2].tag !== 0x04) throw new Error("private key is not valid PKCS#8 DER");
  const rsa = der.slice(kids[2].contentStart, kids[2].contentEnd);
  const seq = readDer(rsa, 0);
  if (seq.tag !== 0x30 || seq.next !== rsa.length) throw new Error("private key is not RSA");
  const fields = derChildren(rsa, seq);
  if (fields.length < 3 || fields[1].tag !== 0x02) throw new Error("private key is not RSA");
  let modulus = rsa.slice(fields[1].contentStart, fields[1].contentEnd);
  if (modulus.length > 0 && modulus[0] === 0) modulus = modulus.subarray(1);
  if (modulus.length < MIN_RSA_MODULUS_BYTES) {
    throw new Error("RSA private key must be at least 2048 bits");
  }
}

function normalizePrivateKey(raw: string): string {
  return raw.replace(/\\n/g, "\n").trim();
}

/** Decodes a PKCS#8 PEM RSA private key after rejecting weak or malformed material. */
export function decodeServiceAccountPrivateKey(pem: string): Buffer {
  const normalized = normalizePrivateKey(pem);
  const match = normalized.match(/^-----BEGIN PRIVATE KEY-----\s*([\s\S]+?)\s*-----END PRIVATE KEY-----$/);
  if (!match) throw new Error("private_key must be a PKCS#8 PEM private key");
  const body = match[1].replace(/\s+/g, "");
  if (!body || !/^[A-Za-z0-9+/]+={0,2}$/.test(body) || body.length % 4 !== 0) {
    throw new Error("private_key is not valid base64 PEM");
  }
  const der = Buffer.from(body, "base64");
  assertStrongPkcs8Rsa(der);
  return der;
}

export function parseServiceAccount(json: string): ServiceAccount {
  let parsed: unknown;
  try {
    parsed = JSON.parse(json);
  } catch {
    throw new Error("invalid JSON");
  }
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    throw new Error("service account must be a JSON object");
  }
  const record = parsed as Record<string, unknown>;
  const clientEmail = typeof record.client_email === "string" ? record.client_email.trim() : "";
  const projectId = typeof record.project_id === "string" ? record.project_id.trim() : "";
  const privateKey = typeof record.private_key === "string" ? normalizePrivateKey(record.private_key) : "";
  if (!clientEmail) throw new Error("client_email is required");
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(clientEmail)) throw new Error("client_email is invalid");
  if (!projectId) throw new Error("project_id is required");
  if (!privateKey) throw new Error("private_key is required");
  decodeServiceAccountPrivateKey(privateKey);
  return { client_email: clientEmail, private_key: privateKey, project_id: projectId };
}

function base64Url(input: string | Uint8Array): string {
  return Buffer.from(input).toString("base64url");
}

export function createServiceAccountTokenProvider(
  account: ServiceAccount,
  deps: ServiceAccountTokenProviderDeps = {},
): FcmTokenProvider {
  const tokenUrl = deps.tokenUrl ?? DEFAULT_FCM_TOKEN_URL;
  const fetchFn = deps.fetchImpl ?? pinnedFetch;
  const clock = deps.now ?? (() => Date.now());
  const timeoutMs = Math.max(1, deps.timeoutMs ?? 10_000);
  let cached: { token: string; expiresAtMs: number } | null = null;
  let pending: Promise<string> | null = null;
  let generation = 0;

  async function fetchToken(nowMs: number, startedGeneration: number): Promise<string> {
    let key: CryptoKey;
    try {
      const der = decodeServiceAccountPrivateKey(account.private_key);
      key = await crypto.subtle.importKey(
        "pkcs8",
        der,
        { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
        false,
        ["sign"],
      );
    } catch {
      throw new FcmAuthError();
    }
    const iat = Math.floor(nowMs / 1000);
    const header = base64Url(JSON.stringify({ alg: "RS256", typ: "JWT" }));
    const payload = base64Url(
      JSON.stringify({
        iss: account.client_email,
        scope: FCM_SCOPE,
        aud: tokenUrl,
        iat,
        exp: iat + 3600,
      }),
    );
    const signingInput = `${header}.${payload}`;
    let assertion: string;
    try {
      const signature = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(signingInput));
      assertion = `${signingInput}.${base64Url(new Uint8Array(signature))}`;
    } catch {
      throw new FcmAuthError();
    }
    const form = new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion,
    });
    const controller = new AbortController();
    let timer: ReturnType<typeof setTimeout> | undefined;
    const timeout = new Promise<never>((_, reject) => {
      timer = setTimeout(() => {
        controller.abort();
        reject(new Error("fcm_token_timeout"));
      }, timeoutMs);
    });
    let res: Response;
    try {
      res = await Promise.race([
        fetchFn(tokenUrl, {
          method: "POST",
          headers: { "content-type": "application/x-www-form-urlencoded" },
          body: form.toString(),
          signal: controller.signal,
        }),
        timeout,
      ]);
    } catch {
      if (timer) clearTimeout(timer);
      throw new FcmAuthError();
    }
    if (!res.ok) {
      if (timer) clearTimeout(timer);
      throw new FcmAuthError();
    }
    let body: any;
    try {
      // Keep the same deadline through the response body read so a stalled token
      // response cannot wedge the shared in-flight promise forever.
      body = await Promise.race([res.json(), timeout]);
    } catch {
      if (timer) clearTimeout(timer);
      throw new FcmAuthError();
    }
    if (timer) clearTimeout(timer);
    const token = typeof body?.access_token === "string" ? body.access_token.trim() : "";
    const expiresIn = Number(body?.expires_in);
    if (!token || !Number.isFinite(expiresIn) || expiresIn <= 0) throw new FcmAuthError();
    if (startedGeneration === generation) {
      cached = { token, expiresAtMs: nowMs + expiresIn * 1000 };
    }
    return token;
  }

  return {
    async getAccessToken(nowMs: number = clock()): Promise<string> {
      if (cached && nowMs < cached.expiresAtMs - TOKEN_REFRESH_SKEW_MS) return cached.token;
      if (pending) return pending;
      const request = fetchToken(nowMs, generation).finally(() => {
        if (pending === request) pending = null;
      });
      pending = request;
      return request;
    },
    invalidate(): void {
      generation += 1;
      cached = null;
      pending = null;
    },
  };
}
