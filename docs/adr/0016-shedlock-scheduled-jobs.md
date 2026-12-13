# ADR 0016 — ShedLock for jobs that must run on one instance at a time

- **Status**: accepted (2026-12-13) · PLAN.md 10.3

## Context
The order timers cancel orders nobody confirmed and complete delivered ones. Both move money and stock. Core's earlier
`@Scheduled` jobs are safe to run on several replicas because each is a single atomic update; these are not.

## Decision
1. **ShedLock 7 with the MongoDB provider** (`shedlock-spring`, `shedlock-provider-mongo`). `@SchedulerLock` on a
   `@Scheduled` method takes a lock document in the `shedLock` collection, so the job runs on one instance at a time.
   MongoDB is already there; no new infrastructure. The lock expires after 15 minutes if its holder dies.
2. **A per-order claim as well.** A lock can expire while a slow run is still working. `OrderTimerStore#claim` sets
   `timerClaimedAt` in one atomic update that also re-checks that the order is still due, so two runs never settle the
   same order.
3. **A failed order is not retried automatically.** The claim stays if a run fails halfway: the wallet and the order are
   separate documents, so a retry could refund or pay twice. The job logs an ERROR with the order id; an admin checks the
   wallet ledger and settles the order (any status change ends the claim).

### Amended 2026-12-14 (PLAN.md 8.4, ADR 0010): points 2 and 3 no longer apply
Since the payments switch, money and stock follow the saved order: a run that fails before the save has changed nothing, the
order's version refuses a save based on an outdated copy, and every refund or payout has a key that is carried out once. So
- the **claim is gone**. Two overlapping runs can't settle an order twice, because only one save succeeds;
- a **failed order is retried** by the next run, without a person. Orders left claimed by an earlier crash are picked up too.

ShedLock stays: it saves every replica from scanning and racing.

## Alternatives
- **Quartz (clustered)**: needs a JDBC store or a third-party Mongo one, and we don't need its calendars or triggers.
- **Redis lock**: core doesn't use Redis today.
- **RabbitMQ delayed messages**: one message per order, hard to change once queued, and nothing covers existing orders.
- **Only the claim, no lock**: correct, but every replica would scan and race on every run.

## Consequences
- + New "once per cluster" jobs need one annotation.
- − ~~Orders whose timer failed need a person~~ (solved, see the amendment).
- − ~~A seller who confirms in the same instant can be overwritten~~ (solved: orders have a version since PLAN.md 8.4).
