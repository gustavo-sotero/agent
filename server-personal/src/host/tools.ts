import { existsSync } from "node:fs";

export interface HostToolReadiness {
  ffmpeg: boolean;
  tesseract: boolean;
  pdftotext: boolean;
  pdftoppm: boolean;
  whisper: boolean;
}

export interface HostToolDeps {
  which?: (bin: string) => string | null | undefined | boolean;
  env?: Record<string, string | undefined>;
}

export function hostToolBins(env: Record<string, string | undefined> = process.env): Record<keyof HostToolReadiness, string> {
  return {
    ffmpeg: env.FFMPEG_BIN?.trim() || "ffmpeg",
    tesseract: env.OCR_BIN?.trim() || "tesseract",
    pdftotext: env.PDFTOTEXT_BIN?.trim() || "pdftotext",
    pdftoppm: env.PDFTOPPM_BIN?.trim() || "pdftoppm",
    whisper: env.WHISPER_BIN?.trim() || "whisper",
  };
}

let cachedDefaults: { key: string; readiness: HostToolReadiness } | null = null;

function hasBinary(which: NonNullable<HostToolDeps["which"]>, bin: string): boolean {
  try {
    if (which(bin)) return true;
  } catch {
    // fall through to absolute-path check
  }
  return /[\\/]/.test(bin) && existsSync(bin);
}

/** Readiness booleans only — never expose resolved binary paths or environment values externally. */
export function detectHostTools(deps: HostToolDeps = {}): HostToolReadiness {
  const env = deps.env ?? process.env;
  const bins = hostToolBins(env);
  if (!deps.which) {
    const key = JSON.stringify(bins);
    if (cachedDefaults && cachedDefaults.key === key) return { ...cachedDefaults.readiness };
    const readiness: HostToolReadiness = {
      ffmpeg: Boolean(Bun.which(bins.ffmpeg) || (bins.ffmpeg.includes("/") && existsSync(bins.ffmpeg))),
      tesseract: Boolean(Bun.which(bins.tesseract) || (bins.tesseract.includes("/") && existsSync(bins.tesseract))),
      pdftotext: Boolean(Bun.which(bins.pdftotext) || (bins.pdftotext.includes("/") && existsSync(bins.pdftotext))),
      pdftoppm: Boolean(Bun.which(bins.pdftoppm) || (bins.pdftoppm.includes("/") && existsSync(bins.pdftoppm))),
      whisper: Boolean(Bun.which(bins.whisper) || (bins.whisper.includes("/") && existsSync(bins.whisper))),
    };
    cachedDefaults = { key, readiness };
    return { ...readiness };
  }
  const which = deps.which;
  return {
    ffmpeg: hasBinary(which, bins.ffmpeg),
    tesseract: hasBinary(which, bins.tesseract),
    pdftotext: hasBinary(which, bins.pdftotext),
    pdftoppm: hasBinary(which, bins.pdftoppm),
    whisper: hasBinary(which, bins.whisper),
  };
}
