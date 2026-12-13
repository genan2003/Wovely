# Payments Ledger and Checkout Saga Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** Move wallet money into a PostgreSQL double-entry ledger and make checkout recoverable at every step.

**Architecture:** A new service `backend/payments` (:8087) owns all balances. Core orchestrates checkout as a saga stored in
`checkouts` (reserve → hold → insert the order) and sends later money and stock changes through the order's outbox.
Both receivers apply an operation once, by key.

**Tech Stack:** Spring Boot 4.0.3, PostgreSQL 18.7, Flyway, `JdbcClient`, RabbitMQ 4, MongoDB 9, Testcontainers.

**Spec:** `docs/superpowers/specs/2026-12-13-payments-ledger-design.md`

## Global Constraints
- Never commit (CLAUDE.md rule 1): a "commit" step means proposing a Conventional Commit message.
- Money is whole RON cents (`long`, `*Cents`); requests are parsed with `Money.centsOf`.
- Steps 1 and 2 must not move real money: no gateway route and no caller until task 3.6, so two wallets are never live.
- Operation keys: `topup:{userId}:{Idempotency-Key}`, `hold:{orderId}`, `edit:{orderId}:{n}`, `void:{orderId}`,
  `release:{orderId}`, `refund:{orderId}`, `return:{returnId}`, `mongo:{transactionId}`, `seed:{userId}`.
- Wallet types stay `TOP_UP`, `PAYMENT`, `PAYOUT`, `REFUND`, `PAYOUT_REVERSAL` (the SPA knows these).
- `postgres:18.7-alpine`; secret `PAYMENTS_DB_PASSWORD`, required, never defaulted.

## Review Focus
1. A hold request that arrives after its void (slow network) → refused, the buyer keeps the money. *(Task 1.2)*
2. Refund and release delivered in the wrong order → same final balances. *(1.2)*
3. Two changes to one order at once → one wins, the other gets 409, no money or stock effect of the loser. *(3.4)*
4. Buyer retries while the first checkout is being recovered → one order. *(3.3)*
5. Migration stopped halfway and started again → same balances, no duplicates. *(3.5)*

---

## Step 1 — Payments service, not used yet

### Task 1.1: Module and a schema that protects itself

**Files:**
- Create: `backend/payments/{pom.xml,src/main/resources/application.properties}`, `WovelyPaymentsApplication`,
  `src/main/resources/db/migration/V1__ledger.sql`
- Modify: `backend/pom.xml`, `backend/Dockerfile`
- Test: `support/AbstractPostgresIT`, `support/TestTokens`, `LedgerSchemaIT`

**Interfaces (Produces):** tables `accounts(id, kind, owner_id, balance_cents)`, `operations(operation_key, request_hash, answer)`,
`entries(id, operation_key, type, order_id, description, imported, occurred_at)`,
`postings(id, entry_id, account_id, amount_cents, balance_after_cents)`,
`order_payments(order_id, order_number, buyer_id, seller_id, paid_cents, refunded_cents, released_cents, status)`.
Inserting a posting updates the account and fills `balance_after_cents` (trigger), so the two can't disagree.

- [x] Write `LedgerSchemaIT`, one test each: `anUnbalancedEntryIsRefusedAtCommit`, `anEntryWithoutPostingsIsRefused`,
  `addingAPostingToAnOldEntryIsRefused`, `entriesAndPostingsCannotBeChangedOrDeleted`, `aBalanceCannotBeSetDirectly`,
  `spendingMoreThanAvailableIsRefused`, `onlyAPayoutReversalOrAnImportMayOverdraw`, `escrowNeverGoesNegative`,
  `anOrderCannotGiveBackMoreThanWasPaid`.
- [x] `mvn -f backend/pom.xml -pl payments -am verify -Dit.test=LedgerSchemaIT …` → FAIL (no schema).
- [x] Write `V1__ledger.sql` → PASS.

### Task 1.2: Ledger operations

**Files:** Create `services/LedgerService`, `repository/LedgerStore`, `models/{AccountKind,EntryType,OrderPayment,WalletLine}`.
Test: `LedgerServiceIT`.

