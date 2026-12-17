import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { constantTimeEqual } from "../shared/ids";
import { RateLimiter } from "../shared/rateLimit";
import { Audit } from "../observability/audit";
import { withTransaction } from "../db/Db";
import { countUsers, createUser, findUserByEmail, isValidEmail, normalizeEmail } from "../auth/accounts";
import { hashPassword, validatePassword, verifyPassword } from "../auth/passwords";
import { consumeInvite, createInvite, hasValidInvite } from "../auth/invites";
import { authenticate, issueDeviceToken } from "../auth/tokens";

interface RegisterBody {
  email?: unknown;
  password?: unknown;
  inviteToken?: unknown;
  invite?: unknown;
  signupToken?: unknown;
  deviceName?: unknown;
  device?: unknown;
  platform?: unknown;
}

interface LoginBody {
  email?: unknown;
  password?: unknown;
  deviceName?: unknown;
  device?: unknown;
  platform?: unknown;
}

function inviteFromBody(body: RegisterBody): string | null {
  const v = body.inviteToken ?? body.invite;
  return typeof v === "string" && v.trim() ? v.trim() : null;
}

function deviceNameFromBody(body: { deviceName?: unknown; device?: unknown }): string | undefined {
  const v = body.deviceName ?? body.device;
  return typeof v === "string" && v.trim() ? v.trim().slice(0, 120) : undefined;
}

export function registerAuthRoutes(router: Router, config: Config, db: Database): void {
  // Per-account/IP windows. Login permits 10 attempts per minute per (ip, email) and
  // register permits 20 attempts per minute per IP.
  const loginLimiter = new RateLimiter(10, 60_000);
  const registerLimiter = new RateLimiter(20, 60_000);
  const loginIpLimiter = new RateLimiter(30, 60_000);

  router.post("/v1/auth/register", async (ctx) => {
    const body = await readJson<RegisterBody>(ctx.req);

    const email = normalizeEmail(body.email);
    if (!isValidEmail(email)) throw new HttpError(422, "invalid_email", "Enter a valid email address");
    const pwError = validatePassword(body.password);
    if (pwError) throw new HttpError(422, "weak_password", pwError);
    const password = body.password as string;

    const regLimit = registerLimiter.hit(ctx.ip);
    if (!regLimit.allowed) {
      throw new HttpError(429, "rate_limited", "Too many attempts. Try again later.", {
        "Retry-After": String(regLimit.retryAfterSec),
      });
    }

    const inviteToken = inviteFromBody(body);
    const signupToken = typeof body.signupToken === "string" ? body.signupToken.trim() : "";
    const signupTokenOk =
      Boolean(config.signupToken) && signupToken.length > 0 && constantTimeEqual(signupToken, config.signupToken!);

    const isAllowed = () => {
      if (countUsers(db) === 0) return true;
      if (config.allowRegistration) return true;
      if (signupTokenOk) return true;
      if (inviteToken && hasValidInvite(db, inviteToken)) return true;
      return false;
    };

    if (!isAllowed()) {
      Audit.record(db, { event: "auth.register_denied", ip: ctx.ip, meta: { reason: "registration_closed" } });
      throw new HttpError(403, "registration_closed", "Registration is closed; an invite is required");
    }

    if (findUserByEmail(db, email)) {
      // Generic response avoids account enumeration on the registration endpoint.
      throw new HttpError(409, "registration_failed", "Registration could not be completed");
    }

    const passwordHash = await hashPassword(password);
    const now = new Date();
    try {
      const result = withTransaction(db, () => {
        // Re-check authorization atomically inside the transaction (first user / invite / flags).
        const currentAllowed = (() => {
          if (countUsers(db) === 0) return true;
          if (config.allowRegistration) return true;
          if (signupTokenOk) return true;
          if (inviteToken && consumeInvite(db, inviteToken, now)) return true;
          return false;
        })();
        if (!currentAllowed) throw new HttpError(403, "registration_closed", "Registration is closed; an invite is required");
        if (findUserByEmail(db, email)) throw new HttpError(409, "registration_failed", "Registration could not be completed");
        const user = createUser(db, email, passwordHash, now);
        const issued = issueDeviceToken(
          db,
          user.id,
          { name: deviceNameFromBody(body), platform: typeof body.platform === "string" ? body.platform : null },
          now,
        );
        return { user, issued };
      });
      Audit.record(db, { userId: result.user.id, event: "auth.register", target: result.issued.deviceId, ip: ctx.ip });
      ctx.metrics.inc("auth_register_total");
      return jsonResponse({ token: result.issued.token, deviceId: result.issued.deviceId, userId: result.user.id }, 201);
    } catch (err) {
      if (err instanceof HttpError && err.code === "registration_closed") {
        Audit.record(db, { event: "auth.register_denied", ip: ctx.ip, meta: { reason: "registration_closed" } });
      }
      throw err;
    }
  });

  router.post("/v1/auth/login", async (ctx) => {
    const body = await readJson<LoginBody>(ctx.req);
    const email = normalizeEmail(body.email);
    if (!isValidEmail(email) || typeof body.password !== "string" || body.password.length === 0) {
      throw new HttpError(422, "validation_error", "Email and password are required");
    }
    const password = body.password;

    const ipLimit = loginIpLimiter.hit(ctx.ip);
    if (!ipLimit.allowed) {
      throw new HttpError(429, "rate_limited", "Too many attempts. Try again later.", {
        "Retry-After": String(ipLimit.retryAfterSec),
      });
    }
    const acctLimit = loginLimiter.hit(`${ctx.ip}:${email}`);
    if (!acctLimit.allowed) {
      Audit.record(db, { event: "auth.login_rate_limited", ip: ctx.ip });
      throw new HttpError(429, "rate_limited", "Too many attempts. Try again later.", {
        "Retry-After": String(acctLimit.retryAfterSec),
      });
    }

    const user = findUserByEmail(db, email);
    const ok = user ? await verifyPassword(password, user.password_hash) : false;
    if (!user || !ok) {
      Audit.record(db, { userId: user?.id ?? null, event: "auth.login_failed", target: email, ip: ctx.ip });
      ctx.metrics.inc("auth_login_failed_total");
      throw new HttpError(401, "invalid_credentials", "Email or password is incorrect");
    }

    const now = new Date();
    const issued = issueDeviceToken(
      db,
      user.id,
      { name: deviceNameFromBody(body), platform: typeof body.platform === "string" ? body.platform : null },
      now,
    );
    Audit.record(db, { userId: user.id, event: "auth.login", target: issued.deviceId, ip: ctx.ip });
    ctx.metrics.inc("auth_login_total");
    return jsonResponse({ token: issued.token, deviceId: issued.deviceId, userId: user.id });
  });

  router.post("/v1/auth/invite", async (ctx) => {
    const auth = authenticate(ctx);
    const now = new Date();
    const invite = createInvite(db, auth.userId, now);
    Audit.record(db, { userId: auth.userId, event: "auth.invite_created", target: invite.id, ip: ctx.ip });
    return jsonResponse({ token: invite.token, invite: { id: invite.id, expiresAt: invite.expiresAt } }, 201);
  });
}
