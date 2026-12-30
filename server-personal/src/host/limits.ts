/**
 * Single job limits table (plan §5.4 / VPS §9).
 * Every worker and queue check derives its limits from here.
 */
export interface JobLimits {
  timeoutMs: number;
  memoryMb: number;
  network?: "allowlist" | "none";
  outputMaxBytes?: number;
  maxResponseBytes?: number;
  contexts?: number;
  dailyQuota?: boolean;
  maxFileBytes?: number;
  maxUserBytes?: number;
}

export const JOB_LIMITS = {
  script: {
    timeoutMs: 60_000,
    memoryMb: 256,
    network: "allowlist",
    outputMaxBytes: 256 * 1024,
  },
  http: {
    timeoutMs: 30_000,
    memoryMb: 128,
    network: "allowlist",
    maxResponseBytes: 10 * 1024 * 1024,
    outputMaxBytes: 10 * 1024 * 1024,
  },
  browser: {
    timeoutMs: 120_000,
    memoryMb: 1024,
    contexts: 1,
  },
  agent: {
    timeoutMs: 15 * 60_000,
    memoryMb: 512,
    dailyQuota: true,
    outputMaxBytes: 256 * 1024,
  },
  transcode: {
    timeoutMs: 10 * 60_000,
    memoryMb: 2048,
  },
  ocr: {
    timeoutMs: 2 * 60_000,
    memoryMb: 512,
  },
  transcribe: {
    timeoutMs: 15 * 60_000,
    memoryMb: 2048,
  },
  index: {
    timeoutMs: 5 * 60_000,
    memoryMb: 512,
  },
  "library.ocr": {
    timeoutMs: 2 * 60_000,
    memoryMb: 512,
  },
  "library.transcribe": {
    timeoutMs: 15 * 60_000,
    memoryMb: 2048,
  },
  "meeting.transcribe": {
    timeoutMs: 15 * 60_000,
    memoryMb: 2048,
  },
  "monitor.run": {
    timeoutMs: 60_000,
    memoryMb: 256,
    outputMaxBytes: 256 * 1024,
  },
  "pageMonitor.run": {
    timeoutMs: 120_000,
    memoryMb: 1024,
    contexts: 1,
  },
  "vault.fill": {
    timeoutMs: 30_000,
    memoryMb: 1024,
    contexts: 1,
  },
  files: {
    timeoutMs: 0,
    memoryMb: 0,
    maxFileBytes: 500 * 1024 * 1024,
    maxUserBytes: 5 * 1024 * 1024 * 1024,
  },
} as const satisfies Record<string, JobLimits>;

export type JobKind = keyof typeof JOB_LIMITS;

export function isJobKind(kind: string): kind is JobKind {
  return Object.prototype.hasOwnProperty.call(JOB_LIMITS, kind);
}

export function getJobLimits(kind: string): JobLimits | null {
  if (!isJobKind(kind)) return null;
  return JOB_LIMITS[kind] as JobLimits;
}

export const FILE_LIMITS = JOB_LIMITS.files;
export const WORKER_KINDS = ["script", "http"] as const;

/**
 * Kinds accepted by POST /v1/jobs. Every entry has either a host worker or a dispatcher
 * implementation; limits rows such as transcode/files stay for file/feature checks but
 * are not runnable job kinds.
 */
export const IMPLEMENTED_JOB_KINDS = [
  "agent",
  "script",
  "http",
  "browser",
  "ocr",
  "transcribe",
  "index",
] as const;

/** Internal host-boundary kinds invoked by agent-server over signed internal requests only. */
export const HOST_INTERNAL_JOB_KINDS = [
  "library.ocr",
  "library.transcribe",
  "meeting.transcribe",
  "monitor.run",
  "pageMonitor.run",
  "vault.fill",
] as const;

export type ImplementedJobKind = (typeof IMPLEMENTED_JOB_KINDS)[number];

export function isImplementedJobKind(kind: string): kind is ImplementedJobKind {
  return (IMPLEMENTED_JOB_KINDS as readonly string[]).includes(kind);
}

// Compatibility aliases for callers that expect a generic limits name.
export const LIMITS = JOB_LIMITS;
export const getLimits = getJobLimits;
