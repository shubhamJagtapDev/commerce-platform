# Order processing: fault-scenario catalog and testing guide

> **Status:** Accepted by the product owner, 2026-12-07 (COM-101)
> **Amended:** 2026-12-11 (COM-105, PR #21 review): F03 and F16 name the statuses decided in [`api.md`](api.md).
> **Amended:** 2026-12-12 (COM-106, [`lld.md`](lld.md)): fault points use Spring AOP (section 5, L14); the scenario label is the order ID (section 6, L13); test values (section 3); F06 has a variant (b); F12, F17, F18 (c), F30 and F31 match the final recovery rules (L7, L10, L11, L12); F28 (a) is corrected; section 13 uses `./dev-order-service` (L18).
> **Inputs:** [ORD-I1-DEC-001](decisions/ORD-I1-DEC-001-scope-and-iteration-ladder.md) rule 5, [ORD-I1-DEC-004](decisions/ORD-I1-DEC-004-checkout-reservation-and-states.md), [ORD-I1-DEC-005](decisions/ORD-I1-DEC-005-recovery-job-and-webhook.md), [ORD-I1-DEC-006](decisions/ORD-I1-DEC-006-testing-observability-ids-errors.md), [ORD-I1-DEC-007](decisions/ORD-I1-DEC-007-stripe-mock.md)
> **Discussion:** [COM-101 discussion record](discussion-records/2026-12-07-com-101-fault-testing.md)

This guide lists every **fault scenario** that I1 must prove. For each scenario it gives what it tests and why, the setup, the steps, the expected result, and the test layers that run it. It also defines the **scorecard** that compares the iterations I1 to I6.

## Contents

1. [How to use this guide](#1-how-to-use-this-guide)
2. [Terms](#2-terms)
3. [Global invariants](#3-global-invariants)
4. [Test layers](#4-test-layers)
5. [How a crash is tested: fault points](#5-how-a-crash-is-tested-fault-points)
6. [How a run's scenario label reaches stripe-mock](#6-how-a-runs-scenario-label-reaches-stripe-mock)
7. [Catalog summary](#7-catalog-summary)
8. [Scenarios in detail](#8-scenarios-in-detail)
9. [Build order](#9-build-order)
10. [Catalog check: every row has a test](#10-catalog-check-every-row-has-a-test)
11. [Scorecard](#11-scorecard)
12. [Adding scenarios in a later iteration](#12-adding-scenarios-in-a-later-iteration)
13. [How to run the tests](#13-how-to-run-the-tests)

## 1. How to use this guide

Build the happy path (F00) first and make it pass. Then take **one** scenario at a time:

1. Write its test from section 8. Run it. It must fail, or it must show that the code does not handle the fault yet.
2. Write the code that handles the fault.
3. Run the test again. It passes. Run all earlier scenarios again. They still pass.
4. Go to the next scenario in the [build order](#9-build-order).

The [catalog check](#10-catalog-check-every-row-has-a-test) tells you which scenarios have no test yet. You do not have to guess what is done.

If you find a new failure during the build, add a row with the next free ID. Do not change the meaning of an existing row.

## 2. Terms

These are testing terms. They are not Ordering domain language, so they are not in the Ordering glossary. stripe-mock terms (fault rule, fault action, scenario label, journal) are defined in [ORD-I1-DEC-007](decisions/ORD-I1-DEC-007-stripe-mock.md#terms-in-this-record).

| Term | Meaning |
| --- | --- |
| **Fault scenario** | One named test case in this catalog, for example `F06-lost-confirm-reply`. |
| **Scenario ID** | `Fnn-kebab-slug`. Stable: it never changes and is never used again. A retired row stays, with the status `retired`. |
| **Core scenario** | A scenario that protects money or stock. A failure here can take money wrongly, or sell stock twice. |
| **Extended scenario** | Every other scenario. Core and extended scenarios are **both** in the merge gate. |
| **Fault point** | A named place in our own code where a test can make our server stop, one time. See [section 5](#5-how-a-crash-is-tested-fault-points). |
| **Known gap** | A scenario whose expected result is a behaviour we know is wrong or incomplete today. The test proves today's behaviour and links the open point. When a later decision fixes it, the scorecard shows "better". |
| **Scorecard** | The table that records, per iteration, the result of each scenario and whether it became better, the same or worse. |

**Stripe words used in the descriptions.**

| Word | Meaning |
| --- | --- |
| **PaymentIntent** | Stripe's record of one payment. We create it first (no money moves), then **confirm** it with the card (money moves). |
| **Create** | Our call that makes a PaymentIntent. It never charges. |
| **Confirm** | Our call that sends the card and charges it. |
| **Retrieve** | Our call that asks Stripe for the current state of a PaymentIntent or a refund. |
| **Idempotency key** | A key we send with a call. If we send the same call again with the same key, Stripe returns the first reply and does not act twice. |
| **Webhook** | A message that Stripe sends to us about a change, such as "payment succeeded". For us it is only a doorbell: it makes us retrieve sooner. |

## 3. Global invariants

Every scenario checks these facts at its end, in addition to its own expected result. A shared assertion helper checks them.

1. **No oversell.** For every SKU: `reserved >= 0` and `on_hand >= reserved`.
2. **At most one charge per order.** The stripe-mock journal shows at most one successful confirm for the order's PaymentIntents.
3. **Refunds are not more than the captured amount.**
4. **A settled order has `next_check_at = null`.** Settled means `CONFIRMED` or `CANCELLED`, and no `PENDING` refund.
5. **Stock is never released while a payment attempt is not final.**
6. **A `CONFIRMED` order has exactly one "order confirmed" notification.**
7. **The fault really happened.** If the scenario sets a fault rule, the journal shows that the rule was applied. If it arms a fault point, the point was reached. Without this check, a fault test can pass as a happy path.

### Expected result format

Each scenario states its expected result as these five facts. Metrics and alerts are added where they apply.

| # | Fact |
| --- | --- |
| 1 | Order state and reason |
| 2 | Payment attempt state |
| 3 | Stock counters (`on_hand`, `reserved`) and the reservation status |
| 4 | Refund records |
| 5 | Provider journal: number of creates, confirms, cancels and charges, and the fault rule applied |

Fault tests use fixed test values ([`lld.md`, 13.3](lld.md#133-test-values)): provider timeouts of 500 ms, and **one try** for each call in Pay, so the journal shows exactly one create and one confirm. F06 (b) and F08 set two tries on purpose. `StripeAdapter` makes the second try, not the SDK ([`lld.md`, 8.1](lld.md#who-repeats-a-call-and-why-also-after-a-429)). The grace period, the lease and the hold are as in production, because the test moves the clock.

## 4. Test layers

| Layer | Runs | Does not run |
| --- | --- | --- |
| **JUnit + Testcontainers** (PostgreSQL and the stripe-mock image) | **Every** scenario. This is the merge gate. It uses an injected `Clock`, latches and fault points. `@Scheduled` is off; tests run the job explicitly ([section 8.1](#81-trigger-control-webhooks-and-the-job)). | — |
| **Postman** fault flows (S10) | Scenarios that a fault rule, a webhook request or a `/dev` action can cause over real HTTP: provider faults, webhook faults, expiry and cancel. | Races, crashes, scenarios that need hours on the clock, scenarios that need a direct database edit, internal pool settings, known gaps. |
| **Prototype UI** demo (S11) | A demo set: F05, F06, F07, F10, F12, F20 and F25. F25 uses a real stop (`Runtime.halt`) and a restart. F12 shows the stock staying reserved after the 10 minutes; it does not wait 6 hours for the alert. | Everything else. |

Postman and the UI cannot force an exact order of events between two threads. Only JUnit can, with latches. This is why JUnit is the gate.

The **Layers** column in [section 7](#7-catalog-summary) uses `J` (JUnit), `P` (Postman) and `U` (UI).

## 5. How a crash is tested: fault points

### The problem

stripe-mock can fake Stripe's failures. It cannot make **our** server stop. Some scenarios need our server to stop at one exact moment, for example F25:

```text
1. Our server asks Stripe to confirm (charge) the payment.
2. Stripe charges the card and replies "succeeded".
3. >>> Our server stops HERE, before it saves the reply. <<<
4. (never runs) Save "attempt SUCCEEDED, order CONFIRMED".
```

After the stop, the money is taken, but our database still says the payment attempt is `CREATED`. The design says that the recovery job finds this order, asks Stripe, and confirms the order. The test must prove that.

### What a fault point is

A fault point is a named moment in our code where a test can say "stop here, one time". The moment is always just before or just after a call from one Spring bean to another. So the business code has **no** test line. One Spring AOP aspect adds the stop from outside (L14):

```java
// Business code: no test line
ConfirmResult result = gateway.confirm(command, token);    // Stripe charged
settlement.succeeded(order, attempt);

// faultinjection package, profile fault-injection only
@AfterReturning("execution(* com.commerce.orderprocessing.payment.PaymentGateway.confirm(..))")
void confirmReply() { crashIfArmed(AFTER_CONFIRM_REPLY_BEFORE_SAVE); }
```

- In normal runs and in production, the aspect does not exist.
- Under the `fault-injection` profile, a test can **arm** a point for one use. When the code reaches an armed point, the aspect stops the work.
- The aspect names a method as text. If the method gets a new name, the point is never reached. Global invariant 7 catches that: the test fails when an armed point was not reached.

### A test, short

```java
@FaultScenario("F25-crash-after-confirm-reply")
@Test
void serverStopsAfterStripeChargedBeforeWeSaved() {
    faultPoints.arm("after-confirm-reply-before-save");
    Order order = checkout("SKU-1", 1);

    assertThrows(InjectedCrash.class, () -> payments.pay(order.id(), "pm_card_visa"));
    // Now: Stripe says "charged", our database says CREATED. The "server is dead".

    clock.advance(gracePeriod);
    recoveryJob.runOnce();                 // acts as the restarted server

    assertOrder(order.id()).isConfirmed();
    assertJournal(order).hasExactlyOneCharge();
}
```

### Why `InjectedCrash` extends `Error`, not `Exception`

Our code can contain `catch (Exception e) { markUnknown(); }`. A real crash never runs that `catch`. If the fake crash were an `Exception`, the `catch` would run and save `UNKNOWN`. The test would then prove an easier case, not the crash. Normal handlers do not catch an `Error`, so it passes through like a real stop. The open database transaction rolls back. A real crash does the same, because PostgreSQL aborts the transaction of a lost connection.

After the throw, the test must not use any in-memory state of the "dead" request. It acts only as a new server would: it runs the job, or it sends a new request.

### In a demo

In the prototype UI, an armed point calls `Runtime.halt`. The process really stops, like `kill -9`. You start it again and watch the recovery job fix the order. Arming uses a `/dev` endpoint under the `dev-ui` and `fault-injection` profiles (see [`security-seams.md`](security-seams.md)).

### Why a crash loses nothing

The recovery job runs inside the monolith. If the monolith stops, the job stops too. Nothing is lost, because the work that the job must do is kept in the **database** as `next_check_at`, not in memory. The worked example and the comparison with a separate worker process are in [ORD-I1-DEC-005, "Why the job runs inside the monolith"](decisions/ORD-I1-DEC-005-recovery-job-and-webhook.md#why-the-job-runs-inside-the-monolith).

### Fault point names

The names are fixed here. The aspect and the method behind each name are in [`lld.md`, 13.1](lld.md#131-fault-points).

| Fault point | Where | Used by |
| --- | --- | --- |
| `after-attempt-created-commit` | The payment attempt `CREATED` is committed. The create call has not been sent. | F24 |
| `after-confirm-reply-before-save` | The confirm reply has arrived. Nothing about it is saved. | F25, F17 |
| `confirm-transaction-before-commit` | Inside the confirm transaction: attempt, order, stock allocation and notification are written, but not committed. | F26 |
| `recover-after-claim` | The job has claimed the order (lease written). `recover` has not started. | F27 |

## 6. How a run's scenario label reaches stripe-mock

> **Status:** Decided 2026-12-12 (COM-106, L13). The label is the **order ID**.

Take F06. We want stripe-mock to lose the confirm reply **only for this test's payment**, so that parallel tests are not affected:

```text
1. The test checks out on our order service.          → order 0193…a1
2. The test tells stripe-mock: "for label 0193…a1, lose the confirm reply one time".
3. The test pays. StripeAdapter creates the PaymentIntent with metadata[order_id] = 0193…a1.
   It does this in production too.
4. stripe-mock finds the rule for that label and loses the confirm reply.
```

- Checkout never calls the provider. So the test always has time for step 2.
- The order service has no header, column or code for the label. A create replay sends the same body, so the label also works after a crash (F24).
- "Fault rule for this run's label" in section 8 means: a rule with this test's order ID, set between checkout and Pay.
- stripe-mock's own tests have no order. They send `metadata[scenario]` ([ORD-I1-DEC-007](decisions/ORD-I1-DEC-007-stripe-mock.md), decision 19).

## 7. Catalog summary

Status values: `planned` (no test yet), `active` (test exists), `known gap`, `retired`. Type: `core` or `extended`. Layers: `J` JUnit, `P` Postman, `U` UI demo.

| ID | What it tests, in plain words | Type | Layers | Slice | Status |
| --- | --- | --- | --- | --- | --- |
| F00-happy-path | A shopper checks out and pays with a good card. The order is confirmed. This is the control row and the timing baseline. | core | J P U | S4, S8 | planned |
| F01-oversell-race | 200 shoppers try to buy the last 10 units at the same moment. Exactly 10 succeed. | core | J | S2 | planned |
| F02-concurrent-duplicate-checkout | The browser sends the same checkout (same idempotency key) 20 times at once. One order exists. | core | J | S2 | planned |
| F03-checkout-key-reused-different-body | The same checkout key arrives with different lines. We refuse it. | extended | J P | S2 | planned |
| F04-abandoned-checkout-expires | A shopper reserves stock and never pays. After 10 minutes the stock returns to sale. | extended | J P | S5 | planned |
| F05-lost-create-reply | Stripe creates the PaymentIntent, but its reply never reaches us, so we do not know its ID. We ask again with the same key and get the same PaymentIntent. No money moves. | core | J P U | S5 | planned |
| F06-lost-confirm-reply | Stripe charges the card, but the reply never reaches us. We ask Stripe and confirm the order. Exactly one charge. | core | J P U | S5 | planned |
| F07-confirm-500-never-charged | Stripe answers the charge with an internal error and did not charge. We find "not charged", cancel the PaymentIntent and release the stock. | core | J P U | S5 | planned |
| F08-confirm-429 | Stripe answers "too many requests". We try once more with the same key, or we find "not charged" later. | extended | J P | S5 | planned |
| F09-slow-provider | Stripe is slow. Our call times out, but Stripe still acts later. Whatever Stripe did wins. | extended | J P | S5 | planned |
| F10-decline | The card is declined. We cancel the PaymentIntent, cancel the order and release the stock. | extended | J P U | S4 | planned |
| F11-decline-cancel-call-fails | The card is declined, but our call to cancel the PaymentIntent fails. The stock stays reserved until the cancel works. | extended | J P | S5 | planned |
| F12-provider-down-for-hours | Stripe cannot be reached for hours while a payment is unknown. The stock stays reserved after the 10 minutes. An alert fires at 6 hours. | core | J U | S5 | planned |
| F13-duplicate-webhook | Stripe sends the same event more than once. We act once. | core | J P | S6 | planned |
| F14-missing-webhook | Stripe's event never arrives. The recovery job still settles the order. | extended | J P | S6 | planned |
| F15-late-webhook | An old event arrives after a newer one. The order does not move backwards. | extended | J P | S6 | planned |
| F16-bad-webhook-signature | Someone posts a fake event with a wrong signature. We refuse it and change nothing. | extended | J P | S6 | planned |
| F17-late-success-on-cancelled-order | A payment success appears for an order that is already cancelled. We refund it. | core | J | S7 | planned |
| F18-payment-vs-sweep-race | The payment request and the expiry sweep reach the same order at the same moment, in both orders. Stock is never released under a live payment. | core | J | S5 | planned |
| F19-payment-after-expiry | The shopper clicks Pay after the 10 minutes. We refuse and never call Stripe. | extended | J P | S4 | planned |
| F20-cancel-during-live-payment | The shopper cancels while the payment is in flight. If the cancel arrives first and the payment succeeds, we refund it. If the success arrives first, the order is confirmed and the cancel is refused. If the cancel arrives before the confirm is sent, no charge happens (C14). | extended | J P U | S7 | planned |
| F21-refund-transport-fault | The refund call times out or gets "too many requests". The refund stays pending and is retried with the same key. | extended | J P | S7 | planned |
| F22-refund-succeeded-then-failed | Stripe reports a refund as succeeded, and minutes later as failed. We mark it failed and alert a person. | core | J P | S7 | planned |
| F23-pending-refund-settles | A refund stays pending at Stripe for a while, then succeeds. The order stays due until then. | extended | J P | S7 | planned |
| F24-crash-before-create | Our server saved the payment attempt in our database, then stopped before it asked Stripe to create the PaymentIntent. After restart, no money moves and the order ends. | core | J | S5 | planned |
| F25-crash-after-confirm-reply | Stripe charged the card, and our server stopped before it saved the reply. After restart, we confirm the order with exactly one charge. | core | J U | S5 | planned |
| F26-crash-in-confirm-transaction | Our server stops inside the transaction that confirms the order and writes its notification. Both are written, or neither. This is the baseline for the I3 email trigger. | core | J | S8 | planned |
| F27-worker-dies-holding-lease | A job worker claims an order and stops. The order is handled when the lease runs out. | extended | J | S5 | planned |
| F28-job-and-webhook-recover-together | The job and the webhook path try to settle the same order at the same moment. One effect only. | extended | J | S6 | planned |
| F29-resolver-queue-full | The webhook's fast path is full. The event is not lost: the job settles the order. | extended | J | S6 | planned |
| F30-paid-but-no-stock | A payment succeeds, but the order's stock is gone because of a bug or a manual edit. We cancel, refund and notify. | core | J | S7 | planned |
| F31-saved-500-on-create | Stripe saves an internal error for our create key, so every retry gets the same error. The attempt never resolves. | core | J | S5, S7 | known gap |
| F32-lost-refund-failed-webhook | A refund fails at Stripe after it succeeded, and that event is lost. Nobody notices. | core | J | S7 | known gap |
| F34-create-refused | Stripe refuses our create call with a `400` or `402`, so no PaymentIntent or refund exists. The attempt or refund still reaches a final state, and the stock is released. | core | J | S5, S7 | planned |
| F33-concurrent-duplicate-pay | The shopper clicks Pay twice on one order: with two keys at the same moment, or with the same key while the first payment is still at Stripe. One attempt, one charge, and a replay never calls Stripe. | core | J | S4 | planned |

## 8. Scenarios in detail

Each setup lists stripe-mock fault rules as `operation → action, times`. All rules use **this run's scenario label** ([section 6](#6-how-a-runs-scenario-label-reaches-stripe-mock)). "Run the job" means: advance the injected clock past `next_check_at`, then run the job once.

### 8.1 Trigger control: webhooks and the job

> Added 2026-12-08 after the [PR #18 review](https://github.com/shubhamJagtapDev/commerce-platform/pull/18#discussion_r4823277625). Full reasoning, diagrams and examples: [COM-101 discussion record, section 9](discussion-records/2026-12-07-com-101-fault-testing.md#9-pr-18-review-the-webhook-race).

**The problem.** Two triggers can start `recover` for an order: the **job** and the **webhook** (DEC-005). stripe-mock sends a success webhook right after it commits the charge, even when a fault rule holds back the reply (DEC-007 decision 16). In real Stripe, too, the webhook and the reply are separate channels with no order between them. If a test does not control both triggers, the webhook can settle the order at a random moment. Then the test passes or fails by timing: it is **flaky**.

```text
 stripe-mock: charge ✔ → commit ─┬─► reply      (held back by the fault rule)
                                 └─► webhook    (sent at once, NOT held back)
                                        │
                                        ▼
                       our doorbell → recover → order CONFIRMED
                       … before the test is ready
```

**The rules.**

| # | Rule | Why it does not reduce correctness |
| --- | --- | --- |
| 1 | In JUnit, the test profile turns off `@Scheduled`. The job runs only through an explicit step, `recoveryJob.runOnce()`. | The job's code is the same. Only the moment it runs is chosen by the test. |
| 2 | A scenario that is **not** about webhooks, and whose provider call succeeds, adds `webhook.payment_intent.succeeded → drop` to its setup. | The webhook only rings the doorbell. The same `recover` code runs from the job (DEC-005, one code path). Dropping the webhook only chooses the trigger, not the logic. |
| 3 | Webhook paths are tested **on purpose** in their own scenarios: F13, F14, F15, F22, F28, F29, and F20 (c). | No path loses coverage. |
| 4 | When both orders of two events are real (for example, "cancel first" and "webhook first"), test **each order** as its own variant, forced by the test. | The race is a real behaviour, not only a test problem. Each outcome is fixed and expected. |
| 5 | The journal check (invariant 7) also covers drop rules: the test checks that the drop **was applied**. | If the scenario label stops matching, the webhook gets through and the test fails clearly instead of passing by luck. |

Scenarios with the drop rule: F06, F12, F17, F20 (a), F25, F26, F27, F30, and every scenario that starts from F20 (a) (F21, F22, F23, F31 (b), F32). Their setups name it.

### Stock and checkout

#### F00-happy-path

- **Why:** The control row. It proves that the test setup works, and it records the timing baseline for the scorecard (reserve, provider call and confirm stage timers).
- **Setup:** No fault rules. Stock `SKU-1`: `on_hand 5`, `reserved 0`.
- **Steps:** Check out 1 × `SKU-1` with the shown total. Pay with `pm_card_visa`.
- **Expected:**
  1. Order `CONFIRMED`.
  2. Attempt `SUCCEEDED`.
  3. `on_hand 4`, `reserved 0`; reservation `ALLOCATED`.
  4. No refund.
  5. Journal: 1 create, 1 confirm, 1 charge.
  - One "order confirmed" notification (from S8).

#### F01-oversell-race

- **Why:** Checking stock and then taking it is a race. DEC-004 rule 8 uses one conditional update. This proves it under load.
- **Setup:** `SKU-1`: `on_hand 10`. 200 dev customers.
- **Steps:** Start 200 checkouts of 1 × `SKU-1` at once, released by one latch.
- **Expected:**
  - Exactly 10 orders `AWAITING_PAYMENT`.
  - 190 replies are `insufficient-stock`, and those checkouts create no order (DEC-004 rule 2).
  - `on_hand 10`, `reserved 10`.
  - Record the reserve stage p95 and p99 on the scorecard.

#### F02-concurrent-duplicate-checkout

- **Why:** A browser or a proxy can resend a request. One checkout must create one order.
- **Setup:** `SKU-1`: `on_hand 5`.
- **Steps:** Send the same checkout with the same idempotency key 20 times at once.
- **Expected:**
  - One order and one reservation. `reserved 1`.
  - Every other reply is either the same result (replay) or `idempotency-key-in-progress`.
  - The record and the "in progress" wait: [`schema.md`, 7.1](schema.md#71-t1-checkout-claim-the-key-then-reserve-under-a-savepoint-q4).

#### F03-checkout-key-reused-different-body

- **Why:** A client bug that reuses a key for a different cart must not get the old order.
- **Setup:** None.
- **Steps:** Check out 1 × `SKU-1` with key K. Check out 2 × `SKU-2` with the same key K.
- **Expected:** The second reply is `422 idempotency-key-reused-with-different-request` ([`api.md`, 2.3](api.md#23-idempotency-keys)). No second order. Stock unchanged by the second call.

#### F04-abandoned-checkout-expires

- **Why:** A shopper who closes the tab sends no request. Only the job can release the stock (DEC-005).
- **Setup:** `SKU-1`: `on_hand 5`.
- **Steps:** Check out 2 × `SKU-1`. Do not pay. Advance the clock past `expiresAt`. Run the job.
- **Expected:**
  1. Order `CANCELLED (RESERVATION_EXPIRED)`.
  2. No attempt.
  3. `reserved 0`; reservation `RELEASED`.
  4. No refund.
  5. Journal empty.
  - Postman uses `POST /dev/orders/{id}/expiry` instead of the clock.

### Payment provider

#### F05-lost-create-reply

- **Why:** DEC-005 rule 9. Without the PaymentIntent ID we cannot retrieve it. The same-key replay must return the same PaymentIntent and must not create a second one.
- **Setup:** `payment_intent.create → delay after_processing`, longer than the total test call time, 1 time.
- **Steps:** Check out. Pay with `pm_card_visa`. The call fails with a timeout. Run the job.
- **Expected:**
  1. The job replays the create with the same key and gets the same `pi_…` (`Idempotent-Replayed: true`). The PaymentIntent was never confirmed, so DEC-005 rule 11 applies: the job cancels it. Order `CANCELLED (PAYMENT_NOT_COMPLETED)`.
  2. Attempt `NOT_CHARGED`.
  3. `reserved 0`; reservation `RELEASED`.
  4. No refund.
  5. Journal: 2 create calls (the second replayed), 1 PaymentIntent, 0 confirms, 1 cancel, 0 charges.
  - The shopper must check out again. This is the accepted cost of DEC-005 rule 11 in the I1 core (product owner, option A, 2026-12-08). Extension E1 changes it: before `expiresAt`, a never-charged attempt keeps the order open, and the shopper can Pay again (DEC-004 rule 5). The same applies to F07, F08 (b) and F24.

#### F06-lost-confirm-reply

- **Why:** The most important money case. Stripe charged the card; we do not know it. We must never confirm again (DEC-005 rule 9) and must not lose the order.
- **Setup:** `payment_intent.confirm → delay after_processing`, longer than the total test call time, 1 time. `webhook.payment_intent.succeeded → drop`, 1 time ([trigger control](#81-trigger-control-webhooks-and-the-job)), so that the job, not the webhook, settles the order.
- **Steps:** Check out. Pay with `pm_card_visa`. The call times out. The reply to the shopper is `202`, and the order is `PAYMENT_UNKNOWN`. Run the job.
- **Expected:**
  1. Order `CONFIRMED`.
  2. Attempt `SUCCEEDED` (via `UNKNOWN`).
  3. `on_hand` minus 1, `reserved 0`; reservation `ALLOCATED`.
  4. No refund.
  5. Journal: 1 create, 1 confirm, 1 retrieve or more, **1 charge**, no second confirm.
  - Record the time from Pay to `CONFIRMED` on the scorecard.
- **Variant (b), two tries:** Set `pay-tries.confirm` to 2. `payment_intent.confirm → delay after_processing`, 1 time, longer than one provider timeout. Our adapter sends the confirm again with the same key. Expected: 2 confirm calls with one key (the second gets `409` or the saved reply), **1 charge**, order `CONFIRMED` at the end. It proves that a second try never charges twice.

#### F07-confirm-500-never-charged

- **Why:** A `500` is "result unknown" (Stripe documentation). Here Stripe did not act. We must find "not charged" at the first clear answer, not after 10 minutes (COM-100 record, section 8).
- **Setup:** `payment_intent.confirm → error 500`, 1 time. The `500` is saved for the key, so a second try with the same key gets the same `500`.
- **Steps:** Check out. Pay with `pm_card_visa`. Order `PAYMENT_UNKNOWN`. Run the job.
- **Expected:**
  1. The retrieve shows `requires_payment_method` with no `last_payment_error`. The job cancels the PaymentIntent. Order `CANCELLED (PAYMENT_NOT_COMPLETED)`.
  2. Attempt `NOT_CHARGED`.
  3. `reserved 0`; reservation `RELEASED`.
  4. No refund.
  5. Journal: 1 create, 1 or more confirm calls (all `500`, replayed after the first), 1 retrieve, 1 cancel, 0 charges.

#### F08-confirm-429

- **Why:** A `429` is not saved for the key, so a second try can succeed. We must not treat it as a decline. The SDK does not repeat a `429` by itself, so `StripeAdapter` does it ([`lld.md`, 8.1](lld.md#who-repeats-a-call-and-why-also-after-a-429)).
- **Setup and expected, variant (a):** Set `pay-tries.confirm` to 2. `payment_intent.confirm → error 429`, 1 time. The second try succeeds. Order `CONFIRMED`; journal shows 2 confirm calls with the same key and 1 charge.
- **Setup and expected, variant (b):** Set `pay-tries.confirm` to 2. `payment_intent.confirm → error 429`, 2 times. The journal shows exactly 2 confirm calls, never 3 or 4. Attempt `UNKNOWN`. Run the job: as in F07, order `CANCELLED (PAYMENT_NOT_COMPLETED)`, attempt `NOT_CHARGED`, stock released, 0 charges.

#### F09-slow-provider

- **Why:** A timeout does not mean "nothing happened". Stripe can act after we give up. The provider decides the winner, and both sides write through guarded changes (charting record, E8).
- **Setup:** `payment_intent.confirm → delay before_processing`, longer than the total test call time, 1 time.
- **Variant (a), Stripe finishes first:** Pay; the call times out; order `PAYMENT_UNKNOWN`. Wait until the journal shows the confirm processed. Run the job. Expected: order `CONFIRMED`, 1 charge.
- **Variant (b), we ask first:** Pay; the call times out. Run the job **during** the delay. The retrieve shows `requires_payment_method` with no error, so the job cancels the PaymentIntent. When the delayed confirm runs, stripe-mock refuses it (`payment_intent_unexpected_state`). Expected: order `CANCELLED (PAYMENT_NOT_COMPLETED)`, attempt `NOT_CHARGED`, stock released, 0 charges.

#### F10-decline

- **Why:** A declined PaymentIntent stays usable and could still succeed (COM-98 spike). DEC-004 rule 5 cancels it before releasing stock.
- **Setup:** No fault rules. Pay with `pm_card_chargeDeclined`.
- **Expected:**
  1. Order `CANCELLED (PAYMENT_DECLINED)`.
  2. Attempt `DECLINED`.
  3. `reserved 0`; reservation `RELEASED`.
  4. No refund.
  5. Journal: 1 create, 1 confirm (`402`), 1 cancel, 0 charges. The cancel comes **before** the release.

#### F11-decline-cancel-call-fails

- **Why:** DEC-004 rule 13: stock is released only after the money is settled. If the cancel fails, the PaymentIntent could still succeed.
- **Setup:** `payment_intent.cancel → error 429`, 1 time. Pay with `pm_card_chargeDeclined`.
- **Steps:** Pay. The cancel fails. Check the state. Run the job.
- **Expected after the failed cancel:** attempt `DECLINED`; order not yet `CANCELLED`; `reserved 1`; the order is due.
- **Expected after the job:** order `CANCELLED (PAYMENT_DECLINED)`, `reserved 0`. Journal: 2 cancel calls, 0 charges.

#### F12-provider-down-for-hours

- **Why:** The 10-minute limit does not force an answer. Stock stays reserved while a payment is unknown (DEC-004 rule 13; COM-100 record, section 9). The stuck-work gauges and the 6-hour alert must work.
- **Setup:** `payment_intent.confirm → delay after_processing`, 1 time. `payment_intent.retrieve → error 500`, 20 times. `webhook.payment_intent.succeeded → drop`, 1 time ([trigger control](#81-trigger-control-webhooks-and-the-job)).
- **Steps:** Check out the last unit of `SKU-1`. Pay. Order `PAYMENT_UNKNOWN`. Run the job at each `next_check_at` up to 6 h. The waits follow the age of the attempt: 30 s, 1 m, 2 m, 5 m, 15 m, then 1 h ([`lld.md`, 7.5](lld.md#75-when-is-the-next-check)). A second shopper tries to buy `SKU-1`. Then remove the retrieve rule and run the job.
- **Expected:**
  - After `expiresAt`: order still `PAYMENT_UNKNOWN`; `reserved 1`; the second shopper gets `insufficient-stock`.
  - After each unanswered check, `next_check_at` is exactly the check time plus the wait for the age. The order never returns after only the 2-minute lease.
  - The "oldest live attempt age" gauge grows. At 6 h the alert fires once for this attempt.
  - A second order that also passes 6 h gives its own alert, although the first one is still open.
  - After the rule is removed: order `CONFIRMED`, 1 charge, no refund.
  - The UI demo shows only the first part: stock stays reserved after the 10 minutes.

### Webhooks

#### F13-duplicate-webhook

- **Why:** Stripe can send one event more than once (DEC-005 rule 4).
- **Setup:** `payment_intent.confirm → delay after_processing`, 1 time (so the order is `PAYMENT_UNKNOWN`). `webhook.payment_intent.succeeded → duplicate count 2`, 1 time.
- **Steps:** Pay. Wait for the three deliveries. The first one can arrive while Pay still waits: `recover` retrieves `succeeded` and confirms at once (L11).
- **Expected:** One stored event row for the event ID. Order `CONFIRMED` once. One notification. Journal: 3 deliveries of the same event ID, all answered `2xx`.

#### F14-missing-webhook

- **Why:** A webhook is only a doorbell. The job is the guarantee.
- **Setup:** `payment_intent.confirm → delay after_processing`, 1 time. `webhook.payment_intent.succeeded → drop`, 1 time.
- **Steps:** Pay. No event arrives. Run the job.
- **Expected:** Order `CONFIRMED` within one job run after `next_check_at`. 1 charge.

#### F15-late-webhook

- **Why:** Events can arrive late or out of order. The doorbell never acts on the event content, so an old event cannot move the order (DEC-005 rule 5).
- **Setup:** `webhook.payment_intent.payment_failed → delay 5 s`, 1 time. Pay with `pm_card_chargeDeclined`.
- **Steps:** Pay. Our cancel of the PaymentIntent produces `payment_intent.canceled`, which now arrives before the older `payment_failed`.
- **Expected:** Order `CANCELLED (PAYMENT_DECLINED)` and unchanged by both events. Both events are stored. The first event can make the order due, but a closed attempt needs no retrieve: `recover` finds nothing to do (decision row 18 in [`lld.md`, 7.3](lld.md#73-the-decision)).
- **Note:** "A failed event after a success" needs a retry on the same PaymentIntent, which is E1. In I1 core, a declined PaymentIntent is cancelled, so this out-of-order decline is the realistic case.

#### F16-bad-webhook-signature

- **Why:** The webhook URL is public. Only a valid `Stripe-Signature` is trusted.
- **Steps:** Post a `payment_intent.succeeded` body for a real order with (a) a wrong signature, (b) no signature, and (c) a timestamp outside the tolerance.
- **Expected:** Each gets `400 webhook-signature-invalid` ([`api.md`, 3.7](api.md#37-post-webhooksstripe)). No event row. `next_check_at` unchanged.

#### F17-late-success-on-cancelled-order

- **Why:** DEC-005 rule 7: a success on a `CANCELLED` order must be refunded. No normal I1 path reaches this state, because a cancelled PaymentIntent cannot succeed. The rule is defence in depth against a bug or a manual edit, so the test makes that edit.
- **Setup:** Arm `after-confirm-reply-before-save`. Add `webhook.payment_intent.succeeded → delay 5 s`, 1 time, so the event cannot arrive before the edit. Pay with `pm_card_visa` (Stripe charges; our server "stops"). Then, by direct SQL, set the order to `CANCELLED (CUSTOMER_CANCELLED)` and release its stock, as a bug would.
- **Steps:** Wait for the delayed `payment_intent.succeeded` webhook. The attempt is still young, so this also proves that a woken young attempt applies a success (L11). This scenario tests the webhook rule (DEC-005 rule 7), so the webhook is held, not dropped.
- **Expected:**
  1. Order stays `CANCELLED`.
  2. Attempt `SUCCEEDED`.
  3. Stock unchanged by recovery.
  4. One Refund for the full amount, `SUCCEEDED`.
  5. Journal: 1 charge, 1 refund.

### Races and expiry

#### F18-payment-vs-sweep-race

- **Why:** Charting record E8. The payment request and the expiry sweep both read the order, the attempts and the clock. The order row lock decides who goes first.
- **Setup:** Advance the clock to 1 s before `expiresAt`. Use latches to hold each side after it takes the lock.
- **Variant (a), payment locks first:** Payment commits `CREATED`. Then the sweep runs (after `expiresAt`). Expected: the sweep sees the attempt and does **not** release. The order ends `CONFIRMED`. 1 charge.
- **Variant (b), sweep locks first:** The sweep cancels and releases. Then payment takes the lock. Expected: payment gets `409 reservation-expired`. Journal empty.
- **Variant (c), grace period:** The attempt is `CREATED` and younger than the grace period when the sweep runs. The retrieve does not say `succeeded`. Expected: the sweep changes nothing and releases nothing; the order is due at the end of the grace period (L11).

#### F19-payment-after-expiry

- **Why:** DEC-004 rule 15: after `expiresAt`, a payment request never calls the provider, even if the sweep has not run yet.
- **Steps:** Check out. Advance the clock past `expiresAt`. Do not run the job. Pay.
- **Expected:** `409 reservation-expired`. No attempt row. Journal empty. Postman uses `POST /dev/orders/{id}/expiry`.

#### F20-cancel-during-live-payment

- **Why:** DEC-004 rule 16 and DEC-005 rule 12. The shopper asked first, so we honour the cancel even if the payment then succeeds. A cancel after `CONFIRMED` gets `409` in I1. In production, the shopper's cancel and the success webhook can arrive in either order. Both orders are real, so each one is a variant that the test forces ([trigger control](#81-trigger-control-webhooks-and-the-job), rule 4).

**Variant (a), the cancel arrives first: payment succeeds, so we refund.**

```text
SETUP   Rule 1: payment_intent.confirm           → delay after_processing, 1 time
        Rule 2: webhook.payment_intent.succeeded → drop, 1 time
STEP 1  Check out 1 × SKU-1.                       reserved 1
STEP 2  Pay with pm_card_visa. stripe-mock charges and holds the reply (rule 1).
        No success event is sent (rule 2). Our call times out:
        attempt UNKNOWN, order PAYMENT_UNKNOWN.
        Nothing can settle the order now: no reply, no webhook, no background job.
STEP 3  Cancel. A live attempt exists: save cancel_requested_at, reply 202.
STEP 4  Run the job. recover → retrieve → succeeded → cancel_requested_at is set
        → CANCELLED (CUSTOMER_CANCELLED), release stock, create Refund → SUCCEEDED.
```

- **Expected (a):**
  1. Order `CANCELLED (CUSTOMER_CANCELLED)`.
  2. Attempt `SUCCEEDED`.
  3. `reserved 0`; reservation `RELEASED`.
  4. One Refund for the full amount, `SUCCEEDED`.
  5. Journal: 1 create, 1 confirm, 1 charge, 1 refund; rule 1 and rule 2 applied.

**Variant (b), never charged.** `payment_intent.confirm → error 500`, 1 time. No charge happens, so no success event exists. Cancel during `PAYMENT_UNKNOWN` (`202`). Run the job.
- **Expected (b):** PaymentIntent cancelled, attempt `NOT_CHARGED`, order `CANCELLED (CUSTOMER_CANCELLED)` (not `PAYMENT_NOT_COMPLETED`), stock released, no refund, 0 charges.

**Variant (c), the webhook arrives first: the order is confirmed, so the cancel is refused.**

```text
SETUP   Rule 1: payment_intent.confirm → delay after_processing, 1 time
        (no webhook rule: the success event is sent at once)
STEP 1  Check out. Pay with pm_card_visa. stripe-mock charges and holds the reply.
STEP 2  The success webhook arrives → doorbell → recover → order CONFIRMED.
        The test waits until the order is CONFIRMED.
STEP 3  Cancel → 409 order-not-cancellable.
```

- **Expected (c):** Order `CONFIRMED`, attempt `SUCCEEDED`, stock allocated, no refund, one notification. Journal: 1 charge; the webhook delivered once.

**Variant (d), the cancel arrives before the confirm is sent: no charge (C14).**

```text
SETUP   Rule 1: payment_intent.create → delay after_processing, 1 time
        (shorter than the test provider timeout)
STEP 1  Check out 1 × SKU-1. Pay with pm_card_visa. stripe-mock creates the
        PaymentIntent and holds the reply (rule 1). The attempt is CREATED.
STEP 2  Cancel. A live attempt exists: save cancel_requested_at, reply 202.
STEP 3  The create reply arrives. T3 locks the order, saves the ID and sees
        cancel_requested_at. No confirm. The request cancels the PaymentIntent.
```

- **Expected (d):**
  1. Order `CANCELLED (CUSTOMER_CANCELLED)`.
  2. Attempt `NOT_CHARGED`.
  3. `reserved 0`; reservation `RELEASED`.
  4. No refund.
  5. Journal: 1 create, 0 confirms, 1 cancel, 0 charges; rule 1 applied.
- **Layers:** (a) and (b) run in JUnit and Postman. (c) and (d) run in JUnit. The UI demo shows (a).

#### F33-concurrent-duplicate-pay

- **Why:** A double-click, a second tab or a browser retry can send Pay twice for one order. M1 allows one charge per order. In the I1 core, the order row lock in T2 allows one attempt per order (C8), and a replay of the same Pay key never calls the provider (C8a). This proves both under a real race.
- **Setup:** `SKU-1`: `on_hand 5`. Check out 1 × `SKU-1`. The order is `AWAITING_PAYMENT` with no attempt.
- **Variant (a), two keys at the same moment:** Send Pay with key `k1` and Pay with key `k2`, both with `pm_card_visa`, released by one latch.
- **Expected (a):**
  1. Order `CONFIRMED`.
  2. One attempt, `SUCCEEDED`, with the key of the winning request.
  3. `on_hand 4`, `reserved 0`; reservation `ALLOCATED`.
  4. No refund.
  5. Journal: 1 create, 1 confirm, 1 charge.
  - The winner gets `201 CONFIRMED`. The other request gets `409` and makes no provider call. Its problem type depends on timing, and the test accepts either: `payment-already-attempted` if it takes the order lock while the order is still `AWAITING_PAYMENT`; `order-not-payable` if the winner has already moved the order on (C8).
- **Variant (b), the same key while the first request is at Stripe:** Rule: `payment_intent.confirm → delay before_processing`, shorter than the test provider timeout, 1 time. Send Pay with key `k1`. Wait until the attempt has its PaymentIntent ID (T3 committed), so request 1 is inside the confirm call. Send Pay again with key `k1`.
- **Expected (b):**
  - Request 2 gets `202` with the current order (attempt not final yet) and makes no provider call (C8a).
  - Request 1 ends `201 CONFIRMED`. The five facts are the same as in (a); the journal also shows the delay rule applied.
- **Variant (c), the same key after success:** After variant (a) or a normal Pay ends `CONFIRMED`, send Pay again with the same key.
- **Expected (c):** `201 CONFIRMED` from the current order state (C9). The journal shows no new calls.

#### F34-create-refused

- **Why:** A create that Stripe refuses with a `400` or `402` creates nothing, so there is no `pi_` or `re_` ID. Before Q15, the schema allowed `NOT_CHARGED` and `FAILED` only with that ID: the attempt stayed live and held the stock for ever, and the refund stayed `PENDING` for ever. PR #20 review, Q15.
- **Variant (a), PaymentIntent create refused:** `payment_intent.create → error 400 parameter_invalid_integer`, 1 time. Check out 1 × `SKU-1` and Pay.
- **Expected (a):**
  1. Order `CANCELLED (PAYMENT_NOT_COMPLETED)`.
  2. Attempt `NOT_CHARGED`, no PaymentIntent ID, `create_refused_code = parameter_invalid_integer`, `live = false`.
  3. `reserved 0`; reservation `RELEASED`.
  4. No refund.
  5. Journal: 1 create (`400`), 0 confirms, 0 charges. One `ERROR` log line.
- **Variant (b), refund create refused:** Start from F20 (a). `refund.create → error 400 charge_already_refunded`, 1 time.
- **Expected (b):** Refund `FAILED`, no refund ID, `create_refused_code = charge_already_refunded`; the failed-refunds gauge counts it; the order is settled. Journal: 1 refund create (`400`), 0 refunds.
- **Variant (c), our API key has no refund permission:** Start from F20 (a). `refund.create → error 403`, 2 times. Run the job, advance the clock past the lease, and run it again. Then advance once more and run it.
- **Expected (c):** After the first two runs, the refund is still `PENDING`, the failed-refunds gauge is 0, and each run writes an `ERROR` log. After the third run (the key is corrected), the refund is `SUCCEEDED` and the order is settled. A wrong key never makes a refund `FAILED` (EC32b).
- **Not this scenario:** `409`, `424`, `429` and `idempotency_error` stay "unknown" and are retried (F21).

### Refunds

All refund scenarios start from F20 variant (a), because it is the normal I1 path that creates a refund. They keep its drop rule for `webhook.payment_intent.succeeded`. Refund webhooks (`refund.*`) are not dropped unless a scenario says so.

#### F21-refund-transport-fault

- **Why:** A transport failure is not a refund failure (DEC-004 rule 6). The refund stays `PENDING` and is retried with its own key.
- **Variant (a):** `refund.create → error 429`, 1 time. Expected: refund `PENDING`, order due; after the job, refund `SUCCEEDED`, order settled. Journal: 2 refund creates with the same key, 1 refund.
- **Variant (b):** `refund.create → delay after_processing`, 1 time (lost reply). Expected: refund `PENDING`; the job's same-key retry gets the saved reply and its refund ID; a retrieve then gives `SUCCEEDED`. Journal: 1 refund object, 1 retrieve.
- **Variant (c), the saved reply is old:** Pay with `pm_card_refundFail`. `refund.create → delay after_processing`, 1 time. Drop the refund webhooks. Wait until stripe-mock shows the refund `failed`. Then run the job. Expected: the same-key retry still says `succeeded`, but the retrieve says `failed`. Our refund goes from `PENDING` to `FAILED`, never to `SUCCEEDED`. One alert, gauge 1. Without the retrieve, the shopper would have no money and nobody would know ([`lld.md`, 4.1](lld.md#41-paymentgateway)).
- A `500` on a refund create is saved for the key. That case is F31 variant (b).

#### F22-refund-succeeded-then-failed

- **Why:** Stripe reported a refund as `succeeded` and about 2 minutes later as `failed` (COM-98 spike). DEC-005 rule 10.
- **Setup:** F20 (a), paid with `pm_card_refundFail`. The stripe-mock refund-fail delay is set short in the test.
- **Steps:** Refund `SUCCEEDED`, order settled. Wait for `refund.failed`.
- **Expected:**
  - The webhook makes the order due. The job retrieves the refund and sets it to `FAILED`.
  - The failed-refund alert fires once. The failed-refunds gauge is 1.
  - Repeat the steps with a second order. A second alert fires, and the gauge is 2.
  - The order is settled again (`next_check_at = null`).
  - No new refund is created.

#### F23-pending-refund-settles

- **Why:** A refund can stay pending at Stripe. The order must stay due until it settles.
- **Setup:** F20 (a), paid with `pm_card_pendingRefund`.
- **Steps:** The refund replies `pending`. Run the job: still pending. Settle it with `POST /_control/refunds/{id}/settle {"status":"succeeded"}`. Run the job.
- **Expected:** While pending, refund `PENDING` and the order is due. After the settle, refund `SUCCEEDED` and the order is settled.

### Crashes and workers

See [section 5](#5-how-a-crash-is-tested-fault-points) for fault points.

#### F24-crash-before-create

- **Why:** The attempt row is committed before any provider call (DEC-004 rule 14). If we stop there, the row is the only trace. Recovery must end the order without charging.
- **Setup:** Arm `after-attempt-created-commit`.
- **Steps:** Pay. `InjectedCrash`. Advance the clock past the grace period. Run the job.
- **Expected:**
  - The job has no PaymentIntent ID, so it sends the create with the attempt's key. This is the first real create.
  - The PaymentIntent was never confirmed, so the job cancels it (DEC-005 rule 11).
  - Order `CANCELLED (PAYMENT_NOT_COMPLETED)`, attempt `NOT_CHARGED`, stock released.
  - Journal: 1 create, 0 confirms, 1 cancel, 0 charges.

#### F25-crash-after-confirm-reply

- **Why:** Stripe charged; the process that knew it is gone (charting record F1, "server crashes right after the Stripe call").
- **Setup:** Arm `after-confirm-reply-before-save`. `webhook.payment_intent.succeeded → drop`, 1 time ([trigger control](#81-trigger-control-webhooks-and-the-job)), so that the job proves the restart path.
- **Steps:** Pay with `pm_card_visa`. `InjectedCrash`. Run the job.
- **Expected:** Order `CONFIRMED`, attempt `SUCCEEDED`, stock allocated, 1 charge, one notification.
- **UI demo:** The point calls `Runtime.halt`. Restart the service. The order confirms at the first job run after the restart.

#### F26-crash-in-confirm-transaction

- **Why:** In I1, the order confirmation and the in-app notification are written in one transaction (DEC-001 rule 9). A crash must leave both or neither. In I2 and I3, they move to different services, and this scenario becomes a trigger scenario.
- **Setup:** Arm `confirm-transaction-before-commit`. `webhook.payment_intent.succeeded → drop`, 1 time ([trigger control](#81-trigger-control-webhooks-and-the-job)), so that the state "after the crash" can be checked before anything settles the order.
- **Steps:** Pay with `pm_card_visa`. `InjectedCrash`. Check the state. Run the job.
- **Expected after the crash:** order not `CONFIRMED`, attempt not `SUCCEEDED`, no allocation, no notification.
- **Expected after the job:** order `CONFIRMED`, attempt `SUCCEEDED`, stock allocated, exactly one notification. 1 charge.

#### F27-worker-dies-holding-lease

- **Why:** DEC-005 rule 3. A lease is better than an "in progress" flag, because it heals by itself.
- **Setup:** An order that is due (use F06's setup, including its drop rule, so that the webhook cannot settle the order before the job claims it). Arm `recover-after-claim`.
- **Steps:** Run the job: it claims the order and stops. Run the job again before the lease ends. Advance the clock past the lease. Run the job.
- **Expected:** The second run does not pick the order. The third run settles it: order `CONFIRMED`, 1 charge.

#### F28-job-and-webhook-recover-together

- **Why:** The webhook fast path and the job can reach the same order together (DEC-005 rule 6).
- **Setup:** F06's setup **without** its drop rule: this scenario needs the webhook.
- **Variant (a), the job claims first:** A latch holds the `payment-resolver` thread after the doorbell's commit. The job claims the order and settles it. Then release the latch. Expected: the fast path's claim finds 0 rows, because the order is leased or settled. One `recover` runs.
- **Variant (b), both run:** A latch holds the job inside `recover`, after its claim. The webhook arrives. The doorbell writes `next_check_at = now` **over** the lease, on purpose, so that no signal is lost. The fast path's claim works, and both run `recover`. Expected: the guarded change applies once. One confirm, one allocation, one notification. Journal: no second confirm.

#### F29-resolver-queue-full

- **Why:** DEC-005 rule 6. The `payment-resolver` queue is bounded. A full queue drops the task, and the job is the fallback.
- **Setup:** Test configuration: `payment-resolver` with 1 thread and queue capacity 1. Block the thread with a latch, and fill the queue.
- **Steps:** Deliver a webhook for a `PAYMENT_UNKNOWN` order. Release the latch. Run the job.
- **Expected:** The task is rejected and counted (a log line and a counter). `next_check_at = now` was committed. The job settles the order.

#### F30-paid-but-no-stock

- **Why:** DEC-004 rule 18. Only a bug or a manual edit can cause it, so the test makes the edit.
- **Setup:** Arm `after-confirm-reply-before-save`. `webhook.payment_intent.succeeded → drop`, 1 time ([trigger control](#81-trigger-control-webhooks-and-the-job)), so that the webhook cannot settle the order before the edit. Pay with `pm_card_visa`. Then, by direct SQL, mark the order's reservation `RELEASED` and sell the unit to another order, so the stock is gone.
- **Steps:** Run the job.
- **Expected:**
  1. Order `CANCELLED (STOCK_UNAVAILABLE)`.
  2. Attempt `SUCCEEDED`.
  3. Stock counters stay valid (invariant 1).
  4. One Refund for the full amount, `SUCCEEDED`.
  5. Journal: 1 charge, 1 refund.
  - From S8: exactly one notification, of the type `ORDER_STOCK_UNAVAILABLE` (L12).

### Known gaps

#### F31-saved-500-on-create

- **Status:** Known gap. Open: DEC-005 open points 2 and 3.
- **Why:** Stripe saves a `500` for the idempotency key. Every retry with that key gets the same `500`. Our recovery retries only with the same key.
- **Variant (a), create:** `payment_intent.create → error 500`, 1 time. Pay. Run the job at each `next_check_at` up to 6 h.
  - **Expected today:** the attempt stays `UNKNOWN` with no PaymentIntent ID; every replay returns the saved `500`; the stock stays reserved; the alert fires at 6 h. No money moves.
- **Variant (b), refund create:** F20 (a), then `refund.create → error 500`, 1 time.
  - **Expected today:** the refund stays `PENDING`; every retry gets the saved `500`; the 6-hour refund alert fires. The customer is not refunded until a person acts.
- **When fixed:** the scorecard row becomes "better".

#### F32-lost-refund-failed-webhook

- **Status:** Known gap. Open: DEC-005 open point 1. **Plan:** the bulk reconciliation job, decided 2026-12-10 and built after S7 (`hld.md` section 13, COM-91 map), closes it. A small spike at S7 time first chooses the Stripe list endpoints and the stripe-mock support. Then this scenario is rewritten to expect the job to find the failed refund, and its status becomes `planned`.
- **Why:** A refund replies `succeeded` and fails later. If the `refund.failed` and `refund.updated` events are lost, the order is already settled, so nothing looks at it again.
- **Setup:** F22's setup, plus `webhook.refund.failed → drop` and `webhook.refund.updated → drop`, 1 time each.
- **Expected today:** our refund stays `SUCCEEDED`. No alert. The gauge is 0. stripe-mock shows the refund `failed`. The test records the gap. It does not hide it.

## 9. Build order

Build F00 first. Then each slice is done when its scenarios pass. A scenario that needs code from a later slice waits for that slice.

| Slice | Scenarios that first pass here |
| --- | --- |
| S2 checkout, reserve, idempotency | F01, F02, F03 |
| S3 stripe-mock v1 | (stripe-mock's own tests; no order-service scenario) |
| S4 payment attempt, gateway, adapter | F00 (without the notification check), F10, F19, F33 |
| S5 recovery job | F04, F05, F06, F07, F08, F09, F11, F12, F18, F24, F25, F27, F31 (a), F34 (a) |
| S6 webhook doorbell | F13, F14, F15, F16, F28, F29 |
| S7 cancel and refunds | F17, F20, F21, F22, F23, F30, F31 (b), F32, F34 (b), F34 (c) |
| S8 in-app notifications | F26; add the notification check to F00, F25 and F30 |
| S10 Postman and fault flows | The `P` scenarios as Postman fault flows |
| S11 prototype UI | The `U` scenarios as demos |
| S12 fault-testing guide and scorecard v1 | Catalog check green; scorecard column I1 filled |

S4 and later order-service fault tests set their rules with the order ID ([section 6](#6-how-a-runs-scenario-label-reaches-stripe-mock)). The classes and tests of each slice: [`lld.md`, 16](lld.md#16-test-plan-for-each-slice).

## 10. Catalog check: every row has a test

Each test carries its scenario ID:

```java
@FaultScenario("F06-lost-confirm-reply")
@Test
void lostConfirmReplyIsResolvedWithExactlyOneCharge() { ... }
```

One extra test, the **catalog check**, runs with the order service's tests. It reads the IDs from the table in [section 7](#7-catalog-summary). Then it finds all `@FaultScenario` labels and compares the two lists:

```text
FAILED: catalog check
  In the catalog but no test:  F14-missing-webhook, F27-worker-dies-holding-lease
  Test with unknown ID:        F99-typo-scenario
```

- A row with the status `planned` may have no test yet; the check lists it as a warning. From S12 on, the check fails for any `planned` row.
- `active` and `known gap` rows must have a test.
- `retired` rows must have no test.

A scenario can have several tests (variants). Each one carries the same ID.

## 11. Scorecard

Fill the scorecard by hand once, at the end of each iteration, because "better" or "worse" is a judgment.

- **Result:** `pass`, `fail` or `n/a`, plus one number where it helps (for example, time to resolve, or p99).
- **Compared with the last iteration:** `better`, `same` or `worse`, with a short reason.
- Link each iteration column to the CI run that produced the results.
- Add a row for every new failure mode that an iteration adds ([section 12](#12-adding-scenarios-in-a-later-iteration)).

An example of how it reads after I2 (illustrative values only):

| Scenario | I1 | I2 | I2 compared with I1 | Note |
| --- | --- | --- | --- | --- |
| F06 lost confirm reply | pass, resolved in 31 s | pass, resolved in 2 s | better | webhook reaches its own service |
| F26 crash in the confirm transaction | pass, both or neither | fail, order confirmed without notification | worse | two databases; this is the I3 trigger |

### Scorecard table

| Scenario | I1 | I2 | I3 | I4 | I5 | I6 | Note |
| --- | --- | --- | --- | --- | --- | --- | --- |
| F00-happy-path | | | | | | | |
| F01-oversell-race | | | | | | | |
| F02-concurrent-duplicate-checkout | | | | | | | |
| F03-checkout-key-reused-different-body | | | | | | | |
| F04-abandoned-checkout-expires | | | | | | | |
| F05-lost-create-reply | | | | | | | |
| F06-lost-confirm-reply | | | | | | | |
| F07-confirm-500-never-charged | | | | | | | |
| F08-confirm-429 | | | | | | | |
| F09-slow-provider | | | | | | | |
| F10-decline | | | | | | | |
| F11-decline-cancel-call-fails | | | | | | | |
| F12-provider-down-for-hours | | | | | | | |
| F13-duplicate-webhook | | | | | | | |
| F14-missing-webhook | | | | | | | |
| F15-late-webhook | | | | | | | |
| F16-bad-webhook-signature | | | | | | | |
| F17-late-success-on-cancelled-order | | | | | | | |
| F18-payment-vs-sweep-race | | | | | | | |
| F19-payment-after-expiry | | | | | | | |
| F20-cancel-during-live-payment | | | | | | | |
| F21-refund-transport-fault | | | | | | | |
| F22-refund-succeeded-then-failed | | | | | | | |
| F23-pending-refund-settles | | | | | | | |
| F24-crash-before-create | | | | | | | |
| F25-crash-after-confirm-reply | | | | | | | |
| F26-crash-in-confirm-transaction | | | | | | | |
| F27-worker-dies-holding-lease | | | | | | | |
| F28-job-and-webhook-recover-together | | | | | | | |
| F29-resolver-queue-full | | | | | | | |
| F30-paid-but-no-stock | | | | | | | |
| F31-saved-500-on-create | | | | | | | |
| F32-lost-refund-failed-webhook | | | | | | | |
| F33-concurrent-duplicate-pay | | | | | | | |
| F34-create-refused | | | | | | | |

## 12. Adding scenarios in a later iteration

Every later iteration map (I2 to I6) must do these steps:

1. **Run the whole suite** on the new architecture and fill its scorecard column. A scenario that cannot run as written is rewritten for the new layers, with the same ID and the same meaning.
2. **Add new rows** for the failure modes that the iteration brings, with the next free IDs. Examples: a network partition between services (I2), a lost or duplicated broker message (I3), a forged token or a call between services without trust (I4), a hot SKU under load (I5), a workflow worker crash (I6). The first draft list is in [`roadmap.md`, section 5](roadmap.md#5-new-fault-scenarios-first-draft).
3. **Name the trigger scenario** for the move ([COM-102](https://shubhamjagtap.atlassian.net/browse/COM-102), [ORD-I1-DEC-001](decisions/ORD-I1-DEC-001-scope-and-iteration-ladder.md) rule 3). The first draft is in [`roadmap.md`, section 2](roadmap.md#2-the-moves). The map of the next iteration adds the trigger as a row in this catalog when that map starts.
4. **Reopen an I1 rule only when a scenario turns "worse".** Otherwise, reuse the I1 decisions as they are.

## 13. How to run the tests

Use the module task directly:

```bash
./gradlew :services:order-processing-service:test
./gradlew :tools:stripe-mock:test
```

The catalog check runs inside the order service's `test` task.

### Which script to run (decided 2026-12-12, COM-106, L18)

Slice S1 adds `./dev-order-service`. It starts, tests and verifies only the order service, its database and stripe-mock ([`lld.md`, 15](lld.md#15-local-stack-and-scripts)).

| Change | Run before merge |
| --- | --- |
| Only the order service or stripe-mock | `./dev-order-service test` and `./dev-order-service verify` |
| A shared file: the root Gradle build, `contracts/`, `deployment/`, `scripts/` | Also `./dev test` and `./dev verify` |

CI always runs everything. `./dev test` still runs the whole repository, and `./dev verify` still checks identity-access and catalog. The scripts merge in I4.
