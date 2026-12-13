# ADR 0009 — Notifications: events in the aggregate's own document, inbox over SSE, email over SMTP

- **Status**: accepted (2026-12-09) · PLAN.md 8.3
- **Deciders**: team
- **Design**: `docs/superpowers/specs/2026-12-09-notifications-design.md`

## Context
Users hear about nothing outside the chat: not when an order ships, a return is decided, a listing is rejected or an
account is suspended. `User.email` is stored but never used. Several services own the facts (core: orders, returns,
accounts, chat; products: moderation), so the notifications need one place that listens to all of them.

Constraints from the code:
- Core did not use RabbitMQ yet, and MongoDB runs as a **standalone node**, so there are no multi-document
  transactions. A separate `outbox_events` collection could not be written atomically with the change.
- The SPA keeps the access token in memory only (PLAN 11.2), and the browser's `EventSource` cannot send headers.
- There is no user language yet (PLAN 9.10).

## Decision
1. **A notification service** (`backend/notifications`, :8086, Spring Boot) consumes `OrderStatusChanged`,
   `ReturnStatusChanged`, `PenaltyApplied`, `MessageSent` (exchange `wovely.core`, new) and `ListingModerated`
   (`wovely.products`). One durable quorum queue per event, each with a DLQ on `wovely.dlx`. Listener retry: four
   attempts with back-off (1 s, 2 s, 4 s), then the DLQ.
2. **Events travel inside the document they describe.** `Order`, `ReturnRequest`, `User` and `ChatMessage` gain an
   `outbox` list and `Product` a `moderationOutbox`. The event (`OutboxEvent`: id, exchange, routing key, JSON
   payload) is appended **before the same `save`** as the change, which is one single-document write and therefore
   atomic. `OrderService#transition` does it through `Order#recordStatusChange`, so no status change can skip it.
   `EmbeddedOutboxRelay` (wovely-common) publishes each pending event with publisher confirms, then `$pull`s it by
   id. New aggregates get their id before the first save, so the event can name them.
3. **Idempotency.** The event id is the AMQP message id. The inbox has a unique `(eventId, userId)` index. Emails are
   recorded in `email_receipts` (`<eventId>:<userId>`, TTL 30 days) and checked before sending. A redelivered event
   therefore adds no entry and sends no second email. Delivery is at least once end to end.
4. **No personal data on the bus.** Events carry ids only. The service asks core for the address
   (`GET /internal/users/{id}/contact`, service key) and caches it for 5 minutes. An unknown user is skipped; an
   unreachable core is thrown, so the event is retried, and the inbox entry already written is kept.
5. **Routing.** `NotificationRouter` decides who hears what. Nobody is told about their own action, and steps no one
   has to act on (PROCESSING, a return under inspection) tell nobody.
6. **Preferences** per type × channel (in-app, email), plus a language (`ro` default, `en`) and a chat digest.
   Account notices are always emailed, because a suspended user cannot sign in to read the inbox. Chat is never
   emailed per message: an hourly job sends one digest of unread messages older than 10 minutes.
7. **Text.** The in-app title and body are rendered from `i18n/notifications_{ro,en}.properties` when the entry is
   created. Emails are Thymeleaf `templates/mail/{notification,digest}.{html,txt}`, a multipart alternative, with
   absolute links and a link to the settings.
8. **Live push over SSE**, not STOMP: the inbox belongs to this service, while core's STOMP stays for chat. The SPA
   reads `GET /api/notifications/stream` with `fetch` and a `ReadableStream`, sending the bearer header, and
   reconnects with back-off (1 s … 30 s). A 401 refreshes the session once and reconnects. A token in the query
   string was rejected because it would end up in access logs. The server sends a heartbeat comment every 25 s.
   nginx turns buffering off for that one location; the gateway routes it like any other request.
9. **SMTP**: **Mailpit v1.34.1** in dev and CI (web UI on :8025, HTTP API used by Testcontainers and newman). Any
   relay works in production, configured through `SMTP_*`.

## Consequences
- Notifications are eventually consistent: typically under 2 s (outbox poll 500 ms in core, 250 ms in products).
- A whole-document save of a stale copy can drop or re-add a pending event (the same risk the order timeline
  already accepts). A re-add is harmless (dedupe); a drop loses one notice. Moving to `$push` updates or Mongo
  transactions (PLAN 10.2) would close it.
- A checkout whose wallet charge fails deletes its order, but its PENDING event may already be published. This is
  rare and harmless for money; the checkout saga (PLAN 8.4) removes it.
- SSE connections live in one instance's memory. Several instances would need a fan-out (a RabbitMQ topic per
  instance) before scaling out.
- Two new containers (notifications, Mailpit) and four `SMTP_*` settings in `.env.example`. Core now depends on
  RabbitMQ.
- Builds the base for PLAN 9.1 (verification and password-reset emails) and 9.5 (alerts).

## Amendment (2026-12-09) — account emails for PLAN.md 9.1
Verification, change-of-email and password-reset emails do **not** go through the outbox and RabbitMQ: they carry a
usable single-use token, which must never sit in a MongoDB document or a durable queue. Core calls
`POST /internal/emails/account` on the notification service (service key) with `{userId, to, kind, token}`; core stores
only the SHA-256 of the token (`email_tokens`, TTL on `expiresAt`, single use through one `findAndModify`). The
notification service builds the link from `PUBLIC_URL` (`/verify-email?token=…`, `/reset-password?token=…`), writes it in
the user's language, ignores notification preferences (the user asked for it) and stores nothing. If the call fails,
core logs it and the user asks again (banner, forgot-password page). The forgot-password lookup and call run on a small
executor off the request thread, so the answer and its timing are the same for unknown addresses. The gateway gives
`/api/auth/forgot-password` and `/api/user/me/{verification-email,email}` their own bucket: one request per client every
10 s. Verified state reaches other services as the `ev` access-token claim (`JwtPrincipal.emailVerified`; absent = true).

## Amendment (2026-12-14) — disputes (PLAN.md 9.2)
`DisputeChanged` (exchange `wovely.core`, `order.dispute-changed`, from the order's outbox) has its own queue and the preference
type `DISPUTE_UPDATE` (inbox and email by default). `OrderStatusChanged` into or out of `DISPUTED` notifies nobody, because a
withdrawn dispute would announce a second delivery. Messages are announced at most once an hour per author.
