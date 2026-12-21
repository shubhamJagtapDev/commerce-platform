# Order processing I1 — Low-level design

> **Status:** Proposed, 2026-12-12 ([COM-106](https://shubhamjagtap.atlassian.net/browse/COM-106)). Corrected 2026-12-13 after the review of PR #22 ([section 17](#corrected-after-the-review-of-pr-22))
> **Map:** [Order processing I1 — wayfinder map](https://shubhamjagtap.atlassian.net/browse/COM-91)
> **Builds on:** [`hld.md`](hld.md) (invariants, recovery, edge cases), [`schema.md`](schema.md) (tables, key statements), [`api.md`](api.md) (wire contract), [`flows.md`](flows.md), [`domain-and-states.md`](domain-and-states.md), [`fault-testing.md`](fault-testing.md)
> **Reasons, options and worked examples:** [COM-106 discussion record](discussion-records/2026-12-12-com-106-low-level-design.md)

This document says how the I1 order service is built in code: packages, types, ports, transactions, recovery, limits, threads, configuration and tests. It does not change what the service does. Where it had to correct an earlier document, that document is amended and [section 17](#17-choices-made-in-com-106) names the change.

## Contents

0. [How to read this document](#0-how-to-read-this-document)
1. [The design on one page](#1-the-design-on-one-page)
2. [Packages and module APIs](#2-packages-and-module-apis)
3. [Shared types](#3-shared-types)
4. [Ports and adapters](#4-ports-and-adapters)
5. [Transactions](#5-transactions)
6. [Use cases](#6-use-cases)
7. [Recovery](#7-recovery)
8. [Time budget](#8-time-budget)
9. [Persistence](#9-persistence)
10. [Errors and replies](#10-errors-and-replies)
11. [Threads](#11-threads)
12. [Configuration keys](#12-configuration-keys)
13. [Test support](#13-test-support)
14. [Observability](#14-observability)
15. [Local stack and scripts](#15-local-stack-and-scripts)
16. [Test plan for each slice](#16-test-plan-for-each-slice)
17. [Choices made in COM-106](#17-choices-made-in-com-106)
18. [Edge case coverage](#18-edge-case-coverage)
19. [Extensions E1 and E2](#19-extensions-e1-and-e2)
20. [What was tested, and what is open](#20-what-was-tested-and-what-is-open)

## 0. How to read this document

- **Build a slice:** start at its row in [section 16](#16-test-plan-for-each-slice). It names the classes, the tests and the sections to read.
- Code blocks show the **shape**: names, order of steps and transaction limits. They are not complete code. The coding standard decides the rest.
- `EC`, `C` and invariant numbers (`S6`, `M15`, `O9`) are in [`hld.md`](hld.md). `F` numbers are in [`fault-testing.md`](fault-testing.md). `Q` numbers are schema choices, `A` numbers are API choices, and `L` numbers are the choices of this document ([section 17](#17-choices-made-in-com-106)).
- **T1 to T4** are the transactions in [`hld.md`, section 6](hld.md#6-transactions-and-provider-calls): T1 checkout, T2 start payment, T3 save the PaymentIntent ID, T4 apply the result.

## 1. The design on one page

```mermaid
flowchart TD
    subgraph IN["Entry points"]
        WEB["HTTP controllers<br/>/api/v1, /dev"]
        WH["Webhook controller<br/>/webhooks/stripe"]
        JOB["Timer jobs<br/>order-jobs pool"]
    end
    subgraph ORD["ordering: use cases (own the transactions)"]
        CK["Checkout"]
        PY["Pay"]
        CN["Cancel"]
        DB2["Doorbell"]
        RC["OrderRecovery<br/>decide → do, max 8 steps"]
        ST["PaymentSettlement<br/>the one success rule"]
    end
    subgraph MOD["Other modules (join the transaction)"]
        INV["inventory"]
        PAY["payment"]
        NOT["notification"]
    end
    GW(["PaymentGateway port"])
    SA["StripeAdapter"]
    PROV["Stripe or stripe-mock"]

    WEB --> CK & PY & CN
    WH --> DB2
    JOB --> RC
    DB2 -->|"payment-resolver pool"| RC
    PY --> ST
    RC --> ST
    ST --> INV & PAY & NOT
    CK --> INV
    PY & RC -->|"never inside a transaction"| GW
    SA -. implements .-> GW
    SA --> PROV
```

Seven rules carry the code:

| # | Rule | Where |
| --- | --- | --- |
| 1 | A module's top package is public. Everything below it is private | [2](#2-packages-and-module-apis), L2 |
| 2 | The use case in `ordering` owns the transaction. Other modules join it and never start one | [5](#5-transactions), L4 |
| 3 | A provider call throws if a transaction is open | [4](#4-ports-and-adapters), L4 |
| 4 | Every state change is one guarded SQL statement. Zero rows means "someone else was first" | [9](#9-persistence), L1 |
| 5 | Provider answers are types, not exceptions. "No answer" is a normal answer | [4](#4-ports-and-adapters), L9 |
| 6 | Deciding and doing are separate. The decision has no database and no network | [7](#7-recovery), L8 |
| 7 | Pay and `recover` apply results through the same `PaymentSettlement` | [6.3](#63-applying-a-result-paymentsettlement), L8 |

## 2. Packages and module APIs

### 2.1 Package tree

```text
com.commerce.orderprocessing
├── OrderProcessingApplication
├── shared                      OrderId, OrderNumber, CustomerId, Sku, Quantity, Money
├── platform                    no business rules; every module may use it
│   ├── problem                 OrderingProblem, ProblemException, GlobalProblemHandler
│   ├── persistence             DatabaseTime, Savepoint, DatabaseErrors
│   ├── id                      UuidV7Generator
│   ├── observability           LogContext, LogField, DatabaseGauges
│   └── config                  clock, thread pools, limits, startup checks
│
├── ordering                    PUBLIC: CustomerDirectory, ProductPricing, PricedProduct
│   ├── order                   Order, OrderStatus, CancelReason, OrderRepository, OrderNumberGenerator
│   ├── checkout                Checkout, CheckoutRequestRepository, CheckoutController
│   ├── pay                     Pay, PayReply, PayController
│   ├── cancel                  CancelOrder, CancelController
│   ├── settlement              PaymentSettlement
│   ├── recovery                RecoveryJob, OrderRecovery, RecoveryDecision, NextStep, CheckSchedule
│   ├── webhook                 Doorbell, StripeWebhookController
│   ├── reads                   OrderReads, OrderController, CustomerIdResolver
│   ├── cleanup                 CheckoutRequestCleanup
│   └── dev                     dev-ui only
│
├── inventory                   PUBLIC: StockReservations, ReserveResult, StockAvailability
│   ├── stock                   StockRepository
│   └── dev
│
├── payment                     PUBLIC: PaymentGateway + result types, PaymentAttempts, AttemptView,
│   │                                   Refunds, RefundView, ProviderEvents, PayKey,
│   │                                   ProviderTestControl (dev-ui only)
│   ├── attempt                 PaymentAttemptRepository
│   ├── refund                  RefundRepository
│   ├── event                   ProviderEventRepository, ProviderEventCleanup
│   ├── stripe                  StripeAdapter, StripeWebhookVerifier, TransactionFreeGateway
│   └── dev
│
├── notification                PUBLIC: Notifications                        (JPA)
│   ├── store                   NotificationEntity, NotificationStore
│   └── web                     NotificationController
│
├── devcustomer                 implements CustomerDirectory                 (JPA)
├── devcatalog                  implements ProductPricing                    (JPA)
└── faultinjection              FaultPointAspect; profile fault-injection only
```

- The packages follow the business capability, as the coding standard asks (section 5). There is no service-wide `controller`, `repository` or `dto` package.
- A class in a private sub-package can be `public` in Java, because its own module's top package must see it. The architecture test, not the compiler, keeps other modules out.

### 2.2 Who may use whom

```mermaid
flowchart LR
    ORD["ordering"] --> INV["inventory"]
    ORD --> PAY["payment"]
    ORD --> NOT["notification"]
    DCU["devcustomer"] -->|"implements a port of"| ORD
    DCA["devcatalog"] -->|"implements a port of"| ORD
    DCA --> INV
    FI["faultinjection"] -.->|"test profile"| ORD & PAY
    ALL["every module"] --> SH["shared"]
    ALL --> PL["platform"]
    PL --> SH
```

`ordering` is the only module that calls several others ([`hld.md`, section 4](hld.md#4-modules)). `payment`, `inventory` and `notification` never depend on `ordering`. So each of them can leave in I2 without a change to its callers' direction.

### 2.3 What each module offers

| Module | Public API | Meaning |
| --- | --- | --- |
| `inventory` | `StockReservations.reserve(OrderId, List<StockLine>, Instant expiresAt)` → `ReserveResult` | `Reserved`, or `Insufficient(Sku)` at the first short line |
| | `StockReservations.allocate(OrderId)`, `.release(OrderId)` | Close every `ACTIVE` reservation, in SKU order |
| | `StockReservations.isActive(OrderId)` | The success rule's third question |
| | `StockAvailability.of(Collection<Sku>)` | Advisory only |
| `payment` | `PaymentAttempts` | `find`, `start`, `savePaymentIntent`, and one guarded method for each state change |
| | `Refunds` | `create`, `ofOrder`, and one guarded method for each state change |
| | `ProviderEvents` | `verify(rawBody, signature)` → `VerifiedEvent`; `store(VerifiedEvent)` → `EventReceipt` |
| | `PaymentGateway` | The port to the provider ([section 4](#4-ports-and-adapters)) |
| `notification` | `Notifications.orderConfirmed(…)`, `.stockUnavailable(…)` | Written in the caller's transaction |
| `ordering` | `CustomerDirectory`, `ProductPricing` | Ports that the dev modules implement |

These are concrete classes. An interface exists only at a real boundary (coding standard, section 5): `PaymentGateway`, `CustomerDirectory` and `ProductPricing`.

### 2.4 Architecture tests (slice S1)

One test class, `ArchitectureRulesTest`, with ArchUnit 1.4.2. Catalog has the same kind of test.

| # | Rule | Catches |
| --- | --- | --- |
| 1 | No class outside module X uses a class in `X.*..` (its sub-packages) | `pay` uses `payment.attempt.PaymentAttemptRepository` |
| 2 | The module dependencies are only the arrows in 2.2, with no cycle | `payment` calls `ordering` |
| 3 | Only `payment.stripe` uses `com.stripe..` | A Stripe type in a use case |
| 4 | `ordering.recovery.RecoveryDecision`, `NextStep` and `shared` use no Spring, JDBC or HTTP class | A query inside a decision |
| 5 | JPA (`jakarta.persistence..`) only in `notification`, `devcustomer` and `devcatalog`. `JdbcClient` only in `ordering`, `inventory`, `payment` and `platform.persistence` | Two styles in one module |
| 6 | Only `GlobalProblemHandler` maps exceptions to replies | A second error format |
| 7 | No class outside `faultinjection` uses it | Test code in a use case |

```java
@ParameterizedTest
@ValueSource(strings = {"ordering", "inventory", "payment", "notification", "devcustomer", "devcatalog"})
void subPackagesOfAModuleArePrivate(String module) {
    noClasses().that().resideOutsideOfPackage(ROOT + "." + module + "..")
            .and().resideOutsideOfPackage(ROOT + ".faultinjection..")
            .should().dependOnClassesThat().resideInAPackage(ROOT + "." + module + ".*..")
            .check(applicationClasses());
}
```

The tests read Java, not SQL. A repository in `ordering` could still write `SELECT … FROM payment.refund` in a string. So one more test reads the SQL text blocks of each module and fails on another module's schema name. The database side of the wall is the schema boundary test in [`schema.md`, section 2](schema.md#what-a-schema-does-not-do).

📚 [ArchUnit user guide](https://archunit.org/userguide/html/000_Index.html): read "package dependency checks", then "cycle checks" · [Baeldung introduction](https://www.baeldung.com/java-archunit-intro)

## 3. Shared types

A type enters `shared` only if **two or more modules use it** and it **depends only on the JDK** (L3).

| Type | Holds | Refuses |
| --- | --- | --- |
| `OrderId`, `CustomerId` | `UUID value` | `null` |
| `OrderNumber` | `String value` | Anything but `ORD-YYMM-XXXXXX` |
| `Sku` | `String value` | Blank, or longer than 64 characters |
| `Quantity` | `int value` | Less than 1 |
| `Money` | `long amountMinor`, `Currency currency` | A negative amount. `plus` and `times` refuse mixed currencies and overflow |

```java
public record Quantity(int value) {
    public Quantity {
        if (value < 1) {
            throw new IllegalArgumentException("A quantity is at least 1");
        }
    }
}
```

- These are Value Objects: a wrong value cannot exist, so no later code checks it again.
- The API limit of 99 units on one line is an API rule ([`api.md`, 2.9](api.md#29-limits)), so it stays in the request DTO, not in `Quantity`.
- Types that one module uses stay there: `PaymentAttemptId`, `RefundId`, `PayKey` and `ProviderPaymentId` in `payment`; `CheckoutKey` in `ordering`; `NotificationId` in `notification`. Every status enum stays in its module.

**IDs.** `UuidV7Generator` wraps `java-uuid-generator` and is the only place that makes an ID (B4). Tests replace it to get known IDs.

**Time.** One injected `Clock`. `DatabaseTime.now(clock)` cuts the value to microseconds, because PostgreSQL stores microseconds and Java can hold nanoseconds. Without the cut, a value that we wrote and then read back is not equal ([section 7.6](#76-writing-next_check_at)).

## 4. Ports and adapters

```mermaid
flowchart LR
    subgraph core["Our words"]
        UC["Pay, OrderRecovery"]
        PG(["PaymentGateway"])
        CD(["CustomerDirectory"])
        PP(["ProductPricing"])
    end
    TF["TransactionFreeGateway<br/>throws if a transaction is open"]
    SA["StripeAdapter"]
    UC --> PG
    UC --> CD
    UC --> PP
    TF -. implements .-> PG
    TF --> SA
    DCU["devcustomer<br/>later: identity-access"] -. implements .-> CD
    DCA["devcatalog<br/>later: catalog over HTTP"] -. implements .-> PP
```

### 4.1 `PaymentGateway`

```java
public interface PaymentGateway {
    CreateResult create(CreatePayment command);
    ConfirmResult confirm(ConfirmPayment command, PaymentToken token);
    RetrieveResult retrieve(ProviderPaymentId id);
    CancelResult cancel(ProviderPaymentId id);
    CreateRefundResult createRefund(CreateRefund command);
    RefundResult retrieveRefund(ProviderRefundId id);
}
```

`CreatePayment`, `ConfirmPayment` and `CreateRefund` carry the provider idempotency keys. `payment` builds them (`AttemptView.createCommand()`), so `ordering` never sees or assembles a key.

| Result type | Cases | Case means |
| --- | --- | --- |
| `CreateResult` | `Created(id)` · `Refused(code)` · `NoAnswer` | `Refused`: no PaymentIntent exists (Q15) |
| `ConfirmResult` | `Succeeded` · `Declined(code)` · `Rejected(code)` · `NoAnswer` | `Rejected`: the provider did not try the card, for example a used token (C5) |
| `RetrieveResult` | `Succeeded` · `Declined(code)` · `NotCharged` · `Canceled(declineCode?)` · `NoAnswer` | `NotCharged`: `requires_payment_method` with no error, or `requires_action` (C4) |
| `CancelResult` | `Canceled` · `AlreadySucceeded` · `NoAnswer` | `Canceled` also covers "already cancelled" |
| `CreateRefundResult` | `Created(id)` · `Refused(code)` · `NoAnswer` | `Refused`: no refund exists (Q15). `Created` says nothing about success (RV1, below) |
| `RefundResult` | `Succeeded` · `Pending` · `Failed(reason)` · `NoAnswer` | The state of the refund now. Only a retrieve returns it |

**Why a refund create never returns "succeeded" (RV1).** Stripe answers a repeated create with its **saved first reply**. That reply can be old:

| Time | What happens | What we would save from the create reply |
| --- | --- | --- |
| 0:00 | We ask for a refund of ₹1,499. Stripe answers `succeeded`, but the reply is lost | Nothing: `PENDING`, no refund ID |
| 2:00 | The bank refuses the money. At Stripe, the refund is now `failed` | — |
| 2:05 | `recover` repeats the create with the same key. Stripe sends the saved reply: `succeeded` | `SUCCEEDED`: **wrong**. The shopper has no money, and no alert fires |

So a create gives only the ID, and `recover` then retrieves the refund. The retrieve says `failed`, and the alert fires. The type has no `Succeeded` case, so no code can make this mistake. The PaymentIntent create has the same shape: `Created(id)`, then a retrieve.

Each type is a `sealed interface` with records. A `switch` that forgets a case does not compile:

```java
switch (gateway.confirm(command, token)) {
    case ConfirmResult.Succeeded ok      -> …
    case ConfirmResult.Declined declined -> …
    case ConfirmResult.Rejected rejected -> …
    case ConfirmResult.NoAnswer none     -> …      // never "declined"
}
```

### 4.2 `StripeAdapter`: how a Stripe answer becomes our word

**What we send.** The SDK builds the HTTP request, but it does not choose our payment options (RV2).

| Call | Parameters |
| --- | --- |
| Create | `amount`, `currency`, `metadata[order_id]`, `automatic_payment_methods[enabled]=true`, `automatic_payment_methods[allow_redirects]=never` |
| Confirm | `payment_method` for a `pm_*` token, or `confirmation_token` for a `ctoken_*` token |
| Refund create | `payment_intent`, `amount` |

```java
PaymentIntentCreateParams.builder()
        .setAmount(amount.amountMinor())
        .setCurrency("inr")
        .putMetadata("order_id", orderId.toString())
        .setAutomaticPaymentMethods(AutomaticPaymentMethods.builder()
                .setEnabled(true)
                .setAllowRedirects(AllowRedirects.NEVER)       // no method that leaves our page
                .build())
        .build();
```

- **Why `allow_redirects=never`.** Without it, Stripe can allow payment methods that send the shopper to another site, such as a bank page. Stripe then requires a `return_url`. We send none, because I1 has no redirect flow. The spike saw the result: the confirm gets `400 invalid_request_error` ([observed behaviour](spikes/stripe/observed-behaviour.md)). Every real payment would fail.
- **Why not `payment_method_types=card`.** The spike saw the next API version refuse that parameter.
- **Why tests did not show it.** stripe-mock did not copy this `400`. Now it must (DEC-007), and S4 also sends one real payment to Stripe test mode.

**What we read.**

| Call | Stripe answer | Our result |
| --- | --- | --- |
| Create | `200` | `Created(pi_…)` |
| | `400` or `402`, but not `idempotency_error` | `Refused(code)`. With no `code`, the error `type` |
| Confirm | `200 succeeded` | `Succeeded` |
| | `402` (`CardException`) | `Declined(decline_code)` |
| | `200 requires_action` (not reachable with I1 tokens) | `Rejected("requires_action")`: the request cancels it (C4) |
| | `400`, but not `idempotency_error` | `Rejected(code)` |
| Retrieve | `succeeded` | `Succeeded` |
| | `requires_payment_method` with `last_payment_error` | `Declined(decline_code)` |
| | `requires_payment_method` with no error, or `requires_action` | `NotCharged` |
| | `canceled` | `Canceled(decline code or none)` |
| | `processing` | `NoAnswer` |
| Cancel | `200`, or `400 payment_intent_unexpected_state` with intent `canceled` | `Canceled` |
| | `400 payment_intent_unexpected_state` with intent `succeeded` | `AlreadySucceeded` |
| Refund create | `200`, with any status | `Created(re_…)` |
| | `400` or `402`, but not `idempotency_error` | `Refused(code)` |
| Refund retrieve | `succeeded`, `pending`, `failed` | `Succeeded`, `Pending`, `Failed` |
| **Any call** | Timeout, connection error, `5xx`, `409`, `424`, `429` | `NoAnswer` |
| **Any call** | `401` or `403` | Throws `PaymentProviderMisconfigured`: our API key is wrong. That is a defect, not a payment result |
| **Any call** | Anything that this table does not name, for example `404` or a new status | `NoAnswer` plus an `ERROR` log |

- `409 idempotency_key_in_use` is `NoAnswer`: our first try can still be running at Stripe.
- `idempotency_error` is `NoAnswer` plus an `ERROR` log: we sent a different body with the same key, so the true state is not known.
- After a `401` or `403` in Pay, the attempt is already committed (M2). The request answers `500`. `recover` finds the attempt after the grace period. So the order is not lost, and the `ERROR` log shows the wrong key.
- After a `401` or `403` in `recover`, no state changes. The order is due again when its lease ends.

**Only a true refusal is final (RV3).** The table names the refusals. Everything else stays open and is tried again. The earlier rule was the opposite: every `4xx` was a refusal, with a short list of exceptions.

Worked example: Stripe has two kinds of API key. A secret key (`sk_…`) can do everything. A restricted key (`rk_…`) can do only what we select in the Dashboard, and [Stripe recommends it](https://docs.stripe.com/keys/restricted-api-keys). An operator creates a restricted key and forgets the refund permission. Ten refunds are due, and each refund call gets `403`.

| | Earlier rule | Now |
| --- | --- | --- |
| Meaning of `403` | "Stripe refuses this refund" | "Our key is wrong" |
| The ten refunds | `FAILED`, which is final (M12) | Stay `PENDING`; `ERROR` log |
| After the key is corrected | A person repairs ten refunds | The job completes all ten |

- The adapter sends `metadata[order_id]` on every create. The same attempt always produces the same body, so a replay never causes `idempotency_error`.
- `client_secret` stops here: no result type has a field for it (B5).

### 4.3 `TransactionFreeGateway`

A small decorator around the adapter. It is the `PaymentGateway` bean that use cases receive. The adapter itself is not a bean.

```java
private static void refuseOpenTransaction() {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
        throw new IllegalStateException("A payment provider call inside a database transaction");
    }
}
```

This turns rule S6 from a review item into a failing test.

### 4.4 `CustomerDirectory` and `ProductPricing`

```java
public interface CustomerDirectory { boolean exists(CustomerId id); }

public interface ProductPricing {
    /** Prices the SKUs that exist. An unknown SKU is absent from the map. */
    Map<Sku, PricedProduct> priceOf(Collection<Sku> skus);
}
public record PricedProduct(Sku sku, String name, Money unitPrice) {}
```

One call returns all SKUs, so the later HTTP adapter makes one request, not one for each line. Use cases call both ports **before** a transaction starts.

## 5. Transactions

### 5.1 Three styles, one rule for each

| Style | Used by | Why |
| --- | --- | --- |
| `TransactionTemplate` | Use cases with several steps: `Checkout`, `Pay`, `Doorbell`, `OrderRecovery` | The code shows each start and end. A `@Transactional` method called from its own class gets **no** transaction, with no warning |
| `@Transactional` | Use cases with one transaction: `CancelOrder`, reads, each cleanup batch | The coding standard's normal choice (section 6.3) |
| `@Transactional(propagation = MANDATORY)` | Methods of `inventory`, `payment`, `notification` and `PaymentSettlement` that change data | They fail if nobody opened a transaction, so a half-done change cannot commit alone |

There is one transaction manager, `JpaTransactionManager`. `JdbcClient` uses its connection, so a JPA write and a SQL write commit or roll back together. A test proved it ([section 20](#20-what-was-tested-and-what-is-open)).

### 5.2 Every transaction

**Lock order (S7).** The order row comes first. Stock rows come after it, in SKU order. The clock is read after the order lock (O8).

Only stock rows are shared between orders, so only they need an order among themselves. The attempt, reservations and refunds belong to one order. Only the holder of that order's lock changes them, so their sequence is free. The success rule uses this: it changes the attempt before the stock ([6.3](#63-applying-a-result-paymentsettlement)).

| Transaction | Owner | Steps in order | Commits |
| --- | --- | --- | --- |
| Find a stored answer | `Checkout` | Read `checkout_request` | — |
| **T1** checkout | `Checkout` | Claim the key → compare the total → savepoint → order, lines → `StockReservations.reserve` → outcome | Order + reservations, or only the outcome |
| **T2** start payment | `Pay` | Lock the order → clock → checks (A23) → `PaymentAttempts.start` → `next_check_at` = now + grace | Attempt `CREATED` |
| **T3** save the ID | `Pay` | Lock the order → `savePaymentIntent` → read the attempt and `cancel_requested_at` | PaymentIntent ID |
| **T4** apply a result | `Pay` | Lock the order → one `PaymentSettlement` method | One result |
| Decline, part 1 | `Pay` | Lock the order → attempt `DECLINED`, PaymentIntent open → next check | The decline, before the cancel call |
| Cancel | `CancelOrder` | Lock the order → decide → release, or save the request | `CANCELLED`, or `cancel_requested_at` |
| Doorbell | `Doorbell` | `ProviderEvents.store` → make the order due | Event + `next_check_at` |
| Claim | `RecoveryJob`, resolver | One `UPDATE … SKIP LOCKED RETURNING` | The lease |
| Snapshot | `OrderRecovery` | Read order, attempt, refunds (`REPEATABLE READ`, read only) | — |
| Apply | `OrderRecovery` | Lock the order → one `PaymentSettlement` method or refund change → next check | One guarded change |
| Cleanup batch | Each cleanup | Delete up to 500 rows | One batch |

All writes run under `READ COMMITTED` (DEC-004 rule 10). Order reads that use more than one query run under `REPEATABLE READ`, read only.

### 5.3 The savepoint in T1

T1 must undo the order and its reservations, but keep the claimed key ([`schema.md`, 7.1](schema.md#71-t1-checkout-claim-the-key-then-reserve-under-a-savepoint-q4)).

> **Tested:** Spring's `PROPAGATION_NESTED` does **not** work here. With `JpaTransactionManager` and Hibernate it throws `NestedTransactionNotSupportedException`. With the default settings, the message is "Transaction manager does not allow nested transactions by default". With nested transactions switched on, it is "JpaDialect does not support savepoints".

So T1 sends the two SQL statements itself, through a small class in `platform.persistence`:

```java
public final class Savepoint {
    public static Savepoint set(JdbcClient db, String name) { … }   // SAVEPOINT reserve_lines
    public void rollBack() { … }                                    // ROLLBACK TO SAVEPOINT reserve_lines
}
```

This is safe because T1 touches only `ordering` and `inventory`, and both use `JdbcClient`. There is no JPA memory that could keep the removed order. Architecture rule 5 keeps it so. The savepoint name is a constant in the code, never input.

## 6. Use cases

### 6.1 Checkout

```java
public CheckoutReply place(CheckoutCommand command) {
    RequestHash hash = RequestHash.of(command);

    Optional<StoredAnswer> stored = requests.find(command.customerId(), command.key());
    if (stored.isPresent()) {
        return replay(stored.get(), hash, command);                // 1. a retry never needs a price
    }
    PricedCart cart = priceOrRefuse(command);                      // 2. no transaction is open

    Placed placed = tx.execute(status -> claimAndReserve(command, hash, cart));   // 3. T1
    return placed instanceof Placed.AlreadyClaimed claimed
            ? replay(claimed.answer(), hash, command)
            : reply(placed);
}
```

```mermaid
flowchart TD
    A["1. Stored answer for this key?"] -->|"yes"| R["replay"]
    A -->|"no"| P["2. Ask ProductPricing"]
    P -->|"unknown SKU"| E400["400 invalid-request<br/>nothing stored"]
    P --> T["3. T1: claim the key"]
    T -->|"0 rows: another request finished first"| R
    T -->|"waited more than 2 s"| E409a["409 idempotency-key-in-progress"]
    T -->|"claimed"| C{"total = expectedTotal?"}
    C -->|"no"| O1["outcome PRICE_CHANGED, commit<br/>409 price-changed"]
    C -->|"yes"| S["savepoint → order → lines → reserve by SKU"]
    S -->|"a line is short"| O2["roll back to the savepoint<br/>outcome INSUFFICIENT_STOCK, commit<br/>409 insufficient-stock"]
    S -->|"all reserved"| O3["outcome ORDER_CREATED, commit<br/>201"]
```

- **Why step 1 is first.** A shopper's `201` is lost, and the product is then removed from the catalog. The retry must still return the order, not "unknown SKU" (O1).
- **Why step 2 is outside.** `ProductPricing` becomes an HTTP call later. A slow catalog must not hold a database connection and stock locks (L5).
- `replay` first compares the hash. A different hash gives `422`. `PRICE_CHANGED` asks `ProductPricing` again for the current prices (Q4b), also outside a transaction. If a product was removed in the meantime, no total exists. The reply is then `400 invalid-request` with `UNKNOWN` for that SKU, as for a new checkout.
- The claim runs with `SET LOCAL lock_timeout` = the key wait, then `SET LOCAL lock_timeout = DEFAULT`. SQLState `55P03` **during the claim** becomes `409 idempotency-key-in-progress`. Anywhere else it is `503` ([section 9.4](#94-database-errors)).
- `OrderNumberGenerator` makes the number. Zero rows from the insert gives one new try. A second miss throws, and T1 rolls back ([`schema.md`, 7.2](schema.md#72-the-order-number-retry-q5)).

### 6.2 Pay

```java
public PayReply pay(PayCommand command) {
    PayStart start = tx.execute(s -> startPayment(command));                        // T2
    if (start instanceof PayStart.Replay) {
        return replyFrom(command.orderId(), REPLAYED);                              // C8a: no provider call
    }
    AttemptView attempt = ((PayStart.Started) start).attempt();

    switch (gateway.create(attempt.createCommand())) {
        case CreateResult.Refused refused -> apply(o -> settlement.createRefused(o, refused.code()));
        case CreateResult.NoAnswer none   -> apply(settlement::unknown);
        case CreateResult.Created created -> {
            switch (tx.execute(s -> saveId(attempt, created.id()))) {                   // T3
                case CONFIRM        -> confirm(attempt, created.id(), command.token());
                case CANCEL_REQUEST -> closeUncharged(attempt, created.id());           // C14
                case TAKEN_OVER     -> { }                                              // recover was first
            }
        }
    }
    return replyFrom(command.orderId(), FIRST);                                     // O11: committed state
}
```

| Confirm answer | What the request does |
| --- | --- |
| `Succeeded` | T4: `settlement.succeeded` |
| `Declined` | Saves the decline, cancels the PaymentIntent, then T4: `settlement.closed`. If the cancel gets no answer, `recover` finishes it (F11). `AlreadySucceeded` → `settlement.succeeded` |
| `Rejected` | `closeUncharged`: cancels, then T4: `settlement.closed`. If the cancel gets no answer, the attempt stays `CREATED`, the reply is `202`, and `recover` closes it (C5) |
| `NoAnswer` | T4: `settlement.unknown` |

- **One reply rule.** `replyFrom` reads the committed attempt and order, and maps them with the table in [`api.md`, 3.3](api.md#33-post-apiv1ordersorderidpayment-attempts). The first reply, a replay, and a request that `recover` overtook all use it (C9, O11).
- **The token** is a method argument only. `PaymentToken.toString()` returns a fixed text, so a log line cannot leak it.
- **A database failure in T3** throws before the confirm, so no money can move without a saved ID (O12).
- **`TAKEN_OVER`.** T3 saved no ID, or the attempt is no longer `CREATED`. Example: the server pauses for 3 minutes after the create. The grace period is over, and `recover` has already replayed the create and saved the ID. The request then sends no confirm and answers from the current order.
- `apply(…)` opens T4, locks the order and calls one settlement method.

**Unknown, and a doorbell that rang during the call.** A webhook or a cancel can set `next_check_at = now` while Pay waits. A plain "now + 30 s" would delete that signal. So `settlement.unknown` writes the **earlier** of the two times:

```sql
UPDATE ordering.orders
   SET status = 'PAYMENT_UNKNOWN', next_check_at = LEAST(next_check_at, :firstCheck), updated_at = :now
 WHERE id = :orderId AND status = 'AWAITING_PAYMENT';
```

### 6.3 Applying a result: `PaymentSettlement`

This class holds every rule that turns a provider answer into order, stock, attempt, refund and notification changes. Pay and `recover` both use it. Each method needs an open transaction and a locked order.

| Method | Attempt (guard) | Order and stock |
| --- | --- | --- |
| `succeeded` | `CREATED`, `UNKNOWN` or `DECLINED` → `SUCCEEDED` | The success rule, below |
| `declined(code)` | `CREATED` or `UNKNOWN` → `DECLINED`, PaymentIntent open | No change to stock. Next check by age |
| `closed(declineCode?)` | `DECLINED`: set `intent_closed_at`. `CREATED` or `UNKNOWN`: `NOT_CHARGED`, or `DECLINED` and closed if the provider's `canceled` answer carries a decline (C4) | `CANCELLED`, release |
| `createRefused(code)` | `CREATED` or `UNKNOWN` → `NOT_CHARGED` with the code | `CANCELLED`, release, `ERROR` log |
| `unknown` | `CREATED` → `UNKNOWN` | `PAYMENT_UNKNOWN`. Who writes the next check: the table below |
| `expired` | No attempt exists | `CANCELLED (RESERVATION_EXPIRED)`, release |

**The success rule** ([`domain-and-states.md`](domain-and-states.md#success-rule)). The guarded attempt change comes first, because the M10 trigger refuses a refund for an attempt that is not `SUCCEEDED`.

```java
@Transactional(propagation = MANDATORY)
public void succeeded(LockedOrder order, AttemptView attempt) {
    if (!attempts.markSucceeded(attempt.id())) {
        return;                                                    // someone else applied it (O9)
    }
    if (order.isCancelled()) {
        refunds.create(attempt, LATE_SUCCESS);                     // F17
    } else if (order.cancelRequested()) {
        cancel(order, CUSTOMER_CANCELLED);
        refunds.create(attempt, RefundReason.CUSTOMER_CANCELLED);  // F20 (a)
    } else if (stock.isActive(order.id())) {
        orders.confirm(order.id(), DatabaseTime.now(clock));       // the order is locked (O8)
        stock.allocate(order.id());
        notifications.orderConfirmed(order.reference());           // same transaction (O6)
    } else {
        cancelWithoutRelease(order, STOCK_UNAVAILABLE);
        refunds.create(attempt, RefundReason.STOCK_UNAVAILABLE);
        notifications.stockUnavailable(order.reference());         // F30, L12
    }
}
```

**The cancel reason** for `closed` and `createRefused`: `CUSTOMER_CANCELLED` if a cancel was requested (C2). Otherwise `PAYMENT_DECLINED` for a declined attempt and `PAYMENT_NOT_COMPLETED` for the rest.

**Who sets `next_check_at`.** It must never be `null` while a refund is `PENDING`, or a crash would lose the refund. So the caller writes it in the same transaction:

| Result | Pay (T4) writes | `recover` writes |
| --- | --- | --- |
| `CONFIRMED` | `null` | `null` |
| `CANCELLED`, no refund | `null` | Nothing yet: it keeps its lease, and the last step writes `null` |
| `CANCELLED` with a refund `PENDING` | `now`: the job creates the refund within about 30 s | Nothing yet: it keeps its lease, and the next step creates the refund |
| `PAYMENT_UNKNOWN` | The earlier of the saved time and now + 30 s ([6.2](#62-pay)) | The wait by age, **at every unanswered check**, over its own lease value ([7.6](#76-writing-next_check_at)) |

**The second unanswered check.** The order is already `PAYMENT_UNKNOWN`, so the guarded state change finds 0 rows. That is normal. `recover` still writes the next check, with its own statement. Without that write, the order would come back at the end of each 2-minute lease and never reach the hourly wait.

**A refund that becomes `FAILED`** writes one `WARN` log with the refund ID and order ID, after the commit. The guarded change works once, so each failed refund gives one log ([section 14](#14-observability)).

### 6.4 Cancel

One `@Transactional` method. It calls no provider, so it needs no template.

| Locked order | Change | Reply |
| --- | --- | --- |
| `CONFIRMED` | None | `409 order-not-cancellable` |
| `CANCELLED` | None | `200`, the order as it is (EC47) |
| Live attempt, no request yet | `cancel_requested_at = now`, `next_check_at = now` | `202` |
| Live attempt, request exists | None (EC46) | `202` |
| No live attempt | `CANCELLED (CUSTOMER_CANCELLED)`, release | `200` |

### 6.5 Webhook doorbell

```java
public void ring(byte[] rawBody, String signature) {
    VerifiedEvent event = events.verify(rawBody, signature);       // no database; 400 if wrong
    Optional<OrderId> woken = tx.execute(s -> storeAndMakeDue(event));
    woken.ifPresent(resolver::submit);                             // only after the commit
}
```

- The submit is a plain call **after** `tx.execute` returns. The commit has then happened, so the resolver thread always sees the new `next_check_at`. A transaction event listener would add an indirection with no gain.
- `storeAndMakeDue` returns an empty value for a duplicate, an unknown order, an unused type, and a payment event of a `CONFIRMED` order ([`flows.md`, 6](flows.md#6-webhook-doorbell)).
- A full queue rejects the task. The doorbell counts it and still answers `200`, because the order is due in the database (W5, F29).
- The controller takes `byte[]`, because the signature covers the exact bytes ([`api.md`, 3.7](api.md#37-post-webhooksstripe)).

### 6.6 Reads and dev endpoints

| Use case | Notes |
| --- | --- |
| `CustomerIdResolver` | The one place that reads `X-Customer-Id`. I4 changes only this class |
| `OrderReads` | `REPEATABLE READ`, read only. Refunds and `paymentInProgress` come through the public API of `payment` |
| `Notifications` reads | JPA |
| `/dev/**` | In the module that owns the data, under the `dev-ui` profile. `POST /dev/recovery-runs` calls `recoveryJob.runOnce()` |
| `POST /dev/orders/{id}/faults`, the journal in `GET /dev/orders/{id}` | `ordering.dev` checks that the order exists, else `404`. It then calls `ProviderTestControl` of `payment`, which calls stripe-mock's `/_control` with the order ID as the label (L13). `payment` cannot do the check: before Pay, it has no row for the order |

## 7. Recovery

### 7.1 Who calls whom

```mermaid
sequenceDiagram
    participant J as RecoveryJob (order-jobs)
    participant D as Doorbell → payment-resolver
    participant C as OrderClaims
    participant R as OrderRecovery
    participant X as RecoveryDecision (pure)
    participant G as PaymentGateway
    participant S as PaymentSettlement
    loop until nothing is due, or 5 minutes
        J->>C: claim the next due order
        C-->>J: order ID + lease
        J->>R: recover(order, lease)
    end
    D->>C: claim this order
    D->>R: recover(order, lease)
    loop at most 8 steps
        R->>R: read a snapshot
        R->>X: decide(snapshot, knowledge, now)
        X-->>R: NextStep
        opt provider step
            R->>G: call, no transaction open
        end
        R->>S: apply in a short transaction
    end
```

### 7.2 The job

```java
public RecoveryRun runOnce() {
    Instant stopAt = ticker.now().plus(limits.maxRunTime());       // 5 minutes
    RunCounter counter = new RunCounter();
    while (ticker.now().isBefore(stopAt)) {
        Optional<ClaimedOrder> next = claims.nextDue();            // one order, its own lease
        if (next.isEmpty()) {
            break;
        }
        counter.add(recoverSafely(next.get()));
    }
    heartbeat.runFinished();                                       // only reached if no claim failed
    return counter.result();
}

private Outcome recoverSafely(ClaimedOrder order) {
    try (var ignored = LogContext.with(LogField.ORDER_ID, order.id().value())) {
        try {
            return recovery.recover(order);
        } catch (Exception failure) {                              // never Throwable: see 13.1
            LOGGER.error("Recovery failed", failure);              // orderId is a log field
            return Outcome.FAILED;                                 // its lease ends; the order is due again
        }
    }
}
```

| Point | Design |
| --- | --- |
| Claim | One order for each claim, with its own 2-minute lease (L7). The statement in [`schema.md`, 7.5](schema.md#75-lease-claim) takes one row (`id = (SELECT … LIMIT 1 …)`) |
| Log field | The `catch` is inside the `LogContext` block. Java closes a resource before it runs the `catch` of the same `try`, so the `ERROR` line would have no `orderId` there |
| Order of work | Oldest `next_check_at` first |
| End of a run | Nothing is due, or 5 minutes passed. The current order is finished; no new one starts |
| One bad order | Caught, logged, counted. The run goes on. The order is due again when its 2-minute lease ends. So a 5-minute run can take it up to three times, at about 0:00, 2:00 and 4:00. That is safe, because every change is guarded |
| The claim fails (database down) | The exception ends the run. `heartbeat.runFinished()` is not called, so the stalled check sees it. The scheduler's caller logs and counts it |
| Time | `ticker` is the real clock and only limits the run. Decisions use the injected `Clock` |
| Two instances | `SKIP LOCKED` gives them different orders (EC39) |
| Shutdown | The job finishes the current order. If the process stops earlier, the lease ends and the order is due again (EC40) |

**The stalled check** runs each minute on its own thread. If `now − lastFinishedAt` is more than 10 minutes, it writes a `WARN` log, and the gauge shows the age. Before the first run, the start time of the application counts.

```text
Longest healthy gap = 30 s wait + 5 min run + one last order (40 s) ≈ 6 min   <   10 min
```

**What a slow provider costs (RV5).** One line handles both provider calls and the release of expired stock. So a provider that does not answer delays expired carts too.

*How much time the job has.* A full cycle is a 300 s run and a 30 s wait:

```text
Cycles in one hour:  3,600 s ÷ 330 s ≈ 10.9
Working time:        10.9 × 300 s    ≈ 3,270 s
```

*How much time one stuck payment needs.* With the waits of [7.5](#75-when-is-the-next-check), it is checked 8 times in its first hour: at 1:17, 2:17, 4:17, 6:17, 11:17, 16:17, 31:17 and 46:17. Each check is one retrieve.

| The provider | One check | One stuck payment, first hour | The job is full at |
| --- | --- | --- | --- |
| Healthy (0.3 s, an assumption) | 0.3 s | Usually settled in one check | No concern |
| Connects, but never answers | 5 s | 8 × 5 = 40 s | 3,270 ÷ 40 ≈ 81 stuck payments an hour |
| The connection is also slow | 2 + 5 = 7 s | 8 × 7 = 56 s | 3,270 ÷ 56 ≈ 58 stuck payments an hour |

These numbers are for the first hour, one server, and no other work. Older payments are still checked each hour, so the limit falls in a long outage. In the sixth hour at 7 s: 8 checks for a new payment + 5 for the older ones = 13. Then 3,270 ÷ (13 × 7) ≈ 36 new stuck payments an hour.

*Worked example.* The provider hangs, and 60 shoppers an hour click Pay. The checks need 60 × 56 = 3,360 s, but the job has 3,270 s. The queue grows. A cart that nobody paid for expires at 12:10, but it waits behind the checks. Its stock stays reserved, and other shoppers see "sold out". No run hangs, so the stalled alert stays silent.

*What we do.* The alert "Orders overdue" measures the real delay ([section 14](#14-observability)). It does not depend on these estimates.

| Option | Effect | Verdict |
| --- | --- | --- |
| One line, with an alert | Simple. A person learns of the delay | **I1** |
| A second line for expiry only | Expired stock never waits for the provider. One more claim statement and one more thread | The first step if the alert fires in practice |
| Several workers | More checks in parallel, and more calls to a provider that already has a problem | Later, with evidence |

### 7.3 The decision

`RecoveryDecision.decide` is a static method with no database, no network and no clock of its own. Its inputs:

| Input | Content |
| --- | --- |
| `OrderSnapshot` | Order state, `expires_at`, `cancel_requested_at`, the attempt, the refunds |
| `Knowledge` | What **this run** has learned from the provider: the last state of the PaymentIntent, and which refunds it has checked. It starts empty |
| `now` | From the injected `Clock` |

`Knowledge` is necessary because a retrieve changes no row. Without it, the next step would be "retrieve" again, for ever.

The first matching row wins:

| # | Situation | `NextStep` |
| --- | --- | --- |
| **No attempt** | | |
| 1 | Not final, `now >= expiresAt` | `ExpireOrder` |
| 2 | Not final, `now < expiresAt` | `WaitUntil(expiresAt)` |
| **Live attempt** (also on a final order, F17) | | |
| 3 | The provider said `Succeeded` or `AlreadySucceeded` | `ApplySuccess` |
| 4 | `CREATED`, younger than grace, no PaymentIntent ID | `WaitUntil(end of grace)` |
| 5 | `CREATED`, younger than grace, not retrieved in this run | `RetrievePayment` |
| 6 | `CREATED`, younger than grace, any other answer | `WaitUntil(end of grace)`: the Pay request still owns it |
| 7 | The provider gave no answer in this run | `MarkUnanswered`: `CREATED` → `UNKNOWN`; a `DECLINED` attempt keeps its state (C1). Next check by age. This ends the run for the order |
| 8 | Our cancel worked, or the provider says `Canceled` | `CloseAttempt` (with the decline code, if the provider sent one) |
| 9 | `DECLINED`, PaymentIntent open | `CancelPayment` |
| 10 | No PaymentIntent ID | `ReplayCreate` |
| 11 | Not retrieved in this run | `RetrievePayment` |
| 12 | The provider said `Declined` | `RecordDecline`, then row 9 in the next step |
| 13 | The provider said `NotCharged` | `CancelPayment` |
| **Final order, no live attempt** | | |
| 14 | A refund is `PENDING`, and it had no answer or is still pending in this run | `WaitUntil(next refund check by age)` |
| 15 | A refund is `PENDING` with no provider ID | `CreateRefund` (same key every time). It saves only the ID, so row 16 is next (RV1) |
| 16 | A refund is `PENDING` with a provider ID | `RetrieveRefund` |
| 17 | A refund is `SUCCEEDED` and not checked in this run | `RetrieveRefund` (F22). No answer: `WaitUntil(next refund check by age)` |
| 18 | Nothing is left | `Settled`: `next_check_at = null` |

Notes on the rows:

- **Rows 4 to 6 are the new rule for a young payment (L11).** A young attempt is due early only because a webhook or a cancel woke it. We act only on `succeeded`. Any other answer can be a confirm that is still on its way.
- **Row 17.** A final order with no `PENDING` refund is due only after a refund webhook. So one retrieve for each refund is correct and bounded.
- **Row 7** writes two things: the guarded state change, and the next check by age. The second write happens at every unanswered check ([6.3](#63-applying-a-result-paymentsettlement)).
- **Row 15.** The refund stays `PENDING` until a retrieve gives its real state. A saved create reply can be old.
- **Row 10.** `Created` saves the ID, and the next step retrieves. `Refused` applies `settlement.createRefused` (Q15, F34).
- `recover` can never cancel a young `CREATED` attempt: rows 4 to 6 come before rows 7 to 13.

### 7.4 The executor

`OrderRecovery.recover` is the loop around the decision:

```java
public Outcome recover(ClaimedOrder claim) {
    Knowledge knowledge = Knowledge.none();
    for (int step = 1; step <= MAX_STEPS; step++) {                // 8
        OrderSnapshot snapshot = snapshots.read(claim.id());
        NextStep next = RecoveryDecision.decide(snapshot, knowledge, now(), policy);
        switch (next) {
            case NextStep.RetrievePayment s -> knowledge = knowledge.with(gateway.retrieve(s.id()));
            case NextStep.CancelPayment s   -> knowledge = knowledge.with(gateway.cancel(s.id()));
            case NextStep.ReplayCreate s    -> knowledge = replayCreate(snapshot, knowledge);
            case NextStep.ApplySuccess s    -> apply(snapshot, settlement::succeeded);
            // … one line for each step
            case NextStep.WaitUntil s       -> { return waitUntil(claim, s.time()); }
            case NextStep.Settled s         -> { return settle(claim); }
        }
    }
    LOGGER.error("Recovery used {} steps for order {}", MAX_STEPS, claim.id());
    return Outcome.FAILED;                                         // the lease ends; due again
}
```

- **Read again after the lock.** `apply` opens a transaction, locks the order, reads the attempt again and calls the settlement. If another worker was first, the guard changes nothing, and the next decision sees the new state (O9).
- **`recover` never confirms.** `OrderRecovery` calls `create`, `retrieve`, `cancel`, `createRefund` and `retrieveRefund`. There is no `Confirm` step in `NextStep` (M15).
- **Eight steps.** The longest normal chain has seven: replay create → retrieve → cancel (refused: paid) → apply success → create refund → retrieve refund → settled. It makes five provider calls.

### 7.5 When is the next check

`CheckSchedule` is one pure method (L10). `age` is the time since the attempt or the refund was created.

| Age | Wait |
| --- | --- |
| Under 1 minute | 30 s |
| 1 to 2 minutes | 1 min |
| 2 to 5 minutes | 2 min |
| 5 to 15 minutes | 5 min |
| 15 to 60 minutes | 15 min |
| Over 1 hour | 1 hour |

Worked example, F12 (the provider is down, and Pay gave up at 0:47):

```text
0:47 → +30 s → 1:17 → +1 m → 2:17 → +2 m → 4:17 → +2 m → 6:17 → +5 m → 11:17 → +5 m → 16:17 → +15 m → … hourly
```

With several `PENDING` refunds, the youngest one gives the wait, so a new refund is not checked at the pace of an old one.

### 7.6 Writing `next_check_at`

| Writer | Writes | Guard |
| --- | --- | --- |
| Claim | now + lease | `next_check_at <= now` |
| `recover`, a future time | The wait | Only over its own lease value ([`schema.md`, 7.5](schema.md#75-lease-claim)) |
| `recover`, settled | `null` | Also only over its own lease value: a refund webhook during the last step must keep the order due |
| Pay, unknown | now + 30 s | The earlier time wins ([6.2](#62-pay)) |
| Doorbell, cancel | now | — |

> **Correction to `schema.md` 7.5.** It said that a write of `null` needs no test. That is true for a `CONFIRMED` order. For a `CANCELLED` order, a `refund.failed` webhook can arrive while `recover` settles the order. A plain `null` would delete that signal, and the failed refund would stay unseen (F32's result, without a lost event). The `CASE` is now used for both writes.

The lease value is the one that `RETURNING` gave back, never a value that Java computed. A test writes a lease with nanoseconds and checks that the `CASE` still matches.

## 8. Time budget

### 8.1 Provider calls

The timeouts are set for each request through `RequestOptions`. The tries are counted by our adapter ([below](#who-repeats-a-call-and-why-also-after-a-429)). Connect timeout: 2 s for every call.

| Call | Reply timeout | Tries in Pay | Tries in `recover` |
| --- | --- | --- | --- |
| Create | 5 s | 2 | 1 |
| Confirm | 10 s | 2 | never |
| Cancel | 5 s | 1 | 1 |
| Retrieve | 5 s | — | 1 |
| Refund create, refund retrieve | 10 s, 5 s | — | 1 |

```text
Pay, worst:      create 2×(2+5) + confirm 2×(2+10) + cancel (2+5) + two waits (at most 2×1)    = 47 s
recover, worst:  create (2+5) + retrieve (2+5) + cancel (2+5) + refund (2+10) + its retrieve (2+5) = 40 s
```

| Value | Setting | Rule |
| --- | --- | --- |
| Grace period | 2 min | At least twice the Pay worst case (DEC-004 rule 15). It also covers the database waits of T2 to T4 |
| Lease | 2 min | At least twice the `recover` worst case |

- **Two tries in Pay,** because only Pay can confirm (M15). One short network fault must not cancel a sale. Both tries use the same key.
- **One try in `recover`,** because the job is the retry owner there (coding standard, section 11).
- The second try after a timeout often gets `409`: the first one still runs at the provider. That is `NoAnswer`, and `recover` or the webhook settles it.
- A reply timeout in Java limits the silence between bytes, not the whole call. These numbers are design values. S3 measures them.

#### Who repeats a call, and why also after a `429`

**The rule.** In Pay, `StripeAdapter` sends a create or a confirm at most **two** times, with the same idempotency key. Between the two it waits a random time from 0.5 to 1 s. It sends the second one after a timeout, a connection error, `409`, `5xx` or `429`. Nothing else repeats a call (RV8).

**What a `429` is.** Stripe says "too many requests now". It did not process our call. It also does not save a `429` for the key, so the same key can succeed a moment later (F08).

**Why one more try is worth it.** Only Pay can confirm a payment (M15). `recover` can only look, and it cancels a payment that was never charged. So without a second try, one short limit loses a good sale:

| Time | One try | Two tries |
| --- | --- | --- |
| 0.0 s | The confirm gets `429` | The confirm gets `429` |
| 0.8 s | — | The same confirm, the same key: `succeeded` |
| 1 s | Reply `202`, order `PAYMENT_UNKNOWN` | Reply `201`, order `CONFIRMED` |
| About 1 min | `recover` finds "not charged" and cancels. The shopper has a good card and no order | — |

This is most likely when it costs most: many shoppers buy at the same moment, and Stripe limits us.

| Question | Answer |
| --- | --- |
| Can it charge twice? | No. Both tries have one key, and Stripe acts once for one key (M1) |
| Why not three or more tries? | Each try adds load to a provider that says "too much". The shopper also waits, and the grace period would have to grow |
| Why a random wait? | Shoppers who were refused together would otherwise come back together and be refused again |
| Why not for the cancel, or in `recover`? | The job comes back to them anyway. Nothing is lost |
| Does the time budget change? | No. A try after a `429` is one of the two tries that the 47 s already count |

**Why our adapter, and not the SDK.** `stripe-java` 31.2.0 repeats connection errors, `409` and `5xx`. It repeats a `429` only when Stripe's reply contains `Stripe-Should-Retry: true` (read in its `HttpClient.shouldRetry`). If we keep its retries and add our own, they multiply: 2 × 2 = 4 confirms of 12 s each, which is 48 s for the confirm alone. The coding standard forbids that (section 11: one retry owner, a bounded total, a random wait). So `maxNetworkRetries` is `0` for every call, and one small loop in the adapter counts the tries.

**A trap below the SDK.** The SDK uses `HttpURLConnection`. The JDK silently sends a POST a second time when the server closes the connection with no reply. A test on JDK 25 showed two requests for one call. The key keeps the money safe, but our count would be wrong. The start command sets `-Dsun.net.http.retryPost=false`. The same test then showed one request.

### 8.2 Database

| Wait | Limit | Where it is set |
| --- | --- | --- |
| The same checkout key | 2 s | `SET LOCAL` in T1 |
| A free connection | 2 s | Hikari `connection-timeout` |
| Any other lock | 3 s | Connection options |
| One statement | 5 s | Connection options |
| The network | 10 s | Driver `socketTimeout` |

The limits grow from the inside to the outside, so the most exact error comes first.

> **Tested trap.** T1 resets `lock_timeout` to its default after the claim. With the 3 s limit in the **connection options**, the default is 3 s. With a `SET` after connecting (for example Hikari `connection-init-sql`), the default is `0`, which means **no limit**.

### 8.3 Startup check

The service refuses to start, and names the setting, when one of these is false:

- key wait ≤ lock wait < statement limit < network limit;
- grace ≥ 2 × the Pay worst case (tries and waits included);
- lease ≥ 2 × the `recover` worst case;
- stalled alert > run limit + lease + delay between runs;
- the Stripe URL uses `https`, except in the profiles `local` and `test`;
- `sun.net.http.retryPost` is `false` ([8.1](#who-repeats-a-call-and-why-also-after-a-429));
- nothing goes around the limits of 8.2. `ORDER_DB_URL` does not set `socketTimeout` or `options`, because the driver prefers the URL. Hikari's `jdbc-url` and `connection-init-sql` are not set. The connection options hold only `lock_timeout` and `statement_timeout`;
- the connection wait is more than 0, because Hikari reads 0 as "no limit";
- the two Stripe secrets are present and contain no space. The refusal never prints their values.

The check runs before the first database connection, so a refused start changes nothing. The profile rule of [section 12](#12-configuration-keys) runs first of all.

## 9. Persistence

### 9.1 One style for each module

| Module | Style | Why |
| --- | --- | --- |
| `ordering`, `inventory`, `payment` | `JdbcClient` | Guarded updates, `RETURNING`, `ON CONFLICT`, `SKIP LOCKED`, a savepoint |
| `notification`, `devcustomer`, `devcatalog` | JPA | Simple inserts and reads |

Never both on one table (architecture rule 5).

### 9.2 `JdbcClient` conventions

```java
private static final String CONFIRM = """
        UPDATE ordering.orders
           SET status = 'CONFIRMED', next_check_at = NULL, updated_at = :now
         WHERE id = :orderId AND status IN ('AWAITING_PAYMENT', 'PAYMENT_UNKNOWN')
        """;

boolean confirm(OrderId orderId, Instant now) {
    return db.sql(CONFIRM)
            .param("orderId", orderId.value())
            .param("now", DatabaseTime.toDatabase(now))
            .update() == 1;
}
```

- One SQL text block for each statement, with the schema name. It is the same text as the row in the [query register](database-query-register.md).
- A guarded change returns a `boolean`. The caller must use it.
- Reads map to a record: `query(OrderRow.class)`. Spring fills it by column name. Tested: snake case, enums, `timestamptz` to `Instant`, and `uuid` to `OrderId`.
- **An `Instant` is refused as an input value** by the PostgreSQL driver. `DatabaseTime.toDatabase` converts it to `OffsetDateTime` in UTC.
- The gauge query writes `live` as a word in the SQL, not as a parameter, so PostgreSQL can use the partial index.

### 9.3 JPA conventions

- `open-in-view: false`, `ddl-auto: validate`, and `@Table(schema = …)` on each entity.
- IDs come from our generator, so a new row uses `persist`, not `save`. `save` would first read the row.
- A write in a shared transaction calls `flush` at once. Then a duplicate notification fails at that line, not later at the commit.
- Tested: `JdbcClient` sees a JPA row in the same transaction after the `flush`, and one rollback removes both.

### 9.4 Database errors

`DatabaseErrors` reads the SQLState from the cause chain. Class names alone are not enough: a test showed that a lock timeout arrives as `UncategorizedSQLException`.

| Failure | Spring exception (tested) | SQLState | Reply |
| --- | --- | --- | --- |
| Lock wait during the checkout claim | `UncategorizedSQLException` | `55P03` | `409 idempotency-key-in-progress` |
| Any other lock wait | `UncategorizedSQLException` | `55P03` | `503` |
| Statement too slow | `QueryTimeoutException` | `57014` | `503` |
| Deadlock (not expected: S7) | — | `40P01` | `503`, `ERROR` log |
| No connection: pool empty | `CannotCreateTransactionException`, `CannotGetJdbcConnectionException` | — | `503` |
| No connection: server down | The same classes | `08001`: the pool copies the state of its last try | `503` |
| Connection lost, also during the commit | `DataAccessResourceFailureException` | `57P01`, `08xxx` | `503` |
| Connection lost inside a transaction | `JpaSystemException`, root cause "Connection is closed" | — | `503` |
| A broken constraint | `DataIntegrityViolationException` and its subclasses | `23xxx` | `500`, `ERROR` log: a guard found a bug |

**Why a lost connection has two rows.** Inside a transaction, the rollback also fails, and its exception replaces the first one. That second exception has no SQLState, so the handler must also know its class (tested in COM-110).

A `503` after a lost connection does not mean that nothing was saved. The commit can have worked ([`hld.md`, Database outage](hld.md#database-outage)). So no code calls the provider after such an error (O12).

### 9.5 Migrations

`V001` to `V006` as in [`schema.md`, section 9](schema.md#9-migrations). Each slice adds the migration of its module. The seed data is in a separate Flyway folder, `db/dev-seed`, that only the `local` profile adds to `spring.flyway.locations`.

**Migrations have their own connection settings (RV9).** By default, Flyway uses the pool of the application, with its 5 s statement limit and 10 s network limit. Those limits are right for a request and wrong for a migration.

Worked example, E1: `CREATE UNIQUE INDEX CONCURRENTLY` on a large attempt table needs 40 s. PostgreSQL stops it after 5 s (`57014`) and leaves an `INVALID` index. The migration fails, and the service does not start. A test on PostgreSQL 18.4 showed the error and the invalid index.

| Limit | Requests | Migrations | Why |
| --- | --- | --- | --- |
| Statement | 5 s | None | An index build can be long |
| Network | 10 s | None | The same |
| Lock | 3 s | 3 s | A migration that waits for a table lock also stops the requests behind it. It is better to fail and try again |

With its own `spring.flyway.url`, Spring Boot gives Flyway a separate connection (read in `FlywayAutoConfiguration`, 4.1.0). The lock limit is in `spring.flyway.init-sqls`, not in the URL: a second `?` in a URL that already has parameters would be lost with no warning. An index built with `CONCURRENTLY` must wait for older transactions, and the lock limit also stops that wait (tested: `55P03`). So such a script starts with `SET lock_timeout = 0`. It blocks no writes while it waits.

## 10. Errors and replies

- **One list.** `OrderingProblem` holds every problem type of [`api.md`, section 5](api.md#5-problem-type-catalogue), with its status and title.
- **One exception.** Use cases throw `ProblemException(OrderingProblem, members)`. `GlobalProblemHandler` is the only `@RestControllerAdvice`. It also maps validation errors, `413`, `415`, the database errors of [9.4](#94-database-errors), and the fallback `500`.
- **An expected outcome is not an exception.** `PayReply` and `CheckoutReply` are sealed types. The controller turns them into a status and a body. `402` carries the order as a problem member.

| Where a violation is found | Code |
| --- | --- |
| A field of the body or a header | Bean Validation on the request record → `violations` |
| An unknown customer | `CustomerIdResolver` → `UNKNOWN` |
| An unknown SKU | `Checkout`, after `priceOf` → `UNKNOWN` |
| The same SKU twice | `Checkout`, before any database call → `DUPLICATE` |

The body size limit (16 KiB for shoppers, 256 KiB for the webhook) is a servlet filter. It also counts the bytes that arrive, because a chunked request has no `Content-Length`.

## 11. Threads

| Pool | Threads | Queue | Work | When full |
| --- | --- | --- | --- | --- |
| HTTP requests | Virtual threads | — | Requests. The connection pool limits the database work | Wait 2 s for a connection, then `503` |
| `order-jobs` | 4 | — | Recovery job, stalled check (it also checks the other alerts), two cleanups | Cannot: four jobs, four threads |
| `payment-resolver` | 2 | 100 | `recover` at once after a webhook | Reject, count, log. The job does it (W5) |

```mermaid
flowchart LR
    subgraph OJ["order-jobs (4 threads)"]
        A["recovery job<br/>30 s after the last run"]
        B["stalled check<br/>every minute"]
        C["checkout cleanup<br/>every hour"]
        D["event cleanup<br/>every hour"]
    end
    subgraph PR["payment-resolver (2 threads, queue 100)"]
        E["recover after a webhook"]
    end
```

- **Why a pool of our own.** With virtual threads on, Spring Boot runs all fixed-delay jobs on **one** scheduler thread. A hanging recovery job would then also stop the stalled check that must report it (L17).
- Both pools are bounded and named, as the coding standard requires (section 11).
- **Cleanup.** Each one deletes 500 rows, commits, and repeats until a batch has fewer than 500 rows. Each one belongs to the module that owns the table, so the event cleanup leaves with `payment` in I2.
- In tests the timer jobs are off. Tests call `runOnce()`.

## 12. Configuration keys

All keys are in `application.yml` and bind to validated, immutable `@ConfigurationProperties` records.

```yaml
commerce.order-processing:
  checkout:
    reservation-ttl: 10m               # DEC-004 rule 12
    key-wait: 2s                       # 8.2
    request-retention: 24h             # Q4a
  payment:
    grace-period: 2m                   # 8.1
    stripe:
      base-url: ${STRIPE_BASE_URL}     # no default: a missing value stops the start
      api-key: ${STRIPE_API_KEY}       # never in the repository
      webhook-secret: ${STRIPE_WEBHOOK_SECRET}
      webhook-tolerance: 5m            # EC64
      connect-timeout: 2s
      reply-timeout: { create: 5s, confirm: 10s, cancel: 5s, retrieve: 5s, refund: 10s }
      pay-tries: { create: 2, confirm: 2 }   # counted by the adapter; SDK retries are 0
      pay-retry-wait: { min: 500ms, max: 1s }
    event-retention: 30d               # Q8
  recovery:
    delay: 30s
    lease: 2m
    max-run-time: 5m
    stalled-after: 10m
    unresolved-alert-after: 6h         # C3; payments and refunds
    overdue-alert-after: 5m            # RV5
  resolver: { threads: 2, queue-capacity: 100 }
  jobs: { threads: 4, cleanup-interval: 1h, cleanup-batch-size: 500 }

spring:
  threads.virtual.enabled: true
  jpa: { open-in-view: false, hibernate.ddl-auto: validate }
  datasource.hikari:
    maximum-pool-size: 10
    connection-timeout: 2000           # milliseconds; Hikari has no duration form
    data-source-properties:
      options: "-c lock_timeout=3s -c statement_timeout=5s"
      socketTimeout: 10                # seconds
  flyway:                              # its own connection: 9.5
    url: ${spring.datasource.url}
    user: ${spring.datasource.username}
    password: ${spring.datasource.password}
    init-sqls: "SET lock_timeout = '3s'"

server.port: 8083
management.endpoint.health.group.readiness.include: readinessState,db
```

Constants in code, not configuration: the 8 steps of `recover` and the wait table of [7.5](#75-when-is-the-next-check). They are part of the logic, and a test fixes them.

**Why the Stripe URL has no default (RV10).** Suppose that the main file named the local stripe-mock address, and a production start forgot to replace it. The service would start normally, but no call would reach Stripe. Every payment would become `PAYMENT_UNKNOWN`. Now the start fails at once and names the missing key.

| Profile | Effect | In production |
| --- | --- | --- |
| `local` | `base-url: http://127.0.0.1:8084` (stripe-mock), seed data | No |
| `dev-ui` | `/dev/**` and the prototype page; binds `127.0.0.1` | Startup refuses (B3, EC77) |
| `fault-injection` | `FaultPointAspect` | Startup refuses (B3, EC77) |
| `test` | Timer jobs off, short provider timeouts | No |

**What counts as production.** `dev-ui` and `fault-injection` need `local` or `test`, and `prod`, `prd` or `stg` always refuses them. A start with no such profile also counts as production, so a forgotten profile is safe.

## 13. Test support

### 13.1 Fault points

Business code has no test line. One aspect, loaded only in the `fault-injection` profile, crashes before or after a call between two beans (L14).

```java
@Aspect
@Component
@Profile("fault-injection")
class FaultPointAspect {
    @Before("execution(* com.commerce.orderprocessing.payment.PaymentGateway.create(..))")
    void attemptCreatedCommit() { crashIfArmed(AFTER_ATTEMPT_CREATED_COMMIT); }

    @AfterReturning("execution(* com.commerce.orderprocessing.payment.PaymentGateway.confirm(..))")
    void confirmReply() { crashIfArmed(AFTER_CONFIRM_REPLY_BEFORE_SAVE); }

    @AfterReturning("execution(* com.commerce.orderprocessing.ordering.settlement.PaymentSettlement.succeeded(..))")
    void confirmTransaction() { crashIfArmed(CONFIRM_TRANSACTION_BEFORE_COMMIT); }

    @Before("execution(* com.commerce.orderprocessing.ordering.recovery.OrderRecovery.recover(..))")
    void claimed() { crashIfArmed(RECOVER_AFTER_CLAIM); }
}
```

| Point | What is true at the crash | Used by |
| --- | --- | --- |
| `after-attempt-created-commit` | T2 is committed. The provider got no call | F24 |
| `after-confirm-reply-before-save` | The provider charged. We saved nothing | F17, F25, F30 |
| `confirm-transaction-before-commit` | Order, stock, attempt and notification are written but not committed | F26 |
| `recover-after-claim` | The lease is committed. `recover` did not start | F27 |

Three rules keep this honest:

1. **`InjectedCrash` extends `Error`.** Our code catches `Exception`, never `Throwable`. So the fake crash passes every handler, as a real stop would, and Spring rolls the transaction back.
2. **An armed point must be reached** (T1). The shared test helper fails if a point is still armed at the end. This catches a renamed method.
3. **The four targets stay separate beans.** AOP sees only calls from one bean to another.

`faultPoints.arm(…)` works once. In a demo (`dev-ui` and `fault-injection`), the point calls `Runtime.halt` instead of throwing.

The dependency is `spring-boot-starter-aspectj` (Spring Boot 4 has no `spring-boot-starter-aop`).

### 13.2 The scenario label is the order ID

```mermaid
sequenceDiagram
    participant T as Test
    participant O as Order service
    participant M as stripe-mock
    T->>O: checkout
    O-->>T: order A1
    T->>M: rule for label A1: lose the confirm reply, 1 time
    T->>O: pay A1
    O->>M: create, metadata[order_id]=A1
    M->>M: A1 has a rule
    O->>M: confirm
    M--xO: charged, reply lost
```

- The service needs no header, no column and no test code (L13). It sends `metadata[order_id]` in production too.
- Checkout never calls the provider. So a test always has time to set its rule between checkout and Pay.
- stripe-mock's own tests have no order. They keep `metadata[scenario]`, which is internal to stripe-mock.

### 13.3 Test values

| Setting | Test value | Why |
| --- | --- | --- |
| `Clock` | A clock that the test moves | No test waits for grace or a backoff |
| Grace, lease, TTL | As in production | The test moves the clock past them |
| Connect and reply timeouts | 500 ms | A lost reply costs half a second |
| Tries in Pay | **1** | The journal then shows exactly one create and one confirm, as the scenarios expect |
| Wait between two tries | 0 | No test waits for it |
| Timer jobs | Off | `recoveryJob.runOnce()` is an explicit step |

Two scenarios test the second try on purpose, with `pay-tries: 2`:

| Scenario | Expected |
| --- | --- |
| F08 (a): `429` one time | 2 confirm calls with one key, 1 charge, `CONFIRMED`. The second call comes from our adapter |
| F06 (b), new: the first confirm reply is lost, with two tries | 2 confirm calls with one key: the second gets `409` or the saved reply. 1 charge, never 2 |

### 13.4 The contract test

Each MockMvc test of an API operation also checks the request and the reply against the YAML (L15):

```java
mockMvc.perform(post("/api/v1/checkouts") … )
        .andExpect(status().isCreated())
        .andExpect(openApi().isValid(contract));
```

- Library: `com.atlassian.oai:openapi-request-validator-mockmvc:3.0.0`, test scope only. S1 proves that it works here. Fallback: the `networknt` validator with our own helper.
- Do not add `networknt` 3 next to it: the library brings version 2 of the same classes.
- A test that sends a wrong request on purpose checks only the reply.
- `ContractCoverageTest` compares the mapped endpoints with the operations in both YAML files. A list "not built yet" names the operations of later slices. Each slice removes its own, and S11 leaves the list empty.

### 13.5 Shared test helpers

| Helper | Does |
| --- | --- |
| `OrderAssertions` | The allowed combinations ([`domain-and-states.md`, 8](domain-and-states.md#8-allowed-combinations)), the orphan check, the reserved-counter audit |
| `Journal` | Reads stripe-mock's journal for an order. Fails if a fault rule was not applied (T1) |
| `StripeMockContainer` | Starts the stripe-mock image. Its webhook URL points to the test's port on the host |
| `@FaultScenario` | The scenario ID for the [catalog check](fault-testing.md#10-catalog-check-every-row-has-a-test) |

The webhook port must be known before the container starts. So the test base class chooses a free port first, and uses it for the service and for `Testcontainers.exposeHostPorts`.

## 14. Observability

Names for the signals that the HLD requires ([`hld.md`, section 9](hld.md#9-observability-and-alerts)):

| Signal | Name | Labels |
| --- | --- | --- |
| Stage timers | `order.reserve`, `payment.provider.call`, `order.confirm`, `order.recover` | `result`; for provider calls also `operation` |
| Checkout and Pay outcomes | `order.checkout.outcome`, `payment.attempt.outcome` | `result` |
| Oldest order that is not final | `order.open.oldest.age` | — |
| Most overdue order: now − the oldest due `next_check_at` | `order.overdue.age` | — |
| Oldest live attempt | `payment.attempt.live.oldest.age` | — |
| Live attempts over 6 hours | `payment.attempt.unresolved` | — |
| Oldest pending refund | `payment.refund.pending.oldest.age` | — |
| Pending refunds over 6 hours | `payment.refund.unresolved` | — |
| Failed refunds not handled | `payment.refund.failed.open` | — |
| Time since the last finished job run | `recovery.job.last.finished.age` | — |
| Job run failures, order failures | `recovery.job.failures`, `recovery.order.failures` | — |
| Resolver rejections | `payment.resolver.rejected` | — |
| Event for an unknown order | `payment.event.unknown.order` | — |
| `503` replies | `order.service.unavailable` | — |

- An order ID, customer ID or key is never a label. `orderId`, `paymentAttemptId` and `checkoutKey` are log fields (MDC). `recover` and the resolver set them too.
- A gauge reads the database at most once every 30 s, so a fast scraper cannot load it.
- The parts are in `platform.observability`. `LogContext.with(LogField.ORDER_ID, …)` sets a log field for one block. `DatabaseGauges.register(…)` makes a gauge with the 30 s rule. After a failed read, the gauge has no value.
- Every log line is one JSON object in the ECS format (`logging.structured.format.console: ecs`), in every profile except `idea`. The `idea` profile is only for a run from IntelliJ IDEA. It writes plain text that shows the log fields. `ProfileCheck` refuses it in production, because the log collector needs JSON.
- The test helper `MeterLabels` fails on an ID in a label. It also refuses any label except `result` and `operation` on our own meters.

### Alerts: one for each case (RV4)

In I1, an alert is a `WARN` log and a gauge. Two kinds need different rules.

| Kind | Alerts | When the log is written |
| --- | --- | --- |
| **One case** | Refund failed; payment unresolved; refund unresolved | Once for **each** refund or payment, with its ID |
| **The whole service** | Orders overdue; recovery job stalled; database unavailable | Once when the limit is passed. Again only after the value was normal in between |

**Why the first kind must not watch one number.** Two examples of a rule that fires "when the limit is passed":

| | What happens | Old rule | Now |
| --- | --- | --- | --- |
| Failed refunds | Monday: refund A fails, the count goes from 0 to 1 | Log | Log for A |
| | Tuesday: refund B fails, the count goes from 1 to 2 | **Silent**: the limit was already passed | Log for B |
| Oldest payment | Payment C can never be settled (F31). The oldest age stays over 6 hours | Log | Log for C |
| | A week later, payment D also passes 6 hours | **Silent**: C is still the oldest | Log for D |

- **Refund failed:** the code that changes the refund writes the log ([6.3](#63-applying-a-result-paymentsettlement)).
- **Unresolved:** each minute, the check looks for rows that passed 6 hours **since the last check**. After a restart, it reports every row over the limit one time.
- **Who checks.** The stalled check runs each minute on its own thread. It first tests the stalled alert, which needs no database. Then it tests the others.
- **Orders overdue** fires when the most overdue order is more than 5 minutes late. With a healthy provider, an order waits about 30 s. Five minutes is half of the 10-minute hold, so a person learns of the delay before it doubles the hold.
- **An order that always fails** does not look overdue, because each claim moves its time. The counter `recovery.order.failures` and its `ERROR` log show it.

**Closing a failed refund.** What the person does for the shopper is still map fog. After it is done, this statement removes the refund from the gauge:

```sql
UPDATE payment.refund SET failure_handled_at = now(), updated_at = now()
 WHERE id = :refundId AND status = 'FAILED' AND failure_handled_at IS NULL;
```

## 15. Local stack and scripts

```text
./dev-order-service start
  ├── PostgreSQL       the container of ./dev, 127.0.0.1:55432
  ├── stripe-mock      127.0.0.1:8084   database stripe_mock
  └── order service    127.0.0.1:8083   database order_processing, profiles local, dev-ui
```

| Command | Does |
| --- | --- |
| `start` | Starts PostgreSQL, creates the two databases if they are missing, starts both applications |
| `infra` | Does the first two steps of `start`, and starts no application. Then the order service runs from IntelliJ IDEA (`docs/development/intellij-idea-run-configurations.md`) |
| `stop` | Stops the two applications. PostgreSQL stays, because other services can use it |
| `status` | Shows what runs |
| `reset` | Drops and creates only `order_processing` and `stripe_mock` |
| `test` | `check` of the order service and stripe-mock, plus the contract, boundary and secret checks |
| `verify` | Readiness, the schema boundary and orphan checks, and from S10 the Postman flows |

- `init-databases.sh` runs only on an empty volume. Its SQL skips what exists, so `start` runs it again for the two new databases. No existing volume needs a reset.
- `./dev test` and `./dev verify` do not change. The root `check` includes both new projects, so CI tests everything. CI also runs `./dev-order-service start` and `verify`.
- **stripe-mock image for JUnit.** The **root** build file makes the order service's `test` task depend on the image task of `:tools:stripe-mock`. The order service's own build file never names that project, so the boundary script stays green (B2).
- **Seed data** (folder `db/dev-seed`, profile `local`): three customers, and products that show each case.

| SKU | On hand | Shows |
| --- | --- | --- |
| `MUG-01` | 100 | A normal order |
| `TEE-02` | 0 | Sold out |
| `SNEAKER-03` | 1 | Two shoppers, one item |

## 16. Test plan for each slice

Each slice is done when its tests and all earlier tests pass. "Contract" means the checks of [13.4](#134-the-contract-test) for the operations of that slice.

| Slice | Builds | Unit tests (no Spring) | Database and fault tests |
| --- | --- | --- | --- |
| **S1** skeleton | Packages, `shared`, `platform`, schemas, seeds, `./dev-order-service`, CI step | Shared types; `DatabaseTime` | Architecture rules 1–7; SQL schema-name test; schema boundary test; orphan check; limits in force after the reset; `Savepoint` with `JpaTransactionManager`; JPA and `JdbcClient` commit and roll back together; startup checks; a migration that runs longer than 5 s; contract tool trial; profiles refused in production (EC77) |
| **S2** checkout | `Checkout`, `inventory`, order read, dev lists, error handler | `RequestHash`; `OrderNumberGenerator`; price comparison; violations | F01, F02, F03; savepoint example; price changed; order number collision; replay after the product was removed, for an order (L5) and for `PRICE_CHANGED` (`400`, `UNKNOWN`); key wait → `409`; other lock wait → `503`; outage tests EC78, EC82, EC88; contract |
| **S3** stripe-mock | `tools/stripe-mock`, its image | Its state machine and idempotency rules | Its own `/v1` and `/_control` tests with `stripe-java`; label from `order_id` and from `scenario`; `stripe-java` time limits measured, with SDK retries off and `retryPost` off; a confirm without `allow_redirects=never` gets `400` |
| **S4** pay | `Pay`, `PaymentSettlement`, `payment`, `StripeAdapter`, `TransactionFreeGateway` | Every row of [4.2](#42-stripeadapter-how-a-stripe-answer-becomes-our-word), also an unknown status; the two tries and their wait; the success rule; cancel reasons; reply mapping | F00, F10, F19, F33; a provider call inside a transaction fails; T3 finds that `recover` was first; a `403` changes no state; no token or `client_secret` in the logs; outage tests EC79–EC81, EC87; contract. **By hand, not in the merge gate:** one good and one declined card against Stripe test mode, because stripe-mock cannot prove our parameters |
| **S5** recovery | `RecoveryJob`, `OrderRecovery`, `RecoveryDecision`, stalled check, checkout cleanup, fault points, `order-jobs` | **Every row of [7.3](#73-the-decision)**; `CheckSchedule` at each limit; the 8-step limit | F04–F09, F06 (b), F11, F12, F18, F24, F25, F27, F31 (a), F34 (a); one bad order does not stop a run; a run stops at its time limit; a hanging job raises the stalled alert; a slow provider raises the overdue alert; a second and third unanswered check write the exact next time (F12); lease with nanoseconds; outage test EC84–EC86; cleanup batches |
| **S6** webhook | `Doorbell`, verifier, `payment-resolver`, event cleanup | Event type mapping | F13–F16, F28, F29; raw-body fixture ([`api.md`, 3.7](api.md#37-post-webhooksstripe)); a young payment: confirmed on `succeeded`, unchanged on every other answer (L11); EC69–EC72, EC83; contract |
| **S7** cancel, refunds | `CancelOrder`, `Refunds` | Cancel table; refund rows of 7.3 | F17, F20–F23, F30 (money part), F31 (b), F32, F34 (b) and (c); two failed refunds give two logs; a `refund.failed` event during the last step keeps the order due (7.6); EC42–EC48; contract |
| **S8** notifications | `notification` | — | F26; notification checks in F00, F25 and F30; a duplicate fails at the write; contract |
| **S9** observability | Section 14. The signals of section 14 are built in the slice that builds the measured code; S9 checks that every signal exists and explains one stuck order. | — | Each signal changes when it must; no ID in a label; explain one stuck order from logs and metrics |
| **S10** Postman | Flows, `/dev` faults, arm endpoint | — | A fault rule for an unknown order gets `404`, also before Pay; the `P` scenarios over HTTP; `verify` runs them |
| **S11** prototype UI | Page, order history | History page limits | The `U` scenarios by hand; `EXPLAIN` of the history query; contract. The "not built yet" list is empty |
| **S12** fault guide | Scorecard, catalog check strict | — | No `planned` row is left |
| **S13** contract smoke | Adapter tests against Stripe test mode | — | The same adapter tests pass with stripe-mock and Stripe; a `refund.failed` event reaches our receiver |
| **E1** | [Section 19](#19-extensions-e1-and-e2) | Limit of tries; the close-first table | New scenarios with the next free IDs |
| **E2** | Outline in [section 19](#19-extensions-e1-and-e2) | — | Its own design first |

**Level of a test.** Decisions and mappings are plain unit tests. Anything that depends on a lock, a constraint or a transaction uses a real PostgreSQL. A full application context is only for scenarios that need HTTP, threads or webhooks.

## 17. Choices made in COM-106

The product owner confirmed each choice on 2026-12-12, in a grilling session. Options, examples and references: [COM-106 discussion record](discussion-records/2026-12-12-com-106-low-level-design.md).

| # | Point | Answer |
| --- | --- | --- |
| L1 | Persistence style | `JdbcClient` in `ordering`, `inventory`, `payment`. JPA in `notification`, `devcustomer`, `devcatalog`. Never both on one table |
| L2 | Module walls | The top package is public, sub-packages are private. ArchUnit tests. Spring Modulith stays possible without moving code |
| L3 | Shared types | A small `shared` package: two or more users, JDK only. In I2 it can become a library JAR; the rule in `AGENTS.md` changes then |
| L4 | Transaction style | `TransactionTemplate` for several steps, `@Transactional` for one, `MANDATORY` for module methods. A provider call in a transaction throws |
| L5 | Prices at checkout | Look up the key, price, then T1. **Amends** `schema.md` 7.1 |
| L6 | Time budget | [Section 8.1](#81-provider-calls). Grace 2 minutes, lease 2 minutes. The adapter counts the tries (RV8) |
| L7 | Job claims | One order at a time. A run stops after 5 minutes. Stalled alert after 10 minutes. **Amends** DEC-005 rules 2 and 15 |
| L8 | Shape of `recover` | A pure decision and an executor, at most 8 steps. One `PaymentSettlement` for Pay and `recover` |
| L9 | Provider results | Sealed types. Only `StripeAdapter` knows Stripe's exceptions |
| L10 | Next check time | From the age of the attempt or refund. No counter column |
| L11 | A webhook or cancel wakes a young payment | Retrieve, and act only on `succeeded`. **Reopens and replaces C9b; amends** DEC-005 rule 13 |
| L12 | Notification for "paid, no stock" | New type `ORDER_STOCK_UNAVAILABLE`. **Amends** `schema.md` 4.5 and `api.md` 3.6 |
| L13 | Scenario label | The order ID, from `metadata[order_id]`. stripe-mock's own tests keep `metadata[scenario]`. **Closes** the DEC-007 open point |
| L14 | Fault points | Spring AOP, only in `fault-injection` |
| L15 | Contract drift | Check real requests and replies against the YAML, plus an endpoint list test |
| L16 | Database limits | 2 s key, 2 s connection, 3 s lock, 5 s statement, 10 s network. Configurable, order checked at startup |
| L17 | Timer jobs | One pool of 4 threads. Each module cleans its own table |
| L18 | Script | `./dev-order-service` with `start`, `stop`, `status`, `reset`, `test`, `verify`. Ports 8083 and 8084. COM-135 added `infra` for a run from IntelliJ IDEA |
| L19 | E1: next try | A new PaymentIntent for each try. The new Pay closes the old try first. **Amends** DEC-004 rule 5 |
| L20 | E1: limit | At most 5 tries for each order, a configuration key |

**Found while writing, with no new choice.** These follow from tests or from rules that already exist:

| # | Finding | Effect |
| --- | --- | --- |
| N1 | `PROPAGATION_NESTED` fails with `JpaTransactionManager` | T1 sends `SAVEPOINT` itself ([5.3](#53-the-savepoint-in-t1)) |
| N2 | A lock timeout arrives as `UncategorizedSQLException` | Errors are read by SQLState ([9.4](#94-database-errors)) |
| N3 | Writing `null` without a guard can delete a refund webhook's signal | The lease guard also covers `null` ([7.6](#76-writing-next_check_at)) |
| N4 | Pay's "unknown" write can delete a signal | The earlier time wins ([6.2](#62-pay)) |
| N5 | F28 (a) expected the lease to block the webhook path, but the doorbell overwrites the lease | F28 is rewritten. The rules do not change |

### Corrected after the review of PR #22

An independent review on 2026-12-13 attacked this design. It found no double charge, no oversell, and no sale cancelled after payment. The corrections keep every choice L1 to L20. Reasons, examples and tests: [discussion record](discussion-records/2026-12-12-com-106-low-level-design.md#corrections-after-the-review-of-pr-22).

| # | Problem | Correction |
| --- | --- | --- |
| RV1 | A repeated refund create can say `succeeded` for a refund that failed | The create gives only the ID; a retrieve gives the state ([4.1](#41-paymentgateway), [7.3](#73-the-decision)) |
| RV2 | The payment parameters were not written, and the plain form fails at Stripe | Exact parameters; stripe-mock copies the error ([4.2](#42-stripeadapter-how-a-stripe-answer-becomes-our-word)) |
| RV3 | A wrong API key made refunds `FAILED` for ever | Only `400` and `402` are refusals ([4.2](#42-stripeadapter-how-a-stripe-answer-becomes-our-word)) |
| RV4 | An alert was silent after its first case | One log for each case ([14](#alerts-one-for-each-case-rv4)) |
| RV5 | A slow provider delays expired stock, and nothing showed it | The limit is calculated; new alert "Orders overdue" ([7.2](#72-the-job)) |
| RV6 | The claim could take more than one order | `id = (SELECT …)` ([`schema.md`, 7.5](schema.md#75-lease-claim)) |
| RV7 | The next check after a second unanswered check was not clear | Written at every unanswered check ([6.3](#63-applying-a-result-paymentsettlement)) |
| RV8 | The SDK does not repeat a `429`, but F08 expected it | Our adapter owns the two tries. **Completes** L6 ([8.1](#who-repeats-a-call-and-why-also-after-a-429)) |
| RV9 | Migrations had the limits of requests | Their own connection settings ([9.5](#95-migrations)) |
| RV10 | The main configuration named the local stripe-mock | No default for the Stripe URL ([12](#12-configuration-keys)) |
| RV11 | The lock order did not match the success rule | S7 says what must be ordered: the order row, then stock by SKU ([5.2](#52-every-transaction)) |
| RV12 | Pay ignored that `recover` can be first in T3 | `TAKEN_OVER`: no confirm ([6.2](#62-pay)) |
| RV13 | Smaller gaps | Replay of `PRICE_CHANGED` for a removed product ([6.1](#61-checkout)); the faults endpoint checks the order ([6.6](#66-reads-and-dev-endpoints)); a bad order can return in one run ([7.2](#72-the-job)); three old texts in other documents |
| RV14 | Three cases were missing in E1 | [Section 19](#19-extensions-e1-and-e2) |

## 18. Edge case coverage

Every edge case of [`hld.md`, section 11](hld.md#11-edge-cases), with the place in the code that handles it.

| Edge cases | Handled in | Section |
| --- | --- | --- |
| EC1, EC3, EC3a, EC4, EC6, EC7, EC10 | `Checkout`, T1, `StockReservations` | [6.1](#61-checkout), [5.3](#53-the-savepoint-in-t1) |
| EC2, EC5 | `ProductPricing`, request validation | [6.1](#61-checkout), [10](#10-errors-and-replies) |
| EC3b, EC3c, EC3d | No code: accepted behaviour (C12, C13) | — |
| EC8, EC9 | Decision rows 1 and 2 | [7.3](#73-the-decision) |
| EC11–EC14 | `Pay`, the checks in T2 | [6.2](#62-pay) |
| EC15–EC17 | `Pay`, `Rejected` and `Declined`; decision row 9 | [6.2](#62-pay), [7.3](#73-the-decision) |
| EC18–EC22, EC28, EC29, EC31 | Decision rows 7 to 13 | [7.3](#73-the-decision) |
| EC23, EC33 | `CheckSchedule`, the 6-hour alert | [7.5](#75-when-is-the-next-check), [14](#14-observability) |
| EC24, EC25 | `RetrieveResult.Canceled`, `NotCharged` | [4.2](#42-stripeadapter-how-a-stripe-answer-becomes-our-word) |
| EC26, EC27, EC27a, EC52 | Guards in `PaymentSettlement`; `replyFrom` | [6.2](#62-pay), [6.3](#63-applying-a-result-paymentsettlement) |
| EC30 | T4 is one transaction | [5.2](#52-every-transaction) |
| EC32b | `PaymentProviderMisconfigured` | [4.2](#42-stripeadapter-how-a-stripe-answer-becomes-our-word) |
| EC32, EC58 | Known gap F31: no answer, again and again | [7.3](#73-the-decision) |
| EC32a, EC58a | `createRefused`, `CreateRefundResult.Refused` | [4.1](#41-paymentgateway), [6.3](#63-applying-a-result-paymentsettlement) |
| EC34, EC35, EC74 | Order lock, then clock; rows 4 to 6 | [5.2](#52-every-transaction), [7.3](#73-the-decision) |
| EC36, EC36a, EC37 | T3 and the success rule; row 5 | [6.2](#62-pay), [7.3](#73-the-decision) |
| EC38–EC41 | Claim, lease, resolver queue | [7.2](#72-the-job), [11](#11-threads) |
| EC42–EC48 | `CancelOrder` | [6.4](#64-cancel) |
| EC49–EC51 | The success rule | [6.3](#63-applying-a-result-paymentsettlement) |
| EC53–EC56, EC59–EC61 | Decision rows 14 to 18; M10 trigger; alerts | [7.3](#73-the-decision) |
| EC57, EC62, EC63 | Not designed: known gap F32 and map fog | [20](#20-what-was-tested-and-what-is-open) |
| EC64–EC72 | `Doorbell`, `ProviderEvents` | [6.5](#65-webhook-doorbell) |
| EC73, EC75 | `next_check_at` in the database; injected `Clock` | [7](#7-recovery), [3](#3-shared-types) |
| EC76, EC77 | `ordering.dev`; startup checks | [6.6](#66-reads-and-dev-endpoints), [12](#12-configuration-keys) |
| EC78–EC88 | `DatabaseErrors`; no provider call after a failed commit; one-by-one claims | [9.4](#94-database-errors), [7.2](#72-the-job) |

## 19. Extensions E1 and E2

### E1: pay again on the same order

Recorded now, built after the I1 core (L19, L20).

```mermaid
flowchart TD
    P["Pay with a new key<br/>T2: order locked, clock, fewer than 5 tries"] --> O{"last try?"}
    O -->|"closed in our row"| N["new attempt, new PaymentIntent"]
    O -->|"declined, still open"| C["cancel the old PaymentIntent"]
    O -->|"unknown, ID saved"| R["retrieve the old PaymentIntent"]
    O -->|"unknown, no ID"| RC["replay the old create<br/>with its own key: gives the ID"]
    RC --> R
    O -->|"still running (young)"| W["202, no new try"]
    R -->|"succeeded"| OK["success rule: CONFIRMED<br/>the new card is not charged"]
    R -->|"declined or not charged"| C
    C -->|"cancelled, or already cancelled"| N
    C -->|"already succeeded"| OK
    RC & R & C -->|"no answer"| X["202: still checking the first payment<br/>no second payment starts"]
```

| Point | Rule |
| --- | --- |
| A try ends without success | Fewer than 5 tries and before `expiresAt`: the order stays open. Otherwise it is cancelled, as in I1 |
| What counts | Every saved attempt. A replay of the same key does not |
| Where the limit is checked | In T2, under the order lock |
| Database | `payment_attempt_one_open_per_order … WHERE live` works as planned, because the old try is closed first ([`schema.md`, section 9](schema.md#9-migrations)). A `SUCCEEDED` try makes the order final, so the status check refuses any later Pay |
| New key | `commerce.order-processing.payment.max-tries: 5` |
| Known gap | A criminal can create new orders. Limits for each customer and IP address belong to I4 |

**What E1 must change in the I1 core (RV14).** The review found three places where the I1 rules would stop E1:

| Place | I1 core | E1 |
| --- | --- | --- |
| Old try with no saved ID | Only `recover` replays a lost create | The new Pay does it too. A replayed create moves no money (M4). Without it, "retrieve the old PaymentIntent" has no ID to use |
| Decision rows 1 and 2 ([7.3](#73-the-decision)) | "No attempt" | "No **live** attempt". Example: try 1 is declined and closed at 12:03, and the shopper leaves. No I1 row matches that order, so its hold would never end at 12:10 |
| Checks in T2 ([6.2](#62-pay)) | Only `AWAITING_PAYMENT` can start a payment. Another key gets `409` | `PAYMENT_UNKNOWN` can too, before `expiresAt`. Otherwise the shopper with an unknown first try can never reach the flow above |

Open for E1: the shopper's text with the number of tries left, and the new scenarios in the fault catalog.

### E2: OTP and 3-D Secure

Outline only. `ConfirmResult` gets a new case, `ActionRequired(redirect or client step)`. Then every `switch` that must handle it stops compiling, which shows the places to change. A return URL is never proof of payment (DEC-003 item 9): the result still comes from a retrieve. E2 needs its own design session: the state of a waiting payment, its time limit, and what the browser receives without breaking B5.

## 20. What was tested, and what is open

**Tested on 2026-12-12** with throwaway `postgres:18.4` containers, Spring Framework 7.0.8 and 7.0.10, Hibernate 7.4.1 and the PostgreSQL driver 42.7. The test code is not in the repository; S1 to S5 write real tests.

| Claim | Result |
| --- | --- |
| `JdbcClient` fills records by name, also with `OrderId` and enums | Works |
| `UPDATE … RETURNING` with a guard | One row, then none |
| `Instant` as an input value | Refused by the driver |
| JPA and `JdbcClient` in one transaction | Both commit, both roll back |
| `PROPAGATION_NESTED` with `JpaTransactionManager` | **Fails**, also when switched on |
| `SAVEPOINT` as a SQL statement | Order gone, claim kept |
| `lock_timeout` reset | 3 s from connection options; no limit from a later `SET` |
| Exception classes and SQLStates in [9.4](#94-database-errors) | As listed, except the deadlock row, which was not tested |
| The four fault points with AOP | Each crash leaves the expected rows |
| The ArchUnit rule for private sub-packages | Allows the public class, refuses the private one |

**Tested on 2026-12-13**, after the review:

| Claim | Result |
| --- | --- |
| The claim takes one order | `IN (SELECT … LIMIT 1 …)`: 1 order with the default plan, **20** with a forced plan. `= (SELECT …)`: 1 in both |
| The speed of both forms | 1,000 claims in 29 ms and 27 ms, with 201,000 orders |
| `CREATE INDEX CONCURRENTLY` with a statement limit, and with a lock limit | `57014` and `55P03`. Each leaves an `INVALID` index |
| The overdue gauge | Index-only scan, 2 buffers |
| "Passed 6 hours since the last check" | Finds only the new row, while the count shows both |
| `HttpURLConnection` on JDK 25, the server closes with no reply | 2 POST requests for one call; 1 with `retryPost=false` |
| `stripe-java` 31.2.0, source read | No retry for `429` without the header `Stripe-Should-Retry: true` |

**Not tested yet**

| Point | Slice |
| --- | --- |
| The contract validator in this project | S1 |
| Every F01 buyer gets a real answer with 10 connections and a 2 s wait | S2 |
| `stripe-java` 31.2.0: the real time of each limit, with SDK retries off | S3 |
| The payment parameters of [4.2](#42-stripeadapter-how-a-stripe-answer-becomes-our-word) against Stripe test mode | S4 by hand, then S13 |

**Open, outside this document**

| Point | Where |
| --- | --- |
| What a person does with a `FAILED` refund | COM-91 map |
| Bulk reconciliation (F32) | After S7, with its own spike |
| Named owners of the alerts | Open. Proposal: the I2 map ([`roadmap.md`, section 7](roadmap.md#7-open-point)) |
| Catalog's `409` for a reused key | Catalog backlog |