**Interfaces (Produces):**
```java
record Result<T>(T answer, boolean replayed)
Result<Long> topUp(String userId, long cents, String operationKey)          // answer = balance in cents
Result<OrderPayment> hold(String orderId, String orderNumber, String buyerId, String sellerId, long cents)
Result<OrderPayment> changeHold(String orderId, String operationKey, long targetCents)
Result<OrderPayment> voidHold(String orderId)
Result<OrderPayment> release(String orderId)
Result<OrderPayment> refund(String orderId, String operationKey, Long cents) // null = everything left
long balanceCents(String userId);  List<WalletLine> lines(String userId, int limit);  TrialBalance trialBalance()
```
Errors: 409 not enough money / voided / target below what already left; 404 unknown order; 422 key reused for other content.

- [x] Write `LedgerServiceIT`: the money-flow cases of `WalletServiceIT`, plus `aRepeatedKeyMovesMoneyOnce`,
  `aKeyReusedForAnotherAmountIs422`, `aFailedOperationFreesItsKey`, `fiftyHoldsAtOnceNeverOverdraw` (exactly the affordable
  ones succeed), `theSameHoldSentTwentyTimesAtOnceIsOneHold`, `aHoldAfterItsVoidIsRefused`, `refundAndReleaseInEitherOrderEndTheSame`,
  `oppositeMovementsBetweenTwoUsersDoNotDeadlock`, `theBooksBalanceAfterEverything`.
- [x] Run → FAIL; implement; → PASS.

### Task 1.3: HTTP API

**Files:** Create `controllers/{WalletController,InternalPaymentController,LedgerAdminController}`, `security/WebSecurityConfig`.
Test: `controllers/*ControllerTest` (web slices), `PaymentsApplicationIT`.

**Interfaces (Produces):**
- `GET /api/wallet`, `GET /api/wallet/transactions?limit`, `POST /api/wallet/top-up` as in core today, incl. `Idempotency-Key`.
- `GET /api/admin/payments/trial-balance` → `{totals:{kind:cents}, sumCents, mismatchedAccounts, mismatchedOrders, balanced}`
- `PUT /internal/payments/orders/{orderId}/hold` `{orderNumber, buyerId, sellerId, amountCents}`
- `PUT /internal/payments/orders/{orderId}/hold-amount` `{operationId, amountCents}`
- `POST /internal/payments/orders/{orderId}/void`
- `POST /internal/payments/top-ups` `{operationKey, userId, amountCents}`

- [x] Write the slices (200, 400, 401, 403 wrong role, 404, 409, 422) and the IT (replay header over HTTP, OpenAPI) → FAIL;
  implement; → PASS.

### Task 1.4: Infrastructure, docs and a live check

**Files:** `docker-compose.yml`, `docker-compose.dev.yml`, `.env.example`, `Makefile`, `.github/workflows/ci.yml`, Postman generator,
`README.md`, `CLAUDE.md`, `docs/adr/0010-payments-ledger-postgres.md`, diagrams (`er/payments-ledger`,
`c4/02-containers`, `c4/09-components-payments`, deployment, backend packages), `docs/api/payments.openapi.json`.

- [x] Postman folder `Payments`: 401, 403, 400 and reads only; money requests move here with task 3.6.
- [x] Stack up under a separate project name; `make test-api` → 0 failures; trial balance `balanced: true`.
- [x] Propose: `feat(payments): add a double-entry postgres ledger service`

**Step 1 done (2026-12-13).** Notes for step 3: payments answers 503 when PostgreSQL is unreachable, goes away mid-request
or a lock takes over 4 s, and then the outcome may be unknown: core must void, never assume "nothing happened". Import must
refuse a ledger that already holds other entries.

---

## Step 2 — Inventory recognises repeats

### Task 2.1: Operation ids and undo
**Files:** Modify `StockLedger`, `InventoryItem` (`recentOps`, last 500), `InternalStockController`. Test: `StockLedgerIT`, web slice.

**Interfaces (Produces):** `reserve(productId, sellerId, qty, operationId)`, `release(…, operationId)`,
`undo(productId, sellerId, operationId)`; HTTP: optional `operationId` in the body, new `POST …/undo`. `recentOps` is never
in a response.

- [x] Tests: repeated reserve / release / undo change stock once; undo before a late reserve → reserve is 409; calls
  without an id behave as today; 30 identical reserves at once take stock once → FAIL; implement; PASS.
- [x] Propose: `feat(inventory): make stock operations repeatable and undoable`

