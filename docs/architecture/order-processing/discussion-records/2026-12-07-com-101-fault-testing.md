# Discussion record: COM-101 fault-scenario catalog and testing guide

> **Date:** 2026-12-07
> **Ticket:** [COM-101](https://shubhamjagtap.atlassian.net/browse/COM-101), map [COM-91](https://shubhamjagtap.atlassian.net/browse/COM-91)
> **Output:** [`fault-testing.md`](../fault-testing.md)
> **Format:** grilling session in rounds; one recommendation per question.

## Contents

1. [Decisions](#1-decisions)
2. [Explanations asked for](#2-explanations-asked-for)
3. [Changes made while writing the guide](#3-changes-made-while-writing-the-guide)
4. [The recovery job and a separate process](#4-the-recovery-job-and-a-separate-process)
5. [A separate test script for order processing](#5-a-separate-test-script-for-order-processing)
6. [Later iterations: how big are they?](#6-later-iterations-how-big-are-they)
7. [Changes to other records](#7-changes-to-other-records)
8. [Open points](#8-open-points)
9. [PR #18 review: the webhook race](#9-pr-18-review-the-webhook-race)
10. [Product idea: two cancellation modes](#10-product-idea-two-cancellation-modes)
11. [F05 and F24: never-charged attempts and E1](#11-f05-and-f24-never-charged-attempts-and-e1)

## 1. Decisions

| # | Question | Decision |
| --- | --- | --- |
| Q1 | What counts as a fault scenario | Every force the design must absorb: provider faults, webhook faults and crashes, **plus** races, concurrency, expiry, declines and customer cancel. Add control row F00-happy-path. |
| Q2 | The I1 catalog | F00 to F30, grouped: stock and checkout, payment provider, webhooks, races and expiry, refunds, crashes and workers. Core and extended types; both in the merge gate. The catalog can grow during the build. |
| Q3 | Scenario IDs | `Fnn-kebab-slug`, stable, never used again. Each row also has a plain-words description that explains its terms (product owner's addition). |
| Q4 | Layers | JUnit runs every scenario (the gate). Postman runs provider, webhook, expiry and cancel faults over HTTP. The UI runs a demo set. |
| Q5 | Expected result | Five facts (order, attempt, stock, refunds, provider journal) plus a global invariants list. |
| Q6 | Crash mechanics | Named fault points; `InjectedCrash extends Error` in JUnit; `Runtime.halt` in demos. COM-106 fixes the code shape. |
| Q7 | Scorecard | `@FaultScenario` on each test; a catalog check compares tests with the catalog; the scorecard is a hand-filled table with one column per iteration. |
| Q8 | Undecided points | Setups do not name the scenario label mechanism (COM-106 decides it). F31 and F32 are **known gap** rows. |
| Q9 | Later iterations | Not in this catalog. Each later map adds its rows. |
| Q10 | Build order | A section maps each scenario to the build slice where it first passes. |
| Q11 | Rule for later iterations | A guide section, and one line added to COM-102. |
| Q12 | Location | `docs/architecture/order-processing/fault-testing.md`. |
| Q13 | Recovery job as a separate process | No. Keep `@Scheduled` inside the monolith. Explanation added to ORD-I1-DEC-005. |
| Q14 | Separate test script | Recommended, not decided: `./dev-order-service` for the order pipeline; `./dev` for identity-access and catalog; merge in I6. Recorded in the guide and in the map fog. |

**Product owner's build plan (Q1).** "Build the happy path first and make it work. Then start with the first fault, then write the code for it to handle it … In this way, we cover all the faults exhaustively, not just guessing." The guide's section 1 and the catalog check follow this plan.

## 2. Explanations asked for

The product owner is new to fault injection and asked for simpler explanations of Q6, Q7 and Q8. The guide keeps these explanations:

- **Q6, fault points:** guide section 5. It covers the F25 example, a short test, why `Error` and not `Exception`, and the demo.
- **Q7, catalog check and scorecard:** guide sections 10 and 11. They show an example failure output and an example scorecard.
- **Q8, the scenario label:** guide section 6. It gives the three-step example and says why only one section changes when COM-106 decides.

## 3. Changes made while writing the guide

Writing the steps for each scenario exposed four details. None of them changes a decision record.

| Scenario | Agreed in the session | In the guide | Why |
| --- | --- | --- | --- |
| F15 | "Late failed event after success" | `F15-late-webhook`: an old `payment_failed` event arrives after `payment_intent.canceled` | In I1 core, a declined PaymentIntent is cancelled. A success after a failure needs a retry on the same PaymentIntent, which is E1. |
| F17 | In the UI demo set | JUnit only; the setup uses a direct SQL edit | A cancelled PaymentIntent cannot succeed, so no normal I1 path reaches a success on a `CANCELLED` order. DEC-005 rule 7 is defence in depth. F25 joins the UI demo set instead, with a real stop and restart. |
| F21 | "Refund `500`/`429`" | `429` and a lost reply | Stripe saves a `500` for the key, so a same-key retry never succeeds. That is DEC-005 open point 3, now F31 variant (b). |
| F05, F24 | Not discussed | Both end `CANCELLED (PAYMENT_NOT_COMPLETED)`, with no charge | Recovery never confirms (DEC-005 rule 9), so a recovered PaymentIntent was never charged and rule 11 cancels it. The shopper must check out again. |

## 4. The recovery job and a separate process

**Question from the product owner.** "Can the recover job be a separate process from our main application? If our application fails and the job is within it, the job will never recover the lost order or lost payment."

**Answer.** The job keeps no state in memory. Its work is the `next_check_at` column in the database, so a restart resumes it. A separate worker does not help when the application is down, because no new orders arrive then. It also adds a second process and a copy of the same code. The real protection is two or more instances, which the lease already supports (I2 or I5).

The full worked example, the comparison table and reviewer questions are in [ORD-I1-DEC-005, "Why the job runs inside the monolith"](../decisions/ORD-I1-DEC-005-recovery-job-and-webhook.md#why-the-job-runs-inside-the-monolith). The product owner asked for them there, for reviewers and interviews.

## 5. A separate test script for order processing

**Product owner.** `./dev test` also tests catalog and identity-access. Their startup is slow, and that code is "a bit of a mess". The order pipeline should be tested in isolation, with its own script, and merged into one flow in I6.

**Conflict found.** `AGENTS.md` says: "Run `./dev test` and `./dev verify` before merge."

**Recommendation (product owner agreed to record it):** add a rule to `AGENTS.md`:

- `./dev test` and `./dev verify` apply to identity-access and catalog.
- `./dev-order-service` (name to decide) applies to the order-processing monolith: its service, database and stripe-mock.
- The two merge in I6.

The fog patch "Seed data and local stack wiring" on the map now carries this. Until it is decided, the `AGENTS.md` rule applies. The guide names only `./gradlew :services:order-processing-service:test`, so it works either way.

## 6. Later iterations: how big are they?

**Product owner.** I1 takes a long time because it solves all the business edge cases. Later iterations (services, Kafka, Temporal, scaling, security) only solve infrastructure or security problems and test their faults. I3 adds Shipping and Notification, but they are internal mock services with few edge cases.

**Agent's opinion.** Mostly right, with two exceptions:

1. **I2 is not only infrastructure.** I1 depends on single database transactions in three places: checkout creates the order and reserves stock together; confirm writes the order and its notification together; the order lock reads attempts from another module. After the split, these become calls between services that can fail halfway. The business rules stay, but some mechanisms need a new design (for example, a reservation over HTTP with compensation). The catalog shows exactly which rows turn "worse".
2. **I3 brings real money changes.** The map puts manual capture and cancel after confirmation or return in I3. Capture at shipment means that a cancel before capture is a *void*, not a refund. An authorisation can also expire before shipment, and a capture can fail. These are edge cases of the same kind as I1's.

I4, I5 and I6 should be small, focused maps.

**Product owner's answer (same day).** The main goal of I3 is to learn Kafka, producers, consumers and event-driven design. Manual capture adds payment complexity, not broker learning, so it becomes an optional **I3 extension**. ORD-I1-DEC-001 rule 10 is amended. With automatic capture, a cancel after confirmation is a refund, which I1 already has, so I3's money edge cases become much smaller.

**Guardrail (in the guide, section 12):** each later map reuses the I1 decisions as they are. It reopens a rule only when a scenario turns "worse".

## 7. Changes to other records

| Record | Change |
| --- | --- |
| [ORD-I1-DEC-005](../decisions/ORD-I1-DEC-005-recovery-job-and-webhook.md) | New section "Why the job runs inside the monolith" (explanation; no rule changed). |
| [ORD-I1-DEC-006](../decisions/ORD-I1-DEC-006-testing-observability-ids-errors.md) | Link to the guide; crash mechanics. |
| [ORD-I1-DEC-007](../decisions/ORD-I1-DEC-007-stripe-mock.md) | Example scenario ID `F03-lost-confirm-reply` is now `F06-lost-confirm-reply`. |
| [Charting record](2026-12-03-i1-charting.md) G1 | Example `F07` points to `F26-crash-in-confirm-transaction`. |
| [`security-seams.md`](../security-seams.md) | The fault points row includes the `/dev` arm endpoint and `Runtime.halt`. |
| COM-102 | New line: list the new fault scenarios for each move, and record "run two instances". |
| COM-91 map | Decision line; fog updates (see below). |
| [`fault-testing.md`](../fault-testing.md) | 2026-12-08: section 8.1 "Trigger control"; F20 variants (a), (b), (c); drop rules (section 9). |

## 8. Open points

| Item | Where it goes |
| --- | --- |
| How the scenario label reaches `StripeAdapter` | COM-106 (already open in DEC-007) |
| Fault point code shape and exact places; test values for timeouts, SDK retries and the grace period | COM-106 |
| HTTP statuses for F03 and F16 | COM-105 |
| Isolated script and the `AGENTS.md` merge rule | Map fog "Seed data and local stack wiring" |
| Fixes for F31 and F32 (known gaps) | DEC-005 open points; product owner |
| Notification content for F30 | Map fog "Notifications for a cancelled or refunded order" |

## 9. PR #18 review: the webhook race

> **Date:** 2026-12-08
> **Source:** [PR #18 review comment](https://github.com/shubhamJagtapDev/commerce-platform/pull/18#discussion_r4823277625) (automated reviewer, P2): "Hold success webhooks until cancellation is recorded."
> **Result:** guide [section 8.1, "Trigger control"](../fault-testing.md#81-trigger-control-webhooks-and-the-job), F20 rewritten with three variants, and a drop rule in F06, F12, F17, F25, F26, F27 and F30. No decision record changed.

### 9.1 What the reviewer said

F20 (a) wants this story: the shopper cancels **while** the payment is unknown, the payment then succeeds, and we refund. The guide set it up only by **delaying the confirm reply**. The setup did not block the second channel, the webhook.

### 9.2 Questions from the product owner, and answers

**"Is this the same thing the side agent pointed out?"** No.

| | Side agent's note | PR comment |
| --- | --- | --- |
| Kind | A product question: is the outcome good for the shopper? | A test-design bug: the test can give different results on different runs |
| Scenarios | F05, F24 | F20, plus every refund scenario built on F20 (a) |
| Question | "Should the shopper lose the order?" | "Can this test pass reliably?" |

**"When we send confirm to stripe-mock, does the reply mean 'the card is charged'?"** Yes. The reply is the HTTP response to our confirm request. For a good card it says that the PaymentIntent is `succeeded`. The fault rule `delay after_processing` makes stripe-mock charge and save first, then hold back this reply. The card is charged, but we do not hear it in time.

```text
Order service ──POST /v1/payment_intents/pi_123/confirm──► stripe-mock
Order service ◄──200 { "id": "pi_123", "status": "succeeded" }── stripe-mock
                 ▲
                 └── this is the "reply"
```

**"Once the card is charged and committed, is the webhook sent independently of the reply? When exactly is it triggered?"** Yes, independently. The webhook is a separate message on a separate channel.

```text
                  stripe-mock / Stripe
                 ┌─────────────────────────────────────────┐
 confirm ───────►│ 1. charge the card                      │
                 │ 2. save: pi_123 = succeeded             │
                 │    + save event "payment_intent.succeeded"
                 │ 3a. send the REPLY to the caller ───────┼──► channel 1: HTTP response
                 │ 3b. sender sends the EVENT ─────────────┼──► channel 2: POST to our webhook URL
                 └─────────────────────────────────────────┘
                      3a and 3b do not wait for each other
```

- **stripe-mock:** ORD-I1-DEC-007 decision 16. The event is saved in the same transaction as the state change, and a background sender delivers it after that commit. A delayed reply does not delay the event, so the webhook often arrives **before** the delayed reply.
- **Real Stripe:** Stripe documents events as asynchronous and not ordered. It does not promise that the webhook comes after the API response.
- **Our spike:** COM-98 did not measure this order. The design does not depend on it, because the doorbell always retrieves the current state (DEC-005 rule 5).

**"In I1, if the order is confirmed, we do not cancel, right?"** Right. A cancel after `CONFIRMED` gets `409` (DEC-004 rule 16). This is why the race matters.

### 9.3 The race, step by step

```text
 Test / shopper          Order service                 stripe-mock
 ──────────────          ─────────────                 ───────────
 Pay ──────────────────► confirm ────────────────────► charge card ✔, commit
                         (waiting for the reply…)       │ reply DELAYED (fault rule)
                                                        │
                                                        └─► webhook "payment_intent.succeeded"
                                                            sent right after the commit
                                                            (DEC-007 decision 16), NOT delayed
                         ◄───────────────────────────── webhook
                         doorbell → recover at once
                         (DEC-005 rule 6)
                         retrieve → succeeded
                         ► order CONFIRMED ✔
 Cancel ───────────────► order is CONFIRMED
                         ► 409 order-not-cancellable
                           (DEC-004 rule 16)
 ✖ Test expected 202 + refund
```

| Who wins the race | Result | Test |
| --- | --- | --- |
| The cancel arrives first | `202`, then the refund | Pass |
| The webhook arrives first | `409`, no refund | Fail |

A test that passes or fails by timing is **flaky**. F21, F22, F23, F31 (b) and F32 start from F20 (a), so they were flaky too.

### 9.4 Validation: the comment is right, and the problem is wider

Each rule that the reviewer named was checked: DEC-007 decision 16 (event after commit, independent of the reply), DEC-005 rule 6 (the webhook starts `recover` at once), and DEC-004 rule 16 (`409` after `CONFIRMED`). All three hold.

The same race also affected scenarios that the comment did not name:

| Scenario | What an early webhook breaks |
| --- | --- |
| F17, F30 | The test edits the database **after** the crash. The webhook can confirm the order first, so the edit lands on the wrong state. |
| F26 | "Expected after the crash: order not `CONFIRMED`" can be false. |
| F27 | The webhook can settle the order before the job claims it. The fault point is then never reached, and invariant 7 fails. |
| F06, F12, F25 | The outcome is still correct, but the job is not what settles the order, so the test does not prove what it claims. |

Scenarios that test webhooks on purpose (F13, F14, F15, F22, F28, F29) were already correct.

### 9.5 Is dropping the webhook good for correctness?

The product owner asked this directly. A test must not hide a real behaviour. Dropping is safe here, for two reasons.

**Reason 1: one code path.** The webhook does not settle the order. It only rings the doorbell, and then the same `recover` runs that the job runs (DEC-005).

```text
 webhook ──► doorbell ──┐
                        ├──► recover(order) ──► retrieve ──► guarded change
 job ───────────────────┘
          (same code, different trigger)
```

Dropping the webhook chooses **which trigger** starts `recover`. The logic under test does not change.

**Reason 2: the webhook paths have their own scenarios.** F13, F14, F15, F22, F28 and F29 test them on purpose. No coverage is lost.

**Improvement during the discussion: control, not "turn off".** The first proposal said "turn webhooks off". The better rule is to **control** them. The race the reviewer found is not only a test mistake. It is a **real** behaviour: in production, the webhook can confirm the order before the shopper's cancel arrives. So both orders are tested, each one forced:

| Variant | Who goes first | How the test forces it | Expected |
| --- | --- | --- | --- |
| F20 (a) | The cancel | Drop the success webhook; run the job only after the cancel is saved | `202`, then `CANCELLED (CUSTOMER_CANCELLED)` and a refund |
| F20 (b) | (no race) | `500` on confirm: no charge, so no success event | `CANCELLED (CUSTOMER_CANCELLED)`, no refund |
| F20 (c), new | The webhook | Let the webhook through; wait until the order is `CONFIRMED`; then cancel | `409 order-not-cancellable`, no refund |

**The job in JUnit.** The product owner agreed that tests run the job by an explicit step. The test profile turns off `@Scheduled`, and tests call `recoveryJob.runOnce()`. Nothing in the background can settle an order before the test is ready.

### 9.6 F20 (a) after the fix

```text
SETUP   Rule 1: payment_intent.confirm           → delay after_processing, 1 time
        Rule 2: webhook.payment_intent.succeeded → drop, 1 time        ◄── the new rule
STEP 1  Check out 1 × SKU-1.                                   reserved 1
STEP 2  Pay with pm_card_visa. stripe-mock charges, holds the reply (rule 1),
        and does not send the success event (rule 2).
        Our call times out → attempt UNKNOWN, order PAYMENT_UNKNOWN.
        Nothing can confirm the order now: no reply, no webhook,
        and the job does not run by itself.
STEP 3  Shopper cancels. A live attempt exists → save cancel_requested_at → 202.
STEP 4  Test runs the job once.
        recover → retrieve pi_123 → succeeded → cancel_requested_at is set
        → CANCELLED (CUSTOMER_CANCELLED), stock released,
          Refund record created → refund call → SUCCEEDED.
EXPECTED
  Order CANCELLED (CUSTOMER_CANCELLED) · attempt SUCCEEDED · reserved 0
  1 refund, SUCCEEDED · journal: 1 charge, 1 refund;
  rule 1 applied; rule 2 applied (event dropped)               ◄── invariant 7
```

The last line matters. The test checks that the drop rule **was applied**. If someone later breaks the scenario label mechanism, the rule does not match, the webhook gets through, and the test fails clearly. It does not pass by luck.

### 9.7 How the decision was reached

1. The reviewer found the F20 race.
2. The agent checked the three rules involved and confirmed it. The agent then searched every scenario for the same pattern: a delayed reply or a crash, with no control of the success webhook. This found F06, F12, F17, F25, F26, F27 and F30.
3. The product owner asked what "reply" means, when the webhook is sent, and whether dropping webhooks weakens the tests. Sections 9.2 and 9.5 hold the answers.
4. The first idea, "turn webhooks off", became "control the triggers" (guide section 8.1). Both real orders of F20 are tested, and webhook paths keep their own scenarios.
5. F17 is the one exception: it tests a webhook rule (DEC-005 rule 7), so it **holds** the webhook with a delay until after the database edit. It does not drop it.

## 10. Product idea: two cancellation modes

> **Date:** 2026-12-08
> **Status:** Product idea and reasoning only. **Not a requirement.** The I3 map decides it.

**Product owner.** "In a real e-commerce platform we do have an option for cancellation. In quick commerce sites, at least in India, once you place an order, you can't cancel it. On normal e-commerce sites like Amazon or Flipkart, you can cancel, because the order goes to shipping and has delivery mechanics behind it. We should add this as a cancellation feature, but not override what we already built, with some kind of feature flag to switch between two modes, because this can be a generic platform for quick commerce and normal commerce."

```text
                    Order CONFIRMED (paid)
                            │
         ┌──────────────────┴──────────────────┐
         ▼                                     ▼
 Quick-commerce mode                    Standard-commerce mode
 Packing starts in minutes,             Hours or days pass before shipping,
 so there is nothing to stop.           so there is time to stop the order.
         │                                     │
 Cancel → 409 (no cancel)               Cancel allowed until SHIPPED
 = I1 behaviour today                   → refund (automatic capture)
                                        After shipping → return flow
```

| Point | Note |
| --- | --- |
| I1 | I1 is the quick-commerce mode: a cancel after `CONFIRMED` gets `409` (ORD-I1-DEC-004 rule 16). |
| I3 | I3 can add the standard-commerce mode with Shipping, because "until shipped" needs a shipment state. |
| Money | With automatic capture (ORD-I1-DEC-001 rule 10, amended), a cancel after confirmation is a refund, which I1 already has. |
| Switch | A configuration switch selects the mode. The new mode is added beside the old one; it does not replace it. |
| Scope | Optional for the I3 map. The I3 goal stays Kafka, producers, consumers and event-driven design. |

## 11. F05 and F24: never-charged attempts and E1

> **Date:** 2026-12-08
> **Source:** a side agent's note on PR #18: "A lost first Stripe reply cancels the order. The shopper did nothing wrong, but loses the order and must start again. We never discussed it."
> **Decision:** option A. ORD-I1-DEC-004 rule 5 amended (E1 scope); guide F05 note corrected.

### 11.1 The case

Paying takes two calls: **create** (sets up the PaymentIntent, moves no money) and **confirm** (charges the card). A **never-charged** attempt is any attempt where the card was never charged:

```text
 ① CREATE PaymentIntent          ② CONFIRM (charge the card)
 ─────────────────────           ───────────────────────────
 never sent (F24)          ─┐
 reply lost (F05)           ├──► no charge ever happened ──► NOT_CHARGED
                            │
 created OK, but confirm  ──┘    confirm got 500 / 429 and Stripe did not act (F07, F08 b)
 never reached Stripe
```

DEC-005 rule 11 (COM-100) cancels such a PaymentIntent at the first clear answer. In the I1 core this also cancels the order (`PAYMENT_NOT_COMPLETED`). The shopper must check out again, and the last unit can be sold to someone else in between.

### 11.2 Is the side agent's note right?

| Claim | Verdict |
| --- | --- |
| F05 and F24 end with the order cancelled and no charge | Correct |
| The result comes from an earlier rule | Correct: DEC-005 rule 11 |
| The shopper loses the order | Correct, and the last unit can be lost too |
| "We never discussed it" | Half right: rule 11 was discussed in COM-100, its effect on F05 and F24 was not. The agent flagged it only after writing the guide. |

The guide also said "E1 does not change it". That was wrong: E1 is exactly the feature that can change it.

**Why recovery must not finish the payment itself:** it would charge at a time the shopper did not choose (the reason for DEC-005 rule 9), a real `ctoken_*` is single-use and expires, and no payment should start without the shopper clicking Pay.

**How often:** rarely. `stripe-java` already retries a lost create with the same key inside the request, so F05 needs an outage longer than all SDK retries. F24 needs a crash in a window of milliseconds.

### 11.3 The options

```text
                       Card DECLINED            Payment NOT_CHARGED (F05, F24, F07, F08 b)
                       ─────────────            ──────────────────────────────────────────
I1 core                order cancelled          order cancelled
                       → check out again        → check out again

E1 as first written    order stays open ✔       order cancelled ✖   ◄── the gap
                       → Pay again

E1 after option A      order stays open ✔       order stays open ✔
                       → Pay again              → Pay again
```

| | I1 core | When E1 is built |
| --- | --- | --- |
| **Option A (chosen)** | Order cancelled; shopper checks out again | E1 covers declined **and** never-charged attempts |
| Option B | Order stays open now: part of E1 moves into the core, for never-charged only | E1 adds only the decline case |

In both options the old PaymentIntent is still cancelled (rule 11), a new Pay makes a new attempt with a new PaymentIntent, and after `expiresAt` the order is cancelled.

**Why A.** The case is rare and nobody is charged wrongly. E1 already needs the hard parts (several attempts per order, one live attempt at a time), so building them once, in E1, is cheaper than twice.

### 11.4 Product view: is "Pay again on the same order" better for customers?

The product owner asked this. Answer: yes, clearly. Large shops (Amazon, Flipkart) show "Payment failed — retry payment" on the same order.

| | I1 core | With E1 |
| --- | --- | --- |
| What the shopper sees | "Payment did not go through" and an ended order | "Payment did not go through — Pay again" |
| Work for the shopper | Rebuild the cart and check out again | One click, or another card |
| Last unit in stock | Can be lost | Held until `expiresAt` |
| Price | Re-priced at the new checkout | The agreed price |

For a decline the gain is larger still: the natural next step is "try another card", not "start over".

**E1 design points (not decided):**
1. **A limit of attempts per order**, for example 3. Checkout pages are used to test stolen card numbers; without a limit, one order allows unlimited tries.
2. **The 10-minute hold still ends the order.** Retries happen only before `expiresAt`.
3. The shopper's message for each case (declined, not completed).

