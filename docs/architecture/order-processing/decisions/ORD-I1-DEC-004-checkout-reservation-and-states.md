# ORD-I1-DEC-004 — Two-step checkout, stock reservation and states

> **Status:** Accepted by the product owner, 2026-12-03
> **Supersedes:** the single-call checkout first proposed in this session

```mermaid
stateDiagram-v2
    [*] --> AWAITING_PAYMENT: POST /checkouts<br/>create order + reserve all lines (one transaction)
    AWAITING_PAYMENT --> CONFIRMED: payment succeeded
    AWAITING_PAYMENT --> CANCELLED: declined / expired with no live attempt / customer cancel
    AWAITING_PAYMENT --> PAYMENT_UNKNOWN: provider reply lost
    PAYMENT_UNKNOWN --> CONFIRMED: resolver finds success
    PAYMENT_UNKNOWN --> CANCELLED: resolver finds failure or cancels the PaymentIntent
    CONFIRMED --> [*]
    CANCELLED --> [*]
```

## Decisions

| # | Decision |
| --- | --- |
| 1 | **Two steps.** `POST /checkouts` creates the order and reserves all lines in one transaction. It returns `AWAITING_PAYMENT` and `expiresAt`. `POST /orders/{id}/payment-attempts` takes payment. |
| 2 | If any line lacks stock, the checkout transaction rolls back and **no order exists**. Only the idempotency result is stored. |
| 3 | Order states: `AWAITING_PAYMENT`, `PAYMENT_UNKNOWN`, `CONFIRMED`, `CANCELLED` with a reason (`PAYMENT_DECLINED`, `RESERVATION_EXPIRED`, `CUSTOMER_CANCELLED`). |
| 4 | Payment attempt states: `CREATED` (saved before the provider call), `SUCCEEDED`, `DECLINED`, `UNKNOWN`. `UNKNOWN` resolves only through the resolver. |
| 5 | A decline cancels the order and releases stock (I1 core). Retry on the same order is extension E1: the order stays open until `expiresAt`, with a partial unique index allowing at most one non-final attempt per order. |
| 6 | Refunds are a separate **Refund** record (`PENDING`, `SUCCEEDED`, `FAILED` and retried) with its own idempotency key and an amount, so I3 can add partial refunds. A database check keeps refunds at or below the captured amount. A refund has no `next_check_at` of its own: its order stays due until every refund is settled, and `recover(order)` retries it (see ORD-I1-DEC-005 rules 1 and 10). |
| 7 | **Stock model:** `stock_item(sku, on_hand, reserved)` with `CHECK (reserved >= 0)` and `CHECK (on_hand >= reserved)`, plus `stock_reservation` rows (`ACTIVE`, `RELEASED`, `ALLOCATED`) with `expires_at`. |
| 8 | **Reserve** is one atomic conditional update per line, in SKU order: `UPDATE … SET reserved = reserved + :q WHERE sku = :s AND on_hand - reserved >= :q`. Zero rows changed means not enough stock. |
| 9 | Allocate on confirm: `on_hand -= q`, `reserved -= q`. Release on cancel or expiry: `reserved -= q`, guarded on `status = 'ACTIVE'`. |
| 10 | Isolation level stays `READ COMMITTED`. A waiting `UPDATE` re-checks its `WHERE` on the new row version, so no retry loop is needed. |
| 11 | A stock reservation is a business hold that lasts minutes. It holds no database lock. Database locks last only for one short transaction and never span a provider call. |
| 12 | Reservation TTL is **10 minutes**, configurable, computed from an injected `Clock`. |
| 13 | **Stock release rule:** stock is released only when the order has no non-final payment attempt. The money is settled first (retrieve, then cancel the PaymentIntent), then the stock. If the provider cannot be reached, the stock stays reserved and an alert fires. |
| 14 | The payment request and the expiry sweep both start with `SELECT … FOR UPDATE` on the order row and read the clock **after** taking the lock. The payment attempt commits as `CREATED` **before** the provider call. |
| 15 | A payment request after `expiresAt` gets `409` and never calls the provider. The sweep ignores attempts younger than a grace period of about twice the provider timeout. |
| 16 | Customer cancel (`POST /orders/{id}/cancellation`): cancel at once when no attempt is live; otherwise record `cancel_requested_at`, return `202` and settle the money first. A payment that already succeeded is refunded. A cancel after `CONFIRMED` returns `409` in I1. |
| 17 | Hot-SKU scaling (unit rows with `SKIP LOCKED`, split counters, admission queue) waits for I5 load-test evidence. I1 measures stage latency and connection hold time from day one. |

## Costs

| # | Cost | Why it is accepted |
| --- | --- | --- |
| 1 | Abandoned checkouts keep stock out of sale for up to 10 minutes | A shopper who reaches the payment page is guaranteed the item |
| 2 | A provider outage keeps some stock reserved longer | Taking money for an order we cannot fill is worse |
| 3 | A hot SKU queues on one row | Correct under any concurrency; latency is measured and addressed in I5 |
