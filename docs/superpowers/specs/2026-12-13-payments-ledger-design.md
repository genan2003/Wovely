# Payments service and checkout saga — design (PLAN.md 8.4)

Status: **approved 2026-12-13** (approach A). Steps 1 to 3 are built; small changes made on the way are listed in the plan under
step 3 and in ADR 0010.

## Intent
Wallet money lives in MongoDB as a balance plus a list of transactions, updated separately from the order it belongs to.
Move it to a ledger that can be proven correct, and make checkout recoverable when a step fails halfway, so that
disputes (9.2) and commission (9.4) can build on it.

## Problems in today's code
1. **A seller can be told about an unpaid order.** `OrderService#placeOrder` saves the PENDING order, with its event in
   the outbox, before `chargeOrder`. A failed charge deletes the order, but the relay (every 500 ms) may have sent the
   event. A crash in between leaves an unpaid order.
2. **Refunds and payouts can be lost or repeated.** `transition` moves money first; the order, which remembers that it
   moved, is saved afterwards. This is why order timers never retry (ADR 0016).
3. **Stock can stay reserved forever** if core dies during checkout, or if a reservation succeeds but its answer is lost.
4. **Simultaneous order changes overwrite each other.** `Order` has no version check, so a seller's confirm can undo a
   buyer's cancel after the refund.
5. **Escrow is invisible.** Money held for open orders exists only as counters on each order.

## Goals
- Every movement is balanced, recorded once, and can't be edited afterwards.
- Every interrupted checkout ends as a paid order or as nothing (stock and money back), without a person.
- Cancelling, refunding and completing orders work while payments is down; the money follows when it is back.
- Existing balances and wallet history survive the move.
- `/api/wallet` keeps its URLs and response fields, so the SPA's screens don't change.

## Non-goals
Commission and payout batches (9.4), disputes (9.2), real payment providers, per-service databases (10.2), and surviving a
crash halfway through a seller's *stock* change during an order edit (only its money part is covered).

Until 9.4: commission is 0 %, and seller earnings go straight to their spendable balance, as today. The plan's `PAYABLE`
balance arrives with the payouts that empty it.

## Anti-goals
- Two places that can both change a balance.
- A checkout that answers "not placed" and places the order anyway.
- Automatic corrections that hide a mismatch.

## Approaches
- **A. Core orchestrates, payments answers directly (chosen).** The buyer gets an immediate answer and the steps stay
  readable in one place. Checkout needs payments to be up.
- **B. Everything through RabbitMQ.** Copes best with outages, but the cart needs a waiting state and "insufficient funds"
  arrives late.
- **C. PostgreSQL inside core.** Fewest parts, but still needs the recovery logic because orders stay in MongoDB, and core
  keeps growing.

## 1. Payments service
`backend/payments`, :8087, Spring Boot 4 with `wovely-common`, **PostgreSQL 18.7**, Flyway, and `JdbcClient`. The plan names
jOOQ or Spring Data JDBC; the ledger is a handful of hand-written SQL statements with explicit locking, so neither code
generation nor an object mapper earns its place. PostgreSQL 19.0 exists but is a first release.

### Tables
| Table | Holds | Rules enforced by the database |
|---|---|---|
| `accounts` | `AVAILABLE` per user, `ESCROW` per order, platform `TOPUP_CLEARING`, `FEES`, `MIGRATION_ADJUSTMENT`; cached balance | unique owner + kind; `ESCROW` ≥ 0 |
| `operations` | one row per request: operation key, request hash, stored answer | key is the primary key |
| `entries` | type, order id, description, time | belongs to one operation |
| `postings` | entry, account, signed cents, balance after | not zero; sums to 0 per entry (deferred trigger); a debit may not overdraw `AVAILABLE`, except a payout reversal or an imported row |
| `order_payments` | buyer, seller, paid / refunded / released cents, `OPEN` or `VOIDED` | none negative; refunded + released ≤ paid |

`entries` and `postings` reject `UPDATE` and `DELETE` through a trigger. Escrow is per order rather than per user (the plan's
wording): an order can then never give back more than it holds, and checkouts don't all lock one row.

**Concurrency**: one transaction per operation, `READ COMMITTED`, rows locked in a fixed order (`order_payments`, then
accounts by id). That gives the same result as `SERIALIZABLE` here, without retry loops.

