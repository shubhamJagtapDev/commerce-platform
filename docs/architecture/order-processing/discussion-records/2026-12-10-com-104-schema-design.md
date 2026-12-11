# Discussion record: COM-104 schema design

> **Dates:** 2026-12-10 (grilling Q1 to Q9, DDL written and tested), 2026-12-11 (Q10 to Q14, amendments, ticket closed)
> **Ticket:** [COM-104](https://shubhamjagtap.atlassian.net/browse/COM-104), map [COM-91](https://shubhamjagtap.atlassian.net/browse/COM-91)
> **Output:** [`schema.md`](../schema.md), [`postgres-concepts.md`](../postgres-concepts.md), [`database-query-register.md`](../database-query-register.md); amendments to [`hld.md`](../hld.md) (C8a, EC13, O2, EC7, section 13), [`flows.md`](../flows.md) section 2, [ORD-I1-DEC-004](../decisions/ORD-I1-DEC-004-checkout-reservation-and-states.md) rule 20; a pointer line in [`docs/development/database-query-register.md`](../../../development/database-query-register.md)
> **Format:** grilling in rounds. At the product owner's request, each question had a concrete example, a workflow, and a recommendation mapped to that example. From Q5 on, the questions went one at a time.

This record says what was decided and why. A reader must be able to defend each decision from this file alone. Question IDs (Q1 to Q14) match [`schema.md`, section 10](../schema.md#10-choices-made-in-com-104). Invariant IDs (M1, O1, S1, …) and choice IDs (C1, C8a, …) refer to [`hld.md`](../hld.md).

## Contents

1. [Decision summary](#1-decision-summary)
2. [Principles that recur](#2-principles-that-recur)
3. [How the session ran](#3-how-the-session-ran)
4. [One schema per module (Q1)](#4-one-schema-per-module-q1)
5. [Foreign keys only inside a module (Q2)](#5-foreign-keys-only-inside-a-module-q2)
6. [The Pay request's identity (Q3, Q10, Q11)](#6-the-pay-requests-identity-q3-q10-q11)
7. [The checkout idempotency record (Q4, Q4a, Q4b, Q12)](#7-the-checkout-idempotency-record-q4-q4a-q4b-q12)
8. [Order number collisions (Q5)](#8-order-number-collisions-q5)
9. [Refunds never exceed the captured amount (Q6)](#9-refunds-never-exceed-the-captured-amount-q6)
10. [Live attempts and the E1 step (Q7)](#10-live-attempts-and-the-e1-step-q7)
11. [Provider events (Q8)](#11-provider-events-q8)
12. [Row-shape rules and table conventions (Q13, Q14, defaults)](#12-row-shape-rules-and-table-conventions-q13-q14-defaults)
13. [Learning material and the query register (Q9)](#13-learning-material-and-the-query-register-q9)
14. [Verification evidence](#14-verification-evidence)
15. [Corrections](#15-corrections)
16. [Deferred](#16-deferred)
17. [Unverified facts](#17-unverified-facts)
18. [Reading list](#18-reading-list)

## 1. Decision summary

| # | Decision | One-line justification |
| --- | --- | --- |
| Q1 | One PostgreSQL schema per module: `ordering`, `inventory`, `payment`, `notification`, `devcatalog`, `devcustomer` | The I2 cut of a module becomes one `pg_dump --schema`, and ownership is visible in every table name |
| Q2 | Foreign keys only inside a module. Across modules, an ID only | Each schema stays self-contained for the I2 cut; T1 order and the order lock give the existence proof |
| Q3 | The Pay key lives on `payment_attempt` | The attempt row is already the lock for Pay (C8a); a second table would copy it |
| Q4 | `ordering.checkout_request`, claimed first in T1; a duplicate waits on the unique index; the lines are reserved under a savepoint; `lock_timeout` → `409 idempotency-key-in-progress` | One key gives one answer, with no lease and no stuck "in progress" row |
| Q4a | Checkout records are kept for 24 hours | It covers every realistic retry; after it, the worst case is an unpaid order that expires in 10 minutes |
| Q4b | Replay: an order from its current state; a stock rejection from the stored SKU; a price change with current prices | Every reply is true when sent, and a replay never re-runs a checkout |
| Q5 | `INSERT … ON CONFLICT (order_number) DO NOTHING`, one retry, then `500` | A plain insert collision aborts T1; two collisions in a row point to a defect |
| Q6 | M10 by a trigger that sums the non-`FAILED` refunds and raises `check_violation` | No code path can skip it, and there is one source of truth |
| Q7 | "Live attempt" is a stored generated column `live`; the E1 predicate stays open | One database definition for five readers; it must be stored to be indexed |
| Q8 | Provider events: no payload, kept 30 days | W2 needs only the event ID; no PII; covers the 3-day redelivery window |
| Q9 | `schema.md` for the design, `postgres-concepts.md` for learning, a separate order-processing query register | The spec stays short; learning grows without noise; queries are grouped by flow |
| Q10 | A Pay request is identified by order ID + Pay key; the token in a repeated request is ignored; no body hash | A reload makes Stripe.js create a new `ctoken_`; a hash would answer that retry with `422` |
| Q11 | No `UNIQUE (order_id, pay_key)` in I1; it returns in E1 | With one attempt per order it can never refuse a row |
| Q12 | A deferred constraint trigger refuses a claimed checkout key with no outcome at commit | Otherwise the key is stuck for 24 hours |
| Q13 | `refund.failure_handled_at` and the refund `reason` values | The failed-refunds gauge needs the first; the second records which rule made the refund |
| Q14 | `orders_cancel_request_outcome` puts C2 in the database | A cancel request ends every outcome as `CUSTOMER_CANCELLED` |
| Q15 | `create_refused_code` on `payment_attempt` and `refund` (PR #20 review) | A create that Stripe refuses settles as `NOT_CHARGED` or `FAILED` with no provider ID, and the database still refuses a lost ID |

## 2. Principles that recur

| Principle | Where it decided something |
| --- | --- |
| **The database holds an invariant, or a fact that an invariant needs, whenever it can.** The product owner put it as: persist the outcomes of each invariant in the database itself, rather than only on the application side | Q4, Q5, Q6, Q7, Q12, Q13, Q14, the row-shape checks |
| **The database keeps no rule that can never refuse a row** | Q11 |
| **The module is the unit of the I2 cut** | Q1, Q2, no shared domains (section 12) |
| **One source of truth, nothing copied that can drift** | Q6 (no counter), Q7 (one definition of "live"), Q3 (no second Pay table) |
| **Every reply is true when sent** (from C8a) | Q4b, Q10 |
| **A retry must find the same answer, and must never move money twice** | Q4, Q10, Q5 (`500` is not final, so the key is kept) |
| **Claim first, decide later** | Q4 (key first in T1), T2 (order lock first) |
| **Each technique is proven on PostgreSQL 18.4 before it is written down** | Section 14 |

## 3. How the session ran

```mermaid
flowchart LR
    A["Load map COM-91,<br/>claim COM-104"] --> B["Read HLD, states,<br/>DEC-004 to 007"]
    B --> C["Round 1:<br/>Q1 to Q9"]
    C --> D["Q1 to Q3 answered;<br/>Q4 explained again"]
    D --> E["Q4a, Q4b,<br/>then Q5 to Q9<br/>one at a time"]
    E --> F["DDL on PG 18.4,<br/>20 behaviour tests,<br/>EXPLAIN"]
    F --> G["Write schema.md,<br/>postgres-concepts.md,<br/>register"]
    G --> H["Side-agent note:<br/>Pay hash gap → Q10"]
    H --> I["Q10 to Q14 answered,<br/>amendments, close"]
```

- The wayfinder skill ran in "work through the map" mode. COM-104 is a `wayfinder:task` ticket. The product owner asked to grill open questions before writing them down.
- The product owner set three process rules during the session:
  1. Every question carries a concrete example, a workflow, and how the recommendation fits it.
  2. After round 1, go one question at a time.
  3. Q1 and Q2 need their full rationale in `schema.md`, because "it is very unlikely to not add foreign keys and have this kind of structure of schemas and a module". The other questions get a summary there, and this record holds every option, example, cost and alternative.
- Round 1 also listed defaults that follow repo convention or a settled decision (section 12). The product owner did not object to them.
- The product owner's first message also asked for public blog posts in addition to the PostgreSQL manual. Q9 decided where the learning material lives. The external articles were then found by web search and added to each chapter (section 18).

## 4. One schema per module (Q1)

**Problem.** The HLD splits the monolith into modules that own their data (HLD section 5), and I2 turns them into services with their own databases. Without a database structure, ownership exists only in Java packages. A reader of the database sees eleven tables in one flat list.

**Forces.**
- I1 needs one transaction across modules: T1 (order + reservations), T4 (order + stock + attempt + notification), the webhook doorbell (event + `next_check_at`).
- The I2 cut must move a module's tables with no hand-made list.
- Catalog uses `public` with no prefixes.

**Options.**

| Option | How it works | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- |
| (a) One schema per module | `payment.payment_attempt` | Ownership in the name; the I2 cut is one `pg_dump --schema`; per-module roles possible in I6 | `@Table(schema = …)` in JPA; Flyway needs the schema list; `psql` names must include the schema | **Chosen** |
| (b) `public`, no prefixes | `payment_attempt` | Shortest names | Ownership invisible; the cut needs a hand-made table list | Rejected |
| (c) `public` with prefixes | `pay_payment_attempt` | Ownership in the name | A naming habit, not a database object: a dump, a grant or a drop cannot select "all `pay_` tables" | Rejected |
| (d) One database per module now | Five databases | Real isolation | PostgreSQL cannot run one transaction across databases without two-phase commit. I1 would become I2 | Rejected |

**Decision.** (a). The product owner restated it: "per module … we can group all the inventory tables by this format. Later, when we create the different services … we can just copy those schemas with the data (tables) to the respective DBs."

**Worked example: the I2 cut of `payment`.**

```text
1. Create the database "payment".
2. pg_dump --schema=payment order_processing | psql payment
   → attempts, refunds, events, indexes, constraints and the M10 trigger move together.
3. The payment service's Flyway history starts from a baseline.
4. After the cut-over, the order service runs DROP SCHEMA payment CASCADE.
```

Step 2 restores into an empty database only because nothing in `payment` points into another schema. That is the link to Q2.

**Accepted cost.** A schema is not a security wall in I1, because one role reads all schemas. The guards are the Java architecture tests (B1) and a schema-boundary test that fails if a foreign key crosses two schemas. I6 can add a role per module.

**Reviewer questions.**
- *Why not separate databases now, since I2 needs them anyway?* I1 depends on one commit across modules (T1, T4, doorbell). Separate databases would force the I2 design into I1.
- *Does a schema stop a module from reading another module's tables?* Not in I1. The Java boundary tests do. The schema makes ownership visible and the cut mechanical.
- *Catalog uses `public`. Is this inconsistent?* Catalog is one module in one service. Order processing has four modules that become services.

**Links.** [`schema.md`, section 2](../schema.md#2-one-schema-per-module-q1) · [`postgres-concepts.md`, chapter 1](../postgres-concepts.md#1-schemas-as-module-walls) · HLD section 5

## 5. Foreign keys only inside a module (Q2)

**Problem.** In a monolith, a foreign key on every link is the normal default. Here, each cross-module link becomes a call between two services in I2, and a foreign key cannot cross two databases.

**Forces.**
- The product owner's preference for database-enforced rules (clean schema).
- A foreign key check takes `FOR KEY SHARE` on the parent row for each child insert.
- A cross-module key would make `inventory` depend on `ordering` in the database, which HLD section 4 forbids in code.
- Orders, customers and SKUs are never deleted.

**Options.**

| Option | How it works | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- |
| (a) Foreign keys inside a module only | `order_line → orders`, `refund → payment_attempt`, `stock_reservation → stock_item`, `checkout_request → orders`; cross-module columns hold an ID | Each schema dumps and restores alone; the database dependency matches the module dependency; no lock across modules | The database accepts a cross-module orphan; tests cover it | **Chosen** |
| (b) Foreign keys everywhere in I1, dropped at I2 | Normal monolith style | The database refuses every orphan in I1 | A `FOR KEY SHARE` lock across modules; a migration on a live system before each cut | Rejected |
| (c) No foreign keys at all | IDs only | Every table can move alone | Loses free protection inside a module | Rejected |

**Decision.** (a). The product owner restated the reasoning: the in-module foreign keys and the cross-module transactions hold correctness. "Our transaction runs first: the order inserts, then the reservation, so that we can show the correctness from our standard design flow." The assistant added one nuance: a **code bug** in a new use case, not only a manual edit, could create an orphan. The boundary tests, the allowed-combinations helper and an orphan-check query cover that.

**Worked example: a foreign key from `stock_reservation.order_id` to `ordering.orders`.**

| Moment | What the key does | Effect |
| --- | --- | --- |
| T1 inserts the order, then the reservations | Checks that the order exists; takes `FOR KEY SHARE` | Proves what T1 did a few statements earlier |
| Release or allocate | Nothing; the key column does not change | No gain |
| An order is deleted | Never happens | No gain |
| The I2 cut of `inventory` | The dump has a key to a table that does not exist in the new database; the restore fails | A live migration first |

**What proves existence instead.**

| Link | Proof at creation |
| --- | --- |
| `stock_reservation.order_id` | T1 inserted the order earlier in the same transaction |
| `payment_attempt.order_id` | T2 first locks the order. A lock on a missing row returns 0 rows → `404`. "You cannot lock a missing row" |
| `notification.order_id` | The confirm transaction holds the order lock |
| `provider_event.order_id` | A lookup result. Empty is correct for an unknown order (C11), so a key would add nothing |
| `orders.customer_id`, `sku` columns | `CustomerDirectory` and `ProductPricing` check them before T1. Their targets become remote services, so a key would be removed anyway |

**Accepted cost.** The database accepts an orphan across modules. The cover: the allowed-combinations helper after every fault scenario, an orphan-check query in tests and `./dev verify`, and the schema-boundary test.

**Reviewer questions.**
- *Is this "database per service" already?* Half of it: the data is split as if each module had a database, but one transaction is still shared, which I1 needs.
- *Why keep `checkout_request.order_id → orders` as a key?* Both tables belong to `ordering` and move together.
- *What catches an orphan made by a new bug?* The orphan check reads across schemas in tests only, never in the application.

**Links.** [`schema.md`, section 3](../schema.md#3-foreign-keys-only-inside-a-module-q2) · [`postgres-concepts.md`, chapter 2](../postgres-concepts.md#2-foreign-keys-and-the-locks-they-take)

## 6. The Pay request's identity (Q3, Q10, Q11)

**Problem.** The COM-104 ticket comment asked where the client's Pay key is stored and which constraint backs it. C8a needs to tell "the same Pay again" from "a different Pay" with no "in progress" record.

**Forces.**
- M15: the payment token is never stored.
- C8a: a repeated Pay never calls the provider and answers from the current state.
- C12b: the UI makes one Pay key per order and keeps it in `localStorage` under the order ID.
- With real Stripe, Stripe.js makes a new `ctoken_` each time the shopper submits the card. With stripe-mock, the page sends fixed IDs such as `pm_card_visa`, so tests would never show a token change.

**Options for the storage (Q3).**

| Option | How it works | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- |
| (a) Columns on `payment_attempt` | `pay_key`, plus a body hash (later removed by Q10) | The attempt row is already the lock | — | **Chosen** |
| (b) A separate `pay_request` table | Like the checkout record | Same shape as checkout | Copies what the attempt row already holds | Rejected |

**Options for the identity (Q10).** A side agent found the gap after Q3 was accepted: the hash of the body is mostly the hash of the token.

| Option | How it works | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- |
| (a) Order ID + Pay key only; ignore the token on a repeated key; no hash | A repeated key gets the C8a answer | C8a holds after a reload; nothing derived from the token is stored | A client bug that reuses a key "for something else" cannot be seen, but the Pay body has nothing else | **Chosen** |
| (b) The UI keeps the token in `localStorage` | Same body after a reload | — | A payment credential in browser storage; a `ctoken_` is single-use anyway | Rejected |
| (c) Keep `422` and let the UI treat it as "reload the order" | — | — | `422` would mean two things, which breaks "every reply is true when sent" | Rejected |
| (d) Hash only the fields other than the token | — | — | In I1 there are no other fields, so it is (a) | Same as (a) |

**Decision.** Q3 (a) and Q10 (a). The product owner asked whether "by order" means the order ID. It does: the ID from `POST /orders/{orderId}/payment-attempts`.

**How T2 reads a Pay request**, under the order lock:

```mermaid
flowchart TD
    R["Pay: order O1, key K, token T"] --> L["lock O1, find its attempt"]
    L -->|"none"| N["new Pay: status and expiry checks,<br/>insert CREATED with K,<br/>create + confirm with T"]
    L -->|"attempt with pay_key = K"| S["same Pay: C8a answer from state<br/>(202 / 402 / 201 / cancelled order)<br/>T is ignored, no provider call"]
    L -->|"attempt with another key"| D["409 payment-already-attempted<br/>(or order-not-payable)"]
```

**Worked example** (order `O1`, ₹1,499, key `KP`):

| # | What the shopper does | Request | Reply |
| --- | --- | --- | --- |
| 1 | Clicks Pay | `KP`, `ctoken_A` | T2 runs; one charge |
| 2 | Double-clicks | `KP`, `ctoken_A` | `202` |
| 3 | The provider is slow; reloads; types the card again | `KP`, `ctoken_B` | `202`, then "Order placed". **With the hash: `422`, an error while the money was taken** |
| 4 | Pays in a second tab | `KP` from `localStorage`, `ctoken_C` | Same as 3 |
| 5 | A UI bug makes a fresh key | `KQ` | `409 payment-already-attempted` |
| 6 | F11 (declined, cancel failed); reloads; tries another card | `KP`, `ctoken_E` | `402`. The other card is not tried: one attempt per order in the I1 core |

Why the UI shows the Pay form after a reload: the shopper sees "Waiting for payment" for `AWAITING_PAYMENT`, whether or not an attempt exists.

Example 6 shows the safety rule: while the first payment can still succeed, "same key, new token" must mean "the same payment", never "try this card", or a second charge could start.

**Checkout keeps its hash.** A checkout body says **what** is bought (lines, total), so a different body with the same key is a real conflict (`422`, O2, F03). A Pay body is a single-use credential; the amount comes from the order (M6).

**Provider keys are not the Pay key.** The product owner asked whether `provider_create_key` and `provider_confirm_key` are the keys that we send to Stripe. Yes: our own UUIDs, made once per attempt in T2, sent as Stripe's `Idempotency-Key` header. `recover` replays a lost create with `provider_create_key` (M4). `provider_confirm_key` is reused only by the SDK's retries inside one confirm call (M3). Refunds have their own `provider_idempotency_key`. The Pay key never reaches Stripe, so the same Pay key on two orders cannot collide at Stripe.

**Q11.** In the I1 core, `UNIQUE (order_id)` makes `UNIQUE (order_id, pay_key)` unable to refuse any row. The test run showed that the two indexes are 6 MB each at 200,000 attempts. The second one waits for E1, where several attempts per order make it the Pay lookup (`WHERE order_id = ? AND pay_key = ?`).

**Accepted cost.** A repeated key with a token for a different card does not try that card. In the I1 core that is correct (one attempt per order). E1 adds a new key after a final non-success (C12b).

**Reviewer questions.**
- *Is ignoring part of a request body safe for idempotency?* Yes, when that part does not define the operation. The order defines what is paid; the token only authorises one confirm.
- *Why did nobody see this in COM-103?* The C8a worked example assumed "the UI sends the same key and body again" after a reload. With stripe-mock's fixed IDs, that looks true.
- *Does this weaken M1?* No. The second Pay never reaches the provider; `UNIQUE (order_id)` still backs C8.

**Links.** [`schema.md`, section 4.4](../schema.md#44-payment) · C8, C8a, C12b in [`hld.md`, section 12](../hld.md#12-choices-this-design-makes) · DEC-004 rule 20 (amended 2026-12-11) · [COM-103 record, section 11](2026-12-10-com-103-hld-choices.md#11-a-replay-of-the-same-pay-key-c8a)

## 7. The checkout idempotency record (Q4, Q4a, Q4b, Q12)

**Problem.** The record was map fog: shape, request hash, retention, and the "in progress" lock for concurrent duplicates. COM-104 needed an "idempotency key" index, so the record was graduated into this ticket. DEC-004 rule 2 also asks two things at once when stock is short: no order and no reserved line may remain, **and** the answer must be stored on the key.

**Forces.**
- O1 (one key, at most one order), O2 (same key, other request is refused), EC3 and EC3a (double-click).
- Checkout commits nothing while it runs, so it keeps `409 idempotency-key-in-progress` (C8a).
- A PostgreSQL unique index makes a second inserter of the same key wait for the first transaction.
- A full `ROLLBACK` frees the key.

**Options for the "in progress" lock (Q4).**

| Option | How it works | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- |
| (a) Claim the key first in T1; duplicates wait on the unique index; reserve under a savepoint | `INSERT … ON CONFLICT DO NOTHING` first; `SAVEPOINT`; on a short line `ROLLBACK TO SAVEPOINT`, store the outcome, commit | One transaction; one key, one answer; no lease; a crash frees the claim by itself | A duplicate holds a connection while it waits; JPA's persistence context is not rolled back with the savepoint (COM-106) | **Chosen**. The product owner: "the savepoint approach is cleaner than others" |
| (b) A plain `ROLLBACK`, then a second transaction stores the result | — | Simple code | The rollback frees the key; the waiting duplicate runs its own checkout and may **create an order** while the first answers "insufficient stock". Two answers for one key | Rejected |
| (c) Insert the key record last | — | No early claim | Both requests reserve and insert an order; the loser fails at the end, after holding the stock locks, and gets an error instead of the replay | Rejected |
| (d) An `IN_PROGRESS` row with a lease, committed before T1 | The classic idempotency store | Works across services | A crash leaves a stuck row until the lease ends; needs polling | Rejected |

**Worked example: insufficient stock** (customer `C1`, key `K1`; `MUG-01` × 1 with 5 free, `TEE-02` × 3 with 2 free). The product owner asked for this example after the first explanation was not clear.

| After | `checkout_request K1` | Order + lines | `MUG-01.reserved` |
| --- | --- | --- | --- |
| Claim `K1` | exists, not visible to others | — | 0 |
| `SAVEPOINT reserve_lines`, insert order, reserve `MUG-01` | exists | exist | 1 |
| `TEE-02`: `UPDATE 0` (a normal answer, not an error) | exists | exist | 1 |
| `ROLLBACK TO SAVEPOINT reserve_lines` | **still exists** | **gone** | **0** |
| Outcome `INSUFFICIENT_STOCK`, `COMMIT` | committed with its answer | — | 0 |

**Worked example: the double-click.**

```mermaid
sequenceDiagram
    participant A as Request A (K1)
    participant DB as PostgreSQL
    participant B as Request B (K1)
    A->>DB: INSERT K1 (claim)
    B->>DB: INSERT K1 ON CONFLICT DO NOTHING
    Note over B,DB: waits on the unique index entry
    A->>DB: reserve, fail, ROLLBACK TO SAVEPOINT
    A->>DB: outcome INSUFFICIENT_STOCK, COMMIT
    DB-->>B: 0 rows (conflict)
    B->>DB: read K1
    B-->>B: replay "insufficient stock (TEE-02)"
```

A price change is checked before the savepoint, changes nothing, and stores `PRICE_CHANGED`.

**The long wait.** `SET LOCAL lock_timeout` around the claim only. A timeout (`55P03`) gives `409 idempotency-key-in-progress`. The timeout is reset after the claim. Otherwise a normal queue on a hot SKU row (EC10) would be reported as "in progress". This reset was found while writing the T1 statements.

**Key scope.** `PRIMARY KEY (customer_id, checkout_key)`, so one customer's key never matches another customer's order.

**Q4a: retention.**

| Option | Gains | Costs | Verdict |
| --- | --- | --- | --- |
| (a) 24 hours | Covers a lost reply, a reload, an outage up to the 6-hour alert; matches Stripe's key window | A cleanup batch; a key older than 24 hours makes a duplicate **unpaid** order that expires in 10 minutes | **Chosen** |
| (b) 90 days, like Catalog's `product_command` | Audit trail | Here the order is the audit record | Rejected |
| (c) Never delete | No job | Grows with every checkout, for no reader | Rejected |

Worked example: the `201` is lost at 10:00 → replay at 10:01 and after a 5-hour outage → an old tab on day 3 sends `K1` → new order `O2`, never paid, expires in 10 minutes. C12 makes this rare: the UI makes a new key after every final reply.

**Q4b: what a replay returns.** The record stores typed columns, not an HTTP body (no JSONB for the application to check).

| First reply (lost) | Change before the retry | Replay | Why |
| --- | --- | --- | --- |
| `201`, order `AWAITING_PAYMENT` | Paid in another tab: `CONFIRMED` | `201` with the order **as it is now** | C8a's principle: true when sent |
| Insufficient stock (`TEE-02`) | Someone restocked | The **stored** answer with `TEE-02` | Re-running the check would be a new checkout, maybe an order under an old key |
| `422 price-changed` | — | The stored type, with **current** prices | The UI needs current prices; C12 makes a new key after this reply |

**Q12: a claimed key with no answer.** A `CHECK` runs at once, so it cannot say "not empty at commit". A deferred constraint trigger runs at `COMMIT` and refuses a claim with no outcome. Without it, every replay would find a row with no answer for 24 hours. The `checkout_request_outcome_shape` check uses `CASE`, because the "if and only if" form `(outcome = 'X') = (order_id IS NOT NULL)` **accepts** an empty outcome with an order ID (a `CHECK` passes on `NULL`). The test run proved this trap.

**Accepted cost.** A duplicate holds a connection while it waits. The duplicates come from one shopper's clicks, and `lock_timeout` bounds the wait.

**Reviewer questions.**
- *Why not a lease row, as Stripe-like designs use?* A lease row can be left stuck by a crash. The index entry is released by PostgreSQL when the transaction ends, crash included.
- *Is one savepoint per checkout a performance risk?* No. The subtransaction cache problem starts above 64 open subtransactions per backend; T1 uses one.
- *Why scope the key per customer?* So that a guessed or reused key never returns another customer's order.
- *Why the request hash here but not for Pay?* The checkout body defines what is bought (section 6).

**Links.** [`schema.md`, sections 4.2 and 7.1](../schema.md#71-t1-checkout-claim-the-key-then-reserve-under-a-savepoint-q4) · [`postgres-concepts.md`, chapters 5, 7, 8, 16](../postgres-concepts.md#7-savepoints) · O1, O2, EC3, EC3a, C12

## 8. Order number collisions (Q5)

**Problem.** DEC-006 fixes `ORD-YYMM-XXXXXX` with six random Crockford characters and one retry on a collision. This was map fog: where the generator lives, and how the retry works inside T1.

**Forces.** About 1.07 billion numbers per month; at 100,000 orders a month one insert collides about once in 10,700, two in a row about once in 100 million. In PostgreSQL, any error aborts the whole transaction.

**Options.**

| Option | How it works | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- |
| (a) `INSERT … ON CONFLICT (order_number) DO NOTHING RETURNING id` | 0 rows → new number, one retry | No error, T1 stays healthy; a duplicate primary key still raises | — | **Chosen** |
| (b) A second savepoint around the insert, catch the violation | — | Works | More moving parts for a rare event | Rejected |
| (c) `SELECT` first, then insert | — | — | Two shoppers both see "free"; a read then a write is not concurrency control (standards 6.3) | Rejected |
| (d) A sequence | No collisions | — | Shows sales volume and order rate (charting record G5) | Rejected |
| (e) A plain insert, catch, retry | — | — | The test showed `current transaction is aborted` on the retry | Rejected |

**Decision.** (a). The generator is `OrderNumberGenerator` in `ordering`, with an injected `Clock` and `SecureRandom`. A regular-expression `CHECK` enforces the format and refuses `I`, `L`, `O`, `U`.

**The second miss.** The product owner asked why the reply is `500`.

| Status | Tells the client | Tells us | Fits? |
| --- | --- | --- | --- |
| `500` | Our fault, unexpected | `ERROR` log; error-rate alert | ✔ Two misses in a row point to a defect, such as a broken random source or a frozen `Clock` |
| `503` + `Retry-After` | Temporary (C11b) | Counted as an outage | ✘ Hides a bug; with a broken generator every retry fails |
| `409` | Conflict with the resource state | Looks like a client problem | ✘ The client did nothing wrong |

The shopper is not stuck: under C12, `500` is not a final reply, so the UI keeps the key; T1 rolled back, so the next click runs a clean checkout. The product owner accepted: "keep 500".

**Reviewer questions.**
- *Why name the conflict target?* A bare `ON CONFLICT DO NOTHING` hides every unique conflict, including a bug.
- *What if two shoppers draw the same number at once?* The second waits on the index entry; it gets 0 rows if the first commits, 1 row if it rolls back.

**Links.** [`schema.md`, section 7.2](../schema.md#72-the-order-number-retry-q5) · [`postgres-concepts.md`, chapter 6](../postgres-concepts.md#6-insert--on-conflict) · DEC-006 · EC7

## 9. Refunds never exceed the captured amount (Q6)

**Problem.** M10 says "a database check". A `CHECK` sees one row; the rule spans one attempt and many refunds.

**Worked example.** In I3, two support agents refund ₹1,000 and ₹800 on a ₹1,499 payment at the same second. Each reads "₹0 refunded", both insert: ₹301 lost. The designed path takes the order lock first, so the risk is a path that forgets it: an I3 tool, a script, a manual fix.

**Options.**

| Option | How it works | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- |
| (a) Counter column + `CHECK`, kept by a trigger | `refunded_amount <= amount` | The rule is in the table definition | The same fact stored twice; a direct `UPDATE` of the counter makes them disagree | Proposed first, then replaced |
| (b) A sum check in a trigger | Lock the attempt, sum the non-`FAILED` refunds, raise `check_violation` with a constraint name | One source of truth; nothing can drift; Java sees a normal `CHECK` error | The rule lives in a function | **Chosen** |
| (c) The application checks | Java sums | No database code | Any path that skips it breaks M10 | Rejected |
| (d) Rely on "one refund per success" in I1 | — | — | No protection for I3 partial refunds | Rejected |

**Decision.** (b). The same trigger also refuses a refund against an attempt that is not `SUCCEEDED`.

**Test.** X inserts ₹1,000 and holds for 2 seconds; Y inserts ₹800, waits 1,474 ms for the attempt lock, then gets `refunds 180000 exceed captured 149900`. Under `READ COMMITTED`, Y's `SUM` takes a new snapshot after the lock, so it sees X's row.

**Why `FAILED` does not count.** R1 ₹1,499 goes `SUCCEEDED → FAILED` (card closed, F22). The manual remedy adds R2 ₹1,499. If `FAILED` still counted, the database would refuse the refund we owe.

**Reviewer questions.**
- *Why `FOR NO KEY UPDATE` on the attempt?* It queues refund changes but does not block the `FOR KEY SHARE` lock that a refund insert's foreign key check needs.
- *Does the trigger break the lock order S7?* In our flows every refund change already holds the order lock, so the attempt lock is uncontended there.

**Links.** [`schema.md`, section 4.4](../schema.md#44-payment) · [`postgres-concepts.md`, chapter 9](../postgres-concepts.md#9-trigger-functions-that-act-like-constraints) · M10, M12, F22

## 10. Live attempts and the E1 step (Q7)

**Problem.** "Live attempt" (C1) is `CREATED`, `UNKNOWN`, or `DECLINED` with an open PaymentIntent. Five places need it: the release rule, the cancel reply, the gauge, the 6-hour alert, the test helper. Five copies of one `WHERE` drift apart, and the F11 bug was exactly a copy that forgot the `DECLINED` case.

**Options.**

| Option | Gains | Costs | Verdict |
| --- | --- | --- | --- |
| (a) A `STORED` generated column `live` | One definition; indexable (`… WHERE live`); PostgreSQL sets it on every write | One byte per row; JPA maps it read-only | **Chosen** |
| (b) A `VIRTUAL` generated column (PostgreSQL 18 default) | No storage | Cannot be indexed | Rejected |
| (c) The predicate written in each query | No column | Five copies drift | Rejected |

**Worked example: F11.** `CREATED` (`live` = true) → `402` and the cancel times out: `DECLINED`, `intent_closed_at` empty, `live` = true → the shopper clicks Cancel and gets `202` → `recover` cancels the PaymentIntent and sets `intent_closed_at` → PostgreSQL sets `live` = false → the release rule sees it in the same transaction. A direct `UPDATE … SET live = true` was refused in the test.

**The `intent_closed_at` check.** The product owner asked what `payment_attempt_intent_closed` does. It is a row-shape rule: `NOT_CHARGED` must have `intent_closed_at` (we cancelled it); `DECLINED` may have either (C1); `CREATED`, `UNKNOWN` and `SUCCEEDED` must not (a closed PaymentIntent would no longer be that status, and a succeeded one cannot be cancelled). It stops "No money was taken" while the PaymentIntent is open (M8), and a charged payment marked closed. The `OR` form was rewritten as a `CASE` that reads like the table, and the `NULL` trap of `CHECK` was explained.

**The E1 step (the ticket comment).** The mechanics are fixed: build the partial unique index `CONCURRENTLY` in its own migration with no transaction, add `UNIQUE (order_id, pay_key)` (Q11), then drop `payment_attempt_one_per_order`. The new guards come first, so there is never a moment with no guard.

**Gap found: the predicate.** DEC-004 rule 5 says that in E1 a declined PaymentIntent is not cancelled, because the retry uses it again. Then the declined attempt is still live, and `WHERE live` refuses the retry. The retry also reuses the PaymentIntent ID, which `payment_attempt_provider_payment_id_key` refuses. E1 must first choose "the retry supersedes the old attempt" or "the retry is a new confirm on the same attempt". The product owner chose: "keep E1 as open points".

**Reviewer questions.**
- *Why not decide E1 now?* E1 is an extension after the I1 core, and its retry model is a product choice with its own costs.
- *Can the generated column read the order?* No. It may use only columns of the same row.

**Links.** [`schema.md`, sections 4.4 and 9](../schema.md#9-migrations) · [`postgres-concepts.md`, chapters 4 and 15](../postgres-concepts.md#4-generated-columns) · C1, DEC-004 rule 5, F11

## 11. Provider events (Q8)

**Problem.** W2 stores each event once. C11 stores verified events for an unknown order as evidence. A Stripe payload can hold the billing name, email and card last-4. W3 says that we never act on the content.

**Options for the payload.**

| Option | Gains | Costs | Verdict |
| --- | --- | --- | --- |
| (a) No payload: event ID, type, object ID, order ID (empty if unknown), provider time, received time | No PII; no temptation to act on the content; small rows | Debugging uses the Stripe Dashboard or the stripe-mock journal | **Chosen** |
| (b) `payload jsonb` | Full evidence | A PII store; a JSON copy nobody should read | Rejected |

**Options for retention.**

| Option | Gains | Costs | Verdict |
| --- | --- | --- | --- |
| (a) 30 days, bounded batch delete | Longer than the 3-day redelivery window; covers C11 investigations and the reconciliation look-back | One cleanup batch | **Chosen** |
| (b) Forever | No job | Grows for no reader | Rejected |
| (c) 3 days | Smallest | No room for investigations | Rejected |

**Worked example.** `evt_A` stored → the same `evt_A` again gets 0 rows from `ON CONFLICT (event_id) DO NOTHING` → `2xx`, no-op (F13). `evt_B`, a refund event with no `order_id`, finds the order through the attempt's PaymentIntent ID (EC60). `evt_C` for an unknown `pi_999` is stored with an empty `order_id`, a `WARN` and a counter (C11).

**Links.** [`schema.md`, section 4.4](../schema.md#44-payment) · W2, W3, C11

## 12. Row-shape rules and table conventions (Q13, Q14, defaults)

**Defaults from round 1** (repo convention or a settled decision; not objected to):

| Default | Reason | Alternative rejected |
| --- | --- | --- |
| States as `varchar` with a named `CHECK` | A migration can change the list | PostgreSQL `ENUM`: values cannot be removed |
| Money as `bigint` paise + `currency char(3) CHECK (currency = 'INR')` | M14 | — |
| `timestamptz` everywhere | — | — |
| No `@Version` column | Guarded updates and the order lock are the concurrency control | Optimistic locking |
| Lease index `ON orders (next_check_at) WHERE next_check_at IS NOT NULL` | Only due orders are in it | A full index |
| `UNIQUE (order_id, type)` on notifications | O6 | — |
| Order lock `FOR NO KEY UPDATE` | It does not block child inserts | `FOR UPDATE` |
| Named constraints | A log line names the rule | Generated names |

**Changed while writing:** round 1 proposed a shared money **domain**. It was dropped, because a domain lives in one schema, and sharing it would tie two module schemas together (Q1).

**Added while writing, confirmed as Q13 and Q14:**

| Rule | What it holds | Why |
| --- | --- | --- |
| `refund.failure_handled_at` | A person closed a `FAILED` case | The failed-refunds gauge counts "`FAILED` and not yet handled" (HLD section 9) |
| Refund `reason`: `CUSTOMER_CANCELLED`, `LATE_SUCCESS`, `STOCK_UNAVAILABLE` | Which rule made the refund | DEC-005 rules 7 and 12, DEC-004 rule 18 |
| `orders_cancel_request_outcome` | A cancel request ends every outcome as `CUSTOMER_CANCELLED` (C2) | Also forbids `CONFIRMED` with a cancel request. Written in the `CASE` form; the first `OR` form missed exactly this case (correction 8) |
| `orders_due_until_final` | O3 | — |
| `payment_attempt_settled_has_intent`, `refund_settled_has_provider_id` | A settled record names its provider object (M11) | — |

The product owner summarised Q11 to Q14 as one rule: persist the outcome of each invariant in the database, not only in the application. Q11 is the other side of that rule.

### Q15: a create that Stripe refuses (PR #20 review, 2026-12-11)

**Problem.** `payment_attempt_settled_has_intent` and `refund_settled_has_provider_id` allowed a final state only with a `pi_` or `re_` ID. A create that Stripe refuses with a `4xx` makes no object, so no ID exists. The HLD reply table had no row for this case.

| Example | Before Q15 |
| --- | --- |
| A bug sends an amount that Stripe refuses: `400` on the PaymentIntent create | The attempt cannot become `NOT_CHARGED`. It stays live (S3), so the order's stock is held for ever |
| Someone refunds the charge in the Stripe Dashboard; our refund create gets `400 charge_already_refunded` | The refund cannot become `FAILED`. It stays `PENDING`, retried hourly, alert at 6 hours. A person cannot close it either: the same `CHECK` refuses a manual update |

**Options.**

| Option | Gain | Cost | Verdict |
| --- | --- | --- | --- |
| (a) Relax the checks: `NOT_CHARGED` and `FAILED` need no ID | No new column | The database can no longer tell "Stripe refused" from "our code lost the ID". The product owner raised this | Rejected |
| (a, strict) A `create_refused_code` column; exactly one of the ID and the code | A missing ID is allowed only when a recorded refusal explains it. The code is also the evidence for the alert | One nullable column per table | **Chosen** |
| (b) Known gap next to F31 | No change | The record can never be closed, not even by hand | Rejected |
| Reuse `decline_code` or `failure_reason` | No new column | They already mean "decline of a real PaymentIntent" and "failure of a real refund". "Exactly one of ID and code" could not be stated | Rejected |

**The cost of the column.** The product owner asked whether the extra `NULL` columns are wasteful. PostgreSQL stores a `NULL` as one bit in the row's null bitmap and no data bytes. With 14 or 15 columns, the bitmap fits in the padding of the row header that already exists. Measured on PostgreSQL 18.4 with 200,000 attempts and 20,000 refunds, after `VACUUM FULL`: table size (36,331,520 and 3,153,920 bytes) and average row size (176 and 152 bytes) did not change.

**Which `4xx` counts.** A `4xx` other than `409` (a concurrent request with our key), `429` (rate limit) and `idempotency_error` (our key reused with other parameters, so the first create may exist). Those three stay "unknown" and are retried or alerted.

**Amended:** DEC-004 rule 6, DEC-005 rule 11, `domain-and-states.md` section 5 and the refund diagram, HLD EC32a and EC58a, new fault scenario F34.

## 13. Learning material and the query register (Q9)

**Options for the learning material.**

| Option | Gains | Costs | Verdict |
| --- | --- | --- | --- |
| (a) `schema.md` for the spec, with 💡 boxes that link to `postgres-concepts.md` | The spec stays short; the blog grows; both in Git and in one PR | Two files to keep in sync | **Chosen** |
| (b) Everything in `schema.md` | One file | A slice developer scrolls through teaching | Rejected |
| (c) A private claude.ai page | Easy to share | Not in Git or the PR; not next to the design | Rejected |

Each chapter of `postgres-concepts.md` has: the problem from our flows, what PostgreSQL does, our SQL, traps, then the manual and public articles. The product owner clarified that the first request meant **external** blogs in addition to the manual, and agreed that a self-written blog is also useful. Both are in the file.

**The query register.** The product owner asked for a separate register for order processing, grouped for easy reading, instead of adding rows to `docs/development/database-query-register.md`, which holds Catalog and Identity Access rows. The new register groups 45 rows by flow (checkout, Pay, cancel, recovery, webhook, reads, gauges, cleanup, tests, platform). A pointer line was added to the shared register, because `AGENTS.md` sends readers there.

## 14. Verification evidence

All on `postgres:18.4` (the image in `deployment/local/compose.yaml`), 2026-12-10 and 2026-12-11. The final run took the DDL straight from `schema.md`.

| Claim | Result |
| --- | --- |
| The savepoint example | `INSUFFICIENT_STOCK`, `TEE-02`; 0 orders, 0 reservations, `MUG-01` back to 0 |
| The unique-index wait | The duplicate waited 2,491 ms, then got `INSERT 0 0` and the first session's outcome |
| `lock_timeout` | Cancelled after 1 s while inserting the index tuple |
| `ON CONFLICT (order_number)` | 0 rows, no error; the retry committed. A plain insert aborted the transaction. A duplicate primary key still raised |
| Deferred trigger | A claim with no outcome was refused at `COMMIT` |
| The `NULL` trap | The naive `CHECK` accepted the row; the `CASE` form refused it |
| C2 (PR #20 review, 2026-12-11) | The first `OR` form accepted `CONFIRMED` with a cancel request; the `CASE` form refused it |
| M10 | The second refund waited 1,474 ms and was refused; `FAILED` freed the amount |
| `live` | true → false through F11; a direct write refused |
| F33 | A second attempt for one order refused |
| `CREATE INDEX CONCURRENTLY` | Built outside a transaction; refused inside one |
| `EXPLAIN ANALYZE`, 200,000 orders | Every key query used its index; partial indexes 16 kB against 6 MB for a full one |

## 15. Corrections

| # | First proposal | Caught by | Change |
| --- | --- | --- | --- |
| 1 | Q6: a counter column `refunded_amount` kept by a trigger | The assistant, while writing it out | A sum check in a trigger: the same protection with no copied number |
| 2 | Q3: a SHA-256 hash of the Pay body, so "same key, different body" gets `422` (inherited from C8a) | A side agent, after the files were written | Q10: the Pay identity is order ID + Pay key; the token is ignored. C8a, EC13, DEC-004 rule 20 and `flows.md` amended |
| 3 | `UNIQUE (order_id, pay_key)` in the I1 core | The `EXPLAIN` run (two 6 MB indexes on one leading column) | Q11: moved to the E1 migration |
| 4 | A shared money domain | The assistant, from the Q1 rule | Dropped; plain `bigint` with `CHECK` per table |
| 5 | `SET LOCAL lock_timeout` for the whole T1 | The assistant, while writing T1 | Reset after the claim, so a hot-SKU queue is not reported as "in progress" |
| 6 | The first Q4 explanation of the savepoint | The product owner ("I can't relate it properly") | Re-explained with a step-by-step table and a double-click timeline |
| 7 | `checkout_request` "if and only if" checks written with `=` | The assistant, then proven by test | `CASE` form, because a `NULL` outcome would pass the `=` form |
| 8 | `orders_cancel_request_outcome` as `… OR cancel_reason = 'CUSTOMER_CANCELLED'` | The Codex review on PR #20, then proven by test | `CASE` form. A `CONFIRMED` order has no reason, so the last term was `NULL` and the `CHECK` passed: the one case the rule exists for. The same trap as correction 7, missed because Q14 had no test |
| 9 | Smaller fixes from the PR #20 review | An Opus review agent | Named conflict target on the checkout claim; T2 lock reads `total_amount`; the M10 lock sentence in `postgres-concepts.md` chapter 11; the refund insert runs after the change to `SUCCEEDED`; the `422` row in `flows.md` is checkout only |
| 10 | `recover` set the next backoff time with no condition (register row "Set the next backoff step") | An Opus review agent (PR #20) | A doorbell during the provider call was overwritten, so a success webhook could wait up to an hour. The write now keeps any value that is not the claimed lease (`schema.md` section 7.5). Tested on PG 18.4 |
| 11 | `NOT_CHARGED` and `FAILED` allowed only with a provider ID | An Opus review agent (PR #20); the product owner chose the strict form | Q15, section 12 |
| 12 | The lease value for `recover` taken from Java | A side agent | Microseconds in PostgreSQL against nanoseconds in a Java `Instant` could make the lease test never match, so the backoff never grows. The claim now returns the stored value (`RETURNING id, next_check_at`) |

## 16. Deferred

| Item | Owner |
| --- | --- |
| E1 retry model: supersede or re-confirm; the partial-index predicate; `provider_payment_id` uniqueness; the attempt limit | COM-91 map fog ("E1 retry model") |
| How T1 makes its savepoint with JPA (`PROPAGATION_NESTED` does not roll back the persistence context) | COM-106 |
| The `lock_timeout` value; where the cleanup jobs run; JPA mapping of `live` and of schema names; the schema-boundary test and orphan check in S1 | COM-106 |
| The body of each checkout replay; the `insufficient-stock` body with `rejected_sku` | COM-105 |
| Seed data and the local stack | COM-91 map fog |
| The cancelled or refunded order notification (F30); a new `notification.type` value | COM-91 map fog |
| The manual remedy for a `FAILED` refund (uses `failure_handled_at`) | COM-91 map fog |
| Per-module database roles | I6 |

## 17. Unverified facts

| Fact | Where the design uses it | Source in the session |
| --- | --- | --- |
| Stripe.js makes a new `ctoken_` on each submit, and a `ctoken_` works only once | Q10 | The COM-98 spike saw "only once"; "new on each submit" was not checked against Stripe's documentation |
| Stripe keeps events for 30 days | Q8 retention | Stated, not checked |
| Stripe redelivers webhooks for about 3 days | Q8 retention | From the HLD, not checked again |
| Stripe keeps idempotency keys for at least 24 hours | Q4a | From DEC-005 rule 9 |
| The subtransaction cache holds 64 entries per backend | Q4 cost | Secondary sources (postgres.ai, Cybertec, through search) |
| Collision rates of the order number | Q5 | Arithmetic on 32⁶; no data |
| The Cybertec article URLs in `?p=` form resolve to the named articles | Reading list | Search results; not opened |

Every PostgreSQL 18 behaviour that a decision relies on was run (section 14).

## 18. Reading list

**PostgreSQL 18 manual:** [Schemas](https://www.postgresql.org/docs/current/ddl-schemas.html) · [Constraints](https://www.postgresql.org/docs/current/ddl-constraints.html) · [Generated columns](https://www.postgresql.org/docs/current/ddl-generated-columns.html) · [Index uniqueness checks](https://www.postgresql.org/docs/current/index-unique-checks.html) · [`INSERT … ON CONFLICT`](https://www.postgresql.org/docs/current/sql-insert.html#SQL-ON-CONFLICT) · [`SAVEPOINT`](https://www.postgresql.org/docs/current/sql-savepoint.html) · [Subtransactions](https://www.postgresql.org/docs/current/subxacts.html) · [`CREATE TRIGGER`](https://www.postgresql.org/docs/current/sql-createtrigger.html) · [PL/pgSQL triggers](https://www.postgresql.org/docs/current/plpgsql-trigger.html) · [Read Committed](https://www.postgresql.org/docs/current/transaction-iso.html#XACT-READ-COMMITTED) · [Row-level locks](https://www.postgresql.org/docs/current/explicit-locking.html#LOCKING-ROWS) · [Partial indexes](https://www.postgresql.org/docs/current/indexes-partial.html) · [UUID functions](https://www.postgresql.org/docs/current/functions-uuid.html) · [`CREATE INDEX CONCURRENTLY`](https://www.postgresql.org/docs/current/sql-createindex.html#SQL-CREATEINDEX-CONCURRENTLY) · [`lock_timeout`](https://www.postgresql.org/docs/current/runtime-config-client.html#GUC-LOCK-TIMEOUT) · [Using `EXPLAIN`](https://www.postgresql.org/docs/current/using-explain.html)

**Articles:** Brandur Leach, [Idempotency keys in Postgres](https://brandur.org/idempotency-keys) and [Atomic transactions for an idempotent API](https://brandur.org/http-transactions) · Stripe, [Idempotency](https://stripe.com/blog/idempotency) · Cybertec, [SELECT FOR UPDATE considered harmful](https://www.cybertec-postgresql.com/en/?p=128447) and [Row locks](https://www.cybertec-postgresql.com/en/?p=44678) · Postgres Pro, [Row-level locks](https://postgrespro.com/blog/pgsql/5968005) · Nordeus, [Postgres locking revealed](https://engineering.nordeus.com/postgres-locking-revealed/) · postgres.ai, [Subtransactions considered harmful](https://postgres.ai/blog/20210831-postgresql-subtransactions-considered-harmful) · GitLab, [Eliminating subtransactions](https://about.gitlab.com/blog/2021/09/29/why-we-spent-the-last-month-eliminating-postgresql-subtransactions/) · depesz, [SKIP LOCKED](https://www.depesz.com/2014/10/10/waiting-for-9-5-implement-skip-locked-for-row-level-locks/) · Encore, [Job queue with SKIP LOCKED](https://encore.dev/articles/postgres-job-queue-skip-locked) · EDB, [Virtual generated columns](https://www.enterprisedb.com/blog/journey-virtual-generated-columns) · Aiven, [Why generated columns became virtual](https://aiven.io/blog/exploring-why-postgresql-made-generated-columns-virtual) · AWS, [Duplicate key violations](https://aws.amazon.com/blogs/database/hidden-dangers-of-duplicate-key-violations-in-postgresql-and-how-to-avoid-them/) · Markus Winand, [Use The Index, Luke: partial indexes](https://use-the-index-luke.com/sql/where-clause/partial-and-filtered-indexes)
