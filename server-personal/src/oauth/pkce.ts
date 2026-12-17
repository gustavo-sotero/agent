import { randomToken, sha256Hex } from "../shared/ids";

export interface PkcePair {
  verifier: string;
  challenge: string;
  method: "S256";
}

export function base64urlSha256(input: string): string {
  const digest = new Bun.CryptoHasher("sha256").update(input).digest();
  return Buffer.from(digest).toString("base64url");
}

export function generatePkce(): PkcePair {
  // 48 random bytes -> 64 base64url chars, within RFC 7636 43..128 range.
  const verifier = randomToken(48);
  return { verifier, challenge: base64urlSha256(verifier), method: "S256" };
}

export function verifyPkce(verifier: string, challenge: string): boolean {
  if (typeof verifier !== "string" || typeof challenge !== "string") return false;
  return base64urlSha256(verifier) === challenge;
}

export function pkceChallengeFor(verifier: string): string {
  return base64urlSha256(verifier);
}

export function hashOAuthState(state: string): string {
  return sha256Hex(state);
}
