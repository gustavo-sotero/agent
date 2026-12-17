import type { Router } from "../shared/http";
import { jsonResponse } from "../shared/http";
import { listMigrations } from "../db/migrate";

export function registerHealthRoutes(router: Router): void {
  router.get("/health", (ctx) => {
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
    return jsonResponse(
      {
        status: ok ? "ok" : "error",
        db: dbOk ? "ok" : "error",
        migrations: { current, latest, ok: migrationsOk },
      },
      ok ? 200 : 503,
    );
  });

  router.get("/health/live", () => jsonResponse({ status: "ok" }));
}
