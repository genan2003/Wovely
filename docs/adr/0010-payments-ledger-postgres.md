# ADR 0010 — Payments: a double-entry ledger in PostgreSQL, and a checkout saga run by core

- **Status**: accepted (2026-12-13) · PLAN.md 8.4. In use since the switch from MongoDB on the same day.
- **Design**: `docs/superpowers/specs/2026-12-13-payments-ledger-design.md`

## Context
Wallet money lives in MongoDB as a balance plus a list of transactions, written separately from the order it belongs to. A
crash in between can lose or repeat a payment, and nothing can prove that the totals are right. Disputes (9.2) and
commission (9.4) need both.

## Decision
1. **A payments service** (`backend/payments`, :8087) becomes the only owner of balances.
2. **PostgreSQL 18 with double entry.** Every movement is an entry whose postings add up to zero. Constraints and triggers,
   not only Java, refuse unbalanced, edited or overdrawing entries; a posting moves the balance itself, so a balance can't
   disagree with its history.
3. **Escrow per order**, not per user: an order can't give back more than it holds, and checkouts don't share a locked row.
4. **One transaction per operation key.** Repeating a request returns the first answer. Rows are locked in a fixed order under
   `READ COMMITTED`, which needs no retry loops, unlike `SERIALIZABLE`.
5. **Plain SQL through `JdbcClient`**, schema by Flyway. There are few statements and their locking matters.
6. **Core orchestrates checkout** as a stored saga: reserve stock, hold money, then create the order. Later refunds and
   payouts travel in the order's outbox.

## Alternatives
- **Keep MongoDB**: would need a replica set for transactions and still has no constraints across documents.
- **PostgreSQL inside core**: fewer parts, but orders stay in MongoDB, so the recovery logic is needed anyway.
- **All steps over RabbitMQ**: copes better with outages, but the buyer waits for an answer that comes later.
- **jOOQ or Spring Data JDBC**: code generation or object mapping for a handful of statements.

### How it turned out
- **The order is stored last**, after the money is held, so nobody can see an unpaid one. Every step is noted in `checkouts`
  before it is taken; `CheckoutRecoveryJob` finishes or undoes what was interrupted (2 minutes without a sign of life).
- **503 and 504 mean different things at checkout.** 503: nothing was placed. 504: the money is held and the order will be
  stored; the idempotency key stays claimed, so trying again can't place a second one.
- **Refunds, payouts and restocks are instructions** (`SettlementRequested`, `StockReleaseRequested`) in the order's outbox. They
  exist if and only if the order was saved, which needs an optimistic lock on `Order` (`version`). Core declares the
  receivers' queues too, because RabbitMQ drops messages without one, and receivers wait out a database outage.
- **A new ledger is closed** until core has handed over the old wallets. Core does that before it accepts requests and doesn't
  start if it can't. Differences between a wallet and its transactions are booked on `MIGRATION_ADJUSTMENT`; people keep
  the balance they saw. `wallets` and `wallet_transactions` stay as a read-only backup for one release.
- **Starting over in development**: the ledger and the marker `migrations/wallet-to-payments-v1` in MongoDB belong together.
  Delete both volumes, not one: with only PostgreSQL gone, the ledger stays closed (503).

- **Three alerts** watch it: `CheckoutStuck` (unfinished for over 10 minutes), `LedgerUnbalanced` (`LedgerCheckJob`, every 5 minutes)
  and `OrderInstructionDeadLettered` (a refund, payout or restock that was given up on).

## Consequences
- + The trial balance (`GET /api/admin/payments/trial-balance`) proves the books at any time.
- − A second database to run and back up (PLAN.md 10.8), and a new required secret, `PAYMENTS_DB_PASSWORD`.
- − Checkout needs payments to be up. Cancelling and refunding don't.
- − Refunds arrive a moment after the click, normally within a second.
- − Going back to the version before the switch loses money moved since. Back up both databases first.
- − Business rules in triggers are easy to overlook: `LedgerSchemaIT` documents each one.
- − Top-ups share one clearing row, so they run one after another. Fine for this load; it can be split later.
