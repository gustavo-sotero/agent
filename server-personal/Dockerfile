FROM oven/bun:1.4.5

WORKDIR /app

COPY package.json tsconfig.json ./
COPY src ./src

RUN mkdir -p /data && chown -R bun:bun /data

USER bun

ENV NODE_ENV=production \
    DATA_DIR=/data \
    PORT=8080

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD bun -e "fetch('http://127.0.0.1:8080/health').then(r => process.exit(r.ok ? 0 : 1)).catch(() => process.exit(1))"

CMD ["bun", "run", "src/server/main.ts"]
