# Email verification and password reset — implementation plan

**Spec:** `docs/superpowers/specs/2026-12-09-email-verification-reset-design.md` · executed inline (CLAUDE.md: never commit).

## Review Focus
1. Unknown vs known email on forgot-password → identical status, body and (near) timing.
2. A token used twice, expired, or of another purpose → 400, nothing changes.
3. Reset while signed in elsewhere → every refresh token revoked (401 on refresh).
4. Change email to an address someone else took meanwhile → 409 at verification, old address kept.
5. Tokens never logged, never in events, never stored in clear.

## Tasks
1. common: `JwtPrincipal.emailVerified` + `ev` claim parsing (missing = true); tests.
2. core: `EmailToken` + repository + `EmailTokenService`; `User.emailVerified/pendingEmail`; `AccountMailClient`;
   `AccountService` (signup mail, verify, resend, forgot (async), reset, change email); `AuthController` +
   `UserController` endpoints; `ev` claim + `emailVerified` in the sign-in response; checkout 403 when unverified;
   unit, web-slice and `EmailVerificationIT`.
3. products: listing creation 403 when unverified; tests.
4. notifications: `/internal/emails/account`, account templates (ro/en), tests + IT through Mailpit.
5. gateway: stricter limiter for forgot-password / resend; IT.
6. SPA: banner, verify / forgot / reset pages, change-email form, checkout + new listing gated; specs, Playwright, a11y.
7. Postman (Mailpit-driven), diagrams (register, new password-reset, account-status, class/ER), ADR 0009 amendment,
   PLAN, CLAUDE.md, README.
