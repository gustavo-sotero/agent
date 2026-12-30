import { expect, test } from "bun:test";
import { makeTestApp, registerUser, allowPolicy } from "./helpers/app";
import { ingestInboundMail } from "../src/mail/ingest";
import { putPolicy } from "../src/policy/store";

test("inbound mail attachment ingestion is gated by library.save policy (ask/deny refuse, allow imports)", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "mail-ingest-policy@example.test");
    const attachment = {
      filename: "invoice.txt",
      content_type: "text/plain",
      content_base64: Buffer.from("attachment canary body").toString("base64"),
    };
    const ingest = async (id: string) =>
      ingestInboundMail(
        t.app.db,
        t.cfg,
        {
          message_id: id,
          from: "stranger@external.test",
          to: "agent@example.test",
          subject: "Invoice",
          body: "See attached",
          attachments: [attachment],
        },
        { userId: owner.userId },
      );

    // Default policy asks -> no automatic library import and no approval created by inbound mail.
    const asked = await ingest("mi-ask-1");
    expect(asked.message.attachments[0].libraryItemId).toBeUndefined();
    expect(asked.message.attachments[0].error).toBe("policy_approval_required");
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM library_items").get() as any).n).toBe(0);

    // Explicit deny refuses the attachment while the message itself is stored.
    putPolicy(t.app.db, owner.userId, { version: 1, rules: [{ id: "deny-library", tool: "library", action: "save", decision: "deny" }] });
    const denied = await ingest("mi-deny-1");
    expect(denied.message.attachments[0].libraryItemId).toBeUndefined();
    expect(denied.message.attachments[0].error).toBe("policy_denied");
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM library_items").get() as any).n).toBe(0);

    // Explicit allow imports once into library (dedupe by content keeps library item count stable).
    await allowPolicy(t.app, owner.token, [{ id: "allow-all", scope: "global", decision: "allow" }], 2);
    const allowed = await ingest("mi-allow-1");
    expect(allowed.message.attachments[0].libraryItemId).toBeTruthy();
    expect(allowed.message.attachments[0].error).toBeUndefined();
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM library_items").get() as any).n).toBe(1);
  } finally {
    await t.stop();
  }
});
