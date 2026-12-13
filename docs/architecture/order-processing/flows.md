# Order processing I1 — Flows

> **Status:** Proposed, 2026-12-08 ([COM-103](https://shubhamjagtap.atlassian.net/browse/COM-103))
> **Amended:** 2026-12-11 (COM-105): section 0 holds the final statuses; the checkout flow uses `409` for a changed price and for insufficient stock, and `422` only for a reused checkout key; the webhook path is `/webhooks/stripe`; EC47 is `200`; section 2 gives the Pay check order (A23): a `CANCELLED (RESERVATION_EXPIRED)` order answers `409 reservation-expired`. See [`api.md`](api.md).
> **Amended:** 2026-12-12 (COM-106, [`lld.md`](lld.md)): the job claims one order at a time (section 5); a webhook can settle a young payment when the provider says `succeeded` (sections 4, 6 and 10, L11); F30 sends `ORDER_STOCK_UNAVAILABLE` (section 11, L12).
> **Companion documents:** [`hld.md`](hld.md) (invariants, modules, recovery, edge cases), [`domain-and-states.md`](domain-and-states.md) (states and allowed combinations)

Each flow is a diagram plus short text. `EC` numbers are edge cases in [`hld.md`, section 11](hld.md#11-edge-cases). `F` numbers are fault scenarios in [`fault-testing.md`](fault-testing.md). `C` numbers are choices in [`hld.md`, section 12](hld.md#12-choices-this-design-makes).

## Contents

0. [HTTP statuses used in the flows](#0-http-statuses-used-in-the-flows)
1. [Checkout](#1-checkout)
2. [Pay: success](#2-pay-success)
3. [Pay: decline](#3-pay-decline)
4. [Pay: lost reply](#4-pay-lost-reply)
5. [Recover run](#5-recover-run)
6. [Webhook doorbell](#6-webhook-doorbell)
7. [Expiry of an unpaid order](#7-expiry-of-an-unpaid-order)
8. [Customer cancel](#8-customer-cancel)
9. [Refund and its retries](#9-refund-and-its-retries)
10. [Lock-order race: payment against the sweep](#10-lock-order-race-payment-against-the-sweep)
11. [Paid, but no stock, and late success](#11-paid-but-no-stock-and-late-success)
12. [Crash and restart](#12-crash-and-restart)

## 0. HTTP statuses used in the flows

Final statuses, decided in COM-105. Every reply, header and problem type is in [`api.md`](api.md); this table is a summary.

| Status | General meaning | Used here when |
| --- | --- | --- |
| `200 OK` | The request worked; the body has the result | Reads; a cancel finished at once, or the order was already cancelled (EC47); a Pay that ended cancelled for a reason other than a failed payment (C14, EC50, EC51); a webhook was accepted |
| `201 Created` | The request made a new resource | Checkout made an order; a payment attempt succeeded |
| `202 Accepted` | Accepted, but the result is not final yet; ask again later. It does not mean that something new was created | The payment result is unknown; a Pay replay while the attempt is not final (C8a); a cancel waits for the money to settle, also on a repeat cancel (C10) |
| `400 Bad Request` | The request itself is malformed | `invalid-request`: bad payment token format (C5), the same SKU on two lines (C7), an unknown SKU, a missing key or customer; `webhook-signature-invalid` (EC64) |
| `402 Payment Required` | The payment did not go through; no money moved | `payment-declined` (with a `reason`); `payment-not-completed` (never charged) |
| `404 Not Found` | No such resource for this caller | An unknown order or notification, or another customer's |
| `409 Conflict` | The request clashes with the current state of the resource | Insufficient stock; a changed price; Pay after expiry; Pay on an order that is not payable; a second Pay with a new key (`payment-already-attempted`, C8); cancel after `CONFIRMED`; a checkout key still in progress |
| `422 Unprocessable Content` | This request can never be processed as sent | Only: a checkout key reused with a different request (O2). A repeated Pay key never gets `422`: the token is ignored (C8a) |
| `503 Service Unavailable` | We cannot serve now; the failure is temporary. Comes with `Retry-After: 5` | The database is unavailable (C11b). The caller retries with the same key; the provider redelivers a webhook |

## 1. Checkout

```mermaid
sequenceDiagram
    actor S as Shopper UI
    participant O as ordering
    participant PR as ProductPricing (devcatalog)
    participant I as inventory
    participant DB as PostgreSQL
    S->>O: POST /checkouts (Idempotency-Key, X-Customer-Id), lines, expectedTotal
    O->>DB: find idempotency record for key
    alt same key, finished
        O-->>S: stored reply (replay)
    else same key, still running
        O-->>S: 409 idempotency-key-in-progress
    else same key, different request
        O-->>S: 422 idempotency-key-reused-with-different-request
    else new key
        O->>PR: price each line
        Note over O,DB: T1 begins: claim the key (another request can win here: replay)
        alt total differs from expectedTotal
            O->>DB: save the outcome for the key, commit
            O-->>S: 409 price-changed, no order
        else total matches
            O->>DB: insert order AWAITING_PAYMENT + lines
            loop each line, in SKU order
                O->>I: reserve(sku, quantity)
                I->>DB: UPDATE stock_item SET reserved = reserved + q WHERE on_hand - reserved >= q
            end
            alt a line changed 0 rows
                O->>DB: roll back to the savepoint, save the failure result for the key, commit
                O-->>S: 409 insufficient-stock, no order
            else all lines reserved
                O->>DB: insert reservations ACTIVE, save the result for the key, commit
                O-->>S: 201 orderId, orderNumber, expiresAt
            end
        end
    end
```

- One transaction creates the order and reserves every line. If one line fails, nothing stays (S2, EC1).
- `expiresAt = now + 10 minutes`. `next_check_at = expiresAt`.
- Validation runs before any reservation: unknown customer or SKU, quantity under 1, no lines, the same SKU twice (EC5, C7).
- How the result of a failed checkout is stored for its key, and the "in progress" lock: [`schema.md`, 7.1](schema.md#71-t1-checkout-claim-the-key-then-reserve-under-a-savepoint-q4) (Q4). The replies: [`api.md`, 3.1](api.md#31-post-apiv1checkouts).
- **The UI owns the key's lifecycle (C12).** The UI makes the key when the shopper opens "Place order" and keeps it with the cart. A double-click, a retry or a page reload sends the same key, so it gets the first reply and no second order (EC3a). The UI makes a new key only after the cart changes or after a final reply.
- There is no duplicate check on the content of an order. The same customer with the same lines and a new key gets a second order (EC3b, C13).

## 2. Pay: success

```mermaid
sequenceDiagram
    actor S as Shopper UI
    participant O as ordering
    participant P as payment
    participant M as Provider (stripe-mock or Stripe)
    participant DB as PostgreSQL
    S->>O: POST /orders/{id}/payment-attempts + key, paymentToken
    O->>DB: T2 begin, lock order, read clock
    alt not AWAITING_PAYMENT, or now >= expiresAt, or attempt exists
        O-->>S: 409 (reservation-expired or not payable), no provider call
    else checks pass
        O->>P: start attempt
        P->>DB: insert attempt CREATED
        O->>DB: next_check_at = now + grace, commit (one T2 transaction)
        P->>M: create PaymentIntent (amount, currency, metadata order_id, create key)
        M-->>P: pi_123, requires_payment_method
        O->>DB: T3 lock order, save pi_123 on the attempt,<br/>read cancel_requested_at (not set), commit
        P->>M: confirm pi_123 with token (confirm key)
        M-->>P: succeeded
        O->>DB: T4 lock order, success rule
        Note over O,DB: attempt SUCCEEDED, order CONFIRMED,<br/>allocate, notification, next_check_at = null, commit
        O-->>S: 201 CONFIRMED
    end
    M--)O: webhook payment_intent.succeeded
    Note over O: stored, order CONFIRMED, nothing woken (EC68)
```

- The attempt is committed before the first provider call (M2). A crash after that leaves a row that `recover` finds (F24).
- No database lock is held during a provider call (S6). T4 takes the order lock again.
- The charge amount is the order's saved total (M6).
- In the I1 core an order has one attempt. A second Pay gets `409`, unless it replays the same key (EC13, C8). T2 locks the order, checks for an attempt and inserts it in one transaction, so two Pay requests at the same moment cannot both create one (F33).
- **A Pay replay never calls the provider (C8a).** It answers from the attempt and the order: `CREATED` or `UNKNOWN` gets `202` with the current order; `DECLINED` gets `402`, as the first reply did; `NOT_CHARGED` gets the cancelled order; `SUCCEEDED` gets `201` for `CONFIRMED`, else the cancelled order (C9). The token in a repeated request is ignored: after a reload, Stripe.js makes a new `ctoken_`, and the request is still the same payment (COM-104, Q10). The UI then shows the order status, not "Payment failed".
- The checks in T2, in order (A23 in [`api.md`, 3.3](api.md#33-post-apiv1ordersorderidpayment-attempts)): token format (before the lock, `400`), key replay (C8a), `AWAITING_PAYMENT` (`409 reservation-expired` if the order is `CANCELLED (RESERVATION_EXPIRED)`, else `409 order-not-payable`), clock against `expiresAt` (`409 reservation-expired`), no attempt yet (`409 payment-already-attempted`). The replay comes first, so a charged shopper always learns it, also after `expiresAt`. So a second Pay with a new key gets `payment-already-attempted` only while the order is still `AWAITING_PAYMENT`.
- **Cancel before confirm (C14).** If T3 finds `cancel_requested_at` set, the request sends no confirm. It cancels the PaymentIntent and closes the attempt as `NOT_CHARGED`, order `CANCELLED (CUSTOMER_CANCELLED)`. If that cancel fails, the attempt stays `CREATED`, the reply is `202`, and `recover` settles it after the grace period. See [section 8](#8-customer-cancel).
- Only this request confirms (M15). The UI makes the Pay key once per order and keeps it (C12b).

## 3. Pay: decline

```mermaid
sequenceDiagram
    actor S as Shopper UI
    participant O as ordering
    participant P as payment
    participant M as Provider
    participant DB as PostgreSQL
    Note over S,DB: T2 and T3 as in the success flow
    P->>M: confirm pi_123 with token
    M-->>P: 402 card_declined
    O->>DB: lock order, attempt DECLINED (PaymentIntent open), next_check_at = backoff, commit
    P->>M: cancel pi_123
    alt cancel works
        M-->>P: canceled
        O->>DB: lock order, attempt closed, CANCELLED (PAYMENT_DECLINED), release, next_check_at = null, commit
        O-->>S: 402 payment-declined
    else cancel fails (timeout, 5xx, 429)
        O-->>S: 402 payment-declined
        Note over O,DB: order stays AWAITING_PAYMENT, stock reserved, order due.<br/>recover cancels the PaymentIntent later (F11)
    else cancel refused: already succeeded
        O->>DB: success rule (defence only, EC52)
    end
```

- The decline is saved **before** the cancel call. A crash in between leaves a live attempt that `recover` closes.
- Stock is released only after the cancel works (M7). A declined PaymentIntent can still succeed (COM-98 spike).
- If a cancel request is set, the reason is `CUSTOMER_CANCELLED` (C2).
- E1 keeps the order open after a decline. The I1 core cancels it.

## 4. Pay: lost reply

```mermaid
sequenceDiagram
    actor S as Shopper UI
    participant O as ordering
    participant P as payment
    participant M as Provider
    participant R as recover (later)
    participant DB as PostgreSQL
    Note over S,DB: T2 committed: attempt CREATED
    alt create reply lost (F05)
        P->>M: create PaymentIntent (create key)
        M--xP: no usable reply after the second try
        O->>DB: attempt UNKNOWN (only if still CREATED), no PaymentIntent ID,<br/>PAYMENT_UNKNOWN, next_check_at = +30 s
        O-->>S: 202 PAYMENT_UNKNOWN, poll GET /orders/{id}
        R->>M: replay create with the same key
        M-->>R: pi_123 (Idempotent-Replayed), requires_payment_method, no error
        R->>M: cancel pi_123
        M-->>R: canceled
        R->>DB: attempt NOT_CHARGED, CANCELLED (PAYMENT_NOT_COMPLETED), release
    else confirm reply lost (F06)
        P->>M: confirm pi_123
        M--xP: charged, but no reply
        O->>DB: attempt UNKNOWN (only if still CREATED), PAYMENT_UNKNOWN
        O-->>S: 202 PAYMENT_UNKNOWN
        R->>M: retrieve pi_123
        M-->>R: succeeded
        R->>DB: success rule: CONFIRMED, allocate, notify
    end
```

- We never send a confirm again. A lost confirm is settled by retrieve (M3).
- A replayed create moves no money (M4). The never-charged PaymentIntent is then cancelled, so the shopper must check out again in the I1 core. E1 changes this.
- **`recover` can settle first (C9b, amended by L11).** A webhook or a cancel can wake the order while the request still waits. `recover` then retrieves the PaymentIntent and applies `succeeded` at once. Any other answer changes nothing inside the grace period, because the confirm can still be on its way. `recover` can also settle first when the request is slower than the grace period, or after the request already replied `202`. In every case the request then changes nothing (its change is guarded on `CREATED`) and answers from the current order: `201` for `CONFIRMED` (EC26, EC27, C9).
- **The request does not delete a signal.** When it saves `UNKNOWN`, it keeps the earlier `next_check_at`, so a webhook or a cancel that came during the call still makes the order due ([`lld.md`, 6.2](lld.md#62-pay)).
- If the request stalls before its confirm reaches the provider, `recover` cancels the never-charged PaymentIntent, and the late confirm fails (EC27a). `recover` never confirms (M15).
- If the provider never answers, the order stays `PAYMENT_UNKNOWN` and the stock stays reserved, also after `expiresAt` (EC23, F12).

## 5. Recover run

```mermaid
sequenceDiagram
    participant J as Recovery job (every 30 s)
    participant R as recover
    participant P as payment
    participant M as Provider
    participant DB as PostgreSQL
    loop until nothing is due, or 5 minutes
        J->>DB: claim the next due order (FOR UPDATE SKIP LOCKED),<br/>next_check_at = now + 2 min lease, commit
        J->>R: recover(orderId)
        loop until no provider step is left, or no answer
            R->>DB: read order, attempt, reservations, refunds (no lock)
            R->>R: decide one step (hld.md section 7)
            opt a provider step
                R->>P: retrieve, cancel, replay create, or refund
                P->>M: call with a bounded deadline
                M-->>P: answer, or none
            end
            R->>DB: lock order, read again, guarded change, set next_check_at, commit
        end
    end
```

- The decision tree is in [`hld.md`, section 7](hld.md#what-recover-does). The same rules as a table, the limit of 8 steps and the timeouts: [`lld.md`, sections 7 and 8](lld.md#7-recovery).
- After the lock, `recover` reads again. If another worker or the request changed the order, the guarded change does nothing and `recover` decides again (O9).
- A worker that dies holds only a lease. It runs out after 2 minutes (EC40, F27).

## 6. Webhook doorbell

```mermaid
sequenceDiagram
    participant M as Provider
    participant W as ordering: webhook endpoint
    participant P as payment
    participant DB as PostgreSQL
    participant Q as payment-resolver pool (2 threads, queue 100)
    participant R as recover
    M->>W: POST /webhooks/stripe (raw body, Stripe-Signature)
    W->>P: verify signature and timestamp
    alt invalid
        W-->>M: 400 webhook-signature-invalid, nothing stored (F16)
    else valid
        W->>DB: begin
        W->>P: store event (unique event ID)
        alt duplicate event ID
            W->>DB: commit
            W-->>M: 200, no change (F13)
        else new event
            P->>P: find order. Payment event: metadata order_id.<br/>Refund event: saved PaymentIntent ID
            alt no order found, or event type not used
                W->>DB: commit
                W-->>M: 200. WARN + counter for an unknown order,<br/>DEBUG for an unused type (C11)
            else payment event and order CONFIRMED
                W->>DB: commit
                W-->>M: 200, nothing woken (EC68)
            else otherwise
                W->>DB: next_check_at = now, commit
                W-->>M: 200
                W->>Q: after commit, submit recover(orderId)
                alt queue full
                    Q-->>W: rejected, counted. The job settles the order (F29)
                else accepted
                    Q->>R: claim the order through the lease, then recover
                end
            end
        end
    end
```

- The answer is `2xx` only after the commit. If our commit fails, the provider sends the event again (W4).
- The event content is never used for a decision. `recover` retrieves the current state (W3). Late and out-of-order events change nothing (F15).
- If no event comes, the job settles the order at its `next_check_at` (F14).
- The event can arrive while the Pay request still waits for its reply. `recover` then applies a success at once and leaves every other answer to the request (L11).
- If the database is down, the endpoint still checks the signature, then answers `503`. The provider sends the event again (EC83).

## 7. Expiry of an unpaid order

```mermaid
sequenceDiagram
    participant J as Recovery job
    participant R as recover
    participant I as inventory
    participant DB as PostgreSQL
    Note over J,DB: 10:00:00 checkout, expiresAt = next_check_at = 10:10:00. The shopper leaves.
    J->>DB: 10:10:20 claim the order (lease)
    J->>R: recover(orderId)
    R->>DB: lock order, read clock after the lock
    alt AWAITING_PAYMENT, no attempt, now >= expiresAt
        R->>I: release every reservation (guard ACTIVE)
        R->>DB: CANCELLED (RESERVATION_EXPIRED), next_check_at = null, commit
    else a live attempt exists
        R->>R: settle the money first (section 5), stock stays reserved
    end
```

- The page shows "Time is up" at 0:00 and disables Pay. The job may change the order up to about 30 seconds later. A Pay in that gap gets `409` (EC9, EC11).
- Expiry never releases stock under a live attempt (S3).
- Demo: `POST /dev/orders/{id}/expiry` moves `expiresAt` of one order (EC76).

## 8. Customer cancel

```mermaid
sequenceDiagram
    actor S as Shopper UI
    participant O as ordering
    participant R as recover (later)
    participant M as Provider
    participant DB as PostgreSQL
    S->>O: POST /orders/{id}/cancellation
    O->>DB: lock order
    alt CONFIRMED
        O-->>S: 409 order-not-cancellable
    else CANCELLED
        O-->>S: current order with its original reason, no change (C10)
    else cancel already requested, attempt still live
        O-->>S: 202, same order body, first cancel_requested_at kept (C10)
    else no live attempt
        O->>DB: release, CANCELLED (CUSTOMER_CANCELLED), next_check_at = null, commit
        O-->>S: 200 CANCELLED
    else live attempt
        O->>DB: cancel_requested_at = now, next_check_at = now, commit
        O-->>S: 202, cancel in progress
        R->>M: retrieve, then cancel the PaymentIntent if needed
        alt never charged, or declined
            R->>DB: attempt closed, CANCELLED (CUSTOMER_CANCELLED), release
        else succeeded
            R->>DB: attempt SUCCEEDED, CANCELLED (CUSTOMER_CANCELLED), release, Refund PENDING
            R->>M: create refund (section 9)
        else no answer
            R->>DB: keep the stock, next backoff step
        end
    end
```

| Case | Reply | End state | Scenario |
| --- | --- | --- | --- |
| No live attempt | `200` | `CANCELLED (CUSTOMER_CANCELLED)` | EC42 |
| Live attempt, never charged | `202` | `CANCELLED (CUSTOMER_CANCELLED)`, no refund | F20 (b) |
| Live attempt, declined | `202` | `CANCELLED (CUSTOMER_CANCELLED)` (C2) | EC44 |
| Live attempt, succeeded | `202` | `CANCELLED (CUSTOMER_CANCELLED)`, refund | F20 (a) |
| Live attempt, cancel before the confirm was sent | `202` | T3 sends no confirm: `NOT_CHARGED`, `CANCELLED (CUSTOMER_CANCELLED)`, no refund (C14) | F20 (d) |
| Success learned before the cancel | `409` | `CONFIRMED` | F20 (c) |
| Cancel again while a request is open | `202`, same body | No change; the first `cancel_requested_at` stays | EC46 |
| Cancel on a `CANCELLED` order | `200`, current order | No change; the original reason stays | EC47 |

- A cancel is one field on the order (`cancel_requested_at`), and the path `/cancellation` is singular. A repeat cancel never creates a second cancellation, so cancel needs no idempotency key (C10).
- While `cancel_requested_at` is set and the order is not final, the shopper sees "Cancelling…" (C10b).

The cancel and the success webhook can arrive in either order. Both orders are real, and both are tested (F20 (a) and (c)).

## 9. Refund and its retries

```mermaid
sequenceDiagram
    participant R as recover
    participant P as payment
    participant M as Provider
    participant DB as PostgreSQL
    Note over R,DB: Refund PENDING committed in the guarded change that created it
    R->>P: create refund (refund key, amount, payment_intent)
    P->>M: POST /v1/refunds
    alt 200, any status in the reply
        R->>DB: save the refund ID, stays PENDING
        R->>M: retrieve the refund
        alt succeeded
            R->>DB: Refund SUCCEEDED. Order settled: next_check_at = null
        else pending, or no answer
            R->>DB: stays PENDING, next refund backoff step (F23)
        else failed
            R->>DB: Refund FAILED, alert at once, gauge + 1, order settled
        end
    else refused (400 or 402)
        R->>DB: Refund FAILED with the code, alert at once, order settled (F34 b)
    else timeout, 5xx, 429, or lost reply
        R->>DB: stays PENDING, next backoff step. Next try uses the same key (F21)
    else 401 or 403, our API key is wrong
        R->>R: ERROR log, no state change. Due again after the lease (F34 c)
    end
    Note over R,DB: Later, for a SUCCEEDED refund
    M--)R: webhook refund.updated or refund.failed, the order becomes due
    R->>M: retrieve the refund
    alt failed
        R->>DB: SUCCEEDED to FAILED, alert, gauge + 1, order settled again (F22)
    else still succeeded
        R->>DB: no change
    end
```

- **Why retrieve after a create?** A repeated create returns the saved first reply. It can say `succeeded` for a refund that failed later ([`lld.md`, 4.1](lld.md#41-paymentgateway)).
- A refund still `PENDING` after 6 hours raises an alert (EC59).
- `FAILED` is never retried. A same-key retry returns the saved first reply, and a new key is refused (COM-98 spike). A person acts; that process is map fog (EC63).
- Known gaps: a lost `refund.failed` event (F32) and a saved `500` for the refund key (F31 (b)).

## 10. Lock-order race: payment against the sweep

Both the payment request (P) and `recover` (S, the sweep) start with `SELECT … FOR UPDATE` on the order row and read the clock after the lock.

```mermaid
sequenceDiagram
    participant P as Payment request
    participant DB as Order row lock
    participant S as Sweep (recover)
    Note over P,S: Case 1: payment locks first (F18 a)
    P->>DB: lock. AWAITING_PAYMENT, now < expiresAt, no attempt
    S->>DB: lock (waits)
    P->>DB: insert attempt CREATED, commit
    DB-->>S: lock granted. Sees attempt CREATED
    S->>S: do not release. Young attempt: apply only a success (L11). Older: settle money first
    P->>P: call the provider, outside the lock
    Note over P,S: Case 2: sweep locks first (F18 b)
    S->>DB: lock. Expired, no attempt
    P->>DB: lock (waits)
    S->>DB: CANCELLED (RESERVATION_EXPIRED), release, commit
    DB-->>P: lock granted. Sees CANCELLED
    P->>P: 409 reservation-expired, the provider is never called
```

- **Commit before the call.** Without the committed `CREATED` row, the sweep could see no attempt during the call and release the stock.
- **Clock after the lock.** A time read before waiting for the lock is old (EC74).
- **Grace period.** P can pass with 1 second left. For an attempt younger than the grace period, the sweep applies only a success. It never cancels a PaymentIntent while P's call can still run (F18 c).
- **Row lock order.** Every transaction locks the order row first, then stock rows in SKU order (S7). The other rows of the order change only under the order lock. Two transactions then never wait for each other in a cycle.

## 11. Paid, but no stock, and late success

These two cases are reached only through a bug or a manual edit. The success rule handles both.

```mermaid
flowchart LR
    A["recover finds success"] --> B{"order state"}
    B -->|"CANCELLED already (F17)"| C["attempt SUCCEEDED<br/>order stays CANCELLED<br/>Refund PENDING, then refund"]
    B -->|"not final, reservation<br/>not ACTIVE (F30)"| D["CANCELLED (STOCK_UNAVAILABLE)<br/>Refund PENDING, then refund<br/>notify the customer"]
```

- The order never returns to a pending state: an order with no stock behind it is a promise we cannot keep (DEC-004 rule 18).
- The customer gets one notification of the type `ORDER_STOCK_UNAVAILABLE` (L12). The UI chooses the words.

## 12. Crash and restart

```mermaid
sequenceDiagram
    participant P as Payment request
    participant M as Provider
    participant DB as PostgreSQL
    participant J as Job after restart
    Note over P,J: F25: stop after the charge, before the save
    P->>DB: attempt CREATED, commit (next_check_at = now + grace)
    P->>M: confirm
    M-->>P: succeeded
    P--xP: process stops. Nothing saved
    Note over DB: the row says: check me at now + grace
    J->>DB: first run after restart: claim the order
    J->>M: retrieve
    M-->>J: succeeded
    J->>DB: CONFIRMED, allocate, notify. One charge
    Note over P,J: F24: stop after CREATED, before create
    J->>M: create with the attempt's create key (the first real create)
    M-->>J: pi_456, requires_payment_method
    J->>M: cancel pi_456
    J->>DB: NOT_CHARGED, CANCELLED (PAYMENT_NOT_COMPLETED), release
```

- The job keeps no state in memory. Its work is `next_check_at` in the database, so a restart resumes it (O10, EC73).
- While the application is down, reserved stock stays reserved, and the provider keeps sending webhooks.
- A crash inside the confirm transaction (F26) rolls back the whole transaction: no confirm and no notification. `recover` confirms later with exactly one notification.
