# Notification service — design (PLAN.md 8.3)

Approved 2026-12-09.

## Intent
Nobody hears about anything outside the chat: an order shipping, a return decision, a rejected listing, a suspension.
`User.email` exists but is never used. Wovely needs one place that turns domain events into an in-app inbox (live bell)
and email, governed by per-user preferences.

## Goals
- New service `backend/notifications` (:8086) consuming `OrderStatusChanged`, `ReturnStatusChanged`,
  `ListingModerated`, `PenaltyApplied`, `MessageSent` from RabbitMQ.
- In-app inbox: `GET /api/notifications`, unread count, mark one / all read; live push over **SSE** through the gateway.
- Email over SMTP; **Mailpit** in dev/CI. Thymeleaf text + HTML templates, Romanian and English.
- Preferences `GET/PUT /api/notifications/preferences`: per event type × channel (in-app, email), language, chat digest.
- Idempotent per event id, retries with exponential back-off, DLQ.

## Non-goals
Email verification / password reset (9.1, builds on this), push notifications, SMS, marketing mail.

## Anti-goals
- Recipient email or other PII inside events on the bus.
- A second, half-used delivery path next to the existing STOMP chat push (chat keeps STOMP for messages; notifications
  only adds the inbox entry / digest).
- Losing or duplicating a notification because a save and a publish happen separately.

## Constraints found in the code
- Core does not use RabbitMQ yet; MongoDB is a standalone node (no multi-document transactions).
- No user language exists yet (9.10).
- The SPA keeps the access token in memory only, so `EventSource` (no headers) cannot authenticate.

## Approaches considered
1. **Events stored inside the aggregate document (chosen).** `Order`, `ReturnRequest`, `User` get an `outbox` list; the
   event is appended before the same `save`, so it is atomic on a single document. A relay publishes with confirms
   and `$pull`s by event id. Chat messages are immutable → a `notifyPending` flag (state outbox, as products does).
   Products adds `ListingModerated` to the listing document the same way.
2. Separate `outbox_events` collection — not atomic without transactions; rejected.
3. Turning Mongo into a replica set for transactions — larger infra change for every service; rejected for now.

Live push: SSE via `fetch` + `ReadableStream` with the bearer header (reconnect after refresh), rather than
`EventSource` with a token in the query string (leaks into logs) or reusing core's STOMP (wrong service owns it).

## Design decisions
- Recipient email comes from core `GET /internal/users/{id}/contact` (service key), cached briefly; never on the bus.
- Language lives in notification preferences, default `ro`.
- Collections: `notifications` (inbox), `notification_preferences`, `processed_events` (unique event id, TTL).
- Chat: `MessageSent` creates an inbox entry (in-app), email only as a digest (hourly job, unread chat only).
- Retry: listener retry with back-off (1 s → 10 s, 4 attempts) then DLQ `wovely.notifications.dlq`.
- Infra: Mailpit (pinned), gateway route `/api/notifications/**` (no response timeout for the stream), compose,
  `.env.example` (SMTP settings), Makefile, CI.
- Docs: ADR 0009, AsyncAPI entries + `EventContractTest`, diagrams C4 02 + `c4/08-components-notifications.puml`,
  `sequence/notification-fanout.puml`, deployment, ER, package.

## Left to the builder
Template wording, inbox UI layout (follow the Wovely design direction), exact back-off numbers.
