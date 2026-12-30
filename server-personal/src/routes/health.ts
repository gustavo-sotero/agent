import type { Router } from "../shared/http";
import { jsonResponse } from "../shared/http";
import { listMigrations } from "../db/migrate";
import { isFcmConfigured } from "../fcm/send";
import { browserProfileKeyStatus } from "../browser/profiles";

export interface HealthReadiness {
  readiness?: () => Promise<{ hostReachable?: boolean; sandbox?: "available" | "unavailable" }>;
}

export function registerHealthRoutes(router: Router, opts: HealthReadiness = {}): void {
  router.get("/health", async (ctx) => {
    let dbOk = false;
    let current = 0;
    let latest = 0;
    try {
      latest = listMigrations().length ? listMigrations().at(-1)!.version : 0;
      ctx.db.query("SELECT 1 AS ok").get();
      dbOk = true;
      const row = ctx.db.query("SELECT COALESCE(MAX(version), 0) AS v FROM schema_version").get() as { v: number };
      current = row?.v ?? 0;
    } catch {
      dbOk = false;
    }
    const migrationsOk = dbOk && latest > 0 && current === latest;
    const ok = dbOk && migrationsOk;
    let sandbox: "available" | "unavailable" = "unavailable";
    if (opts.readiness) {
      try {
        const readiness = await opts.readiness();
        if (readiness.hostReachable && readiness.sandbox === "available") sandbox = "available";
      } catch {
        sandbox = "unavailable";
      }
    }
    return jsonResponse(
      {
        status: ok ? "ok" : "error",
        db: dbOk ? "ok" : "error",
        migrations: { current, latest, ok: migrationsOk },
        sandbox,
        browserProfileKey: browserProfileKeyStatus(ctx.config),
        fcm: ctx.config && isFcmConfigured(ctx.config) ? "configured" : "disabled",
      },
      ok ? 200 : 503,
    );
  });

  router.get("/health/live", () => jsonResponse({ status: "ok" }));
}
