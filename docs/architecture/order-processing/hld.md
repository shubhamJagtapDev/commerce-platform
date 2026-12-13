# Order processing I1 — High-level design

> **Status:** Proposed, 2026-12-08 ([COM-103](https://shubhamjagtap.atlassian.net/browse/COM-103))
> **Map:** [Order processing I1 — wayfinder map](https://shubhamjagtap.atlassian.net/browse/COM-91)
> **Amended:** 2026-12-11 (COM-105, [`api.md`](api.md)): a changed price is `409 price-changed`, not `422` (EC2, C12); EC5, EC47 and EC64 name their statuses; C9 names its statuses (PR #21 review); the webhook path is `POST /webhooks/stripe`; section 14 records the API as done and adds the contract drift test to the LLD. The product owner accepted the changes on 2026-12-11.
> **Amended:** 2026-12-12 (COM-106, [`lld.md`](lld.md)): the job takes one order at a time and a run stops after 5 minutes (section 7, EC85); a young attempt that a webhook or a cancel wakes is retrieved, and `succeeded` is applied at once (section 7, EC26, EC35, choice C9b); the values that the LLD had to set; ports and the start script (section 8); the columns of EC36 and EC36a and one table row in section 6 are repaired. The product owner accepted the changes on 2026-12-12.
> **Amended:** 2026-12-13 (review of PR #22, [`lld.md`, 17](lld.md#corrected-after-the-review-of-pr-22)): S7, M1 and M3 say exactly what they fix; the claim uses `id = (SELECT …)`; a refund create is followed by a retrieve (section 7, EC54); which errors are refusals (EC21, EC32a, EC32b, EC58a); one alert for each case and the new alert "Orders overdue" (section 9)
> **Sources:** [ORD-I1-DEC-001](decisions/ORD-I1-DEC-001-scope-and-iteration-ladder.md) to [ORD-I1-DEC-007](decisions/ORD-I1-DEC-007-stripe-mock.md), the [charting record](discussion-records/2026-12-03-i1-charting.md), the [COM-100 record](discussion-records/2026-12-07-com-100-ui-prototype.md), the [COM-101 record](discussion-records/2026-12-07-com-101-fault-testing.md), [`fault-testing.md`](fault-testing.md), [`security-seams.md`](security-seams.md)
> **Companion documents:** [`domain-and-states.md`](domain-and-states.md) (domain model and state machines), [`flows.md`](flows.md) (sequence diagrams)

This document collects the closed decisions into one design. It does not reopen them. Where the decisions were silent, this document makes a choice and lists it in [section 12](#12-choices-this-design-makes). The product owner confirmed those choices on 2026-12-10.

Schema (COM-104), API contract (COM-105) and low-level design (COM-106) build on this document.

## Contents

1. [What I1 does](#1-what-i1-does)
2. [Invariants](#2-invariants)
3. [System context](#3-system-context)
4. [Modules](#4-modules)
5. [Data ownership](#5-data-ownership)
6. [Transactions and provider calls](#6-transactions-and-provider-calls)
7. [Recovery](#7-recovery)
8. [Local deployment](#8-local-deployment)
9. [Observability and alerts](#9-observability-and-alerts)
10. [Security seams](#10-security-seams)
11. [Edge cases](#11-edge-cases)
12. [Choices this design makes](#12-choices-this-design-makes)
13. [Known gaps and open points](#13-known-gaps-and-open-points)
14. [What later documents decide](#14-what-later-documents-decide)

## 1. What I1 does

I1 is one Spring Boot application with one PostgreSQL database. It turns a checkout into a confirmed, paid order. It never sells stock twice and never loses track of money.

```mermaid
flowchart LR
    C["Checkout<br/>create order +<br/>reserve all lines"] --> P["Pay<br/>create PaymentIntent,<br/>then confirm"]
    P -->|"succeeded"| OK["CONFIRMED<br/>allocate stock +<br/>in-app notification"]
    P -->|"declined / never charged"| X["CANCELLED<br/>cancel PaymentIntent,<br/>then release stock"]
    P -->|"reply lost"| U["PAYMENT_UNKNOWN"]
    U -->|"recover"| OK
    U -->|"recover"| X
    C -->|"no payment in 10 min"| E["CANCELLED<br/>RESERVATION_EXPIRED"]
```

Five ideas carry the whole design:

| Idea | Effect |
| --- | --- |
| Settle the money first, then the stock | Stock is never released while a payment can still succeed |
| The database decides | Conditional updates, `CHECK` and unique constraints enforce the rules |
| Unknown is a state | A timeout gives `PAYMENT_UNKNOWN`, not a failure |
| One `recover` path, many triggers | The job, the webhook and the immediate path run the same code |
| Guarded state changes | "Change only if still in the expected state" makes duplicates and races harmless |

## 2. Invariants

These facts are always true. Every one has an owner that enforces it and evidence that proves it. Fault scenario IDs refer to [`fault-testing.md`](fault-testing.md).

### Stock

| # | Always true | Enforced by | Proven by |
| --- | --- | --- | --- |
| S1 | No oversell: for every SKU, `reserved >= 0` and `on_hand >= reserved` | `inventory`: conditional `UPDATE` per line and two `CHECK` constraints | F01; global invariant 1 |
| S2 | A checkout reserves all its lines or none. No order exists without its reservation | `ordering`: one checkout transaction; any failed line rolls back the order | F01 |
| S3 | Stock is never released while the order has an unsettled payment attempt | `ordering`: the release rule, checked under the order row lock | F11, F12, F18; global invariant 5 |
| S4 | A reservation leaves `ACTIVE` once only: to `ALLOCATED` or to `RELEASED` | `inventory`: guard `status = 'ACTIVE'` on every change | F28 |
| S5 | A confirmed order's units are allocated in the confirm transaction | `ordering` + `inventory`: one transaction | F26 |
| S6 | A stock reservation holds no database lock. A database lock lasts one short transaction and never spans a provider call | `TransactionFreeGateway` throws when a provider call starts inside a transaction ([`lld.md`, 4.3](lld.md#43-transactionfreegateway)) | S4 test; connection hold time metric; F01 timings |
| S7 | Rows are locked in one fixed order: the order row, then stock rows by SKU. The attempt, reservations and refunds of an order change only under its order lock, so their sequence is free | Every use case | F01, F18 (no deadlock) |

### Money

| # | Always true | Enforced by | Proven by |
| --- | --- | --- | --- |
| M1 | At most one charge per order | One payment attempt per order (I1 core); confirm is never replayed with a new key or after Pay ends; a Pay replay never calls the provider (C8a) | F05, F06, F25, F33; global invariant 2 |
| M2 | A payment attempt is committed as `CREATED` before any provider call | `payment`: own short transaction before the call | F24 |
| M3 | Only one Pay request confirms an attempt. It sends the confirm at most twice, with one key ([`lld.md`, 8.1](lld.md#who-repeats-a-call-and-why-also-after-a-429)). After that, a lost confirm reply is settled only by retrieve | `payment` + `recover` | F06 |
| M4 | A lost create reply is settled by a create replay with the same idempotency key. A replay moves no money | `recover` | F05 |
| M5 | A new payment request (a new Pay key) after `expiresAt` gets `409` and never reaches the provider. A same-key replay answers from the current state (C8a) | `ordering`: clock read after the order lock | F18 (b), F19 |
| M6 | The customer is never charged a total they did not see | `ordering`: re-price at checkout; the attempt charges the order's saved total | S2 checkout test (`price-changed`) |
| M7 | For a declined or never-charged attempt, the PaymentIntent is cancelled at the provider before the stock is released | `recover` and the payment use case | F07, F10, F11 |
| M8 | "No money was taken" is shown only after the provider accepted our cancel | `ordering`: `NOT_CHARGED` is set only after the cancel works | F07 |
| M9 | A known success is never dropped. It confirms the order, or it leads to a refund | One success rule (DEC-005 rule 12) | F17, F20, F30 |
| M10 | Total refunds of an attempt are not more than its captured amount | `payment`: database check | Global invariant 3 |
| M11 | A refund leaves `PENDING` only on a provider answer. A transport failure keeps it `PENDING` and it is retried with the same key | `recover` | F21 |
| M12 | A `FAILED` refund is final. It is never retried. It alerts a named owner and counts in the failed-refunds gauge | `recover` | F22 |
| M13 | Card data never reaches our service. We receive only a payment token | Browser tokenization (Payment Element model) | Security seams register |
| M14 | Money is `long` minor units plus a currency. I1 uses INR only | `Money` value type | Unit tests |
| M15 | Only the Pay request confirms a PaymentIntent. `recover` never confirms. The payment token is never stored | `payment`: confirm is reachable only from the Pay use case; the attempt has no token column | Review; F24, F25 (recover retrieves, never confirms) |

### Orders and recovery

| # | Always true | Enforced by | Proven by |
| --- | --- | --- | --- |
| O1 | One checkout idempotency key gives at most one order | `ordering`: idempotency record `checkout_request` ([`schema.md`](schema.md#71-t1-checkout-claim-the-key-then-reserve-under-a-savepoint-q4)) | F02 |
| O2 | The same checkout key with a different request is refused. (A Pay key has no such check: C8a, COM-104 Q10) | `ordering`: request fingerprint | F03 |
| O3 | Every non-settled order has a `next_check_at`. No non-final state waits for a request | `ordering`: every state change sets it | F04, F14, F27 |
| O4 | A settled order has `next_check_at = null`, except after a webhook made it due again (DEC-005 rule 7), until the next `recover` run resets it. Settled means `CONFIRMED` or `CANCELLED`, and no `PENDING` refund | `ordering` | Global invariant 4 (checked after `recover` has run) |
| O5 | `CONFIRMED` and `CANCELLED` are final order states. Only refund records change after that | Guarded changes | State tests |
| O6 | A `CONFIRMED` order has exactly one "order confirmed" notification, written in its confirm transaction | `ordering` + `notification`: one transaction | F26; global invariant 6 |
| O7 | A cancel after `CONFIRMED` gets `409` in I1 | `ordering` | F20 (c) |
| O8 | Decisions that read the order status, expiry, attempts and the clock run under the order row lock. The clock is read after the lock | `ordering` | F18 |
| O9 | All order, attempt, refund and reservation changes are guarded. A second, late or duplicate change does nothing | Every use case | F13, F28 |
| O10 | Recovery work is kept in the database (`next_check_at`), never only in memory | `ordering` | F24, F25, F27 |
| O11 | Every Pay reply comes from the committed state. A replay, or a request whose guarded change found the attempt already settled, answers from the current order and never calls the provider | `ordering`: one reply mapping for Pay | F25, F33 |
| O12 | A database outage can delay a result. It never makes a wrong result. After a failed commit, or a commit whose result is unknown, no provider call follows, and the caller gets `503` | M2 and the transaction chain in section 6 | Database outage tests ([`lld.md`, 16](lld.md#16-test-plan-for-each-slice)); F24 (same end state) |

### Webhooks

| # | Always true | Enforced by | Proven by |
| --- | --- | --- | --- |
| W1 | Only an event with a valid `Stripe-Signature` inside the time tolerance is accepted | `payment`: signature check | F16 |
| W2 | Each provider event is stored once (unique event ID) | `payment`: unique constraint | F13 |
| W3 | The webhook never acts on the event content. `recover` always retrieves the current provider state | Doorbell design | F15 |
| W4 | The webhook answers `2xx` only after its commit, so the provider sends it again if we fail | `ordering`: doorbell use case | F16, review |
| W5 | The immediate path is bounded. A full queue drops the task and the job settles the order | `payment-resolver` executor | F29 |

### Boundaries

| # | Always true | Enforced by | Proven by |
| --- | --- | --- | --- |
| B1 | A module uses another module only through its public API | Architecture tests | S1 boundary tests |
| B2 | No service build refers to `:tools:stripe-mock` | Boundary script | `./dev test` |
| B3 | `dev-ui`, `fault-injection` and stripe-mock `/_control` are never active in production | Startup checks | Startup tests |
| B4 | Internal IDs are UUIDv7, made in the application | Strong ID records | Unit tests |
| B5 | The PaymentIntent `client_secret` never leaves the server and is never logged | `StripeAdapter` drops it; it is not in any DTO or log field | Review; a log-scan test |

### Tests

| # | Always true | Enforced by | Proven by |
| --- | --- | --- | --- |
| T1 | Every fault test proves that its fault happened (rule applied, point reached, drop applied) | Shared assertion helper | Global invariant 7 |
| T2 | Every catalog scenario has a test | `@FaultScenario` catalog check | Catalog check |

## 3. System context

```mermaid
flowchart LR
    SH(["Shopper<br/>prototype UI, shopper view"])
    DV(["Developer<br/>developer view, Postman, JUnit"])
    OP(["Operator<br/>named alert owner"])
    subgraph OPS["order-processing-service (one deployable)"]
        APP["Modular monolith"]
    end
    DB[("PostgreSQL<br/>order_processing database")]
    PP["Payment provider<br/>stripe-mock (local, tests)<br/>or Stripe test mode (contract smoke)"]

    SH -->|"HTTP: checkout, pay, cancel, reads"| APP
    SH -.->|"card details (Stripe.js),<br/>real page only"| PP
    DV -->|"HTTP: /dev/... (dev-ui profile)"| APP
    APP --> DB
    APP -->|"create, confirm, retrieve,<br/>cancel, refund"| PP
    PP -->|"signed webhook"| APP
    APP -->|"WARN log + gauge"| OP
```

- No authentication until I4. Each trust assumption is a row in [`security-seams.md`](security-seams.md).
- The card is tokenized in the browser. Our server receives one payment token: `ctoken_*` from a real page, or a test `pm_*` ID. With stripe-mock, the page offers test `pm_card_*` IDs and does not call Stripe.js.
- Webhook trust is the shared signing secret only.

## 4. Modules

```mermaid
flowchart TD
    subgraph ORD["ordering"]
        CK["checkout"]
        PY["pay"]
        CN["cancel"]
        RC["recovery: job, doorbell,<br/>payment-resolver pool, recover"]
        CD(["port: CustomerDirectory"])
        PR(["port: ProductPricing"])
    end
    INV["inventory<br/>reserve, allocate, release,<br/>availability"]
    PAY["payment<br/>attempts, refunds, provider events"]
    GW(["port: PaymentGateway"])
    SA["StripeAdapter<br/>stripe-java 31.2.0"]
    NOT["notification<br/>in-app notifications"]
    DCU["devcustomer"]
    DCA["devcatalog<br/>GET /products"]

    ORD --> INV
    ORD --> PAY
    ORD --> NOT
    PAY --> GW
    SA -. implements .-> GW
    DCU -. implements .-> CD
    DCA -. implements .-> PR
    DCA -->|"advisory availability"| INV
```

Arrows show "depends on". `ordering` is the saga orchestrator in I1: it is the only module that calls several others. No module depends on `ordering`, except the two dev adapters that implement its ports.

| Module | Responsibility | Owns data | Must not |
| --- | --- | --- | --- |
| `ordering` | Checkout, pay, cancel, order reads, the recovery job, the webhook doorbell, `recover` | Orders, order lines, checkout idempotency records, order numbers | Call the provider directly; hold a lock across a provider call |
| `inventory` | Reserve, allocate, release; advisory availability | Stock items, stock reservations | Decide when to release (that is the order's release rule) |
| `payment` | Payment attempts, refunds, provider calls through `PaymentGateway`, webhook signature check and event store | Payment attempts, refunds, provider events | Change an order; act on webhook content |
| `notification` | Write and read in-app notifications | Notifications | Send email (I3) |
| `devcustomer` | Seeded customers behind `CustomerDirectory` | Dev customers | Exist after the identity-access adapter |
| `devcatalog` | Seeded SKUs and prices behind `ProductPricing`; product list | Dev products | Exist after the catalog adapter |

- `PaymentGateway` speaks in our words (payment attempt, amount, token). `StripeAdapter` maps it to Stripe. A later Razorpay adapter changes no domain code.
- `/dev/...` endpoints live in the module that owns the data, under the `dev-ui` profile: stock in `inventory`, and every endpoint with an order ID in `ordering`. For fault rules and the journal, `ordering` checks that the order exists and then calls `payment` ([`lld.md`, 6.6](lld.md#66-reads-and-dev-endpoints)).
- The webhook endpoint `POST /webhooks/stripe` belongs to `ordering`, because it changes an order's `next_check_at`. `payment` checks the signature and stores the event. See [section 12](#12-choices-this-design-makes), choice C6.

### Why `ordering` owns the webhook endpoint (C6)

```mermaid
sequenceDiagram
    participant M as Provider
    participant O as ordering: endpoint + doorbell
    participant P as payment: verify + store
    participant DB as PostgreSQL
    M->>O: raw body + Stripe-Signature
    O->>P: verify, store event, find order
    P-->>O: order ID (or none)
    O->>DB: rule 7 check, next_check_at = now, one commit with the event
    O-->>M: 2xx after the commit
```

| # | Reason |
| --- | --- |
| 1 | **One dependency direction.** `ordering → payment` already exists through `PaymentGateway`. If `payment` owned the endpoint, it would have to call `ordering` to make the order due: a cycle, or a port that hides one. With `ordering` as owner, the architecture tests enforce "`payment` never depends on `ordering`" (B1). |
| 2 | **The doorbell decision is order data.** DEC-005 rule 7 decides from the order state: payment events skip a `CONFIRMED` order, refund events always make the order due. `next_check_at` is an `ordering` column. Only `ordering` owns both. |
| 3 | **The secret stays in `payment`.** `payment` owns the signing secret, the signature check and the event table. `ordering` passes the raw body and header through and never sees the secret. |
| 4 | **One commit, as rule 4 requires.** The event insert and the `next_check_at` change commit together before the `2xx`. This is one of the shared-transaction places in [section 5](#5-data-ownership), so it is a named I2 trigger. |
| 5 | **The I2 cut is clean.** When `payment` becomes a service, its verify-and-store use case moves out unchanged. The provider then calls the payment service, which tells `ordering` "order X changed". `ordering` keeps its doorbell logic. Cost: the HTTP endpoint moves at I2. |

Rejected: `payment` owns the endpoint and calls a port that `ordering` implements. It compiles without a cycle, but `payment` must then know rule 7, which is `ordering` logic.

## 5. Data ownership

```mermaid
flowchart LR
    subgraph ordering
        O[("orders")] --- OL[("order lines")]
        O --- IK[("checkout<br/>idempotency records")]
    end
    subgraph inventory
        SI[("stock items")] --- SR[("stock reservations")]
    end
    subgraph payment
        PA[("payment attempts")] --- RF[("refunds")]
        PE[("provider events")]
    end
    subgraph notification
        N[("notifications")]
    end
    SR -.->|"order ID (no foreign key<br/>across modules)"| O
    PA -.->|"order ID"| O
    N -.->|"order ID"| O
```

- Each module reads and writes only its own tables. Other modules call its API.
- All tables are in one database, so one transaction can cover several modules. I1 uses this in these places, and each one is a planned I2 trigger scenario:

| Transaction | Modules in one commit |
| --- | --- |
| T1 checkout | `ordering` (order, lines, idempotency) + `inventory` (reservations) |
| T2 start payment | `ordering` (order lock, `next_check_at`) + `payment` (attempt insert) |
| T3 save ID | `ordering` (order lock, `cancel_requested_at` read, C14) + `payment` (PaymentIntent ID) |
| T4 apply result and every `recover` apply | `ordering` (order) + `inventory` (allocate or release) + `payment` (attempt, refund) + `notification` |
| Customer cancel | `ordering` (order) + `inventory` (release), reading `payment` (live attempt) |
| Webhook doorbell | `payment` (event insert) + `ordering` (`next_check_at`) |
- Whether a foreign key crosses a module boundary is a schema choice (COM-104).

## 6. Transactions and provider calls

A provider call is never inside a database transaction. A use case is a chain of short transactions with provider calls between them.

```mermaid
flowchart LR
    subgraph T1["T1 checkout"]
        A1["insert order + lines<br/>reserve each line<br/>save idempotency result"]
    end
    subgraph T2["T2 start payment"]
        A2["lock order, read clock<br/>check status, expiry, no attempt<br/>insert attempt CREATED"]
    end
    C1["provider: create<br/>PaymentIntent"]
    subgraph T3["T3 save ID (C14)"]
        A3["lock order, save PaymentIntent ID<br/>cancel requested? then no confirm"]
    end
    C2["provider: confirm"]
    subgraph T4["T4 apply result"]
        A4["lock order<br/>guarded change"]
    end
    T1 -.->|"shopper clicks Pay"| T2 --> C1 --> T3 --> C2 --> T4
```

| Transaction | Rows locked (in this order) | Commits |
| --- | --- | --- |
| T1 checkout | Stock items by SKU | Order `AWAITING_PAYMENT`, lines, reservations `ACTIVE`, idempotency result |
| T2 start payment | Order | Attempt `CREATED`; `next_check_at = now + grace` |
| T3 save ID | Order, attempt | PaymentIntent ID. Reads `cancel_requested_at`: if set, no confirm (C14) |
| T4 apply result | Order, stock items by SKU, reservations, attempt | One of: confirm, decline, unknown, never charged (see [`flows.md`](flows.md)) |
| Recover apply | Order, then as T4 | One guarded change per provider answer |

**The Pay request decides not to charge (C5, C14).** After a rejected token, or when T3 finds a cancel request, the Pay request cancels the PaymentIntent itself. It owns its young attempt (C9b). If that cancel works, T4 closes the attempt as `NOT_CHARGED`. If the cancel fails, the attempt stays `CREATED`, the request replies `202` with the current order, and `recover` settles it after the grace period (never charged, DEC-005 rule 11).

The same rule holds in `recover`: read, call the provider, then apply the answer in a short transaction under the order lock.

## 7. Recovery

### Triggers

```mermaid
flowchart LR
    J["@Scheduled job<br/>fixedDelay 30 s<br/>claims one due order,<br/>then the next"] -->|"lease"| R["recover(orderId)"]
    W["Webhook doorbell<br/>verify, store, next_check_at = now"] -->|"after commit,<br/>payment-resolver pool<br/>2 threads, queue 100"| R
    R -->|"retrieve, cancel,<br/>create replay, refund"| P["Payment provider"]
    R -->|"guarded change<br/>under the order lock"| DB[("database")]
```

- **Claim.** `UPDATE … WHERE id = (SELECT … WHERE next_check_at <= now LIMIT 1 FOR NO KEY UPDATE SKIP LOCKED) RETURNING id`. With `IN` instead of `=`, it could take more than one order ([`schema.md`, 7.5](schema.md#75-lease-claim)). The update moves `next_check_at` forward as a lease. The job claims one order, handles it, then claims the next. A run stops when nothing is due, or after 5 minutes ([`lld.md`, 7.2](lld.md#72-the-job), L7). The immediate path claims one order through the same lease.
- **Crash.** A dead worker's lease runs out, and the order is due again. Correctness comes from guarded changes, not from the lease.
- **Tests.** The test profile turns `@Scheduled` off. Tests call `recoveryJob.runOnce()`.
- **Young attempts belong to their request, with one exception (C9b, amended by L11).** A `CREATED` attempt younger than the grace period is due early only because a webhook or a cancel request woke it. `recover` then retrieves the PaymentIntent, if its ID is saved. It applies the success rule on `succeeded`. Any other answer changes nothing: the confirm can still be on its way. The grace period is 2 minutes, about twice the worst time of one Pay (DEC-004 rule 15; [`lld.md`, 8.1](lld.md#81-provider-calls)).
- **`recover` never confirms (M15).** Past the grace period it treats the request as dead. A `requires_payment_method` PaymentIntent with no error is cancelled (never charged), not confirmed. If the stalled request's confirm reaches the provider later, both orders are safe: after our cancel, the confirm fails; before our cancel, the cancel is refused and the success rule applies.

### When an order is due

| Order situation | `next_check_at` |
| --- | --- |
| `AWAITING_PAYMENT`, no attempt | `expiresAt` |
| Attempt `CREATED` | attempt creation + grace period |
| Attempt `UNKNOWN`, or a decline whose PaymentIntent is not cancelled yet | now + next backoff step (30 s, 1 m, 2 m, 5 m, 15 m, then hourly) |
| Cancel requested with a live attempt | now (for a young attempt, only `succeeded` is applied; else the end of the grace period) |
| Webhook received (any order that is not `CONFIRMED`; refund events always) | now |
| Final, with a `PENDING` refund | now + next refund backoff step |
| Settled | `null` |
| Claimed by a worker | now + lease (2 minutes; one `recover` run takes 40 s at worst, [`lld.md`, 8.1](lld.md#81-provider-calls)) |

### What `recover` does

`recover` loads the order, decides one provider step, calls the provider outside any transaction, then applies the answer under the order lock. It repeats until no provider step is left or the provider gives no answer. When it writes a future `next_check_at`, it writes only over its own lease value: if the doorbell set "now" during the provider call, that value is kept, so the order stays due ([`schema.md`, section 7.5](schema.md#75-lease-claim)).

```mermaid
flowchart TD
    S["recover(order)"] --> F{"order final?"}
    F -->|"yes"| RF["settle a live attempt (only after a bug, F17),<br/>then the refunds (table below)"]
    F -->|"no"| A{"payment attempt?"}
    A -->|"none"| EX{"now >= expiresAt?"}
    EX -->|"yes"| C1["CANCELLED (RESERVATION_EXPIRED)<br/>release stock"]
    EX -->|"no"| N1["not due: next_check_at = expiresAt"]
    A -->|"CREATED, younger than grace"| YG{"PaymentIntent ID saved, and<br/>retrieve says succeeded?"}
    YG -->|"yes"| SR
    YG -->|"no"| N2["change nothing:<br/>next_check_at = end of grace"]
    A -->|"DECLINED, PaymentIntent open"| CXD["cancel PaymentIntent<br/>(declined)"]
    A -->|"CREATED after grace, or UNKNOWN"| ID{"PaymentIntent ID saved?"}
    ID -->|"no"| RP["replay create<br/>with the same key"]
    RP -->|"got the ID"| RT
    RP -->|"no answer"| BK["attempt UNKNOWN, order PAYMENT_UNKNOWN<br/>keep stock, next backoff step"]
    ID -->|"yes"| RT["retrieve PaymentIntent"]
    RT -->|"succeeded"| SR["success rule"]
    RT -->|"requires_payment_method<br/>+ last_payment_error"| DC["attempt DECLINED"] --> CXD
    RT -->|"requires_payment_method, no error<br/>(or requires_action in I1 core)"| CX["cancel PaymentIntent<br/>(never charged)"]
    RT -->|"canceled"| CW
    RT -->|"no answer"| BK
    CX -->|"works"| CW["close attempt: DECLINED stays,<br/>or NOT_CHARGED<br/>order CANCELLED, release stock"]
    CX -->|"refused: already succeeded"| SR
    CX -->|"no answer"| BK
    CXD -->|"works"| CW
    CXD -->|"refused: already succeeded"| SR
    CXD -->|"no answer"| KD["attempt stays DECLINED, PaymentIntent open<br/>order state unchanged, keep stock,<br/>next backoff step (C1)"]
    SR --> SC{"which case?"}
    SC -->|"no cancel request,<br/>reservation ACTIVE"| OK["CONFIRMED<br/>allocate, notify"]
    SC -->|"cancel requested"| CC["CANCELLED (CUSTOMER_CANCELLED)<br/>release, refund"]
    SC -->|"reservation not ACTIVE"| SU["CANCELLED (STOCK_UNAVAILABLE)<br/>refund, notify"]
```

Cancel reasons for the "close attempt" box:

| Attempt outcome | Cancel requested? | Order reason |
| --- | --- | --- |
| `DECLINED` | No | `PAYMENT_DECLINED` |
| `NOT_CHARGED` | No | `PAYMENT_NOT_COMPLETED` |
| `DECLINED` or `NOT_CHARGED` | Yes | `CUSTOMER_CANCELLED` |

**Refunds of a final order.** `recover` handles each refund of the order:

| Refund | Provider step | Result |
| --- | --- | --- |
| `PENDING`, no provider refund ID | Create the refund with its own key. The reply gives only the ID: a replay returns the saved first reply, which can be old ([`lld.md`, 4.1](lld.md#41-paymentgateway)) | Still `PENDING`, now with the ID, then the next row. `FAILED` if the create is refused |
| `PENDING`, provider ID saved | Retrieve | `SUCCEEDED`, `FAILED`, still `PENDING`, or no answer |
| `SUCCEEDED` (woken by a refund webhook) | Retrieve | `FAILED` if the provider says so, else no change |
| `FAILED` | None | Final |
| `CANCELLED` order that still has a live attempt, woken by a webhook | Retrieve the PaymentIntent | `succeeded`: attempt `SUCCEEDED`, order stays `CANCELLED`, create a refund (late success, DEC-005 rule 7). Otherwise close the attempt as above |

On normal paths a final order has no live attempt, because a cancelled PaymentIntent cannot succeed. Only a bug or a manual edit gives one (F17). `recover` settles the attempt before the refunds.

The order is settled when it is final and no refund is `PENDING`.

### Database outage

The database is the only record of truth. When we cannot commit, we do nothing that moves money or stock (O12). Every state change is a transaction, no provider call is inside one, and the record is committed before the provider call (M2). So an outage delays results but never makes a wrong one. Every caller has a safe retry: the same key, a redelivery, or the next job run.

```mermaid
flowchart LR
    REQ["Request: checkout,<br/>pay, cancel, read"] -->|"commit fails"| R503["503 + Retry-After<br/>problem: service-unavailable"]
    R503 -->|"UI retries with the same key"| REQ
    WH["Webhook"] -->|"store fails"| W503["503"]
    W503 -->|"provider redelivers,<br/>up to about 3 days"| WH
    JOB["Recovery job"] -->|"claim or apply fails"| LOG["ERROR log + metric,<br/>end the run"]
    LOG -->|"next run in 30 s"| JOB
```

| Caller | Where the database fails | What is true then | Reply or action | How it recovers |
| --- | --- | --- | --- | --- |
| Checkout | T1 | Nothing committed (DEC-004 rule 2), or committed with the reply lost (below) | `503` | The UI retries with the same checkout key (C12) |
| Pay | T2, before any provider call | No attempt and no provider call, or the attempt committed with the reply lost (below) | `503` | The UI retries with the same Pay key (C12b). With no attempt, it runs as a new request |
| Pay | T3, after create | A PaymentIntent exists, its ID is not saved. We do not confirm: confirm needs a saved ID | `503` | After the grace period, `recover` replays the create with the same key, gets the ID, finds it never charged and cancels it |
| Pay | T4, after confirm | Money may have moved and is not recorded | `503` | `recover` after the grace period retrieves and applies the success rule. The webhook (below) also wakes it. A same-key retry gets the C8a answer once the database is back |
| Order read | The query | — | `503` | No cache fallback: an old state ("Waiting for payment" after a payment) would be a false answer |
| Cancel | Its transaction | Nothing changed | `503` | Cancel is idempotent (C10), so a retry is safe |
| Webhook | Event insert or doorbell | The signature check needs no database and still runs first | `503` | The provider redelivers (W4) |
| Recovery job | Claim or apply | No change. A taken lease runs out | `ERROR` log, metric; the scheduler keeps running | The next run. Every repeated provider step is safe: retrieve, cancel, a same-key create replay, a same-key refund |
| `payment-resolver` task | The same | The same | The task is dropped | The job (DEC-005 rule 6) |

**When a job run fails.** The risk is not one failed run. The risk is a job that stops running, because then nothing expires holds or settles payments, and no request notices.

| Failure | What happens | Design rule |
| --- | --- | --- |
| The claim query fails (database down) | The run ends. Nothing was claimed, so nothing is lost | The job catches the failure, logs `ERROR`, counts it, and returns. It does not rely on the scheduler to swallow it |
| `recover` fails for one order | That order's lease runs out, and it is due again | The job catches the failure per order and goes on with the next one. One bad order never stops the others |
| An exception escapes anyway (a bug) | Spring logs it and runs the job again after the fixed delay. A repeating `@Scheduled` task uses a log-and-suppress error handler (checked in `spring-context` 7.1.0: `TaskUtils.getDefaultErrorHandler(true)`) | Our own catch is the first guard; Spring's handler is the second |
| A run hangs (no exception) | `fixedDelay` waits for the run to end, so no later run starts. This is worse than a failure | Every call in a run has a deadline: the statement timeout, the pool wait and the provider timeouts (coding standard, section 6) |
| The job stops for any other reason | Nothing in the requests notices | A gauge "time since the last finished job run" and the alert "Recovery job stalled" ([section 9](#9-observability-and-alerts)) catch every cause |

**A failed commit may still have committed.** If the connection breaks during the commit, the service gets an error, but the database may have stored the data: the reply was lost, not the data. We cannot ask the database while it is down, so the service treats the outcome as unknown. It replies `503` and makes no provider call. The next step finds whichever state is true:

| Transaction | If the commit was stored | Result |
| --- | --- | --- |
| T1 checkout | The order exists | A same-key retry finds it through the idempotency record (O1). If the shopper changes the cart first, EC3c applies |
| T2 start payment | Attempt `CREATED`, and the provider was never called | A same-key retry gets `202` (C8a never calls the provider). After the grace period, `recover` makes the first create, finds it never charged and cancels it: `NOT_CHARGED`, `PAYMENT_NOT_COMPLETED`. The shopper checks out again (EC87). Same end state as F24 |
| T3 save ID | The ID is saved; confirm was not sent | A same-key retry gets `202`. After the grace period, `recover` retrieves the PaymentIntent (no create needed), finds it never charged and cancels it. Same end state as T2 |
| T4 apply result | The result is saved | A same-key retry gets it (C8a) |
| Cancel | The cancel is saved | A retry gets the current order (C10) |
| Webhook doorbell | Event stored, order due | The redelivery is a duplicate event, a no-op `2xx` (W2). The job runs `recover`, because `next_check_at` is saved |
| Recover apply | The change is saved | Guarded changes; the next run reads the state |

Only the T2 and T3 rows cost the shopper something: the order is cancelled although they wanted to pay. No money moves. It is rare, and the order needs both an outage and a commit at the same moment. E1 later lets the shopper pay again on the same order.

Effects that the design accepts or handles:

| Effect | Handling |
| --- | --- |
| Holds last longer, because expiry cannot run | Stock is never lost or oversold. Same trade-off as DEC-004 cost 2 |
| A backlog after a long outage | The job takes one order after another for up to 5 minutes, waits 30 s, and goes on. Nothing is lost: the orders stay due in the database |
| Request threads must not hang | Bounded pool wait (2 s), lock wait (3 s), statement timeout (5 s) and network timeout (10 s) ([`lld.md`, 8.2](lld.md#82-database)) |
| The instance cannot serve | The readiness health group is configured to include the database check (Spring Boot does not include it by default), so the instance reports "not ready". `./dev verify` shows it |
| Someone must know | Alert "Database unavailable" ([section 9](#9-observability-and-alerts)) |

`503` is chosen over `500` because it tells the UI "temporary: retry with the same key", which is the safe action for checkout, Pay and cancel. A `500` reads as a defect. This choice is for order processing only. It does not decide Catalog's open point in COM-90.

## 8. Local deployment

```mermaid
flowchart LR
    subgraph Host["Developer machine"]
        BR["Browser<br/>prototype UI"]
        OPS["order-processing-service<br/>profiles: local, dev-ui,<br/>optional fault-injection<br/>127.0.0.1:8083"]
        SM["stripe-mock<br/>./gradlew :tools:stripe-mock:bootRun<br/>127.0.0.1:8084"]
        SL["stripe listen --forward-to<br/>(contract smoke only)"]
        subgraph Compose["Docker compose"]
            PG[("PostgreSQL 18<br/>127.0.0.1:55432<br/>databases: order_processing, stripe_mock")]
        end
    end
    ST["Stripe test mode"]
    BR --> OPS
    OPS --> PG
    SM --> PG
    OPS -->|"base URL + sk_test_stripe_mock"| SM
    SM -->|"webhook, whsec_stripe_mock_local"| OPS
    OPS -.->|"contract smoke: real keys"| ST
    ST -.-> SL -.-> OPS
```

```mermaid
flowchart LR
    subgraph JUnit["JUnit test JVM (merge gate)"]
        T["test + order service<br/>in-process, Clock injected,<br/>@Scheduled off"]
    end
    TPG[("Testcontainers<br/>PostgreSQL")]
    TSM["Testcontainers<br/>stripe-mock image"]
    T --> TPG
    T -->|"mapped random port"| TSM
    TSM -->|"webhook to the host port<br/>of the test service"| T
```

- `order_processing` database and its role are new. `deployment/local/postgres/init-databases.sh` creates them, as for catalog.
- In JUnit, stripe-mock must reach the test's webhook endpoint on the host. Testcontainers can expose a host port to a container. The image build and the wiring: [`lld.md`, 13.5 and 15](lld.md#15-local-stack-and-scripts).
- The start script is `./dev-order-service` ([`lld.md`, 15](lld.md#15-local-stack-and-scripts), L18).

## 9. Observability and alerts

| Signal | What it shows |
| --- | --- |
| Structured JSON logs with `orderId`, `paymentAttemptId`, `checkoutKey` in MDC | One order's story |
| Stage timers: reserve, provider call, confirm, recover (p95, p99) | Where time goes; F00 and F01 baselines |
| Outcome counters, labelled by result only | Rates of success, decline, unknown, expiry |
| Gauge: oldest non-final order age | Stuck orders |
| Gauge: how late the most overdue order is | The job cannot keep up, for example because the provider is slow ([`lld.md`, 7.2](lld.md#72-the-job)) |
| Gauge: oldest live attempt age: `CREATED` past grace, `UNKNOWN`, or `DECLINED` with an open PaymentIntent (C1) | Stuck payments, including a decline whose PaymentIntent cancel keeps failing |
| Gauges: live attempts, and pending refunds, older than 6 hours | How many cases a person must look at |
| Gauge: `FAILED` refunds not yet handled by a person | Money owed to customers |
| Counter: resolver tasks rejected (queue full) | F29 |
| Hikari pool metrics, connection hold time | The hot-SKU and Shopify lesson |
| Counter: webhook events for an unknown order | A second system on our provider account, or test data left over (C11) |
| Counter: `503` replies, and failed job runs | Database outage ([section 7](#database-outage)) |
| Gauge: time since the last finished job run | A stopped or hung recovery job ([section 7](#database-outage)) |

| Alert (I1: `WARN` log + gauge) | Fires when | Owner |
| --- | --- | --- |
| Payment unresolved | A live attempt is older than 6 hours: `UNKNOWN`, `CREATED` past grace, or `DECLINED` with an open PaymentIntent (`recovery.unresolved-alert-after`, default 6 hours). DEC-004 rule 13 requires this alert while stock is held for an unsettled payment | Named owner (to name) |
| Database unavailable | The readiness check fails, or job runs fail in a row | Named owner |
| Recovery job stalled | No job run has finished for 10 minutes ([`lld.md`, 7.2](lld.md#72-the-job)) | Named owner |
| Orders overdue | The most overdue order is more than 5 minutes late (`recovery.overdue-alert-after`). Expired stock then stays reserved too long | Named owner |
| Refund unresolved | A refund is `PENDING` for 6 hours | Named owner |
| Refund failed | A refund becomes `FAILED` | Named owner, at once |

The alerts for a payment or a refund fire once for **each** payment or refund. So an old open case never hides a new one ([`lld.md`, 14](lld.md#alerts-one-for-each-case-rv4)).

The dashboards and alert rules arrive in the first slice of I2.

## 10. Security seams

This design adds no new trust assumption. The endpoint inventory, the dev-only surfaces and the secrets are in [`security-seams.md`](security-seams.md). These points are fixed by this design:

- `POST /webhooks/stripe` is the only endpoint that the provider calls. The signature is its only trust.
- `/dev/...` endpoints are in the owning modules, active only in `dev-ui`, bound to `127.0.0.1`.
- The PaymentIntent `client_secret` never leaves the server and is never logged (B5). We confirm on the server, so the browser never needs it. A leaked `client_secret` would let a browser confirm an open PaymentIntent with Stripe.js.
- The payment token is used for one confirm and never stored (M15).

## 11. Edge cases

Each row names the rule that handles the case and the flow or scenario that shows it. "Flow" links go to [`flows.md`](flows.md).

### Checkout

| # | Edge case | What happens | Rule | Flow / scenario |
| --- | --- | --- | --- | --- |
| EC1 | A line has not enough stock | The transaction rolls back. No order exists. Only the idempotency result is kept | DEC-004 rules 2, 8 | [Checkout](flows.md#1-checkout); F01 |
| EC2 | The price changed since the shopper saw it | `409 price-changed` with the current prices. No order | DEC-002 rule 6 | [Checkout](flows.md#1-checkout) |
| EC3 | The same checkout key arrives many times at once | One order. Other replies are the replay or `idempotency-key-in-progress` | O1 | [Checkout](flows.md#1-checkout); F02 |
| EC3a | The shopper double-clicks "Place order", or the browser sends the checkout again after a timeout or a page reload | One order. The UI sends the same checkout key every time, so EC3 applies | O1; choice C12 | [Checkout](flows.md#1-checkout); F02 |
| EC3b | The same customer places the same lines again on purpose: a new checkout after a success, or a manual retry after a failed or cancelled order | Two orders. There is no duplicate check on the content of an order. Each order needs its own Pay, so money moves twice only if the shopper pays twice. An unpaid order expires after 10 minutes (EC8) | Choice C13 | [Checkout](flows.md#1-checkout) |
| EC3c | The `201` of a checkout is lost, and the shopper then changes the cart | The UI makes a new key, so a second order is created. The first order is never paid and expires after 10 minutes. No money moves | Choice C12 | — |
| EC3d | The shopper checks out the same cart on two devices | Two orders: `localStorage` keys are not shared across devices. The later cart service closes this with a cart ID + version key | Choices C12, C13 | — |
| EC4 | The same key arrives with different lines | Refused: `idempotency-key-reused-with-different-request` | O2 | F03 |
| EC5 | Unknown customer, unknown SKU, quantity under 1, no lines, or the same SKU on two lines | Refused before any reservation: `400 invalid-request`, with a violation that names the field (`DUPLICATE` for the same SKU twice, `UNKNOWN` for an unknown SKU or customer) ([`api.md`, 3.1](api.md#31-post-apiv1checkouts)) | Choice C7 | — |
| EC6 | Two checkouts take the same SKUs in different line orders | Lines are reserved in SKU order, so no lock cycle | S7 | F01 |
| EC7 | Order number collision | One retry with a new number, through `INSERT … ON CONFLICT (order_number) DO NOTHING` inside T1 ([`schema.md`](schema.md#72-the-order-number-retry-q5)) | DEC-006 | — |
| EC8 | The shopper never pays | The job cancels at `expiresAt`: `RESERVATION_EXPIRED` | DEC-005 | [Expiry](flows.md#7-expiry-of-an-unpaid-order); F04 |
| EC9 | The countdown reaches 0:00 before the job runs | The page shows "Time is up" and disables Pay. The server refuses a late Pay anyway | DEC-006; M5 | F19 |
| EC10 | Many buyers want the last units of one SKU | They queue on one row. Correct, but slower. Remedies wait for I5 numbers | DEC-004 rule 17 | F01 |

### Paying

| # | Edge case | What happens | Rule | Flow / scenario |
| --- | --- | --- | --- | --- |
| EC11 | Pay after `expiresAt`, before the job ran | `409 reservation-expired`. No attempt, no provider call | M5 | [Pay](flows.md#2-pay-success); F19 |
| EC12 | Pay with a new key on an order that is not `AWAITING_PAYMENT` | `409 order-not-payable`. A same-key replay answers from the current state instead (EC13) | DEC-004 | [Pay](flows.md#2-pay-success) |
| EC13 | Pay again on an order that already has an attempt (I1 core): a double-click, a second tab or a browser retry | A different key while the order is `AWAITING_PAYMENT`: `409 payment-already-attempted`; once the first payment has moved the order on: `409 order-not-payable` (EC12). The same key: the C8a reply for the attempt state (`202` for `CREATED` or `UNKNOWN`, `402` for `DECLINED`, the current order otherwise), whatever token the body carries: after a reload, Stripe.js makes a new `ctoken_`, and it is ignored (COM-104, Q10). No case calls the provider again | M1, O11; choices C8, C8a | [Pay](flows.md#2-pay-success); F33 |
| EC14 | The payment token has a bad format | `400`. No attempt is created | Choice C5 | — |
| EC15 | The provider rejects the token (not a decline: for example, an expired `ctoken_*`) | Never-charged path: the request cancels the PaymentIntent, `NOT_CHARGED`, `PAYMENT_NOT_COMPLETED`. If that cancel fails: the attempt stays `CREATED`, reply `202`, and `recover` cancels after the grace period | Choice C5 | — |
| EC16 | Card declined | Cancel the PaymentIntent, then `CANCELLED (PAYMENT_DECLINED)`, release. `402` | DEC-004 rule 5 | [Decline](flows.md#3-pay-decline); F10 |
| EC17 | Card declined, and the PaymentIntent cancel fails | Attempt `DECLINED`, PaymentIntent still open, order stays `AWAITING_PAYMENT`, stock reserved, order due. `402` to the shopper. The job cancels later | DEC-004 rules 5, 13; choice C1 | [Decline](flows.md#3-pay-decline); F11 |
| EC18 | Create reply lost (no PaymentIntent ID) | `202`. `recover` replays the create, finds it never confirmed, cancels it: `NOT_CHARGED`, `PAYMENT_NOT_COMPLETED` | DEC-005 rules 9, 11 | [Lost reply](flows.md#4-pay-lost-reply); F05 |
| EC19 | Confirm reply lost after the charge | `202`, `PAYMENT_UNKNOWN`. `recover` retrieves `succeeded`: `CONFIRMED`. One charge | DEC-005 rule 9 | [Lost reply](flows.md#4-pay-lost-reply); F06 |
| EC20 | Confirm gets `500` and nothing was charged | `202`. `recover` finds "not charged", cancels: `NOT_CHARGED` | DEC-005 rule 11 | F07 |
| EC21 | Confirm gets `429` | Our adapter sends it once more, with the same key, after 0.5 to 1 s. If that fails too: as EC20 | DEC-005 rule 11; [`lld.md`, 8.1](lld.md#who-repeats-a-call-and-why-also-after-a-429) | F08 |
| EC22 | The provider is slow and acts after our timeout | The provider decides. `recover` reads the outcome, or its cancel wins and the late confirm is refused | Charting record E8 | F09 |
| EC23 | Provider down for hours | Stock stays reserved after `expiresAt`. Other buyers get `insufficient-stock`. Alert at 6 hours | DEC-004 rule 13 | F12 |
| EC24 | Retrieve shows `canceled` (our cancel worked, but we did not save its result) | Same as "cancel works" | Choice C4 | — |
| EC25 | Retrieve shows `requires_action` (3-D Secure, not offered in I1 core) | Same as never charged: cancel the PaymentIntent | Choice C4 | — |
| EC26 | `recover` confirms the order before the payment request saves its reply. A webhook or a cancel woke the order while the request still waited (C9b, L11), or the request was slower than the grace period | The request's guarded change does nothing. The request answers from the current order: `201` | O9, O11; choices C9, C9b | [Lost reply](flows.md#4-pay-lost-reply) |
| EC27 | The payment request times out, but `recover` already settled the order | The request does not overwrite it (`UNKNOWN` only if still `CREATED`). It answers from the current order | O9; choice C9 | [Lost reply](flows.md#4-pay-lost-reply) |
| EC27a | The Pay thread stalls past the grace period after create, before its confirm reaches the provider | `recover` sees "never charged" and cancels the PaymentIntent: `NOT_CHARGED`, `PAYMENT_NOT_COMPLETED`. The late confirm then fails at the provider. The request answers from the current order. No money moves | M15; choices C9, C9b | [Lost reply](flows.md#4-pay-lost-reply) |
| EC28 | The server stops after `CREATED`, before create | `recover` sends the first create, finds it never confirmed, cancels it: `NOT_CHARGED` | DEC-005 rule 11 | [Crash](flows.md#12-crash-and-restart); F24 |
| EC29 | The server stops after the charge, before saving the reply | `recover` retrieves `succeeded`: `CONFIRMED`. One charge | DEC-005 | [Crash](flows.md#12-crash-and-restart); F25 |
| EC30 | The server stops inside the confirm transaction | Nothing of it is saved. `recover` confirms later, with one notification | O6 | F26 |
| EC31 | A `CREATED` attempt passes the grace period and the provider gives no answer | Attempt `UNKNOWN`, order `PAYMENT_UNKNOWN`, backoff | Choice C3 | — |
| EC32 | Stripe saved a `500` for our create key | Every replay gets the same `500`. Stock stays reserved; alert at 6 hours. Known gap | DEC-005 open point 2 | F31 (a) |
| EC32a | Stripe refuses our PaymentIntent create (`400` or `402`, but not `idempotency_error`) | No PaymentIntent exists. Attempt `NOT_CHARGED` with `create_refused_code`, order `CANCELLED (PAYMENT_NOT_COMPLETED)` (or `CUSTOMER_CANCELLED` after a cancel request), stock released, `ERROR` log | Q15 in [`schema.md`](schema.md#10-choices-made-in-com-104) | F34 (a) |
| EC32b | Our API key is wrong (`401`) or has no permission for a call (`403`) | A defect in our setup, not a payment result. No state changes and no refund becomes `FAILED`. `ERROR` log. After the key is corrected, `recover` finishes the work | [`lld.md`, 4.2](lld.md#42-stripeadapter-how-a-stripe-answer-becomes-our-word) | F34 (c) |
| EC33 | Resolution takes longer than 24 hours | Stripe can forget the key. The 6-hour alert fires first. Residual risk | DEC-005 rule 9 | — |

### Races

| # | Edge case | What happens | Rule | Flow / scenario |
| --- | --- | --- | --- | --- |
| EC34 | Payment request and expiry sweep reach one order together | The order row lock orders them. Payment first: no release. Sweep first: `409` | O8, S3 | [Lock-order race](flows.md#10-lock-order-race-payment-against-the-sweep); F18 |
| EC35 | The sweep sees an attempt younger than the grace period | It never releases the stock. It applies a success if the provider reports one; else it changes nothing (C9b, L11) | DEC-004 rule 15 | F18 (c) |
| EC36 | Cancel arrives after the confirm was sent, before the success webhook, and the payment succeeds | `202`, then `CANCELLED (CUSTOMER_CANCELLED)` and a refund | DEC-005 rule 12 | [Cancel](flows.md#8-customer-cancel); F20 (a) |
| EC36a | Cancel arrives while a young attempt waits for its create reply, before the confirm | `202`. T3 sees `cancel_requested_at` and sends no confirm. The request cancels the PaymentIntent: `NOT_CHARGED`, `CANCELLED (CUSTOMER_CANCELLED)`, no charge, no refund | Choice C14 | [Cancel](flows.md#8-customer-cancel); F20 (d) |
| EC37 | Success webhook arrives before the cancel | `CONFIRMED`, then the cancel gets `409` | O7 | F20 (c) |
| EC38 | Job and webhook path reach one order together | The lease lets one run. If both run, the guarded change applies once | O9 | F28 |
| EC39 | Two application instances run the job | `SKIP LOCKED` gives each instance different orders | DEC-005 rule 2 | F27 |
| EC40 | A worker stops while it holds a lease | The lease runs out; the next run handles the order | DEC-005 rule 3 | F27 |
| EC41 | The resolver queue is full | The task is dropped and counted. The job settles the order | W5 | F29 |

### Cancel

| # | Edge case | What happens | Rule | Flow / scenario |
| --- | --- | --- | --- | --- |
| EC42 | Cancel with no live attempt | `CANCELLED (CUSTOMER_CANCELLED)`, release, `200` | DEC-004 rule 16 | [Cancel](flows.md#8-customer-cancel) |
| EC43 | Cancel with a live attempt; payment never charged | `202`, then `CANCELLED (CUSTOMER_CANCELLED)`, no refund | DEC-005 rule 11 | F20 (b) |
| EC44 | Cancel with a live attempt; the card is declined | `202`, then `CANCELLED (CUSTOMER_CANCELLED)` | Choice C2 | — |
| EC45 | Cancel after `CONFIRMED` | `409 order-not-cancellable` | O7 | F20 (c) |
| EC46 | Cancel again while a cancel request is open | `202` again with the same order body. The first `cancel_requested_at` stays; nothing is written. No second cancellation exists: the cancel is one field on the order | O9; choice C10 | [Cancel](flows.md#8-customer-cancel) |
| EC47 | Cancel on a `CANCELLED` order (a lost reply, an expired or declined order, an old page) | No change; `200` with the current order and its original reason ([`api.md`, 3.4](api.md#34-post-apiv1ordersorderidcancellation)) | Choice C10 | [Cancel](flows.md#8-customer-cancel) |
| EC48 | Cancel on a declined order whose PaymentIntent cancel failed (EC17) | `202`. The open PaymentIntent is a live attempt | Choice C1 | — |

### Success outcomes

| # | Edge case | What happens | Rule | Flow / scenario |
| --- | --- | --- | --- | --- |
| EC49 | Success, no cancel request, reservation `ACTIVE` | `CONFIRMED`, allocate, notify, one transaction | DEC-005 rule 12 | [Pay](flows.md#2-pay-success); F00 |
| EC50 | Success on an order that is already `CANCELLED` | Order stays `CANCELLED`; attempt `SUCCEEDED`; refund | DEC-005 rule 7 | [Late success](flows.md#11-paid-but-no-stock-and-late-success); F17 |
| EC51 | Success, but the reservation is no longer `ACTIVE` (bug or manual edit) | `CANCELLED (STOCK_UNAVAILABLE)`, refund, notify | DEC-004 rule 18 | [Paid, no stock](flows.md#11-paid-but-no-stock-and-late-success); F30 |
| EC52 | One success learned three times (reply, webhook, job) | Applied once | O9 | F13, F28 |

### Refunds

| # | Edge case | What happens | Rule | Flow / scenario |
| --- | --- | --- | --- | --- |
| EC53 | Refund create times out or gets `429` | Stays `PENDING`; retried with the same key | M11 | [Refund](flows.md#9-refund-and-its-retries); F21 |
| EC54 | Refund create reply lost | The same-key retry gets the saved reply, which can be old. `recover` takes only the ID from it, then retrieves the refund | M11 | F21 (b), (c) |
| EC55 | Refund is `pending` at the provider | Order stays due until it settles | DEC-005 rule 10 | F23 |
| EC56 | Refund `succeeded`, then `failed` minutes later | The refund webhook makes the order due; `recover` sets `FAILED`; alert; gauge | M12 | [Refund](flows.md#9-refund-and-its-retries); F22 |
| EC57 | That `refund.failed` event is lost | Nobody notices. Known gap until the bulk reconciliation job exists (section 13) | DEC-005 open point 1 | F32 |
| EC58 | Stripe saved a `500` for our refund key | Every retry gets it. Alert at 6 hours. Known gap | DEC-005 open point 3 | F31 (b) |
| EC58a | Stripe refuses our refund create (`400` or `402`, but not `idempotency_error`), for example `charge_already_refunded` after a manual Dashboard refund | No refund object exists. Refund `FAILED` with `create_refused_code`; the `FAILED` alert and gauge; a person acts | Q15 | F34 (b) |
| EC59 | Refund still `PENDING` after 6 hours | Alert with a named owner | DEC-005 rule 10 | — |
| EC60 | A refund event carries no `order_id` | The order is found by the saved PaymentIntent ID | DEC-005 rule 4 | [Webhook](flows.md#6-webhook-doorbell) |
| EC61 | A bug asks for more refund than was captured | The database check refuses it | M10 | — |
| EC62 | A refund made outside our service (Stripe Dashboard) | Not designed. Map fog | Charting record, deferred items | — |
| EC63 | What a person does about a `FAILED` refund | Not designed. Map fog | DEC-005 rule 10 | — |

### Webhooks

| # | Edge case | What happens | Rule | Flow / scenario |
| --- | --- | --- | --- | --- |
| EC64 | Wrong, missing or old signature | `400 webhook-signature-invalid`. No event row, no change | W1 | [Webhook](flows.md#6-webhook-doorbell); F16 |
| EC65 | The same event again | Stored once; the duplicate is a no-op with `2xx` | W2 | F13 |
| EC66 | Events late or out of order | No effect: `recover` reads the provider state | W3 | F15 |
| EC67 | No event at all | The job settles the order | DEC-005 | F14 |
| EC68 | A payment event for a `CONFIRMED` order | Stored; nothing is woken | DEC-005 rule 7 | [Webhook](flows.md#6-webhook-doorbell) |
| EC69 | A payment event arrives before we saved the PaymentIntent ID | The order is found through `metadata[order_id]`. `recover` has no ID to retrieve, so it waits for the request (C9b) | DEC-005 rule 4 | — |
| EC70 | A verified event for an unknown order or PaymentIntent (test data reset, a second system on the account) | Stored, `2xx`, `WARN` log, counted, nothing woken | Choice C11 | [Webhook](flows.md#6-webhook-doorbell) |
| EC71 | A verified event of a type we do not use | Stored, `2xx`, `DEBUG` log, nothing woken. The endpoint subscribes only to the types we use, so this is rare | Choice C11 | [Webhook](flows.md#6-webhook-doorbell) |
| EC72 | Our commit fails | Non-`2xx`; the provider sends it again | W4 | — |

### Time and restarts

| # | Edge case | What happens | Rule | Flow / scenario |
| --- | --- | --- | --- | --- |
| EC73 | The application is down | Due work waits in the database. The first job run after the restart picks it up | O10 | [Crash](flows.md#12-crash-and-restart) |
| EC74 | Time read before a lock wait is old | The clock is read after the lock | O8 | F18 |
| EC75 | Tests must move time | `Clock` is injected; the TTL is configurable | DEC-004 rule 12 | All J scenarios |

### Dev surfaces

| # | Edge case | What happens | Rule | Flow / scenario |
| --- | --- | --- | --- | --- |
| EC76 | "End hold soon" on an order that is not awaiting payment, or has a live attempt | `409` | COM-100 record, section 5 | — |
| EC77 | A dev or fault profile in production | Startup refuses | B3 | — |

### Database outage

| # | Edge case | What happens | Rule | Flow / scenario |
| --- | --- | --- | --- | --- |
| EC78 | Database down during checkout | `503`. Nothing committed. The same-key retry works once the database is back | O12; choice C11b | [Database outage](#database-outage) |
| EC79 | Database down before the Pay attempt is saved | `503`. No provider call | O12, M2 | [Database outage](#database-outage) |
| EC80 | Database down after create, before the PaymentIntent ID is saved | `503`. No confirm. `recover` replays the create, then cancels: `NOT_CHARGED` | O12; DEC-005 rules 9, 11 | [Database outage](#database-outage) |
| EC81 | Database down after a confirm that charged | `503`. `recover` and the webhook settle it later: `CONFIRMED`, one charge | O12, M9 | [Database outage](#database-outage) |
| EC82 | Database down during an order read or a cancel | `503`. No cached answer. Nothing changed | O12 | [Database outage](#database-outage) |
| EC83 | Database down when a webhook arrives | `503` after the signature check. The provider redelivers | W4 | [Database outage](#database-outage) |
| EC84 | Database down during a job run | `ERROR` log and metric; the run ends; the next run retries | O10 | [Database outage](#database-outage) |
| EC85 | Many orders are due after a long outage | The job takes them one after another, for up to 5 minutes in each run | O3; L7 | [Database outage](#database-outage) |
| EC86 | Holds pass `expiresAt` during the outage | Stock stays reserved until the first run after the outage, which expires them | S3 | [Database outage](#database-outage) |
| EC87 | The commit of T2 (or T3) is stored, but its reply is lost: the service replies `503` and never calls the provider | Retries get `202`. After the grace period, `recover` creates the PaymentIntent (T2) or retrieves it (T3), finds it never charged and cancels it: `CANCELLED (PAYMENT_NOT_COMPLETED)`. The shopper checks out again. No money moves | O12; DEC-005 rule 11; choice C8a | [Database outage](#database-outage); F24 (same end state) |
| EC88 | The commit of a checkout is stored, but its reply is lost | `503`. A same-key retry returns the order | O1, O12 | [Database outage](#database-outage) |

## 12. Choices this design makes

The decision records did not settle these points. The product owner confirmed every answer on 2026-12-10, in a grilling session on COM-103. They move into the decision records. Rows with a letter (C1b, C8a, …) came up during that session.

| # | Point | Answer | Why |
| --- | --- | --- | --- |
| C1 | A declined attempt whose PaymentIntent cancel failed (F11): is it settled? | No. The attempt records the decline **and** whether its PaymentIntent is closed (`intentClosed`). A `DECLINED` attempt with an open PaymentIntent counts as live: it blocks stock release, keeps the order due, and makes a customer cancel return `202` | DEC-004 rules 5 and 13 say "stock stays reserved, order stays due", but rule 4 lists `DECLINED` as final. The spike saw a declined PaymentIntent confirmed again and succeed. In I1 only our own bug, a second process with our secret key, or a leaked `client_secret` could do that. One extra fact removes the conflict, and the release rule needs no change |
| C1b | Can the `client_secret` leave the server? | No. It is never sent to the browser and never logged (B5) | It removes the leaked-secret path of C1 at no cost: we confirm on the server |
| C2 | Cancel reason when a cancel was requested and the card is then declined | `CUSTOMER_CANCELLED` | One rule: when `cancel_requested_at` is set, the reason is `CUSTOMER_CANCELLED` for success, decline and never charged. The customer's request came first. The attempt still records `DECLINED` and its code |
| C3 | A `CREATED` attempt after the grace period, and the provider gives no answer | Attempt `UNKNOWN`, order `PAYMENT_UNKNOWN`, backoff. The 6-hour alert threshold is a config property | `UNKNOWN` is the state for "we do not know": the shopper sees "Checking payment", and the gauge and alert watch it. A quiet `CREATED` would hide a stuck payment |
| C4 | Retrieve shows `canceled` or `requires_action` | `canceled`: a cancel that worked (`DECLINED` closed if `last_payment_error`, else `NOT_CHARGED`). `requires_action` (not reachable in I1 core): the never-charged rule | No money moved in either case. A `canceled` PaymentIntent can never charge |
| C5 | Bad payment token | Format check (`ctoken_` or `pm_`) before the attempt: `400`, no attempt. A token that the provider rejects with a `400`: the never-charged path | A rejected confirm moves no money; the I1 core has one attempt per order |
| C6 | Module placement of the webhook | `ordering` owns the endpoint and the doorbell use case. `payment` checks the signature, stores the event, and returns the order ID | Five reasons in [section 4](#why-ordering-owns-the-webhook-endpoint-c6): one dependency direction, rule 7 is order data, the secret stays in `payment`, one commit, a clean I2 cut |
| C7 | The same SKU on two lines in one checkout | `400` that names the SKU | One line = one SKU = one reservation keeps allocate and release simple and allows `UNIQUE (order_id, sku)`. The stored order equals the request, so the fingerprint needs no merge rule. The later cart service merges repeated items, so this check is defence in depth; until then it is the only server-side guard |
| C8 | Pay with a new key on an order that already has an attempt (I1 core) | `409 payment-already-attempted` while the order is `AWAITING_PAYMENT`, no provider call. Once the first payment has moved the order on, the status check answers first: `409 order-not-payable`. Checked under the order lock after status and expiry; a database guard allows one attempt per order (E1 later allows one non-final attempt) | DEC-004 rule 5: one attempt per order until E1. Two layers stop a second PaymentIntent. The status check alone is not enough: after C1 a declined order with an open PaymentIntent is still `AWAITING_PAYMENT` |
| C8a | A replay of the same Pay key | A replay never calls the provider. It answers from the attempt and the order: `CREATED` or `UNKNOWN` → `202` with the current order; `DECLINED` (PaymentIntent open or closed) → `402`, the same as the first reply; `NOT_CHARGED` → the cancelled order; `SUCCEEDED` → `201` if `CONFIRMED`, else the cancelled order with its refund. A Pay request is identified by the order ID and the Pay key only; the token in a repeated request is ignored (amended 2026-12-11, COM-104 Q10: it replaced "the same key with a different body: `422`", which would refuse a reload with a new `ctoken_`) | Each reply is true when sent. A Pay commits its attempt before the provider call, so there is always a state to answer from; a checkout has none while it runs, so only checkout keeps `409 idempotency-key-in-progress`. The `UNKNOWN` phase can last hours, and a `409` there would be false. The attempt row is the lock, so Pay needs no "in progress" record. The full reasoning is in the COM-103 discussion record |
| C9 | The payment request finds the attempt already settled by `recover` | Do not overwrite. Re-read and answer from the current order: `201` for `CONFIRMED`, `402` for a decline or a never-completed payment, `200` with the cancelled order otherwise ([`api.md`, 3.3](api.md#33-post-apiv1ordersorderidpayment-attempts)) | Guarded changes (O9) make the loser a no-op. The shopper gets the true state. One reply rule for every Pay answer (O11) |
| C9b | Does `recover` act on a young attempt when a webhook wakes it? | **Amended 2026-12-12 (L11).** Yes, but only for a success: it retrieves, and applies `succeeded`. Any other answer changes nothing. (First answer, 2026-12-10: no, for every trigger) | The first answer judged that a success-only path gains little. It missed the lost confirm reply, where the shopper waits for Pay to give up and then for the job, and a server crash, where the order waits for the whole grace period. `succeeded` is never ambiguous, and guarded changes make the race with the request harmless. F13 and F20 (c) already expected it |
| C9c | Who may confirm? | Only the Pay request. `recover` never confirms. The token is never stored (M15) | Confirm moves money. Only the Pay request holds the order lock and has checked the expiry, so a charge never happens at a time nobody chose |
| C10 | Cancel on a `CANCELLED` order, or again while a cancel is pending | No change. `CANCELLED`: reply with the current order and its original reason. Pending: `202` again, the first `cancel_requested_at` stays | The shopper's goal is met or in progress. The history stays true. Cancel is naturally idempotent, so it needs no idempotency key. A cancel is one field on the order, so a repeat never creates a second cancellation |
| C10b | What does the shopper see while a cancel waits for the money? | "Cancelling…" | Without it, the shopper sees "Waiting for payment" after they clicked Cancel |
| C11 | Verified webhook events for an unknown order or an unused event type | Store, `2xx`. `WARN` and a counter for an unknown order, `DEBUG` for an unused type. Wake nothing. A bad signature still gets `4xx`; a database failure still gets `5xx` | A non-`2xx` would make the provider retry for about 3 days, and no retry could ever succeed. The stored row keeps the evidence |
| C11b | Reply when the database is unavailable | `503` + `Retry-After`, problem type `service-unavailable` | It tells the UI "temporary: retry with the same key", the safe action for checkout, Pay and cancel. `500` reads as a defect. Catalog's open point in COM-90 is not affected |
| C11c | Where is the outage behaviour written? | [Section 7, Database outage](#database-outage), and EC78 to EC88 | — |
| C12 | Who makes the checkout key, and when | The UI makes the key when the shopper opens "Place order" and keeps it with the cart in `localStorage`. It sends the same key for every click, retry, reload and `503` of that checkout. It makes a new key only after the cart changes or after a final reply (`201`, `409 price-changed`, `409 insufficient-stock`; COM-105 changed `422` to `409`). While a request runs, the button is disabled. **Later:** the cart service owns the key as cart ID + cart version, and this UI rule retires | O1 protects only requests that carry the same key. A final reply ends that checkout. A bare cart ID is not enough later: an edited cart would reuse the key with a new body and get `422` |
| C12b | Who makes the Pay key, and when | The UI makes it once per order and keeps it in `localStorage` under the order ID. In the I1 core it is never replaced. E1 adds: a new key after a final non-success | C8, C8a and the outage answer all need a stable Pay key. The Pay key is order-scoped, never cart-scoped |
| C12c | Where is the later cart-service key written? | This section (C12 "Later"), the COM-91 map "Out of scope", and the COM-103 discussion record. Not in `cart-requirements-baseline.md` | Each place has one job. The baseline preserves the approved product sources as they are |
| C13 | Duplicate check on content (same customer, same lines, same total within some minutes) | None. A new key is a new order. No soft warning | A commerce site wants every order it can get, so a repeat order is never blocked. A reorder after a failed or cancelled order is the shopper's manual retry, and the shopper already sees why the first order ended. The key covers accidents on one device. A warning would also fire on exactly that manual retry, unless it ignored cancelled orders |
| C14 | A cancel request arrives while the Pay request has not yet sent its confirm | T3 locks the order and reads `cancel_requested_at`. If it is set, the request sends no confirm and cancels the PaymentIntent itself: `NOT_CHARGED`, `CANCELLED (CUSTOMER_CANCELLED)`. If that cancel fails, the attempt stays `CREATED`, the reply is `202`, and `recover` settles it after the grace period. A cancel after the confirm was sent still ends in a refund (EC36) | We do not take money we would refund at once. The cost is the order lock in T3 and one more fault variant (F20 (d)). Added after the PR #19 review |

## 13. Known gaps and open points

| Item | Status | Where |
| --- | --- | --- |
| Saved `500` on a create or refund key (F31) | Known gap | DEC-005 open points 2, 3 |
| Lost `refund.failed` webhook after `SUCCEEDED` (F32) | Known gap until the reconciliation job exists | DEC-005 open point 1; closed by bulk reconciliation (next row) |
| Checkout idempotency record shape, fingerprint, retention, "in progress" lock. Pay needs no such lock (C8a) | Decided 2026-12-10 | [`schema.md`](schema.md), Q4 (COM-104) |
| Seed data, local stack, stripe-mock image in Testcontainers, start script | Decided 2026-12-12 | [`lld.md`, 15](lld.md#15-local-stack-and-scripts), L18 |
| Scenario label from the test to `StripeAdapter` | Decided 2026-12-12: the order ID | [`lld.md`, 13.2](lld.md#132-the-scenario-label-is-the-order-id), L13 |
| Notification for a cancelled or refunded order (F30) | Decided 2026-12-12: only `STOCK_UNAVAILABLE` gets one | L12 in [`lld.md`](lld.md#17-choices-made-in-com-106) |
| Order number placement and collision retry | Decided 2026-12-10 | [`schema.md`](schema.md), Q5 (COM-104) |
| Manual remedy for a `FAILED` refund | Map fog | COM-91 |
| Refunds made outside our service | Map fog; found by bulk reconciliation | Charting record, deferred items |
| Bulk payment reconciliation (level 2): a report-only daily job that lists the provider's PaymentIntents and refunds, matches them to our records, and makes a mismatched order due so that `recover` settles it, or alerts when no order exists. It covers what `recover` cannot see, because `recover` reads only due orders | Decided 2026-12-10; built after S7. A small spike at S7 time first: which Stripe list endpoints (or the Events list) to use, and how stripe-mock supports them. The job design, its look-back window and its tests follow the spike | COM-91 map |
| Two orders from two devices (EC3d) | Accepted in I1; closed by the cart service key (C12) | COM-91, out of scope |
| Named owner of each alert | Not named yet | Open. Proposal: the I2 map ([`roadmap.md`, section 7](roadmap.md#7-open-point)) |

## 14. What later documents decide

| Document | Decides |
| --- | --- |
| Schema (COM-104) | Tables, columns, constraints, indexes, the "PaymentIntent closed" field (C1), one attempt per order (C8), `UNIQUE (order_id, sku)` (C7), no token or `client_secret` column (B5, M15), foreign keys across modules |
| API (COM-105) | **Done:** [`api.md`](api.md), [`order-processing-v1.yaml`](../../../contracts/openapi/order-processing-v1.yaml), [`order-processing-dev-v1.yaml`](../../../contracts/openapi/order-processing-dev-v1.yaml). Paths, fields, statuses, problem types, keys and their client lifecycle, replays, pages, `Retry-After` |
| LLD (COM-106) | **Done:** [`lld.md`](lld.md). Packages, ports, transactions, the `recover` loop, the time budget, database limits, threads, configuration keys, fault points, the scenario label, the contract test and the test plan for each slice |
| Roadmap (COM-102) | **Done:** [`roadmap.md`](roadmap.md). Order of the iterations, trigger scenarios, honesty lines, entry and exit criteria; "run two instances" |
