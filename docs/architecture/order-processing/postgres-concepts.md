# PostgreSQL concepts behind the order-processing schema

> **Type:** Learning material, written as a blog post. It is not a spec: [`schema.md`](schema.md) is the spec.
> **Written for:** a reader who knows SQL and DDL, and wants to know *why* each PostgreSQL technique in the order schema works, *what* it does inside PostgreSQL, and *how* it keeps the design simple.
> **Version:** PostgreSQL 18. Every example ran on PostgreSQL 18.4 on 2026-12-10. The numbers in the examples come from that run ([`schema.md`, section 12](schema.md#12-verification-on-postgresql-184)).

## How to read this

Each chapter has the same five parts:

| Part | What it gives you |
| --- | --- |
| **The problem** | A real situation from our flows: a double-click, two support agents, a lost reply |
| **What PostgreSQL does** | The mechanism, in plain words |
| **How we use it** | The exact SQL from `schema.md` |
| **Traps** | What goes wrong when the technique is used carelessly |
| **Read more** | The PostgreSQL 18 manual page first, then good public articles |

You can read the chapters in any order. Each links back to the place in `schema.md` where the technique is used. The chapters follow a checkout from the first click to the money:

```mermaid
flowchart LR
    A["Module walls<br/>ch. 1–2"] --> B["Row rules<br/>ch. 3–4"]
    B --> C["Uniqueness and<br/>idempotency<br/>ch. 5–8"]
    C --> D["Rules across rows<br/>ch. 9"]
    D --> E["Concurrency<br/>ch. 10–12, 16"]
    E --> F["Indexes and IDs<br/>ch. 13–15"]
    F --> G["Operations<br/>ch. 17–18"]
```

## Contents

1. [Schemas as module walls](#1-schemas-as-module-walls)
2. [Foreign keys and the locks they take](#2-foreign-keys-and-the-locks-they-take)
3. [CHECK constraints: row shape and the NULL trap](#3-check-constraints-row-shape-and-the-null-trap)
4. [Generated columns](#4-generated-columns)
5. [Unique indexes, NULLs and the unique-index wait](#5-unique-indexes-nulls-and-the-unique-index-wait)
6. [INSERT … ON CONFLICT](#6-insert--on-conflict)
7. [Savepoints](#7-savepoints)
8. [Deferred constraint triggers](#8-deferred-constraint-triggers)
9. [Trigger functions that act like constraints](#9-trigger-functions-that-act-like-constraints)
10. [READ COMMITTED and guarded updates](#10-read-committed-and-guarded-updates)
11. [Row lock modes](#11-row-lock-modes)
12. [SKIP LOCKED leases](#12-skip-locked-leases)
13. [Partial indexes and INCLUDE](#13-partial-indexes-and-include)
14. [UUIDv7 and index order](#14-uuidv7-and-index-order)
15. [CREATE INDEX CONCURRENTLY and two-step migrations](#15-create-index-concurrently-and-two-step-migrations)
16. [`lock_timeout` and `statement_timeout`](#16-lock_timeout-and-statement_timeout)
17. [Bounded batch deletes](#17-bounded-batch-deletes)
18. [Reading our EXPLAIN plans](#18-reading-our-explain-plans)
19. [What we did not use, and why](#19-what-we-did-not-use-and-why)
20. [Further reading](#20-further-reading)

---

## 1. Schemas as module walls

**The problem.** The order service has four modules that will become four services in I2. In one flat list of eleven tables, nobody can see which module owns `refund`. At the I2 cut, someone must list the `payment` tables by hand, and a forgotten table is lost.

**What PostgreSQL does.** A **schema** is a namespace inside one database. It holds tables, indexes, functions and types. Schemas of one database share everything that matters for I1: one connection can join them, and one transaction can change all of them. A schema is also a unit for tools and permissions:

- `pg_dump --schema=payment` dumps exactly that schema.
- `GRANT USAGE ON SCHEMA payment TO payment_module` limits a role to one schema.
- `DROP SCHEMA payment CASCADE` removes it with everything inside.

A name like `payment.refund` is *schema-qualified*. A bare `refund` is looked up through `search_path`, which is `"$user", public` by default.

**How we use it.** Each module has one schema ([`schema.md`, section 2](schema.md#2-one-schema-per-module-q1)). T1 still writes `ordering.orders` and `inventory.stock_reservation` in one transaction, because both are in one database.

**Traps.**

- A schema is **not** a security wall while one role can read all schemas. In I1 the Java architecture tests are the wall. Per-module roles can come in I4.
- A forgotten schema name in `psql` does not fail loudly: `SELECT * FROM orders` looks in `public` and says "relation does not exist". Always qualify names.
- A function or a foreign key that points into another schema makes the dump of one schema fail to restore alone. Chapter 2 is about that.

**Read more.** [Schemas](https://www.postgresql.org/docs/current/ddl-schemas.html) (manual, section 5.10) · [`pg_dump`](https://www.postgresql.org/docs/current/app-pgdump.html) (`--schema`)

---

## 2. Foreign keys and the locks they take

**The problem.** A foreign key from `inventory.stock_reservation.order_id` to `ordering.orders` looks free. It is not.

**What PostgreSQL does.** A foreign key is enforced by internal triggers. When you insert a child row (or change its key column), PostgreSQL runs, in effect:

```sql
SELECT 1 FROM ordering.orders WHERE id = :orderId FOR KEY SHARE;
```

`FOR KEY SHARE` is the weakest row lock (chapter 11). It stops anyone from **deleting the parent or changing its key** until the child's transaction ends. That is how the foreign key stays true under concurrency. The lock also creates a dependency between the two tables: you cannot drop the parent table, or its schema, while the child points at it.

**How we use it.** Inside a module, every link is a foreign key: `order_line → orders`, `refund → payment_attempt`, `stock_reservation → stock_item`. Across modules, a column holds the ID only. [`schema.md`, section 3](schema.md#3-foreign-keys-only-inside-a-module-q2) has the worked example: what a cross-module key would do in T1, at release, and at the I2 cut, where it would make `pg_dump --schema=inventory` fail to restore.

**What protects a cross-module link instead.** A row lock proves that a row exists. T2 starts with `SELECT … FROM ordering.orders WHERE id = :id FOR NO KEY UPDATE`. If the order does not exist, that returns 0 rows, and the request stops with `404` before any attempt is inserted. Orders are never deleted, so the attempt's `order_id` stays valid for as long as the attempt lives.

**Traps.**

- `ON DELETE CASCADE` on a business record can delete history by accident. We never delete orders, so we use no cascade.
- PostgreSQL does **not** index the child column of a foreign key for you. Without an index, a delete of the parent scans the whole child table. Our in-module foreign keys are all covered by a primary key or an index (`order_line_pkey`, `refund_payment_attempt`).
- `SELECT … FOR UPDATE` on a parent row **blocks** inserts of child rows, because `FOR UPDATE` conflicts with `FOR KEY SHARE`. That is why we lock orders with `FOR NO KEY UPDATE` (chapter 11).

**Read more.** [Foreign keys](https://www.postgresql.org/docs/current/ddl-constraints.html#DDL-CONSTRAINTS-FK) · [Row-level locks](https://www.postgresql.org/docs/current/explicit-locking.html#LOCKING-ROWS) · Laurenz Albe (Cybertec), [*SELECT FOR UPDATE considered harmful in PostgreSQL*](https://www.cybertec-postgresql.com/en/?p=128447)

---

## 3. CHECK constraints: row shape and the NULL trap

**The problem.** An order has a `cancel_reason` only when it is `CANCELLED`. An attempt has `intent_closed_at` only in some states. Java can check this, but a manual `UPDATE` during an incident, or a new code path, can skip Java.

**What PostgreSQL does.** A `CHECK` constraint is a boolean expression over **one row**. PostgreSQL evaluates it on every `INSERT` and `UPDATE` of that row and refuses the row if the result is `false`.

**How we use it.** We call these *row-shape* rules: for each state, which columns must be filled and which must be empty.

```sql
-- "if and only if": compare two booleans
CONSTRAINT orders_cancel_reason_iff_cancelled
    CHECK ((status = 'CANCELLED') = (cancel_reason IS NOT NULL)),

-- one rule per state: CASE reads like the table in the design
CONSTRAINT payment_attempt_intent_closed CHECK (
    CASE status
        WHEN 'NOT_CHARGED' THEN intent_closed_at IS NOT NULL
        WHEN 'DECLINED'    THEN true
        ELSE                    intent_closed_at IS NULL
    END)
```

**The trap: a CHECK passes on NULL.** The manual says that a check constraint is satisfied when its expression is **true or null**. SQL logic has three values, and `NULL = false` is `NULL`, not `false`. Our test showed it:

```sql
CREATE TEMP TABLE trap (outcome text, order_id int,
    CHECK ((outcome = 'ORDER_CREATED') = (order_id IS NOT NULL)));
INSERT INTO trap VALUES (NULL, 42);      -- ACCEPTED: (NULL = true) is NULL, and NULL passes
```

The rule wanted "an order ID only for `ORDER_CREATED`", but an empty outcome with an order ID slipped through. In `checkout_request`, `outcome` really is `NULL` for a moment inside T1, so we wrote the rule with `CASE`. A `NULL` outcome falls into `ELSE`, and the `ELSE` branch never returns `NULL`:

```sql
CONSTRAINT checkout_request_outcome_shape CHECK (
    CASE outcome
        WHEN 'ORDER_CREATED'      THEN order_id IS NOT NULL AND rejected_sku IS NULL
        WHEN 'INSUFFICIENT_STOCK' THEN order_id IS NULL AND rejected_sku IS NOT NULL
        ELSE                           order_id IS NULL AND rejected_sku IS NULL
    END)
```

The same insert now fails with `violates check constraint "checkout_request_outcome_shape"`.

**Rule of thumb.** The `=` form is safe only when neither side can be `NULL`. `status` is `NOT NULL`, and `x IS NOT NULL` is never `NULL`, so `orders_cancel_reason_iff_cancelled` is safe. When a column in the test can be `NULL`, use `CASE`, `IS DISTINCT FROM`, or `coalesce`.

**More traps.**

- **We fell into this trap once.** The first `orders_cancel_request_outcome` was `cancel_requested_at IS NULL OR status IN (…) OR cancel_reason = 'CUSTOMER_CANCELLED'`. For a `CONFIRMED` order with a cancel request, `cancel_reason` is `NULL`, so the check was `false OR false OR NULL` = `NULL`, and the row passed. That was the one row the rule exists to refuse. A review caught it. The fix is the `CASE` form. The test: any `OR` term on a nullable column must be `false` (not `NULL`) for every row you want refused.
- A `CHECK` sees one row. It cannot say "the total equals the sum of the lines" or "refunds do not pass the captured amount". Chapter 9 handles rules across rows.
- A `CHECK` should be **immutable**: it must give the same answer for the same row forever. Do not call `now()` in a `CHECK`. PostgreSQL checks only new and changed rows, so a rule that depends on time silently goes stale for old rows.
- Name every constraint. `orders_due_until_final` in a log line tells you the rule. `orders_check1` does not.

**Read more.** [Check constraints](https://www.postgresql.org/docs/current/ddl-constraints.html#DDL-CONSTRAINTS-CHECK-CONSTRAINTS) · [Comparison operators and `IS DISTINCT FROM`](https://www.postgresql.org/docs/current/functions-comparison.html) · [Conditional expressions (`CASE`)](https://www.postgresql.org/docs/current/functions-conditional.html)

---

## 4. Generated columns

**The problem.** "Live attempt" means `CREATED`, `UNKNOWN`, or `DECLINED` with an open PaymentIntent. Five places need that rule: the release rule, the cancel reply, a gauge, an alert, and a test helper. Five copies of one `WHERE` drift apart. One day a copy forgets the `DECLINED` case. That is exactly the bug that choice C1 fixed.

**What PostgreSQL does.** A generated column is computed from other columns **of the same row**. Nobody can write it. PostgreSQL 18 has two kinds:

| Kind | Computed | On disk | Indexable | Default in 18 |
| --- | --- | --- | --- | --- |
| `VIRTUAL` | On every read | No | **No** | Yes |
| `STORED` | On every write | Yes | Yes | No |

**How we use it.**

```sql
live boolean GENERATED ALWAYS AS (
    status IN ('CREATED', 'UNKNOWN')
    OR (status = 'DECLINED' AND intent_closed_at IS NULL)) STORED
```

We want an index on it (`… WHERE live`, chapter 13), so it must be `STORED`. In the test, F11 ran like this:

| Change | `status` | `intent_closed_at` | `live` |
| --- | --- | --- | --- |
| Confirm gets `402`, our cancel times out | `DECLINED` | `NULL` | `t` |
| `recover` cancels: `SET intent_closed_at = now()` | `DECLINED` | set | `f` — computed by PostgreSQL |
| `UPDATE … SET live = true` | — | — | Error: *column "live" can only be updated to DEFAULT* |

**Traps.**

- The expression may use only **immutable** functions and only columns of the same row. It cannot read another table or another generated column.
- In PostgreSQL 18, a plain `GENERATED ALWAYS AS (…)` without a keyword is now `VIRTUAL`. Write `STORED` when you need an index.
- JPA must treat it as read-only (`insertable = false, updatable = false`). After a write, the entity must re-read the row to see the new value.

**Read more.** [Generated columns](https://www.postgresql.org/docs/current/ddl-generated-columns.html) · Peter Eisentraut (EDB), [*The journey to virtual generated columns*](https://www.enterprisedb.com/blog/journey-virtual-generated-columns) · Aiven, [*Exploring why PostgreSQL made generated columns virtual*](https://aiven.io/blog/exploring-why-postgresql-made-generated-columns-virtual) · dbi services, [*PostgreSQL 18: Virtual generated columns*](https://www.dbi-services.com/blog/postgresql-18-virtual-generated-columns/)

---

## 5. Unique indexes, NULLs and the unique-index wait

**The problem.** The shopper double-clicks "Place order". Two requests with the same checkout key `K1` arrive 5 ms apart. Both must not create an order, and the second should get the first one's answer, not an error.

**What PostgreSQL does.** A `UNIQUE` constraint or `PRIMARY KEY` is backed by a unique B-tree index. When a transaction inserts a key, it adds an entry to that index at once, even before it commits. A second transaction that inserts **the same key** finds that uncommitted entry. It cannot know yet whether the entry will become real, so it **waits** for the first transaction to end:

- The first **commits**: the second sees a duplicate (an error, or 0 rows with `ON CONFLICT DO NOTHING`).
- The first **rolls back**: the entry vanishes, and the second insert succeeds.

**How we use it.** T1 claims the key **first**, as its first statement. The rest of T1 then runs while any duplicate waits. Our test held the first transaction open for 3 seconds:

```text
Session 1: BEGIN; INSERT K1 ...;  pg_sleep(3);  UPDATE outcome; COMMIT;
Session 2:        INSERT K1 ... ON CONFLICT DO NOTHING   → waited 2,491 ms → INSERT 0 0
           SELECT outcome ...                             → PRICE_CHANGED (session 1's answer)
```

No "in progress" row, no lease, no polling. The index entry *is* the lock, and PostgreSQL releases it when the transaction ends, crash included. The same wait protects M1: a second `payment_attempt` for one order waits on `payment_attempt_one_per_order` and then fails.

**`NULL` and uniqueness.** By default, a unique index treats every `NULL` as different from every other `NULL`. So many attempts can have `provider_payment_id IS NULL` (before T3), and the constraint still refuses two attempts with the same `pi_…`. PostgreSQL 15 and later can say `UNIQUE NULLS NOT DISTINCT` when you want the opposite.

**Traps.**

- The wait has no limit by default. Put a limit on it with `lock_timeout` (chapter 16).
- The wait holds a database connection. A storm of duplicates can use up the pool. In our case, duplicates come from one shopper's clicks, so the risk is small.
- Claim first. If the key is inserted **last**, both requests do all the work, and the loser gets an error at the end ([`schema.md`, section 7.1](schema.md#71-t1-checkout-claim-the-key-then-reserve-under-a-savepoint-q4)).

**Read more.** [Unique constraints](https://www.postgresql.org/docs/current/ddl-constraints.html#DDL-CONSTRAINTS-UNIQUE-CONSTRAINTS) · [Index uniqueness checks](https://www.postgresql.org/docs/current/index-unique-checks.html) (the internals of the wait) · Brandur Leach, [*Implementing Stripe-like Idempotency Keys in Postgres*](https://brandur.org/idempotency-keys) · Brandur Leach, [*Using Atomic Transactions to Power an Idempotent API*](https://brandur.org/http-transactions) · Stripe, [*Designing robust and predictable APIs with idempotency*](https://stripe.com/blog/idempotency)

---

## 6. INSERT … ON CONFLICT

**The problem.** A random order number collides with an existing one, about once in 10,700 orders at 100,000 orders a month. DEC-006 says: retry once with a new number. But T1 has already claimed the key and maybe reserved stock.

**What PostgreSQL does — the abort rule.** In PostgreSQL, **any error inside a transaction aborts the whole transaction**. Every later statement fails until you roll back:

```text
INSERT ... 'ORD-2612-7K3QX9'   → ERROR: duplicate key value violates unique constraint
INSERT ... 'ORD-2612-M4D8ZT'   → ERROR: current transaction is aborted, commands ignored
                                  until end of transaction block
```

So "catch the error and try again" does not work inside a transaction (unless you use a savepoint, chapter 7).

**What `ON CONFLICT` does.** `INSERT … ON CONFLICT (column) DO NOTHING` turns a unique conflict on the named column into "insert nothing". It returns 0 rows and raises no error, so the transaction stays healthy. `ON CONFLICT … DO UPDATE` turns it into an update ("upsert").

**How we use it.**

```sql
INSERT INTO ordering.orders (id, order_number, ...) VALUES (...)
ON CONFLICT (order_number) DO NOTHING
RETURNING id;          -- 0 rows → new number, one more try
```

We use the same pattern three times: the order number, the checkout claim (`ON CONFLICT (customer_id, checkout_key) DO NOTHING`, the primary key), and the webhook event (`ON CONFLICT (event_id) DO NOTHING`, W2).

**Traps.**

- **Name the conflict target.** A bare `ON CONFLICT DO NOTHING` swallows a conflict on *every* unique index, including a bug you would want to see. With `(order_number)`, a duplicate primary key is still an error. Our test showed this.
- `RETURNING` returns nothing for a skipped row. To read the existing row, run a second `SELECT`.
- `ON CONFLICT` also waits for an uncommitted conflicting row, exactly like chapter 5.
- PostgreSQL 18 adds `RETURNING OLD.*, NEW.*`, which shows the before and after values of an upsert in one statement.

**Read more.** [`INSERT … ON CONFLICT`](https://www.postgresql.org/docs/current/sql-insert.html#SQL-ON-CONFLICT) · [Transactions tutorial](https://www.postgresql.org/docs/current/tutorial-transactions.html) · PostgreSQL wiki, [*UPSERT*](https://wiki.postgresql.org/wiki/UPSERT) (the design history) · AWS Database Blog, [*Hidden dangers of duplicate key violations in PostgreSQL*](https://aws.amazon.com/blogs/database/hidden-dangers-of-duplicate-key-violations-in-postgresql-and-how-to-avoid-them/) (why a failed plain insert leaves dead rows, and `ON CONFLICT` does not)

---

## 7. Savepoints

**The problem.** The cart is `MUG-01 × 1` and `TEE-02 × 3`, but only 2 `TEE-02` are free. DEC-004 rule 2 wants two things at once: no order and no reserved line may remain, **and** the answer "insufficient stock" must be stored on the claimed key. A full `ROLLBACK` would also undo the claim and wake the waiting duplicate (chapter 5), which would then run its own checkout.

**What PostgreSQL does.** A savepoint is a named marker inside one transaction. `ROLLBACK TO SAVEPOINT x` undoes only the work done after the marker. The transaction stays open, and the work before the marker stays. It also clears an aborted state: after an error, `ROLLBACK TO SAVEPOINT` makes the transaction usable again. Inside PostgreSQL, a savepoint starts a **subtransaction**.

**How we use it.** The test, step by step:

| After | `checkout_request K1` | Order + lines | `MUG-01.reserved` |
| --- | --- | --- | --- |
| Claim `K1` | exists | — | 0 |
| `SAVEPOINT reserve_lines` | exists | — | 0 |
| Insert the order, reserve `MUG-01` | exists | exist | **1** |
| `TEE-02`: `UPDATE 0` (not enough) | exists | exist | 1 |
| `ROLLBACK TO SAVEPOINT reserve_lines` | **still exists** | **gone** | **0** |
| Outcome `INSUFFICIENT_STOCK`, `COMMIT` | committed with its answer | — | 0 |

The duplicate request waited on `K1` the whole time, and then replayed "insufficient stock (`TEE-02`)". One key, one answer.

**Traps.**

- **Subtransactions have a cost.** Each backend caches 64 open subtransaction IDs. Beyond that, PostgreSQL must look them up on disk, and replicas can slow down badly. GitLab removed subtransactions from their hot paths for this reason. We use **one** savepoint per checkout, far below the limit.
- **Hidden savepoints.** A PL/pgSQL block with an `EXCEPTION` clause starts a subtransaction each time it runs. Our triggers have no `EXCEPTION` blocks.
- **The ORM does not roll back with you.** `ROLLBACK TO SAVEPOINT` undoes rows in the database, but JPA's persistence context still holds the entity objects. T1 uses only `JdbcClient`, so it has no such objects ([`lld.md`, 5.3](lld.md#53-the-savepoint-in-t1)).

**Read more.** [`SAVEPOINT`](https://www.postgresql.org/docs/current/sql-savepoint.html) · [`ROLLBACK TO SAVEPOINT`](https://www.postgresql.org/docs/current/sql-rollback-to.html) · [Subtransactions](https://www.postgresql.org/docs/current/subxacts.html) · Nikolay Samokhvalov (postgres.ai), [*PostgreSQL subtransactions considered harmful*](https://postgres.ai/blog/20210831-postgresql-subtransactions-considered-harmful) · GitLab, [*Why we spent the last month eliminating PostgreSQL subtransactions*](https://about.gitlab.com/blog/2021/09/29/why-we-spent-the-last-month-eliminating-postgresql-subtransactions/)

---

## 8. Deferred constraint triggers

**The problem.** `checkout_request.outcome` must be empty *during* T1 (the answer is not known yet) but filled *at commit*. Suppose a code path claims a key and commits with no outcome. Then every replay finds a row with no answer, and the key is stuck for 24 hours.

**What PostgreSQL does.** Most constraints are checked at once, statement by statement. `CHECK` and `NOT NULL` can **never** be deferred. A **constraint trigger** can: declared `DEFERRABLE INITIALLY DEFERRED`, it is queued during the transaction and runs at `COMMIT`. If it raises an error, the commit fails and everything rolls back. `UNIQUE`, `PRIMARY KEY`, foreign key and `EXCLUDE` constraints can also be declared deferrable.

**How we use it.**

```sql
CREATE CONSTRAINT TRIGGER checkout_request_has_outcome
    AFTER INSERT ON ordering.checkout_request
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION ordering.checkout_request_has_outcome();
```

The function reads the row **again** at commit time. `NEW` holds the row as it was at the insert, when the outcome was still empty. The test: `BEGIN; INSERT K2 (no outcome); COMMIT;` → `ERROR: checkout request K2… committed without an outcome`, and no row was left.

**Traps.**

- Re-read the row in the function. Trusting `NEW` in a deferred trigger checks old data.
- `SET CONSTRAINTS ALL IMMEDIATE` makes a deferred check run now. This helps in a test that wants the error at a known line.
- A deferred error appears at `COMMIT`, which in Spring happens after your method returns. The stack trace points at the commit, not at the bad statement.

**Read more.** [`CREATE TRIGGER`](https://www.postgresql.org/docs/current/sql-createtrigger.html) (`CONSTRAINT`, `DEFERRABLE`) · [`SET CONSTRAINTS`](https://www.postgresql.org/docs/current/sql-set-constraints.html)

---

## 9. Trigger functions that act like constraints

**The problem.** M10: an attempt's refunds must not pass its captured amount. Two support agents refund ₹1,000 and ₹800 on a ₹1,499 payment at the same second. Each reads "₹0 refunded so far", and both succeed.

**What PostgreSQL does.** A row trigger runs a function for each inserted or changed row. An `AFTER` trigger sees the row as written, and its return value is ignored. If it raises an error, the statement fails. With `RAISE … USING ERRCODE = 'check_violation', CONSTRAINT = '…'`, the error looks exactly like a `CHECK` failure (SQLSTATE `23514`), with a constraint name.

**How we use it.** The trigger does three things in a fixed order:

1. **Lock the attempt** with `FOR NO KEY UPDATE`. Concurrent refund changes for one attempt now run one at a time.
2. **Add up** the refunds that are not `FAILED`.
3. **Raise** `check_violation` if the sum is more than the captured amount.

The test with two sessions:

```text
X: INSERT ₹1,000 → locks A1 → sum ₹1,000 ≤ ₹1,499 ✔  (holds 2 s, then COMMIT)
Y: INSERT ₹800   → waits for the lock on A1 ... 1,474 ms ...
   → sum ₹1,800 > ₹1,499 → ERROR: refunds 180000 exceed captured 149900
```

Why Y sees X's row: under `READ COMMITTED`, each statement in the function takes a **new snapshot**. Y's `SUM` runs after Y got the lock, and X has committed by then.

**Why not a counter column?** `payment_attempt.refunded_amount` with `CHECK (refunded_amount <= amount)` would put the rule in the table definition. But it stores the same fact twice, once in the counter and once in the refund rows. A direct `UPDATE` of the counter makes them disagree. The sum trigger has one source of truth.

**Traps.**

- **Lock before you read.** Without step 1, two triggers can read the same sum at the same time, and the rule breaks again.
- A trigger fires only for the events it names. Ours names `INSERT` and `UPDATE OF status, amount, payment_attempt_id`. A `DELETE` is not part of the design.
- Triggers are invisible in the Java code. Name them well, and list them in the design ([`schema.md`, section 5](schema.md#5-invariants-and-the-constraints-that-protect-them)).

**Read more.** [Trigger functions in PL/pgSQL](https://www.postgresql.org/docs/current/plpgsql-trigger.html) · [Errors and messages (`RAISE … USING`)](https://www.postgresql.org/docs/current/plpgsql-errors-and-messages.html) · [Error codes](https://www.postgresql.org/docs/current/errcodes-appendix.html)

---

## 10. READ COMMITTED and guarded updates

**The problem.** A Pay request times out and wants to set its attempt to `UNKNOWN`. At the same moment, `recover` finds the payment succeeded and sets `SUCCEEDED`. The later writer must not overwrite the truth.

**What PostgreSQL does.** `READ COMMITTED` is the default isolation level. Each statement sees the data committed before it started. For `UPDATE` there is one more rule: if the target row was changed by a transaction that is still open, the `UPDATE` **waits**. When that transaction commits, PostgreSQL **checks the `WHERE` again on the new version** of the row. If the row no longer matches, the update skips it.

**How we use it.** Every state change names the state it expects, a *guarded update*:

```sql
UPDATE payment.payment_attempt SET status = 'UNKNOWN', updated_at = :now
 WHERE id = :attemptId AND status = 'CREATED';
```

| Order of events | Result |
| --- | --- |
| `recover` commits `SUCCEEDED` first | The request's `UPDATE` re-checks: `status = 'CREATED'` is false → `UPDATE 0`. The request answers from the current order (C9) |
| The request commits `UNKNOWN` first | `recover`'s guarded change from `UNKNOWN` applies next |

The same rule makes the reserve statement safe with no retry loop (DEC-004 rule 10): `… WHERE sku = :s AND on_hand - reserved >= :q` is re-checked on the newest counter values.

**Traps.**

- A "read, then decide in Java, then write" pattern is **not** safe under `READ COMMITTED`. Another transaction can change the row between the read and the write. Put the condition in the `UPDATE`, or lock the row first.
- Always check the row count. `UPDATE 0` is an answer, not an error.

**Read more.** [Transaction isolation: Read Committed](https://www.postgresql.org/docs/current/transaction-iso.html#XACT-READ-COMMITTED) · [Concurrency control introduction (MVCC)](https://www.postgresql.org/docs/current/mvcc-intro.html)

---

## 11. Row lock modes

**The problem.** T2 locks the order before it decides about payment. Which lock should it take?

**What PostgreSQL does.** There are four row lock modes. An `UPDATE` takes `FOR NO KEY UPDATE` on its rows, unless it changes a key column. A `DELETE`, or an update of a key column, takes `FOR UPDATE`.

| Requested ↓ / held → | `FOR KEY SHARE` | `FOR SHARE` | `FOR NO KEY UPDATE` | `FOR UPDATE` |
| --- | --- | --- | --- | --- |
| `FOR KEY SHARE` | | | | ✘ |
| `FOR SHARE` | | | ✘ | ✘ |
| `FOR NO KEY UPDATE` | | ✘ | ✘ | ✘ |
| `FOR UPDATE` | ✘ | ✘ | ✘ | ✘ |

(✘ = waits)

**How we use it.** We lock with `FOR NO KEY UPDATE` everywhere: the order lock in T2, T3, T4 and `recover`; the attempt lock in the M10 trigger; the lease claim. It still blocks a second `FOR NO KEY UPDATE`, so two requests on one order run one at a time. But it does **not** block `FOR KEY SHARE`, the lock that a foreign key check takes. So a request that holds the order lock does not block an insert of an `order_line` that references the order. Refunds are different: the M10 trigger locks the attempt with `FOR NO KEY UPDATE` on purpose, so a refund insert waits for any holder of the attempt lock. That wait is what makes two concurrent refunds run one at a time.

**Traps.**

- `FOR UPDATE` is the habit from older PostgreSQL versions and other databases. It blocks every child insert that references the row, which hurts concurrency for no gain.
- A lock lives until the transaction ends. Never hold one across a provider call (S6).

**Read more.** [Row-level locks](https://www.postgresql.org/docs/current/explicit-locking.html#LOCKING-ROWS) · [The locking clause of `SELECT`](https://www.postgresql.org/docs/current/sql-select.html#SQL-FOR-UPDATE-SHARE) · Laurenz Albe (Cybertec), [*Row locks in PostgreSQL*](https://www.cybertec-postgresql.com/en/?p=44678) · Egor Rogov (Postgres Pro), [*Locks in PostgreSQL: row-level locks*](https://postgrespro.com/blog/pgsql/5968005) · Nordeus Engineering, [*Postgres locking revealed*](https://engineering.nordeus.com/postgres-locking-revealed/)

---

## 12. SKIP LOCKED leases

**The problem.** The recovery job runs every 30 seconds and claims due orders, one at a time. Two application instances run it at the same time (EC39), and the webhook's immediate path claims single orders too. No order may be handled by two workers, and no worker may wait for another.

**What PostgreSQL does.** `FOR … SKIP LOCKED` tries to lock each candidate row. If a row is already locked, it is **left out** of the result, instead of the query waiting (the default) or failing (`NOWAIT`). Each worker gets a different row.

**How we use it.**

```sql
UPDATE ordering.orders SET next_check_at = :now + interval '2 minutes'
 WHERE id = (SELECT id FROM ordering.orders
              WHERE next_check_at <= :now
              ORDER BY next_check_at
              LIMIT 1
              FOR NO KEY UPDATE SKIP LOCKED)
RETURNING id;
```

The row lock lasts only for this short transaction. The **lease** is the new `next_check_at`, two minutes in the future: after the commit, other workers do not see the order as due. If the worker dies, nothing needs to clean up. The lease simply runs out, and the order is due again (DEC-005 rule 3). The plan in chapter 18 was made with `IN` and `LIMIT 50`, before COM-106 changed the claim to one order. The index is the same: the subquery reads the first entries of the 16 kB partial index `orders_due`.

**Traps.**

- `SKIP LOCKED` gives an *inconsistent* view on purpose. It is right for a work queue and wrong for a report.
- **`LIMIT 1` inside `IN (…)` does not promise one row.** PostgreSQL may run an `IN` subquery again for each outer row. With `SKIP LOCKED`, each run finds a *different* row. In a test with a forced plan, one statement claimed 20 orders. `id = (SELECT … LIMIT 1 …)` runs the subquery once, so it always claims one ([`schema.md`, 7.5](schema.md#75-lease-claim)).
- The lease must be longer than one `recover` run. Otherwise a slow worker's order is claimed again while it still works. Guarded updates keep that safe, but it wastes provider calls. This is why the job claims one order at a time: the lease is 2 minutes, and one run takes 40 s at worst ([`lld.md`, 8.1](lld.md#81-provider-calls)). With 50 orders under one lease, the last orders lost their lease before their turn.
- A request that holds the order lock makes the job skip that order, which is correct.

**Read more.** [The locking clause of `SELECT` (`SKIP LOCKED`)](https://www.postgresql.org/docs/current/sql-select.html#SQL-FOR-UPDATE-SHARE) · Hubert Lubaczewski (depesz), [*Waiting for 9.5 – Implement SKIP LOCKED for row-level locks*](https://www.depesz.com/2014/10/10/waiting-for-9-5-implement-skip-locked-for-row-level-locks/) · Michael Paquier, [*Postgres 9.5 feature highlight: SKIP LOCKED*](https://paquier.xyz/postgresql-2/postgres-9-5-feature-highlight-skip-locked-row-level/) · Encore, [*Postgres job queue with SKIP LOCKED*](https://encore.dev/articles/postgres-job-queue-skip-locked) (leases, retries, cleanup)

---

## 13. Partial indexes and INCLUDE

**The problem.** After a year, `orders` holds millions of rows, but at any moment only a few hundred are due. A full index on `next_check_at` would hold millions of entries, mostly `NULL`.

**What PostgreSQL does.** A **partial index** has a `WHERE` clause. Only rows that match are in the index. The planner uses it when it can prove that the query's `WHERE` implies the index's `WHERE`. A **covering index** (`INCLUDE (…)`) carries extra columns in its leaf pages, so a query can be answered from the index alone: an *index-only scan*.

**How we use it.** On 200,000 orders, of which 200 were open:

| Index | Rows in it | Size |
| --- | --- | --- |
| `orders_pkey` (full) | 200,000 | 6,144 kB |
| `orders_due … WHERE next_check_at IS NOT NULL` | ~200 | **16 kB** |
| `payment_attempt_live_created_at … WHERE live` | 197 of 198,753 | **16 kB** |

`stock_reservation_active_sku (sku) INCLUDE (quantity) WHERE status = 'ACTIVE'` answers "sum of active reservations of one SKU" with an index-only scan.

**Traps.**

- **Bind parameters can hide the predicate.** The planner must see `status = 'ACTIVE'` as a literal to match `WHERE status = 'ACTIVE'`. If JPA sends `status = ?`, a generic prepared plan cannot use the partial index. Write such filters as literals in the query. (Our `next_check_at <= :now` is fine: any `<=` comparison already implies `IS NOT NULL`.)
- Many partial indexes that split a table into parts are a poor man's partitioning. The planner tests each one.
- An index-only scan still visits the table for pages that `VACUUM` has not yet marked all-visible (`Heap Fetches` in the plan).

**Read more.** [Partial indexes](https://www.postgresql.org/docs/current/indexes-partial.html) · [Index-only scans and covering indexes](https://www.postgresql.org/docs/current/indexes-index-only-scans.html) · Markus Winand, [*Use The Index, Luke: Partial indexes*](https://use-the-index-luke.com/sql/where-clause/partial-and-filtered-indexes) · Neon, [*PostgreSQL partial index*](https://neon.tech/postgresql/postgresql-indexes/postgresql-partial-index)

---

## 14. UUIDv7 and index order

**The problem.** "My orders, newest first" needs an order by time. Random UUIDs (version 4) also scatter every insert across the whole primary key index.

**What PostgreSQL does.** A UUIDv7 starts with a 48-bit Unix timestamp in milliseconds, followed by random bits. So UUIDv7 values sort in creation order:

- New rows go to the right edge of the B-tree, so inserts touch few pages, and the index stays dense.
- `ORDER BY id DESC` means "newest first", with no `created_at` column in the index.

PostgreSQL 18 has a built-in `uuidv7()` function and `uuid_extract_timestamp()`. We make the IDs in Java (B4). The database function is handy for seeds and tests: the test run loaded 200,000 orders with it.

**How we use it.** `orders_customer_history (customer_id, id DESC)` serves keyset pages: `WHERE customer_id = :c AND id < :cursor ORDER BY id DESC LIMIT 21`. The plan read 24 buffers for the first page.

**Traps.**

- The timestamp is in the ID, so the ID shows when the row was made. That is fine for internal IDs, and it is why the customer sees an order **number**, not the UUID.
- Two IDs made in the same millisecond are ordered by their random part, not by the exact time.

**Read more.** [UUID functions (`uuidv7`)](https://www.postgresql.org/docs/current/functions-uuid.html) · [UUID type](https://www.postgresql.org/docs/current/datatype-uuid.html) · [RFC 9562, section 5.7](https://www.rfc-editor.org/rfc/rfc9562#section-5.7) (the UUIDv7 layout)

---

## 15. CREATE INDEX CONCURRENTLY and two-step migrations

**The problem.** E1 replaces "one attempt per order" with "one open attempt per order". On a live system, the change must never leave a moment with no guard, and it must not block payments while the index builds.

**What PostgreSQL does.** A plain `CREATE INDEX` blocks writes to the table for the whole build. `CREATE INDEX CONCURRENTLY` builds the index with two table scans and waits for older transactions, but it lets writes continue. It cannot run inside a transaction block. Our test showed the error: *CREATE INDEX CONCURRENTLY cannot run inside a transaction block*.

**How we use it.** Two migrations, new guard first:

```sql
-- V0xx (Flyway: executeInTransaction=false)
CREATE UNIQUE INDEX CONCURRENTLY payment_attempt_one_open_per_order
    ON payment.payment_attempt (order_id) WHERE <E1 predicate>;
-- V0xx+1
ALTER TABLE payment.payment_attempt DROP CONSTRAINT payment_attempt_one_per_order;
```

**Traps.**

- A failed concurrent build leaves an `INVALID` index, which still costs writes but is never used. Drop it and build again.
- A unique concurrent build fails if duplicates already exist. That is a feature: it proves the new rule holds on today's data.

**Read more.** [`CREATE INDEX` (`CONCURRENTLY`)](https://www.postgresql.org/docs/current/sql-createindex.html#SQL-CREATEINDEX-CONCURRENTLY) · [Flyway: `executeInTransaction` script configuration](https://documentation.red-gate.com/fd/script-configuration-195718521.html)

---

## 16. `lock_timeout` and `statement_timeout`

**The problem.** The unique-index wait (chapter 5) has no limit. If the first checkout hangs, the duplicate waits forever and holds a connection.

**What PostgreSQL does.**

| Setting | Limits | Error |
| --- | --- | --- |
| `lock_timeout` | Each wait for a lock | `55P03 lock_not_available` |
| `statement_timeout` | Each whole statement | `57014 query_canceled` |

`SET LOCAL` changes a setting until the transaction ends. A unique-index wait is a lock wait, so `lock_timeout` covers it.

**How we use it.** Only around the checkout claim:

```sql
SET LOCAL lock_timeout = '2s';
INSERT INTO ordering.checkout_request ... ON CONFLICT (customer_id, checkout_key) DO NOTHING;
SET LOCAL lock_timeout = DEFAULT;   -- back to the value from the connection options
```

The test: `ERROR: canceling statement due to lock timeout` after 1 second, with the context *while inserting index tuple … in relation "checkout_request"*. T1 maps it to `409 idempotency-key-in-progress`. The reset matters: later in T1, a wait on a busy SKU row (EC10) is normal queueing, not "another request with your key".

**Traps.** After the timeout error, the transaction is aborted (chapter 6). Here nothing was done yet, so the request just rolls back and replies.

**Read more.** [Client connection defaults (`lock_timeout`, `statement_timeout`)](https://www.postgresql.org/docs/current/runtime-config-client.html#GUC-LOCK-TIMEOUT) · [`SET`](https://www.postgresql.org/docs/current/sql-set.html) (`LOCAL`)

---

## 17. Bounded batch deletes

**The problem.** Checkout records expire after 24 hours, and provider events after 30 days. One `DELETE … WHERE created_at < …` after a busy week could remove a million rows in one long transaction.

**What PostgreSQL does.** A long delete holds its row locks until it ends, writes a burst of write-ahead log, and leaves many dead rows for `VACUUM` at once. PostgreSQL's `DELETE` has no `LIMIT` clause.

**How we use it.** Pick the batch in a subquery, through the index, and repeat until 0 rows:

```sql
DELETE FROM ordering.checkout_request
 WHERE (customer_id, checkout_key) IN (
       SELECT customer_id, checkout_key FROM ordering.checkout_request
        WHERE created_at < :now - interval '24 hours'
        ORDER BY created_at LIMIT 500);
```

The plan reads the `checkout_request_created_at` index, then deletes each row through the primary key.

**Read more.** [`DELETE`](https://www.postgresql.org/docs/current/sql-delete.html) · [Routine vacuuming](https://www.postgresql.org/docs/current/routine-vacuuming.html)

---

## 18. Reading our EXPLAIN plans

`EXPLAIN (ANALYZE)` runs the query and shows the real plan. In PostgreSQL 18, `ANALYZE` also shows buffer counts by default, and index scans show `Index Searches`. The lease claim on 200,000 orders:

```text
Update on orders (actual rows=50)
  -> Nested Loop (actual rows=50)
       -> HashAggregate                                   ← de-duplicate the IN list
            -> Limit (actual rows=50)
                 -> LockRows (actual rows=50)               ← FOR NO KEY UPDATE SKIP LOCKED
                      -> Index Scan using orders_due       ← partial index, 16 kB
                           Index Cond: (next_check_at <= now())
       -> Index Scan using orders_pkey (loops=50)          ← find each row to update
```

How to read it:

- Read from the most indented line up. Each line is a node that feeds its parent.
- `actual rows` is what really happened; compare it with what you expect. `loops=50` means that the node ran 50 times.
- `Buffers: shared hit=… read=…` counts 8 kB pages from memory (`hit`) and from disk (`read`). Small numbers mean a cheap query.
- `Index Only Scan` with `Heap Fetches: 3` read 3 table pages that the visibility map did not cover.
- A `Seq Scan` on a large table, where you expected an index, is the first thing to question. On a table of 2 rows, a `Seq Scan` is correct. Our first run showed this before the data was loaded.

Run `ANALYZE` after a bulk load, or the planner guesses with old statistics.

**Read more.** [Using `EXPLAIN`](https://www.postgresql.org/docs/current/using-explain.html) · [`EXPLAIN`](https://www.postgresql.org/docs/current/sql-explain.html) · Hubert Lubaczewski, [explain.depesz.com](https://explain.depesz.com/) (paste a plan to see it as a table)

---

## 19. What we did not use, and why

| Technique | What it would do | Why not here |
| --- | --- | --- |
| `ENUM` types | A closed list of states as a type | You can add a value, but not remove one. A `varchar` with a named `CHECK` changes with one migration |
| Domains (`CREATE DOMAIN`) | A reusable type with its rule, as Catalog's `inr_amount` | A domain lives in one schema. Using `payment`'s domain in `ordering` would tie the two schemas together, against chapter 1 |
| `jsonb` for replies or event payloads | Store a whole body | The application would have to validate it. Typed columns let the database check the shape (Q4b, Q8) |
| A sequence for order numbers | No collisions | It shows sales volume and order rate (DEC-006) |
| Advisory locks for the checkout claim | A lock on a hash of the key | The unique-index wait gives the same effect, and the stored row is needed anyway |
| `SERIALIZABLE` isolation | PostgreSQL finds conflicts for you, and the loser retries | Every write path would need a retry loop. Guarded updates and the order lock under `READ COMMITTED` are simpler and are decided (DEC-004 rule 10) |
| Exclusion constraints | "No two rows overlap" | No rule in I1 is about overlaps |
| Cross-module foreign keys | The database refuses orphans across modules | Chapter 2 and [`schema.md`, section 3](schema.md#3-foreign-keys-only-inside-a-module-q2) |

**Read more.** [Enumerated types](https://www.postgresql.org/docs/current/datatype-enum.html) · [`CREATE DOMAIN`](https://www.postgresql.org/docs/current/sql-createdomain.html) · [Serializable isolation](https://www.postgresql.org/docs/current/transaction-iso.html#XACT-SERIALIZABLE) · [Advisory locks](https://www.postgresql.org/docs/current/explicit-locking.html#ADVISORY-LOCKS)

---

## 20. Further reading

These are longer pieces that go beyond one chapter.

| Read | Why |
| --- | --- |
| [PostgreSQL 18 manual, chapter 13: Concurrency Control](https://www.postgresql.org/docs/current/mvcc.html) | Isolation, locks and MVCC in one place. Chapters 5, 10, 11 and 12 here come from it |
| Brandur Leach, [*Implementing Stripe-like Idempotency Keys in Postgres*](https://brandur.org/idempotency-keys) | A full idempotency design on PostgreSQL, with recovery points. Compare it with our claim-first record |
| Brandur Leach, [*Using Atomic Transactions to Power an Idempotent API*](https://brandur.org/http-transactions) | Why one transaction per request makes retries safe |
| Laurenz Albe (Cybertec), [*SELECT FOR UPDATE considered harmful*](https://www.cybertec-postgresql.com/en/?p=128447) | Why `FOR NO KEY UPDATE` is the better default |
| Egor Rogov (Postgres Pro), [*Locks in PostgreSQL*](https://postgrespro.com/blog/pgsql/5968005) | The lock compatibility tables, explained step by step |
| Nikolay Samokhvalov (postgres.ai), [*PostgreSQL subtransactions considered harmful*](https://postgres.ai/blog/20210831-postgresql-subtransactions-considered-harmful) | The real cost behind savepoints |
| Encore, [*Postgres job queue with SKIP LOCKED*](https://encore.dev/articles/postgres-job-queue-skip-locked) | Leases, retries and cleanup for a queue table, close to our recovery job |
| Markus Winand, [*Use The Index, Luke*](https://use-the-index-luke.com/) | A free book on how B-tree indexes serve queries |
