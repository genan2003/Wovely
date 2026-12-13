# ADR 0018 — Disputes are stored inside the order

- **Status**: accepted (2026-12-14) · PLAN.md 9.2
- **Design**: `docs/superpowers/specs/2026-12-14-disputes-design.md`

## Context
A dispute changes three things at once: its own state, the order's status, and who gets the money. MongoDB runs without
multi-document transactions here, and the money instructions already live in the order's outbox (ADR 0010).

## Decision
1. **`Order.dispute`, at most one.** A decision, the new status and the refund or payout are one save, protected by the order's
   version. Of two people deciding at the same moment one succeeds; the other changes nothing.
2. **Only `DisputeService` moves an order into or out of `DISPUTED`.** No buyer, seller, timer or admin action is allowed from there.
3. **Messages are added with an atomic `$push`**, so people writing at once don't collide. They are never changed or deleted.
4. **Sellers can't complete orders any more.** It released the escrow to themselves.

## Alternatives
- **A `disputes` collection**: allows several per order, but a decision needs two saves and repair logic, as returns do.
- **Extending returns**: doesn't fit a parcel that never arrived.

## Consequences
- + No repair job and no half-decided disputes.
- − One dispute per order. A withdrawn one can be opened again and continues the same thread.
- − Orders get larger: at most 50 messages of 2000 characters.
- − If the buyer completed the order before disputing it, the seller was paid already. A refund then comes out of the seller's
  balance, which may go below zero.
