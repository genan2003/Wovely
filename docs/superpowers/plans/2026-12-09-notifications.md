# Notification Service Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Turn order/return/listing/penalty/chat events into an in-app inbox (live over SSE) and email, per user preferences.

**Architecture:** Core and products append domain events to an `outbox` list *inside* the aggregate document (atomic
with the change on standalone Mongo); a shared relay in `wovely-common` publishes them with confirms and `$pull`s them.
A new Spring Boot service `backend/notifications` (:8086) consumes them, dedupes by event id, writes inbox entries,
pushes SSE and sends Thymeleaf emails (RO/EN) over SMTP (Mailpit in dev/CI).

**Tech Stack:** Spring Boot 4.0.3, Spring AMQP (RabbitMQ 4), Spring Data MongoDB, Thymeleaf, spring-boot-starter-mail,
Mailpit (pinned exact tag), Angular signals, Vitest, Playwright, Testcontainers.

**Spec:** `docs/superpowers/specs/2026-12-09-notifications-design.md`

## Global Constraints
- Never commit (CLAUDE.md rule 1): the "commit" step of each task = propose a Conventional Commit message.
- No PII (email, address) in events on the bus; recipient email comes from core `GET /internal/users/{id}/contact`.
- Event id = idempotency key; `MessageId` of every AMQP message = event id.
- Exchanges: core publishes on topic `wovely.core` (new); products publishes `ListingModerated` on `wovely.products`
  (existing). DLX `wovely.dlx` (existing).
- Notifications listener retry: 4 attempts, 1 s initial, ×2, max 10 s, then DLQ `notifications.<event>.dlq`.
- Language default `ro`; supported `ro`, `en`.
- Account notices (`ACCOUNT`) always email; that email channel can't be switched off (copy says why).
- SPA: signals, OnPush, tokens from `styles.css`, `ToastService`, no `EventSource` (fetch + bearer).

## Review Focus
1. Same event delivered twice (relay crash after publish, before `$pull`) → exactly one inbox entry and one email.
2. Actor is the recipient (buyer cancels own order) → nobody notifies themself.
3. SSE stream across an access-token refresh (15 min) → the SPA reconnects with the new token; no 401 loop.
4. User with no email / core contact lookup down → inbox still written; email retried, not dropped.
5. Opted out of email for ORDER_UPDATE but in-app on → inbox entry only.

---

### Task 1: Event contracts and the embedded outbox (wovely-common)

**Files:**
- Create: `backend/common/src/main/java/com/wovely/common/events/{OrderStatusChanged,ReturnStatusChanged,ListingModerated,PenaltyApplied,MessageSent}.java`
- Create: `backend/common/src/main/java/com/wovely/common/events/outbox/{OutboxEvent,EmbeddedOutboxRelay}.java`
- Modify: `backend/common/pom.xml` (spring-boot-starter-amqp, optional), `docs/api/events.asyncapi.yaml`
- Test: `EventContractTest` (+5 events), `EmbeddedOutboxRelayTest`

**Interfaces (Produces):**
- `OrderStatusChanged(String eventId, String orderId, String orderNumber, String buyerId, String sellerId, String from, String to, String actorRole, String actorId, String reason, Instant occurredAt)`, `EXCHANGE="wovely.core"`, `ROUTING_KEY="order.status-changed"`
- `ReturnStatusChanged(eventId, returnId, orderId, orderNumber, buyerId, sellerId, from, to, actorId, occurredAt)`, key `return.status-changed`
- `ListingModerated(eventId, productId, productName, sellerId, status, reason, occurredAt)`, exchange `wovely.products`, key `listing.moderated`
- `PenaltyApplied(eventId, userId, action, accountStatus, int strikes, Instant suspendedUntil, occurredAt)`, key `user.penalty-applied`
- `MessageSent(eventId, messageId, senderId, senderName, receiverId, productId, String preview /*≤140 chars*/, occurredAt)`, key `chat.message-sent`
- `OutboxEvent(String id, String exchange, String routingKey, String payload /*JSON*/, Instant occurredAt)` + `static OutboxEvent of(String exchange, String routingKey, String eventId, Object event)`
- `EmbeddedOutboxRelay(MongoTemplate, RabbitTemplate)`; `int publishPending(Class<?> entity, String outboxField)`: finds ≤200 docs with `outboxField.0` existing, publishes each event (content-type json, messageId = id, confirms 5 s), then `$pull {outboxField: {id}}`. Stops at the first failure (order kept).

- [ ] Write `EventContractTest` cases for the 5 records (schema in AsyncAPI) and `EmbeddedOutboxRelayTest`:
  `publishesThenPullsById`, `brokerFailureLeavesEventPending`, `noPendingDoesNothing`.
- [ ] Run `mvn -f backend/pom.xml -pl common test` → FAIL; implement; → PASS.
- [ ] Propose: `feat(notifications): add notification event contracts and embedded outbox relay`

### Task 2: Core publishes order, return, penalty and chat events

**Files:**
- Modify: `models/{Order,ReturnRequest,User}.java` (`List<OutboxEvent> outbox`), `models/ChatMessage.java` (`boolean notifyPending`)
- Modify: `services/OrderService#transition` (append `OrderStatusChanged`; also on order creation `from=null,to=PENDING`),
  `ReturnService#create/updateStatus`, `UserPenaltyService#apply`, `ChatController` send (`notifyPending=true`)
- Create: `messaging/{CoreEventsConfig,CoreOutboxRelay}.java`, `controllers/InternalUserController.java`
  (`GET /internal/users/{id}/contact` → `{id, username, email, fullName}`, ROLE_SERVICE only)
