FROM oven/bun:1.4.5

WORKDIR /app

COPY package.json tsconfig.json ./
COPY src ./src

RUN apt-get update \
    && apt-get install -y --no-install-recommends bubblewrap chromium ca-certificates ffmpeg tesseract-ocr tesseract-ocr-eng poppler-utils iproute2 \
    && rm -rf /var/lib/apt/lists/*

RUN mkdir -p /data /data/files && chown -R bun:bun /data

USER bun

# Sandboxing notes: agent-host runs as non-root bun in a separate compose service with
# its own private agent-host-data volume (no server DB/key files), shared agent-files at
# /data/files, no capabilities, no-new-privileges, read-only root and a tmpfs /tmp.
# Every host job that runs user code launches through bubblewrap (`bwrap`) with
# --unshare-all (mount/PID/user/net namespaces), read-only runtime binds, a private
# workspace and only declared job files under /data/files/<jobId>; no unsandboxed fallback.
# Missing bwrap fails closed with `host_sandbox_unavailable`.

ENV NODE_ENV=production \
    DATA_DIR=/data \
    PORT=8080 \
    CHROMIUM_BIN=/usr/bin/chromium

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD bun -e "fetch('http://127.0.0.1:8080/health').then(r => process.exit(r.ok ? 0 : 1)).catch(() => process.exit(1))"

CMD ["bun", "run", "src/server/main.ts"]
