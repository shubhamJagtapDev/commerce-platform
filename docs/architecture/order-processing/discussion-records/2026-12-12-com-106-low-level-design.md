# Discussion record: COM-106 low-level design

> **Ticket:** [COM-106](https://shubhamjagtap.atlassian.net/browse/COM-106) · **Map:** [COM-91](https://shubhamjagtap.atlassian.net/browse/COM-91)
> **Date:** 2026-12-12 · **Form:** grilling session in three rounds, then one question at a time
> **Result:** [`lld.md`](../lld.md)
> **Added:** 2026-12-13, [corrections after the review of PR #22](#corrections-after-the-review-of-pr-22)

This record keeps the problem, the options, the worked examples and the references behind each choice in [`lld.md`, section 17](../lld.md#17-choices-made-in-com-106). The product owner answered every question. Earlier decisions (HLD choices C1–C14, schema choices Q1–Q15, API choices A1–A23) were inputs. This session reopened one of them on purpose (C9b, see [L11](#l11-the-webhook-and-a-young-payment)) and changed one E1 rule (DEC-004 rule 5, see [L19](#l19-e1-a-new-payment-for-each-try)).

## Contents

- [Inputs](#inputs)
- [The design tree](#the-design-tree)
- [Conflicts found before the questions](#conflicts-found-before-the-questions)
- Round 1, foundations: [L1](#l1-sql-or-jpa) · [L2](#l2-module-walls) · [L3](#l3-shared-types) · [L4](#l4-how-a-transaction-starts) · [L5](#l5-prices-before-the-transaction) · [L6](#l6-one-time-budget) · [L7](#l7-one-order-at-a-time)
- Round 2, recovery and payment: [L8](#l8-decide-and-do) · [L9](#l9-results-as-types) · [L10](#l10-the-next-check-time) · [L11](#l11-the-webhook-and-a-young-payment) · [L12](#l12-the-paid-but-no-stock-notification)
- Round 3, tests and operations: [L13](#l13-the-scenario-label) · [L14](#l14-fault-points-with-aop) · [L15](#l15-the-contract-test) · [L16](#l16-database-time-limits) · [L17](#l17-threads-for-background-jobs) · [L18](#l18-the-start-script)
- Extension E1: [L19](#l19-e1-a-new-payment-for-each-try) · [L20](#l20-e1-five-tries-for-each-order)
- [Corrections made during the session](#corrections-made-during-the-session)
- [Findings while writing the LLD](#findings-while-writing-the-lld)
- [Tests run during the session](#tests-run-during-the-session)
- [Corrections after the review of PR #22](#corrections-after-the-review-of-pr-22)
- [Not verified](#not-verified)
- [Reading list](#reading-list)

## Inputs

- The ticket: packages, ports and adapters, strong types, transaction boundaries, the recovery job and `recover`, the `payment-resolver` executor, fault points, configuration keys, and the test plan for each slice.
- [`hld.md`, section 14](../hld.md#14-what-later-documents-decide), [`schema.md`, section 11](../schema.md#11-open-points), [`api.md`, section 7](../api.md#7-open-points) and the [DEC-007 open point](../decisions/ORD-I1-DEC-007-stripe-mock.md#open-point-scenario-label-propagation): what the earlier documents left for this one.
- [`fault-testing.md`](../fault-testing.md), all scenarios F00 to F34, read against each question.
- The coding standard, and the code of the catalog service.

## The design tree

```text
COM-106 low-level design
├─ Round 1: foundations
│    code ── L1 SQL or JPA · L2 module walls · L3 shared types · L4 transactions
│    time ── L5 prices outside the transaction · L6 time budget · L7 one order at a time
├─ Round 2: recovery and payment
│    L8 decide and do · L9 results as types · L10 next check time
│    L11 webhook and young payment (reopens C9b) · L12 notification
├─ Round 3: tests and operations
│    L13 label · L14 fault points · L15 contract test
│    L16 database limits · L17 threads · L18 script
└─ E1: L19 new payment for each try · L20 five tries
```

Each round asked only questions whose prerequisites were settled. For example, L8 (the shape of `recover`) waited for L4 (how a transaction starts) and L6 (how many provider calls one run can make).

## Conflicts found before the questions

A read of all design documents against each other found these points. Each one became a question or a fix.

| # | Conflict | Where | Settled by |
| --- | --- | --- | --- |
| 1 | The job claims 50 orders with one 2-minute lease, then handles them one after another. With a slow provider, later leases end before their turn | `hld.md` 7, `schema.md` 7.5 | L7 |
| 2 | The grace period example (60 s) counts one provider call. One Pay can make three | [COM-103 record](2026-12-10-com-103-hld-choices.md), section 5 | L6 |
| 3 | The backoff has steps, but no column stores the step | `hld.md` 7, `schema.md` 4 | L10 |
| 4 | F13 and F20 (c) expect the webhook to settle the order while the Pay request still waits. C9b says that `recover` skips that attempt | `fault-testing.md`, `hld.md` C9b | L11 |
| 5 | `flows.md` prices before the transaction; `schema.md` 7.1 prices inside it | `flows.md` 1, `schema.md` 7.1 | L5 |
| 6 | F30 and the HLD require a notification for `STOCK_UNAVAILABLE`. The `CHECK` and the API allow only `ORDER_CONFIRMED` | `fault-testing.md`, `schema.md` 4.5 | L12 |
| 7 | A create replay must send the same body. A label that lives only in one request breaks the replay | DEC-007 open point | L13 |
| 8 | DEC-004 rule 5 reuses a declined PaymentIntent in E1. The unique `provider_payment_id` and the `live` column refuse that | DEC-004, `schema.md` 11 | L19 |
| 9 | F28 (a) says that the lease blocks the webhook path. The doorbell writes `next_check_at = now` over the lease, so a running job does not block it | `fault-testing.md`, `schema.md` 7.5 | Fixed in F28 while writing the LLD; no rule changed |

## Round 1: foundations

### L1. SQL or JPA

**Question.** Which persistence style does the service use?

**Forces.**
- Almost every write is a guarded change: one `UPDATE … WHERE status = …` that also says who won. Zero rows means that another worker was first.
- The queries need `ON CONFLICT`, `RETURNING`, `SKIP LOCKED` and a savepoint.
- JPA loads a row into memory and writes it later. That is a different model.

**Worked example: the savepoint.** A shopper buys `MUG-01` (in stock) and `TEE-02` (sold out).

| Step | Database | JPA memory |
| --- | --- | --- |
| Insert the order, reserve the mug | Order exists | Order exists |
| `TEE-02` fails, roll back to the savepoint | Order is gone | **Order still exists** |

**Worked example: old data in memory.** JPA loads an order (`AWAITING_PAYMENT`). A `JdbcClient` statement changes the row to `CONFIRMED`. JPA reads the order again in the same transaction and returns the old value from memory.

**Options.**

| Option | Gains | Costs | Verdict |
| --- | --- | --- | --- |
| (a) `JdbcClient` everywhere | One style. The SQL in the query register is the SQL in the code. No old data in memory | We write each `INSERT`. Differs from catalog | Recommended by the assistant |
| (b) JPA everywhere, native queries, manual clearing | Same as catalog | Flush and clear by hand around every guarded statement | Rejected |
| (c) A mix, one style per module | JPA where the queries are simple; SQL where control matters. The product owner learns both | Two styles, so a rule must say where each one lives | **Chosen by the product owner** |

**Answer.** (c). `JdbcClient` in `ordering`, `inventory` and `payment`. JPA in `notification`, `devcustomer` and `devcatalog`. Never both on one table.

**Questions from the product owner.**
- *Who opens and closes connections with `JdbcClient`?* Spring and the HikariCP pool, as with JPA. The transaction takes a connection at its start and gives it back at commit or rollback.
- *Do we write mapping code?* No. `query(OrderRow.class)` fills a record by name. A test proved it for snake case, enums, `timestamptz` to `Instant`, and `uuid` to `OrderId`. One gap: the PostgreSQL driver refuses an `Instant` as an **input** value, so one helper converts it.
- *Can entities cached in memory help the idempotency checks?* No. The first-level cache lives for one transaction. A double-click is a second request with an empty cache. Only the unique index sees both requests.
- *What does the industry prefer?* The surveys that we found (2015 to 2022) show JPA and Hibernate as the most common choice in Java. They are old and the groups differ, so they show a direction only.

**References.** [Spring: `JdbcClient`](https://docs.spring.io/spring-framework/reference/data-access/jdbc/core.html) · [Spring: `JpaTransactionManager`](https://docs.spring.io/spring-framework/docs/current/javadoc-api/org/springframework/orm/jpa/JpaTransactionManager.html) (JDBC access in a JPA transaction) · [Java data access survey](https://vladmihalcea.com/java-data-access-technology/) · [Hibernate first-level cache](https://vladmihalcea.com/jpa-hibernate-first-level-cache/)

### L2. Module walls

**Question.** How does the code enforce "a module uses another module only through its public API" (B1)?

**Answer.** The top package of a module is public. Every sub-package is private. ArchUnit tests enforce it.

**Worked example.** `pay` uses `payment.attempt.AttemptRepository`. The code compiles, because the class is `public` in its package. The architecture test fails and names the field.

| | ArchUnit | Spring Modulith |
| --- | --- | --- |
| Idea | We write the rule | The rule is built in |
| Other rules, such as "only `payment.stripe` imports the Stripe SDK" | Yes | Needs ArchUnit as well (Modulith uses it inside) |
| In the repository today | Yes | No |
| Work saved at the I2 split | None | None. It can store in-process events, but only if the design uses its events |

**Why ArchUnit.** The repository has it, and the Stripe rule needs it in both cases. Modulith uses the same default layout (top package public, sub-packages internal), so a later change adds one dependency and one test. No class moves.

**References.** [ArchUnit user guide](https://archunit.org/userguide/html/000_Index.html) (package checks, cycle checks) · [Baeldung: ArchUnit introduction](https://www.baeldung.com/java-archunit-intro) · [Modulith: module basics](https://docs.spring.io/spring-modulith/reference/fundamentals.html) · [Modular monolith integration styles](https://www.kamilgrzybek.com/blog/posts/modular-monolith-integration-styles)

### L3. Shared types

**Question.** Where do `OrderId`, `Sku` and `Money` live, when several modules use them?

**Problem.** `release(customerId, orderId)` compiles when both are `UUID`, with the arguments in the wrong order.

| Option | Verdict |
| --- | --- |
| (a) One small `shared` package. A type enters only if two or more modules use it, and it depends only on the JDK | **Chosen** |
| (b) Each module has its own `OrderId`, converted at every call | Rejected: code with no meaning at every call |
| (c) Plain `UUID` and `String` between modules | Rejected: the compiler cannot catch a mix-up |

**Answer.** (a): `OrderId`, `OrderNumber`, `CustomerId`, `Sku`, `Quantity`, `Money`. DDD calls this a shared kernel.

**Later (I2).** The product owner's plan: the `shared` types can become a library JAR in this monorepo. `AGENTS.md` forbids shared domain models between services today. That rule changes at that time, not now.

**References.** [Shared kernel in a modular monolith](https://milanjovanovic.tech/blog/shared-kernel-pattern-modular-monolith) · [Bounded context](https://martinfowler.com/bliki/BoundedContext.html)

### L4. How a transaction starts

**Question.** How does a use case with several short transactions start each one?

**The trap.** Spring starts a `@Transactional` transaction only for a call from another object. A method that calls `startPayment()` on itself gets **no** transaction. The code compiles. The order lock then ends at once, and two Pay requests can run together.

| Option | Verdict |
| --- | --- |
| (a) `TransactionTemplate`: the code shows each start and end | **Chosen** for use cases with several steps |
| (b) One extra class for each transaction | Rejected: the flow is spread over many classes |

**Answer.** `TransactionTemplate` for checkout, Pay, the doorbell and `recover`. `@Transactional` for one-transaction use cases, which is the coding standard's normal choice. `@Transactional(propagation = MANDATORY)` for module methods that must join a transaction. The payment gateway throws if a transaction is open, so rule S6 is checked by code.

**References.** [Self-invocation](https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/annotations.html) · [Programmatic or declarative](https://docs.spring.io/spring-framework/reference/data-access/transaction/tx-decl-vs-prog.html)

### L5. Prices before the transaction

**Question.** Does checkout ask for prices before or inside T1?

**Forces.** `ProductPricing` becomes an HTTP call to catalog later. A remote call inside a transaction is forbidden.

**Answer.** Three steps: look for a stored answer for the key; ask for prices; then open T1.

**Why the lookup comes first.** Asha's checkout succeeds, but the reply is lost. `MUG-01` is then removed from the catalog. Her retry has the same key. Without the lookup she gets "unknown SKU", although her order exists. With the lookup she gets her order.

**Accepted cost.** A price can change between steps 2 and 3. The shopper pays the total that they saw and agreed to.

### L6. One time budget

**Question.** Which timeouts and tries does each provider call get, and what follows for the grace period and the lease?

**Problem.** The [COM-103 example](2026-12-10-com-103-hld-choices.md) counts one call: 10 s with 2 retries, about 30 s, so a grace period of about 60 s. One Pay can make three calls: create, confirm, and cancel after a decline. At 60 s `recover` could cancel a payment that still runs. No money is lost, but a good sale is cancelled.

**Answer.**

| Call | Connect | Reply | Tries in Pay | Tries in `recover` |
| --- | --- | --- | --- | --- |
| Create | 2 s | 5 s | 2 | 1 |
| Confirm | 2 s | 10 s | 2 | never |
| Cancel | 2 s | 5 s | 1 | 1 |
| Retrieve | 2 s | 5 s | — | 1 |
| Refund | 2 s | 10 s | — | 1 |
| Refund retrieve | 2 s | 5 s | — | 1 |
| **Worst total** | | | **47 s** | **40 s** (33 s before RV1) |

Grace period 2 minutes (about twice 47 s, rounded up). Lease 2 minutes.

**Reviewer questions.**
- *Why a second try in Pay?* Only Pay can confirm (M15). Without it, one short network fault cancels a sale. The retry uses the same key, so it cannot charge twice.
- *Why one try in `recover`?* The job comes back later. The coding standard asks for one retry owner. The AWS article shows the danger: five layers with three tries each can multiply the load by 243.

**Accepted cost.** After a server crash, the shopper can see "processing" for up to 2 minutes. L11 removes most of that wait when the webhook arrives.

**References.** [Timeouts, retries and backoff with jitter](https://builder.aws.com/content/3EumjoZascWd1oZiEgL8ORlv3qE/timeouts-retries-and-backoff-with-jitter) · [Stripe: advanced error handling](https://docs.stripe.com/error-low-level) · [`stripe-java`: timeouts for each request](https://github.com/stripe/stripe-java)

### L7. One order at a time

**Question.** How many orders does the job claim, and when does a run stop?

**Problem.** Fifty orders get one 2-minute lease. With 7 s for each order, order 18 starts at 1:59, and orders 19 to 50 have no lease left.

| | 50 at a time | One at a time |
| --- | --- | --- |
| 12:00:00 | All 50 leased until 12:02:00 | Order 1 leased until 12:02:00 |
| 12:01:59 | Order 18 starts with 1 s left | Order 18 is leased until 12:03:59 |
| A second server at 12:02 | Also takes orders 19 to 50: double calls to a slow provider | Takes only free orders |
| A crash at 12:00:10 | 49 orders wait until 12:02 | 1 order waits |
| Wrong money or stock | No: guarded changes | No |

**Answer.** Claim one, handle it, claim the next. A run stops when nothing is due, or after 5 minutes.

**How the limit changed.** The assistant first proposed a limit of 500 orders. The product owner asked how long a run would then take. A count does not limit time: 50 orders need 15 s with a fast provider and about 27 minutes in the worst case. So the limit is a time.

**The "stalled" alert.** It fires when no run has finished well for 10 minutes. The longest healthy gap is about 6 minutes: a 30 s wait, a 5-minute run, and one last order of about 40 s. A failed run does not count as finished.

**Accepted cost.** Orders wait in one line, so a slow provider can delay the release of expired stock. Parallel workers can come later. The limit and its alert were added after the review (RV5).

**Reference.** [PostgreSQL: `SKIP LOCKED` for queue-like tables](https://www.postgresql.org/docs/18/sql-select.html)

## Round 2: recovery and payment results

### L8. Decide and do

**Question.** What is the shape of `recover`?

**Problem.** `recover` has about 15 branches. If decisions, provider calls and SQL are in one method, every test needs a database and a fake provider.

**Answer.** Split it. `RecoveryDecision.decide(…)` is a pure function that returns one step, a sealed type. A second class does that step. The loop repeats until the decision is "wait" or "settled", with at most 8 steps for each order. Pay and `recover` share one `PaymentSettlement`, so the success rule exists once.

**Worked example: the longest chain found.**

| Step | Decide | Do | Result |
| --- | --- | --- | --- |
| 1 | No PaymentIntent ID | Replay the create | `pi_123` |
| 2 | ID known, state not known | Retrieve | "Not charged yet" |
| 3 | Not charged | Cancel | Refused: it has just succeeded |
| 4 | Paid, but the shopper cancelled | Apply: cancel the order, create a refund row | Refund `PENDING` |
| 5 | Refund `PENDING` | Create the refund at the provider | `SUCCEEDED` |
| 6 | Nothing left | Settled | `next_check_at = null` |

**Why a limit.** A bug that always answers "retrieve" would call the provider for ever and stop all other orders. At the limit we log an error, and the order is due again when its lease ends.

**References.** [Functional core, imperative shell](https://www.destroyallsoftware.com/screencasts/catalog/functional-core-imperative-shell) · [Data-oriented programming in Java](https://www.infoq.com/articles/data-oriented-programming-java/)

### L9. Results as types

**Question.** Does `PaymentGateway` throw for a decline or a timeout?

**Worked example.** With exceptions, `catch (StripeException e)` can turn a timeout into "declined", although the card may be charged. With a sealed result, `NoAnswer` is its own case, and a `switch` that forgets it does not compile.

**Answer.** Sealed result types for each call. Only `StripeAdapter` knows Stripe's exceptions. Real bugs, such as a wrong API key, still throw.

### L10. The next check time

**Question.** The backoff has steps (30 s, 1 m, 2 m, 5 m, 15 m, hourly), but no column stores the step.

| Option | Verdict |
| --- | --- |
| (a) Calculate the wait from the age of the attempt or refund | **Chosen**: nothing to store, reset or get wrong |
| (b) A counter column | Rejected: one more state |

**Accepted cost.** After a 3-hour outage of our own service, the first failed check waits 1 hour, not 30 s. A webhook still wakes the order at once.

### L11. The webhook and a young payment

**Question.** Does a webhook settle an order while the Pay request still waits for its reply?

**What was recorded.** C9b (COM-103) said no: `recover` skips a young attempt for every trigger. A success-only fast path was rejected because it would gain little. The product owner remembered the opposite, and F13 and F20 (c) also expected it.

**Worked example: the reply is lost.**

```text
             C9b AS RECORDED                    THE NEW RULE
 0 s   Pay sends confirm                  Pay sends confirm
 1 s   Webhook: "succeeded"               Webhook: "succeeded"
       → payment is young → skip          → retrieve: succeeded
                                          → order CONFIRMED
24 s   Pay gives up → 202                 Pay gives up → sees CONFIRMED → 201
54 s   Order due again
       → confirmed within 30 s
```

After a server crash, the recorded rule confirms after 2 to 2.5 minutes. The new rule confirms when the webhook arrives.

**Options.**

| Option | Verdict |
| --- | --- |
| (a) Keep C9b | Rejected: the judgement "little gain" missed the lost reply, and the grace period is now 2 minutes |
| (b) When Pay gives up, look for a stored event and check at once | The assistant's first proposal. Withdrawn: the shopper waits longer, and it does not help after a crash |
| (c) A young payment that is woken early is retrieved. Act only on `succeeded` | **Chosen** |

**Why only `succeeded`.** "Not charged" can mean that the confirm is still on its way. Acting on it could cancel a good sale. `succeeded` is final.

**Question from the product owner: why retrieve, if the webhook already says "succeeded"?** Two reasons. We need the retrieve path anyway, because some webhooks never arrive (F14); a second way to settle would need its own checks and tests. And an event can be old: in the COM-98 spike a refund went `succeeded`, then `failed`, so a late "succeeded" event would be wrong. The webhook decides **when** we look. The provider's current state decides **what** we do (W3). The cost is one extra call.

### L12. The "paid, but no stock" notification

**Question.** Which cancelled orders get a notification?

| Reason | Money taken? | Notification |
| --- | --- | --- |
| Customer cancelled | Maybe, then refunded | No: they did it |
| Declined | No | No: the Pay reply says it |
| Expired, or payment not completed | No | No in I1: the order page shows it |
| Paid, but no stock | Yes, then refunded | **Yes** |

**Answer.** One new type, `ORDER_STOCK_UNAVAILABLE`. F30 proves the money in S7. Its notification check joins in S8, with the module.

## Round 3: tests and operations

### L13. The scenario label

**Question.** How does the label reach stripe-mock (the DEC-007 open point)?

**What the cross-check found.** `StripeAdapter` already sends `metadata[order_id]` on every create. It is unique, it is stable for a replay, and it exists after a crash.

| | Order ID as the label | Test header and a new column |
| --- | --- | --- |
| Test code in the service | None | Header, column, profile check |
| A create replay sends the same body | Always | Only if the label is stored |
| `recover` sends the first create (F24) | Works | Only if the label is stored |
| New security seam | None | A header that production must ignore |

**Answer.** The order service sends only `metadata[order_id]`, and that is the label. stripe-mock's own tests have no order, so they keep `metadata[scenario]`, which stays internal to stripe-mock.

**Why a test can always set its rule in time.** The test gets the order ID from checkout. Checkout never calls the provider. The first provider call happens in Pay.

### L14. Fault points with AOP

**Question.** What is the code shape of a fault point?

**First proposal.** One line in the business code for each point: `faultPoints.reach(…)`. The product owner objected: this is not business logic, and Spring AOP can run code before or after a method.

**Finding.** All four points are exactly before or after a call to a Spring bean. A test on PostgreSQL 18.4 proved all four:

| Point | Advice | Provider calls made | Left in the database |
| --- | --- | --- | --- |
| `after-attempt-created-commit` | Before `PaymentGateway.create` | None | Attempt `CREATED` |
| `after-confirm-reply-before-save` | After `PaymentGateway.confirm` | Create, confirm | Attempt `CREATED` |
| `confirm-transaction-before-commit` | After `PaymentSettlement.succeeded`, inside the transaction | Create, confirm | Attempt `CREATED`; the rest rolled back |
| `recover-after-claim` | Before `OrderRecovery.recover` | None | The lease |

**Answer.** One aspect, only in the `fault-injection` profile. The business code has no test line.

**Two costs, each with a guard.**
- The rule names a method as text, so a rename silently disables it. A test fails if an armed point was not reached (T1).
- AOP sees only calls between beans. The four targets are separate beans because of L8.

**References.** [Spring AOP: advice](https://docs.spring.io/spring-framework/reference/core/aop/ataspectj/advice.html) · [Spring AOP: proxies](https://docs.spring.io/spring-framework/reference/core/aop/proxying.html)

### L15. The contract test

**Question.** How do we notice that the code and the YAML contract differ?

| Option | Verdict |
| --- | --- |
| (a) Check each request and reply in the API tests against the YAML | **Chosen** |
| (b) Generate a contract from the code and compare two files | Rejected: wording and structure differences give false alarms |

**Tool.** Atlassian `openapi-request-validator-mockmvc` 3.0.0. Its release notes say OpenAPI 3.1, Spring 7 and Spring Boot 4. S1 tries it first. The fallback is the `networknt` schema validator with a small helper (estimate: 50 to 100 lines, once).

**Question from the product owner: does Jackson 2 in the tool disturb Jackson 3 in our code?** No. The tool reads the JSON text and the YAML. It does not see which library wrote the text. The main packages have different names, and catalog already has both versions. One rule follows: do not add `networknt` 3 next to this tool, because the tool brings version 2 of the same classes.

A second test compares the list of endpoints in the code with the YAML.

**Reference.** [Release notes](https://github.com/atlassian/openapi-request-validator/blob/master/RELEASE-NOTES.md)

### L16. Database time limits

**Question.** Which limits does each database wait get?

**Answer.**

| Wait | Limit |
| --- | --- |
| The same checkout key | 2 s |
| A free connection | 2 s |
| Any other lock | 3 s |
| One statement | 5 s |
| The network | 10 s |

Pool size 10. All values are configurable, and the service checks their order at startup (product owner's condition: easy to change and maintain).

**Why 2 s for a connection, when catalog uses 250 ms.** In F01, 200 shoppers share 10 connections. With 250 ms many could get `503` instead of "reserved" or "sold out".

**The trap that a test found.** T1 sets a short `lock_timeout` and then resets it to the default. If the 3 s limit comes from a `SET` after connecting, the reset gives **no limit**. If it comes from the connection options, the reset gives 3 s.

**References.** [PostgreSQL client timeouts](https://www.postgresql.org/docs/18/runtime-config-client.html) · [HikariCP pool sizing](https://github.com/brettwooldridge/HikariCP/wiki/About-Pool-Sizing)

### L17. Threads for background jobs

**Question.** Where do the timer jobs run?

**The trap.** With virtual threads on, Spring Boot uses `SimpleAsyncTaskScheduler`. It runs every fixed-delay job on one scheduler thread. If the recovery job hangs, the "stalled" check on the same thread also stops, and nobody is told.

**Answer.** One pool of 4 threads for the recovery job, the stalled check and the two cleanups. Each module cleans its own table, every hour, 500 rows at a time. `payment-resolver` stays a separate pool, so a burst of webhooks cannot block the timer jobs.

**Reference.** [Spring: fixed-delay jobs](https://docs.spring.io/spring-framework/docs/current/javadoc-api/org/springframework/scheduling/concurrent/SimpleAsyncTaskScheduler.html)

### L18. The start script

**Question.** How does a developer start, test and verify order processing?

**Answer.** `./dev-order-service` with `start`, `stop`, `status`, `reset`, `test` and `verify`. Ports: order service 8083, stripe-mock 8084. Both applications run on the developer's machine, not in Docker.

**How it was settled.** The assistant first wanted `test` and `verify` to stay in `./dev`. The product owner preferred them in the new script, and the [fault guide](../fault-testing.md#13-how-to-run-the-tests) had already recommended that. CI still runs everything. The scripts merge in I6.

## Extension E1

These two answers are recorded now and built with E1. I1 does not change.

### L19. E1: a new payment for each try

**Question.** After a decline, does the next try reuse the PaymentIntent (DEC-004 rule 5) or create a new one?

**Options.**

| Situation when card 2 is tried | (a) New payment | (b) Same payment |
| --- | --- | --- |
| The old payment is already cancelled (normal) | Immediate | Immediate |
| The old cancel failed | One extra call | Immediate |
| The result of card 1 is unknown | Ask first, then close it | Can try at once: the provider refuses a second charge |
| The provider accepts payments but refuses cancels | The customer waits | Immediate |
| Which card does a late answer belong to? | Always clear | Needs extra logic |
| Changes to the table and `recover` | Small | Larger |

**The product owner's objection to (a).** If the cancel of the first payment is late, the customer cannot try a second card until a background job finishes. Option (b) has no such wait.

**The improvement.** The new Pay closes the old try itself. It never waits for the job.

| What the new Pay finds | What it does |
| --- | --- |
| Our row says closed | Continues. No provider call |
| Not closed | Cancels now |
| "Already cancelled" | Saves it, continues |
| "Already succeeded" | Confirms the order. Card 2 is not charged |
| Result unknown | Retrieves first, then one of the rows above |
| No answer | Starts no second payment |

**Answer.** (a) with the improvement.

**Why not skip the cancel?** After a clear decline it would probably be safe, because only our server can confirm. But then safety depends on our code having no bug. With the cancel, the provider guarantees it.

**Reference.** [PaymentIntent lifecycle](https://docs.stripe.com/payments/paymentintents/lifecycle)

### L20. E1: five tries for each order

**Question.** How many tries does one order get? The product owner raised it, and DEC-004 rule 5 listed it as open.

**Forces.** Card testing: a criminal tries many stolen numbers on one order. Stock: each try keeps the hold, although `expiresAt` already limits that.

**Answer.** Five, as a configuration key. Every saved attempt counts. Pay counts them under the order lock. The last decline acts as a decline does in I1: the order is cancelled, and a later Pay gets `409 order-not-payable`. No new status and no new problem type.

**Why five.** It is a judgement. Stripe recommends limits, but gives no number for tries on one order. Three is strict when one try fails because of the provider. Ten helps a criminal.

**Known gap.** A criminal can create a new order. Limits for each customer and IP address belong to I6.

**Reference.** [Stripe: card testing](https://docs.stripe.com/disputes/prevention/card-testing)

## Corrections made during the session

| # | First statement | Corrected by | Now |
| --- | --- | --- | --- |
| 1 | "Row mapping by hand is a cost of `JdbcClient`" | A test, after the product owner's question | Spring maps records by name (L1) |
| 2 | "Modulith does not list our Spring Boot version" | The published build file: 2.1.0 is built with Spring Boot 4.1.0 | Compatibility is not a reason against it (L2) |
| 3 | A run limit of 500 orders | The product owner's question | A time limit (L7) |
| 4 | Check a stored event when Pay gives up | The product owner's objection | Settle when the webhook arrives (L11) |
| 5 | One fault-point line in the business code | The product owner's AOP idea, then a test | AOP (L14) |
| 6 | `test` and `verify` stay in `./dev` | The product owner, and the fault guide | In `./dev-order-service` (L18) |
| 7 | In E1 the customer waits for `recover` after a failed cancel | The product owner's objection | The new Pay closes the old try (L19) |

## Findings while writing the LLD

The questions were closed when these points came up. Each one follows from a test or from a rule that already existed, so no decision was reopened. [`lld.md`, section 17](../lld.md#17-choices-made-in-com-106) lists them as N1 to N5.

| # | Finding | How it was found | Result |
| --- | --- | --- | --- |
| N1 | Spring's nested transactions do not work with the mix chosen in L1 | A test of the mix, because L1 made `JpaTransactionManager` the only manager | T1 sends the savepoint as SQL |
| N2 | A lock timeout has no own Spring exception here | The same test | Errors are read by SQLState |
| N3 | `schema.md` 7.5 said that writing `null` needs no guard. A refund webhook can ring while `recover` settles a cancelled order, and its signal would be lost | Writing the table of all writers of `next_check_at` | The lease guard also covers `null` |
| N4 | Pay's "unknown, +30 s" write can delete a `now` from a webhook or a cancel | The same table | The earlier time wins |
| N5 | F28 (a) expected the lease to block the webhook path | Reading F28 against `schema.md` 7.5 | F28 (a) lets the job claim first; F28 (b) covers the overlap |

**References for N1.** [Spring: transaction propagation and savepoints](https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/tx-propagation.html) · [Spring: `JpaTransactionManager`](https://docs.spring.io/spring-framework/docs/current/javadoc-api/org/springframework/orm/jpa/JpaTransactionManager.html) (nested transactions)

## Tests run during the session

Throwaway `postgres:18.4` containers, Spring Framework 7.0.10, PostgreSQL driver 42.7.14, HikariCP 7.0.2. No repository code was used.

| Test | Result |
| --- | --- |
| `JdbcClient` maps a row to a record (snake case, enum, `Instant`, nested `OrderId`) | Works |
| `UPDATE … RETURNING` into a record; the same guarded update again | One row; then empty |
| `Instant` as an input value | Refused by the driver |
| `PROPAGATION_NESTED` with a JDBC transaction manager | The order is gone, the claim stays |
| `PROPAGATION_NESTED` with `JpaTransactionManager` and Hibernate 7.4.1 | **Fails**: "JpaDialect does not support savepoints", also when nested transactions are switched on |
| `SAVEPOINT` and `ROLLBACK TO SAVEPOINT` as SQL statements, with `JpaTransactionManager` | The order is gone, the claim stays |
| JPA and `JdbcClient` in one transaction | Both commit, both roll back; `JdbcClient` sees the JPA row after `flush` |
| A real lock timeout, statement timeout and lost connection | `UncategorizedSQLException` (`55P03`), `QueryTimeoutException` (`57014`), `DataAccessResourceFailureException` (`57P01`) |
| The amended DDL and statements of `schema.md` | See [`schema.md`, section 12](../schema.md#12-verification-on-postgresql-184) |
| `lock_timeout` from connection options, then `SET LOCAL … = DEFAULT` | Back to 3 s |
| `lock_timeout` from a later `SET`, then `SET LOCAL … = DEFAULT` | 0: no limit |
| The four fault points with Spring AOP | All four crash at the right moment; a `catch (Exception)` does not stop them |
| ArchUnit rule on sample classes | Allows the public class, refuses the private one |

## Corrections after the review of PR #22

On 2026-12-13, an independent reviewer attacked the design. It read this record last, so that our reasons did not shape its first opinion. It found no double charge, no oversell, and no sale cancelled after payment. It found six large and eleven small problems. The product owner asked questions about five of the large ones and then accepted the corrections. No choice L1 to L20 was reversed.

### RV1. A repeated refund create can be old news

**Problem.** The design read the reply of a refund create as the state of the refund. Stripe answers a repeated create with its saved first reply. The spike saw `succeeded` in that reply after the refund had failed.

**Question from the product owner.** *Which create call, refund or payment?* The refund create. The payment create was already safe: a retrieve always follows it.

**Answer.** The create returns only `Created(id)`. A retrieve gives the state. The type has no "succeeded" case, so the mistake cannot return (the same idea as L9). The worked example is in [`lld.md`, 4.1](../lld.md#41-paymentgateway).

**Cost.** One more call for each refund. The worst `recover` time goes from 33 s to 40 s. The 2-minute lease is still more than twice that.

### RV2. The payment parameters

**Question from the product owner.** *We use the SDK, so why does this matter?* The SDK builds the request, but it does not choose our options. With no choice, Stripe can allow payment methods that leave our page, and then it requires a `return_url`. The spike saw the `400`. stripe-mock did not copy it, so every test would pass while every real payment fails.

| Option | For | Against | Verdict |
| --- | --- | --- | --- |
| `automatic_payment_methods` with `allow_redirects=never` | Says what we mean: no method that leaves the page | Two parameters | **Chosen** |
| `payment_method_types=card` | Short | The spike saw the next API version refuse it | Rejected |
| Send a `return_url` | Stripe accepts the confirm | I1 has no page for the return; that is E2 | Rejected |

### RV3. What is a refusal

**Question from the product owner.** *What is a key with refund permission?* The Stripe API key that the service sends with each call. A restricted key (`rk_…`) can do only what we select in the Dashboard. It is not an idempotency key.

**Problem.** The rule was "every `4xx` is a refusal, except a short list". Each code that nobody thought of became a final result. `403` (no permission) made refunds `FAILED` for ever.

**Answer.** The rule is turned around: only `400` and `402` are refusals. Everything else stays open. A forgotten code now costs a retry, not a refund. Example: [`lld.md`, 4.2](../lld.md#42-stripeadapter-how-a-stripe-answer-becomes-our-word).

### RV4. One alert for each case

**Problem.** "Fires once when its limit is passed" watches one number. While an old case is open, the number never returns to normal, so a new case is silent.

**Options.** Fire when the count rises: simple, but if one case closes and another opens between two checks, the count does not change. Report each row that passed the limit since the last check: exact, and the log has the ID. **Chosen:** the second.

### RV5. What a slow provider costs

L7 accepted that a slow provider delays expired stock, but gave no number. The product owner asked how the numbers are made, and how 3,270 s fits the 5-minute limit. The limit did not change: 3,270 s is 10.9 runs of 300 s in one hour. The full calculation, the example and the options are in [`lld.md`, 7.2](../lld.md#72-the-job).

**A correction.** The first calculation counted 9 checks in the first hour. The ninth is at 61:17, so the correct number is 8. The limits are about 81 and 58 stuck payments an hour, not 72 and 52.

**Why 5 minutes for the new alert.** An order normally waits about 30 s. Five minutes is half of the 10-minute hold. It is a judgement, so it is a configuration key.

### RV6. `LIMIT 1` inside `IN`

**Question from the product owner.** *Is a subquery not slower?* Both forms have the same subquery. Only the word before it changes. Measured: 27 ms with `=` and 29 ms with `IN` for 1,000 claims. The reason and the test are in [`schema.md`, 7.5](../schema.md#75-lease-claim).

### RV8. One more try after a `429`

**Problem.** F08 and EC21 said "the SDK retries a `429`". The source of `stripe-java` 31.2.0 says otherwise: only if Stripe's reply asks for it. Then one short limit during a busy sale loses a shopper with a good card, because only Pay can confirm (M15).

| Option | What happens on a `429` | Verdict |
| --- | --- | --- |
| Accept the loss | The order is cancelled about one minute later. The shopper starts again | Rejected: it happens when most shoppers buy |
| Keep the SDK's retries and add our own | Two layers multiply: 2 × 2 = 4 confirms, 48 s for the confirm alone. The grace period would have to grow | Rejected: the coding standard wants one retry owner |
| Our adapter owns both tries; SDK retries are `0` | One more try after 0.5 to 1 s, the same key. The total stays at two tries and 47 s | **Chosen** |

**Why only one more.** The provider says "too much", so each try makes it worse. A `429` usually ends quickly. If it does not, the order goes the normal way for an unknown result.

**Why a random wait.** Shoppers who were refused together would come back together.

**Found by the test.** The JDK's `HttpURLConnection` can send a POST a second time by itself. One try was then two requests. `-Dsun.net.http.retryPost=false` stops it.

### The smaller points

| # | Point | Reason for the correction |
| --- | --- | --- |
| RV7 | The next check after a second unanswered check | The query register had it, but the LLD showed only the first one. Read alone, it gives a check every 2 minutes for ever |
| RV9 | Limits for migrations | A 5 s limit is right for a request, but it stops a long index build |
| RV10 | No default Stripe URL | A safe default is "do not start". The local address hid a missing setting |
| RV11 | Lock order | The text said "always stock before attempt", but the success rule does the opposite. Only stock rows are shared between orders, so only they need an order |
| RV12 | `recover` first in T3 | Money was already safe. The rule "the caller must use the result" was broken |
| RV13 | A removed product, the faults endpoint, a bad order in one run, old texts | Gaps that an implementer would have to guess |
| RV14 | Three E1 cases | The I1 rules say "no attempt" and "`AWAITING_PAYMENT`" where E1 needs "no live attempt" and "not final" |

**References.** [Stripe: error codes](https://docs.stripe.com/api/errors) (`403`, `424`, `429`) · [Stripe: restricted keys](https://docs.stripe.com/keys/restricted-api-keys) · [Stripe: create a PaymentIntent](https://docs.stripe.com/api/payment_intents/create) · [PostgreSQL: scalar subqueries](https://www.postgresql.org/docs/18/sql-expressions.html#SQL-SYNTAX-SCALAR-SUBQUERIES) · [Timeouts, retries and backoff with jitter](https://builder.aws.com/content/3EumjoZascWd1oZiEgL8ORlv3qE/timeouts-retries-and-backoff-with-jitter)

## Not verified

| Point | Checked in |
| --- | --- |
| `openapi-request-validator` 3.0.0 in this project | S1 |
| F01 gives every buyer a real answer with 10 connections and a 2 s wait | S2 |
| `stripe-java` 31.2.0: the real time of each limit. (Its `429` handling is now known: RV8) | S3 |
| The payment parameters (RV2) against Stripe test mode | S4 by hand, then S13 |

## Reading list

- [COM-106](https://shubhamjagtap.atlassian.net/browse/COM-106) and the map [COM-91](https://shubhamjagtap.atlassian.net/browse/COM-91)
- [`lld.md`](../lld.md), then [`hld.md`](../hld.md), sections 6, 7 and 12
- [COM-103 record](2026-12-10-com-103-hld-choices.md), section 5 (C9b) · [COM-104 record](2026-12-10-com-104-schema-design.md) (savepoint) · [COM-101 record](2026-12-07-com-101-fault-testing.md), section 9 (trigger control)
- [COM-98 Stripe spike](../spikes/stripe/README.md)
