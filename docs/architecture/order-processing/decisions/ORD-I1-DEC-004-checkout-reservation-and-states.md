# ORD-I1-DEC-004 — Two-step checkout, stock reservation and states

> **Status:** Accepted by the product owner, 2026-12-03
> **Amended:** 2026-12-04, rule 6: `FAILED` refunds are final and alert a person; they are not retried (PR #11 review).
> **Amended:** 2026-12-04, rules 5, 6 and 15, after the COM-98 Stripe spike. The product owner accepted the changes on 2026-12-04.
> **Amended:** 2026-12-08, rule 5, during COM-101: extension E1 also covers never-charged attempts (`NOT_CHARGED`), not only declines. The I1 core does not change. See the [COM-101 record](../discussion-records/2026-12-07-com-101-fault-testing.md), section 11.
> **Amended:** 2026-12-07, state diagram and rules 3 and 4, and new rule 18, after COM-100 (diagram corrected after the PR #17 review): `PAYMENT_NOT_COMPLETED`, `NOT_CHARGED` and `STOCK_UNAVAILABLE`. See the [COM-100 record](../discussion-records/2026-12-07-com-100-ui-prototype.md), sections 7 to 10.
> **Supersedes:** the single-call checkout first proposed in this session

```mermaid
stateDiagram-v2
    [*] --> AWAITING_PAYMENT: POST /checkouts<br/>create order + reserve all lines (one transaction)
    AWAITING_PAYMENT --> CONFIRMED: payment succeeded, no cancel request
    AWAITING_PAYMENT --> CANCELLED: declined / expired with no live attempt / customer cancel / never charged / paid after a cancel request (refund)
    AWAITING_PAYMENT --> PAYMENT_UNKNOWN: provider reply lost
    PAYMENT_UNKNOWN --> CONFIRMED: resolver finds success, no cancel request
    PAYMENT_UNKNOWN --> CANCELLED: resolver finds a decline, cancels a PaymentIntent that was never charged, or finds success after a cancel request (refund)
    CONFIRMED --> [*]
    CANCELLED --> [*]
```

## Decisions

| # | Decision |
| --- | --- |
| 1 | **Two steps.** `POST /checkouts` creates the order and reserves all lines in one transaction. It returns `AWAITING_PAYMENT` and `expiresAt`. `POST /orders/{id}/payment-attempts` takes payment. |
| 2 | If any line lacks stock, the checkout transaction rolls back and **no order exists**. Only the idempotency result is stored. |
| 3 | Order states: `AWAITING_PAYMENT`, `PAYMENT_UNKNOWN`, `CONFIRMED`, `CANCELLED` with a reason (`PAYMENT_DECLINED`, `PAYMENT_NOT_COMPLETED`, `RESERVATION_EXPIRED`, `CUSTOMER_CANCELLED`, `STOCK_UNAVAILABLE`). |
| 4 | Payment attempt states: `CREATED` (saved before the provider call), `SUCCEEDED`, `DECLINED`, `NOT_CHARGED`, `UNKNOWN`. `UNKNOWN` resolves only through the resolver. `NOT_CHARGED` is final: the provider never tried the card, and the PaymentIntent is cancelled (ORD-I1-DEC-005 rule 11). |
| 5 | A decline cancels the PaymentIntent, then cancels the order and releases stock (I1 core). A declined PaymentIntent stays usable and can still succeed later (seen in the spike), so it is cancelled before the stock is released (rule 13). If the cancel call fails, rule 13 applies: the stock stays reserved and the order stays due. Retry on the same order is extension E1: the order stays open until `expiresAt`, with a partial unique index allowing at most one non-final attempt per order. In E1 the PaymentIntent is not cancelled after a decline, because the retry uses it again. **E1 also covers never-charged attempts** (`NOT_CHARGED`, ORD-I1-DEC-005 rule 11; fault scenarios F05, F07, F08 (b), F24): the PaymentIntent is still cancelled, the order returns to `AWAITING_PAYMENT` until `expiresAt`, and the shopper's next Pay creates a new attempt with a new PaymentIntent. E1 design points, not yet decided: a limit of attempts per order (against card testing), and the shopper's message. In the I1 core, both cases cancel the order and the shopper checks out again. |
| 6 | Refunds are a separate **Refund** record (`PENDING`, `SUCCEEDED`, `FAILED`) with its own idempotency key and an amount, so I3 can add partial refunds. Allowed changes: `PENDING` → `SUCCEEDED`, `PENDING` → `FAILED`, and `SUCCEEDED` → `FAILED` (Stripe reported a refund as failed about 2 minutes after `succeeded` in the spike). Every change to `FAILED` has the same alert and gauge (ORD-I1-DEC-005 rule 10). A database check keeps refunds at or below the captured amount. A refund has no `next_check_at` of its own: its order stays due until every refund is settled, and `recover(order)` retries it (see ORD-I1-DEC-005 rules 1 and 10). `FAILED` means only that the payment provider reports the refund itself as failed (for example, the card is closed). It is final for that refund record and is **not** retried: a same-key replay returns the saved first reply (which can be the earlier `succeeded` body), and a new key is refused with `400` (seen in the spike). A timeout, `5xx` or `429` is not `FAILED`: the refund stays `PENDING` and is retried with the same key. |
| 7 | **Stock model:** `stock_item(sku, on_hand, reserved)` with `CHECK (reserved >= 0)` and `CHECK (on_hand >= reserved)`, plus `stock_reservation` rows (`ACTIVE`, `RELEASED`, `ALLOCATED`) with `expires_at`. |
| 8 | **Reserve** is one atomic conditional update per line, in SKU order: `UPDATE … SET reserved = reserved + :q WHERE sku = :s AND on_hand - reserved >= :q`. Zero rows changed means not enough stock. |
| 9 | Allocate on confirm: `on_hand -= q`, `reserved -= q`. Release on cancel or expiry: `reserved -= q`, guarded on `status = 'ACTIVE'`. |
| 10 | Isolation level stays `READ COMMITTED`. A waiting `UPDATE` re-checks its `WHERE` on the new row version, so no retry loop is needed. |
| 11 | A stock reservation is a business hold that lasts minutes. It holds no database lock. Database locks last only for one short transaction and never span a provider call. |
| 12 | Reservation TTL is **10 minutes**, configurable, computed from an injected `Clock`. |
| 13 | **Stock release rule:** stock is released only when the order has no non-final payment attempt. The money is settled first (retrieve, then cancel the PaymentIntent), then the stock. If the provider cannot be reached, the stock stays reserved and an alert fires. |
| 14 | The payment request and the expiry sweep both start with `SELECT … FOR UPDATE` on the order row and read the clock **after** taking the lock. The payment attempt commits as `CREATED` **before** the provider call. |
| 15 | A payment request after `expiresAt` gets `409` and never calls the provider. The sweep ignores attempts younger than a grace period of about twice the total provider call time. The total includes every SDK retry, so the grace period must cover all tries; the values belong to the low-level design. |
| 16 | Customer cancel (`POST /orders/{id}/cancellation`): cancel at once when no attempt is live; otherwise record `cancel_requested_at`, return `202` and settle the money first. A payment that already succeeded is refunded. A cancel after `CONFIRMED` returns `409` in I1. |
| 17 | Hot-SKU scaling (unit rows with `SKIP LOCKED`, split counters, admission queue) waits for I5 load-test evidence. I1 measures stage latency and connection hold time from day one. |
| 18 | **Paid, but no stock.** This can happen only through a bug or a manual edit, because of rule 13. If a payment succeeded and the stock for the unconfirmed order is gone, the order becomes `CANCELLED (STOCK_UNAVAILABLE)`, a Refund record is created and the customer is notified. The order never returns to a pending state. The notification itself is not designed yet. |

## Costs

| # | Cost | Why it is accepted |
| --- | --- | --- |
| 1 | Abandoned checkouts keep stock out of sale for up to 10 minutes | A shopper who reaches the payment page is guaranteed the item |
| 2 | A provider outage keeps some stock reserved longer | Taking money for an order we cannot fill is worse |
| 3 | A hot SKU queues on one row | Correct under any concurrency; latency is measured and addressed in I5 |
