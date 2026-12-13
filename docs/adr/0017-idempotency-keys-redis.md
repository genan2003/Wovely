# ADR 0017 — Idempotency keys in Redis for checkout, top-up and returns

- **Status**: accepted (2026-12-13) · PLAN.md 10.4

## Context
A double click, or a retry after the answer got lost, could place two orders or credit a top-up twice. The client can't
tell "it failed" from "it worked but I never heard back".

## Decision
1. **Optional `Idempotency-Key` header** on `POST /api/orders`, `/api/wallet/top-up` and `/api/returns`, 16 to 128
   characters of `[A-Za-z0-9_-]`. Requests without it behave as before. Offer acceptance (PLAN.md 9.3) joins the list
   when it exists.
2. **A servlet filter in core** (`IdempotencyFilter`), after Spring Security, so keys belong to one user and controllers
   need no changes. It compares a SHA-256 of path and body: the same key for another request is a 422.
3. **State in Redis for 24 h.** The key is claimed with `SET NX` before the request runs, so two simultaneous requests
   can't both pass; the second gets 409 with `Retry-After`. Redis already runs for the gateway's rate limits.
4. **What is replayed**: successes, and 500s, because an unexpected error may have come after money moved. Refusals
   (4xx, 502, 503) change nothing and free the key, so a buyer can add funds and send the same request again.
5. **When in doubt, don't run twice.** If an instance dies halfway or the outcome can't be stored, the key stays claimed
   and repeats get 409. If Redis is down, requests with a key get 503 before anything happens.
6. **The SPA sends keys through `IdempotentHttp`**: the same request keeps its key until an answer arrives.

### Amended 2026-12-13 (PLAN.md 8.4, ADR 0010)
- Top-ups moved to the payments service, which keeps the same header contract with a unique operation key in PostgreSQL. Core's
  filter covers checkout and returns.
- A **504** also keeps the key claimed: the order is paid and will be stored, so a repeat gets 409 until then.

## Alternatives
- **A unique index on the order** (client-made id in MongoDB): survives a Redis restart, but needs a field and a replay
  path in every aggregate, and top-ups and returns have their own collections.
- **MongoDB collection with a TTL index**: works too; Redis fits short-lived keys better and keeps response copies out of
  the shared database.
- **At the gateway**: it would have to buffer bodies and know which errors leave nothing behind.
- **Run without protection when Redis is down**: keeps checkout open, but silently breaks the promise made to a client
  that sent a key.

## Consequences
- + Retrying is safe, and the SPA can say so when the connection drops.
- − The SPA always sends keys, so checkout, top-up and returns now need Redis. The rest of core doesn't.
- − Redis holds copies of order responses, including the shipping address, for 24 h. It is on the internal network only
  and has no persistence, so a Redis restart forgets the keys.
- − The SPA keeps keys in memory: after a page reload, a repeated checkout counts as a new one.