- Modify: `backend/wovely/pom.xml` (amqp + testcontainers-rabbitmq), `application.properties` (rabbit env, poll ms)
- Test: `OrderServiceTest` (+event appended, actor fields), `ReturnServiceTest`, `UserPenaltyServiceTest`,
  `InternalUserControllerTest` (key → 200, JWT user → 403, unknown → 404), `CoreOutboxIT` (Mongo+RabbitMQ: transition →
  one message with messageId on `wovely.core`, doc outbox empty; chat message → `MessageSent`, flag cleared).
- [ ] Tests first, then code, `mvn -f backend/pom.xml -pl wovely -am verify`.
- [ ] Propose: `feat(orders): publish order, return, penalty and chat events through an outbox`

### Task 3: Products publishes ListingModerated
- Modify: `models/Product.java` (`List<OutboxEvent> moderationOutbox`), `ListingService#moderate` (append), scheduled relay using `EmbeddedOutboxRelay`.
- Test: `ListingServiceTest` (+event with reason), `ProductOutboxIT` (+moderation message).
- [ ] Propose: `feat(products): publish listing moderation events`

### Task 4: Notifications service (`backend/notifications`, package `com.wovely.notifications`)
- `NotificationsApplication`, `pom.xml` (from search's; + data-mongodb, thymeleaf, mail), module in `backend/pom.xml`.
- `models`: `Notification{id, userId, type, title, body, link, read, createdAt, eventId, digestedAt}` (index `{userId:1, createdAt:-1}`, unique `{eventId:1,userId:1}`);
  `EmailReceipt{id = eventId+":"+userId, createdAt}` (TTL 30 d); `ENotificationType{ORDER_UPDATE, RETURN_UPDATE, LISTING_MODERATION, ACCOUNT, CHAT}`, `EChannel{IN_APP, EMAIL}`;
  `NotificationPreferences{userId, language, Map<type, Set<EChannel>> channels, boolean chatDigest}`; defaults: all types IN_APP+EMAIL except CHAT = IN_APP (+ digest on).
- `services/NotificationRouter` — event → `List<Outgoing(userId, type, templateKey, Map vars, link)>`:
  order: buyer on CONFIRMED/SHIPPED/DELIVERED/CANCELLED/REFUNDED, seller on PENDING (new) /CANCELLED/COMPLETED/REFUNDED; skip recipient == actorId.
  return: seller on REQUESTED, buyer on APPROVED/REJECTED/REFUNDED. listing: seller on APPROVED/REJECTED/NEEDS_CHANGES. penalty: user. chat: receiver.
- `services/NotificationService.deliver(String eventId, List<Outgoing>)` — inbox insert (duplicate key → skip), SSE push, email when allowed (dedupe via `EmailReceipt`).
- `services/EmailSender` (Thymeleaf `templates/mail/<key>.{html,txt}`, `i18n/mail_{ro,en}.properties`, multipart alternative); `clients/UserContactClient` (5-min cache).
- `services/ChatDigestJob` hourly: unread, undigested CHAT entries older than 10 min of users with digest on → one email per user, marks `digestedAt`.
- `realtime/SseHub` — emitters per user, heartbeat every 25 s, events `notification` and `unread`.
- `controllers/NotificationController`: `GET /api/notifications?page&size` (size ≤50), `GET /api/notifications/unread-count`,
  `POST /api/notifications/{id}/read` (other's → 404), `POST /api/notifications/read-all`, `GET /api/notifications/stream`,
  `GET/PUT /api/notifications/preferences` (language ∈ {ro,en}; ACCOUNT must keep EMAIL → 400).
- `messaging`: 5 quorum queues + DLQs, listener.
- Tests: `NotificationRouterTest` (matrix), `NotificationServiceTest` (duplicate → one, opted-out → inbox only, contact down → rethrow after inbox), `EmailTemplatesTest` (ro/en per key), `NotificationControllerTest` (401, IDOR 404, prefs 400), `NotificationFlowIT` (Mongo + RabbitMQ + Mailpit: shipped → 1 mail + 1 inbox; duplicate → 1; opted-out → none; malformed → DLQ).
- [ ] Propose: `feat(notifications): add notification service with in-app inbox and email`

### Task 5: Wiring — gateway, compose, env, Makefile, CI
- Gateway route `/api/notifications/**`; `GatewayRoutingIT` +route. nginx: `proxy_buffering off` for the stream.
- Compose: `mailpit` (healthcheck, UI 127.0.0.1:8025), `notifications` (actuator healthcheck); dev compose ports; `.env.example` SMTP vars; Makefile; CI matrix.
- [ ] Propose: `build(docker): run notifications and mailpit in compose`

### Task 6: SPA bell, inbox and preferences
- `models/notification.ts`; `services/notification.service.ts` (signals `items`, `unread`; fetch-stream SSE with bearer, back-off reconnect, reconnect on token change, stop on sign-out); `components/shared/notification-bell`; `components/notifications/notifications.component` (`/notifications`, authGuard); preferences in settings.
- Design skill first; tokens only; `aria-live` for new items.
- Tests: service spec (SSE parse, unread, reconnect), bell + page specs, `e2e/notifications.spec.ts`, `a11y.spec.ts` entry.
- [ ] Propose: `feat(frontend): add notification bell, inbox and preferences`

### Task 7: Postman, docs, diagrams
- Postman folder *Notifications* via `build_collection.py` + `make postman` (inbox after status change, unread, read, IDOR 404, prefs 400/200, 401, Mailpit check).
- ADR 0009; C4 02 + `c4/08-components-notifications.puml`; `sequence/notification-fanout.puml`; deployment; ER; package; PLAN 8.3; CLAUDE.md; README.
- [ ] Propose: `docs(notifications): add adr 0009, diagrams and postman requests`
