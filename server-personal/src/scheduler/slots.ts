export type ScheduleKind = "daily" | "weekly" | "at" | "interval";

export interface NormalizedSchedule {
  kind: ScheduleKind;
  spec: string;
  hour?: number;
  minute?: number;
  days?: number[];
  atMs?: number;
  intervalMinutes?: number;
}

export interface WeeklyParts {
  days: number[]; // 1 = Monday .. 7 = Sunday
  hour: number;
  minute: number;
}

const DAY_NAMES = ["MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN"];
export const MISSED_SLOT_THRESHOLD_MS = 10 * 60 * 1000;

export function parseClock(text: string): { hour: number; minute: number } | null {
  const m = /^([01]?\d|2[0-3]):([0-5]\d)$/.exec(text.trim());
  if (!m) return null;
  return { hour: Number(m[1]), minute: Number(m[2]) };
}

export function formatClock(hour: number, minute: number): string {
  return `${String(hour).padStart(2, "0")}:${String(minute).padStart(2, "0")}`;
}

export function parseWeekly(spec: string): WeeklyParts | null {
  const trimmed = spec.trim();
  const space = trimmed.search(/\s/);
  if (space < 0) return null;
  const dayText = trimmed.slice(0, space);
  const clockText = trimmed.slice(space + 1).trim();
  const clock = parseClock(clockText);
  if (!clock) return null;
  const days = new Set<number>();
  for (const raw of dayText.split(",")) {
    const prefix = raw.trim().toUpperCase().slice(0, 3);
    const idx = DAY_NAMES.indexOf(prefix);
    if (idx < 0) return null;
    days.add(idx + 1);
  }
  if (days.size === 0) return null;
  return { days: [...days].sort((a, b) => a - b), hour: clock.hour, minute: clock.minute };
}

function parseAtSpec(spec: string): number | null {
  const trimmed = spec.trim();
  if (/^\d{10,}$/.test(trimmed)) {
    const n = Number(trimmed);
    return Number.isSafeInteger(n) ? n : null;
  }
  // Treat a naive ISO date-time as UTC so slots are deterministic across hosts.
  const hasZone = /(?:Z|[+-]\d{2}:?\d{2})$/i.test(trimmed);
  const iso = hasZone ? trimmed : `${trimmed}Z`;
  const ms = Date.parse(iso);
  return Number.isFinite(ms) ? ms : null;
}

function scheduleFromParts(kind: ScheduleKind, spec: string, raw: any): NormalizedSchedule {
  if (kind === "daily") {
    const clock = parseClock(spec);
    if (!clock) throw new Error("daily schedule spec must be HH:MM (00:00-23:59)");
    return { kind, spec: formatClock(clock.hour, clock.minute), hour: clock.hour, minute: clock.minute };
  }
  if (kind === "weekly") {
    const parts = parseWeekly(spec);
    if (!parts) throw new Error("weekly schedule spec must be e.g. 'MON,WED 07:30'");
    return {
      kind,
      spec: `${parts.days.map((d) => DAY_NAMES[d - 1]).join(",")} ${formatClock(parts.hour, parts.minute)}`,
      days: parts.days,
      hour: parts.hour,
      minute: parts.minute,
    };
  }
  if (kind === "at") {
    const atMs = parseAtSpec(spec);
    if (atMs === null) throw new Error("at schedule spec must be an ISO date-time or epoch milliseconds");
    return { kind, spec: trimmedSpec(spec), atMs };
  }
  if (kind === "interval") {
    if (!/^\d+$/.test(spec.trim())) throw new Error("interval schedule spec must be whole minutes");
    const minutes = Number(spec.trim());
    if (!Number.isSafeInteger(minutes) || minutes < 1) throw new Error("interval schedule minutes must be >= 1");
    return { kind, spec: String(minutes), intervalMinutes: minutes };
  }
  throw new Error(`Unsupported schedule kind: ${String(raw)}`);
}

function trimmedSpec(spec: string): string {
  return spec.trim();
}

function normalizeKind(raw: unknown): ScheduleKind {
  const kind = typeof raw === "string" ? raw.trim().toLowerCase() : "daily";
  if (kind === "daily" || kind === "weekly" || kind === "at" || kind === "interval") return kind;
  if (kind === "once" || kind === "time") return "at";
  if (kind === "every") return "interval";
  throw new Error(`Unsupported schedule kind: ${String(raw)}`);
}

/**
 * Accepts the app's schedule shape ({kind,spec} with daily/weekly/at/interval) or a bare
 * spec string (HH:MM, "MON 07:30", ISO date-time or interval minutes).
 */
