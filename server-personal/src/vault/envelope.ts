export class VaultValidationError extends Error {
  status: number;
  code: string;
  constructor(status: number, code: string, message: string) {
    super(message);
    this.name = "VaultValidationError";
    this.status = status;
    this.code = code;
  }
}

export interface VaultItemInput {
  id?: string;
  label: string;
  origin: string;
  ciphertext: string;
  nonce: string;
  algorithm: string;
  createdAt?: string;
}

export const VAULT_ALLOWED_KEYS = new Set(["id", "label", "origin", "ciphertext", "nonce", "algorithm", "createdAt"]);
export const VAULT_ALGORITHMS = new Set(["aes-256-gcm", "aes-256-gcm+hkdf", "xchacha20poly1305", "chacha20poly1305"]);

const PLAINTEXT_FIELD_RE =
  /^(password|passwd|pass|value|plaintext|plain|secret|token|api[_-]?key|apikey|code|cvv|cvc|pin|pan|card|card[_-]?number|account[_-]?number|iban|username|login|data|content|body|otp|totp|recovery[_-]?code|private[_-]?key)$/i;

export function assertNoPlaintextFields(input: unknown): void {
  if (!input || typeof input !== "object" || Array.isArray(input)) {
    throw new VaultValidationError(422, "validation_error", "Vault item must be a JSON object");
  }
  for (const key of Object.keys(input as Record<string, unknown>)) {
    if (PLAINTEXT_FIELD_RE.test(key)) {
      throw new VaultValidationError(422, "plaintext_field_rejected", `Vault items accept ciphertext only; field "${key}" is not allowed`);
    }
    if (!VAULT_ALLOWED_KEYS.has(key)) {
      throw new VaultValidationError(422, "validation_error", `Unsupported vault field "${key}"`);
    }
  }
}

export function validateVaultItemInput(input: unknown): VaultItemInput {
  assertNoPlaintextFields(input);
  const obj = input as Record<string, unknown>;
  for (const [key, value] of Object.entries(obj)) {
    if (value !== undefined && value !== null && typeof value !== "string") {
      throw new VaultValidationError(422, "validation_error", `Vault field "${key}" must be a string`);
    }
  }
  const label = typeof obj.label === "string" ? obj.label.trim() : "";
  const origin = typeof obj.origin === "string" ? obj.origin.trim() : "";
  if (label.length > 128) throw new VaultValidationError(422, "validation_error", "label is too long");
  if (origin.length > 512) throw new VaultValidationError(422, "validation_error", "origin is too long");
  const ciphertext = typeof obj.ciphertext === "string" ? obj.ciphertext.trim() : "";
  if (ciphertext.length < 16 || ciphertext.length > 131_072) {
    throw new VaultValidationError(422, "validation_error", "ciphertext must be a base64/base64url string between 16 and 131072 chars");
  }
  if (!/^[A-Za-z0-9+/_=-]+$/.test(ciphertext)) {
    throw new VaultValidationError(422, "validation_error", "ciphertext must be base64 or base64url encoded");
  }
  const nonce = typeof obj.nonce === "string" ? obj.nonce.trim() : "";
  if (nonce.length < 8 || nonce.length > 128 || !/^[A-Za-z0-9+/_=-]+$/.test(nonce)) {
    throw new VaultValidationError(422, "validation_error", "nonce must be base64/base64url encoded (8..128 chars)");
  }
  const algorithm = typeof obj.algorithm === "string" ? obj.algorithm.trim() : "";
  if (!VAULT_ALGORITHMS.has(algorithm)) {
    throw new VaultValidationError(422, "validation_error", "algorithm is not supported");
  }
  let id: string | undefined;
  if (obj.id !== undefined && obj.id !== null) {
    if (typeof obj.id !== "string" || !/^[A-Za-z0-9_.:-]{1,128}$/.test(obj.id)) {
      throw new VaultValidationError(422, "validation_error", "id is invalid");
    }
    id = obj.id;
  }
  let createdAt: string | undefined;
  if (obj.createdAt !== undefined && obj.createdAt !== null) {
    if (typeof obj.createdAt !== "string" || Number.isNaN(Date.parse(obj.createdAt))) {
      throw new VaultValidationError(422, "validation_error", "createdAt must be an ISO timestamp");
    }
    createdAt = obj.createdAt;
  }
  return { id, label, origin, ciphertext, nonce, algorithm, createdAt };
}
