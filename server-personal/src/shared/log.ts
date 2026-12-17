export type LogLevel = "debug" | "info" | "warn" | "error";

export interface LoggerOptions {
  canaries?: string[];
  sink?: (line: string) => void;
  service?: string;
  level?: LogLevel;
}

export interface Logger {
  debug(msg: string, fields?: Record<string, unknown>): void;
  info(msg: string, fields?: Record<string, unknown>): void;
  warn(msg: string, fields?: Record<string, unknown>): void;
  error(msg: string, fields?: Record<string, unknown>): void;
  child(fields: Record<string, unknown>): Logger;
}

const SECRET_KEY = /^(authorization|password|passwd|secret|token|api[-_]?key|signup[-_]?token|server[-_]?model[-_]?key|auto[-_]?review[-_]?key)$/i;
const LEVELS: Record<LogLevel, number> = { debug: 10, info: 20, warn: 30, error: 40 };

export function redactString(input: string, canaries: string[]): string {
  let out = input;
  const sorted = [...canaries].filter((c) => c.length > 0).sort((a, b) => b.length - a.length);
  for (const canary of sorted) {
    out = out.split(canary).join("[REDACTED]");
  }
  return out;
}

export function redactValue(value: unknown, canaries: string[], keyHint?: string): unknown {
  if (keyHint && SECRET_KEY.test(keyHint) && value !== null && value !== undefined && typeof value !== "object") {
    return "[REDACTED]";
  }
  if (typeof value === "string") return redactString(value, canaries);
  if (value instanceof Error) {
    return { name: value.name, message: redactString(value.message, canaries) };
  }
  if (Array.isArray(value)) return value.map((v) => redactValue(v, canaries));
  if (value && typeof value === "object") {
    const out: Record<string, unknown> = {};
    for (const [k, v] of Object.entries(value as Record<string, unknown>)) {
      out[k] = redactValue(v, canaries, k);
    }
    return out;
  }
  return value;
}

export function createLogger(opts: LoggerOptions = {}): Logger {
  const canaries = (opts.canaries ?? []).filter((v) => typeof v === "string" && v.length > 0);
  const sink = opts.sink ?? ((line: string) => process.stdout.write(line + "\n"));
  const service = opts.service ?? "agent-server";
  const minLevel = LEVELS[opts.level ?? "info"];

  function emit(level: LogLevel, msg: string, fields?: Record<string, unknown>, base?: Record<string, unknown>) {
    if (LEVELS[level] < minLevel) return;
    const merged: Record<string, unknown> = { ...base, ...fields };
    const entry: Record<string, unknown> = {
      time: new Date().toISOString(),
      level,
      service,
      msg: redactString(msg, canaries),
    };
    for (const [k, v] of Object.entries(merged)) {
      entry[k] = redactValue(v, canaries, k);
    }
    let line: string;
    try {
      line = JSON.stringify(entry);
    } catch {
      line = JSON.stringify({ time: entry.time, level, service, msg: entry.msg, error: "unserializable" });
    }
    // Final guard: never allow a canary to slip through serialization.
    line = redactString(line, canaries);
    sink(line);
  }

  function make(base?: Record<string, unknown>): Logger {
    return {
      debug: (msg, fields) => emit("debug", msg, fields, base),
      info: (msg, fields) => emit("info", msg, fields, base),
      warn: (msg, fields) => emit("warn", msg, fields, base),
      error: (msg, fields) => emit("error", msg, fields, base),
      child: (fields) => make({ ...base, ...fields }),
    };
  }
  return make();
}

export const log = createLogger();
