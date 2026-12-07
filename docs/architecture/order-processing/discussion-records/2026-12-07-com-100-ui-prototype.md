# Discussion record: COM-100 UI click-through prototype

> **Dates:** 2026-12-05 to 2026-12-07
> **Session type:** wayfinder work-through, prototype ticket
> **Ticket:** [Order processing: prototype UI click-through](https://shubhamjagtap.atlassian.net/browse/COM-100)
> **Map:** [Order processing I1: wayfinder map](https://shubhamjagtap.atlassian.net/browse/COM-91)
> **Decisions changed:** ORD-I1-DEC-004, DEC-005, DEC-006 (amended 2026-12-07)
> **Prototype:** branch `prototype/COM-100-order-flow-ui`, folder `services/order-processing-service/prototype-ui/`. It is never merged.

## Contents

1. [What was asked](#1-what-was-asked)
2. [Layouts and verdict](#2-layouts-and-verdict)
3. [Reads and developer endpoints](#3-reads-and-developer-endpoints)
4. [Flows tried in the prototype](#4-flows-tried-in-the-prototype)
5. [Short hold for demos](#5-short-hold-for-demos)
6. [Expiry delay](#6-expiry-delay)
7. [The missing cancel reason](#7-the-missing-cancel-reason)
8. [What Stripe does after its own failure](#8-what-stripe-does-after-its-own-failure)
9. [The last item and an unknown payment](#9-the-last-item-and-an-unknown-payment)
10. [Paid, but no stock](#10-paid-but-no-stock)
11. [Visual design trial](#11-visual-design-trial)
12. [Evidence and limits](#12-evidence-and-limits)
13. [Open points](#13-open-points)

## 1. What was asked

How do the shopper and developer flows feel? Which read endpoints and fields do they need?

## 2. Layouts and verdict

Three layouts ran over one simulated API.

| Layout | Idea | Result |
| --- | --- | --- |
| A, shop pages | Separate products, cart, order and "my orders" pages | Becomes the **shopper view** |
| B, one screen with a rail | A side panel changes from cart to payment to result | Not chosen |
| C, order cockpit | Order list, timeline, faults, stock and provider journal together | Becomes the **developer view** |

Product owner verdict, 2026-12-05:

- One application with two switchable views: shopper and developer.
- The developer view keeps all the observability of layout C.
- The shopper sees whether the order is placed, the order status and the refund status.
- The shopper does not see payment attempts or other internal details.

Shopper words:

| Internal value | Shopper sees |
| --- | --- |
| `AWAITING_PAYMENT` | Waiting for payment |
| `PAYMENT_UNKNOWN` | Checking payment |
| `CONFIRMED` | Order placed |
| `CANCELLED` | Cancelled |
| Refund `PENDING` | Refund in progress |
| Refund `SUCCEEDED` | Refunded |
| Refund `FAILED` | Refund failed. We will contact you. |

"We will contact you" is a promise with no designed process yet (see [13](#13-open-points)).

## 3. Reads and developer endpoints

The product owner accepted separate `/dev/...` endpoints. There is no new backend service.
They are extra endpoints in the order service, active only in the `dev-ui` profile.

```mermaid
flowchart TD
    S["Browser: shopper view"] -->|"shopper reads"| O["Order service"]
    D["Browser: developer view"] -->|"shopper reads + /dev/..."| O
    O --> DB[("own database:<br/>orders, payment attempts, stock")]
    O -->|"journal, fault rules"| M["stripe-mock /_control"]
```

Reason: the shopper's browser never receives internal data.

Paths and field names are inputs to API design (COM-105), not a final contract.

### Shopper reads

| Read | Fields |
| --- | --- |
| `GET /products` | `sku`, `name`, `unitPriceMinor`, `currency`, `available` (advisory) |
| `GET /dev/customers` | `customerId`, `name` (dev module, removed later) |
| `GET /orders?customerId=` | `items[]`: `orderId`, `orderNumber`, `status`, `cancelReason`, `createdAt`, `expiresAt`, `totalMinor`, `currency`, `itemCount`, `refundStatus`; `nextCursor` |
| `GET /orders/{id}` | `orderId`, `orderNumber`, `customerId`, `status`, `cancelReason`, `cancelRequested`, `paymentInProgress`, `createdAt`, `expiresAt`, `serverTime`, `totalMinor`, `currency`, `lines[]`, `refunds[]` (`amountMinor`, `status`) |
| `GET /notifications?customerId=` | `unreadCount`, `items[]`: `id`, `type`, `orderId`, `orderNumber`, `createdAt`, `readAt` |
| `POST /notifications/{id}/read` | no body |

- `paymentInProgress` replaces the attempt list. The page uses it to disable **Pay**.
- `serverTime` corrects the countdown when the browser clock is wrong.
- Polls: the order every 2 s while it can change; developer reads every 2 s; notifications every 5 s.

### Developer endpoints

| Endpoint | Purpose |
| --- | --- |
| `GET /dev/orders/{id}` | Payment attempts: `status`, `declineCode`, `createdAt` |
| `GET /dev/stock` | `sku`, `onHand`, `reserved` |
| Provider journal for one order | The order service reads it from stripe-mock |
| `POST /dev/orders/{id}/faults` | The fault panel buttons. The order service forwards the rule to stripe-mock |
| `POST /dev/orders/{id}/expiry` | End one hold soon (see [5](#5-short-hold-for-demos)) |

**Why the fault panel needs its own endpoint.** The browser would call stripe-mock on another
origin, which needs CORS. Through the order service, the browser calls one origin only.

**Scenario label (proposal for the low-level design).** stripe-mock groups fault rules and
journal entries by a scenario label. It cannot list recent entries across labels. Proposal:
in `dev-ui`, the order service gives each order its own label. The journal then is per order.
The label question stays open in ORD-I1-DEC-007.

The prototype is simpler than this: it has one global "fault on next payment" switch and one
recent journal list.

## 4. Flows tried in the prototype

| Scenario | What happens |
| --- | --- |
| Success | Checkout, countdown, pay, "Order placed", one notification |
| Decline | Attempt `DECLINED`, PaymentIntent cancelled, order `CANCELLED (PAYMENT_DECLINED)` |
| Confirm reply lost after the charge | "Checking payment", then the resolver finds success: "Order placed" |
| Provider slow, nothing processed | "Checking payment", then `CANCELLED (PAYMENT_NOT_COMPLETED)` |
| Provider `500` on confirm | The same as "slow" |
| Customer cancels during payment, charge succeeds | `CANCELLED (CUSTOMER_CANCELLED)`, refund "in progress", then "Refunded" |
| Refund fails later (`pm_card_refundFail`) | "Refunded" changes to "Refund failed" |
| Price changed before checkout | `422 price-changed` |
| Another buyer took the last sneaker before checkout | `409 insufficient-stock` |
| Hold expires | "Time is up", then `CANCELLED (RESERVATION_EXPIRED)` |

The `409` for insufficient stock is a draft. COM-105 still decides between `409` and `422`.

## 5. Short hold for demos

**TTL** is how long the stock stays reserved before payment: 10 minutes (DEC-004 rule 12).

ORD-I1-DEC-006 asked for a "short TTL for demos". A configured value needs a restart.

**Accepted:** a button for one order.

```http
POST /dev/orders/{id}/expiry
{"expiresInSeconds": 30}
```

Other orders keep 10 minutes. The normal expiry job still does the work, so the demo tests
the real path. The prototype answers `409` when the order is not awaiting payment or has a
live attempt, and `204` on success.

## 6. Expiry delay

The job runs every 30 s, so the order can change some seconds after the countdown ends.

```text
10:00:00   checkout, stock reserved
10:10:00   countdown shows 0:00
           order still says "Waiting for payment" until the next job run
~10:10:30  job run: CANCELLED (RESERVATION_EXPIRED), stock released
```

This is safe: a payment after `expiresAt` gets `409` and never calls the provider.
It only looks wrong.

**Accepted:** a UI change only. At 0:00 the page shows "Time is up" and disables **Pay**.

## 7. The missing cancel reason

### What the records said

- Cancel reasons: `PAYMENT_DECLINED`, `RESERVATION_EXPIRED`, `CUSTOMER_CANCELLED`.
- Attempt states: `CREATED`, `SUCCEEDED`, `DECLINED`, `UNKNOWN`.
- After a lost confirm, the resolver retrieves the PaymentIntent. It never replays the confirm.

### The gap

```mermaid
flowchart TD
    P["Shopper pays"] --> C["confirm call:<br/>timeout or 500"]
    C --> U["order PAYMENT_UNKNOWN"]
    U --> R{"resolver asks Stripe"}
    R -->|"succeeded"| OK["CONFIRMED"]
    R -->|"requires_payment_method<br/>+ last_payment_error"| DEC["CANCELLED (PAYMENT_DECLINED)"]
    R -->|"requires_payment_method<br/>no error"| GAP["no rule, no reason"]
```

In the last branch the card was never tried. The bank did not decline, the time did not run
out and the shopper did not cancel. `DECLINED` on the attempt would also be false.

The records described cancelling the PaymentIntent for an **expired** order (charting record
E7). They did not say what happens **before** expiry. The first prototype assumed a cancel.

### Options

| Option | What happens | Cost | Verdict |
| --- | --- | --- | --- |
| A. Cancel at the first clear answer | Cancel the PaymentIntent, release stock, tell the shopper | New values in accepted decisions | **Chosen** |
| B. Wait until expiry, use `RESERVATION_EXPIRED` | Nothing until the hold ends | The shopper sees "Checking payment" for up to 10 minutes and cannot pay again | Rejected |

### The rule

```mermaid
flowchart TD
    G["requires_payment_method, no error"] --> X["cancel the PaymentIntent"]
    X -->|"cancel works"| N["attempt NOT_CHARGED<br/>order CANCELLED (PAYMENT_NOT_COMPLETED)<br/>stock released"]
    X -->|"fails: already succeeded"| S{"customer asked<br/>to cancel?"}
    S -->|"no"| OK["CONFIRMED"]
    S -->|"yes"| RF["CANCELLED (CUSTOMER_CANCELLED)<br/>stock released, refund"]
    X -->|"fails: no answer"| W["stay PAYMENT_UNKNOWN,<br/>keep stock, retry with backoff"]
```

- The shopper reads: "The payment did not go through. No money was taken."
- We say this only **after** the cancel works. A cancelled PaymentIntent cannot succeed later.
- The rule applies before and after expiry.
- If the customer asked to cancel, the reason stays `CUSTOMER_CANCELLED`.
- It does not cover `requires_action` (OTP, extension E2).

### A success after a cancel request

The first text of this rule said "already succeeded: confirm". The PR #17 review found that
this breaks DEC-004 rule 16 when the customer already asked to cancel.

```text
10:03:00  shopper pays; Stripe is slow, no reply
10:03:10  shopper presses Cancel             -> 202 "we will cancel"
10:03:30  resolver asks Stripe               -> "not paid, no error"
10:03:31  Stripe finishes the old confirm; the money is taken
10:03:32  resolver cancels the PaymentIntent -> refused: already succeeded

          wrong: CONFIRMED. The customer pays for a cancelled order, with no refund,
                 and a second cancel gets 409.
          right: CANCELLED (CUSTOMER_CANCELLED), stock released, refund
```

**One success rule (DEC-005 rule 12),** however the success is learned:

| Did the customer ask to cancel? | Result |
| --- | --- |
| No | Confirm the order |
| Yes | `CANCELLED (CUSTOMER_CANCELLED)`, release the stock, create a refund |

Every other "succeeded" line in this record assumes that there is no cancel request.
The prototype refunds after a cancel request, but it does not simulate this narrow race.

### Cost of option A

The shopper must check out again, and another buyer can take the last item first. The other
way is to keep the order open for a second try. That is extension E1, not part of I1 core.

## 8. What Stripe does after its own failure

### Question from the product owner

Stripe fails inside, no money leaves the customer's account, and we get no answer. If Stripe
recovers, does it send "I failed, retry from your side", or does it retry by itself?

### Which call fails

I1 makes two calls. **Create** makes the PaymentIntent and moves no money. **Confirm** sends
the payment method and can charge. The scenario is a failed confirm.

### Two different failures

| What failed | What we receive | What we do |
| --- | --- | --- |
| Stripe works, but the charge fails at the card network or bank | Usually a clear `402`, for example `processing_error`, and a `payment_intent.payment_failed` webhook | The normal decline path |
| Stripe itself fails | `500` or no reply | The result is unknown |

### Answer

Source: [Stripe, Advanced error handling, server errors](https://docs.stripe.com/error-low-level#server-errors),
read on 2026-12-07.

- Treat a `500` as indeterminate. The operation might still have had an effect.
- During incident recovery, Stripe **attempts** to reconcile failed operations and sends
  webhook events for objects created then. This is not guaranteed.
- The cached `500` reply for that idempotency key does not change.
- There is no "please retry" event. We found no automatic retry for a one-off payment.
  Automatic retries exist for subscription and invoice payments, which I1 does not use.
- `stripe-java` can retry a request with the same idempotency key (seen in the COM-98 spike).
  That cannot charge twice.

So we ask Stripe ourselves. A webhook only makes us ask sooner.

### When the shopper sees "not charged"

Not after 10 minutes: at the first resolver check that gets a clear answer.

```text
10:03:00   shopper pays; Stripe returns 500
           screen: "Checking your payment"
10:03:30   next job run (up to about 10:04:00) asks Stripe
   |
   |-- succeeded              -> "Order placed"
   |-- not paid, card error   -> "Payment declined"
   |-- not paid, no error     -> cancel the PaymentIntent
   |                             -> "The payment did not go through. No money was taken."
   '-- no answer              -> stay "Checking your payment"
                                 ask again: 1 m, 2 m, 5 m, 15 m, then hourly
```

- The 10-minute limit does not force an answer. While Stripe is down, the stock stays
  reserved. An alert fires after 6 hours.
- If a success still appears for a cancelled order, the webhook wakes the resolver and we
  refund (DEC-005 rule 7).

## 9. The last item and an unknown payment

### Question from the product owner

A buys the last item. Stripe returns `500` or nothing. Another person buys the item. Later we
find that A's payment succeeded, but the item is gone. Do we refund?

### Answer: the second sale cannot happen

Stock stays reserved while a payment attempt is not final, even after the 10 minutes
(DEC-004 rule 13).

```text
10:03   A pays for the last sneaker. Stripe returns 500.
        stock: on hand 1, reserved 1 (for A)
10:04   B tries to buy it  -> 409 insufficient-stock
10:15   A's 10 minutes are over. Still no answer from Stripe.
        The stock STAYS reserved for A.
Later   succeeded -> A's order is confirmed. No refund.
        not paid  -> cancel the PaymentIntent, then release. Now B can buy it.
```

Accepted cost: B is refused although A might never get the item. This is better than taking
money for stock that we do not have.

In the prototype: arm "confirm reply lost", pay, then open the developer view. The item stays
under `reserved` until the answer arrives.

### Where a refund does apply

| Case | Action | Rule |
| --- | --- | --- |
| A success appears for an order that is already `CANCELLED` | Refund | DEC-005 rule 7 |
| The customer cancels, but the payment already succeeded | Refund | DEC-004 rule 16 |
| Paid, but the stock is gone because of a bug or a manual edit | Cancel, refund and notify | DEC-004 rule 18 (added 2026-12-07) |

## 10. Paid, but no stock

This rule was only in the charting record (E7), not in a decision record, and no cancel
reason fitted. `PAYMENT_NOT_COMPLETED` is wrong here, because the money was taken.

**Accepted:** add it to ORD-I1-DEC-004 with the reason `STOCK_UNAVAILABLE`.

```text
payment succeeded, order not yet confirmed, stock for it is gone (bug or manual edit)
  -> order CANCELLED (STOCK_UNAVAILABLE)
  -> Refund record for the captured amount
  -> notify the customer
```

- The order does not return to a pending state: an order with no stock is a promise that we
  cannot keep. Backorders are a separate feature.
- The prototype does not simulate this case.

## 11. Visual design trial

The `frontend-design` plugin was tried on the prototype. It is a written design brief that the
agent follows. It is not a component library, a design tool or an image generator.

- Colours: shelf `#EDF0F3`, ink `#16243D`, tag `#FFD23F`, action `#2347E0`, placed `#17714A`,
  cancelled `#A93226`.
- Type: Avenir Next and Avenir Next Condensed.
- Main element: a claim tag that holds the countdown and changes with the order status.

The look is not a decision for the real storefront. The product owner wants to design the
whole commerce frontend later. Suggested order for that separate effort: brief, two or three
directions, design system, screens, then the technology choice. The "plain HTML and vanilla
JavaScript" decision covers only the order prototype UI.

## 12. Evidence and limits

- 20 click checks in headless Chrome passed on 2026-12-07, with no page errors.
- The checks use the **simulated** backend. They prove the screens, not a real service.
- Timings are shortened. A duplicate webhook is not simulated.
- No contrast or screen reader audit. A 390 px width had no sideways scroll (2026-12-05).
- `./dev test` was not run: no service code changed.

## 13. Open points

| Item | Where it goes |
| --- | --- |
| Order history pagination, notification read-state, final paths and fields | COM-105 |
| `409` or `422` for insufficient stock | COM-105 |
| Scenario label per order, and how it reaches `StripeAdapter` | Low-level design (COM-106) |
| Shopper words for `processing_error` ("declined" is not exact) | COM-105 |
| Notification for a cancelled or refunded order; only "order confirmed" is designed | Map fog |
| Who contacts the customer after a `FAILED` refund | Map fog |
| Real storefront and brand design | Out of scope of this map |
