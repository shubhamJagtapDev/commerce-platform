# stripe-mock — Flows

> **Status:** Proposed, 2026-12-21 ([COM-113](https://shubhamjagtap.atlassian.net/browse/COM-113))
> **Builds on:** [ORD-I1-DEC-007](../decisions/ORD-I1-DEC-007-stripe-mock.md), [`schema.md`](schema.md) (tables and key statements), [`api.md`](api.md) (wire replies)
> **Companions:** [`lld.md`](lld.md) (how the code does each step) and [`spec.md`](spec.md) (guarantees, the two hooks, test plans) follow this document.

Each flow is a diagram plus the rows it writes. It shows **what happens, in which order, in which transaction**. It does not repeat the replies of `api.md` or the SQL of `schema.md`; it links to them. Classes and threads are in `lld.md`.

`F` numbers are fault scenarios in [`fault-testing.md`](../fault-testing.md). `C` and `A` numbers are the choices of [`schema.md`](schema.md#9-choices-made-in-com-113) and [`api.md`](api.md#7-choices-made-in-com-113). Flows 1 to 10 are phase 1 (COM-116, COM-121). Flows 11 to 15 are phase 2 (COM-119).

## Contents

0. [The parts of stripe-mock](#0-the-parts-of-stripe-mock)
1. [Confirm, step by step](#1-confirm-step-by-step)
2. [Create](#2-create)
3. [Decline, then confirm again](#3-decline-then-confirm-again)
4. [Cancel](#4-cancel)
5. [Same key again: replay, busy, other body](#5-same-key-again-replay-busy-other-body)
6. [Refund create](#6-refund-create)
7. [Refund timer](#7-refund-timer)
8. [Webhook delivery and retries](#8-webhook-delivery-and-retries)
9. [Stop and restart](#9-stop-and-restart)
10. [Retention cleanup](#10-retention-cleanup)
11. [Phase 2: the `/v1` hook positions](#11-phase-2-the-v1-hook-positions)
12. [Phase 2: the delivery plan](#12-phase-2-the-delivery-plan)
13. [Phase 2: rule match and label](#13-phase-2-rule-match-and-label)
14. [Phase 2: settle a refund](#14-phase-2-settle-a-refund)
15. [Fault guide coverage](#15-fault-guide-coverage)

## 0. The parts of stripe-mock

```mermaid
flowchart LR
    OS["Order service<br/>(stripe-java)"] -->|"/v1 form requests"| V1
    T["Tests, Postman, UI panel"] -->|"/_control JSON (phase 2)"| CTL
    subgraph SM["stripe-mock (one process)"]
        V1["/v1 pipeline<br/>auth → parameters → claim key →<br/>hook → load → process"]
        CTL["Control API (phase 2)"]
        TIM["Refund timer<br/>(background)"]
        SND["Webhook sender<br/>(background)"]
        BOOT["Startup cleanup"]
        RET["Retention cleanup<br/>(background)"]
    end
    DB[("PostgreSQL<br/>database stripe_mock")]
    V1 --> DB
    CTL --> DB
    TIM --> DB
    SND --> DB
    BOOT --> DB
    RET --> DB
    SND -->|"POST /webhooks/stripe<br/>Stripe-Signature"| OS
```

| Part | Reads and writes | Flow |
|---|---|---|
| `/v1` pipeline | objects, `idempotency_record`, `event`; `journal_entry` (phase 2) | 1–6 |
| Refund timer | `refund`, `event` | 7 |
| Webhook sender | `event`, `webhook_delivery` | 8 |
| Startup cleanup | `idempotency_record` (claims with no reply) | 9 |
| Retention cleanup | `idempotency_record` (old rows) | 10 |
| Control API | `fault_rule`, `refund`, `event`, `idempotency_record`; reads the journal | 11–14 |

**Two rules hold in every flow.**
- **One transaction per change.** An object change, its events and the saved reply commit together ([`schema.md`, 6.2](schema.md#62-the-processing-transaction)). No HTTP call runs inside a transaction.
- **Background parts read only the database.** The refund timer and the webhook sender keep no work in memory, so a stop loses nothing (flow 9).

## 1. Confirm, step by step

This is the COM-113 gate: one confirm, walked from the request to the webhook. Order `O-42` pays with `pm_card_visa`. The intent `pi_A` exists (flow 2).

```mermaid
sequenceDiagram
    autonumber
    participant OS as Order service
    participant P as /v1 pipeline
    participant DB as PostgreSQL
    participant S as Webhook sender
    OS->>P: POST /v1/payment_intents/pi_A/confirm<br/>Idempotency-Key: K1<br/>payment_method=pm_card_visa
    P->>P: check API key, path, parameters (api.md 2.3)
    P->>DB: INSERT claim (K1, hash, req_1), autocommit
    P->>P: /v1 hook, before processing (phase 1: nothing)
    rect rgb(235, 245, 255)
    note over P,DB: one transaction
    P->>DB: SELECT pi_A FOR UPDATE
    P->>DB: INSERT charge ch_1 (succeeded, pm_card_visa)
    P->>DB: UPDATE pi_A: succeeded, latest_charge_id = ch_1
    P->>DB: INSERT event evt_1 (payment_intent.succeeded, label O-42, body)
    P->>DB: UPDATE claim K1: 200, reply body
    end
    P->>P: /v1 hook, after processing (phase 1: nothing)
    P-->>OS: 200, Request-Id: req_1, PaymentIntent succeeded
    S->>DB: claim due events (lease), commit
    S->>OS: POST /webhooks/stripe evt_1, Stripe-Signature
    OS-->>S: 200
    S->>DB: INSERT webhook_delivery (evt_1, try 1, 200)<br/>evt_1 delivered
```

The rows after each step:

| After step | `payment_intent pi_A` | `charge` | `idempotency_record K1` | `event evt_1` |
|---|---|---|---|---|
| 3 (claim) | `requires_payment_method` | — | claim: no reply | — |
| 9 (commit) | `succeeded`, `latest_charge_id=ch_1` | `ch_1 succeeded` | `200`, body, `req_1` | `pending`, due now |
| 12 (sender claim) | same | same | same | `pending`, `next_attempt_at` = now + lease |
| 15 (recorded) | same | same | same | `delivered`, `next_attempt_at` null; `webhook_delivery` try 1 = `200` |

- **Why the claim commits alone (step 3).** A second call with `K1` must see the claim at once and get `409`, not wait on a lock (C5; flow 5).
- **Why the lock on `pi_A` (step 5).** A cancel or a second confirm with another key waits, then sees `succeeded` and gets `payment_intent_unexpected_state`.
- **Why the event is in the same transaction (step 8).** If step 9 fails, there is no event. The sender can never send a change that did not happen. The phase 1 test "uncommitted event never sent" proves it.
- **The webhook may arrive before the reply.** Steps 12 to 15 can run before step 11. Real Stripe also has no order between the two. The order service handles both orders.

## 2. Create

```mermaid
sequenceDiagram
    participant OS as Order service
    participant P as /v1 pipeline
    participant DB as PostgreSQL
    OS->>P: POST /v1/payment_intents (Idempotency-Key K0)<br/>amount, currency, automatic_payment_methods[...], metadata[order_id]=O-42
    P->>P: parameters: amount ≥ minimum, currency, A1/A2
    P->>DB: INSERT claim K0, autocommit
    rect rgb(235, 245, 255)
    P->>DB: INSERT payment_intent pi_A (requires_payment_method,<br/>redirects_allowed=false, metadata)
    note right of DB: PostgreSQL sets scenario_label = O-42
    P->>DB: UPDATE claim K0: 200, body
    end
    P-->>OS: 200 PaymentIntent
```

No event: DEC-007 has no `payment_intent.created`. A `400` from the parameter check takes no claim, so a retry with the same key and a good body runs normally (seen in the spike).

## 3. Decline, then confirm again

```mermaid
sequenceDiagram
    participant OS as Order service
    participant P as /v1 pipeline
    participant DB as PostgreSQL
    OS->>P: confirm pi_A, key K1, pm_card_chargeDeclined
    rect rgb(235, 245, 255)
    P->>DB: lock pi_A<br/>INSERT charge ch_1 failed (card_declined, generic_decline)
    P->>DB: UPDATE pi_A: latest_charge_id = ch_1 (status stays requires_payment_method)
    P->>DB: INSERT event payment_intent.payment_failed
    P->>DB: UPDATE claim K1: 402, error body
    end
    P-->>OS: 402 card_declined, error.payment_intent with last_payment_error
    OS->>P: confirm pi_A, key K2, pm_card_visa
    rect rgb(235, 245, 255)
    P->>DB: lock pi_A<br/>INSERT charge ch_2 succeeded<br/>pi_A succeeded, latest ch_2
    P->>DB: INSERT event payment_intent.succeeded<br/>claim K2: 200
    end
    P-->>OS: 200 succeeded, last_payment_error null
```

- The `402` is saved for `K1`, so a retry with `K1` gets the same `402` (seen).
- `last_payment_error` comes from the latest charge ([`schema.md`, section 3](schema.md#3-reply-fields-with-no-column)). After `ch_2`, it is `null` with no extra write.
- `pm_card_authenticationRequired` writes **no** charge and no event. The intent becomes `requires_action`.

## 4. Cancel

| Intent before | Transaction | Reply |
|---|---|---|
| `requires_payment_method` or `requires_action` | lock; `canceled`, `canceled_at`, `cancellation_reason`; event `payment_intent.canceled`; save reply | `200`, `last_payment_error` `null` (A6) |
| `succeeded` or `canceled` | lock; no change; save reply | `400 payment_intent_unexpected_state` with the intent |

The order service cancels after a decline and on expiry. The race "cancel against a confirm that is still running" is decided by the lock on the intent: whichever call locks first wins, and the second sees its result.

## 5. Same key again: replay, busy, other body

```mermaid
sequenceDiagram
    participant C1 as Call 1 (K1)
    participant C2 as Call 2 (K1)
    participant P as /v1 pipeline
    participant DB as PostgreSQL
    C1->>P: confirm, K1
    P->>DB: INSERT claim K1 → inserted
    C2->>P: confirm, K1, same body (while call 1 runs)
    P->>DB: INSERT claim K1 → conflict<br/>read row: no reply yet
    P-->>C2: 409 idempotency_key_in_use, Stripe-Should-Retry: true
    P->>DB: process + save reply (one transaction)
    P-->>C1: 200, Request-Id req_1
    C2->>P: retry, K1, same body
    P->>DB: INSERT claim K1 → conflict<br/>read row: reply saved, same hash
    P-->>C2: saved 200 body, new Request-Id req_2,<br/>Original-Request: req_1, Idempotent-Replayed: true
```

| Row found for the key | Reply | Changes |
|---|---|---|
| none | run the call | claim inserted |
| gone between the insert and the read (its call deleted the claim) | try the claim again | — |
| claim, same hash | `409 idempotency_key_in_use` | none |
| reply, same hash | replay: saved status and body, a new `Request-Id`, `Original-Request` = the first call's ID | none |
| any, other hash | `400 idempotency_error` | none |

- **A replay can be old.** If `pi_A` was canceled after `K1`'s reply was saved, the replay still shows the first reply, not `canceled` (seen in the spike). The order service never trusts a create reply for the final state (its LLD, RV1).
- **A `404` after the claim** (unknown intent) deletes the claim. Nothing is saved, and the retry runs again.

## 6. Refund create

```mermaid
sequenceDiagram
    participant OS as Order service
    participant P as /v1 pipeline
    participant DB as PostgreSQL
    OS->>P: POST /v1/refunds, key R1, payment_intent=pi_A, amount=129900
    P->>DB: INSERT claim R1
    rect rgb(235, 245, 255)
    P->>DB: SELECT succeeded charge of pi_A FOR UPDATE (ch_2)
    P->>DB: sum of pending + succeeded refunds of ch_2<br/>any failed refund?
    P->>DB: INSERT refund re_1 (by ch_2.payment_method), label from pi_A
    P->>DB: INSERT event refund.created<br/>UPDATE claim R1: 200
    end
    P-->>OS: 200 Refund
```

| `ch_2.payment_method` | `re_1` after create | `auto_change_at` |
|---|---|---|
| `pm_card_visa` | `succeeded` | null |
| `pm_card_refundFail` | `succeeded` | now + `refund.fail-delay` |
| `pm_card_pendingRefund` | `pending`, `pending_reason=insufficient_funds` | now + `refund.pending-settle-delay` |

**Two refunds at the same moment.** Charge `ch_2` is 1000. Call A (key `RA`, 600) and call B (key `RB`, 600) arrive together. A locks `ch_2` first and inserts. B waits on the lock. After A commits, B reads the sum 600, and 600 + 600 > 1000, so B gets `400` with no `code` and `param: amount`: "Refund amount … is greater than unrefunded amount on charge …" ([`api.md`, 3.5](api.md#35-post-v1refunds-create), check 7). 400 is still left, so the charge is not "already refunded". The reply is saved for `RB` (C4). Stripe test mode gave the same two replies on 2026-12-22. The phase 1 tests include this race.

The error checks run in the order of [`api.md`, 3.5](api.md#35-post-v1refunds-create). Checks 1 to 4 are not saved (no claim, or the claim is deleted). So a refund that came before the payment can be retried with the same key after it. Checks 5 to 7 run under the lock and are saved for the key.

## 7. Refund timer

```mermaid
sequenceDiagram
    participant T as Refund timer
    participant DB as PostgreSQL
    loop about every second
        T->>DB: BEGIN<br/>SELECT refunds WHERE auto_change_at <= now<br/>FOR UPDATE SKIP LOCKED LIMIT 50
        alt status succeeded (refundFail card)
            T->>DB: failed, failure_reason, new txn_, auto_change_at null
            T->>DB: INSERT events refund.updated, refund.failed
        else status pending (pendingRefund card)
            T->>DB: succeeded, pending_reason null, auto_change_at null
            T->>DB: INSERT event refund.updated
        end
        T->>DB: COMMIT
    end
```

- The timer is not the order service, not a `/v1` call and not the sender. It is a background part of stripe-mock.
- Its events have `request: {id: null, idempotency_key: null}` (A4).
- **Example.** `re_1` (refundFail card) is created at 12:00:00, so `auto_change_at` is 12:00:10. At 12:00:11, the timer makes it `failed`. If stripe-mock stops at 12:00:05 and starts at 12:00:30, the first timer run after the start does the change. The time is in the database.
- A retry of the refund create with key `R1` after 12:00:11 still gets the saved `succeeded` reply (seen). A **new** key gets "A previous attempt to refund charge … failed" (seen).

## 8. Webhook delivery and retries

```mermaid
sequenceDiagram
    participant S as Webhook sender
    participant DB as PostgreSQL
    participant OS as Order service
    S->>DB: claim evt_1: next_attempt_at = now + lease<br/>COMMIT
    S->>OS: try 1 (t=…, v1=…)
    OS-->>S: 500
    S->>DB: webhook_delivery try 1 = 500<br/>next_attempt_at = now + 1 s
    S->>DB: claim (1 s later)
    S->>OS: try 2 (new t, new v1, same body)
    OS--xS: timeout
    S->>DB: try 2 = timeout<br/>next_attempt_at = now + 5 s
    S->>OS: try 3 (5 s later)
    OS-->>S: 200
    S->>DB: try 3 = 200<br/>evt_1 delivered
```

| Result of try *n* | `delivery_status` | `next_attempt_at` |
|---|---|---|
| `2xx` | `delivered` | null |
| other status, timeout, connection error; failed sends so far ≤ 3 | `pending` | now + `retry-backoff[earlier failures]`, counted from 0 (1 s, 5 s, 25 s) |
| the same, 4th failed send | `failed` | null |

The limit counts failed sends before the first `2xx`, not `try_number`. In phase 1 the two are equal. In phase 2, `try_number` also counts duplicate copies, which are one send each and are never retried, so a failed copy cannot turn a delivered event into `failed`.

- Each try signs the same stored body with a new `t` ([`api.md`, 5.2](api.md#52-delivery-request)).
- The sender claims and sends **one event at a time**: claim, send, record (review D2). Two events from one transaction can arrive in either order.
- **An event that never committed** is never seen by the claim query, because PostgreSQL shows only committed rows. The phase 1 test inserts an event in an open transaction, waits past several sender runs, and checks that the receiver got nothing.

## 9. Stop and restart

| stripe-mock stops … | What the database holds | What happens after the start |
|---|---|---|
| after a claim, before the processing commit | a claim with no reply; no change, no event | Startup cleanup deletes the claim ([`schema.md`, 6.7](schema.md#67-startup-remove-claims-left-by-a-stop)). A retry with the key runs normally. |
| after the processing commit, before the reply | the change, the event and the saved reply | A retry gets the replay. The event is sent. |
| during a webhook send | the event with a lease; no delivery row for that try | The lease ends; the sender sends again with the same try number. The order service may get the event twice; it stores each event ID once. |
| before a refund's `auto_change_at` | the refund with its time | The timer changes it at its first run. |

**The phase 1 restart test.** Create an event, stop the Spring context before the sender runs, start a new context on the same PostgreSQL container, and check that the receiver gets the event with a good signature.

**One process per database.** The startup cleanup is safe only because no other stripe-mock process can hold a live claim on the same database (C5). Local runs, tests and the test image each have their own database.

## 10. Retention cleanup

A background part deletes `idempotency_record` rows older than `stripe-mock.idempotency.retention` (24 h), 500 at a time, until a batch is not full ([`schema.md`, section 7](schema.md#7-retention-and-cleanup)). A claim with no reply is never old enough to matter: a call takes seconds.

## 11. Phase 2: the `/v1` hook positions

The `/v1` pipeline calls one hook at fixed points. Phase 1 does nothing there. Phase 2 looks up a rule (flow 13) and applies its action. The interface is `CallHook` in [`lld.md`, 7.1](lld.md#71-callhook-around-each-v1-call).

```mermaid
flowchart LR
    A["parameters OK"] --> L["read the label, no lock<br/>(unknown ID: no label, no rule)"]
    L --> B["claim key"]
    B -->|"claimed"| H1{"hook:<br/>before processing"}
    B -->|"replay, 409, other body"| H2
    H1 -->|"error 500"| E5["save 500 api_error<br/>for the key"] --> H2
    H1 -->|"error 429 / 400 / 403"| E4["delete claim"] --> H2
    H1 -->|"delay before_processing"| W1["wait millis<br/>(claim held, no transaction)"] --> P
    H1 -->|"no rule"| P["load + process + save<br/>(one transaction)"]
    P --> H2{"hook:<br/>before the reply"}
    H2 -->|"delay after_processing"| W2["wait millis"] --> R["reply"]
    H2 -->|"no rule"| R
```

| Action | Example | What the client sees | Fault scenarios |
|---|---|---|---|
| `delay before_processing` | confirm waits 90 s | its timeout; a retry with the same key gets `409` during the wait, then the replay | F09, F33 (b) |
| `delay after_processing` | confirm is charged, then waits 90 s | its timeout, but the charge exists; a retry gets the replay (lost reply) | F05 (create), F06, F12, F13, F14 (confirm), F21 (b), (c) (refund create) |
| `error 500` | confirm is not processed | `500 api_error`; a retry with the same key gets the same saved `500` | F07, F20 (b) (confirm), F12 (retrieve), F31 (create, refund create) |
| `error 429` | cancel is not processed | `429 rate_limit_error`, not saved; a retry runs normally | F08 (confirm), F11 (cancel), F21 (a) (refund create) |
| `error 400` / `403` | refund create refused | the given error, not saved | F34 (a), (b), (c) |

- **The label comes first.** For confirm, retrieve, cancel and refund calls, the label is on a stored object. A short read with no lock gets it before the claim, because a replay and a `409` need it for the journal too. An unknown ID has no label, so no rule matches; step 6 then gives the `resource_missing` reply.
- **The journal** gets one `journal_entry` for each `/v1` call that has a label and passed the parameter checks, with the rule that fired, if any. The hook position before the reply writes it. `at` is the time the call arrived. For a processed call, the row commits right after the processing transaction, **before** any `after_processing` wait, so a test sees the call while the reply is held (F06). Other calls write the row when the reply is known.
- **The rule is used once per call.** A replay of a saved reply does not run the hook position before processing, so it uses no rule. It does reach the position before the reply, and is recorded with `replayed = true` (F05 counts it).

## 12. Phase 2: the delivery plan

The sender asks the delivery hook (`shouldSend`) at each claim, and tells it each result (`afterSend`). The interface is `DeliveryHook` in [`lld.md`, 7.2](lld.md#72-deliveryhook-around-each-webhook-send). Phase 1 always answers "send". Phase 2 looks up a rule for `webhook.<event type>` once for each event, at its first claim (flow 13), and keeps the plan in its own table. The sender only knows "send" or "skip".

| Rule | Plan | Row in `event_delivery_plan` | Change of `event` |
|---|---|---|---|
| none | send now | `rule_id` empty | none |
| `drop` | do not send | rule, `drop` | `delivery_status = dropped`; the journal shows a `drop` entry |
| `delay`, `millis` | first send at now + `millis` | rule, `delay` | `next_attempt_at` = now + `millis`. The next claim finds the plan, so it does not ask again |
| `duplicate`, `count` | send, then `count` copies | rule, `duplicate`, `extra_sends = count` | after the first `2xx`, due again until all copies are sent |

An event with no label gets no plan and is sent normally.

**Retry or copy?** The first `2xx` is the dividing line. Before it, a failed send is retried. After it, each send is a copy and is never retried. If copy 1 fails, copy 2 is still sent, and the event stays `delivered`.

**Example (F13).** Rule `webhook.payment_intent.succeeded → duplicate count 2`. The receiver gets `evt_1` three times: tries 1, 2 and 3, all `200`. The order service must store it once.

The table is in [`schema.md`, 2.3](schema.md#23-com-119-fault-rules-and-journal), and the count of the copies in [`schema.md`, 6.8](schema.md#68-copies-sent-com-119).

## 13. Phase 2: rule match and label

```mermaid
flowchart TD
    A["call or event"] --> L{"label"}
    L -->|"create"| L1["metadata[scenario], else metadata[order_id]"]
    L -->|"confirm, retrieve, cancel"| L2["payment_intent.scenario_label"]
    L -->|"refund create"| L3["refund metadata[scenario], else the intent's label"]
    L -->|"refund retrieve, list"| L4["the refund's or the intent's label"]
    L -->|"event"| L5["event.scenario_label"]
    L1 & L2 & L3 & L4 & L5 --> N{"label is null?"}
    N -->|yes| X["no rule can match; no journal entry"]
    N -->|no| M["oldest rule with this label and operation,<br/>remaining > 0: use it once (schema 6.6)"]
```

- Each label belongs to one test run (DEC-007 decision 20), so rules of two runs never meet.
- `remaining` drops in the same transaction that finds and locks the rule, so two concurrent calls cannot both use the last one.

## 14. Phase 2: settle a refund

`POST /_control/refunds/re_1/settle {"status": "failed"}` on a `pending` refund:

| Step | Change |
|---|---|
| 1 | lock `re_1` (`FOR UPDATE`); not found → `404 refund-not-found`; not `pending` → `409 refund-not-pending` |
| 2 | `failed`, `failure_reason=declined`, new `txn_…`, `pending_reason` and `auto_change_at` cleared |
| 3 | events `refund.updated`, `refund.failed`, `request` with null values |
| 4 | commit; `204` |

The refund timer uses `SKIP LOCKED`, so it never waits for a settle call, and it can never change `re_1` after it: `auto_change_at` is null.

## 15. Fault guide coverage

Every stripe-mock rule in [`fault-testing.md`](../fault-testing.md) maps to a flow:

| Rule in the fault guide | Scenarios | Flow |
|---|---|---|
| `payment_intent.create → delay after_processing` | F05, F20 (d) | 11 |
| `payment_intent.confirm → delay after_processing` | F06; F12, F13, F14; F20 (a), (c); F27 and F28 (they use F06's setup) | 11 |
| `payment_intent.confirm → delay before_processing` | F09, F33 (b) | 11 |
| `payment_intent.confirm → error 500` | F07, F20 (b) | 11 |
| `payment_intent.confirm → error 429` | F08 | 11 |
| `payment_intent.retrieve → error 500` | F12 | 11 |
| `payment_intent.cancel → error 429` | F11 | 11 |
| `payment_intent.create → error 500`, `refund.create → error 500` | F31 | 11 |
| `payment_intent.create → error 400 parameter_invalid_integer`, `refund.create → error 400 charge_already_refunded`, `refund.create → error 403` (no code) | F34 (a), (b), (c) | 11 |
| `refund.create → error 429`, `refund.create → delay after_processing` | F21 | 11 |
| `webhook.payment_intent.succeeded → drop` | F06 and the other drop-rule scenarios (fault guide 8.1, rule 2) | 12 |
| `webhook.payment_intent.succeeded → duplicate count 2` | F13 | 12 |
| `webhook.payment_intent.succeeded → delay 5 s` | F17 | 12 |
| `webhook.payment_intent.payment_failed → delay 5 s` | F15 | 12 |
| `webhook.refund.failed → drop`, `webhook.refund.updated → drop` | F21 (c), F32 | 12 |
| `POST /_control/refunds/{id}/settle` | F23 | 14 |
| "Wait until stripe-mock shows the refund `failed`" | F21 (c) | 7 |

The table was built from the fault guide on 2026-12-21, with a script that lists every `operation → action` rule and its scenario heading.
