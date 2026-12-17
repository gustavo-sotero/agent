import { HttpError } from "../shared/http";
import { canonicalJson } from "../policy/approvals";

export const MAX_POINTER_LENGTH = 128;
export const MAX_POINTERS = 16;

export interface PointerCondition {
  pointer: string;
  equals?: unknown;
  exists?: boolean;
  contains?: string;
}

export interface WebhookFilter {
  event_type?: string | string[];
  pointers?: PointerCondition[];
}

function validation(message: string): HttpError {
  return new HttpError(422, "validation_error", message);
}

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return Boolean(value) && typeof value === "object" && !Array.isArray(value);
}

export function normalizeFilter(input: unknown): WebhookFilter {
  if (!isPlainObject(input)) throw validation("filter must be a JSON object");
  for (const key of Object.keys(input)) {
    if (key !== "event_type" && key !== "pointers") {
      throw validation(`filter has unsupported field "${key}"`);
    }
  }
  const out: WebhookFilter = {};
  if (input.event_type !== undefined) {
    if (typeof input.event_type === "string") {
      if (input.event_type.trim() === "" || input.event_type.length > 128) throw validation("filter.event_type is invalid");
      out.event_type = input.event_type;
    } else if (Array.isArray(input.event_type)) {
      if (input.event_type.length === 0 || input.event_type.length > MAX_POINTERS) {
        throw validation("filter.event_type array has invalid length");
      }
      const types: string[] = [];
      for (const item of input.event_type) {
        if (typeof item !== "string" || item.trim() === "" || item.length > 128) {
          throw validation("filter.event_type entries must be non-empty strings");
        }
        types.push(item);
      }
      out.event_type = types;
    } else {
      throw validation("filter.event_type must be a string or array of strings");
    }
  }
  if (input.pointers !== undefined) {
    if (!Array.isArray(input.pointers)) throw validation("filter.pointers must be an array");
    if (input.pointers.length > MAX_POINTERS) throw validation(`filter.pointers allows at most ${MAX_POINTERS} entries`);
    const pointers: PointerCondition[] = [];
    for (const raw of input.pointers) {
      if (!isPlainObject(raw)) throw validation("filter pointer condition must be an object");
      for (const key of Object.keys(raw)) {
        if (!["pointer", "equals", "exists", "contains"].includes(key)) {
          throw validation(`filter pointer has unsupported field "${key}"`);
        }
      }
      if (typeof raw.pointer !== "string" || !raw.pointer.startsWith("/")) {
        throw validation(`filter pointer must start with "/"`);
      }
      if (raw.pointer.length > MAX_POINTER_LENGTH) {
        throw validation(`filter pointer exceeds ${MAX_POINTER_LENGTH} characters`);
      }
      const cond: PointerCondition = { pointer: raw.pointer };
      if (raw.exists !== undefined && typeof raw.exists !== "boolean") throw validation("pointer.exists must be boolean");
      if (raw.exists !== undefined) cond.exists = raw.exists;
      if (raw.equals !== undefined) cond.equals = raw.equals;
      if (raw.contains !== undefined) {
        if (typeof raw.contains !== "string") throw validation("pointer.contains must be a string");
        cond.contains = raw.contains;
      }
      if (cond.equals === undefined && cond.exists === undefined && cond.contains === undefined) {
        cond.exists = true;
      }
      pointers.push(cond);
    }
    out.pointers = pointers;
  }
  return out;
}

export function resolveJsonPointer(doc: unknown, pointer: string): { found: boolean; value?: unknown } {
  if (pointer === "") return { found: true, value: doc };
  if (typeof pointer !== "string" || !pointer.startsWith("/")) return { found: false };
  let current: any = doc;
  for (const rawToken of pointer.slice(1).split("/")) {
    let token: string;
    try {
      token = decodeURIComponent(rawToken).replace(/~1/g, "/").replace(/~0/g, "~");
    } catch {
      token = rawToken.replace(/~1/g, "/").replace(/~0/g, "~");
    }
    if (current === null || current === undefined) return { found: false };
    if (Array.isArray(current)) {
      if (!/^(0|[1-9]\d*)$/.test(token)) return { found: false };
      const idx = Number(token);
      if (idx >= current.length) return { found: false };
      current = current[idx];
    } else if (typeof current === "object") {
      if (!Object.prototype.hasOwnProperty.call(current, token)) return { found: false };
      current = (current as Record<string, unknown>)[token];
    } else {
      return { found: false };
    }
  }
  return { found: true, value: current };
}

function valuesEqual(a: unknown, b: unknown): boolean {
  try {
    return canonicalJson(a) === canonicalJson(b);
  } catch {
    return a === b;
  }
}

export function matchesFilter(filter: WebhookFilter | null | undefined, payload: unknown): boolean {
  if (!filter) return true;
  if (!isPlainObject(payload)) return false;
  if (filter.event_type !== undefined) {
    const raw = (payload as any).event_type ?? (payload as any).eventType;
    if (typeof raw !== "string") return false;
    const expected = filter.event_type;
    if (typeof expected === "string") {
      if (raw !== expected) return false;
    } else if (!expected.includes(raw)) {
      return false;
    }
  }
  if (filter.pointers) {
    for (const cond of filter.pointers) {
      const res = resolveJsonPointer(payload, cond.pointer);
      if (cond.exists !== undefined && res.found !== cond.exists) return false;
      if (!res.found && cond.equals !== undefined) return false;
      if (cond.equals !== undefined && !valuesEqual(res.value, cond.equals)) return false;
      if (cond.contains !== undefined) {
        if (typeof res.value !== "string" || !res.value.includes(cond.contains)) return false;
      }
    }
  }
  return true;
}
