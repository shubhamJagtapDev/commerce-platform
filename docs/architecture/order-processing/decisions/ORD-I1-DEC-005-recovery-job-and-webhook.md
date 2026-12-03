# ORD-I1-DEC-005 — Recovery job, resolver and webhook doorbell

> **Status:** Accepted by the product owner, 2026-12-03
> **Amended:** 2026-12-03, rules 1, 7 and 10, after the design log found that a late success on a cancelled order was never refunded and that pending refunds were never retried.

Every non-final state needs an exit that does not depend on a request arriving. One `recover(orderId)` code path settles orders. Three triggers wake it.

```mermaid
flowchart LR
    J["@Scheduled job<br/>every 30 s"] -->|"claim due orders<br/>(lease)"| R["recover(orderId)"]
    W["Webhook<br/>verify, dedupe,<br/>next_check_at = now"] -->|"after commit,<br/>bounded pool"| R
    R -->|"retrieve current state"| S["Payment provider"]
    R -->|"guarded state change"| DB[("orders, attempts,<br/>reservations, refunds")]
```

## Decisions

| # | Decision |
| --- | --- |
| 1 | Each order has `next_check_at`: the time someone must look at it again. It becomes `null` only when the order is **settled**: final (`CONFIRMED` or `CANCELLED`) **and** without a `PENDING` refund. |
| 2 | A Spring `@Scheduled(fixedDelay = 30 s)` job claims up to 50 due rows with `UPDATE … WHERE id IN (SELECT … FOR UPDATE SKIP LOCKED LIMIT 50) RETURNING id`, moving `next_check_at` forward as a **lease**. No scheduler library. |
| 3 | A crashed worker's lease simply expires and the order is due again. Correctness comes from guarded state changes, not from the lease. |
| 4 | The webhook is a **doorbell**: verify `Stripe-Signature`, insert the event with a unique `event_id`, find the order through PaymentIntent `metadata`, set `next_check_at = now`, return `200`. It never acts on the event's content. |
| 5 | `recover` always **retrieves** the current PaymentIntent state from the provider and applies a guarded change. Duplicate, late and out-of-order webhooks are therefore harmless. |
| 6 | After the webhook commits, `recover` runs at once on a named, bounded executor (`payment-resolver`, 2 threads, queue 100). A full queue drops the task; the job is the fallback. The immediate path claims the order through the same lease. |
| 7 | If the order is `CONFIRMED` when the webhook arrives, the event is stored and `recover` is not woken. For every other state, including `CANCELLED`, the webhook sets `next_check_at = now`, so a late success on a cancelled order is found and refunded. |
| 8 | Reconciliation backoff for `UNKNOWN`: 30 s, 1 m, 2 m, 5 m, 15 m, then hourly. An attempt still unresolved after 6 h raises an alert with a named owner. |
| 9 | If the create reply was lost and no PaymentIntent ID is known, `recover` replays the create with the same idempotency key. Stripe keeps keys for at least 24 h, so resolution must finish well inside that window. |
| 10 | Refunds have no `next_check_at` of their own. `recover(order)` retries the order's `PENDING` refunds with each refund's own idempotency key, using the same backoff. A refund still `PENDING` after 6 h raises an alert with a named owner. One queue (orders) and one code path cover payments and refunds. |