### Movements
| Operation (key) | Postings | Shown in the wallet as |
|---|---|---|
| Top-up (`topup:{userId}:{Idempotency-Key}`) | clearing → user | `TOP_UP` |
| Hold (`hold:{orderId}`) | buyer → escrow | `PAYMENT` |
| Change hold (`edit:{orderId}:{n}`) | the difference, either way | `PAYMENT` / `REFUND` |
| Void (`void:{orderId}`) | escrow → buyer; blocks a hold that arrives later | `REFUND` |
| Release (`release:{orderId}`) | escrow → seller | `PAYOUT` |
| Refund (`refund:{orderId}`, `return:{returnId}`) | escrow → buyer; if already paid out, seller → escrow first | `REFUND`, `PAYOUT_REVERSAL` |

Repeating a key returns the stored answer; the same key with other content is a 422. Payments works out "what is left"
itself, under the lock, so refund and release give the same totals in either order. A seller's balance can still go below
zero after a reversal, as today.

### Endpoints
- Public, through the gateway: `GET /api/wallet`, `GET /api/wallet/transactions`, `POST /api/wallet/top-up`, unchanged.
  Top-up leaves core's `IdempotencyFilter`: the operation key does that job, with the same header, replay marker, 400 and 422.
- Admin: `GET /api/admin/payments/trial-balance`: totals per account kind, their sum (must be 0), and accounts whose cached
  balance differs from their postings. No screen yet.
- Internal (service key): hold, change hold, void, seed top-up, import.

A banned user's token works here until it expires (at most 15 min), as in the other services that trust the token.

## 2. Checkout saga (core)
A new `checkouts` collection holds the saga, including the complete future order. **The order is inserted only after the money
is held**, so sellers, queries and notifications never see an unpaid one.

```
RESERVING ──► HOLDING ──► CONFIRMING ──► DONE        (kept 7 days)
    └────────────┴──► COMPENSATING ──► FAILED
```

1. Validate and price as today, then insert the checkout (`RESERVING`).
2. Reserve each line at inventory with operation id `checkout:{orderId}:{line}`.
3. `HOLDING`: hold the money at payments.
4. `CONFIRMING`: insert the order with its known id, PENDING and paid, with its event in the outbox. Then `DONE`.

Any failure before step 4 compensates: void the hold, undo each reservation. Every state change is an atomic
"from X to Y" update, so the request and the recovery job can't both decide.

**Recovery**: a job every minute (`@SchedulerLock`) takes checkouts untouched for 2 minutes (each step touches the checkout, and
a call to another service gives up after 7 s). `CONFIRMING` goes forward, because the money is held; everything else is
compensated, and compensation is repeated until inventory and payments have both accepted it.

| What fails | Result | Buyer sees |
|---|---|---|
| Not enough stock / money | compensated at once | 409, as today |
| Inventory or payments unreachable, or no answer | compensated, now or by recovery; undo and void also cover a request that arrives late | 503 "not placed"; money held by a lost answer comes back when payments is reachable |
| Core dies before `CONFIRMING` | recovery compensates | lost connection |
| Order can't be inserted after the hold | recovery finishes it | **504**, "may have gone through" |
| Core dies in `CONFIRMING` | recovery finishes it | lost connection; the order appears |

The 504 matters: a 503 would free the idempotency key, and a retry could place a second order. `IdempotencyFilter` will keep
the key claimed on 504; the SPA already keeps its key and shows the right message.

## 3. After checkout: instructions travel with the order
`transition` and `ReturnService` stop calling other services. They add messages to the order's existing outbox, in the same
save as the status:
- `SettlementRequested` (refund what is left, refund an amount, release) → payments.
- `StockReleaseRequested` → inventory, with an operation id. Order cancellations and returns no longer use
  `stock_release_retries`.

Delivery is at least once and both consumers apply an operation once. Rejected messages go to a dead-letter queue. Refunds
and restocks therefore arrive a moment after the click (normally under a second).

- **Version check on `Order`** (`@Version`): when two changes collide, the second gets 409 "This order just changed. Reload
  and try again". Without it, an overwritten save could drop a money instruction. Existing orders get version 0 at start-up,
  because Spring Data treats a missing version as a new document.
