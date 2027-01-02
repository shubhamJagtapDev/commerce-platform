# stripe-mock — Low-level design

> **Status:** Proposed, 2026-12-22 ([COM-113](https://shubhamjagtap.atlassian.net/browse/COM-113))
> **Builds on:** [`schema.md`](schema.md) (tables, key statements), [`api.md`](api.md) (wire replies), [`flows.md`](flows.md) (order of steps), [ORD-I1-DEC-007](../decisions/ORD-I1-DEC-007-stripe-mock.md)
> **Reasons, options and worked examples:** [COM-113 LLD discussion record](../discussion-records/2026-12-23-com-113-stripe-mock-low-level-design.md)
> **Companion:** [`spec.md`](spec.md) follows this document. It holds the guarantees and the test plans, and copies the hook interfaces from [section 7](#7-the-two-hooks).
> **Evidence:** The traps and Spring facts marked **tested** ran on Spring Boot 4.1.0, Hibernate 7.4.1 and PostgreSQL 18.4. [Section 16](#16-what-was-tested) lists them.

This document says how stripe-mock is built in code: packages, classes, transactions, hooks, background jobs, threads and configuration. It does not change what stripe-mock does.

## Contents

0. [How to read this document](#0-how-to-read-this-document)
1. [The design on one page](#1-the-design-on-one-page)
2. [Packages and classes](#2-packages-and-classes)
3. [The path of a `/v1` call](#3-the-path-of-a-v1-call)
4. [Idempotency in code](#4-idempotency-in-code)
5. [Use cases](#5-use-cases)
6. [Replies, errors and events](#6-replies-errors-and-events)
7. [The two hooks](#7-the-two-hooks)
8. [Persistence with JPA](#8-persistence-with-jpa)
9. [Transactions](#9-transactions)
10. [Background work](#10-background-work)
11. [Start, stop and threads](#11-start-stop-and-threads)
12. [Configuration](#12-configuration)
13. [Logs and health](#13-logs-and-health)
14. [What the code must allow the tests to do](#14-what-the-code-must-allow-the-tests-to-do)
15. [Choices made in this session](#15-choices-made-in-this-session)
16. [What was tested](#16-what-was-tested)
17. [Open points](#17-open-points)

## 0. How to read this document

| You build | Read |
|---|---|
| **COM-136** scaffold | 2, 8.1, 11, 12, 13 |
| **COM-116** `/v1` API | 3 to 9, then 10.2 and 10.3 |
| **COM-121** webhooks | 7.2, 10.1, 8.2 |
| **COM-119** phase 2 | 7, then 3.1, 3.2 and 10.1 for the places of the two hooks |

- Code blocks show the **shape**: names, order of steps and transaction limits. They are not complete code. The [coding standard](../../../development/java-spring-boot-coding-standards.md) decides the rest.
- `L` numbers are the choices of this document ([section 15](#15-choices-made-in-this-session)). `C` numbers are in [`schema.md`](schema.md#9-choices-made-in-com-113), `A` numbers in [`api.md`](api.md#7-choices-made-in-com-113), and `F` numbers in [`fault-testing.md`](../fault-testing.md).

## 1. The design on one page

```mermaid
flowchart TD
    IN["/v1 request"] --> F["StripeHeadersFilter, StripeApiAuthFilter<br/>Request-Id, API key"]
    F --> C["Controller<br/>reads StripeForm, checks parameters, finds the label"]
    C --> SC["StripeCalls<br/>claim → hook → work → save → hook"]
    SC --> UC["Use case<br/>lock, state rules, change"]
    UC --> E["EventWriter"]
    UC --> DB[("PostgreSQL")]
    E --> DB
    SC --> DB
    subgraph BG["Background"]
        WS["WebhookSender"]
        RT["RefundStatusChangeJob"]
        RC["IdempotencyRetentionCleanupJob"]
    end
    BG --> DB
    WS --> OS["Order service<br/>/webhooks/stripe"]
```

Seven rules carry the code:

| # | Rule | Where |
|---|---|---|
| 1 | A use case **returns** a reply to commit and save it. It **throws** to undo | [3.3](#33-return-to-commit-throw-to-undo), L4 |
| 2 | `StripeCalls` is the only class that knows the order of claim, hook, work and save | [3.2](#32-stripecalls), L8 |
| 3 | A reply becomes text once, inside the transaction. The same text is saved and sent | [6.1](#61-from-object-to-text), L13 |
| 4 | State rules are methods on the entity | [5.2](#52-state-rules-on-the-entities), L12 |
| 5 | No HTTP call and no wait runs inside a transaction | [9](#9-transactions) |
| 6 | Background jobs keep no work in memory. They read the database again each time | [10](#10-background-work) |
| 7 | Phase 1 code never depends on `control` | [2.2](#22-who-may-use-whom), L29 |

## 2. Packages and classes

### 2.1 Package tree

```text
com.commerce.stripemock
├── StripeMockApplication
│
├── stripeapi                    the rules of every /v1 call
│   ├── StripeHeadersFilter      Request-Id, Stripe-Version, the log line
│   ├── StripeApiAuthFilter      API key
│   ├── StripeApiConfiguration   filter order, form resolver
│   ├── StripeOptionsController  404 for OPTIONS
│   ├── StripeForm               reads and checks form parameters
│   ├── StripeFormResolver       lets a controller take a StripeForm parameter
│   ├── Operation                enum: payment_intent.create, …
│   ├── StripeCall, StripeCalls  one call, and the shared steps of every call
│   ├── StripeReply              status, body text, object ID
│   ├── StripeReplies            makes a StripeReply from a reply record
│   ├── StripeError              the error body
│   ├── StripeException          status + StripeError; thrown: not saved for the key. Given to replies.of: saved (3.3)
│   ├── StripeErrorHandler       errors before StripeCalls: parameters, unknown path
│   ├── EventCaller              Request-Id and key, for the event
│   ├── IdempotencyRecord, IdempotencyRecordId, IdempotencyRecords
│   ├── IdempotencyClaims, ClaimResult
│   ├── Sha256Hasher             the API key hash and the request hash
│   ├── LeftoverClaimCleanJob    at startup
│   ├── IdempotencyRetentionCleanupJob  every hour
│   └── CallHook, Decision, CallResult                           COM-119
│
├── paymentintent
│   ├── PaymentIntentController
│   ├── CreatePaymentIntent, ConfirmPaymentIntent, RetrievePaymentIntent, CancelPaymentIntent
│   ├── PaymentIntent, PaymentIntentStatus, PaymentIntents
│   ├── Charge, ChargeStatus, Charges
│   ├── PaymentIntentReply
│   └── TestCard, ConfirmResult, DeclineCode, RefundBehavior
│
├── refund
│   ├── RefundController
│   ├── CreateRefund, RetrieveRefund, ListRefunds
│   ├── Refund, RefundStatus, Refunds
│   ├── RefundReply, RefundListReply
│   ├── RefundStatusChangeJob
│   └── SettleRefund                                             COM-119
│
├── webhook
│   ├── Event, EventType, Events, EventWriter, EventReply        COM-116
│   ├── DeliveryStatus, WebhookDelivery, WebhookDeliveries       COM-121
│   ├── WebhookSender, WebhookClient, WebhookSignature           COM-121
│   ├── WebhookSendResult                                        COM-121
│   └── DeliveryHook, NoDeliveryHook                             COM-119
│
├── platform                     no Stripe rules
│   ├── StripeMockProperties, StartupCheck, ProfileCheck, PlatformConfiguration
│   ├── DatabaseTime, StripeIds, UuidV7Generator
│   └── LogField
│
└── control                      phase 2 (COM-119), classes in 7.4
```

A plural name (`PaymentIntents`, `Charges`, `Refunds`, `Events`) is a Spring Data repository. Classes stay package-private unless another package in 2.2 uses them.

### 2.2 Who may use whom

```mermaid
flowchart LR
    C["control (phase 2)"] --> R["refund"] & S["stripeapi"] & W["webhook"]
    C -. "journal reads, HQL only" .-> PI
    R --> PI["paymentintent"]
    PI & R --> S & W
    W --> S
    PI & R & S & W & C --> P["platform"]
```

`webhook` uses only `EventCaller` from `stripeapi`. `stripeapi` uses no other capability package, so the controller gives it the label and the object ID.

One ArchUnit test class checks two rules (L29):

| # | Rule | Catches |
|---|---|---|
| 1 | No class outside `control` uses a class in `control` | `StripeCalls` imports a fault rule |
| 2 | The packages have no cycle | `stripeapi` starts to use `paymentintent` |

### 2.3 Several controllers, one application

`@SpringBootApplication` is on `StripeMockApplication` in the root package, so Spring finds every `@RestController` below it. All endpoints go through one `DispatcherServlet` on port 8084. It chooses the controller by HTTP method **and** path. Two controllers with the same method and path stop the start.

## 3. The path of a `/v1` call

This section implements the order of [`api.md`, 2.3](api.md#23-order-of-checks-and-which-replies-are-saved-for-the-key).

| Step | Class | A failure gives |
|---|---|---|
| 1. New `Request-Id`; headers `Request-Id` and `Stripe-Version` | `StripeHeadersFilter` | — |
| 1. API key | `StripeApiAuthFilter` | `401` |
| 2. Method and path | Spring, then `StripeErrorHandler` | `404` |
| 3. Parameters and key length | Controller with `StripeForm` | `400`, no claim |
| 4. Label | Controller | — |
| 5. Claim → hook → work → save → hook | `StripeCalls` | see [3.2](#32-stripecalls) |

### 3.1 Filter, form and controller

**Two `OncePerRequestFilter`s**, registered for `/v1/*` only (amended 2026-12-27, COM-142). `StripeHeadersFilter` runs first: it sets `Request-Id` and `Stripe-Version`, so that a `401` also has them, and writes the log line. `StripeApiAuthFilter` runs second. It must be a filter, because the key check comes before the `404` for an unknown path. It writes its own `401` body with `StripeReplies`. It compares the key with `MessageDigest.isEqual`, and never logs it.

**`StripeForm`** holds the decoded parameters as a sorted map from name to value (L9).

```java
long amount        = form.requiredInteger("amount");                       // 400 parameter_missing, parameter_invalid_integer
String reason      = form.optionalChoice("cancellation_reason", REASONS);  // 400 "must be one of"
Map<String,String> metadata = form.metadata();                             // metadata[<key>], with Stripe's limits
form.rejectUnknown(ACCEPTED, NOT_SUPPORTED);                               // 400 parameter_unknown, or the A2 message
```

- `rejectUnknown` compares the full name with `ACCEPTED`, and the name before the first `[` with `NOT_SUPPORTED`. So `payment_method_types[0]=card` gets the A2 message, not `parameter_unknown`.
- **Values that A2 refuses** (`confirm=true`, `capture_method=manual`, `automatic_payment_methods[enabled]=false`) are checked in the command's `from` method. The value that means our normal behaviour is accepted, for example `confirm=false`.
- Each controller method calls `rejectUnknown` **first**. Stripe reports an unknown name before a missing one (seen).
- `StripeFormResolver` fills it from `request.getParameterMap()`, which holds the query of a `GET`. For a `POST`, it holds the form fields **and** any query parameters, with the form field last. So the form field wins, and both take part in the checks and the hash. Bracket names stay as they are, for example `metadata[order_id]`.
- **A name sent twice:** the last value wins, as on Stripe. Example: `amount=1000&amount=2000` creates a payment of 2000.
- An integer that is too large for `long` gets the same `parameter_invalid_integer`.
- `form.requestHash(method, path)` gives the SHA-256 of [`api.md`, 2.5](api.md#25-idempotency). It uses the same map, so the hash and the checks always see the same values.

**A controller method** is short. It reads, finds the label, and hands over:

```java
@PostMapping("/v1/payment_intents/{id}/confirm")
ResponseEntity<String> confirm(@PathVariable String id, StripeForm form, HttpServletRequest request) {
    var command = ConfirmCommand.from(id, form);                    // bad parameter: throws, nothing is claimed
    var call = StripeCall.of(PAYMENT_INTENT_CONFIRM, request, form, id, intents.findLabel(id));
    return calls.run(call, caller -> confirmPaymentIntent.run(command, caller));
}
```

`StripeCall.of` also checks the length of `Idempotency-Key`, after the parameters. More than 255 characters gives `400 idempotency_error`.

**The label (L18), from COM-149.** The controller reads it before the claim, because a replay and a `409` also need it for the hook. A label never changes, so the early read is safe.

| Operation | Label |
|---|---|
| `payment_intent.create` | `form.scenarioLabel()`: `metadata[scenario]`, else `metadata[order_id]` |
| `payment_intent.confirm`, `.retrieve`, `.cancel` | `intents.findLabel(id)` |
| `refund.create` | `metadata[scenario]`, else `intents.findLabel(payment_intent)` |
| `refund.retrieve` | `refunds.findLabel(id)` |
| `refund.list` | `intents.findLabel(payment_intent)` |

An unknown ID has no label (`null`), so no fault rule can match.

### 3.2 `StripeCalls`

```java
public ResponseEntity<String> run(StripeCall call, Function<EventCaller, StripeReply> work) {
    if (!call.hasKey()) {                                   // every GET, and a POST with no key
        return process(call, null, work);
    }
    return switch (claims.claim(call)) {
        case Claimed(var claim)  -> process(call, claim, work);
        case Saved(var reply, var firstRequestId) -> replay(call, reply, firstRequestId);
        case InUse()             -> answer(call, null, replies.keyInUse());        // 409
        case OtherBody()         -> answer(call, null, replies.keyWithOtherBody()); // 400
    };
}

private ResponseEntity<String> process(StripeCall call, @Nullable Claim claim, Function<EventCaller, StripeReply> work) {
    Decision decision = Decision.proceed();
    StripeReply reply;
    try {
        decision = hook.beforeProcessing(call);
        reply = switch (decision) {
            case Refuse refuse   -> refuse(claim, refuse);
            case Proceed ignored -> workAndSave(call, claim, work);
        };
    } catch (StripeException refused) {                     // must not be saved: 404, unknown card, …
        releaseClaim(claim);
        reply = replies.of(refused);
    } catch (RuntimeException unexpected) {                 // a bug, or the database
        log.error("{} failed", call.operation(), unexpected);
        releaseClaim(claim);
        reply = replies.internalError();                    // 500 api_error
    }
    return answer(call, decision, reply);
}

private StripeReply workAndSave(StripeCall call, @Nullable Claim claim, Function<EventCaller, StripeReply> work) {
    return tx.execute(status -> {
        StripeReply reply = work.apply(call.eventCaller());
        if (claim != null) {
            claims.save(claim, reply);                      // must change exactly 1 row, else it throws
        }
        return reply;
    });
}
```

`answer` and `replay` call `hook.beforeReply(…)`, write the log line, set the headers of [`api.md`, 2.4](api.md#24-reply-headers), and return the text.

- **`TransactionTemplate`, not `@Transactional`.** The code shows where the transaction starts and ends. An annotated method that is called from its own class gets no transaction, with no warning.
- **If `hook.beforeReply` fails,** `answer` and `replay` catch it, write one `ERROR` line, and still send the real reply (L33). The change is already committed, so a `500` would tell the order service something false. In phase 2, the journal then misses one row. A test that counts rows fails, and the log says why.
- **`refuse`** returns the reply of the hook. With a claim, it first saves the reply for the key when `saveForKey` is true (fault `500`), or releases the claim (fault `429`, `400`, `403`). With no claim, for example F12 on a retrieve, it only returns the reply.
- **`releaseClaim`** does nothing when the claim is `null`. It tries the delete twice, because the first connection can be broken. It logs a failure and **never throws**, so the caller always gets the real error.
- **If `claims.claim` itself fails,** `run` logs it, releases the claim by key and request ID, and answers `500 api_error`. The insert can have worked although its answer was lost.
- **The broad `catch`** is the transport boundary that the coding standard allows (section 4). It is needed, because the claim must be deleted.

### 3.3 Return to commit, throw to undo

| The use case … | Transaction | Claim | Replies |
|---|---|---|---|
| **returns** a `StripeReply` | commits | the reply is saved | `200`, `402`, `payment_intent_unexpected_state`, `return_url` needed, `charge_already_refunded`, refund amount too large, refund after a failed refund |
| **throws** `StripeException` | rolls back | deleted | `404 resource_missing`, `400` unknown card, `400` refund with no successful charge |
| throws anything else | rolls back | deleted | `500 api_error`, `ERROR` log |

**Why this matters.** A `402` decline has a failed charge and an event. If the code threw for it, Spring would roll back both, and a retry would run the card again.

### 3.4 Unexpected errors (L10)

| Case | What happens to the claim | A retry with the same key |
|---|---|---|
| One connection is lost, the database is alive | Deleted at once, on another connection from the pool | Runs normally |
| The database is down | The delete also fails. `LeftoverClaimCleanJob` removes the claim at the next start | `500` while it is down, then `409` until the restart |
| stripe-mock crashes | `LeftoverClaimCleanJob` | Runs normally after the start |
| The claim worked, but its answer was lost | Released by key and request ID | Runs normally |
| The commit of the work was done, but its answer was lost | Stays: the delete only removes a claim with no reply | Gets the saved reply |

A lock wait that is longer than 3 s also ends here (**tested**: `CannotAcquireLockException`).

### 3.5 Errors outside `StripeCalls`

`StripeErrorHandler` is the one `@RestControllerAdvice` of phase 1.

| Exception | Reply |
|---|---|
| `StripeException` from the parameter checks | its own reply |
| `NoResourceFoundException` | `404` "Unrecognized request URL (GET: /v1/…)" |
| `HttpRequestMethodNotSupportedException` | the same `404`. Spring's default is `405`, but Stripe sends `404` (seen) |
| Tomcat's `InvalidParameterException`: a broken `%` code, more than 1000 parameters, or a form over 2 MB (**tested**) | `400 invalid_request_error`, no `code`: "Invalid request body." (mock) |
| any other | `500 api_error`, `ERROR` log |

A `POST` with another content type, such as JSON, has no parameters, so it gets `parameter_missing`.

It is a recorded exception to the RFC 9457 rule of the coding standard (DEC-007 decision 6).

**No springdoc annotations on `/v1`** (recorded 2026-12-27, COM-142). `/v1` copies Stripe and has no contract of ours (DEC-007 decision 7), so the springdoc rule of the root `AGENTS.md` does not apply to it.

### 3.6 One place makes the HTTP response

`StripeReplies` is the only class that turns an error or a reply record into text, and a `StripeReply` into a response.

- `replies.of(StripeException)` makes the text. The exception itself holds only the status and a `StripeError`, so its static factories need no JSON mapper.
- `replies.toResponse(StripeReply)` sets `Content-Type: application/json` and `Stripe-Should-Retry` by status ([`api.md`, 2.4](api.md#24-reply-headers)). `StripeCalls`, `StripeErrorHandler` and `StripeApiAuthFilter` all use it, so a `401` and a parameter `400` have the same headers as any other reply. With no explicit type, Spring can send a `String` as `text/plain` (**tested**).
- Its methods take plain values and `Object`, never a type of `paymentintent` or `refund`. Otherwise the packages have a cycle.

## 4. Idempotency in code

`IdempotencyClaims` owns the table. The write methods of its repository, `IdempotencyRecords`, use `@Transactional` with the default propagation, `REQUIRED` (amended 2026-12-28, COM-143). `claim` itself has no transaction, so the claim commits before the work. So `save` joins the transaction of `workAndSave`, and starts its own when `refuse` calls it. **Do not use `MANDATORY` here:** a saved fault `500` has no open transaction.

```java
ClaimResult claim(StripeCall call) {
    for (int attempt = 1; attempt <= 3; attempt++) {
        if (records.insertClaim(call.apiKeyHash(), call.key(), call.requestHash(), call.requestId(), now) == 1) {
            return new Claimed(…);
        }
        var existing = records.findById(…);
        if (existing.isPresent()) {
            return existing.get().compareWith(call.requestHash());   // OtherBody, InUse or Saved
        }
        // the other call deleted its claim between the two statements: try again
    }
    return new InUse();
}
```

```java
@Transactional
@Modifying
@Query("""
        insert into IdempotencyRecord (apiKeyHash, idempotencyKey, requestHash, requestId, createdAt)
        values (:apiKeyHash, :key, :requestHash, :requestId, :now)
        on conflict do nothing
        """)
int insertClaim(…);        // 1 = we own the key, 0 = somebody was first
```

- **Why not `persist`.** A duplicate key throws, and PostgreSQL then refuses the next read in that transaction (**tested**). `on conflict do nothing` returns 0 with no exception. Eight calls at the same moment gave one insert (**tested**).
- **`save`** and **`deleteClaim`** both have `… and requestId = :requestId and responseStatus is null` in their `WHERE`. `save` throws when it changes 0 rows.
  - `responseStatus is null`: nothing can overwrite or delete a saved reply (**tested**).
  - `requestId`: a call touches only **its own** claim. Example: call A waits in a `delay before_processing`. A test deletes `K1` through the control API, and call B claims `K1` again. Without the request ID, A would save its reply into B's claim. With it, A changes 0 rows and rolls back.
- **No key.** `stripe-java` 31.2.0 always adds a random key to a `POST`, so only a manual call has none. It runs with no claim, as on Stripe.
- `apiKeyHash` is the SHA-256 of the API key (C5).

## 5. Use cases

### 5.1 Confirm, as the pattern for the others

```java
StripeReply run(ConfirmCommand command, EventCaller caller) {                       // inside workAndSave's transaction
    var intent = intents.lockById(command.intentId())
            .orElseThrow(() -> StripeException.noSuchIntent(command.intentId(), "intent"));
    var card = TestCard.find(command.paymentMethod())
            .orElseThrow(() -> StripeException.noSuchPaymentMethod(command.paymentMethod(), replyOf(intent)));

    if (!intent.canConfirm()) {
        return replies.of(StripeException.unexpectedState("confirm", intent.status().value, replyOf(intent)));   // 400, saved
    }
    if (intent.needsReturnUrl() && command.returnUrl() == null) {
        return replies.of(StripeException.returnUrlRequired());                // 400, saved
    }
    return switch (card.confirmResult()) {
        case SUCCEEDS        -> succeed(intent, card, caller);
        case DECLINES        -> decline(intent, card, caller);
        case REQUIRES_ACTION -> requireAction(intent);
    };
}

private StripeReply decline(PaymentIntent intent, TestCard card, EventCaller caller) {
    var charge = Charge.failed(ids.charge(), intent, card, DatabaseTime.now(clock));
    entityManager.persist(charge);                                             // a new row
    intent.decline(charge.id());                                               // JPA saves this change at the commit
    var reply = PaymentIntentReply.of(intent, charge);
    events.write(PAYMENT_INTENT_PAYMENT_FAILED, reply, intent.scenarioLabel(), caller);
    var code = card.declineCode();
    return replies.of(StripeException.cardDeclined(code.value, code.message, reply));    // 402, saved
}
```

`replies.of(exception)` makes a reply from the exception object and throws nothing, so the transaction commits (amended 2026-12-29, COM-145).

The order of the checks is the table in [`api.md`, 3.2](api.md#32-post-v1payment_intentsidconfirm). The lock comes first, so a second confirm waits and then sees the new state.

| Use case | Locks | Steps |
|---|---|---|
| `CreatePaymentIntent` | — | persist the intent → reply. No event |
| `ConfirmPaymentIntent` | intent | above |
| `RetrievePaymentIntent` | — | read the intent and its latest charge → reply |
| `CancelPaymentIntent` | intent | not found → throw; `!canCancel()` → return the state `400`; `cancel(reason, now)` → event → reply |
| `CreateRefund` | charge | [5.3](#53-refund-create) |
| `RetrieveRefund` | — | read the refund and its charge → reply |
| `ListRefunds` | — | read `limit + 1` rows, newest first. The extra row only sets `has_more` |

### 5.2 State rules on the entities

An entity has no setters. A method changes all fields that belong together, so a half change cannot happen (L12). This is an exception to the rule "keep domain objects and JPA entities separate" in the root `AGENTS.md`. The tables and the domain have the same shape here, and Catalog's `ProductEntity` uses the same style.

| Entity | Method | Changes |
|---|---|---|
| `PaymentIntent` | `canConfirm()`, `canCancel()` | nothing. True for `requires_payment_method` and `requires_action` |
| | `succeed(chargeId)` | `succeeded`, latest charge |
| | `decline(chargeId)` | `requires_payment_method`, latest charge |
| | `requireAction()` | `requires_action`. The latest charge stays |
| | `cancel(reason, now)` | `canceled`, time, reason |
| `Refund` | `settle()` | `succeeded`; pending reason and timer cleared |
| | `fail(reason, transactionId)` | `failed`, reason, `txn_` ID; pending reason and timer cleared |
| `Event` (COM-121) | `dueAt(time)` | `pending`, next attempt. For the lease, a retry and phase 2 |
| | `markDelivered()`, `markFailed()` | final; next attempt cleared |

`Charge` never changes. A rule that needs several rows stays in the use case, for example "refunds ≤ charge amount".

### 5.3 Refund create

1. Find the intent. Not found: throw `404` with `param: id`.
2. Lock its successful charge: `charges.lockSucceededCharge(intentId)`. None: **throw** the `400` (not saved, seen).
3. Read all refunds of the charge. Compute the sum of `pending` and `succeeded` ones, and whether one `failed`.
4. A failed one: return that `400`. Nothing left: return `charge_already_refunded`. Amount larger than what is left: return the `400` with `param: amount`.
5. Create the refund by the card's refund behaviour, with its label and `auto_change_at`. Write `refund.created`. Return `200`.

Step 3 reads rows, not a SQL sum. A test charge has few refunds, and the lock of step 2 makes the numbers safe (C4).

### 5.4 `TestCard`

One enum constant for each row of [`api.md`, section 4](api.md#4-test-payment-methods) (L14):

```java
VISA("pm_card_visa", ConfirmResult.SUCCEEDS),
REFUND_FAIL("pm_card_refundFail", RefundBehavior.FAILS_LATER),
PENDING_REFUND("pm_card_pendingRefund", RefundBehavior.SETTLES_LATER),
CHARGE_DECLINED("pm_card_chargeDeclined", DeclineCode.GENERIC_DECLINE),
…
```

`ConfirmResult` names the branch of the confirm. `DeclineCode` holds the reason of a decline and its message, because `Charge` and the replies also use it (amended 2026-12-29, COM-145).

Refund code asks the charge: `charge.refundBehavior()`. The charge finds its `TestCard`, so only the enum `RefundBehavior` is public and the card list stays inside `paymentintent` (amended 2026-12-30, COM-148).

### 5.5 IDs and time

- `StripeIds` makes wire IDs with `SecureRandom`: a prefix and 24 base62 characters. `Request-Id` has 14.
- `UuidV7Generator` wraps `java-uuid-generator`, as in the order service. It is a copy, because a service and a tool share no code. COM-121 adds it for `webhook_delivery`.
- `DatabaseTime.now(clock)` reads the one `Clock` bean and cuts the time to **microseconds**. Java can hold nanoseconds, but PostgreSQL stores microseconds. Without the cut, a time that we saved and read back is not equal in Java (**tested**). The sender compares its lease this way.

## 6. Replies, errors and events

### 6.1 From object to text

```mermaid
flowchart LR
    subgraph TX["One transaction"]
        O["PaymentIntentReply<br/>(Java record)"] -->|"convert once"| T["reply text"]
        O -->|"put inside EventReply,<br/>convert once"| E["event text"]
        T --> R[("idempotency_record<br/>response_body")]
        E --> EV[("event.body")]
    end
    T -->|"after the commit"| H["HTTP reply"]
```

- A controller returns `ResponseEntity<String>`. Spring sends the text with no change, so a replay is equal to the first reply byte for byte (L13).
- The event holds the reply **object**, not the reply text. Otherwise the body would contain a string with `\"`, not a nested object.
- `PaymentIntentReply.of(intent, latestCharge)` applies the `last_payment_error` rule of [`schema.md`, section 3](schema.md#3-reply-fields-with-no-column).

### 6.2 JSON rules

| Rule | How |
|---|---|
| Field order of [`api.md`, 2.7](api.md#27-objects) | A record keeps its component order (**tested**) |
| snake_case | `@JsonNaming(SnakeCaseStrategy.class)` on each reply record |
| Objects show empty fields as `null` | Jackson's default (**tested**) |
| Errors leave empty fields out | `@JsonInclude(NON_NULL)` on `StripeError` |
| Times are Unix seconds | The record holds a `long`: `createdAt.getEpochSecond()` |
| States in lower case | `@JsonValue` on the enum value ([8.2](#82-mapping-traps)) |

`jsonb` does not keep the order of `metadata` keys. So a later retrieve can show them in another order than the create reply. No test may compare that order.

### 6.3 `EventWriter` and `EventCaller`

```java
public record EventCaller(@Nullable String requestId, @Nullable String idempotencyKey) {
    public static final EventCaller NONE = new EventCaller(null, null);      // the refund timer and a settle call
}

events.write(EventType type, Object dataObject, @Nullable String label, EventCaller caller);
```

`EventWriter` makes the event ID, builds `EventReply`, converts it to text and persists the `Event`. It joins the open transaction (`propagation = MANDATORY`), so an event can never commit without its change.

`EventCaller` is a parameter, not a `ThreadLocal` (L15). Its name was `Caller` before COM-144 (2026-12-29). A use case that forgets it does not compile.

COM-121 adds one line here: the new event also sets `next_attempt_at = now` ([`schema.md`, 2.2](schema.md#22-com-121-webhook-delivery)).

## 7. The two hooks

COM-149 and COM-152 add the hooks, each with a class that does nothing: `NoCallHook` and `NoDeliveryHook`. The fault slices then delete these two classes, and add `FaultCallHook` and `FaultDeliveryHook` in `control`. [7.3](#73-changes-to-phase-1-code) lists every change to phase 1 code.

```mermaid
flowchart LR
    subgraph V1["/v1 call, in StripeCalls"]
        A["claim key"] --> B{{"beforeProcessing"}} --> C["work, commit"] --> D{{"beforeReply"}} --> E["reply"]
    end
    subgraph WH["webhook, in WebhookSender"]
        F["event is due"] --> G{{"shouldSend"}} --> H["send"] --> I["record"] --> J{{"afterSend"}}
    end
```

The COM-153 session checked both interfaces against each fault rule on 2027-01-01. One thing changed: `Proceed` now carries the wait.

### 7.1 `CallHook`: around each `/v1` call

```java
public interface CallHook {

    /** Before the work of a call that will be processed. The claim is committed and no transaction is open. May wait. */
    Decision beforeProcessing(StripeCall call);

    /**
     * Before every reply, also for a replay, a 409 and a 404. The change is committed and no transaction is open. May
     * wait. The decision is null when beforeProcessing did not run.
     */
    void beforeReply(StripeCall call, @Nullable Decision decision, CallResult result);
}

public sealed interface Decision {
    static Decision proceed() { return new Proceed(null, Duration.ZERO); }        // no rule
    record Proceed(@Nullable UUID ruleId, Duration waitBeforeReply) implements Decision {}
    record Refuse(StripeReply reply, boolean saveForKey, UUID ruleId) implements Decision {}
}

public record CallResult(int status, @Nullable String objectId, boolean replayed) {}
```

`StripeCall` holds the operation, the label, the object ID, the key, the request ID and the time of arrival. `StripeHeadersFilter` reads the time and passes it on as a request attribute.

**Why `Proceed` carries the wait (L34).** `beforeProcessing` finds the rule in the table `fault_rule`. `beforeReply` needs only the wait, and the rule ID for the journal. With only the ID, it would read the rule a second time, and a test can delete the rule between the two reads.

| Call | `beforeProcessing` | `beforeReply` |
|---|---|---|
| Processed: `200`, `402`, a state `400`, `404` | yes | yes |
| Replay of a saved reply | no | yes, `replayed = true` |
| `409`, or the same key with another body | no | yes |
| Bad parameter, bad key, unknown path | no | no |

- **Why a replay reaches `beforeReply`.** The phase 2 journal is written there. F05 expects "2 create calls (the second replayed)".
- **Why a replay skips `beforeProcessing`.** That method uses up a fault rule. A "1 time" rule must not be spent on a replay.

**The object ID in `CallResult` (L31).**

| Call | `objectId` |
|---|---|
| Confirm, retrieve, cancel, refund retrieve | the ID in the path |
| Refund list | the `payment_intent` parameter |
| Create or refund create, `200` | the new ID |
| Replay of a create with a saved `200` | `id`, read from the saved text. No column stores it |
| A create that failed | `null` |

**The three positions of COM-113, with their phase 2 use:**

| Fault rule | `beforeProcessing` | Work | `beforeReply` |
|---|---|---|---|
| none | `Proceed` | runs | writes the journal |
| `delay before_processing` (F09) | waits, then `Proceed` | runs after the wait | writes the journal |
| `error 500` (F07) | `Refuse(…, saveForKey = true)` | does not run | writes the journal |
| `error 429`, `400`, `403` (F08, F34) | `Refuse(…, saveForKey = false)` | does not run | writes the journal |
| `delay after_processing` (F06) | `Proceed(ruleId, 90 s)` | runs and commits | writes the journal, **then** waits |

### 7.2 `DeliveryHook`: around each webhook send

```java
public interface DeliveryHook {

    /**
     * In the claim transaction. If the answer is false, the hook must first make the event final or due later. If not,
     * the sender finds the same event again at once.
     */
    boolean shouldSend(Event event);

    /** In the record transaction, after the sender changed the event. The hook may change it again. */
    void afterSend(Event event, WebhookSendResult result);
}
```

```java
/** Exactly one of status and failure is set. */
public record WebhookSendResult(@Nullable Integer status, @Nullable WebhookSendFailure failure, Instant attemptedAt) {
    public boolean delivered() { return status != null && status >= 200 && status < 300; }
}
public enum WebhookSendFailure { TIMEOUT, CONNECTION_ERROR }
```

| Fault rule | `shouldSend` | `afterSend` |
|---|---|---|
| none | `true` | nothing |
| `drop` | `event.markDropped()`, `false` | — |
| `delay 5 s` | moves `next_attempt_at` 5 s later, `false`. The next time it answers `true` | nothing |
| `duplicate`, `count 2` (F13) | stores "2 extra sends" in the plan, `true` | from the first `2xx`: makes the event due again until 2 copies are sent, then `event.markDelivered()` |

The sender does not know that a send is a copy. It finds a due event and does its normal work.

Both methods run in the sender's transaction, so the use of a rule and the change of the event commit together.

**Retry or copy? The first `2xx` row decides (L36).** `afterSend` counts the copies from the rows of `webhook_delivery` ([`schema.md`, 6.8](schema.md#68-copies-sent-com-119)). Example with `count 2`:

| `try_number` | Reply | What it is | `afterSend` |
|---|---|---|---|
| 1 | `500` | first send | no `2xx` yet: keeps the retry of the sender |
| 2 | `200` | first `2xx` | 0 of 2 copies sent: due now |
| 3 | `500` | copy 1 | 1 of 2: due now. The copy is not retried |
| 4 | `200` | copy 2 | 2 of 2: `markDelivered()` |

- The sender first does its normal work for a copy too, so it can plan a retry or mark the event `failed`. `afterSend` replaces that state in the same transaction. The log line of the sender can name a retry that does not happen, so `FaultDeliveryHook` logs `copy 1 of 2` after it.
- If all retries fail, there is no `2xx`. The event is `failed`, and no copy is sent.

### 7.3 Changes to phase 1 code

The developer approved these changes on 2027-01-01 (COM-153). They approved the two rows marked 2027-01-02 during COM-149. Any other change needs a new approval, and the PR names it.

| Package | Change | Slice |
|---|---|---|
| `stripeapi` | `StripeCalls` calls `CallHook`, and sets the log field `label` | COM-149 |
| | `StripeCall` gets the operation, label, object ID and time of arrival. New enum `Operation` | COM-149 |
| | `StripeForm.scenarioLabel()` | COM-149 |
| | `StripeHeadersFilter` passes on the time of arrival, and clears `label`. `StripeApiConfiguration` gives it the `Clock` | COM-149 |
| | `StripeReplies.objectIdOf` reads the ID of a replayed create from the saved text (2027-01-02) | COM-149 |
| | `StripeException.fault(status, code)` is public. `StripeReplies.of` makes the reply from it | 119-1 |
| | `IdempotencyClaims` is public, with `expire(key)` | 119-5 |
| `paymentintent`, `refund` | Both controllers give `StripeCall` the operation, label and object ID. `PaymentIntents` and `Refunds` get `findLabel(id)` | COM-149 |
| `refund` | `CreateRefundCommand` holds the label rule of a refund. `CreateRefund` and `RefundController` use it (2027-01-02) | COM-149 |
| `webhook` | `WebhookSender` calls `DeliveryHook`. `Event`, `WebhookSendResult` and `WebhookSendFailure` are public, with the methods that the hook uses | COM-152 |
| | `EventType.value` is public. `DeliveryStatus` gets `DROPPED`, and `Event` gets `markDropped()` | 119-4 |
| `refund` | New public class `SettleRefund`. `Refunds` gets `lockById(id)` | 119-5 |

`Refund`, `Refunds` and `RefundReply` stay package-private. `SettleRefund` changes the refund and writes its events, so `control` does not know how a refund works (L37).

### 7.4 The classes of `control`

| Classes | Work | Slice |
|---|---|---|
| `FaultRuleController`, `FaultRuleRequest`, `FaultRuleReply`, `FaultRuleListReply` | the three `/_control/faults` endpoints | 119-1 |
| `FaultRuleService`, `FaultActionBody`, `ScenarioLabel`, `ActionFitsOperation` | adds, lists, deletes and uses rules, for the controllers and the hooks; the JSON of an action; the Bean Validation rule for its members (COM-154) | 119-1 |
| `FaultRule`, `FaultRules`, `FaultAction`, `FaultOperation`, `FaultActionType`, `FaultPhase` | the table `fault_rule`, and the match ([`schema.md`, 6.6](schema.md#66-fault-rule-match-com-119)) | 119-1 |
| `FaultCallHook` | `CallHook`: finds the rule, refuses or waits, writes the journal | 119-1 to 119-3 |
| `ScenarioController` | deletes the rules of a label; reads the journal | 119-1, 119-2 |
| `JournalService`, `JournalEntry`, `JournalEntries`, `JournalReply` | adds the calls for the hook; the table `journal_entry`; the reads of [`schema.md`, 6.9](schema.md#69-journal-read-com-119) and their JSON (COM-155) | 119-2 |
| `FaultDeliveryHook`, `EventDeliveryPlan`, `EventDeliveryPlans` | `DeliveryHook`, and the table `event_delivery_plan` | 119-4 |
| `SettleRefundController`, `IdempotencyKeyController` | the two calls that end a wait | 119-5 |
| `ControlErrorHandler`, `UnknownControlPathController`, `ProblemCode`, `ControlProblemException` and its subclasses, `Violation`, `ViolationCode` | RFC 9457 problems | 119-1 |
| `ControlConfiguration` | strict JSON for request bodies, and the title of the OpenAPI page | 119-1 |

- The journal has two exceptions to the coding standard (COM-155). `JournalEntries` selects straight into the records of `JournalReply`, because a second set of equal records would add no meaning. The reply has no limit, because a label belongs to one test run, and a test must see all its calls.
- `ControlErrorHandler` covers only the controllers of `control`, and comes before `StripeErrorHandler`. So `StripeErrorHandler` does not change.
- `UnknownControlPathController` maps `/_control/**`. It answers each unknown path or method with `404 not-found`, because Spring prefers the exact paths of the other controllers (L38).

### 7.5 The test image

A `Dockerfile` in `tools/stripe-mock` copies the boot JAR that Gradle already built. The Gradle task `testImage` runs `docker build` with the tag `commerce/stripe-mock:test`. The root build makes the order service's `test` task depend on it (L39).

| Part | Value |
|---|---|
| Profile | `test`. It listens on all addresses of the container. `local` listens on `127.0.0.1` only, so no test could reach it |
| Database | the PostgreSQL container of the test, through `STRIPE_MOCK_DB_URL`, `STRIPE_MOCK_DB_USER` and `STRIPE_MOCK_DB_PASSWORD` |
| Ready when | `GET /actuator/health/readiness` answers `200` |
| Webhook URL | `http://host.testcontainers.internal:<port of the test>/webhooks/stripe` |

## 8. Persistence with JPA

### 8.1 Rules

- JPA only (L2). Queries are JPQL, or HQL where JPQL is not enough, in repository methods. HQL is Hibernate's own, larger version of JPQL. It also uses entity and field names, and Hibernate writes the SQL. `on conflict do nothing` and `limit` in a subquery are HQL. No query needs `nativeQuery = true`. `spring.jpa.open-in-view: false` and `ddl-auto: validate`.
- An entity holds another row's **ID**, not an object link (L11). A read of the other row is then a visible line. The database still checks the foreign keys.
- **A loaded entity needs no `save`.** JPA compares it at the commit and writes the change (dirty checking). This works only in the transaction that loaded it.
- **A new row needs `entityManager.persist`,** not the repository's `save`. Our IDs are set in code, so `save` first runs a useless `SELECT` (**tested**).
- A broken constraint appears at the **commit**, not at the line that made the change (**tested**).
- Each new query gets a row in the [query register](../../../development/database-query-register.md).

### 8.2 Mapping traps

The first two stopped a test: the write failed, and the start failed. All mappings below then passed `ddl-auto: validate`, except `reply_status`, which COM-121 checks first.

| Column | Problem | Mapping |
|---|---|---|
| `payment_intent.scenario_label` | PostgreSQL refuses a write to a generated column | `@Generated @Column(insertable = false, updatable = false)`. Hibernate then reads the value after the insert |
| `currency char(3)` | `validate` expects `varchar` and stops the start | `@JdbcTypeCode(SqlTypes.CHAR) @Column(length = 3)` |
| `metadata jsonb` | — | `@JdbcTypeCode(SqlTypes.JSON) Map<String, String>` |
| `status`, `delivery_status` | The database has lower case, a Java enum name has upper case | `@Enumerated(EnumType.STRING)`, and in the enum `@EnumeratedValue @JsonValue final String value` |
| `response_status`, `reply_status smallint` | — | `Short` |
| `idempotency_record` key | Two columns | `@IdClass`. Its `equals` uses `Arrays.equals` for the hash |

### 8.3 Locks

```java
@Lock(LockModeType.PESSIMISTIC_WRITE)
@Query("select p from PaymentIntent p where p.id = :id")
Optional<PaymentIntent> lockById(String id);

@Lock(LockModeType.PESSIMISTIC_WRITE)
@QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))     // SKIP LOCKED
@Query("select e from Event e where e.deliveryStatus = PENDING and e.nextAttemptAt <= :now order by e.nextAttemptAt")
List<Event> lockDue(Instant now, Limit limit);
```

- Hibernate writes `FOR NO KEY UPDATE`, where [`schema.md`, section 6](schema.md#6-key-statements) shows `FOR UPDATE`. Two of them still block each other, so the rules stay the same.
- Always lock with the **first** read of a row in a transaction. Lock order: `payment_intent` → `charge` → `refund`.

## 9. Transactions

| Transaction | Owner | Holds |
|---|---|---|
| Label read | controller | one `SELECT` |
| Claim; delete claim; save a fault `500` | `IdempotencyClaims` | one statement each |
| Use a fault rule (COM-154) | `FaultRuleService.useOldest` | lock one rule → lower `remaining`. It commits before the work |
| **Work** | `StripeCalls.workAndSave` | lock → change → event → saved reply |
| Add a journal entry (COM-155) | `JournalService.add` | one `INSERT`, after the commit of the work and before the reply |
| Read the journal (COM-155) | `JournalService.read` | the reads of [`schema.md`, 6.9](schema.md#69-journal-read-com-119), read-only, `REPEATABLE READ` |
| Send: claim | `WebhookSender` | lock one event → `shouldSend` → lease, only if the answer is `true` |
| Send: record | `WebhookSender` | event result → delivery row → `afterSend` |
| Refund timer batch | `RefundStatusChangeJob` | up to 50 refunds and their events |
| Cleanup batch | `IdempotencyRetentionCleanupJob` | up to 500 rows |
| Leftover claims | `LeftoverClaimCleanJob` | one `DELETE`, at startup |

All run under `READ COMMITTED`, except the journal read, which needs one moment for all its parts. The hook waits, and the webhook HTTP call, run between transactions. So a call that is held for 90 s holds no connection and no lock.

## 10. Background work

### 10.1 `WebhookSender` (COM-121)

```java
@Scheduled(fixedDelayString = "${stripe-mock.webhook.poll-interval}")
void sendDueEvents() {
    while (!Thread.currentThread().isInterrupted() && sendNext()) {
        // look again at once, until nothing is due
    }
}

private boolean sendNext() {
    var claim = tx.execute(status -> claimNext());          // empty: nothing is due
    if (claim.isEmpty()) {
        return false;
    }
    if (claim.get().send()) {                               // false: the hook said "skip"
        WebhookSendResult result = client.send(claim.get().body());   // no transaction
        tx.executeWithoutResult(status -> record(claim.get(), result));
    }
    return true;
}
```

| Step | Details |
|---|---|
| `claimNext` | `events.lockDue(now, Limit.of(1))` → `hook.shouldSend(event)`. **Only if the answer is `true`:** `event.dueAt(now + lease)`. After `false`, do not touch the event: the hook has already set its state, and a lease would undo a `drop` or a `delay` |
| `client.send` | Signs the stored body with a new `t`, sends the UTF-8 bytes |
| `record` | Lock the event. If `next_attempt_at` is no longer our lease, stop: another run took it. Persist the `WebhookDelivery` with try number = rows + 1. Then change the event, then `hook.afterSend` |

**The result decides the event:**

| Result | Event |
|---|---|
| `2xx` | `markDelivered()` |
| Anything else, and `earlier failures < size of retry-backoff` | `dueAt(now + retry-backoff[earlier failures])`, counted from 0. So the first failure waits 1 s |
| Anything else | `markFailed()` |

The length of the list is the number of retries. `StartupCheck` refuses an empty list.

**`WebhookClient`** uses `RestClient` on the JDK `HttpClient`, with HTTP/1.1.

- Use `exchange(…)`, not `retrieve()`. It returns a `500` as a status and does not throw.
- Redirects are not followed. A `302` counts as a failure (**tested**: the client sees `302`).
- `HttpTimeoutException` in the cause chain means `timeout`. Any other `ResourceAccessException` means `connection_error` (**tested**).
- A stop interrupts a running send, and that also looks like a `ResourceAccessException`. So the sender records nothing when no reply came and its thread is interrupted. The lease then sends the event again, with the same try number ([`flows.md`, 9](flows.md#9-stop-and-restart)).

**The three times (L23):**

| Time | Value | Meaning |
|---|---|---|
| Connect timeout | 2 s | How long to wait for the connection |
| Reply timeout | 10 s | How long to wait for the answer after the send |
| Lease | 15 s | "Do not touch this event until then." Matters only after a crash: the event is due again when the lease ends |

`StartupCheck` refuses a lease that is not longer than both timeouts together.

### 10.2 `RefundStatusChangeJob` (COM-116)

Runs every `refund.timer-interval` (1 s). In one transaction, it locks up to 50 due refunds with `SKIP LOCKED`. For each one it loads the charge, calls `settle()` or `fail(…)`, and writes the events of [`flows.md`, 7](flows.md#7-refund-timer) with `EventCaller.NONE`. An error rolls back the whole batch. Spring logs it, and the next run tries again.

Its name was `RefundTimer` before COM-148 (2026-12-30). The other documents call this part "the refund timer".

### 10.3 `IdempotencyRetentionCleanupJob` (COM-116)

Runs every `idempotency.cleanup-interval` (1 h). It deletes 500 rows, commits, and repeats until a batch is not full. HQL supports the statement of [`schema.md`, section 7](schema.md#7-retention-and-cleanup) with a row value and `limit` (**tested**).

## 11. Start, stop and threads

### 11.1 Start

```mermaid
flowchart LR
    A["ProfileCheck<br/>local or test only"] --> B["StartupCheck<br/>configuration"]
    B --> C["Flyway"] --> D["JPA, all beans"]
    D --> E["LeftoverClaimCleanJob"]
    E --> F["Port 8084 opens,<br/>jobs start"]
```

**`LeftoverClaimCleanJob` implements `SmartInitializingSingleton`** (L20). Spring calls it once, after all beans exist and **before** the port opens (**tested** with Flyway and JPA). It deletes every claim with no reply.

> **Do not use an `ApplicationRunner`.** At that moment the port is already open (**tested**). A new call could claim its key, and the cleanup would delete that live claim. The call would then roll back with a `500`.

The bean must not be lazy. So do not add `@Lazy`, and do not set `spring.main.lazy-initialization`.

`ProfileCheck` works as in the order service: an `ApplicationContextInitializer`, registered in `META-INF/spring.factories`. It refuses a start without `local` or `test` (DEC-007 decision 23).

### 11.2 Threads

| Work | Threads | Why |
|---|---|---|
| `/v1` and `/_control` requests | Virtual threads: `spring.threads.virtual.enabled: true` | Phase 2 can hold a call for 90 s. A waiting virtual thread costs little |
| Sender, refund timer, cleanup | `ThreadPoolTaskScheduler` bean `taskScheduler`, 3 threads, prefix `stripe-mock-jobs-` | One slow job must not stop the others |

**Why our own pool (L21).** With virtual threads on, Spring Boot runs all fixed-delay jobs on **one** thread. In a test, a fast job ran 2 times in 4 s, because a slow job blocked it. With 3 threads, it ran 39 times.

### 11.3 Stop

`spring.lifecycle.timeout-per-shutdown-phase: 2s` (L24). Normal calls finish in milliseconds. A call that a fault rule holds is cut after 2 s. No data is lost, because each flow survives a stop at any point ([`flows.md`, 9](flows.md#9-stop-and-restart)).

## 12. Configuration

`StripeMockProperties` is one validated, immutable `@ConfigurationProperties` record with nested records.

```yaml
stripe-mock:
  api-key: sk_test_stripe_mock
  webhook:
    url: http://localhost:8083/webhooks/stripe
    signing-secret: whsec_stripe_mock_local   # the same value in the order service
    retry-backoff: [1s, 5s, 25s]
    connect-timeout: 2s
    reply-timeout: 10s
    lease: 15s                                # longer than both timeouts together
    poll-interval: 200ms
  refund:
    fail-delay: 10s
    pending-settle-delay: 10s
    timer-interval: 1s
  idempotency:
    retention: 24h
    cleanup-interval: 1h
  amount:
    minimum-minor: 50                         # PaymentIntent create only

spring:
  threads.virtual.enabled: true
  lifecycle.timeout-per-shutdown-phase: 2s
  jpa: { open-in-view: false, hibernate.ddl-auto: validate }
  datasource.hikari:
    maximum-pool-size: 10
    connection-timeout: 2000                  # milliseconds
    data-source-properties:
      options: "-c lock_timeout=3s -c statement_timeout=5s"
      socketTimeout: 10                       # seconds
  flyway: { default-schema: stripe_mock }     # Flyway creates the schema

server.port: 8084
```

- **`application-local.yml`:** `server.address: 127.0.0.1`, and the datasource of the compose PostgreSQL. The database variables are `STRIPE_MOCK_DB_URL`, `STRIPE_MOCK_DB_USER` and `STRIPE_MOCK_DB_PASSWORD` (COM-139).
- **Flyway** gets its own connection with no statement limit, as in the order service ([its LLD, 9.5](../lld.md#95-migrations)).
- **Constants in code:** the batch sizes 50 and 500, and the 3 tries of a claim. No test changes them.

## 13. Logs and health

Plain text, one line for each `/v1` call and one for each webhook try (L28):

```text
12:00:00.120  INFO [mcat-handler-12] c.c.stripemock.stripeapi.StripeCalls    {label=O-42, requestId=req_A} : payment_intent.confirm pi_A key=K1 → 200
12:00:00.310  INFO [ripe-mock-jobs-1] c.c.stripemock.webhook.WebhookSender   {label=O-42} : evt_1 payment_intent.succeeded try 1 → 200
```

- `logging.pattern.console` in `application.yml` is the pattern of the order service's `application-idea.yml`. It prints the log fields (MDC) in `{…}`.
- `StripeHeadersFilter` sets `requestId` and writes the line of each `/v1` call, so a `401` and a `404` also have one (amended 2026-12-27, COM-142). Its logger and text are `METHOD path key=K → status`. `StripeCalls` (from COM-149) and `WebhookSender` set `label`. `WebhookSender` clears it after each event. For a `/v1` call, `StripeHeadersFilter` clears it, because it writes its line after `StripeCalls` returns (decided 2027-01-01, COM-153).
- `application-idea.yml` holds only `spring.output.ansi.enabled: always`. In the main file, it would write color codes into the log file of `./dev-order-service`.
- An unexpected error is one `ERROR` line with its stack trace.
- **Never logged:** the API key and the signing secret.
- **Health:** Actuator exposes only `health`. Its readiness group contains `readinessState` and `db`. The start script and the test container wait for it. There are no metrics.

## 14. What the code must allow the tests to do

The phase 1 tests are black-box tests over HTTP, written before the code (COM-116, COM-121). They change **configuration**, not the clock (L27). [`spec.md`](spec.md) holds the test lists.

| A test needs | It sets |
|---|---|
| A refund that fails soon | `refund.fail-delay: 200ms`, `refund.timer-interval: 50ms` |
| Fast webhook retries | `webhook.retry-backoff: [100ms, 200ms, 300ms]`, `webhook.poll-interval: 50ms` |
| An event that is not sent yet (restart test) | `webhook.poll-interval: 1h` for the first start |
| An expired key | `idempotency.retention: 1s`, `idempotency.cleanup-interval: 200ms` |

**Hook tests (L32).** The do-nothing hooks never refuse and never skip, so the black-box tests cannot run that code. A few phase 1 tests replace the hook bean with a stub. They know only the hook interfaces of [section 7](#7-the-two-hooks).

| Stub | Expected |
|---|---|
| `Refuse`, `saveForKey = true`, on a confirm | the given reply, no change, and a replay for the same key |
| `Refuse`, `saveForKey = false`, on a confirm | the given reply, no change, and the same key runs again |
| `Refuse` on a `GET` | the given reply |
| A wait in `beforeProcessing` | a call with the same key gets `409` during the wait |
| A wait in `beforeReply` | the change is visible during the wait, and a call with the same key gets the replay |
| `beforeReply` throws, on a confirm | the real `200` |
| `shouldSend` moves the event later and answers `false` | no send before that time, then one send |

So every wait in the code must come from configuration. One small test checks the default values, because the other tests replace them.

A fake clock was rejected. The tests would need your class names, and `stripe-java` compares the signature time with the real clock.

## 15. Choices made in this session

The product owner confirmed L1 to L30 in the COM-113 LLD session on 2026-12-22, and L31 to L33 after the design review on 2026-12-23. L34 to L37 were confirmed in the COM-153 session on 2027-01-01, and L38 and L39 on 2027-01-02.

| # | Point | Answer |
|---|---|---|
| L1 | Depth of this document | The shape, not full code. The hook interfaces are fixed here |
| L2 | Database access | JPA only |
| L3 | Packages | By capability, flat, with `control` apart for phase 2 |
| L4 | Commit or undo | Return a reply to commit, throw to undo |
| L5 | Conflicts in the committed documents | Corrected with new Stripe evidence |
| L6 | Four rules that differed from Stripe | Copied from Stripe (`api.md`, A13) |
| L7 | Claim of a key | `insert … on conflict do nothing`, in its own transaction |
| L8 | Shared steps of a call | One class, `StripeCalls`, and one filter for the API key |
| L9 | Form parameters | One class, `StripeForm`. The last value wins |
| L10 | Unexpected error | Roll back, delete the claim, log, `500 api_error` |
| L11 | Links between entities | Plain IDs |
| L12 | State rules | Methods on the entity: a recorded exception to the root `AGENTS.md` |
| L13 | JSON | Converted to text once, inside the transaction |
| L14 | Test cards | One enum |
| L15 | Caller of an event | A parameter |
| L16 | `/v1` hook | Two methods, with a `Decision` between them |
| L17 | Calls that reach `beforeReply` | Every call that passes the parameter checks |
| L18 | Label | Phase 1 code reads it for every call |
| L19 | Webhook hook | `shouldSend` and `afterSend` |
| L20 | Startup cleanup | `SmartInitializingSingleton` |
| L21 | Threads | Virtual threads for requests, 3 named threads for jobs |
| L22 | How jobs find work | Polling: 200 ms, 1 s, 1 h |
| L23 | Webhook times | Connect 2 s, reply 10 s, lease 15 s |
| L24 | Stop | Wait up to 2 s |
| L25 | Configuration | The keys of section 12 |
| L26 | Database limits | As in the order service |
| L27 | Time in tests | Short real times |
| L28 | Logs | Plain text with label and request ID; health only |
| L29 | Architecture test | Two rules |
| L30 | Phase 2 | Hooks and fault behaviour here; classes and control API in a separate session at COM-119 |
| L31 | Object ID of a replayed create (design review, D1) | Read from the saved text; no new column |
| L32 | Tests of the hook paths (design review, D2) | About seven phase 1 tests with stub hooks |
| L33 | `beforeReply` fails (design review, D3) | Log an `ERROR`, and send the real reply |
| L34 | Wait of `delay after_processing` (COM-153) | `Proceed` carries it. No second read of the rule |
| L35 | Webhook plan (COM-153) | Its own table, `event_delivery_plan`. `event` gets only the status `dropped` |
| L36 | Retry or copy (COM-153) | Count the `webhook_delivery` rows after the first `2xx`. No stored counter |
| L37 | Phase 1 changes (COM-153) | The list of 7.3. `SettleRefund` keeps the refund classes private |
| L38 | Unknown `/_control` path (COM-153) | `404 not-found`, RFC 9457 |
| L39 | Test image (COM-153) | A `Dockerfile` and a Gradle task |

**Known differences from Stripe:**

| Case | Stripe | stripe-mock | Why it is safe |
|---|---|---|---|
| Confirm on a `succeeded` intent | The `400` is not saved for the key (seen) | Saved | `succeeded` never changes, so the retry gets the same error |
| Confirm on a `canceled` intent | A longer message, with `param: payment_method` (seen) | A shorter message | `stripe-java` chooses its exception by the status and `type`. Our code reads the `code` |

## 16. What was tested

On 2026-12-22, small scratch applications ran with Spring Boot 4.1.0, Hibernate 7.4.1, Jackson 3.1.4 and PostgreSQL 18.4. They are not in the repository.

| Fact | Result |
|---|---|
| `insert … on conflict do nothing` in a repository, 8 calls at once | 1 insert |
| `persist` of a duplicate key, then a read in the same transaction | the read fails |
| Save, then delete with `responseStatus is null` | 1 row, then 0 rows |
| `SKIP LOCKED` with `Limit.of(1)` | two transactions got two different events |
| A charge, then its link from the intent, in one commit | accepted by both foreign keys |
| Entity mappings of 8.2 with `ddl-auto: validate` | the start works. Checked for `payment_intent`, `charge`, `idempotency_record` and `event` |
| A time with nanoseconds, saved and read back | not equal in Java. A comparison in SQL still matched |
| Lock wait longer than the limit | `CannotAcquireLockException` |
| Port during `SmartInitializingSingleton`, and during `ApplicationRunner` | closed, then open |
| Startup cleanup with one claim and one saved reply | the claim is deleted, the reply stays |
| Fixed-delay jobs with virtual threads on | one shared thread |
| Unknown path and wrong method in the advice | both reach it |
| A filter on `/v1/*` with no key, on an unknown path | `401` before the `404` |
| `getParameterMap` with bracket names, a repeated name and `₹` | all values correct |
| A `String` reply with `₹` | sent as UTF-8 |

From the source of `stripe-java` 31.2.0: a `POST` without a key gets a random one, and the exception class depends on the status and `type`.

## 17. Open points

1. ~~Phase 2 state on `event`.~~ Closed on 2027-01-01 (COM-153): its own table, `event_delivery_plan` (L35).
2. ~~Errors of an unknown `/_control` path.~~ Closed on 2027-01-01 (COM-153): `404 not-found` (L38).
3. **An empty `Idempotency-Key` header** counts as no key. Stripe's behaviour was not checked, because the CLI adds its own key.
4. ~~An image for JUnit and its health wait.~~ Closed on 2027-01-01 (COM-153): [7.5](#75-the-test-image).
