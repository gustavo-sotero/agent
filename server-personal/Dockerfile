FROM oven/bun:1.4.5

WORKDIR /app

COPY package.json tsconfig.json ./
COPY src ./src

RUN apt-get update \
    && apt-get install -y --no-install-recommends chromium ca-certificates ffmpeg tesseract-ocr tesseract-ocr-eng poppler-utils \
    && rm -rf /var/lib/apt/lists/*

RUN mkdir -p /data && chown -R bun:bun /data

USER bun

# Sandboxing notes: agent-host runs as non-root bun in a separate compose service with
# its own data volume (no server DB/key files), no capabilities, no-new-privileges,
# read-only root and a tmpfs /tmp. Job scripts run in per-job workspaces with an env
# allowlist and network preload guard; full OS-level filesystem isolation (seccomp/bubblewrap
# or a separate container per job) is a deployment decision and not enabled by default.

ENV NODE_ENV=production \
    DATA_DIR=/data \
    PORT=8080 \
    CHROMIUM_BIN=/usr/bin/chromium

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD bun -e "fetch('http://127.0.0.1:8080/health').then(r => process.exit(r.ok ? 0 : 1)).catch(() => process.exit(1))"

CMD ["bun", "run", "src/server/main.ts"]