export function normalizeSchedule(input: unknown): NormalizedSchedule {
  if (typeof input === "string") {
    const text = input.trim();
    if (!text) throw new Error("schedule is required");
    if (/^\d{1,2}:\d{2}$/.test(text)) return scheduleFromParts("daily", text, input);
    if (/^[A-Za-z]{3}(,[A-Za-z]{3})*\s+\d{1,2}:\d{2}$/.test(text)) {
      return scheduleFromParts("weekly", text, input);
    }
    if (/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/.test(text)) return scheduleFromParts("at", text, input);
    if (/^\d{12,}$/.test(text)) return scheduleFromParts("at", text, input);
    if (/^\d+$/.test(text)) return scheduleFromParts("interval", text, input);
    throw new Error("schedule string is not recognized");
  }
  if (!input || typeof input !== "object" || Array.isArray(input)) {
    throw new Error("schedule is required");
  }
  const obj = input as Record<string, any>;
  const kind = normalizeKind(obj.kind ?? obj.type);
  let spec: string | undefined;
  if (kind === "daily") {
    if (typeof obj.spec === "string" && obj.spec.trim()) spec = obj.spec;
    else if (obj.hour !== undefined || obj.at !== undefined || obj.time !== undefined) {
      if (typeof obj.at === "string") spec = obj.at;
      else if (typeof obj.time === "string") spec = obj.time;
      else spec = formatClock(Number(obj.hour), Number(obj.minute ?? 0));
    }
  } else if (kind === "weekly") {
    if (typeof obj.spec === "string" && obj.spec.trim()) spec = obj.spec;
    else if (Array.isArray(obj.days)) {
      const dayNames = obj.days.map((d: any) => {
        if (typeof d === "number") return DAY_NAMES[Math.max(1, Math.min(7, Math.trunc(d))) - 1];
        const prefix = String(d).trim().toUpperCase().slice(0, 3);
        if (!DAY_NAMES.includes(prefix)) throw new Error("weekly schedule has an invalid day");
        return prefix;
      });
      const time = typeof obj.at === "string" ? obj.at : typeof obj.time === "string" ? obj.time : formatClock(Number(obj.hour), Number(obj.minute ?? 0));
      spec = `${dayNames.join(",")} ${time}`;
    }
  } else if (kind === "at") {
    const value = obj.spec ?? obj.at ?? obj.atMs ?? obj.when;
    if (value !== undefined && value !== null) spec = String(value);
  } else if (kind === "interval") {
    const value = obj.spec ?? obj.everyMinutes ?? obj.minutes ?? obj.every;
    if (value !== undefined && value !== null) spec = String(value);
  }
  if (spec === undefined) throw new Error(`schedule spec is required for ${kind}`);
  return scheduleFromParts(kind, spec, input);
}

function isoDayFromUtc(date: Date): number {
  const js = date.getUTCDay(); // 0 = Sunday
  return js === 0 ? 7 : js;
}

function utcAt(base: Date, dayOffset: number, hour: number, minute: number): number {
  return Date.UTC(base.getUTCFullYear(), base.getUTCMonth(), base.getUTCDate() + dayOffset, hour, minute, 0, 0);
}

/** Latest slot at or before now; a single slot even if many periods were missed. */
export function latestDueSlot(schedule: NormalizedSchedule, nowMs: number, createdAtMs?: number): number | null {
  if (schedule.kind === "at") {
    return schedule.atMs !== undefined && schedule.atMs <= nowMs ? schedule.atMs : null;
  }
  if (schedule.kind === "daily") {
    const base = new Date(nowMs);
    let candidate = utcAt(base, 0, schedule.hour ?? 0, schedule.minute ?? 0);
    if (candidate > nowMs) candidate = utcAt(base, -1, schedule.hour ?? 0, schedule.minute ?? 0);
    return candidate;
  }
  if (schedule.kind === "weekly") {
    const base = new Date(nowMs);
    const days = schedule.days ?? [];
    for (let offset = 0; offset <= 7; offset++) {
      const candidateDate = new Date(Date.UTC(base.getUTCFullYear(), base.getUTCMonth(), base.getUTCDate() - offset));
      const candidate = utcAt(base, -offset, schedule.hour ?? 0, schedule.minute ?? 0);
      if (candidate <= nowMs && days.includes(isoDayFromUtc(candidateDate))) return candidate;
    }
    return null;
  }
  if (schedule.kind === "interval") {
    const anchor = createdAtMs ?? 0;
    const intervalMs = (schedule.intervalMinutes ?? 1) * 60_000;
    if (nowMs < anchor + intervalMs) return null;
    return anchor + Math.floor((nowMs - anchor) / intervalMs) * intervalMs;
  }
  return null;
}

/** First slot strictly after `afterMs` (used for schedule metadata). */
export function nextSlotAfter(schedule: NormalizedSchedule, afterMs: number, createdAtMs?: number): number | null {
  if (schedule.kind === "at") {
    return schedule.atMs !== undefined && schedule.atMs > afterMs ? schedule.atMs : null;
  }
  if (schedule.kind === "daily") {
    const base = new Date(afterMs);
    let candidate = utcAt(base, 0, schedule.hour ?? 0, schedule.minute ?? 0);
    if (candidate <= afterMs) candidate = utcAt(base, 1, schedule.hour ?? 0, schedule.minute ?? 0);
    return candidate;
  }
  if (schedule.kind === "weekly") {
    const base = new Date(afterMs);
    const days = schedule.days ?? [];
    for (let offset = 0; offset <= 7; offset++) {
      const candidate = utcAt(base, offset, schedule.hour ?? 0, schedule.minute ?? 0);
      const candidateDate = new Date(Date.UTC(base.getUTCFullYear(), base.getUTCMonth(), base.getUTCDate() + offset));
      if (candidate > afterMs && days.includes(isoDayFromUtc(candidateDate))) return candidate;
    }
    return null;
  }
  if (schedule.kind === "interval") {
    const anchor = createdAtMs ?? 0;
    const intervalMs = (schedule.intervalMinutes ?? 1) * 60_000;
    if (afterMs < anchor) return anchor + intervalMs;
    return anchor + (Math.floor((afterMs - anchor) / intervalMs) + 1) * intervalMs;
  }
  return null;
}

export function formatSlot(slotMs: number): string {
  return new Date(slotMs).toISOString();
}

export function isMissedSlot(slotMs: number, nowMs: number, thresholdMs = MISSED_SLOT_THRESHOLD_MS): boolean {
  return nowMs - slotMs > thresholdMs;
}

export function parseStoredSchedule(json: string): NormalizedSchedule {
  let raw: any;
  try {
    raw = JSON.parse(json);
  } catch {
    throw new Error("stored schedule is not valid JSON");
  }
  if (raw && typeof raw === "object" && typeof raw.kind === "string" && typeof raw.spec === "string") {
    return normalizeSchedule(raw);
  }
  return normalizeSchedule(raw);
}
