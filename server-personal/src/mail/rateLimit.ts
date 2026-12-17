import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { reserveUsage } from "../policy/limits";
import { MailDailyLimitError } from "./transport/outbound";
import { getMailIdentity } from "./identities";

export function reserveMailSend(
  db: Database,
  config: Config,
  userId: string,
  now: Date = new Date(),
): { usageId: number; limit: number; day: string } {
  const identity = getMailIdentity(db, userId, config);
  const identityLimit = Number(identity.dailyLimit ?? config.mailEgressDailyLimit ?? 50);
  const relayLimit = Number(config.mailEgressDailyLimit ?? identityLimit);
  const limit = Math.max(1, Math.min(identityLimit, relayLimit));
  const day = now.toISOString().slice(0, 10);
  const res = reserveUsage(db, {
    userId,
    kind: "messages",
    limit,
    day,
    now,
    meta: { status: "reserved", kind: "mail_send" },
  });
  if (!res.allowed) throw new MailDailyLimitError(limit, res.used);
  return { usageId: res.usageId!, limit, day };
}

export function mailDailyLimitFor(db: Database, config: Config, userId: string): number {
  const identity = getMailIdentity(db, userId, config);
  const identityLimit = Number(identity.dailyLimit ?? config.mailEgressDailyLimit ?? 50);
  const relayLimit = Number(config.mailEgressDailyLimit ?? identityLimit);
  return Math.max(1, Math.min(identityLimit, relayLimit));
}
