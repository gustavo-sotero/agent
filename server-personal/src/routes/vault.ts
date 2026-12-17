import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { deleteVaultItem, getVaultItem, listVaultItems, storeVaultItem } from "../vault/items";

export function registerVaultRoutes(router: Router): void {
  router.get("/v1/vault/items", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ items: listVaultItems(ctx.db, auth.userId) });
  });

  router.post("/v1/vault/items", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 256 * 1024);
    const item = storeVaultItem(ctx.db, auth.userId, body, { now: new Date(), metrics: ctx.metrics });
    return jsonResponse({ item }, 201);
  });

  router.get("/v1/vault/items/:id", (ctx) => {
    const auth = authenticate(ctx);
    const item = getVaultItem(ctx.db, auth.userId, ctx.params.id);
    if (!item) throw new HttpError(404, "vault_item_not_found", "Vault item not found");
    return jsonResponse({ item });
  });

  router.delete("/v1/vault/items/:id", (ctx) => {
    const auth = authenticate(ctx);
    const found = deleteVaultItem(ctx.db, auth.userId, ctx.params.id, { now: new Date(), metrics: ctx.metrics });
    if (!found) throw new HttpError(404, "vault_item_not_found", "Vault item not found");
    return jsonResponse({ ok: true, id: ctx.params.id });
  });
}
