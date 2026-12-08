# Email verification and password reset — design (PLAN.md 9.1)

Approved 2026-12-09.

## Intent
Prove that an account's email address is real before it can spend money or publish listings, and let people recover
a forgotten password without telling anyone which addresses are registered.

## Goals
- Signup sends a single-use verification link (24 h). Unverified: browse and chat, but checkout and creating a listing
  are 403. A "verify your email" banner with "send again".
- `POST /api/auth/forgot-password` always 202 with the same body and no timing difference (work runs off the request
  thread); stricter gateway rate limit. `POST /api/auth/reset-password` (token 30 min) sets the password, revokes every
  refresh token and marks the email verified.
- Change of email (`POST /api/user/me/email`, needs the current password): link to the new address; the address
  switches only when that link is used.

## Non-goals
Signup's existing "email already in use" message (separate enumeration surface), 2FA (11.4).

## Decisions
- Tokens: 32 random bytes (base64url) in the link only; `email_tokens` stores SHA-256, purpose, target email,
  `expiresAt` (TTL index), single use via one `findAndModify` on `usedAt: null`. A new token of a purpose replaces the
  user's unused ones.
- Delivery: core → notifications `POST /internal/emails/account` (service key) `{userId, to, kind, token}`. Not the
  event outbox: a usable token must never sit in Mongo or RabbitMQ. Notifications builds the link from its public URL,
  picks the user's language, ignores notification preferences. Send failures are logged, never shown (resend exists).
- Verified state: `User.emailVerified` (`null` = account from before 9.1 = verified, no backfill job), `pendingEmail`.
  Access token gains claim `ev`; `JwtPrincipal.emailVerified` (missing claim = true). The SPA refreshes its token after
  verifying.
- Recorded as an amendment to ADR 0009 (0010 is reserved for payments).
