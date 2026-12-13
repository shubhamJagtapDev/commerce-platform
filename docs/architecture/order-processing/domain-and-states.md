# Order processing I1 — Domain and states

> **Status:** Proposed, 2026-12-08 ([COM-103](https://shubhamjagtap.atlassian.net/browse/COM-103))
> **Amended:** 2026-12-12 (COM-106, [`lld.md`](lld.md)): the grace period value and the rule for a young attempt (L11), the notification of row 10 (L12), and how the backoff is calculated (L10).
> **Companion documents:** [`hld.md`](hld.md) (invariants, modules, recovery, edge cases), [`flows.md`](flows.md) (sequence diagrams)
> **Vocabulary:** [`GLOSSARY.md`](../../../services/order-processing-service/GLOSSARY.md). The terms in [section 2](#2-design-terms) are design terms, not domain language.

Every state below has an exit, or it is final on purpose. Choice numbers (C1 to C13, with lettered rows such as C1b) refer to [`hld.md`, section 12](hld.md#12-choices-this-design-makes).

## Contents

1. [Domain model](#1-domain-model)
2. [Design terms](#2-design-terms)
3. [Order](#3-order)
4. [Payment attempt](#4-payment-attempt)
5. [What the provider says, and what we do](#5-what-the-provider-says-and-what-we-do)
6. [Refund](#6-refund)
7. [Stock reservation](#7-stock-reservation)
8. [Allowed combinations](#8-allowed-combinations)
9. [Shopper words](#9-shopper-words)

## 1. Domain model

This is the conceptual model. The schema (COM-104) fixes tables and columns.

```mermaid
classDiagram
    direction LR
    class Order {
        OrderId id
        OrderNumber number
        CustomerId customerId
        OrderStatus status
        CancelReason cancelReason
        Money total
        Instant expiresAt
        Instant cancelRequestedAt
        Instant nextCheckAt
    }
    class OrderLine {
        Sku sku
        int quantity
        Money unitPrice
    }
    class StockItem {
        Sku sku
        int onHand
        int reserved
    }
    class StockReservation {
        OrderId orderId
        Sku sku
        int quantity
        ReservationStatus status
        Instant expiresAt
    }
    class PaymentAttempt {
        PaymentAttemptId id
        OrderId orderId
        AttemptStatus status
        Money amount
        String providerPaymentId
        boolean intentClosed
        String declineCode
    }
    class Refund {
        RefundId id
        PaymentAttemptId attemptId
        RefundStatus status
        Money amount
        String reason
        String providerRefundId
    }
    class ProviderEvent {
        String eventId
        String type
        Instant receivedAt
    }
    class Notification {
        NotificationId id
        CustomerId customerId
        OrderId orderId
        String type
        Instant readAt
    }
    Order "1" *-- "1..*" OrderLine
    Order "1" ..> "1..*" StockReservation : order ID
    StockItem "1" -- "0..*" StockReservation : sku
    Order "1" ..> "0..1" PaymentAttempt : order ID, I1 core
    PaymentAttempt "1" *-- "0..*" Refund
    Order "1" ..> "0..*" Notification : order ID
```

| Object | Module | Note |
| --- | --- | --- |
| Order, OrderLine | `ordering` | Holds the price snapshot. `nextCheckAt` drives recovery |
| StockItem, StockReservation | `inventory` | Counters plus one reservation row per line |
| PaymentAttempt, Refund, ProviderEvent | `payment` | Each attempt and refund has its own provider idempotency key |
| Notification | `notification` | In-app only in I1 |

- Solid lines are inside one module. Dotted lines cross a module boundary: they hold an ID only.
- `intentClosed` is the "PaymentIntent is cancelled at the provider" fact from choice C1. The schema may store it as a timestamp.
- An order has at most one payment attempt in the I1 core. Extension E1 allows several, with at most one live.

## 2. Design terms

| Term | Meaning |
| --- | --- |
| **Live attempt** | A payment attempt whose money outcome can still change: `CREATED`, `UNKNOWN`, or `DECLINED` with its PaymentIntent still open (C1). |
| **Settled attempt** | `SUCCEEDED`, `NOT_CHARGED`, or `DECLINED` with its PaymentIntent cancelled. |
| **Due order** | An order with `next_check_at <= now`. The job claims it. |
| **Settled order** | `CONFIRMED` or `CANCELLED`, and no `PENDING` refund. Its `next_check_at` is `null`. |
| **Lease** | The claim of a due order by a worker: `next_check_at` moves 2 minutes forward. It expires by itself. `recover` replaces only its own lease value, so a doorbell during the provider call is not lost. |
| **Guarded change** | An update that applies only if the row is still in the expected state, for example `WHERE status = 'CREATED'`. A second try changes nothing. |
| **Grace period** | 2 minutes: about twice the worst time of one Pay, every second try included ([`lld.md`, 8.1](lld.md#81-provider-calls)). For a `CREATED` attempt younger than this, `recover` applies only a success (L11). |
| **Success rule** | The one rule for a known success (DEC-005 rule 12): confirm, or cancel and refund. See [section 3](#success-rule). |

## 3. Order

```mermaid
stateDiagram-v2
    [*] --> AWAITING_PAYMENT: checkout, all lines reserved
    AWAITING_PAYMENT --> CONFIRMED: success, no cancel request,<br/>reservation ACTIVE
    AWAITING_PAYMENT --> PAYMENT_UNKNOWN: reply lost, timeout, 5xx,<br/>or CREATED past grace with no answer
    AWAITING_PAYMENT --> CANCELLED: decline closed / never charged /<br/>expired, no attempt / customer cancel /<br/>success after cancel request /<br/>success without stock
    PAYMENT_UNKNOWN --> PAYMENT_UNKNOWN: no answer, next backoff step
    PAYMENT_UNKNOWN --> CONFIRMED: recover finds success,<br/>no cancel request, reservation ACTIVE
    PAYMENT_UNKNOWN --> CANCELLED: recover finds decline / never charged /<br/>success after cancel request /<br/>success without stock
    CONFIRMED --> [*]
    CANCELLED --> [*]
```

### Every exit

| # | From | To | Trigger | Run by | Guard | Effects in the same transaction |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | — | `AWAITING_PAYMENT` | `POST /checkouts` | Request | Every line reserved | Lines, reservations `ACTIVE`, `expiresAt = now + 10 min`, `next_check_at = expiresAt` |
| 2 | `AWAITING_PAYMENT` | `CONFIRMED` | Confirm reply `succeeded`, or `recover` finds success | Request or `recover` | Success rule: no cancel request, reservation `ACTIVE` | Attempt `SUCCEEDED`, allocate, notification, `next_check_at = null` |
| 3 | `AWAITING_PAYMENT` | `PAYMENT_UNKNOWN` | No usable reply (timeout, `5xx`, `429` after the second try, lost create); or a `CREATED` attempt past grace with no answer (C3) | Request or `recover` | Attempt still `CREATED` | Attempt `UNKNOWN`, `next_check_at` = backoff |
| 4 | `AWAITING_PAYMENT` | `CANCELLED (PAYMENT_DECLINED)` | `402` decline, then the PaymentIntent cancel works | Request or `recover` | No cancel request | Attempt `DECLINED` and closed, release, `next_check_at = null` |
| 5 | `AWAITING_PAYMENT` | `CANCELLED (PAYMENT_NOT_COMPLETED)` | `recover` finds a never-charged attempt (F24) or the provider rejected the token (C5), and the cancel works | Request or `recover` | No cancel request | Attempt `NOT_CHARGED`, release, `next_check_at = null` |
| 6 | `AWAITING_PAYMENT` | `CANCELLED (RESERVATION_EXPIRED)` | `now >= expiresAt` | `recover` | No attempt | Release, `next_check_at = null` |
| 7 | `AWAITING_PAYMENT` | `CANCELLED (CUSTOMER_CANCELLED)` | `POST /orders/{id}/cancellation` | Request | No live attempt | Release, `next_check_at = null`. Reply `200` |
| 8 | `AWAITING_PAYMENT` or `PAYMENT_UNKNOWN` | (no state change) | `POST /orders/{id}/cancellation` | Request | Live attempt | `cancel_requested_at = now` if not set yet (a repeat keeps the first value, C10), `next_check_at = now` (grace still applies). Reply `202` |
| 9 | `AWAITING_PAYMENT` or `PAYMENT_UNKNOWN` | `CANCELLED (CUSTOMER_CANCELLED)` | The attempt settles after a cancel request: declined (C2), never charged, or succeeded. Or T3 finds the cancel request before the confirm, so no confirm is sent (C14) | `recover`, or the Pay request (C14) | Cancel request set | Release; for a success, attempt `SUCCEEDED` and a Refund `PENDING` |
| 10 | `AWAITING_PAYMENT` or `PAYMENT_UNKNOWN` | `CANCELLED (STOCK_UNAVAILABLE)` | Success, but the reservation is not `ACTIVE` (bug or manual edit) | Request or `recover` | Success rule | Attempt `SUCCEEDED`, Refund `PENDING`, notification `ORDER_STOCK_UNAVAILABLE` (L12) |
| 11 | `PAYMENT_UNKNOWN` | `PAYMENT_UNKNOWN` | Provider gives no answer | `recover` | — | `next_check_at` = next backoff step. Stock stays reserved, also after `expiresAt` |
| 12 | `PAYMENT_UNKNOWN` | `CONFIRMED` | `recover` finds success | `recover` | As row 2 | As row 2 |
| 13 | `PAYMENT_UNKNOWN` | `CANCELLED (PAYMENT_DECLINED / PAYMENT_NOT_COMPLETED)` | `recover` finds a decline or "not charged", and the cancel works | `recover` | No cancel request | As rows 4 and 5 |
| 14 | `PAYMENT_UNKNOWN` | `PAYMENT_UNKNOWN` | `recover` finds a decline, but the PaymentIntent cancel fails | `recover` | — | Attempt `DECLINED` (PaymentIntent open), stock reserved, `next_check_at` = backoff. Exits through row 13 when the cancel works (C1) |
| — | `CONFIRMED` | — | Final. A cancel gets `409 order-not-cancellable` | — | — | — |
| — | `CANCELLED` | — | Final. Its refunds can still change. A late success adds a refund (DEC-005 rule 7). A cancel changes nothing and gets the current order with its original reason (C10) | — | — | — |

What does **not** move an order:

- A webhook. It only makes the order due.
- A Pay replay, or a Pay that finds the attempt already settled. It answers from the current order (C8a, C9).
- A database outage. Requests get `503` and nothing changes (O12).
- A decline whose PaymentIntent cancel failed (F11). The order stays `AWAITING_PAYMENT` with a live attempt until the cancel works (C1).
- `expiresAt` while an attempt is live. Money is settled first (DEC-004 rule 13).

### Cancel reasons

| Reason | When | Money |
| --- | --- | --- |
| `PAYMENT_DECLINED` | The bank declined the card, and the PaymentIntent is cancelled | None taken |
| `PAYMENT_NOT_COMPLETED` | The card was never charged (lost create, `500` or `429` with no charge, crash before create, rejected token), and the PaymentIntent is cancelled | None taken |
| `RESERVATION_EXPIRED` | No payment attempt before `expiresAt` | None taken |
| `CUSTOMER_CANCELLED` | The customer asked first. Any later outcome keeps this reason | Refund if the payment succeeded |
| `STOCK_UNAVAILABLE` | The payment succeeded, but the stock is gone (bug or manual edit) | Refund |

### Success rule

However the success is learned (the confirm reply, a retrieve, or a cancel refused because the payment succeeded):

```mermaid
flowchart TD
    S["payment succeeded"] --> F{"order already CANCELLED?"}
    F -->|"yes"| L["attempt SUCCEEDED<br/>order stays CANCELLED<br/>Refund PENDING"]
    F -->|"no"| Q{"cancel requested?"}
    Q -->|"yes"| C["attempt SUCCEEDED<br/>CANCELLED (CUSTOMER_CANCELLED)<br/>release, Refund PENDING"]
    Q -->|"no"| R{"reservation ACTIVE?"}
    R -->|"yes"| OK["attempt SUCCEEDED<br/>CONFIRMED<br/>allocate, notify"]
    R -->|"no"| X["attempt SUCCEEDED<br/>CANCELLED (STOCK_UNAVAILABLE)<br/>Refund PENDING, notify"]
```

## 4. Payment attempt

```mermaid
stateDiagram-v2
    [*] --> CREATED: committed before any provider call
    CREATED --> SUCCEEDED: confirm succeeded / retrieve succeeded
    CREATED --> DECLINED: 402 / retrieve shows last_payment_error
    CREATED --> UNKNOWN: no usable reply / past grace, no answer
    CREATED --> NOT_CHARGED: not charged (never confirmed, token rejected,<br/>or cancel requested before confirm), cancel worked
    UNKNOWN --> SUCCEEDED: retrieve succeeded / cancel refused, already succeeded
    UNKNOWN --> DECLINED: retrieve shows last_payment_error
    UNKNOWN --> NOT_CHARGED: no error, cancel worked
    UNKNOWN --> UNKNOWN: no answer, backoff
    state DECLINED {
        [*] --> intent_open
        intent_open --> intent_closed: PaymentIntent cancel worked
    }
    DECLINED --> SUCCEEDED: cancel refused, already succeeded
    SUCCEEDED --> [*]
    NOT_CHARGED --> [*]
    DECLINED --> [*]: when intent_closed
```

| State | Live? | Meaning | Exit |
| --- | --- | --- | --- |
| `CREATED` | Yes | Saved; the provider may or may not have it | Reply, or `recover` after the grace period |
| `UNKNOWN` | Yes | We asked, and got no usable answer | Only through `recover` |
| `DECLINED`, intent open | Yes (C1) | The bank declined; the PaymentIntent could still succeed | `recover` cancels the PaymentIntent |
| `DECLINED`, intent closed | No | Declined and cancelled | Final |
| `NOT_CHARGED` | No | Never charged; PaymentIntent cancelled | Final |
| `SUCCEEDED` | No | Charged | Final. Refunds can follow |

- The attempt has two provider keys: one for create, one for confirm. A lost create is replayed with its key. The Pay request sends a confirm at most twice, with one key ([`lld.md`, 8.1](lld.md#who-repeats-a-call-and-why-also-after-a-429)). Nothing sends it later.
- `DECLINED → SUCCEEDED` happens only if a declined PaymentIntent is confirmed again. The I1 core never does that, so the guard exists for defence only.

## 5. What the provider says, and what we do

| Provider answer | Meaning | Our step | Attempt result |
| --- | --- | --- | --- |
| Confirm `200`, `succeeded` | Charged | Success rule | `SUCCEEDED` |
| Confirm `402 card_declined` | Declined | Cancel the PaymentIntent | `DECLINED` |
| Confirm `400`, but not `idempotency_error` (for example, a rejected token) | Nothing happened | The request cancels the PaymentIntent (C5). If that cancel fails, the attempt stays `CREATED` and `recover` cancels after the grace period | `NOT_CHARGED` |
| Create or confirm: timeout, `5xx`, `429`, after the second try | Unknown | Mark unknown; `recover` later | `UNKNOWN` |
| Create refused: `400` or `402`, but not `idempotency_error` (Q15) | No PaymentIntent exists; nothing can be charged | Store the code; release; `ERROR` log, because it usually means a bug in our request | `NOT_CHARGED`, no PaymentIntent ID, `create_refused_code` set |
| Retrieve `succeeded` | Charged | Success rule | `SUCCEEDED` |
| Retrieve `requires_payment_method` with `last_payment_error` | Declined | Cancel the PaymentIntent | `DECLINED` |
| Retrieve `requires_payment_method`, no error | Never charged | Cancel the PaymentIntent | `NOT_CHARGED` |
| Retrieve `requires_action` | 3-D Secure; not reachable in I1 core | Cancel the PaymentIntent (C4) | `NOT_CHARGED` |
| Retrieve `canceled` | Our cancel worked earlier | None (C4) | `DECLINED` closed if `last_payment_error`, else `NOT_CHARGED` |
| Retrieve `processing` | Not produced for test cards or by stripe-mock | Treat as no answer; backoff | `UNKNOWN` |
| Cancel `200` | PaymentIntent can never succeed | Close the attempt; release | As above |
| Cancel `400 payment_intent_unexpected_state`, intent `succeeded` | It succeeded first | Success rule | `SUCCEEDED` |
| Cancel `400 payment_intent_unexpected_state`, intent `canceled` | Already cancelled | As cancel `200` | As above |
| Any call: timeout, `5xx`, `409`, `424`, `429`, or an answer that no row names | Unknown | Keep the stock; next backoff step | No change |
| Any call: `401`, `403` | Our API key is wrong | No state change; `ERROR` log; try again later | No change |
| Create replay: the saved `500` again | Known gap F31 | Keep the stock; alert at 6 hours | `UNKNOWN` |

## 6. Refund

```mermaid
stateDiagram-v2
    [*] --> PENDING: created in a guarded change<br/>(cancel request, late success,<br/>or stock unavailable)
    PENDING --> PENDING: timeout, 5xx, 429,<br/>or provider says pending
    PENDING --> SUCCEEDED: provider says succeeded
    PENDING --> FAILED: provider says failed,<br/>or refuses the create (400 or 402, Q15)
    SUCCEEDED --> FAILED: provider reports failed later<br/>(found after a refund webhook)
    SUCCEEDED --> [*]
    FAILED --> [*]
```

| State | Order due? | Exit | Alert |
| --- | --- | --- | --- |
| `PENDING` | Yes, backoff | `recover` creates (same key), then retrieves. Only the retrieve decides the state | After 6 hours |
| `SUCCEEDED` | No | A refund webhook makes the order due; `recover` retrieves | — |
| `FAILED` | No | Final. Never retried. A person acts (process is map fog) | At once; failed-refunds gauge |

- One refund per success in I1. Its amount is the captured amount. The model allows partial refunds later.
- A refund's provider call happens after its `PENDING` row commits, never inside the transaction.
- Refund sources in I1: success after a cancel request, success on a `CANCELLED` order, success without stock.

## 7. Stock reservation

```mermaid
stateDiagram-v2
    [*] --> ACTIVE: checkout reserves the line
    ACTIVE --> ALLOCATED: order CONFIRMED
    ACTIVE --> RELEASED: order CANCELLED, no live attempt
    ALLOCATED --> [*]
    RELEASED --> [*]
```

| Change | `stock_item` effect | Guard |
| --- | --- | --- |
| Reserve | `reserved += q` | `on_hand - reserved >= q`; zero rows changed means not enough stock |
| Allocate | `on_hand -= q`, `reserved -= q` | Reservation `status = 'ACTIVE'` |
| Release | `reserved -= q` | Reservation `status = 'ACTIVE'` |

- A reservation never expires by itself. Its `expiresAt` is a copy for reading. The order's release rule decides, so stock stays reserved while a payment is live.
- `CHECK (reserved >= 0)` and `CHECK (on_hand >= reserved)` stop a bug from overselling.
- Lines are changed in SKU order, in every transaction.

## 8. Allowed combinations

Every order is in one of these rows. Any other combination is a bug. A shared test helper checks this table at the end of every fault scenario.

| Order | Reason | Attempt | PaymentIntent | Reservations | Refund | `next_check_at` |
| --- | --- | --- | --- | --- | --- | --- |
| `AWAITING_PAYMENT` | — | none | — | `ACTIVE` | none | `expiresAt` |
| `AWAITING_PAYMENT` | — | `CREATED` | none yet or open | `ACTIVE` | none | end of grace, or now after a cancel request |
| `AWAITING_PAYMENT` | — | `DECLINED` | open (F11) | `ACTIVE` | none | backoff |
| `PAYMENT_UNKNOWN` | — | `UNKNOWN` | unknown | `ACTIVE` | none | backoff |
| `PAYMENT_UNKNOWN` | — | `DECLINED` | open (the cancel failed after a lost reply) | `ACTIVE` | none | backoff |
| `CONFIRMED` | — | `SUCCEEDED` | — | `ALLOCATED` | none | `null` |
| `CANCELLED` | `PAYMENT_DECLINED` | `DECLINED` | closed | `RELEASED` | none | `null` |
| `CANCELLED` | `PAYMENT_NOT_COMPLETED` | `NOT_CHARGED` | closed | `RELEASED` | none | `null` |
| `CANCELLED` | `RESERVATION_EXPIRED` | none | — | `RELEASED` | none | `null` |
| `CANCELLED` | `CUSTOMER_CANCELLED` | none, `NOT_CHARGED` or `DECLINED` | closed | `RELEASED` | none | `null` |
| `CANCELLED` | `CUSTOMER_CANCELLED` | `SUCCEEDED` | — | `RELEASED` | one | backoff while `PENDING`, else `null` |
| `CANCELLED` | `STOCK_UNAVAILABLE` | `SUCCEEDED` | — | not `ACTIVE` (bug) | one | backoff while `PENDING`, else `null` |
| `CANCELLED` | any (late success after a bug, F17) | `SUCCEEDED` | — | `RELEASED` | one | backoff while `PENDING`, else `null` |

- `cancel_requested_at` can be set only in rows 2 to 5 (an order with a live attempt), and in the `CUSTOMER_CANCELLED` rows. Row 1 never has it, because a cancel with no live attempt acts at once.
- A final order shows `null` only after `recover` has run. A webhook can make a settled order due again (DEC-005 rule 7); `next_check_at` is then `now` until the next `recover` resets it (O4). The helper runs after `recover`.
- A claimed order has `next_check_at` = now + lease, in place of the value shown.
- "Backoff" is calculated from the age of the attempt or refund ([`lld.md`, 7.5](lld.md#75-when-is-the-next-check), L10). No column stores a step.

## 9. Shopper words

The shopper view never shows attempts or internal reasons. From the [COM-100 record](discussion-records/2026-12-07-com-100-ui-prototype.md):

| Internal value | Shopper sees |
| --- | --- |
| `AWAITING_PAYMENT` | Waiting for payment |
| `PAYMENT_UNKNOWN` | Checking payment |
| `cancel_requested_at` set, order not final yet | Cancelling… (C10b) |
| `CONFIRMED` | Order placed |
| `CANCELLED` | Cancelled |
| `CANCELLED (PAYMENT_NOT_COMPLETED)` | The payment did not go through. No money was taken. |
| Refund `PENDING` | Refund in progress |
| Refund `SUCCEEDED` | Refunded |
| Refund `FAILED` | Refund failed. We will contact you. |