**Step 2 done (2026-12-13).** Notes for step 3: `undo` on an unknown item is a 404, which a compensation must treat as done
(such a reservation can't have succeeded); reusing an id for something else is a 409.

---

## Step 3 — The switch (one change)

**Decided while starting step 3** (changes to the spec):
- The ledger is **closed** (503) until the import is finished, and core imports before it accepts traffic, instead of core
  answering 503 per action. Otherwise a top-up during the import would block it.
- Core declares the two instruction queues as well: RabbitMQ drops messages nobody has a queue for.
- Consumers wait out a database outage instead of dead-lettering money instructions after a few attempts.
- Old transactions whose counterpart is missing use `MIGRATION_ADJUSTMENT`, so an incomplete history can't block the import.

### Task 3.1: Instructions and their consumers
**Files:** `common/events/{SettlementRequested,StockReleaseRequested}`, AsyncAPI, listeners in payments and inventory (quorum
queue, 4 attempts, DLQ). Test: `EventContractTest`, `SettlementListenerIT`, `StockReleaseListenerIT`.

**Interfaces (Produces):** `SettlementRequested(eventId, operationKey, orderId, Action action, Long amountCents, occurredAt)` with
`Action {RELEASE, REFUND_ALL, REFUND_AMOUNT}`; `StockReleaseRequested(eventId, operationId, sellerId, List<Line(productId, quantity)>, occurredAt)`;
exchange `wovely.core`, keys `order.settlement-requested`, `order.stock-release-requested`.
- [x] Tests: applied once when delivered twice; a message for an unknown order ends in the DLQ.

### Task 3.2: `Order` version
`@Version Long version`, start-up backfill to 0 before any save, `OptimisticLockingFailureException` → 409 "This order just
changed. Reload and try again".
- [x] `OrderVersionIT`: an order without a version is updated, not re-inserted; the second of two stale saves fails; the relay
  removing an event doesn't make a save fail.

### Task 3.3: Checkout saga
**Files:** `checkout/{Checkout,CheckoutState,CheckoutStore,CheckoutSaga,CheckoutRecoveryJob}`, `clients/PaymentsClient`,
`IdempotencyFilter` (504 keeps the key claimed).
**Interfaces (Consumes):** 1.3 internal endpoints, 2.1. **(Produces)** `OrderDTO CheckoutSaga#place(Order draft)`,
`int CheckoutRecoveryJob#recover()`.
- [x] `CheckoutSagaTest`: one case per row of the spec's failure table. `CheckoutRecoveryIT`: stopped in each state; job and live
  request racing; two instances; a retry during recovery → one order. No `OrderStatusChanged` before the money is held.

### Task 3.4: Instructions instead of calls
`OrderService#transition`, `ReturnService#refund` and timers add outbox messages; the order keeps `refundedReturnIds`; seller
edits use `hold-amount` with an `editPending` mark and a repair job.
- [x] Tests: cancel works with payments stopped; the loser of two colliding changes has no effects; a repeated return refund
  counts once; an interrupted edit returns the hold to the saved total.

### Task 3.5: Moving the money
**Files:** payments `POST /internal/payments/import` (batch) and `…/import/reconcile`; core `WalletMigration`, `MoneyGate` (503 until done).
Refuses to start if the ledger already holds entries that aren't from an import.
- [x] `WalletMigrationIT`: every type, a negative seller, a deliberate mismatch (adjusted and logged), an escrow mismatch
  (reported only), stopped halfway and repeated; trial balance 0.

### Task 3.6: Cutover
Gateway routes, core `depends_on` payments, delete `WalletService`, `WalletController` and the top-up path in `IdempotencyFilter`,
`DataSeeder` through payments, Postman money requests against payments with polling, trial balance as the last request.
- [x] Full backend, frontend and Postman runs; a live copy of a pre-switch database migrates with equal totals.
- [x] Propose: `feat(payments): move wallet to a double-entry postgres ledger`

**Step 3 done (2026-12-13).** Proven on a database created by the committed version (25 transactions, every type, one deliberate
difference): all balances equal. Drills on the running stack: payments down during a cancel and a checkout, core killed
while holding money.

---

## Step 4 — Follow-up
- [x] **4.1 Timers**: a failed run returns its claim; claims older than 15 minutes expire. `OrderTimersIT` +2. Amend ADR 0016.
- [x] **4.2 Alerts**: gauges `wovely.checkout.stuck` and `wovely.ledger.imbalance`, two rules with promtool tests.
- [x] **4.3 Docs**: ADR 0016 amendment, tick PLAN 8.4. (The diagrams and other ADRs were updated with step 3.)

**Step 4 done (2026-12-14).** Changed on the way: the timer claim is dropped instead of handed back (the order's version makes it
unnecessary), and a third alert covers dead-lettered order instructions. Checked on a fresh install with monitoring on.
