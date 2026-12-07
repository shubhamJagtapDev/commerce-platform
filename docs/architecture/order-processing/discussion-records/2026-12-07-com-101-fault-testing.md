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

## 8. Open points

| Item | Where it goes |
| --- | --- |
| How the scenario label reaches `StripeAdapter` | COM-106 (already open in DEC-007) |
| Fault point code shape and exact places; test values for timeouts, SDK retries and the grace period | COM-106 |
| HTTP statuses for F03 and F16 | COM-105 |
| Isolated script and the `AGENTS.md` merge rule | Map fog "Seed data and local stack wiring" |
| Fixes for F31 and F32 (known gaps) | DEC-005 open points; product owner |
| Notification content for F30 | Map fog "Notifications for a cancelled or refunded order" |
