# Disputes — design (PLAN.md 9.2)

Status: **approved 2026-12-14** (approach A: the dispute lives inside the order). Plan:
`docs/superpowers/plans/2026-12-14-disputes.md`.

## Intent
Escrow protects a buyer only if they can say "stop" before the seller is paid. Give buyers a way to dispute an order, let
both sides show evidence, and let an admin decide who gets the money.

## Problems in today's code
1. **A seller can pay themselves.** `OrderStatusPolicy` lets a seller move their own order SHIPPED → DELIVERED → COMPLETED,
   which releases the escrow without the buyer. The seller's page only offers "delivered", but the API accepts both.
2. **A dispute is an admin's flag** (`isDisputed`, `disputeReason`). Buyers can't open one; there is no answer, evidence or deadline.
3. **Lost parcels have no way out.** A SHIPPED order nobody confirms stays SHIPPED forever, with the money held.
4. **A denied return is final**, decided by the seller alone.
5. **Admins can only refund everything.** Payments can already refund a part (`REFUND_AMOUNT`).

## Goals
- A buyer can dispute an order that didn't arrive, isn't as described, or whose return was denied.
- While a dispute is open nothing else happens to the order: no payout, return, edit or status change.
- Every dispute ends: the seller refunds, the buyer withdraws, or an admin decides.
- The decision, the money and the order status are saved together and carried out once.
- Only the buyer, the seller and admins can read a dispute.

## Non-goals
Sending goods back as part of a dispute (that is what returns are for), automatic decisions, appeals against an admin's
decision, video or document evidence, emails to admins, several disputes on one order.

## Anti-goals
- A second way to move order money next to the order's outbox.
- An admin reading the private chat because of a dispute. Chats stay readable only after a report (README, Story 1).
- A seller who can delay or prevent a dispute by changing a date or a status.

## Approaches
- **A. Inside the order (chosen).** Decision, refund and status are one save, protected by the order's version. One dispute per
  order; orders get larger.
- **B. Own collection.** Closest to the plan's wording and open to several disputes, but the decision needs two saves and the
  repair logic that returns need.
- **C. Extend returns.** Reuses screens, but doesn't fit "not received", where nothing can be sent back.

## 1. Lifecycle