- **Returns**: the order remembers which return ids it has refunded, so repeating a half-finished refund can't count twice.
- **Seller edits** stay direct calls, because the buyer may not have enough money. The order is marked before the hold changes
  and the mark goes away with the save; a job resets the hold to the saved order's total if a mark is left behind.
- **Order timers** may retry: a failed run has changed nothing, so it gives its claim back. Claims left by a crash expire
  after 15 minutes. This replaces point 3 of ADR 0016.
- `paidCents` stays on the order; `payoutCents` and `walletRefundedCents` are no longer written.

## 4. Inventory
`reserve` and `release` accept an optional operation id, and a new `undo` reverses a reservation. Ids go into a list on the
stock item (last 500), in the same atomic update as the quantity, so a repeat changes nothing. An `undo` that finds no
reservation records itself, so a late `reserve` is refused. `StockLedger` stays the only writer (ADR 0001).

Limit: a message repeated after 500 newer operations on the same item would count again. Repeats normally come within
seconds; replaying an old dead-letter message by hand needs a check first.

## 5. Moving the existing money
Core runs this once at start-up, under a lock; payments never reads MongoDB.
1. Send every `wallet_transactions` row, oldest first, as a ledger entry with its original time and key `mongo:{id}`.
   Each old type maps to one movement above, so wallet history stays visible and escrow falls out per order.
2. Compare each user's result with `wallets.balanceCents`. If they differ, post the difference against
   `MIGRATION_ADJUSTMENT`, so nobody's visible balance changes, and log it.
3. Compare each order's escrow with its counters. Differences are **reported, not corrected**.
4. Require a trial balance of 0, then record the migration as done.

Until it is done, checkout and money actions answer 503. It can be interrupted and repeated. The old collections stay
untouched as a read-only backup for one release, and `WalletService` is deleted. Going back to the old version after new
money has moved would lose those movements, so a backup comes first.

## 6. Wiring
- **Compose**: `postgres` (18.7-alpine, volume, healthcheck, no host port; published by `docker-compose.dev.yml`) and
  `payments`. Core waits for payments. New required secret `PAYMENTS_DB_PASSWORD` in `.env`.
- **Gateway**: `/api/wallet/**` and `/api/admin/payments/**` → payments.
- **Build**: reactor module, `backend/Dockerfile`, CI matrix and compose job, `make infra`, `make openapi`.
- **Observability**: checkouts stuck for over 10 minutes and ledger imbalance, each with an alert rule and a rule test.
- **Docs**: ADR 0010; amendments to 0001, 0016 and 0017; AsyncAPI; README; CLAUDE.md. Diagrams: C4 02, 03 and 05, a
  component diagram for payments, `er/payments-ledger`, `er/mongo-collections`, `sequence/checkout-saga` (replaces
  `checkout-stock-deduction`), `cancel-auto-restock`, `return-request`, `order-timers`, `state/checkout-status`,
  `activity/checkout`, deployment, packages.

## 7. Tests
- **Ledger (real PostgreSQL)**: every movement balances; unbalanced, edited or overdrawing rows are refused by the database
  itself; 50 simultaneous holds on one account never overdraw it; a repeated key moves money once; refund and release in
  either order give the same totals; a hold after a void is refused.
- **Saga**: a failure and a crash at each step, the recovery job racing the live request, two core instances.
- **Instructions**: payments down during a cancel, duplicate delivery, two colliding order changes.
- **Inventory**: repeated reserve, release and undo; undo before a late reserve.
- **Migration**: a MongoDB ledger with every type, a negative seller balance and a deliberate mismatch; interrupted and repeated.
- **Postman**: wallet requests against payments; refund checks wait for the result; trial balance is 0 at the end of the
  scenario, with 401 and 403 cases. Playwright keeps its mocks, plus the 504 path.

## 8. Build order
Each step leaves the system working.
1. Payments service with ledger, API and infrastructure, not used yet.
2. Operation ids and `undo` in inventory.
3. The switch, as one change because two wallets must never both be live: saga, instructions, order version check and
   migration. The version check can't come earlier: while money still moves before the save, a refused save would leave the
   order open with its money already returned.
4. Timers retry, alerts, remaining diagrams. (ADR 0010 and the new service's own diagrams come with step 1.)

Plan: `docs/superpowers/plans/2026-12-13-payments-ledger.md`.

## Left to the builder
SQL details, class names, message wording and batch sizes.
