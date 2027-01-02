# stripe-mock — Spec

> **Status:** Proposed, 2026-12-23 ([COM-113](https://shubhamjagtap.atlassian.net/browse/COM-113))
> **Builds on:** [`schema.md`](schema.md), [`api.md`](api.md), [`flows.md`](flows.md), [`lld.md`](lld.md), [ORD-I1-DEC-007](../decisions/ORD-I1-DEC-007-stripe-mock.md)
> **Contract:** [`stripe-mock-control-v1.yaml`](../../../../contracts/openapi/stripe-mock-control-v1.yaml) for `/_control`. `/v1` has no contract of ours (DEC-007 decision 7).
> **Spec ticket:** [COM-138](https://shubhamjagtap.atlassian.net/browse/COM-138). It is a summary of this document
> **Build tickets:** [COM-136](https://shubhamjagtap.atlassian.net/browse/COM-136) → [COM-116](https://shubhamjagtap.atlassian.net/browse/COM-116) → [COM-121](https://shubhamjagtap.atlassian.net/browse/COM-121) → [COM-119](https://shubhamjagtap.atlassian.net/browse/COM-119)

This document says **what stripe-mock must guarantee, who builds which part, and which tests prove it**. It is the entry point for the build. It makes no new design choice. Where a detail is in another document, this one links to it.

## Contents

0. [How to read this document](#0-how-to-read-this-document)
1. [Problem statement](#1-problem-statement)
2. [Solution](#2-solution)
3. [User stories](#3-user-stories)
4. [Phases, and who writes what](#4-phases-and-who-writes-what)
5. [Scope checklist](#5-scope-checklist)
6. [Implementation decisions](#6-implementation-decisions)
7. [Testing decisions](#7-testing-decisions)
8. [Test lists](#8-test-lists)
9. [Vertical slices](#9-vertical-slices)
10. [Out of scope](#10-out-of-scope)
11. [DEC-007 map](#11-dec-007-map)
12. [Open points](#12-open-points)

## 0. How to read this document

| You … | Read |
|---|---|
| build a slice | its row in [section 9](#9-vertical-slices), its checklist in [9.7](#97-read-first-checklists), then its test rows |
| write the phase 1 tests | 7 and 8 |
| review the design | 1, 2, 4, 5, 11 |
| split the work into tickets | 4 and 9 |

`US` numbers are the user stories of section 3. `T` numbers are the tests of section 8. `C`, `A` and `L` numbers are choices of [`schema.md`](schema.md#9-choices-made-in-com-113), [`api.md`](api.md#7-choices-made-in-com-113) and [`lld.md`](lld.md#15-choices-made-in-this-session). `F` numbers are scenarios of the [fault guide](../fault-testing.md).

If two documents disagree, stop and correct them first. DEC-007 wins over all five documents. After that, `schema.md` decides tables, `api.md` decides wire replies, `flows.md` decides the order of steps, and `lld.md` decides code.

## 1. Problem statement

The order service must never charge a shopper twice, lose a payment or sell stock that it does not have. Most of the risk is at the edge with Stripe: a reply is lost, a call is slow, a webhook comes late or twice, or a refund fails after it succeeded.

We cannot prove that behaviour with the tools we have:

- **Stripe test mode** cannot send a `500` or a `429` when we ask. A lost reply there is a matter of luck. A refund takes minutes to fail. It also needs the network.
- **Stripe's own `stripe/stripe-mock`** keeps no state. It cannot decline a card, replay an idempotency key or send a webhook.
- **Stubs in each test** repeat Stripe's rules in every test, and nothing checks those copies against Stripe.

So the payment adapter ([COM-124](https://shubhamjagtap.atlassian.net/browse/COM-124)) and the recovery job ([COM-133](https://shubhamjagtap.atlassian.net/browse/COM-133)) have nothing to run against. The full reasoning is in [Why we build our own stripe-mock](../stripe-mock-why.md).

## 2. Solution

stripe-mock is a small, separate application that behaves like the part of Stripe that we use.

- The order service calls it with the real `stripe-java` SDK. Only the base URL and the key change.
- It keeps payments, charges and refunds in its own PostgreSQL database, with Stripe's states, errors and idempotency rules.
- It sends signed webhooks, and sends them again when the receiver fails.
- A test can tell it to fail in one exact way, for one order: "lose the next confirm reply of order O-42". Afterwards, the test can read what stripe-mock saw and did.

With no fault rules, it behaves like Stripe. It runs only under the `local` and `test` profiles and is never deployed.

## 3. User stories

| Actor | Who |
|---|---|
| **payment developer** | builds the order service's Stripe adapter and runs it on a laptop |
| **test author** | writes order-service tests, fault scenarios and Postman flows |
| **stripe-mock developer** | builds and maintains stripe-mock |
| **reviewer** | approves a change and must trust the evidence |

### Payments

1. As a payment developer, I want to point the real `stripe-java` SDK at a local address, so that my adapter runs the same code as with Stripe.
2. As a payment developer, I want to create a PaymentIntent with an amount, a currency and metadata, so that I can start a payment.
3. As a payment developer, I want to confirm a payment with a good test card, so that I can test a sale from start to end.
4. As a payment developer, I want a declined card to give Stripe's `402` with the decline code, so that my adapter can tell a decline from a failure.
5. As a payment developer, I want to confirm a declined payment again with a good card, so that I can test a second try.
6. As a payment developer, I want a card that needs authentication to give `requires_action`, so that I can test that answer.
7. As a payment developer, I want to read a payment by its ID, so that my recovery code can ask what happened.
8. As a payment developer, I want to cancel an open payment, so that I can test expiry and customer cancel.
9. As a payment developer, I want an error that carries the current payment when I confirm or cancel in the wrong state, so that my code can act on the real state.
10. As a payment developer, I want a confirm to fail when redirects are allowed and I send no return URL, so that I find a missing `allow_redirects=never` before Stripe does.
11. As a payment developer, I want one payment to be charged at most once, whatever calls arrive together, so that a double charge in a test is always my bug.

### Errors and requests

12. As a payment developer, I want a missing or wrong API key to give Stripe's `401`, so that I can test a bad configuration.
13. As a payment developer, I want an unknown parameter to be refused, so that a typing mistake does not pass in tests and fail at Stripe.
14. As a payment developer, I want a clear error that names stripe-mock when I use a Stripe feature that it does not have, so that I do not search for a bug in my code.
15. As a payment developer, I want an unknown ID to give Stripe's `resource_missing`, so that I can test that branch.
16. As a payment developer, I want amounts below the minimum to be refused, so that I see the same rule as at Stripe.
17. As a payment developer, I want each reply to have a request ID, so that I can match my log to the log of stripe-mock.

### Idempotency

18. As a payment developer, I want the same key and body to return the first reply again, so that a retry is safe.
19. As a payment developer, I want a replay to be marked as a replay, so that I can see it in a test.
20. As a payment developer, I want the same key with another body to be refused, so that I find a key that I use twice.
21. As a payment developer, I want a second call to get `409` while the first one still runs, so that I can test that answer.
22. As a payment developer, I want a validation error not to be saved for the key, so that I can correct the request and use the same key.
23. As a payment developer, I want a decline to be saved for the key, so that a retry cannot charge the card again.
24. As a stripe-mock developer, I want a key that was in use at a crash to work again after the restart, so that no key stays blocked.
25. As a stripe-mock developer, I want old keys to be removed after the retention time, so that they act as new keys, as at Stripe.

### Refunds

26. As a payment developer, I want to refund a payment fully or in part, so that I can test a customer cancel after payment.
27. As a payment developer, I want a refund above the remaining amount to be refused, also when two refunds arrive together, so that I can trust the total.
28. As a payment developer, I want to read one refund and list the refunds of a payment, so that my recovery code can find a refund after a lost reply.
29. As a payment developer, I want a test card whose refund first succeeds and then fails, so that I can test the case that takes minutes at Stripe.
30. As a payment developer, I want a test card whose refund stays pending for a while, so that I can test the wait.
31. As a payment developer, I want a new refund after a failed one to be refused as at Stripe, so that I do not design a retry that cannot work.

### Webhooks

32. As a payment developer, I want signed webhooks that `Webhook.constructEvent` accepts, so that my receiver runs its real check.
33. As a payment developer, I want an event for each payment and refund change that we use, so that my receiver sees what Stripe would send.
34. As a payment developer, I want a failed delivery to be sent again with the same event ID, so that I can test duplicate handling.
35. As a payment developer, I want an event only for a change that was committed, so that no webhook tells me something false.
36. As a payment developer, I want an unsent event to survive a restart, so that a restart does not change a test result.
37. As a stripe-mock developer, I want one record for each delivery try, so that I can see why a receiver got an event twice.

### Faults

38. As a test author, I want to set a fault for one order only, so that parallel tests do not disturb each other.
39. As a test author, I want to choose how many times a fault applies, so that the retry after it can succeed.
40. As a test author, I want a call to be slow before the work, so that I can test a timeout with no charge yet.
41. As a test author, I want a reply to be held after the charge, so that I can test a lost reply.
42. As a test author, I want a `500` that is saved for the key, so that I can test a payment that never succeeds with that key.
43. As a test author, I want a `429` that is not saved, so that I can test a retry that then succeeds.
44. As a test author, I want a `400` or `403` with or without a code, so that I can test a refused request and a key with no permission.
45. As a test author, I want to drop a webhook, so that the recovery job must settle the order.
46. As a test author, I want to duplicate a webhook, so that I can prove that one event has one effect.
47. As a test author, I want to delay a webhook, so that I can test events in the wrong order.
48. As a test author, I want to settle a pending refund at once, so that a test does not wait.
49. As a test author, I want to delete an idempotency key, so that I can test an expired key without a wait of 24 hours.
50. As a test author, I want to list and delete rules, so that I can end a fault in the middle of a scenario.
51. As a test author, I want to read the calls, deliveries and applied rules of one order, so that I can prove "one charge" and "the fault was really applied".

### Running and reviewing

52. As a payment developer, I want one command to start stripe-mock with the order service, so that a local payment works at once.
53. As a test author, I want stripe-mock as a container image, so that an order-service test starts its own copy.
54. As a stripe-mock developer, I want the application to refuse any profile except `local` and `test`, so that it can never run in production.
55. As a stripe-mock developer, I want the build to fail if a service depends on stripe-mock, so that test code cannot get into a service.
56. As a stripe-mock developer, I want phase 2 to add faults behind two fixed hooks, so that my phase 1 code stays as I wrote it.
57. As a reviewer, I want each copied Stripe rule to name its evidence, so that I can check it.
58. As a payment developer, I want the real time limits of `stripe-java` measured, so that the time budget of the order service rests on facts.

## 4. Phases, and who writes what

Product owner decision, 2026-12-21.

| Order | Ticket | Delivers | Production code | Tests | Label of its slices |
|---|---|---|---|---|---|
| 1 | COM-113 design | the five documents, the control contract | – | – | – |
| 2 | COM-136 scaffold | an empty application, build and script wiring, test support | Claude | Claude | `ready-for-agent` |
| 3 | COM-116 phase 1 | `/v1` payments, refunds, idempotency, event rows | **Developer, by hand** | Claude, before the code | `ready-for-human` |
| 4 | COM-121 phase 1 | webhook sender | **Developer, by hand** | Claude, before the code | `ready-for-human` |
| 5 | COM-119 phase 2 | the two hooks, fault rules, journal, control API, image, SDK times | Claude, only behind the two hooks | Claude | `ready-for-agent` |

- **Phase 1:** for each slice, Claude writes the tests first, in the developer's working tree, and does not commit them. The developer then makes them pass. Each slice is one commit with its tests and code. Each build ticket has one PR, merged with a merge commit.
- If a phase 1 test fails, Claude reports the cause. Claude changes no phase 1 test and no phase 1 production code without the developer's approval.
- **Phase 2:** the developer approved the phase 1 changes of [`lld.md`, 7.3](lld.md#73-changes-to-phase-1-code) on 2027-01-01. Any other change needs approval first, and the PR names it.
- **A design session came first in COM-119** (L30, COM-153). It fixed the phase 2 classes, the control API classes and the table for the webhook plan. The two hooks moved from COM-116 and COM-121 to COM-119 on 2026-12-30.

## 5. Scope checklist

"Seen" and "doc" have the meaning of [`api.md`, 0](api.md#0-how-to-read-this-document). The evidence for a seen rule is in [`observed-behaviour.md`](../spikes/stripe/observed-behaviour.md).

| | Item | Source | Design | Ticket |
|---|---|---|---|---|
| ☐ | Separate application, in the root `check`, secret scan and boundary script | DEC-007 1, 2 | [`lld.md`, 2](lld.md#2-packages-and-classes) | COM-136 |
| ☐ | Own database and role; one-time command for an existing volume | DEC-007 4 | [`schema.md`, 1](schema.md#1-overview) | COM-136 |
| ☐ | Profile guard; `127.0.0.1` under `local` | DEC-007 23 | [`lld.md`, 11.1](lld.md#111-start) | COM-136 |
| ☐ | Create, confirm, retrieve, cancel | DEC-007 6, endpoint table; Flows 1 and 2 | [`api.md`, 3.1–3.4](api.md#3-v1-endpoints) | COM-116 |
| ☐ | Refund create, retrieve, list | DEC-007 endpoint table; Flows 2 and 2b | [`api.md`, 3.5–3.7](api.md#35-post-v1refunds-create) | COM-116 |
| ☐ | Test cards, also the two refund cards | DEC-007 test inputs, 21 | [`api.md`, 4](api.md#4-test-payment-methods) | COM-116 |
| ☐ | Refund timers | DEC-007 refund states; Flow 2b | [`flows.md`, 7](flows.md#7-refund-timer) | COM-116 |
| ☐ | One API key, `401` | DEC-007 8; Flow 4 | [`api.md`, 2.1](api.md#21-authentication) | COM-116 |
| ☐ | Strict parameters, and an error for a feature that is not supported | A1, A2 | [`api.md`, 2.2](api.md#22-request-format) | COM-116 |
| ☐ | Error catalogue and reply headers | DEC-007 "Errors to copy", 9; Flow 4; added checks | [`api.md`, 2.4 and 2.6](api.md#26-error-body) | COM-116 |
| ☐ | Wire IDs with Stripe prefixes | DEC-007 5 | [`lld.md`, 5.5](lld.md#55-ids-and-time) | COM-116 |
| ☐ | Idempotency: claim, replay, `409`, other body, retention | DEC-007 10–13; Flow 3; added checks | [6.2](#62-idempotency) | COM-116 |
| ☐ | Scenario label | DEC-007 19, 20 | [6.4](#64-fault-rules-phase-2) | COM-116 |
| ☐ | Event row in the transaction of the change | DEC-007 15, 16; Flow 5 | [`api.md`, 5.1](api.md#51-event-body) | COM-116 |
| ☐ | `/v1` hook with no logic | COM-113 | [6.3](#63-the-two-hooks) | COM-119 |
| ☐ | Sender: signature, retries, delivery rows, restart | DEC-007 14, 16, 17; Flow 5 | [6.5](#65-webhook-sender) | COM-121 |
| ☐ | Delivery hook with no logic | COM-113 | [6.3](#63-the-two-hooks) | COM-119 |
| ☐ | Fault rules on `/v1` and on webhooks | DEC-007 18–22, action tables | [6.4](#64-fault-rules-phase-2) | COM-119 |
| ☐ | Journal with calls, deliveries, drops and objects | DEC-007 control endpoints; A10, A12 | [`api.md`, 6.4](api.md#64-journal) | COM-119 |
| ☐ | Settle a refund; delete a key; delete a scenario's rules | DEC-007 13, control endpoints | [`api.md`, 6.1](api.md#61-endpoints) | COM-119 |
| ☐ | Test image, started by order-service tests | DEC-007 3 | [order-service `lld.md`, 15](../lld.md#15-local-stack-and-scripts) | COM-119 |
| ☐ | Measured `stripe-java` time limits | order-service [`lld.md`, 8.1](../lld.md#81-provider-calls) | [8.7](#87-the-plan-to-measure-the-stripe-java-time-limits) | COM-119 |

## 6. Implementation decisions

### 6.1 Guarantees

These hold in every phase. The last column names the tests that prove each one.

| # | Guarantee | How | Tests |
|---|---|---|---|
| G1 | One PaymentIntent is charged at most once | a lock on the intent, and a unique index | T116-26, T116-33 |
| G2 | An object change, its events and its saved reply commit together, or nothing commits | one transaction | T116-25, T116-22 |
| G3 | Refunds never exceed the charge | a lock on the charge | T116-42 |
| G4 | One key runs its work once | a committed claim before the work | T116-13, T116-14 |
| G5 | A replay is equal to the first reply, byte for byte | the reply text is saved | T116-12 |
| G6 | Only a committed change is ever sent as a webhook | the sender reads committed rows only | T121-05 |
| G7 | A stop at any point loses no change, no event and no key | background work reads only the database | T116-19, T116-49, T121-11, T121-12 |
| G8 | No wait and no HTTP call runs inside a transaction | waits are in the hooks; the sender has two short transactions | T116-53, T116-54, code review |
| G9 | With no fault rule, phase 2 changes nothing | hooks with no logic, then rules by label | all phase 1 tests pass again in COM-119 |

### 6.2 Idempotency

The claim is an `idempotency_record` row with no reply. It commits **before** the work, in its own transaction ([`schema.md`, 6.1](schema.md#61-claim-an-idempotency-key-c5), [`lld.md`, 4](lld.md#4-idempotency-in-code)).

1. Check the API key, the path and the parameters. An error here takes no claim.
2. Read the scenario label.
3. Insert the claim. If the key exists, the existing row decides:

   | Existing row | Answer |
   |---|---|
   | another body | `400 idempotency_error` |
   | same body, no reply yet | `409 idempotency_key_in_use` |
   | same body, reply saved | the saved reply, marked as a replay |
   | gone, because its call just released it | insert again, at most 3 times |

4. Call `beforeProcessing`.
5. Do the work and save the reply for the key, in **one** transaction. The save must change exactly one row. If it does not, everything rolls back.
6. Call `beforeReply`, then answer.

**Which replies are saved.** The full table is [`api.md`, 2.3](api.md#23-order-of-checks-and-which-replies-are-saved-for-the-key).

| Saved for the key | Not saved: the same key runs again |
|---|---|
| `200`, `402` | `401`, unknown path, every parameter `400` |
| the state errors: wrong state, `return_url` needed, nothing left to refund, refund too large, refund after a failed refund | `404`, unknown card, refund with no successful charge |
| fault `500` | fault `429`, `400`, `403` |
| | an unexpected `500 api_error` |

**The algorithm supports all hook positions.** No transaction is open at any of them.

| Position | State of the key | A second call with the key |
|---|---|---|
| wait in `beforeProcessing` | claimed, committed | `409` |
| `Refuse`, saved | the given reply is saved | replay of that reply |
| `Refuse`, not saved | the claim is deleted | runs normally |
| wait in `beforeReply` | the reply is saved, the change is visible | replay |

At startup, before the port opens, every claim with no reply is deleted. This needs **one stripe-mock process for each database** (C5).

### 6.3 The two hooks

COM-149 and COM-152 add the hooks, each with a class that does nothing. The fault slices replace those two classes. The interfaces are fixed. They are a copy of [`lld.md`, 7](lld.md#7-the-two-hooks), which also explains each rule. A change is made in both documents.

**Around each `/v1` call (COM-149):**

```java
public interface CallHook {
    /** Before the work of a call that will be processed. The claim is committed, no transaction is open. May wait. */
    Decision beforeProcessing(StripeCall call);

    /** Before every reply, also a replay, a 409 and a 404. The change is committed, no transaction is open. May wait.
     *  The decision is null when beforeProcessing did not run. */
    void beforeReply(StripeCall call, @Nullable Decision decision, CallResult result);
}

public sealed interface Decision {
    static Decision proceed() { return new Proceed(null, Duration.ZERO); }
    record Proceed(@Nullable UUID ruleId, Duration waitBeforeReply) implements Decision {}
    record Refuse(StripeReply reply, boolean saveForKey, UUID ruleId) implements Decision {}
}

public record CallResult(int status, @Nullable String objectId, boolean replayed) {}
```

**Around each webhook send (COM-152):**

```java
public interface DeliveryHook {
    /** In the claim transaction. If the answer is false, the hook first made the event final or due later. */
    boolean shouldSend(Event event);

    /** In the record transaction, after the sender changed the event. The hook may change it again. */
    void afterSend(Event event, WebhookSendResult result);
}

/** Exactly one of status and failure is set. */
public record WebhookSendResult(@Nullable Integer status, @Nullable WebhookSendFailure failure, Instant attemptedAt) {
    public boolean delivered() { return status != null && status >= 200 && status < 300; }
}
public enum WebhookSendFailure { TIMEOUT, CONNECTION_ERROR }
```

| Rule | Reason |
|---|---|
| `beforeProcessing` runs only for a call that will be processed | A replay or a `409` must not use up a fault rule |
| `beforeReply` runs for every call that passed the parameter checks | The journal counts replays too (F05) |
| If `beforeReply` fails, the caller still gets the real reply, and the log has one `ERROR` line (L33) | The change is already committed |
| After `shouldSend` answers `false`, the sender does not touch the event | A lease would undo a `drop` or a `delay` |

### 6.4 Fault rules (phase 2)

**The label.** stripe-mock finds a rule by the scenario label of the call. For the order service it is the order ID.

| Call or event | Label |
|---|---|
| create | `metadata[scenario]`, else `metadata[order_id]` |
| confirm, retrieve, cancel | the label stored on the intent |
| refund create | the refund's `metadata[scenario]`, else the label of the intent |
| refund retrieve, refund list | the label of the refund, or of the intent |
| webhook event | the label stored on the event |

**Matching.**

- A rule matches when its label and its operation are equal to those of the call, and `remaining` is above 0.
- The oldest matching rule is used first. Each use lowers `remaining` by 1, in the same transaction that finds and locks the rule. So two calls cannot both use the last one.
- A call or event with no label never matches. There are no global rules.
- One event asks for a rule once, at its first claim.

**Each action, the hook that applies it, and the scenarios that need it.** The full list is [`flows.md`, 15](flows.md#15-fault-guide-coverage).

| Operation | Action | Hook | Effect | Scenarios |
|---|---|---|---|---|
| `/v1` | `delay before_processing` | `beforeProcessing` waits, then `Proceed` | nothing has happened yet, but it still will | F09, F33 (b) |
| `/v1` | `delay after_processing` | `beforeProcessing`: `Proceed` with the wait. `beforeReply` writes the journal, then waits | the work is done, the reply is late | F05, F06, F12, F13, F14, F20 (a), (c), (d), F21 (b), (c), F27, F28 |
| `/v1` | `error 500` | `beforeProcessing`: `Refuse`, saved | no work; the key always gives this `500` | F07, F12, F20 (b), F31 |
| `/v1` | `error 429` | `beforeProcessing`: `Refuse`, not saved | no work; the same key works later | F08, F11, F21 (a) |
| `/v1` | `error 400`, `error 403` | `beforeProcessing`: `Refuse`, not saved | no work; the given error | F34 (a), (b), (c) |
| `webhook.*` | `drop` | `shouldSend` marks the event dropped, `false` | the event is never sent | F06, F12, F14, F20 (a), F21, F22, F23, F25, F26, F27, F30, F31 (b), F32, F34 (b), (c) |
| `webhook.*` | `delay` | `shouldSend` moves the event later, `false`; then `true` | the event is late | F15, F17 |
| `webhook.*` | `duplicate` | `afterSend` makes the event due again, from the first `2xx` until all copies are sent | extra copies with the same event ID. A failed copy is not retried, and the next copy is still sent | F13 |

F23 also uses `POST /_control/refunds/{id}/settle`, which is a control call and not a rule. A decline is not a fault action: it comes from a test card (DEC-007 decision 21).

### 6.5 Webhook sender

| Guarantee | Detail |
|---|---|
| Commit before send | An event row commits with its change. The sender sees only committed rows |
| Real signature | `t=<time of this send>,v1=<HMAC-SHA256 of t + "." + body>`. `stripe-java` accepts it |
| Same bytes | Every try sends the stored body and the same event ID. Only `t` and `v1` change |
| Retries | After a reply that is not `2xx`, a timeout or a connection error: 1 s, 5 s, 25 s. After the 4th failed send, the event is `failed` |
| One row for each finished try | `webhook_delivery`: event, try number, reply status or failure |
| At least once | After a crash during a send, the lease (15 s) ends and the event is sent again. The receiver can get an event twice |
| No order between events | Two events of one transaction can arrive in either order |
| One event at a time | claim → send → record. The HTTP call is outside both transactions |

Details: [`api.md`, 5.2](api.md#52-delivery-request), [`flows.md`, 8 and 9](flows.md#8-webhook-delivery-and-retries), [`lld.md`, 10.1](lld.md#101-webhooksender-com-121).

### 6.6 Configuration, ports and profile guard

All keys, with their default values, are in [`lld.md`, 12](lld.md#12-configuration). The most important ones:

| Key or setting | Default | Note |
|---|---|---|
| port | `8084` | the order service has `8083` |
| `stripe-mock.api-key` | `sk_test_stripe_mock` | the only valid key |
| `stripe-mock.webhook.url` | `http://localhost:8083/webhooks/stripe` | a test sets its own port |
| `stripe-mock.webhook.signing-secret` | `whsec_stripe_mock_local` | the same value in the order service |
| `stripe-mock.webhook.retry-backoff` | `1s, 5s, 25s` | the length is the number of retries |
| `stripe-mock.refund.fail-delay`, `.pending-settle-delay` | `10s`, `10s` | tests set milliseconds |
| `stripe-mock.idempotency.retention` | `24h` | |

- **Profile guard (DEC-007 decision 23).** The application refuses to start unless the profile is `local` or `test`. Under `local`, it listens only on `127.0.0.1`. `/_control` has no authentication, so this guard is its protection.
- **Startup check.** The start fails if `retry-backoff` is empty, or if the webhook lease is not longer than both webhook timeouts together.
- No secret of a real Stripe account is ever used here.

## 7. Testing decisions

**A good test here** sends a real request and checks what a client, a webhook receiver or a table shows. It does not name a class of the developer. So the developer can choose the classes, and a refactoring breaks no test.

### 7.1 The test seams

There are three seams. The product owner confirmed seams 1 and 2 in the LLD session (L27, L32). Seam 3 is the same HTTP interface with no SDK.

| # | Seam | Used by | What a test knows |
|---|---|---|---|
| 1 | **HTTP, from outside.** The real `stripe-java` 31.2.0 calls stripe-mock. A test receiver gets the webhooks and checks them with `Webhook.constructEvent` | almost every test | the wire replies, the configuration keys, and the tables of `schema.md` |
| 2 | **The two hook interfaces.** A stub replaces the class that does nothing | the seven tests of L32 | the interfaces of [6.3](#63-the-two-hooks) |
| 3 | **Raw HTTP,** for a request that the SDK cannot send | no API key, an unknown path, a broken form, exact header and byte checks | the wire replies |

Seam 2 is needed, because a hook with no logic never refuses and never waits. So seam 1 cannot reach that code before the fault rules exist.

### 7.2 Rules

- **Expected results** come from DEC-007, `observed-behaviour.md` and `api.md`. A test compares a message word for word only if `api.md` marks it "seen". For a "mock" reply, it compares status, `type` and `code`.
- **Real PostgreSQL** in Testcontainers. No in-memory database.
- **Short real times,** no fake clock. A test changes configuration, for example `refund.fail-delay: 200ms` ([`lld.md`, 14](lld.md#14-what-the-code-must-allow-the-tests-to-do)).
- A test waits for a condition with a limit. It has no fixed sleep, except to prove that something does **not** happen.
- Each test uses its own label (`<name>:<UUIDv7>`), its own keys and its own objects. So tests can share one application.
- SDK retries are off, and the test JVM runs with `-Dsun.net.http.retryPost=false`. If not, one call can become two.
- No test compares the order of `metadata` keys. `jsonb` does not keep it.

### 7.3 Prior art

| Need | Copy the style of |
|---|---|
| Database variables for a container | `OrderDatabaseVariables` in the order service |
| Database behaviour on a real PostgreSQL | `PlatformDatabaseTest`, `ConnectionLimitsTest` |
| A start that must fail | `StartupCheckTest` |
| Architecture rules | `ArchitectureRulesTest` |

These are examples. A tool and a service share no code.

## 8. Test lists

"Proves" names the user story. Each list is the minimum. The ticket's acceptance criteria decide when it is done.

### 8.1 COM-136: scaffold

| # | Test | Proves |
|---|---|---|
| T136-01 | The start fails with no profile, and with `prod`. The message names the allowed profiles | US54 |
| T136-02 | The start works with `local` and with `test` | US54 |
| T136-03 | Under `local`, the server address is `127.0.0.1` | US54 |
| T136-04 | The start fails with an empty `retry-backoff`, and with a lease that is not longer than both timeouts | 6.6 |
| T136-05 | The default value of each key is the one in `lld.md`, 12 | 6.6 |
| T136-06 | Flyway runs with no tables and creates the schema `stripe_mock` | US52 |
| T136-07 | Readiness is `UP`, and only `health` is exposed | US52 |
| T136-08 | The boundary script fails when a service build names `:tools:stripe-mock`, and passes without it. Checked by hand with a temporary line | US55 |
| T136-09 | `./dev-order-service start`, `status`, `stop`, `reset` and `verify` include stripe-mock. `reset` creates an empty `stripe_mock`. Checked by hand and in CI | US52 |
| T136-10 | Smoke test: PostgreSQL container, application on a random port, `stripe-java` client and webhook receiver work together | US1 |

### 8.2 COM-116: payments and requests

| # | Test | Proves |
|---|---|---|
| T116-01 | Create gives `200`, `requires_payment_method`, every field of `api.md` 2.7, and a `pi_` ID | US2 |
| T116-02 | Retrieve gives the same object. An unknown ID gives `404 resource_missing`, `param: intent` | US7, US15 |
| T116-03 | No key, a wrong key and `Basic` each give `401` with no `code`. On an unknown path, the `401` comes first | US12 |
| T116-04 | An unknown path and a wrong method give `404` in Stripe's error form | US15 |
| T116-05 | Missing `amount` or `currency`, amount 49, a bad integer, a bad currency, metadata over its limits: the `400` of `api.md` 2.6 | US16 |
| T116-06 | An unknown parameter gives `parameter_unknown`. It is reported before a missing one | US13 |
| T116-07 | Each unsupported parameter of `api.md` 2.2 gives the message that names stripe-mock, also `confirmation_token` | US14 |
| T116-08 | A broken `%` code gives `400`. `amount` sent twice uses the last value. `₹` in metadata comes back unchanged | US2 |
| T116-09 | Every reply, also an error, has the headers of `api.md` 2.4. Each `Request-Id` is new | US17 |
| T116-10 | The label is `metadata[scenario]`, else `metadata[order_id]`, else null (read from the table) | US38 |
| T116-11 | Architecture: nothing outside `control` uses `control`, and the packages have no cycle | US56 |

### 8.3 COM-116: idempotency

| # | Test | Proves |
|---|---|---|
| T116-12 | The same key and body: equal bytes, `Idempotent-Replayed: true`, a new `Request-Id`, and `Original-Request` with the first one | US18, US19 |
| T116-13 | A key with a claim and no reply (row inserted by the test) gives `409 idempotency_key_in_use` with `Stripe-Should-Retry: true` | US21 |
| T116-14 | Eight equal creates at the same moment: one new intent. Each reply is the same `200` or a `409` | US11, US18 |
| T116-15 | The same key with another body gives `400 idempotency_error`, and the first reply stays | US20 |
| T116-16 | A parameter `400`, then a good body with the same key: `200` | US22 |
| T116-17 | A `404` on confirm is not saved: no row stays for the key | US22 |
| T116-18 | A key of 255 characters works. 256 gives `idempotency_error`. A key on a `GET` has no effect. A `POST` with no key works | US18 |
| T116-19 | A claim that is there at the start is deleted, and a saved reply stays | US24 |
| T116-20 | After the retention time, the same key makes a new intent | US25 |
| T116-21 | An unexpected error gives `500 api_error`, and the same key then runs normally. The test holds a lock on the intent row for longer than the 3 s limit | US24 |
| T116-22 | The claim is deleted while its confirm runs: `500`, no charge and no event. The test holds a lock on the intent row, deletes the claim, and releases the lock before the limit | US35 |

### 8.4 COM-116: confirm, cancel, refund, hook

| # | Test | Proves |
|---|---|---|
| T116-23 | `pm_card_visa`: `succeeded`, `amount_received`, `latest_charge`, one `succeeded` charge | US3 |
| T116-24 | A replay of the create after the confirm still shows the first body | US18 |
| T116-25 | A confirm writes one event with the keys of DEC-007 decision 15, the label, and the object as in the reply | US33, US35 |
| T116-26 | Two confirms with two keys at the same moment: one `200`, one `payment_intent_unexpected_state`, one charge | US11 |
| T116-27 | An unknown `pm_` value gives `400 resource_missing` with the intent, and is not saved for the key | US15 |
| T116-28 | A confirm with redirects allowed and no `return_url` gives `400` with no `code`. With `return_url`, it works | US10 |
| T116-29 | Each decline card gives `402` with its `decline_code`, one failed charge, `last_payment_error` and one `payment_failed` event | US4 |
| T116-30 | The same key after a decline replays the `402`. There is still one charge | US23 |
| T116-31 | A declined intent confirmed with a new key and a good card succeeds. `last_payment_error` is null | US5 |
| T116-32 | `pm_card_authenticationRequired` gives `requires_action` with `next_action`, no charge and no event | US6 |
| T116-33 | A cancel and a confirm at the same moment: one wins, the other gets a state `400`. At most one charge | US8, US11 |
| T116-34 | A cancel of an open intent, also after a decline and after `requires_action`, gives `canceled`, the time, the reason, `last_payment_error` null, and one event | US8 |
| T116-35 | Confirm on `succeeded` and `canceled`, and cancel on both: `400` with the current intent | US9 |
| T116-36 | A full refund of `pm_card_visa`: `succeeded`, one `refund.created` event, all refund fields | US26 |
| T116-37 | Two part refunds up to the full amount work. The next one gives `charge_already_refunded` | US26, US27 |
| T116-38 | A refund that is larger than the rest gives `400`, `param: amount`. With no `amount`, the rest is refunded | US27 |
| T116-39 | `amount=0` gives `parameter_invalid_integer`. An amount of 1 works | US26 |
| T116-40 | A refund with no successful charge gives `400`. The same key works after the payment | US22 |
| T116-41 | An unknown intent gives `404`: `param: id` on create, `param: payment_intent` on the list | US15 |
| T116-42 | Charge 1000, two refunds of 600 at the same moment: one `200`, one `400` | US27 |
| T116-43 | Retrieve a refund. List: newest first, `limit`, and a correct `has_more` | US28 |
| T116-44 | The refund label is its own `metadata[scenario]`, else the label of the intent | US38 |
| T116-45 | `pm_card_refundFail`: first `succeeded`, then `failed` with reason and `txn_` ID. Events `refund.updated` and `refund.failed`, with an empty `request` | US29, US33 |
| T116-46 | After it failed, a replay still shows `succeeded`. A new key gets "A previous attempt to refund charge … failed." | US31 |
| T116-47 | `pm_card_pendingRefund`: first `pending` with its reason, then `succeeded`. Event `refund.updated` | US30 |
| T116-48 | A pending refund counts in the refund total | US27 |
| T116-49 | A refund that becomes due while stripe-mock is stopped changes after the start | US29 |
| T116-50 | Stub `Refuse`, saved, on a confirm: the given reply, no change, and a replay for the same key | US42, US56 |
| T116-51 | Stub `Refuse`, not saved, on a confirm: the given reply, no change, and the same key runs again | US43, US56 |
| T116-52 | Stub `Refuse` on a `GET`: the given reply | US56 |
| T116-53 | Stub waits in `beforeProcessing`: the same key gets `409` during the wait | US40, US56 |
| T116-54 | Stub waits in `beforeReply`: the change is visible, and the same key gets the replay | US41, US56 |
| T116-55 | Stub `beforeReply` throws on a confirm: the caller still gets the real `200` | US56 |

### 8.5 COM-121: webhooks

| # | Test | Proves |
|---|---|---|
| T121-01 | A paid intent: the receiver gets `payment_intent.succeeded`, and `Webhook.constructEvent` accepts it | US32 |
| T121-02 | Each of the six event types arrives with the keys of DEC-007 decision 15 and `api_version` `2025-12-15.clover` | US33 |
| T121-03 | A `₹` in metadata arrives with a good signature | US32 |
| T121-04 | A `2xx` gives one `webhook_delivery` row with try 1, and the event is `delivered` and not sent again | US37 |
| T121-05 | **An uncommitted event is never sent.** The test inserts an event in an open transaction and waits for several sender runs: nothing arrives. After the commit, it arrives | US35 |
| T121-06 | The migration marks older events as delivered, so the first start sends none of them | US36 |
| T121-07 | The receiver answers `500` once: a second send with the same event ID and body, a new `t`, and rows 1 and 2 | US34, US37 |
| T121-08 | The receiver always fails: exactly 4 sends, waits in the order of `retry-backoff`, then `failed` | US34 |
| T121-09 | A timeout gives a row with `timeout`. A closed port gives `connection_error`. Both are retried | US34, US37 |
| T121-10 | A `302` is not followed and counts as a failure | US34 |
| T121-11 | **Restart:** an event is created, the application stops before it is sent, and a new start sends it with a good signature | US36 |
| T121-12 | An event whose lease has ended and that has no row is sent again, with the same try number | US36 |
| T121-13 | Stub `shouldSend` moves the event later and answers `false`: no send before that time, then one send | US47, US56 |

### 8.6 COM-119: faults

All phase 1 tests must also pass with the phase 2 hooks (G9).

| # | Test | Proves |
|---|---|---|
| T119-01 | Create, list and delete a rule. The list is oldest first and shows rules with `remaining` 0 | US50 |
| T119-02 | Each bad rule body gives `400 invalid-request` with the right `violations`. Delete of an unknown rule: `404` | US50 |
| T119-03 | Requests and replies match `stripe-mock-control-v1.yaml` | US50 |
| T119-04 | Each use lowers `remaining`. At 0, calls are normal. Of two rules, the oldest is used first | US39 |
| T119-05 | A rule with `times: 1` and two calls at the same moment: one gets the fault | US39 |
| T119-06 | A rule does not touch another label, or a call with no label. A replay does not use a rule | US38 |
| T119-07 | `error 500`: no change, saved, and replayed for the key | US42 |
| T119-08 | `error 429`, `400` with a code, `403` with no code: no change, and the same key works after it | US43, US44 |
| T119-09 | Each of the seven `/v1` operations can be refused | US44 |
| T119-10 | `delay before_processing`: no charge and a `409` during the wait, then the replay | US40 |
| T119-11 | `delay after_processing`: the client times out, one charge exists, the journal already has the call, and a retry gets the replay | US41, US51 |
| T119-12 | The journal lists calls in time order with key, status, replay flag and rule, also a `409` and a `404` | US51 |
| T119-13 | The journal lists the scenario's objects: "1 charge, `succeeded`" can be read directly. A label with no calls gives empty lists | US51 |
| T119-14 | `drop`: no send, and a `drop` entry with the rule | US45, US51 |
| T119-15 | `duplicate count 2`: three sends with one event ID. A copy that fails is not sent again, and the event stays delivered | US46 |
| T119-16 | `delay`: a later event arrives first. The rule is used once, also after a restart during the wait | US47 |
| T119-17 | Settle to `succeeded` and to `failed`, with the right events. A refund that is not pending: `409`. An unknown refund: `404` | US48 |
| T119-18 | Delete a key: the next call with it runs as new | US49 |
| T119-19 | Delete a scenario's rules: calls are normal, and the journal still names the rule that was applied | US50 |
| T119-20 | The image starts in Testcontainers on a random port, and a webhook reaches a receiver on the host | US53 |
| T119-21 | The order service's `test` task builds the image, and the boundary script still passes | US53, US55 |

### 8.7 The plan to measure the `stripe-java` time limits

**Question.** The order service plans with connect 2 s, and reply 5 s or 10 s. How long does a call really take before the SDK gives up?

**Setup.** `stripe-java` 31.2.0, `maxNetworkRetries` 0, `retryPost=false`, and the timeouts in `RequestOptions` of each call, as in the order service. Measure from the call to the exception with `System.nanoTime()`. Run each case 5 times. Record the smallest and the largest time, the exception class, and the number of requests that the server saw.

| Case | Server | Expected |
|---|---|---|
| M1 reply limit 5 s | stripe-mock with `delay before_processing` of 15 s, on create | about 5 s, `ApiConnectionException`, 1 request |
| M2 reply limit 10 s | the same with 30 s, on confirm | about 10 s, 1 request |
| M3 connect limit 2 s | an address that does not answer | about 2 s, 0 requests |
| M4 slow bytes | a small test server that sends one byte each second for longer than the limit | **longer** than the limit, because Java limits the silence between bytes |
| M5 closed with no reply | a small test server that closes the connection | at once, 1 request. Without `retryPost=false`: 2 requests |

**Then** write the results into the order service's [`lld.md`, 8.1](../lld.md#81-provider-calls) and [20](../lld.md#20-what-was-tested-and-what-is-open), and compare them with the worst cases of the order service (47 s in Pay, 40 s in `recover`). If a call takes clearly longer than its limit, report it to the product owner. Do not change the grace period or the lease in this ticket.

## 9. Vertical slices

This section is the input for the ticket split. Each slice becomes one **sub-task** of its build ticket. [9.6](#96-what-each-sub-task-contains) says what a sub-task holds.

**Rules for a slice**

- It delivers one behaviour from the HTTP request to the database and back. It has its own migration, code and tests.
- A person can show it with one command or one test, with no later slice.
- It adds only the tables that it needs. [`schema.md`, 8](schema.md#8-migrations) fixes the content for each ticket and only suggests the file names. So a ticket can split its content over more files. Each slice adds a new file and never changes an older one.
- The tests of a slice are written before its code.
- After each slice, all tests are green.
- A case that a later slice adds is refused until then, and never answered wrongly. Example: after 116-3, a decline card still gets the `400` for an unknown card. One exception: 116-1 ignores `Idempotency-Key`, which `stripe-java` always sends.

### 9.1 Order

```mermaid
flowchart LR
    subgraph S136["COM-136 · Claude"]
        A1["136-1<br/>safe start"] --> A2["136-2<br/>local stack"]
        A1 --> A3["136-3<br/>test support"]
    end
    subgraph S116["COM-116 · developer"]
        B1["116-1<br/>create, read"] --> B2["116-2<br/>same key"]
        B2 --> B3["116-3<br/>pay"]
        B3 --> B4["116-4<br/>decline"]
        B4 --> B5["116-5<br/>cancel"]
        B3 --> B6["116-6<br/>refund"]
        B6 --> B7["116-7<br/>refund changes later"]
    end
    subgraph S121["COM-121 · developer"]
        C1["121-1<br/>signed webhook"] --> C2["121-2<br/>retry, restart"]
    end
    subgraph S119["COM-119 · Claude"]
        D0["design session"] --> B8["116-8<br/>/v1 hook"] --> C3["121-3<br/>delivery hook"] --> D1["119-1<br/>refuse a call"] --> D2["119-2<br/>journal"] --> D3["119-3<br/>slow, lost reply"]
        D2 --> D4["119-4<br/>webhook faults"]
        D2 --> D5["119-5<br/>settle, expire key"]
        D0 --> D6["119-6<br/>image"]
        D3 --> D7["119-7<br/>SDK times"]
    end
    S136 --> S116 --> S121 --> S119
```

An arrow means "must be done first". Slices with no arrow between them can be built in any order. For one developer, the numbers are the recommended order.

### 9.2 COM-136: scaffold (Claude)

| Slice | When it is done, you can … | Contains | Tests |
|---|---|---|---|
| **136-1** The application starts only under a safe profile | start it with `test`, and see it refuse `prod` | project, root `check`, boundary rule, configuration, startup checks, threads, logs, health, empty schema | T136-01 to 08 |
| **136-2** One command runs it with the order service | run `./dev-order-service start` and get `UP` on port 8084 | database, role, script commands, one-time command for an existing volume | T136-09 |
| **136-3** A phase 1 test has all it needs | run one smoke test with `stripe-java` and a webhook receiver | PostgreSQL base, SDK client, receiver | T136-10 |

### 9.3 COM-116: `/v1` API (developer)

| Slice | When it is done, you can … | Contains | Blocked by | Tests |
|---|---|---|---|---|
| **116-1** Create and read a payment | create an intent with `stripe-java` and read it back | table `payment_intent`; API key, form, errors, headers, IDs, label; `StripeCalls` with no key handling | – | T116-01 to 11 |
| **116-2** The same key runs once | send a create twice and get the same bytes | table `idempotency_record`; claim, save, replay, release; cleanup at the start and by age | 116-1 | T116-12 to 16, 18 to 20 |
| **116-3** Pay with a good card | confirm with `pm_card_visa`, and see one charge and one event row | tables `charge` and `event`; the lock; state rules; event writer | 116-2 | T116-17, 21 to 28 |
| **116-4** A card is declined or needs action | get a `402`, then pay with another card | decline and `requires_action` branches; `last_payment_error` | 116-3 | T116-29 to 32 |
| **116-5** Cancel a payment | cancel an open intent, and see a paid one refuse it | cancel; its event; the race with a confirm | 116-4 | T116-33 to 35 |
| **116-6** Refund a payment | refund in two parts, and see the third refused | table `refund`; create, retrieve, list; the lock on the charge | 116-3 | T116-36 to 44 |
| **116-7** A refund changes later | watch a refund become `failed` by itself | the two refund cards; the timer; its events | 116-6 | T116-45 to 49 |

**Parameter tests grow with the endpoints.** T116-05 to 07 start with create in 116-1. Each later slice adds the rows for the parameters of its own endpoints.

### 9.4 COM-121: webhooks (developer)

| Slice | When it is done, you can … | Contains | Blocked by | Tests |
|---|---|---|---|---|
| **121-1** A paid order rings the webhook | pay, and see a signed event arrive | delivery columns, table `webhook_delivery`; sender with claim, send and record; signature | COM-116 | T121-01 to 06 |
| **121-2** No event is lost | answer `500` once and get it again; restart and still get it | retries, failures, final state, lease | 121-1 | T121-07 to 12 |

### 9.5 COM-119: faults (Claude)

The design session comes first and is its own sub-task (L30, COM-153). The two hooks are next. They keep their old numbers, because they moved here from COM-116 and COM-121. Each hook is its own slice, so that the change to the developer's class is one small commit.

| Slice | When it is done, you can … | Contains | Blocked by | Tests |
|---|---|---|---|---|
| **116-8** Phase 2 can stand around a call (COM-149) | run the stub tests | `CallHook`, `Decision`, `CallResult`, `NoCallHook`; the calls in `StripeCalls`; the label of each call and its log field; the COM-149 rows of [`lld.md`, 7.3](lld.md#73-changes-to-phase-1-code) | design session | T116-50 to 55 |
| **121-3** Phase 2 can stand around a send (COM-152) | run the stub test | `DeliveryHook`, `NoDeliveryHook`; the two calls in the sender; the COM-152 row of [`lld.md`, 7.3](lld.md#73-changes-to-phase-1-code) | design session | T121-13 |
| **119-1** A test makes a call fail | add a rule, and get one `429` | table `fault_rule`; the rules API; matching; the three error groups; problem replies | 116-8 | T119-01 to 09, 19 (rules) |
| **119-2** A test reads what happened | read the journal of one label | table `journal_entry`; calls, normal deliveries and objects | 119-1 | T119-12, 13, 19 (journal) |
| **119-3** A reply is slow or lost | time out, and find the charge | both delays | 119-2 | T119-10, 11 |
| **119-4** A webhook is dropped, copied or late | get one event three times | table `event_delivery_plan`; the three webhook actions; `drop` entries | 121-3, 119-2 | T119-14 to 16 |
| **119-5** A test ends a wait | settle a refund, and expire a key | the two control calls | 119-2 | T119-17, 18 |
| **119-6** An order-service test starts its own copy | run one container test | image task, root build wiring | design session | T119-20, 21 |
| **119-7** The time budget rests on facts | read the measured table | the measurement of [8.7](#87-the-plan-to-measure-the-stripe-java-time-limits) | 119-3 | M1 to M5 |

Each control slice also adds its springdoc annotations, its Postman requests and its part of the contract test (T119-03).

### 9.6 What each sub-task contains

A sub-task has the same parts as the order-processing tickets:

| Part | Content |
|---|---|
| Goal | the second column of its row above: what you can do when it is done |
| What it contains, Blocked by | its row above |
| **Read first** | its checklist in [9.7](#97-read-first-checklists), with every box and the gate |
| Acceptance criteria | the items below, and one item for each test of its row |
| Demo | the command or the test that shows the goal |

**Acceptance criteria of every sub-task**

- [ ] Every box in "Read first" is ticked, also the gate. In COM-116 and COM-121, this is done before the first production code. In COM-136 and COM-119, it is done before the PR review.
- [ ] Each test of the slice passes, and all earlier tests still pass.
- [ ] `./dev-order-service test` passes. COM-136 and COM-119 also run `./dev test`, because they change the root build.
- [ ] Each new query has a row in the [query register](../../../development/database-query-register.md).
- [ ] The diff follows the [coding standard](../../../development/java-spring-boot-coding-standards.md), and no design document is contradicted.

A sub-task is **done** only when all its acceptance criteria are ticked. A build ticket is done when all its sub-tasks are done and its own criteria are ticked.

### 9.7 Read-first checklists

Read only the named subsection, and look for the point after the dash. A later slice does not repeat what an earlier slice of the same ticket already covers, unless you need another part of it.
In a ticket, each link points to `main` on GitHub. So the COM-113 PR is merged first.

#### 136-1: The application starts only under a safe profile

Before you review the PR:

- [ ] **DEC-007** [Module, runtime and data](../decisions/ORD-I1-DEC-007-stripe-mock.md#module-runtime-and-data) — decisions 1, 2 and 4.
- [ ] **DEC-007** [Security](../decisions/ORD-I1-DEC-007-stripe-mock.md#security) — decision 23.
- [ ] **LLD** [§2.1 Package tree](lld.md#21-package-tree) — the root package, and what belongs in `platform`.
- [ ] **LLD** [§11.1 Start](lld.md#111-start) — the order of the start.
- [ ] **LLD** [§11.2 Threads](lld.md#112-threads) — why our own thread pool.
- [ ] **LLD** [§11.3 Stop](lld.md#113-stop) — the 2 s limit.
- [ ] **LLD** [§12 Configuration](lld.md#12-configuration) — every key and its default value.
- [ ] **LLD** [§13 Logs and health](lld.md#13-logs-and-health) — the log line, and `health` only.
- [ ] **Security seams** [Dev-only and test-only surfaces](../security-seams.md#dev-only-and-test-only-surfaces) — the stripe-mock row.
- [ ] **Gate:** I can explain why the profile check runs before the database starts, and why jobs need three threads of their own. Then I review.

#### 136-2: One command runs it with the order service

Before you review the PR:

- [ ] **Order-service LLD** [§15 Local stack and scripts](../lld.md#15-local-stack-and-scripts) — what each command does, and the two databases.
- [ ] **DEC-007** [Module, runtime and data](../decisions/ORD-I1-DEC-007-stripe-mock.md#module-runtime-and-data) — decision 4: the one-time command for an existing volume.
- [ ] **Schema** [§1 Overview](schema.md#1-overview) — one database, one role, one schema.
- [ ] **LLD** [§12 Configuration](lld.md#12-configuration) — the datasource, and the names of the variables.
- [ ] **Gate:** I can say what `reset` deletes, and what it does not delete. Then I review.

#### 136-3: A phase 1 test has all it needs

Before you review the PR:

- [ ] **Spec** [§7.1 The test seams](#71-the-test-seams) — the three seams.
- [ ] **Spec** [§7.2 Rules](#72-rules) — the rules for every test.
- [ ] **LLD** [§14 What the code must allow the tests to do](lld.md#14-what-the-code-must-allow-the-tests-to-do) — the keys that a test changes.
- [ ] **Spike** [Java SDK 31.2.0](../spikes/stripe/observed-behaviour.md#java-sdk-3120) — the SDK's exceptions and its default times.
- [ ] **Order-service LLD** [Who repeats a call, and why also after a `429`](../lld.md#who-repeats-a-call-and-why-also-after-a-429) — why `retryPost=false` is necessary.
- [ ] **Gate:** I can name the three test seams, and what a test may know at each one. Then I review.

#### 116-1: Create and read a payment

Before you write the code:

- [ ] **DEC-007** [`/v1` API: copy Stripe exactly](../decisions/ORD-I1-DEC-007-stripe-mock.md#v1-api-copy-stripe-exactly) — decisions 6 to 9, and the field lists.
- [ ] **API** [§2.1 Authentication](api.md#21-authentication) — both `401` cases.
- [ ] **API** [§2.2 Request format](api.md#22-request-format) — unknown parameters (A1), and features that we do not have (A2).
- [ ] **API** [§2.3 Order of checks, and which replies are saved for the key](api.md#23-order-of-checks-and-which-replies-are-saved-for-the-key) — steps 1 to 3 only.
- [ ] **API** [§2.4 Reply headers](api.md#24-reply-headers) — the headers of every reply.
- [ ] **API** [§2.6 Error body](api.md#26-error-body) — the error body, and the catalogue rows for "any" and "create".
- [ ] **API** [§2.7 Objects](api.md#27-objects) — the PaymentIntent fields and their order.
- [ ] **API** [§3.1 `POST /v1/payment_intents` (create)](api.md#31-post-v1payment_intents-create) — the parameters, and the three cases.
- [ ] **API** [§3.3 `GET /v1/payment_intents/{id}`](api.md#33-get-v1payment_intentsid) — the one error.
- [ ] **Schema** [§2.1 COM-116: objects, idempotency and event rows](schema.md#21-com-116-objects-idempotency-and-event-rows) — the `payment_intent` table and the label column only.
- [ ] **Schema** [§3 Reply fields with no column](schema.md#3-reply-fields-with-no-column) — which fields have no column.
- [ ] **Schema** [§8 Migrations](schema.md#8-migrations) — which ticket owns which table; one new file for each slice.
- [ ] **Flows** [§2 Create](flows.md#2-create) — what a create writes.
- [ ] **LLD** [§2.1 Package tree](lld.md#21-package-tree) — which class goes in which package.
- [ ] **LLD** [§2.2 Who may use whom](lld.md#22-who-may-use-whom) — why `stripeapi` gets the label from the controller.
- [ ] **LLD** [§3.1 Filter, form and controller](lld.md#31-filter-form-and-controller) — filter, form, controller, label.
- [ ] **LLD** [§3.5 Errors outside `StripeCalls`](lld.md#35-errors-outside-stripecalls) — the `404` for a wrong method, and a broken form.
- [ ] **LLD** [§3.6 One place makes the HTTP response](lld.md#36-one-place-makes-the-http-response) — why only `StripeReplies` sets the headers.
- [ ] **LLD** [§5.5 IDs and time](lld.md#55-ids-and-time) — IDs, and times in microseconds.
- [ ] **LLD** [§6.1 From object to text](lld.md#61-from-object-to-text) — one JSON text.
- [ ] **LLD** [§6.2 JSON rules](lld.md#62-json-rules) — empty fields: `null` in an object, left out in an error.
- [ ] **LLD** [§8.1 Rules](lld.md#81-rules) — when to use `persist`.
- [ ] **LLD** [§8.2 Mapping traps](lld.md#82-mapping-traps) — the traps of `payment_intent`.
- [ ] **Spike** [Flow 1: create and confirm](../spikes/stripe/observed-behaviour.md#flow-1-create-and-confirm) — the create rows.
- [ ] **Spike** [Flow 4: errors](../spikes/stripe/observed-behaviour.md#flow-4-errors) — the real errors.
- [ ] **PostgreSQL concepts** [§4 Generated columns](../postgres-concepts.md#4-generated-columns) — why PostgreSQL computes the label.
- [ ] **Coding standard** [§7 HTTP API standards](../../../development/java-spring-boot-coding-standards.md#7-http-api-standards) — DEC-007 decision 6 is a recorded exception to it.
- [ ] **Gate:** I can walk one create from the filter to the reply, and say for each check which error it gives and in which order. Then I start.

#### 116-2: The same key runs once

Before you write the code:

- [ ] **Spec** [§6.2 Idempotency](#62-idempotency) — the algorithm, step by step.
- [ ] **DEC-007** [Idempotency](../decisions/ORD-I1-DEC-007-stripe-mock.md#idempotency) — decisions 10 to 13.
- [ ] **API** [§2.3 Order of checks, and which replies are saved for the key](api.md#23-order-of-checks-and-which-replies-are-saved-for-the-key) — which replies are saved for the key.
- [ ] **API** [§2.5 Idempotency](api.md#25-idempotency) — the request hash, and the replay headers.
- [ ] **Schema** [§2.1 COM-116: objects, idempotency and event rows](schema.md#21-com-116-objects-idempotency-and-event-rows) — the `idempotency_record` table only.
- [ ] **Schema** [§6.1 Claim an idempotency key (C5)](schema.md#61-claim-an-idempotency-key-c5) — the claim, and what each existing row means.
- [ ] **Schema** [§6.7 Startup: remove claims left by a stop](schema.md#67-startup-remove-claims-left-by-a-stop) — why the delete is safe.
- [ ] **Schema** [§7 Retention and cleanup](schema.md#7-retention-and-cleanup) — the bounded delete.
- [ ] **Flows** [§5 Same key again: replay, busy, other body](flows.md#5-same-key-again-replay-busy-other-body) — replay, `409` and other body.
- [ ] **Flows** [§9 Stop and restart](flows.md#9-stop-and-restart) — the first two rows.
- [ ] **Flows** [§10 Retention cleanup](flows.md#10-retention-cleanup) — why a live claim is never deleted.
- [ ] **LLD** [§3.2 `StripeCalls`](lld.md#32-stripecalls) — the order of the steps. The hook calls come in COM-119.
- [ ] **LLD** [§3.3 Return to commit, throw to undo](lld.md#33-return-to-commit-throw-to-undo) — which replies are saved, and which delete the claim.
- [ ] **LLD** [§3.4 Unexpected errors (L10)](lld.md#34-unexpected-errors-l10) — what happens to the claim after an unexpected error.
- [ ] **LLD** [§4 Idempotency in code](lld.md#4-idempotency-in-code) — the claim in code, and why not `persist`.
- [ ] **LLD** [§9 Transactions](lld.md#9-transactions) — which transaction holds what.
- [ ] **LLD** [§10.3 `IdempotencyRetentionCleanupJob` (COM-116)](lld.md#103-idempotencyretentioncleanupjob-com-116) — when a run stops.
- [ ] **LLD** [§11.1 Start](lld.md#111-start) — why the startup cleanup is not an `ApplicationRunner`.
- [ ] **Spike** [Flow 3: idempotency](../spikes/stripe/observed-behaviour.md#flow-3-idempotency) — what real Stripe did.
- [ ] **PostgreSQL concepts** [§6 INSERT … ON CONFLICT](../postgres-concepts.md#6-insert--on-conflict) — `ON CONFLICT DO NOTHING`.
- [ ] **PostgreSQL concepts** [§17 Bounded batch deletes](../postgres-concepts.md#17-bounded-batch-deletes) — why deletes run in batches.
- [ ] **Coding standard** [§6.3 Transactions](../../../development/java-spring-boot-coding-standards.md#63-transactions) — transactions and proxies.
- [ ] **Gate:** I can explain what stripe-mock saves for a key, when a replay returns it, and why the claim commits before the work. Then I start.

#### 116-3: Pay with a good card

Before you write the code:

- [ ] **Flows** [§1 Confirm, step by step](flows.md#1-confirm-step-by-step) — the full path and the table of rows. The webhook steps come in COM-121.
- [ ] **API** [§3.2 `POST /v1/payment_intents/{id}/confirm`](api.md#32-post-v1payment_intentsidconfirm) — the six checks and their order.
- [ ] **API** [§4 Test payment methods](api.md#4-test-payment-methods) — the `pm_card_visa` row.
- [ ] **API** [§5.1 Event body](api.md#51-event-body) — the event body, and which cause writes which event.
- [ ] **Schema** [§2.1 COM-116: objects, idempotency and event rows](schema.md#21-com-116-objects-idempotency-and-event-rows) — the `charge` and `event` tables, and the latest-charge foreign key.
- [ ] **Schema** [§4 Invariants and the constraints that protect them](schema.md#4-invariants-and-the-constraints-that-protect-them) — the rules for "charged at most once".
- [ ] **Schema** [§6.2 The processing transaction](schema.md#62-the-processing-transaction) — the processing transaction.
- [ ] **LLD** [§3.3 Return to commit, throw to undo](lld.md#33-return-to-commit-throw-to-undo) — what is saved and what is undone.
- [ ] **LLD** [§5.1 Confirm, as the pattern for the others](lld.md#51-confirm-as-the-pattern-for-the-others) — confirm, the pattern for the other use cases.
- [ ] **LLD** [§5.2 State rules on the entities](lld.md#52-state-rules-on-the-entities) — state rules on the entities.
- [ ] **LLD** [§5.4 `TestCard`](lld.md#54-testcard) — the test card enum.
- [ ] **LLD** [§6.1 From object to text](lld.md#61-from-object-to-text) — the event holds the object, not the text.
- [ ] **LLD** [§6.3 `EventWriter` and `EventCaller`](lld.md#63-eventwriter-and-eventcaller) — the event writer, and why it needs an open transaction.
- [ ] **LLD** [§8.3 Locks](lld.md#83-locks) — locks, and the lock order.
- [ ] **Spike** [Flow 1: create and confirm](../spikes/stripe/observed-behaviour.md#flow-1-create-and-confirm) — the confirm rows.
- [ ] **Spike** [Added checks (COM-113, 2026-12-22)](../spikes/stripe/observed-behaviour.md#added-checks-com-113-2026-12-22) — which confirm errors Stripe saves.
- [ ] **PostgreSQL concepts** [§11 Row lock modes](../postgres-concepts.md#11-row-lock-modes) — what a row lock blocks.
- [ ] **PostgreSQL concepts** [§2 Foreign keys and the locks they take](../postgres-concepts.md#2-foreign-keys-and-the-locks-they-take) — the locks of a foreign key.
- [ ] **Gate:** I can say what each row looks like before and after the commit, and why the lock comes first. Then I start.

#### 116-4: A card is declined or needs action

Before you write the code:

- [ ] **Flows** [§3 Decline, then confirm again](flows.md#3-decline-then-confirm-again) — decline, then a second confirm.
- [ ] **API** [§4 Test payment methods](api.md#4-test-payment-methods) — the three decline rows and `pm_card_authenticationRequired`.
- [ ] **API** [§2.6 Error body](api.md#26-error-body) — the two `402` rows.
- [ ] **API** [§2.7 Objects](api.md#27-objects) — `last_payment_error` and `next_action`.
- [ ] **Schema** [§3 Reply fields with no column](schema.md#3-reply-fields-with-no-column) — the rule for `last_payment_error`.
- [ ] **Schema** [§2.1 COM-116: objects, idempotency and event rows](schema.md#21-com-116-objects-idempotency-and-event-rows) — the two decline columns of `charge`.
- [ ] **LLD** [§3.3 Return to commit, throw to undo](lld.md#33-return-to-commit-throw-to-undo) — why a `402` must commit.
- [ ] **LLD** [§5.1 Confirm, as the pattern for the others](lld.md#51-confirm-as-the-pattern-for-the-others) — the `decline` method.
- [ ] **LLD** [§5.2 State rules on the entities](lld.md#52-state-rules-on-the-entities) — `decline` and `requireAction`.
- [ ] **Spike** [Flow 1: create and confirm](../spikes/stripe/observed-behaviour.md#flow-1-create-and-confirm) — the decline rows.
- [ ] **Gate:** I can explain why a decline returns a reply and does not throw, and where `last_payment_error` comes from. Then I start.

#### 116-5: Cancel a payment

Before you write the code:

- [ ] **Flows** [§4 Cancel](flows.md#4-cancel) — both cases, and the race.
- [ ] **API** [§3.4 `POST /v1/payment_intents/{id}/cancel`](api.md#34-post-v1payment_intentsidcancel) — the parameter and the three cases.
- [ ] **DEC-007** [`/v1` API: copy Stripe exactly](../decisions/ORD-I1-DEC-007-stripe-mock.md#v1-api-copy-stripe-exactly) — the PaymentIntent state diagram.
- [ ] **Schema** [§2.1 COM-116: objects, idempotency and event rows](schema.md#21-com-116-objects-idempotency-and-event-rows) — the cancel fields and their two rules.
- [ ] **LLD** [§5.1 Confirm, as the pattern for the others](lld.md#51-confirm-as-the-pattern-for-the-others) — the `CancelPaymentIntent` row.
- [ ] **LLD** [§5.2 State rules on the entities](lld.md#52-state-rules-on-the-entities) — `canCancel` and `cancel`.
- [ ] **Spike** [Flow 2: cancel and refund](../spikes/stripe/observed-behaviour.md#flow-2-cancel-and-refund) — the cancel rows.
- [ ] **Spike** [Added checks (COM-113, 2026-12-21)](../spikes/stripe/observed-behaviour.md#added-checks-com-113-2026-12-21) — `last_payment_error` after a cancel.
- [ ] **Gate:** I can say what each call gets when a cancel and a confirm arrive together. Then I start.

#### 116-6: Refund a payment

Before you write the code:

- [ ] **Flows** [§6 Refund create](flows.md#6-refund-create) — the steps, and the example with two refunds.
- [ ] **API** [§3.5 `POST /v1/refunds` (create)](api.md#35-post-v1refunds-create) — the eight checks and their order.
- [ ] **API** [§3.6 `GET /v1/refunds/{id}`](api.md#36-get-v1refundsid) — the one error.
- [ ] **API** [§3.7 `GET /v1/refunds?payment_intent=…` (list)](api.md#37-get-v1refundspayment_intent-list) — list and `has_more`.
- [ ] **API** [§2.7 Objects](api.md#27-objects) — the Refund and List objects.
- [ ] **Schema** [§2.1 COM-116: objects, idempotency and event rows](schema.md#21-com-116-objects-idempotency-and-event-rows) — the `refund` table.
- [ ] **Schema** [§6.3 Refund create: total limit and earlier failures (C4)](schema.md#63-refund-create-total-limit-and-earlier-failures-c4) — the lock and the sum.
- [ ] **LLD** [§5.3 Refund create](lld.md#53-refund-create) — the five steps.
- [ ] **LLD** [§5.1 Confirm, as the pattern for the others](lld.md#51-confirm-as-the-pattern-for-the-others) — the `ListRefunds` row.
- [ ] **LLD** [§3.1 Filter, form and controller](lld.md#31-filter-form-and-controller) — the label rows for refunds.
- [ ] **Spike** [Flow 2: cancel and refund](../spikes/stripe/observed-behaviour.md#flow-2-cancel-and-refund) — the refund rows.
- [ ] **Spike** [Added checks (COM-113, 2026-12-22)](../spikes/stripe/observed-behaviour.md#added-checks-com-113-2026-12-22) — the corrected refund rules.
- [ ] **PostgreSQL concepts** [§10 READ COMMITTED and guarded updates](../postgres-concepts.md#10-read-committed-and-guarded-updates) — what a waiting transaction sees after the lock.
- [ ] **Gate:** I can explain why two refunds of 600 on a charge of 1000 cannot both succeed, and which refund errors are saved for the key. Then I start.

#### 116-7: A refund changes later

Before you write the code:

- [ ] **Flows** [§7 Refund timer](flows.md#7-refund-timer) — both changes, and the example with a restart.
- [ ] **Flows** [§9 Stop and restart](flows.md#9-stop-and-restart) — the last row of the first table.
- [ ] **API** [§4 Test payment methods](api.md#4-test-payment-methods) — the two refund cards.
- [ ] **API** [§5.1 Event body](api.md#51-event-body) — the two timer rows, and the empty `request`.
- [ ] **DEC-007** [`/v1` API: copy Stripe exactly](../decisions/ORD-I1-DEC-007-stripe-mock.md#v1-api-copy-stripe-exactly) — the refund state diagram.
- [ ] **Schema** [§2.1 COM-116: objects, idempotency and event rows](schema.md#21-com-116-objects-idempotency-and-event-rows) — `auto_change_at` and its rule by status.
- [ ] **Schema** [§6.4 Refund timer claim (C8)](schema.md#64-refund-timer-claim-c8) — the timer claim.
- [ ] **LLD** [§5.2 State rules on the entities](lld.md#52-state-rules-on-the-entities) — `settle` and `fail`.
- [ ] **LLD** [§10.2 `RefundStatusChangeJob` (COM-116)](lld.md#102-refundstatuschangejob-com-116) — the timer.
- [ ] **LLD** [§11.2 Threads](lld.md#112-threads) — the job threads.
- [ ] **Spike** [Flow 2b: refund that fails (2025-12-15.clover)](../spikes/stripe/observed-behaviour.md#flow-2b-refund-that-fails-2025-12-15clover) — what real Stripe did.
- [ ] **PostgreSQL concepts** [§12 SKIP LOCKED leases](../postgres-concepts.md#12-skip-locked-leases) — `SKIP LOCKED`.
- [ ] **Gate:** I can explain why a restart loses no refund change, and why a replay still says `succeeded`. Then I start.

#### 121-1: A paid order rings the webhook

Before you write the code:

- [ ] **Spec** [§6.5 Webhook sender](#65-webhook-sender) — all guarantees of the sender.
- [ ] **DEC-007** [Webhooks](../decisions/ORD-I1-DEC-007-stripe-mock.md#webhooks) — decisions 14 to 17.
- [ ] **API** [§5.1 Event body](api.md#51-event-body) — the event body.
- [ ] **API** [§5.2 Delivery request](api.md#52-delivery-request) — the request, and how to sign it.
- [ ] **Schema** [§2.2 COM-121: webhook delivery](schema.md#22-com-121-webhook-delivery) — the new columns and the new table.
- [ ] **Schema** [§6.5 Webhook sender claim (C7)](schema.md#65-webhook-sender-claim-c7) — claim, send, record.
- [ ] **Schema** [§8 Migrations](schema.md#8-migrations) — the V005 row: older events must not be sent.
- [ ] **Flows** [§1 Confirm, step by step](flows.md#1-confirm-step-by-step) — steps 12 to 15.
- [ ] **Flows** [§8 Webhook delivery and retries](flows.md#8-webhook-delivery-and-retries) — the normal path, and "an event that never committed".
- [ ] **LLD** [§10.1 `WebhookSender` (COM-121)](lld.md#101-webhooksender-com-121) — the loop, the client and the three times.
- [ ] **LLD** [§5.2 State rules on the entities](lld.md#52-state-rules-on-the-entities) — the `Event` rows.
- [ ] **LLD** [§6.3 `EventWriter` and `EventCaller`](lld.md#63-eventwriter-and-eventcaller) — the one line that this ticket adds.
- [ ] **LLD** [§8.2 Mapping traps](lld.md#82-mapping-traps) — `reply_status` was not tested: check it first.
- [ ] **LLD** [§8.3 Locks](lld.md#83-locks) — `lockDue`.
- [ ] **LLD** [§9 Transactions](lld.md#9-transactions) — the two sender transactions.
- [ ] **Spike** [Flow 5: webhooks (stripe listen)](../spikes/stripe/observed-behaviour.md#flow-5-webhooks-stripe-listen) — the signature.
- [ ] **Order-service API** [§3.7 `POST /webhooks/stripe`](../api.md#37-post-webhooksstripe) — how our receiver checks it.
- [ ] **Security seams** [Data and secrets](../security-seams.md#data-and-secrets) — the signing secret.
- [ ] **PostgreSQL concepts** [§12 SKIP LOCKED leases](../postgres-concepts.md#12-skip-locked-leases) — leases.
- [ ] **Coding standard** [§11 Resilience and asynchronous work](../../../development/java-spring-boot-coding-standards.md#11-resilience-and-asynchronous-work) — timeouts and retries.
- [ ] **Gate:** I can explain why the HTTP call is between two transactions, and why an event that did not commit is never sent. Then I start.

#### 121-2: No event is lost

Before you write the code:

- [ ] **Flows** [§8 Webhook delivery and retries](flows.md#8-webhook-delivery-and-retries) — the retries, and the table of results.
- [ ] **Flows** [§9 Stop and restart](flows.md#9-stop-and-restart) — row 3, and the restart test.
- [ ] **API** [§5.2 Delivery request](api.md#52-delivery-request) — timeout and retries.
- [ ] **Schema** [§2.2 COM-121: webhook delivery](schema.md#22-com-121-webhook-delivery) — the three uses of `next_attempt_at`, and `try_number`.
- [ ] **Schema** [§6.5 Webhook sender claim (C7)](schema.md#65-webhook-sender-claim-c7) — the lease check in step 3.
- [ ] **LLD** [§10.1 `WebhookSender` (COM-121)](lld.md#101-webhooksender-com-121) — the table of results, and the exceptions of the client.
- [ ] **LLD** [§11.3 Stop](lld.md#113-stop) — what a stop cuts.
- [ ] **LLD** [§14 What the code must allow the tests to do](lld.md#14-what-the-code-must-allow-the-tests-to-do) — the keys for fast retries and for the restart test.
- [ ] **Gate:** I can explain what the database holds when stripe-mock stops during a send, and what happens after the start. Then I start.

#### COM-119: Design session

Before the session:

- [ ] **LLD** [§7 The two hooks](lld.md#7-the-two-hooks) — both hooks.
- [ ] **LLD** [§17 Open points](lld.md#17-open-points) — the open points of phase 2.
- [ ] **Schema** [§2.3 COM-119: fault rules and journal](schema.md#23-com-119-fault-rules-and-journal) — the state of the webhook plan.
- [ ] **Flows** [§11 Phase 2: the `/v1` hook positions](flows.md#11-phase-2-the-v1-hook-positions) — the `/v1` hook positions.
- [ ] **Flows** [§12 Phase 2: the delivery plan](flows.md#12-phase-2-the-delivery-plan) — the delivery plan.
- [ ] **API** [§6 Control API](api.md#6-control-api) — the control API.
- [ ] **Gate:** I can name every phase 2 class that touches my code, and it does so only through the two hooks. Then I start the session.

#### 116-8: Phase 2 can stand around a call

Before you review the PR:

- [ ] **Spec** [§6.3 The two hooks](#63-the-two-hooks) — the interfaces, and the four rules.
- [ ] **Spec** [§6.2 Idempotency](#62-idempotency) — the table of hook positions.
- [ ] **LLD** [§7.1 `CallHook`: around each `/v1` call](lld.md#71-callhook-around-each-v1-call) — which calls reach which method, and the object ID.
- [ ] **LLD** [§7.3 Changes to phase 1 code](lld.md#73-changes-to-phase-1-code) — the COM-149 rows.
- [ ] **LLD** [§3.2 `StripeCalls`](lld.md#32-stripecalls) — `refuse`, `answer`, and a hook that fails.
- [ ] **LLD** [§14 What the code must allow the tests to do](lld.md#14-what-the-code-must-allow-the-tests-to-do) — the six stub tests of `/v1`.
- [ ] **LLD** [§3.1 Filter, form and controller](lld.md#31-filter-form-and-controller) — where the label of each operation comes from.
- [ ] **LLD** [§13 Logs and health](lld.md#13-logs-and-health) — the log field `label`, and how it gets into the line of the call.
- [ ] **Flows** [§11 Phase 2: the `/v1` hook positions](flows.md#11-phase-2-the-v1-hook-positions) — what phase 2 does at each position.
- [ ] **Schema** [§6.1 Claim an idempotency key (C5)](schema.md#61-claim-an-idempotency-key-c5) — what the table holds at each position.
- [ ] **Gate:** I can show where the hook positions are in the code, and what a second call with the same key gets at each one. Then I review.

#### 121-3: Phase 2 can stand around a send

Before you review the PR:

- [ ] **Spec** [§6.3 The two hooks](#63-the-two-hooks) — the interface and its rules.
- [ ] **LLD** [§7.2 `DeliveryHook`: around each webhook send](lld.md#72-deliveryhook-around-each-webhook-send) — what each method may do.
- [ ] **LLD** [§7.3 Changes to phase 1 code](lld.md#73-changes-to-phase-1-code) — the COM-152 row.
- [ ] **LLD** [§10.1 `WebhookSender` (COM-121)](lld.md#101-webhooksender-com-121) — `claimNext` and `record`.
- [ ] **LLD** [§14 What the code must allow the tests to do](lld.md#14-what-the-code-must-allow-the-tests-to-do) — the last stub test.
- [ ] **Flows** [§12 Phase 2: the delivery plan](flows.md#12-phase-2-the-delivery-plan) — what phase 2 does with it.
- [ ] **Gate:** I can show where the delivery hook is in the sender, and why the sender must not touch the event after `false`. Then I review.

#### 119-1: A test makes a call fail

Before you review the PR:

- [ ] **Spec** [§6.4 Fault rules (phase 2)](#64-fault-rules-phase-2) — label, matching and actions.
- [ ] **DEC-007** [Control API: fault rules and scenarios](../decisions/ORD-I1-DEC-007-stripe-mock.md#control-api-fault-rules-and-scenarios) — decisions 18 to 22, and the rule shape.
- [ ] **API** [§6.1 Endpoints](api.md#61-endpoints) — the three rule endpoints.
- [ ] **API** [§6.2 Rule body](api.md#62-rule-body) — the rule body.
- [ ] **API** [§6.3 Problems](api.md#63-problems) — problems.
- [ ] **Schema** [§2.3 COM-119: fault rules and journal](schema.md#23-com-119-fault-rules-and-journal) — the `fault_rule` table.
- [ ] **Schema** [§6.6 Fault rule match (COM-119)](schema.md#66-fault-rule-match-com-119) — the match statement.
- [ ] **Flows** [§11 Phase 2: the `/v1` hook positions](flows.md#11-phase-2-the-v1-hook-positions) — the `error` rows.
- [ ] **Flows** [§13 Phase 2: rule match and label](flows.md#13-phase-2-rule-match-and-label) — match and label.
- [ ] **Fault guide** [F08-confirm-429](../fault-testing.md#f08-confirm-429) — the setup.
- [ ] **Fault guide** [F34-create-refused](../fault-testing.md#f34-create-refused) — the setups.
- [ ] **Gate:** I can say which errors are saved for the key, and why two calls cannot use the last rule together. Then I review.

#### 119-2: A test reads what happened

Before you review the PR:

- [ ] **API** [§6.4 Journal](api.md#64-journal) — entries and objects.
- [ ] **Schema** [§2.3 COM-119: fault rules and journal](schema.md#23-com-119-fault-rules-and-journal) — the `journal_entry` table.
- [ ] **Flows** [§11 Phase 2: the `/v1` hook positions](flows.md#11-phase-2-the-v1-hook-positions) — "The journal" below the table.
- [ ] **LLD** [§7.1 `CallHook`: around each `/v1` call](lld.md#71-callhook-around-each-v1-call) — the object ID, and calls that reach `beforeReply`.
- [ ] **Fault guide** [§8.1 Trigger control: webhooks and the job](../fault-testing.md#81-trigger-control-webhooks-and-the-job) — rule 5.
- [ ] **Gate:** I can say when a journal row is written, and why it commits before a held reply. Then I review.

#### 119-3: A reply is slow or lost

Before you review the PR:

- [ ] **DEC-007** [Control API: fault rules and scenarios](../decisions/ORD-I1-DEC-007-stripe-mock.md#control-api-fault-rules-and-scenarios) — the two `delay` rows.
- [ ] **Flows** [§11 Phase 2: the `/v1` hook positions](flows.md#11-phase-2-the-v1-hook-positions) — both waits.
- [ ] **Spec** [§6.2 Idempotency](#62-idempotency) — the table of hook positions.
- [ ] **Fault guide** [F06-lost-confirm-reply](../fault-testing.md#f06-lost-confirm-reply) — the setup.
- [ ] **Fault guide** [F09-slow-provider](../fault-testing.md#f09-slow-provider) — the setup.
- [ ] **Gate:** I can explain the difference between the two delays: is the card charged when the client gives up? Then I review.

#### 119-4: A webhook is dropped, copied or late

Before you review the PR:

- [ ] **Flows** [§12 Phase 2: the delivery plan](flows.md#12-phase-2-the-delivery-plan) — the four plans.
- [ ] **Schema** [§2.3 COM-119: fault rules and journal](schema.md#23-com-119-fault-rules-and-journal) — the table for the plan.
- [ ] **LLD** [§7.2 `DeliveryHook`: around each webhook send](lld.md#72-deliveryhook-around-each-webhook-send) — which method applies which action.
- [ ] **API** [§6.4 Journal](api.md#64-journal) — the `drop` entry.
- [ ] **Fault guide** [§8.1 Trigger control: webhooks and the job](../fault-testing.md#81-trigger-control-webhooks-and-the-job) — rules 2 and 5.
- [ ] **Fault guide** [F13-duplicate-webhook](../fault-testing.md#f13-duplicate-webhook) — the setup.
- [ ] **Fault guide** [F15-late-webhook](../fault-testing.md#f15-late-webhook) — the setup.
- [ ] **Gate:** I can explain why a rule is asked once for each event, also after a restart. Then I review.

#### 119-5: A test ends a wait

Before you review the PR:

- [ ] **Flows** [§14 Phase 2: settle a refund](flows.md#14-phase-2-settle-a-refund) — the steps.
- [ ] **API** [§6.1 Endpoints](api.md#61-endpoints) — the settle and key endpoints.
- [ ] **API** [§6.3 Problems](api.md#63-problems) — `404` and `409`.
- [ ] **Schema** [§2.1 COM-116: objects, idempotency and event rows](schema.md#21-com-116-objects-idempotency-and-event-rows) — `auto_change_at`.
- [ ] **Fault guide** [F23-pending-refund-settles](../fault-testing.md#f23-pending-refund-settles) — how a test uses it.
- [ ] **Gate:** I can explain why the refund timer cannot change a refund after a settle call. Then I review.

#### 119-6: An order-service test starts its own copy

Before you review the PR:

- [ ] **DEC-007** [Module, runtime and data](../decisions/ORD-I1-DEC-007-stripe-mock.md#module-runtime-and-data) — decision 3.
- [ ] **DEC-007** [Security](../decisions/ORD-I1-DEC-007-stripe-mock.md#security) — the address inside a container.
- [ ] **Order-service LLD** [§13.5 Shared test helpers](../lld.md#135-shared-test-helpers) — `StripeMockContainer`, and the webhook port.
- [ ] **Order-service LLD** [§15 Local stack and scripts](../lld.md#15-local-stack-and-scripts) — "stripe-mock image for JUnit".
- [ ] **LLD** [§13 Logs and health](lld.md#13-logs-and-health) — the readiness check.
- [ ] **Gate:** I can explain how the order service gets the image although its build never names stripe-mock. Then I review.

#### 119-7: The time budget rests on facts

Before you review the PR:

- [ ] **Spec** [§8.7 The plan to measure the `stripe-java` time limits](#87-the-plan-to-measure-the-stripe-java-time-limits) — the five cases.
- [ ] **Order-service LLD** [§8.1 Provider calls](../lld.md#81-provider-calls) — the limits and both worst cases.
- [ ] **Order-service LLD** [Who repeats a call, and why also after a `429`](../lld.md#who-repeats-a-call-and-why-also-after-a-429) — the hidden second `POST`.
- [ ] **Order-service LLD** [§20 What was tested, and what is open](../lld.md#20-what-was-tested-and-what-is-open) — the open claim.
- [ ] **Gate:** I can say which cases the design numbers do not cover. Then I review.

## 10. Out of scope

- Everything that DEC-007 names as not implemented: `confirm=true` on create, manual capture, Checkout Sessions, search, `/v1/charges`, `/v1/events`, `/v1/webhook_endpoints`, `confirmation_token`.
- 3-D Secure to the end. `requires_action` can only be canceled or confirmed with another card. The order service's extension E2 decides more.
- List endpoints for bulk reconciliation: [COM-127](https://shubhamjagtap.atlassian.net/browse/COM-127) and [COM-130](https://shubhamjagtap.atlassian.net/browse/COM-130).
- The order service's adapter, webhook receiver and recovery job.
- Proof that our parameters are right for real Stripe. The contract smoke slice (S13) proves that.
- Production use, high load, metrics, and more than one process for each database.

## 11. DEC-007 map

| Decision | Where |
|---|---|
| 1, 2 module and how it runs | [`lld.md`, 2](lld.md#2-packages-and-classes); [9.2](#92-com-136-scaffold-claude) |
| 3 test image | [9.5](#95-com-119-faults-claude); T119-20, 21 |
| 4 database and role | [`schema.md`, 1](schema.md#1-overview); [9.2](#92-com-136-scaffold-claude) |
| 5 wire IDs | [`schema.md`, 2](schema.md#2-ddl); [`lld.md`, 5.5](lld.md#55-ids-and-time) |
| 6 copy Stripe's format | [`api.md`, 2](api.md#2-rules-for-every-v1-call) |
| 7 reference, no `/v1` contract | [`api.md`, 1](api.md#1-overview) |
| 8 one API key | [`api.md`, 2.1](api.md#21-authentication) |
| 9 amount and currency | [`api.md`, 3.1](api.md#31-post-v1payment_intents-create) |
| 10–13 idempotency | [6.2](#62-idempotency); [`schema.md`, 6.1 and 7](schema.md#61-claim-an-idempotency-key-c5) |
| 14–17 webhooks | [6.5](#65-webhook-sender); [`api.md`, 5](api.md#5-webhook-events) |
| 18 control API standard and contract | [`api.md`, 6](api.md#6-control-api); `stripe-mock-control-v1.yaml` |
| 19, 20 label | [6.4](#64-fault-rules-phase-2); [7.2](#72-rules) |
| 21 no decline action | [6.4](#64-fault-rules-phase-2); [`api.md`, 4](api.md#4-test-payment-methods) |
| 22 oldest rule first, `remaining` | [6.4](#64-fault-rules-phase-2); [`schema.md`, 6.6](schema.md#66-fault-rule-match-com-119) |
| 23 security | [6.6](#66-configuration-ports-and-profile-guard); [`lld.md`, 11.1](lld.md#111-start) |

## 12. Open points

| # | Point | Decided by |
|---|---|---|
| 1 | ~~Final phase 2 `event` columns, phase 2 classes, journal queries~~ | Closed on 2027-01-01 (COM-153): [`lld.md`, 7](lld.md#7-the-two-hooks), [`schema.md`, 2.3 and 6.9](schema.md#69-journal-read-com-119) |
| 2 | The order service still reads a decline from a canceled intent | [COM-137](https://shubhamjagtap.atlassian.net/browse/COM-137) |