| From | What happens | To |
|---|---|---|
| — | buyer opens | `OPEN` |
| — | admin opens (today's "Mark as disputed") | `UNDER_REVIEW` |
| `OPEN` | seller contests, or 72 hours pass | `UNDER_REVIEW` |
| `OPEN`, `UNDER_REVIEW` | seller refunds | `REFUNDED` |
| `OPEN`, `UNDER_REVIEW` | whoever opened it withdraws | `WITHDRAWN` |
| `UNDER_REVIEW` | admin decides | `REFUNDED`, `SELLER_PAID` or `SPLIT` |
| `WITHDRAWN` | buyer opens again | `OPEN` |

This is shorter than the plan's list: `SELLER_RESPONDED` is dropped, because a contested dispute goes straight to an admin.
`WITHDRAWN` is new: the parcel may simply arrive.

While a dispute is open the order has status **DISPUTED** (it exists already, and no buyer or seller action is allowed from it). The
dispute remembers the status before and gives it back on withdrawal. Only the dispute service moves an order into or out
of DISPUTED; admin interventions on such an order answer 409 "Decide the dispute instead".

| Ends as | Money | Order |
|---|---|---|
| `REFUNDED` (seller agreed, or admin) | everything not refunded yet → buyer, delivery included | REFUNDED |
| `SELLER_PAID` | what is held → seller | COMPLETED |
| `SPLIT` | an amount chosen by the admin → buyer, the rest → seller | COMPLETED |
| `WITHDRAWN` | nothing | as before |

The first three are final: no new dispute and no return on that order. Refunding doesn't restock, because the goods left the seller.

### When a buyer can open one
| Reason | Order | From | Until |
|---|---|---|---|
| `NOT_RECEIVED` | SHIPPED | shipping date + the days promised by the chosen delivery | no limit |
| `NOT_RECEIVED` | DELIVERED | at once | 30 days after delivery |
| `NOT_AS_DESCRIBED` | DELIVERED, COMPLETED | at once | 30 days after delivery |
| `RETURN_DENIED` | DELIVERED, COMPLETED | the return was denied | the later of 30 days after delivery and **7 days after the denial** |

- The promised days come from the delivery option, not from `estimatedDeliveryDays`, which the seller can change to up to a year.
- The 7 days are an addition to what we agreed: a return may be denied after day 30, and the buyer would have no time to
  react. The completion timer waits for them too. `ReturnRequest` gets the date it was decided.
- Not possible: without payment through the wallet, while a return is in progress, or once a dispute was decided.
- If the buyer already completed the order, the seller has been paid and nothing can be frozen. A refund is then taken back from
  the seller's balance, as with returns, and the balance may go below zero.

### The seller's answer
Within **72 hours** (`DISPUTE_RESPONSE_TIME`): refund everything, or contest with a statement. Without an answer the dispute goes to an
admin, marked "seller didn't answer"; it isn't refunded automatically. A seller can still agree to refund while an admin is
reviewing.

### Completing orders
`DELIVERED → COMPLETED` is no longer allowed for sellers. It happens through the buyer, the 30-day timer or an admin. Sellers may still
mark an order delivered: that starts the clock, and lets the buyer dispute at once.

## 2. Data
`Order.dispute` (embedded, at most one):

| Field | |
|---|---|
| `state`, `reason`, `openedBy` (BUYER or ADMIN) | |
| `openedAt`, `respondBy`, `sellerSilent` | |
| `previousStatus` | the status to give back on withdrawal |
| `messages[]` | author id and role, time, text (≤ 2000), up to 5 photos; at most 50 messages |
| `decidedAt`, `decidedBy`, `refundCents`, `explanation` | the decision; the explanation is shown to both sides |

- A statement is simply the first message of its author. Messages can't be edited or deleted: they are evidence.
- Adding a message is one atomic `$push` that only succeeds while the dispute is open, so two people writing at once don't collide.
- Opening again after a withdrawal continues the same thread with a new reason and a new deadline.
- `isDisputed` and `disputeReason` stay in the order's JSON, derived from the dispute, so older clients keep working.
- **Existing disputed orders** become disputes `UNDER_REVIEW`, opened by ADMIN, at start-up. The previous status comes from the timeline.

## 3. Money
Nothing new moves money. The dispute service changes the order in memory and adds the instructions that exist already:
`refundAll`, `release`, and for a split `REFUND_AMOUNT` with key `dispute:{orderId}` plus `release`. Payments carries out each
once, in any order. A split must be more than 0 and less than what hasn't been refunded yet; otherwise 400. Payments shows it
in the wallet as "Dispute refund for order …".

Two decisions at the same moment, a decision against a withdrawal, or the timer against an opening buyer: the order's version
lets one through, and the other gets 409 with no effect.

## 4. Evidence photos
A new media purpose `DISPUTE`: private, for buyers and sellers, attached to `dispute:{orderId}`. Photos are attached before the save and
released if it fails, as for reviews. Their links are only in the dispute's own response, never in order lists.

Limit, as for all photos: a signed link works for whoever has it. Uploads are also re-encoded without metadata, so a photo
can't prove when or where it was taken; the form says so.

## 5. API (core)
| Request | Who | |
|---|---|---|
| `POST /api/orders/{id}/dispute` `{reason, text, photos}` | buyer | 201; 409 too early, too late or already decided |
| `GET /api/orders/{id}/dispute` | buyer, seller, admin | the thread; 404 if there is none |
| `POST /api/orders/{id}/dispute/messages` `{text, photos}` | buyer, seller, admin | 409 once it ended |
| `POST /api/orders/{id}/dispute/response` `{action: REFUND or CONTEST, text, photos}` | seller | text required to contest |
| `POST /api/orders/{id}/dispute/withdraw` | buyer; admin if an admin opened it | |
| `GET /api/admin/disputes?state&page` | admin | under review first, oldest first |
| `POST /api/admin/disputes/{orderId}/decision` `{outcome, refundAmount, explanation}` | admin | explanation required |

Orders carry a short summary: `{state, reason, respondBy, refundAmount, canOpen, openableFrom}`. The server decides `canOpen`, so the
pages don't repeat the rules. The admin interventions `MARK_DISPUTED` and `RESOLVE_DISPUTE` remain as shortcuts: the first opens a
dispute `UNDER_REVIEW` as ADMIN; the second withdraws one an admin opened, and is a 409 for a buyer's dispute.

Everything an admin does is in the audit trail, and so are openings, answers and endings.

## 6. Deadline
A job next to the order timers (`@SchedulerLock`) moves `OPEN` disputes past `respondBy` to `UNDER_REVIEW`. Like the timers it can fail
and run again, because nothing happens unless its save succeeds.

## 7. Notifications
A new event `DisputeChanged` in the order's outbox, with ids only:

| What happened | Who hears |
|---|---|
| opened by the buyer | seller, with the deadline |
| opened by an admin | both |
| contested | buyer |
| 72 hours passed | both |
| new message | the others, at most once an hour per author (amended in step 3: per dispute, a quick answer would go unannounced) |
| refunded by the seller | buyer |
| withdrawn | seller; the buyer too if an admin withdrew it |
| decided | both |

A new type `DISPUTE_UPDATE` in the preferences: inbox and email, on by default. `OrderStatusChanged` into or out of DISPUTED notifies nobody;
otherwise a withdrawal would announce "your order was delivered" again.

## 8. Screens
One page, `/orders/:id/dispute`, for all three roles; what can be done there depends on who is looking.

```
 Problem with order ORD-1734… · Ana's Looms                   [ Waiting for the seller ]
 Not as described · opened 14 Dec                        Seller answers by 17 Dec, 14:20
 ───────────────────────────────────────────────────────────────────────────────────────
 Mara (buyer)                                                           14 Dec, 14:20
 The scarf is a different green from the photos.                        [img] [img]

 Ana (seller)                                                           15 Dec, 09:05
 Colours vary with each dye bath; the listing says so.                  [img]
 ───────────────────────────────────────────────────────────────────────────────────────
 [ Write a message …                                        ]  [ Add photos ]  [ Send ]

 Buyer:   [ Withdraw ]
 Seller:  [ Refund 45.00 RON ]  [ Contest ]
 Admin:   ( ) Refund the buyer  ( ) Pay the seller  ( ) Split: [____] RON to the buyer
          Explanation for both sides [____________]                     [ Decide ]
```

- **Buyer's orders**: "Report a problem" where it is possible, else "You can report a missing parcel from 18 Dec". Open disputes link to the page.
- **Seller's orders**: a badge "Answer by …" and a filter for disputed orders.
- **Admin**: a new section "Disputes" with the number waiting, next to Returns.
- Refunding, withdrawing and deciding ask for confirmation and name the amount. Built with the existing photo uploader and gallery, in
  light and dark, down to 360 px, accessible.

## 9. Tests
- **Rules**: every state × actor × action; every row of "when a buyer can open one", on both sides of each date; a seller can't complete.
- **Money** (real MongoDB and broker): each ending, before and after payout, after a partial return, split limits; repeating changes nothing.
- **Races**: two admins, decision against withdrawal, opening against the timer, two messages at once.
- **Access**: another buyer, another seller and a visitor for every request; photos of somebody else; dispute photos not public.
- **Frozen**: confirm, complete, cancel, edit, return, label and admin intervention on a disputed order.
- **Start-up**: old disputed orders become disputes, once.
- **Postman**: the whole story, with refusals; trial balance still 0. **Playwright**: buyer opens with a photo, seller contests, admin
  splits; accessibility of the page for each role.

## 10. Build order
1. Rules and money in core: seller can't complete, the dispute inside the order, decisions, deadline job, start-up conversion.
2. Evidence: media purpose, messages with photos.
3. Notifications.
4. Screens.
5. ADR 0018, diagrams (`state/dispute-status`, `sequence/dispute-resolution`, `state/order-status`, `class/domain-core`,
   `er/mongo-collections`, all three `usecase` diagrams, C4 03), README, CLAUDE.md.

Each step leaves the system working. Steps 1 to 3 can be used through the API before the screens exist.

## Left to the builder
Wording of messages and notifications, layout details within the design direction, class names.
