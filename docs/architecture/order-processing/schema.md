# Order processing I1 — Schema design

> **Status:** Proposed, 2026-12-10 ([COM-104](https://shubhamjagtap.atlassian.net/browse/COM-104))
> **Map:** [Order processing I1 — wayfinder map](https://shubhamjagtap.atlassian.net/browse/COM-91)
> **Builds on:** [`hld.md`](hld.md) (invariants, transactions, section 14), [`domain-and-states.md`](domain-and-states.md) (states, allowed combinations), [`flows.md`](flows.md)
> **Companions:** [`postgres-concepts.md`](postgres-concepts.md) (why each PostgreSQL technique works, with links), [`database-query-register.md`](database-query-register.md) (every query, its index and its lock)
> **Amended:** 2026-12-11 (COM-105, choice A21 in [`api.md`](api.md#6-choices-made-in-com-105)): `order_line.product_name` stores the product name at checkout, as a snapshot like the unit price. The product owner accepted the change on 2026-12-11. Choice A22: `notification.order_number` stores the order number at confirm, for the same reason (PR #21 review, accepted by the product owner on 2026-12-11).
> **Amended:** 2026-12-12 (COM-106, [`lld.md`](lld.md)): `notification.type` allows `ORDER_STOCK_UNAVAILABLE` (L12); T1 looks up the key and prices before the transaction (section 7.1, L5); the claim takes one order (L7), and the lease guard also covers `null` (section 7.5); the COM-106 and E1 open points are closed (section 11). The product owner accepted the changes on 2026-12-12.
> **Amended:** 2026-12-13 (review of PR #22): the claim uses `=` instead of `IN` (section 7.5); which errors count as a refused create (section 4.4, Q15); E1 index migrations set their own lock limit (section 9).
> **Evidence:** The DDL in section 4 ran on PostgreSQL 18.4 (`postgres:18.4`, the image in `deployment/local/compose.yaml`). Section 12 lists what was tested.

This document fixes the tables, columns, constraints and indexes of the I1 order service. It does not reopen any decision. The choices made in the COM-104 grilling session on 2026-12-10 are listed in [section 10](#10-choices-made-in-com-104).

💡 boxes mark a PostgreSQL technique. Each one links to its chapter in [`postgres-concepts.md`](postgres-concepts.md).

## Contents

1. [Overview](#1-overview)
2. [One schema per module (Q1)](#2-one-schema-per-module-q1)
3. [Foreign keys only inside a module (Q2)](#3-foreign-keys-only-inside-a-module-q2)
4. [DDL](#4-ddl)
5. [Invariants and the constraints that protect them](#5-invariants-and-the-constraints-that-protect-them)
6. [Indexes and the queries they serve](#6-indexes-and-the-queries-they-serve)
7. [Key statements](#7-key-statements)
8. [Retention and cleanup](#8-retention-and-cleanup)
9. [Migrations](#9-migrations)
10. [Choices made in COM-104](#10-choices-made-in-com-104)
11. [Open points](#11-open-points)
12. [Verification on PostgreSQL 18.4](#12-verification-on-postgresql-184)

## 1. Overview

One database, `order_processing`, has one schema per module. Solid lines are foreign keys. Dotted lines hold an ID only, with no foreign key, because they cross a module boundary.

```mermaid
flowchart LR
    subgraph ordering["schema: ordering"]
        O[("orders")]
        OL[("order_line")]
        CR[("checkout_request")]
        OL -->|FK| O
        CR -->|FK| O
    end
    subgraph inventory["schema: inventory"]
        SI[("stock_item")]
        SR[("stock_reservation")]
        SR -->|FK| SI
    end
    subgraph payment["schema: payment"]
        PA[("payment_attempt")]
        RF[("refund")]
        PE[("provider_event")]
        RF -->|FK| PA
    end
    subgraph notification["schema: notification"]
        N[("notification")]
    end
    subgraph dev["schemas: devcatalog, devcustomer"]
        P[("product")]
        C[("customer")]
    end
    SR -.->|order_id| O
    PA -.->|order_id| O
    PE -.->|order_id, may be empty| O
    N -.->|order_id| O
    O -.->|customer_id| C
    OL -.->|sku| P
    SI -.->|sku| P
```

### Tables per module

```mermaid
erDiagram
    orders ||--|{ order_line : "has"
    orders |o--o| checkout_request : "created by"
    orders {
        uuid id PK
        varchar order_number UK "ORD-YYMM-XXXXXX"
        uuid customer_id "no FK"
        varchar status
        varchar cancel_reason "only when CANCELLED"
        bigint total_amount "paise"
        timestamptz expires_at
        timestamptz cancel_requested_at
        timestamptz next_check_at "NULL = settled"
    }
    order_line {
        uuid order_id PK, FK
        varchar sku PK "C7: one line per SKU"
        varchar product_name "snapshot at checkout (A21)"
        integer quantity
        bigint unit_price_amount
    }
    checkout_request {
        uuid customer_id PK
        varchar checkout_key PK
        bytea request_hash "SHA-256"
        varchar outcome "NULL only inside T1"
        uuid order_id FK
        varchar rejected_sku
    }
```

```mermaid
erDiagram
    stock_item ||--o{ stock_reservation : "reserved by"
    stock_item {
        varchar sku PK
        integer on_hand
        integer reserved
    }
    stock_reservation {
        uuid order_id PK "no FK"
        varchar sku PK, FK
        integer quantity
        varchar status "ACTIVE, ALLOCATED, RELEASED"
        timestamptz expires_at "a copy, for reading"
    }
```

```mermaid
erDiagram
    payment_attempt ||--o{ refund : "refunded by"
    payment_attempt {
        uuid id PK
        uuid order_id UK "no FK; one per order (I1)"
        varchar pay_key "C8a; never sent to Stripe"
        varchar status
        bigint amount
        uuid provider_create_key UK
        uuid provider_confirm_key UK
        varchar provider_payment_id UK "pi_..."
        timestamptz intent_closed_at "C1"
        boolean live "generated"
    }
    refund {
        uuid id PK
        uuid payment_attempt_id FK
        varchar status "PENDING, SUCCEEDED, FAILED"
        varchar reason
        bigint amount
        uuid provider_idempotency_key UK
        varchar provider_refund_id UK "re_..."
    }
    provider_event {
        varchar event_id PK "evt_..."
        varchar type
        varchar provider_object_id
        uuid order_id "no FK; empty = unknown"
    }
    notification {
        uuid id PK
        uuid customer_id "no FK"
        uuid order_id "no FK"
        varchar order_number "snapshot at confirm (A22)"
        varchar type
        timestamptz read_at
    }
```

| Schema | Table | Purpose |
| --- | --- | --- |
| `ordering` | `orders` | The order, its price snapshot total, its state, and when to look at it again |
| `ordering` | `order_line` | One SKU, product name, quantity and unit price per line; name and price are snapshots taken at checkout |
| `ordering` | `checkout_request` | The checkout idempotency record (O1, O2) |
| `inventory` | `stock_item` | On-hand and reserved counters per SKU |
| `inventory` | `stock_reservation` | One reservation per order line |
| `payment` | `payment_attempt` | One try to collect money, with its Pay key and provider keys |
| `payment` | `refund` | Money returned against one successful attempt |
| `payment` | `provider_event` | Webhook de-duplication and evidence |
| `notification` | `notification` | In-app notifications |
| `devcatalog` | `product` | Seeded SKUs and prices (removed with the catalog adapter) |
| `devcustomer` | `customer` | Seeded customers (removed with the identity-access adapter) |

Conventions for every table:

- IDs are `uuid`, version 7, made in the application (B4).
- Money is `bigint` minor units (paise) plus `currency char(3)`, with `CHECK (currency = 'INR')` in I1 (M14).
- Every timestamp is `timestamptz`.
- States are `varchar` with a named `CHECK`. A PostgreSQL `ENUM` is not used, because its values cannot be dropped later.
- No `@Version` column. Concurrency control is the guarded `UPDATE … WHERE status = …` and the order row lock.
- Every constraint has a name, so a log line or a test can name the rule that refused a row.

## 2. One schema per module (Q1)

### The decision

Each module owns one PostgreSQL schema: `ordering`, `inventory`, `payment`, `notification`, `devcatalog`, `devcustomer`. A table name always includes its schema, for example `inventory.stock_reservation`. All schemas live in the one `order_processing` database.

💡 **Schema.** A schema is a namespace inside one database. Tables in two schemas of one database can still join and share one transaction. [Concept →](postgres-concepts.md#1-schemas-as-module-walls)

### Why it matters: the HLD's modules become visible in the database

The HLD splits the monolith into modules that own their data (HLD section 5). It also plans the split into services in I2, where each service gets its own database. Without schemas, that ownership exists only in Java packages. A reader of the database sees eleven tables in one list and cannot tell which module may write which table.

### Worked example: the I2 cut of `payment`

I2 moves the `payment` module into its own service with its own database. With schemas, the cut is mechanical:

```text
Step 1  Create the new database "payment" for the payment service.
Step 2  pg_dump --schema=payment order_processing | psql payment
        → payment_attempt, refund, provider_event, their indexes,
          their constraints and the M10 trigger function all move together.
Step 3  The payment service's Flyway history starts from a baseline of that version.
Step 4  After the cut-over, a migration in the order service drops the schema:
        DROP SCHEMA payment CASCADE;
```

Step 2 works only because **nothing in `payment` points into another schema**. The M10 trigger reads only `payment` tables, and no foreign key leaves `payment` (section 3). So the dump restores into an empty database with no errors. This is the link between Q1 and Q2: the schema is the unit of the cut, and the "no foreign key across modules" rule keeps each unit self-contained.

Without schemas (all tables in `public`), step 2 becomes a hand-made list:

```text
pg_dump --table=payment_attempt --table=refund --table=provider_event …
```

Every new `payment` table must be added to that list. A forgotten table is lost data at the cut.

### Options considered

| Option | What it looks like | Gain | Cost | Verdict |
| --- | --- | --- | --- | --- |
| (a) One schema per module | `payment.payment_attempt` | Ownership is in the name. The I2 cut is one `pg_dump --schema`. Later, a database role per module can get `USAGE` on its own schema only (I4) | JPA needs `@Table(schema = "payment")`. Flyway needs the schema list. In `psql`, names must include the schema | **Chosen** |
| (b) `public`, no prefixes (as in Catalog) | `payment_attempt` | Shortest names | Ownership is invisible. The I2 cut is a hand-made table list | Rejected |
| (c) `public` with prefixes | `pay_payment_attempt` | Ownership is in the name | A naming habit, not a database object: a dump, a grant or a drop cannot select "all `pay_` tables". Long names | Rejected |
| (d) One database per module now | Five databases | Real isolation now | The I1 design needs **one transaction across modules**: T1 (order + reservations), T4 (order + stock + attempt + notification), the webhook doorbell (event + `next_check_at`). PostgreSQL cannot run one transaction across two databases without two-phase commit. I1 would become I2 | Rejected |

### What a schema does not do

A schema is not a security wall in I1. The application uses one database role that can read every schema. So a Java repository in `ordering` could still query `payment.payment_attempt` directly. The guards in I1 are:

1. The Java architecture tests (B1): a module uses another module only through its public API.
2. A **schema boundary test** (to add in slice S1): a SQL query in a test that fails if a foreign key crosses two schemas:

```sql
SELECT c.conname, c.conrelid::regclass AS from_table, c.confrelid::regclass AS to_table
  FROM pg_constraint c
  JOIN pg_class f ON f.oid = c.conrelid
  JOIN pg_class t ON t.oid = c.confrelid
 WHERE c.contype = 'f' AND f.relnamespace <> t.relnamespace;   -- expect 0 rows
```

I4 can add a database role per module, with `GRANT USAGE ON SCHEMA payment TO payment_module`, to make the wall real.

### Costs accepted

- Each SQL statement and each JPA entity names its schema: `ordering.orders`, `@Table(schema = "notification", name = "notification")`.
- Flyway is told the schemas. The first migration creates them explicitly (section 9).
- In `psql` and in the query register, every name includes its schema.

## 3. Foreign keys only inside a module (Q2)

### The decision

- **Inside a module**, every link is a foreign key: `order_line → orders`, `checkout_request → orders`, `stock_reservation → stock_item`, `refund → payment_attempt`.
- **Across modules**, a column holds the other module's ID only. A comment on the column says "no FK across modules".

This is unusual in a monolith, where most designs put a foreign key on every link. This section explains why it is right here, and what holds correctness instead.

💡 **What a foreign key costs.** Each insert of a child row takes a `FOR KEY SHARE` lock on the parent row. [Concept →](postgres-concepts.md#2-foreign-keys-and-the-locks-they-take)

### Why: the modules are future services

In a monolith that stays a monolith, a foreign key on every link is the right default. This design is different: the modules are the I2 services. Each cross-module link becomes a call between two services, with two databases. A foreign key cannot cross two databases. So each cross-module foreign key added in I1 is a foreign key that I2 must remove from a live system.

### Worked example: a foreign key from `stock_reservation.order_id` to `ordering.orders`

Suppose we add it. Here is what it does in each flow, and at the cut.

| Moment | What the foreign key does | Effect |
| --- | --- | --- |
| T1 checkout inserts the order, then the reservations | Each reservation insert checks that order `O1` exists and takes `FOR KEY SHARE` on the `O1` row | Correct, but T1 already inserted `O1` a few statements earlier in the same transaction. The check proves what the code just did |
| Release or allocate (`UPDATE … SET status = 'RELEASED'`) | Nothing: the key column does not change | No gain |
| An order is deleted | Never happens: orders are kept | No gain |
| `inventory` code reads the table | The `inventory` table now depends on the `ordering` table. `DROP SCHEMA ordering` is refused while `inventory` points at it | The database now says "inventory knows orders", which HLD section 4 forbids: `inventory` must not decide when to release |
| I2 cut of `inventory` (section 2, step 2) | `pg_dump --schema=inventory` contains a foreign key to `ordering.orders`, which does not exist in the new database. The restore fails | A migration must first drop the foreign key on the live system. Then the cut can run |

So the foreign key adds a lock and a cut-time migration, and it protects only against a mistake that the T1 flow cannot make.

### What holds correctness instead

Every cross-module link is created at a moment when the code has **proof** that the target exists, inside the same transaction. Orders, customers and SKUs are never deleted. So the reference stays valid for as long as the row lives.

| Cross-module link | Created in | Proof that the target exists at that moment | Later check |
| --- | --- | --- | --- |
| `stock_reservation.order_id` | T1 | T1 inserted the order earlier in the same transaction. If any reserve fails, the savepoint rollback removes both (section 7) | Allowed-combinations helper (every fault test) |
| `payment_attempt.order_id` | T2 | T2 first locks the order with `SELECT … FOR NO KEY UPDATE`. A lock on a row that does not exist returns 0 rows, and the request replies `404`. You cannot lock a missing row | Same helper |
| `notification.order_id`, `notification.order_number` | T4 confirm | The confirm transaction holds the order lock and copies both values from the locked row (A22) | Global invariant 6 |
| `provider_event.order_id` | Webhook doorbell | The value is the result of a lookup. **An empty value is correct**: an event for an unknown order is stored with `order_id` empty (C11). A foreign key would not refuse that, and it would add nothing for a known order | — |
| `orders.customer_id` | T1 | `CustomerDirectory` validates the customer before T1 (EC5) | — |
| `order_line.sku`, `stock_item.sku` | T1, seeds | `ProductPricing` prices every SKU before T1. A reserve of an unknown SKU changes 0 rows | — |

Two of these targets will **never** be in our database. `devcustomer` becomes the identity-access service, and `devcatalog` becomes the catalog service. A foreign key to them would be removed when the dev module is replaced.

### What we give up, and how it is covered

Without the foreign key, the database accepts `INSERT INTO inventory.stock_reservation` with an order ID that does not exist. Our use cases never do that, as the table above shows. A manual SQL edit or a new, wrong code path could. The cover:

1. The allowed-combinations helper runs after every fault scenario (`domain-and-states.md`, section 8).
2. An **orphan check** query, run in the integration tests and in `./dev verify`:

```sql
SELECT 'stock_reservation' AS source, r.order_id FROM inventory.stock_reservation r
 WHERE NOT EXISTS (SELECT 1 FROM ordering.orders o WHERE o.id = r.order_id)
UNION ALL
SELECT 'payment_attempt', a.order_id FROM payment.payment_attempt a
 WHERE NOT EXISTS (SELECT 1 FROM ordering.orders o WHERE o.id = a.order_id)
UNION ALL
SELECT 'notification', n.order_id FROM notification.notification n
 WHERE NOT EXISTS (SELECT 1 FROM ordering.orders o WHERE o.id = n.order_id);
-- expect 0 rows
```

This query reads across schemas, so only tests and verification run it, never the application.

### Options considered

| Option | Gain | Cost | Verdict |
| --- | --- | --- | --- |
| (a) Foreign keys inside a module only | The I2 cut is a plain dump of each schema. The schema dependency matches the module dependency. No extra locks across modules | The database does not refuse an orphan across modules. Tests and the orphan check cover it | **Chosen** |
| (b) Foreign keys everywhere in I1, dropped at I2 | The database refuses every orphan in I1 | A `FOR KEY SHARE` lock on the order for every child insert. `inventory` and `payment` depend on `ordering` in the database. I2 needs a migration on a live system before each cut | Rejected |
| (c) No foreign keys at all, even inside a module | Every table can move alone | Loses real protection where it is free: a refund without its attempt, a line without its order | Rejected |

### Reviewer questions

- *Is this the "database per service" pattern already?* Half of it. The data is split as if each module had its own database, but it still shares one transaction. That half is what I1 needs (one commit for T1 and T4). The other half comes with I2.
- *Why keep `checkout_request.order_id → orders` as a foreign key?* Both tables belong to `ordering`, so they move together.

## 4. DDL

The DDL below ran on PostgreSQL 18.4 on an empty database. It is a reference, not a migration file. Section 9 splits it into Flyway migrations.

### 4.1 Schemas

```sql
CREATE SCHEMA ordering;
CREATE SCHEMA inventory;
CREATE SCHEMA payment;
CREATE SCHEMA notification;
CREATE SCHEMA devcatalog;
CREATE SCHEMA devcustomer;
```

### 4.2 `ordering`

```sql
CREATE TABLE ordering.orders (
    id                  uuid PRIMARY KEY,                 -- UUIDv7 from the application (B4)
    order_number        varchar(15) NOT NULL
        CONSTRAINT orders_order_number_key UNIQUE
        CONSTRAINT orders_order_number_format
            CHECK (order_number ~ '^ORD-[0-9]{4}-[0-9A-HJKMNP-TV-Z]{6}$'),
    customer_id         uuid NOT NULL,                    -- devcustomer.customer.id; no FK across modules
    status              varchar(16) NOT NULL
        CONSTRAINT orders_status CHECK (status IN
            ('AWAITING_PAYMENT', 'PAYMENT_UNKNOWN', 'CONFIRMED', 'CANCELLED')),
    cancel_reason       varchar(24)
        CONSTRAINT orders_cancel_reason_value CHECK (cancel_reason IN
            ('PAYMENT_DECLINED', 'PAYMENT_NOT_COMPLETED', 'RESERVATION_EXPIRED',
             'CUSTOMER_CANCELLED', 'STOCK_UNAVAILABLE')),
    total_amount        bigint NOT NULL CONSTRAINT orders_total_positive CHECK (total_amount > 0),
    currency            char(3) NOT NULL CONSTRAINT orders_currency_inr CHECK (currency = 'INR'),
    expires_at          timestamptz NOT NULL,
    cancel_requested_at timestamptz,
    next_check_at       timestamptz,
    created_at          timestamptz NOT NULL,
    updated_at          timestamptz NOT NULL,
    -- A reason if and only if CANCELLED.
    CONSTRAINT orders_cancel_reason_iff_cancelled
        CHECK ((status = 'CANCELLED') = (cancel_reason IS NOT NULL)),
    -- O3: an order that is not final always has a time to look at it again.
    CONSTRAINT orders_due_until_final
        CHECK (status IN ('CONFIRMED', 'CANCELLED') OR next_check_at IS NOT NULL),
    -- C2, DEC-005 rule 12: a cancel request ends every outcome as CUSTOMER_CANCELLED.
    -- CASE form: an OR form with "cancel_reason = 'CUSTOMER_CANCELLED'" is NULL for a
    -- CONFIRMED order (no reason), and a CHECK passes on NULL (PR #20 review).
    CONSTRAINT orders_cancel_request_outcome
        CHECK (CASE
                   WHEN cancel_requested_at IS NULL THEN true
                   WHEN status IN ('AWAITING_PAYMENT', 'PAYMENT_UNKNOWN') THEN true
                   ELSE status = 'CANCELLED' AND cancel_reason = 'CUSTOMER_CANCELLED'
               END),
    CONSTRAINT orders_expiry_after_creation CHECK (expires_at > created_at)
);
```

💡 **Row-shape checks.** `orders_cancel_reason_iff_cancelled` compares two booleans with `=`: "both true or both false", which reads as "if and only if". It is safe here because neither side can be `NULL`. [Concept and the `NULL` trap →](postgres-concepts.md#3-check-constraints-row-shape-and-the-null-trap)

```sql
CREATE TABLE ordering.order_line (
    order_id          uuid NOT NULL REFERENCES ordering.orders (id),
    sku               varchar(64) NOT NULL,                -- devcatalog.product.sku; no FK across modules
    product_name      varchar(200) NOT NULL                -- A21: the name at checkout, a snapshot
        CONSTRAINT order_line_product_name_not_blank CHECK (btrim(product_name) <> ''),
    quantity          integer NOT NULL CONSTRAINT order_line_quantity_positive CHECK (quantity > 0),
    unit_price_amount bigint NOT NULL CONSTRAINT order_line_price_positive CHECK (unit_price_amount > 0),
    CONSTRAINT order_line_pkey PRIMARY KEY (order_id, sku)  -- C7: one line per SKU
);
```

**`product_name` is a snapshot (A21).** T1 takes the name from the same `ProductPricing` reply that gives the price, so the checkout makes no extra call. An order is a record of what the customer bought: a later rename does not change it, and a product removed from sale still shows its name on old orders. Reads use the stored name and never call the catalog. The name never comes from the client, for the same reason as the price (DEC-002 rule 6). Names cannot be filled in after the fact, so the column exists from the first migration. Its length matches `devcatalog.product.name`.

The composite primary key does two jobs. It enforces C7 (one line per SKU), and it stores an order's lines next to each other in the index, so "lines of order O1" is one index range.

```sql
CREATE TABLE ordering.checkout_request (
    customer_id  uuid NOT NULL,
    checkout_key varchar(64) NOT NULL
        CONSTRAINT checkout_request_key_length CHECK (length(checkout_key) BETWEEN 16 AND 64),
    request_hash bytea NOT NULL
        CONSTRAINT checkout_request_hash_sha256 CHECK (octet_length(request_hash) = 32),
    outcome      varchar(20)          -- NULL only inside T1, before the answer is known
        CONSTRAINT checkout_request_outcome_value CHECK (outcome IN
            ('ORDER_CREATED', 'INSUFFICIENT_STOCK', 'PRICE_CHANGED')),
    order_id     uuid REFERENCES ordering.orders (id),
    rejected_sku varchar(64),
    created_at   timestamptz NOT NULL,
    CONSTRAINT checkout_request_pkey PRIMARY KEY (customer_id, checkout_key),   -- O1
    -- Which outcome carries which detail. A NULL outcome falls to ELSE: no detail yet.
    CONSTRAINT checkout_request_outcome_shape CHECK (
        CASE outcome
            WHEN 'ORDER_CREATED'      THEN order_id IS NOT NULL AND rejected_sku IS NULL
            WHEN 'INSUFFICIENT_STOCK' THEN order_id IS NULL AND rejected_sku IS NOT NULL
            ELSE                           order_id IS NULL AND rejected_sku IS NULL
        END)
);

-- A claimed key must carry its answer when T1 commits.
CREATE FUNCTION ordering.checkout_request_has_outcome() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    -- Read the row as it is at commit, not as it was when the trigger was queued.
    PERFORM 1 FROM ordering.checkout_request
      WHERE customer_id = NEW.customer_id AND checkout_key = NEW.checkout_key
        AND outcome IS NULL;
    IF FOUND THEN
        RAISE EXCEPTION 'checkout request % committed without an outcome', NEW.checkout_key
            USING ERRCODE = 'check_violation', CONSTRAINT = 'checkout_request_has_outcome';
    END IF;
    RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER checkout_request_has_outcome
    AFTER INSERT ON ordering.checkout_request
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION ordering.checkout_request_has_outcome();
```

- `outcome` is empty only while T1 runs. A `CHECK` cannot say "not empty at commit", because a `CHECK` runs at once on each statement. A **deferred constraint trigger** runs at `COMMIT` instead. A code path that claims a key and commits without an answer is refused. Without this, the key would be stuck: every replay would find a row with no answer. 💡 [Concept →](postgres-concepts.md#8-deferred-constraint-triggers)
- The `CASE` in `checkout_request_outcome_shape` handles a `NULL` outcome on purpose. The simpler `(outcome = 'ORDER_CREATED') = (order_id IS NOT NULL)` would **accept** an empty outcome with an order ID, because `NULL = false` is `NULL`, and a `CHECK` passes on `NULL`. The test run proved this trap (section 12).
- The key is scoped per customer, so one customer's key never matches another customer's order.
- `request_hash` is the SHA-256 of the canonical body: the customer ID, the lines sorted by SKU, and the expected total. C7 forbids a duplicate SKU, so sorting gives one form.

```sql
-- Lease claim: due orders only. Settled orders (NULL) are not in the index.
CREATE INDEX orders_due ON ordering.orders (next_check_at) WHERE next_check_at IS NOT NULL;
-- Order history: one customer's orders, newest first (UUIDv7 is time-ordered).
CREATE INDEX orders_customer_history ON ordering.orders (customer_id, id DESC);
-- Gauge: oldest order that is not final.
CREATE INDEX orders_open_created_at ON ordering.orders (created_at)
    WHERE status IN ('AWAITING_PAYMENT', 'PAYMENT_UNKNOWN');
-- Cleanup after 24 hours (Q4a).
CREATE INDEX checkout_request_created_at ON ordering.checkout_request (created_at);
```

### 4.3 `inventory`

```sql
CREATE TABLE inventory.stock_item (
    sku      varchar(64) PRIMARY KEY,
    on_hand  integer NOT NULL,
    reserved integer NOT NULL DEFAULT 0,
    CONSTRAINT stock_item_reserved_not_negative CHECK (reserved >= 0),   -- S1
    CONSTRAINT stock_item_no_oversell CHECK (on_hand >= reserved)        -- S1
);

CREATE TABLE inventory.stock_reservation (
    order_id   uuid NOT NULL,                   -- ordering.orders.id; no FK across modules
    sku        varchar(64) NOT NULL REFERENCES inventory.stock_item (sku),
    quantity   integer NOT NULL CONSTRAINT stock_reservation_quantity_positive CHECK (quantity > 0),
    status     varchar(10) NOT NULL
        CONSTRAINT stock_reservation_status CHECK (status IN ('ACTIVE', 'ALLOCATED', 'RELEASED')),
    expires_at timestamptz NOT NULL,            -- a copy for reading; the order decides release
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    CONSTRAINT stock_reservation_pkey PRIMARY KEY (order_id, sku)
);

-- Active reservations of one SKU (dev stock view, the reserved-counter audit).
CREATE INDEX stock_reservation_active_sku ON inventory.stock_reservation (sku)
    INCLUDE (quantity) WHERE status = 'ACTIVE';
```

- `stock_item.reserved` is a counter that the reserve `UPDATE` guards (DEC-004 rule 8). It must equal the sum of the `ACTIVE` reservations of that SKU. That rule crosses rows, so the allowed-combinations helper checks it with the `stock_reservation_active_sku` index. A trigger does not maintain it, because DEC-004 rule 8 decided that reserve is one conditional `UPDATE` that returns "0 rows" for "not enough stock".
- 💡 `INCLUDE (quantity)` lets the audit sum read only the index (an index-only scan). [Concept →](postgres-concepts.md#13-partial-indexes-and-include)

### 4.4 `payment`

```sql
CREATE TABLE payment.payment_attempt (
    id                   uuid PRIMARY KEY,
    order_id             uuid NOT NULL,     -- ordering.orders.id; no FK across modules
    pay_key              varchar(64) NOT NULL   -- the shopper's Pay key (C8a); never sent to Stripe
        CONSTRAINT payment_attempt_pay_key_length CHECK (length(pay_key) BETWEEN 16 AND 64),
    status               varchar(12) NOT NULL
        CONSTRAINT payment_attempt_status CHECK (status IN
            ('CREATED', 'UNKNOWN', 'DECLINED', 'NOT_CHARGED', 'SUCCEEDED')),
    amount               bigint NOT NULL CONSTRAINT payment_attempt_amount_positive CHECK (amount > 0),
    currency             char(3) NOT NULL CONSTRAINT payment_attempt_currency_inr CHECK (currency = 'INR'),
    provider_create_key  uuid NOT NULL CONSTRAINT payment_attempt_create_key_unique UNIQUE,
    provider_confirm_key uuid NOT NULL CONSTRAINT payment_attempt_confirm_key_unique UNIQUE,
    provider_payment_id  varchar(255)
        CONSTRAINT payment_attempt_provider_payment_id_key UNIQUE
        CONSTRAINT payment_attempt_provider_payment_id_format CHECK (provider_payment_id ~ '^pi_'),
    decline_code         varchar(64),
    create_refused_code  varchar(64),       -- Q15: Stripe refused the create (4xx); no PaymentIntent exists
    intent_closed_at     timestamptz,       -- C1: the provider accepted our cancel
    live                 boolean GENERATED ALWAYS AS (
                             status IN ('CREATED', 'UNKNOWN')
                             OR (status = 'DECLINED' AND intent_closed_at IS NULL)) STORED,
    created_at           timestamptz NOT NULL,
    updated_at           timestamptz NOT NULL,
    CONSTRAINT payment_attempt_one_per_order UNIQUE (order_id),   -- M1, C8, F33; also the Pay lookup
    CONSTRAINT payment_attempt_intent_closed CHECK (
        CASE status
            WHEN 'NOT_CHARGED' THEN intent_closed_at IS NOT NULL
            WHEN 'DECLINED'    THEN true
            ELSE                    intent_closed_at IS NULL
        END),
    -- A settled attempt names its PaymentIntent. The one exception (Q15): Stripe refused the
    -- create, so no PaymentIntent exists, and the refusal code takes the ID's place.
    -- Exactly one of the two for NOT_CHARGED; a lost ID with no code is refused.
    CONSTRAINT payment_attempt_settled_has_intent CHECK (
        CASE
            WHEN status IN ('CREATED', 'UNKNOWN') THEN create_refused_code IS NULL
            WHEN status = 'NOT_CHARGED' THEN (provider_payment_id IS NULL) = (create_refused_code IS NOT NULL)
            ELSE provider_payment_id IS NOT NULL AND create_refused_code IS NULL   -- DECLINED, SUCCEEDED
        END),
    CONSTRAINT payment_attempt_decline_code_only_declined
        CHECK (decline_code IS NULL OR status = 'DECLINED')
);
```

- **The Pay key (Q3, Q10).** A Pay request is identified by the **order ID** (from the URL) and the **Pay key** (from the header). The token is not part of the identity: it is a single-use credential for one confirm, and the amount comes from the order (M6). The Pay key lives on the attempt, because the attempt row is already the lock for Pay (C8a). How T2 reads the three cases, under the order lock:

  | Request on order `O1` | Attempt found by `order_id` | Reply | Provider call |
  | --- | --- | --- | --- |
  | Key `KP`, no attempt yet | none | Run T2 with this request's token | Yes, once |
  | Key `KP` again (retry, reload with a new `ctoken_`, second tab) | `pay_key = KP` | C8a reply from the current state. **The token in this request is ignored** | No |
  | Key `KQ` | `pay_key = KP` | `409 payment-already-attempted` (or `order-not-payable`, C8) | No |

  Why the token is ignored, not compared: with real Stripe, a reload makes the shopper type the card again, and Stripe.js makes a new `ctoken_`. A comparison would answer that retry with `422` while the first payment may already have succeeded. "Same key, new token" must mean "the same payment", never "try again with this card", or a second charge could start while the first can still succeed. Checkout keeps its `request_hash`, because a checkout body says **what** is bought. Nothing derived from the token is stored (M15).
- **Provider keys are not the Pay key.** `provider_create_key` and `provider_confirm_key` are our own UUIDs, made once per attempt in T2 and sent as Stripe's `Idempotency-Key` header. `recover` replays a lost create with `provider_create_key` (M4). `provider_confirm_key` is reused only by the second try inside one Pay request; nothing sends a confirm later (M3). The shopper's Pay key never reaches Stripe.
- **One attempt per order (M1, F33).** `payment_attempt_one_per_order` is the database backstop for C8. Suppose two Pay requests with different keys reach T2 at the same moment, and a code path skipped the order lock. The second insert still waits on the unique index, then fails. The test run showed it (section 12).
- **`intent_closed_at` (C1)** records "the provider accepted our cancel". `payment_attempt_intent_closed` allows it per status: required for `NOT_CHARGED`, either for `DECLINED`, and empty for the rest. A `PaymentIntent` that succeeded cannot be cancelled, and `CREATED` or `UNKNOWN` would no longer be that status once closed.
- **A refused create (Q15).** Stripe can refuse a create call (for example, a bad parameter from a bug in our code, or a refund of a charge that someone already refunded in the Dashboard). Then no PaymentIntent or refund object exists, so there is no `pi_` or `re_` ID to store. Without an exception, the attempt could never become `NOT_CHARGED` (it would stay live and hold the stock), and the refund could never become `FAILED`. `create_refused_code` stores Stripe's error code, and the `CASE` checks require **exactly one** of the ID and the code. So a bug that loses the ID is still refused: a missing ID is allowed only when a recorded refusal explains it. A refused create means `400` or `402`, but not `idempotency_error`. Every other answer stays "unknown", and `401` or `403` means that our API key is wrong (`domain-and-states.md`, section 5).
  - *Why a new column and not a reused one:* `decline_code` and `failure_reason` already mean something else (a decline of a real PaymentIntent; the failure of a real refund). Reusing them would make "exactly one of ID and code" impossible to state. A `NULL` column costs nothing on disk: PostgreSQL marks it with one bit in the row's null bitmap. Measured on PostgreSQL 18.4 with 200,000 attempts and 20,000 refunds: table size and average row size unchanged (section 12).
- **`live` (Q7)** is a stored generated column. It is the one database definition of "live attempt" (`domain-and-states.md`, section 2). The release rule, the cancel reply, the gauge, the alert and the test helper all read it. PostgreSQL computes it on every write; the application cannot set it. It is `STORED`, because PostgreSQL 18's default `VIRTUAL` column cannot be indexed. 💡 [Concept →](postgres-concepts.md#4-generated-columns)
- **Provider keys are stored, not derived** from the attempt ID. A change to a derivation rule between two deploys would make a replay use a different key while an attempt is `UNKNOWN`.
- 💡 **`UNIQUE` and `NULL`.** `provider_payment_id` is empty until T3. A `UNIQUE` constraint treats each `NULL` as distinct, so many attempts without an ID are allowed. [Concept →](postgres-concepts.md#5-unique-indexes-nulls-and-the-unique-index-wait)

```sql
CREATE TABLE payment.refund (
    id                       uuid PRIMARY KEY,
    payment_attempt_id       uuid NOT NULL REFERENCES payment.payment_attempt (id),
    status                   varchar(10) NOT NULL
        CONSTRAINT refund_status CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    reason                   varchar(24) NOT NULL
        CONSTRAINT refund_reason CHECK (reason IN
            ('CUSTOMER_CANCELLED', 'LATE_SUCCESS', 'STOCK_UNAVAILABLE')),
    amount                   bigint NOT NULL CONSTRAINT refund_amount_positive CHECK (amount > 0),
    currency                 char(3) NOT NULL CONSTRAINT refund_currency_inr CHECK (currency = 'INR'),
    provider_idempotency_key uuid NOT NULL CONSTRAINT refund_provider_key_unique UNIQUE,
    provider_refund_id       varchar(255)
        CONSTRAINT refund_provider_refund_id_key UNIQUE
        CONSTRAINT refund_provider_refund_id_format CHECK (provider_refund_id ~ '^re_'),
    failure_reason           varchar(64),
    create_refused_code      varchar(64),     -- Q15: Stripe refused the create (4xx); no refund object exists
    failed_at                timestamptz,
    failure_handled_at       timestamptz,     -- a person closed the FAILED case (process is map fog)
    created_at               timestamptz NOT NULL,
    updated_at               timestamptz NOT NULL,
    CONSTRAINT refund_failed_at_iff_failed CHECK ((status = 'FAILED') = (failed_at IS NOT NULL)),
    CONSTRAINT refund_failure_reason_only_failed CHECK (failure_reason IS NULL OR status = 'FAILED'),
    CONSTRAINT refund_handled_only_failed CHECK (failure_handled_at IS NULL OR status = 'FAILED'),
    -- M11: a refund leaves PENDING only on a provider answer. The answer names the refund,
    -- or (Q15) refuses to create it: then the refusal code takes the ID's place.
    CONSTRAINT refund_settled_has_provider_id CHECK (
        CASE
            WHEN status = 'PENDING' THEN create_refused_code IS NULL
            WHEN status = 'FAILED'  THEN (provider_refund_id IS NULL) = (create_refused_code IS NOT NULL)
            ELSE provider_refund_id IS NOT NULL AND create_refused_code IS NULL   -- SUCCEEDED
        END)
);

-- M10: refunds of an attempt never exceed its captured amount; only SUCCEEDED attempts refund.
CREATE FUNCTION payment.refund_within_captured_amount() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    attempt  payment.payment_attempt%ROWTYPE;
    refunded bigint;
BEGIN
    SELECT * INTO attempt FROM payment.payment_attempt
     WHERE id = NEW.payment_attempt_id FOR NO KEY UPDATE;

    IF attempt.status <> 'SUCCEEDED' THEN
        RAISE EXCEPTION 'refund % for attempt % in status %', NEW.id, attempt.id, attempt.status
            USING ERRCODE = 'check_violation', CONSTRAINT = 'refund_needs_succeeded_attempt';
    END IF;

    SELECT coalesce(sum(amount), 0) INTO refunded FROM payment.refund
     WHERE payment_attempt_id = attempt.id AND status <> 'FAILED';

    IF refunded > attempt.amount THEN
        RAISE EXCEPTION 'refunds % exceed captured % for attempt %', refunded, attempt.amount, attempt.id
            USING ERRCODE = 'check_violation', CONSTRAINT = 'refund_within_captured_amount';
    END IF;
    RETURN NULL;
END $$;

CREATE TRIGGER refund_within_captured_amount
    AFTER INSERT OR UPDATE OF status, amount, payment_attempt_id ON payment.refund
    FOR EACH ROW EXECUTE FUNCTION payment.refund_within_captured_amount();
```

- **M10 (Q6).** A `CHECK` sees one row, so it cannot add up refunds. The trigger locks the attempt, adds up its refunds that are not `FAILED`, and raises `check_violation` (`23514`) with a constraint name. Java and the logs treat it as a real `CHECK` failure. The refund rows are the only source of truth; no counter can drift. A `FAILED` refund returned no money, so it does not count, and the manual remedy (a new refund) still fits. 💡 [Concept →](postgres-concepts.md#9-trigger-functions-that-act-like-constraints)
- **Refund reasons** name why a refund exists: a success after a cancel request (`CUSTOMER_CANCELLED`), a success on an order that was already `CANCELLED` (`LATE_SUCCESS`, DEC-005 rule 7), and a success without stock (`STOCK_UNAVAILABLE`, DEC-004 rule 18).
- **`failure_handled_at`** lets the failed-refunds gauge count "`FAILED` and not yet handled by a person" (HLD section 9). How a person handles it is map fog.

```sql
CREATE TABLE payment.provider_event (
    event_id            varchar(255) PRIMARY KEY
        CONSTRAINT provider_event_id_format CHECK (event_id ~ '^evt_'),   -- W2
    type                varchar(100) NOT NULL,
    provider_object_id  varchar(255) NOT NULL,
    order_id            uuid,              -- NULL: unknown order (C11); no FK across modules
    provider_created_at timestamptz NOT NULL,
    received_at         timestamptz NOT NULL
);

-- Live attempts: gauge, 6-hour alert (small: settled attempts are not in it).
CREATE INDEX payment_attempt_live_created_at ON payment.payment_attempt (created_at) WHERE live;
-- Refunds of one attempt: recover, the M10 trigger.
CREATE INDEX refund_payment_attempt ON payment.refund (payment_attempt_id);
-- "Refund unresolved" alert after 6 hours.
CREATE INDEX refund_pending_created_at ON payment.refund (created_at) WHERE status = 'PENDING';
-- Debug: the events of one PaymentIntent or refund.
CREATE INDEX provider_event_object ON payment.provider_event (provider_object_id);
-- Cleanup after 30 days (Q8).
CREATE INDEX provider_event_received_at ON payment.provider_event (received_at);
```

`provider_event` stores no payload (Q8). The unique `event_id` is all that W2 needs. `type`, the object ID and `order_id` are the evidence for C11. No PII is stored, and nobody is tempted to act on the content (W3).

### 4.5 `notification`

```sql
CREATE TABLE notification.notification (
    id          uuid PRIMARY KEY,
    customer_id uuid NOT NULL,   -- no FK across modules
    order_id    uuid NOT NULL,   -- no FK across modules
    order_number varchar(15) NOT NULL,   -- A22: copied from ordering.orders at confirm; it never changes
    type        varchar(32) NOT NULL
        CONSTRAINT notification_type CHECK (type IN
            ('ORDER_CONFIRMED', 'ORDER_STOCK_UNAVAILABLE')),
    created_at  timestamptz NOT NULL,
    read_at     timestamptz,
    CONSTRAINT notification_one_per_order_and_type UNIQUE (order_id, type)   -- O6
);

-- The bell: one customer's notifications, newest first.
CREATE INDEX notification_customer ON notification.notification (customer_id, id DESC);
```

`notification_one_per_order_and_type` makes O6 a database rule: one "order confirmed" per order. The confirm uses a plain `INSERT`, not `ON CONFLICT DO NOTHING`, so a second insert is a visible error. The guarded confirm already makes that impossible. `ORDER_STOCK_UNAVAILABLE` tells a customer who paid that the stock is gone and the money comes back (F30, L12). Other cancelled orders get no notification: the customer acted, or the Pay reply or the order page says it, and no money was taken. A new type is a migration that changes the `CHECK`.

**`order_number` is a snapshot (A22).** T4 already holds the locked order, so it copies the order number into the notification row. The bell then reads one table and never reads `ordering` (section 3: no cross-schema reads in the application). The order number never changes after checkout, so the copy cannot go stale. The column has no format `CHECK`: `ordering` owns the format (`orders_order_number_format`), and the length matches `orders.order_number`. In I3 an "order confirmed" event can carry the same value to a separate notification service.

### 4.6 Dev modules

```sql
CREATE TABLE devcustomer.customer (
    id           uuid PRIMARY KEY,
    display_name varchar(100) NOT NULL CONSTRAINT customer_display_name CHECK (btrim(display_name) <> '')
);

CREATE TABLE devcatalog.product (
    sku               varchar(64) PRIMARY KEY,
    name              varchar(200) NOT NULL CONSTRAINT product_name CHECK (btrim(name) <> ''),
    unit_price_amount bigint NOT NULL CONSTRAINT product_price_positive CHECK (unit_price_amount > 0),
    currency          char(3) NOT NULL CONSTRAINT product_currency_inr CHECK (currency = 'INR')
);
```

The seed data: [`lld.md`, 15](lld.md#15-local-stack-and-scripts).

## 5. Invariants and the constraints that protect them

Invariant IDs are from [`hld.md`, section 2](hld.md#2-invariants). "Database" means that PostgreSQL refuses a wrong row whatever the code does. "Code" means a use case enforces it, and a test proves it.

| Invariant | Database rule | Kind | Also needs code | Proof |
| --- | --- | --- | --- | --- |
| **S1** no oversell | `stock_item_reserved_not_negative`, `stock_item_no_oversell` | `CHECK` | The conditional reserve `UPDATE` (DEC-004 rule 8) | F01; global invariant 1 |
| **S2** all lines or none | `checkout_request` claim + savepoint (section 7.1) | Transaction | T1 order of statements | F01, section 12 |
| **S3** no release while a payment is live | `payment_attempt.live` | Generated column | The release rule reads it under the order lock | F11, F12, F18 |
| **S4** a reservation leaves `ACTIVE` once | `stock_reservation_status` | `CHECK` | Guard `WHERE status = 'ACTIVE'` | F28 |
| **M1** at most one charge per order | `payment_attempt_one_per_order` | `UNIQUE` | Order lock + "no attempt yet" check in T2 (C8) | F05, F06, F25, **F33**; section 12 |
| **M2** attempt committed before the provider call | `payment_attempt.status` starts `CREATED`; `provider_payment_id` may be empty | Columns | T2 commits before create | F24 |
| **M8** "no money taken" only after the cancel worked | `payment_attempt_intent_closed`: `NOT_CHARGED` requires `intent_closed_at` | `CHECK` | Set `NOT_CHARGED` only after the cancel | F07 |
| **M10** refunds ≤ captured amount | `refund_within_captured_amount` | Trigger (`check_violation`) | — | Global invariant 3; section 12 |
| **M10** refund only a charged attempt | `refund_needs_succeeded_attempt` | Trigger (`check_violation`) | — | Section 12 |
| **M11** leaves `PENDING` only on a provider answer | `refund_settled_has_provider_id` (an ID, or a refusal code, Q15) | `CHECK` | — | F21, F34 |
| **M12** `FAILED` is final and alerts | `refund_failed_at_iff_failed`, `refund_handled_only_failed` | `CHECK` | Guarded update; alert | F22 |
| **M14** money is minor units + INR | `bigint` + `*_currency_inr`, `*_positive` | `CHECK` | `Money` type | Unit tests |
| **M15** the token is never stored | No token column, and nothing derived from the token (Q10) | Absence | — | Review |
| **B5** no `client_secret` | No column for it | Absence | `StripeAdapter` drops it | Review |
| **O1** one checkout key, at most one order | `checkout_request_pkey` + `checkout_request_outcome_shape` | `PRIMARY KEY`, `CHECK` | Claim first in T1 | F02; section 12 |
| **O1** a claimed key always has its answer | `checkout_request_has_outcome` | Deferred constraint trigger | — | Section 12 |
| **O2** same checkout key, other request is refused | `checkout_request.request_hash` | Column | Compare hashes | F03 |
| **C8a** same Pay key → the same payment | `payment_attempt.pay_key` + `payment_attempt_one_per_order` | Column, `UNIQUE` | Compare keys; ignore the token | F33; EC13 |
| **O3** every non-final order is due | `orders_due_until_final` | `CHECK` | Every state change sets `next_check_at` | F04, F14, F27 |
| **O5** final states | `orders_status` + guards | `CHECK` | Guarded changes | State tests |
| **O6** one "order confirmed" per order | `notification_one_per_order_and_type` | `UNIQUE` | One confirm transaction | F26; global invariant 6 |
| **C2** cancel request ⇒ `CUSTOMER_CANCELLED` | `orders_cancel_request_outcome` (`CASE` form; refuses `CONFIRMED` with a cancel request) | `CHECK` | Success rule | F20; section 12 |
| Cancel reason only when cancelled | `orders_cancel_reason_iff_cancelled` | `CHECK` | — | State tests |
| **C7** one line per SKU | `order_line_pkey (order_id, sku)` | `PRIMARY KEY` | `400` before T1 | EC5 |
| **C1** a declined attempt with an open PaymentIntent is live | `live` expression | Generated column | — | F11 |
| **W2** each event stored once | `provider_event` primary key | `PRIMARY KEY` | `ON CONFLICT (event_id) DO NOTHING` | F13 |
| **DEC-006** order number format and uniqueness | `orders_order_number_format`, `orders_order_number_key` | `CHECK`, `UNIQUE` | One retry on collision | Section 12 |
| `reserved` = sum of `ACTIVE` reservations | — (crosses rows) | — | Reserve, allocate, release in one transaction | Allowed-combinations helper |
| Total = sum of the lines × price | — (crosses rows) | — | T1 computes both from one price list | S2 checkout test |

**F33 and M1 together.** Your ticket comment asked for this mapping:

```mermaid
flowchart LR
    A["Pay KP"] --> L["T2: lock order<br/>(FOR NO KEY UPDATE)"]
    B["Pay KQ, same moment"] --> L
    L --> C{"attempt exists?"}
    C -->|"no"| I["INSERT attempt"]
    C -->|"yes, other key"| R409["409 payment-already-attempted"]
    I -->|"a code path skipped the lock<br/>and the check"| U["payment_attempt_one_per_order<br/>refuses the 2nd row"]
```

The order lock and the check are the first layer, and they give the right reply. The unique constraint is the second layer. It only fires after a bug, and it turns a second charge into an error.

## 6. Indexes and the queries they serve

Each index serves a named query. The plans were checked with `EXPLAIN ANALYZE` on 200,000 orders and attempts, of which 200 were open (section 12).

| Index | Kind | Serves | Plan seen |
| --- | --- | --- | --- |
| `orders_due (next_check_at) WHERE next_check_at IS NOT NULL` | Partial | **Lease claim** (job, immediate path) | Index scan, 50 rows, `LockRows`. Size 16 kB, against 6 MB for the primary key |
| `orders_customer_history (customer_id, id DESC)` | B-tree | **Order history**, newest first, keyset pages | Index scan, 21 rows, 24 buffers |
| `orders_open_created_at (created_at) WHERE status IN (…)` | Partial | Gauge "oldest non-final order age" | Index-only scan, 1 row |
| `checkout_request_pkey (customer_id, checkout_key)` | Primary key | **Idempotency key** claim and replay | Index scan, 3 buffers |
| `checkout_request_created_at` | B-tree | 24-hour cleanup batch | Index scan + primary key per row |
| `stock_item_pkey (sku)` | Primary key | Reserve, allocate, release | — |
| `stock_reservation_pkey (order_id, sku)` | Primary key | Reservations of one order (allocate, release) | Index scan |
| `stock_reservation_active_sku (sku) INCLUDE (quantity) WHERE status = 'ACTIVE'` | Partial, covering | **Active reservations** of one SKU (dev view, counter audit) | Index-only scan |
| `payment_attempt_one_per_order (order_id)` | Unique | M1; the attempt of an order (Pay lookup, release rule, cancel reply) | Index scan. `UNIQUE (order_id, pay_key)` was dropped from I1 (Q11): with one attempt per order it never refused a row, and it cost 6 MB per 200,000 attempts. It returns in E1 |
| `payment_attempt_provider_payment_id_key` | Unique | Webhook: order by PaymentIntent ID (DEC-005 rule 4) | Index scan, 3 buffers |
| `payment_attempt_live_created_at (created_at) WHERE live` | Partial | Gauge "oldest live attempt", 6-hour alert | Index-only scan, 3 buffers; 197 of 198,753 rows in it |
| `refund_payment_attempt` | B-tree | Refunds of one attempt (`recover`, M10 trigger) | — |
| `refund_pending_created_at WHERE status = 'PENDING'` | Partial | "Refund unresolved" alert | — |
| `provider_event_pkey (event_id)` | Primary key | W2 de-duplication | — |
| `provider_event_object`, `provider_event_received_at` | B-tree | Debug by object; 30-day cleanup | — |
| `notification_customer (customer_id, id DESC)` | B-tree | The bell | — |

💡 **Partial indexes** hold only the rows that a query asks for. Settled orders (almost all rows) are not in `orders_due`, so the lease query stays fast as orders grow. [Concept →](postgres-concepts.md#13-partial-indexes-and-include)

💡 **UUIDv7 as an order.** A UUIDv7 starts with its creation time, so `ORDER BY id DESC` is "newest first" with no `created_at` column in the index. [Concept →](postgres-concepts.md#14-uuidv7-and-index-order)

## 7. Key statements

The full list, with transactions, locks and evidence, is in [`database-query-register.md`](database-query-register.md). These are the statements that carry the design.

### 7.1 T1 checkout: claim the key, then reserve under a savepoint (Q4)

**Before T1 (L5).** The use case first reads the stored answer for the key. If there is one, it replays it and stops. Then it prices every line through `ProductPricing`. Both steps run before the transaction, so a slow catalog never holds a connection or a lock, and a retry works even when a product is no longer for sale ([`lld.md`, 6.1](lld.md#61-checkout)).

```sql
BEGIN;
-- 1. Claim the key. A duplicate request waits here until this transaction ends.
SET LOCAL lock_timeout = '2s';                          -- checkout.key-wait
INSERT INTO ordering.checkout_request (customer_id, checkout_key, request_hash, created_at)
VALUES (:customerId, :key, :hash, :now)
ON CONFLICT (customer_id, checkout_key) DO NOTHING;     -- 0 rows → read the row and replay
SET LOCAL lock_timeout = DEFAULT;                        -- stock waits are not "in progress"

-- 2. Compare the total that was priced before BEGIN. On a difference: outcome PRICE_CHANGED, COMMIT.

SAVEPOINT reserve_lines;
-- 3. Order (with the number retry, 7.2) and its lines.
-- 4. For each line, in SKU order (S7):
UPDATE inventory.stock_item SET reserved = reserved + :q
 WHERE sku = :sku AND on_hand - reserved >= :q;          -- 0 rows → not enough stock
INSERT INTO inventory.stock_reservation (...) VALUES (...);

-- 5a. All lines reserved:
UPDATE ordering.checkout_request SET outcome = 'ORDER_CREATED', order_id = :orderId
 WHERE customer_id = :customerId AND checkout_key = :key;
-- 5b. A line failed:
ROLLBACK TO SAVEPOINT reserve_lines;                     -- undoes 3 and 4, keeps the claim
UPDATE ordering.checkout_request SET outcome = 'INSUFFICIENT_STOCK', rejected_sku = :sku
 WHERE customer_id = :customerId AND checkout_key = :key;
COMMIT;                                                  -- the deferred trigger checks the outcome
```

Worked example (the double-click, EC3a, with `TEE-02` short):

| Time | Request A | Request B (same key) |
| --- | --- | --- |
| .000 | Claims `K1` | — |
| .005 | Reserves `MUG-01` (reserved 0 → 1) | `INSERT K1` **waits** on the index entry |
| .010 | `TEE-02`: 0 rows. `ROLLBACK TO SAVEPOINT`: order gone, `MUG-01` back to 0 | waits |
| .012 | Outcome `INSUFFICIENT_STOCK`, `COMMIT` | wakes: 0 rows (conflict) → reads `K1` → replays "insufficient stock (`TEE-02`)" |

- A lock timeout on the claim (`55P03 lock_not_available`) means "another request with this key is still running": `409 idempotency-key-in-progress`. The timeout is reset after the claim. Otherwise a long wait on a hot SKU row (EC10) would also be reported as "in progress". The default must come from the connection options: after a plain `SET`, `DEFAULT` means no limit ([`lld.md`, 8.2](lld.md#82-database)).
- The code sends `SAVEPOINT` and `ROLLBACK TO SAVEPOINT` as SQL statements. Spring's nested transactions do not work with the JPA transaction manager ([`lld.md`, 5.3](lld.md#53-the-savepoint-in-t1)).
- Replays (Q4b): `ORDER_CREATED` → `201` with the **current** order; `INSUFFICIENT_STOCK` → the stored answer with `rejected_sku`; `PRICE_CHANGED` → the same type with the current prices from `ProductPricing`.

💡 [Savepoints →](postgres-concepts.md#7-savepoints) · [The unique-index wait →](postgres-concepts.md#5-unique-indexes-nulls-and-the-unique-index-wait) · [`lock_timeout` →](postgres-concepts.md#16-lock_timeout-and-statement_timeout)

### 7.2 The order number retry (Q5)

```sql
INSERT INTO ordering.orders (id, order_number, ...) VALUES (:id, :number, ...)
ON CONFLICT (order_number) DO NOTHING
RETURNING id;
-- 0 rows: draw a new number, try once more. A second miss: throw, T1 rolls back, 500.
```

A plain `INSERT` that collides would abort T1, because any error aborts a PostgreSQL transaction. The conflict target is `order_number` only, so a duplicate primary key is still an error. Two misses in a row (about 1 in 100 million at 100,000 orders a month) point to a defect, such as a broken random source. So the reply is `500` with an `ERROR` log that names both numbers. `500` is not a final reply under C12, so the UI keeps the key, and the next click runs a clean checkout. 💡 [Concept →](postgres-concepts.md#6-insert--on-conflict)

### 7.3 T2 start payment

```sql
BEGIN;
SELECT status, expires_at, cancel_requested_at, total_amount FROM ordering.orders
 WHERE id = :orderId FOR NO KEY UPDATE;                 -- 0 rows → 404; total_amount → attempt amount (M6)
-- The clock is read now, after the lock (O8).
SELECT id, pay_key, status FROM payment.payment_attempt
 WHERE order_id = :orderId;                              -- same key: replay (C8a); other key: 409 (C8)
INSERT INTO payment.payment_attempt (..., status, ...) VALUES (..., 'CREATED', ...);
UPDATE ordering.orders SET next_check_at = :now + :grace, updated_at = :now WHERE id = :orderId;
COMMIT;                                                  -- then: create the PaymentIntent
```

💡 `FOR NO KEY UPDATE` is the right lock for "I will update this row, but not its key". It does not block an insert of an `order_line` that references the order. [Concept →](postgres-concepts.md#11-row-lock-modes)

### 7.4 Guarded changes

Every state change names the state that it expects. A second, late or duplicate change finds 0 rows and does nothing (O9).

```sql
-- EC27: the request times out, but recover may have settled the attempt already.
UPDATE payment.payment_attempt SET status = 'UNKNOWN', updated_at = :now
 WHERE id = :attemptId AND status = 'CREATED';

-- Confirm (success rule): only from a non-final state.
UPDATE ordering.orders SET status = 'CONFIRMED', next_check_at = NULL, updated_at = :now
 WHERE id = :orderId AND status IN ('AWAITING_PAYMENT', 'PAYMENT_UNKNOWN')
RETURNING id;
```

💡 Under `READ COMMITTED`, an `UPDATE` that waited for another transaction checks its `WHERE` again on the new row version. That is why a guarded change needs no retry loop (DEC-004 rule 10). [Concept →](postgres-concepts.md#10-read-committed-and-guarded-updates)

### 7.5 Lease claim

```sql
UPDATE ordering.orders SET next_check_at = :now + interval '2 minutes'
 WHERE id = (SELECT id FROM ordering.orders      -- "=", never "IN": see below
              WHERE next_check_at <= :now
              ORDER BY next_check_at
              LIMIT 1                 -- one order, one lease (L7)
              FOR NO KEY UPDATE SKIP LOCKED)
RETURNING id, next_check_at;          -- next_check_at = the stored lease value, passed to recover
```

**Why `=` and not `IN` (RV6).** Both forms contain the same subquery. With `IN`, PostgreSQL may join the subquery to the table, and then it may run it **again for each order row**. Each run skips the order that is already locked and returns the next one. So `LIMIT 1` limits one run, not the statement. With `=`, the subquery has no link to the outer row, and PostgreSQL runs it once, before the update.

| 20 due orders, PostgreSQL 18.4 | Default plan | A forced nested-loop plan |
| --- | --- | --- |
| `id IN (SELECT … LIMIT 1 …)` | 1 order | **20 orders** |
| `id = (SELECT … LIMIT 1 …)` | 1 order | 1 order |

The bad plan needs unusual settings or statistics. But if it came, one worker would lease 20 orders and handle one. The other 19 would wait 2 minutes for nobody. A correct result must not depend on the plan.

`=` is not slower: 1,000 claims took 27 ms, and 29 ms with `IN` (201,000 orders, 1,000 due).

`SKIP LOCKED` passes over orders that another worker or a request holds. Two instances get different orders (EC39). 💡 [Concept →](postgres-concepts.md#12-skip-locked-leases)

**Applying the result: keep a doorbell that rang during the call.** `recover` calls the provider with no transaction open. A webhook can arrive during that call, and the doorbell then sets `next_check_at = now`. A plain `SET next_check_at = :backoff` would overwrite that "now", and the immediate path's claim would then find 0 rows. The order would wait for the next backoff step, up to an hour, although the success webhook already came. So every `recover` write of a *future* time keeps a changed value:

```sql
UPDATE ordering.orders
   SET next_check_at = CASE WHEN next_check_at = :claimedLease   -- unchanged since our claim
                            THEN :backoff
                            ELSE next_check_at END,              -- the doorbell rang: stay due
       updated_at = :now
 WHERE id = :orderId;                                            -- under the order lock
```

The test is in the `SET`, not in the `WHERE`, because the same statement can also change the status (for example to `PAYMENT_UNKNOWN`), and that change must still happen. A write of `NULL` (the order is settled) uses the same `CASE`: a refund webhook can ring while `recover` settles a `CANCELLED` order, and a plain `NULL` would delete that signal. The confirm statement in section 7.4 may write `NULL` directly, because a payment event never wakes a `CONFIRMED` order. The doorbell's own `UPDATE` takes the row lock, so under `READ COMMITTED` the `CASE` reads the newest value. `:claimedLease` is the value that the claim's `RETURNING` gave back, as stored. It is not the value that Java computed: PostgreSQL keeps microseconds, a Java `Instant` can hold nanoseconds, and a value recomputed or compared in Java may never match. A miss is safe (the order is checked again after the lease) but it would stop the backoff from growing. Slice S5 tests this.

### 7.6 Allocate and release (lock order S7)

The order lock is held first. Reservations change only under that lock, so reading them needs no lock of their own. The stock rows are then updated **one statement per SKU, in SKU order**. A single multi-row `UPDATE … FROM` does not promise an order, and two transactions could lock the same SKUs in opposite orders and deadlock.

```sql
SELECT sku, quantity FROM inventory.stock_reservation
 WHERE order_id = :orderId AND status = 'ACTIVE' ORDER BY sku;
-- per SKU, in that order:
UPDATE inventory.stock_item SET on_hand = on_hand - :q, reserved = reserved - :q WHERE sku = :sku;  -- allocate
UPDATE inventory.stock_item SET reserved = reserved - :q WHERE sku = :sku;                         -- release
-- then, guarded:
UPDATE inventory.stock_reservation SET status = 'ALLOCATED', updated_at = :now     -- or 'RELEASED'
 WHERE order_id = :orderId AND status = 'ACTIVE';
-- fewer rows than read → a bug: throw, the whole transaction rolls back
```

### 7.7 Webhook doorbell

```sql
BEGIN;
INSERT INTO payment.provider_event (event_id, type, provider_object_id, order_id, provider_created_at, received_at)
VALUES (...) ON CONFLICT (event_id) DO NOTHING RETURNING event_id;   -- 0 rows → duplicate, 2xx (W2)
UPDATE ordering.orders SET next_check_at = :now, updated_at = :now
 WHERE id = :orderId AND status <> 'CONFIRMED';          -- payment event; a refund event omits the status test
COMMIT;                                                  -- then 2xx (W4)
```

## 8. Retention and cleanup

| Table | Kept for | Why | Cleanup |
| --- | --- | --- | --- |
| `checkout_request` | 24 hours (Q4a) | It covers every realistic retry (a lost reply, a reload, an outage up to the 6-hour alert) and matches Stripe's key window. After expiry, an old key makes a duplicate **unpaid** order that expires in 10 minutes | Bounded batch, below |
| `provider_event` | 30 days (Q8) | Longer than Stripe's 3-day redelivery, so W2 still holds. It covers C11 investigations and the reconciliation look-back. Stripe also keeps events for 30 days | Bounded batch |
| Orders, lines, reservations, attempts, refunds, notifications | Kept | They are the business record | None in I1 |

```sql
DELETE FROM ordering.checkout_request
 WHERE (customer_id, checkout_key) IN (
       SELECT customer_id, checkout_key FROM ordering.checkout_request
        WHERE created_at < :now - interval '24 hours'
        ORDER BY created_at LIMIT 500);
```

PostgreSQL's `DELETE` has no `LIMIT`, so the subquery picks the batch. Small batches keep each transaction short and the write-ahead log steady. Each module cleans its own table every hour, on the `order-jobs` pool, until a batch is not full ([`lld.md`, 11](lld.md#11-threads), L17). 💡 [Concept →](postgres-concepts.md#17-bounded-batch-deletes)

## 9. Migrations

The I1 core starts from an empty database, so the first migrations can create everything. One Flyway history covers all schemas.

| Migration | Content |
| --- | --- |
| `V001__create_module_schemas.sql` | The six `CREATE SCHEMA` statements |
| `V002__create_ordering.sql` | `orders`, `order_line`, `checkout_request`, its deferred trigger, indexes |
| `V003__create_inventory.sql` | `stock_item`, `stock_reservation`, index |
| `V004__create_payment.sql` | `payment_attempt`, `refund`, the M10 trigger, `provider_event`, indexes |
| `V005__create_notification.sql` | `notification`, index |
| `V006__create_dev_modules.sql` | `devcustomer.customer`, `devcatalog.product`. The seeds are in a separate folder that only the `local` profile loads ([`lld.md`, 9.5](lld.md#95-migrations)) |

Each module's tables are in their own migration, so a later split can see which migrations belong to which schema. Slices S1 to S8 may add them one by one, as each module arrives.

### The E1 step: one attempt per order → one open attempt per order

Your ticket comment asked for the step from the full unique constraint to the E1 partial index. The **mechanics** are fixed now. The **predicate** is `live` (L19, section 11).

```sql
-- V0xx__add_one_open_attempt_index.sql   (Flyway: executeInTransaction=false)
SET lock_timeout = 0;                                    -- the build waits for older transactions (lld.md, 9.5)
CREATE UNIQUE INDEX CONCURRENTLY payment_attempt_one_open_per_order
    ON payment.payment_attempt (order_id) WHERE live;

CREATE UNIQUE INDEX CONCURRENTLY payment_attempt_pay_key_per_order
    ON payment.payment_attempt (order_id, pay_key);       -- Q11: the Pay lookup with several attempts

-- V0xx+1__drop_one_attempt_per_order.sql
ALTER TABLE payment.payment_attempt DROP CONSTRAINT payment_attempt_one_per_order;
```

- The new guards are built first, so there is never a moment with no guard.
- With several attempts per order, the Pay lookup becomes `WHERE order_id = ? AND pay_key = ?`. The UI makes a new Pay key after a final non-success (C12b), and each key finds its own attempt. The token stays out of the identity (Q10).
- `CONCURRENTLY` builds the index without blocking writes. It cannot run inside a transaction block (the test run showed the error), so it needs its own migration with Flyway's transaction turned off.
- If a `CONCURRENTLY` build fails, it leaves an `INVALID` index. The migration must be fixed forward: drop the invalid index, then build it again.

💡 [Concept →](postgres-concepts.md#15-create-index-concurrently-and-two-step-migrations)

## 10. Choices made in COM-104

The product owner confirmed each choice in the COM-104 grilling session on 2026-12-10 and 2026-12-11. The full options, examples and costs are in the [COM-104 discussion record](discussion-records/2026-12-10-com-104-schema-design.md).

| # | Point | Answer |
| --- | --- | --- |
| Q1 | Where module tables live | One PostgreSQL schema per module (section 2) |
| Q2 | Foreign keys | Only inside a module. Across modules, an ID only (section 3) |
| Q3 | Where the Pay key lives | On `payment_attempt.pay_key`. The token is never stored. (A body hash was first chosen, then removed by Q10) |
| Q4 | Checkout idempotency record (graduated from map fog) | `ordering.checkout_request`, keyed by `(customer_id, checkout_key)`. Claimed first in T1. A duplicate waits on the unique index. Reservations run under a savepoint, so a stock failure stores its answer and keeps the claim. `lock_timeout` gives `409 idempotency-key-in-progress` for a long wait |
| Q4a | Retention of checkout records | 24 hours, bounded batch delete |
| Q4b | What a replay returns | Order: the current state. Insufficient stock: the stored answer with its SKU. Price changed: the stored type with current prices |
| Q5 | Order number placement and collision retry (graduated from map fog) | Generated in `ordering` (`OrderNumberGenerator`, injected `Clock`, `SecureRandom`). `INSERT … ON CONFLICT (order_number) DO NOTHING`, one retry, then `500` |
| Q6 | M10 | A trigger that sums the refunds that are not `FAILED` and raises `check_violation`. No counter column |
| Q7 | "Live attempt" | A stored generated column `live`. It is also the E1 predicate (L19) |
| Q8 | Provider event storage | No payload; kept 30 days |
| Q9 | Where the learning material goes | `schema.md` for the design, [`postgres-concepts.md`](postgres-concepts.md) for the concepts, linked both ways |
| Q10 | The Pay request's identity (a gap found after Q3) | Order ID + Pay key only. A repeated key gets the C8a answer, and its token is ignored. No body hash for Pay. This amends C8a, EC13, DEC-004 rule 20 and `flows.md` section 2: the earlier "same key, different body → `422`" would have answered a reload with a new `ctoken_` with `422` |
| Q11 | `UNIQUE (order_id, pay_key)` in I1 | Not in I1: with one attempt per order it can never refuse a row. It comes back in the E1 migration (section 9) |
| Q12 | A claimed checkout key with no answer at commit | Refused by the deferred constraint trigger `checkout_request_has_outcome` |
| Q13 | Refund facts for the gauge and the record | `refund.failure_handled_at` and the refund `reason` values |
| Q14 | C2 in the database | `orders_cancel_request_outcome` |
| Q15 | A create that Stripe refuses (`4xx`), found in the PR #20 review | `create_refused_code` on `payment_attempt` and `refund`. A refused create settles the attempt as `NOT_CHARGED` or the refund as `FAILED` with no provider ID; the checks require exactly one of the ID and the code. Amends DEC-004 rule 6 and DEC-005 rule 11 |

Q12 to Q15 follow one rule of this design: when the database can hold an invariant, or a fact that an invariant needs, it does. Q11 is the other side: the database does not keep a rule that can never refuse a row.

## 11. Open points

### For E1: closed in COM-106 (L19, L20)

| Point | Answer |
| --- | --- |
| The partial index predicate | `WHERE live`. Each try gets a new PaymentIntent, and the new Pay closes the old try first, so the old row is no longer `live` |
| `provider_payment_id` uniqueness | It stays. One PaymentIntent belongs to one attempt |
| Number of tries | At most 5 for each order, counted in T2 under the order lock. No column is needed |

### For COM-106: closed

| Point | Answer |
| --- | --- |
| T1's savepoint | A SQL `SAVEPOINT` statement through `JdbcClient` ([`lld.md`, 5.3](lld.md#53-the-savepoint-in-t1)) |
| `lock_timeout` for the claim, and its reset | 2 s; the reset returns to the 3 s of the connection options ([`lld.md`, 8.2](lld.md#82-database)) |
| JPA mapping of `live` | Not needed: `payment` uses `JdbcClient` (L1). No statement writes `live` |
| Cleanup batches | Every hour, each in its own module (L17) |
| Schema boundary test and orphan check | Slice S1 ([`lld.md`, 16](lld.md#16-test-plan-for-each-slice)) |

### For COM-105 (API)

| Point |
| --- |
| Done in COM-105: the replay bodies and the `insufficient-stock` problem with `rejectedSku` are in [`api.md`, 3.1](api.md#31-post-apiv1checkouts) |

### Still map fog

The manual remedy for a `FAILED` refund; bulk reconciliation. COM-106 settled the seed data, the local stack, the scenario label and the F30 notification.

## 12. Verification on PostgreSQL 18.4

Run on 2026-12-10 against a throwaway `postgres:18.4` container.

| Check | Result |
| --- | --- |
| The DDL in section 4 on an empty database | Applied with no errors |
| T1 savepoint example (`MUG-01` ok, `TEE-02` short) | Outcome `INSUFFICIENT_STOCK`, `rejected_sku = TEE-02`. 0 orders, 0 reservations, `MUG-01.reserved` back to 0 |
| Commit of a claim with no outcome | Refused at `COMMIT` by `checkout_request_has_outcome`; no row left |
| The `NULL` trap: `(outcome = 'X') = (order_id IS NOT NULL)` with an empty outcome and an order ID | The naive `CHECK` **accepted** the row. `checkout_request_outcome_shape` refused it |
| Double-click: a 2nd session inserts the same key while the 1st holds it for 3 s | The 2nd waited 2.49 s, got `INSERT 0 0`, and read the 1st session's outcome |
| `lock_timeout = '1s'` on the same wait | `ERROR: canceling statement due to lock timeout` after 1 s |
| Order number collision with `ON CONFLICT (order_number) DO NOTHING` | 0 rows, no error; the retry with a new number inserted, and the transaction committed |
| The same collision with a plain `INSERT` | `duplicate key` error, then `current transaction is aborted` for the next statement |
| A duplicate primary key with `ON CONFLICT (order_number)` | Still an error, as intended |
| Order number with `I`, `L`, `O`, `U` | Refused by `orders_order_number_format` |
| Refund for a `CREATED` attempt | Refused (`refund_needs_succeeded_attempt`) |
| Two concurrent refunds of ₹1,000 and ₹800 on a ₹1,499 attempt | The 2nd waited for the 1st, then was refused: "refunds 180000 exceed captured 149900" |
| A `FAILED` refund, then a new full refund | Accepted: `FAILED` does not count |
| `live` through F11 (`DECLINED`, open → closed) | `true` → `false`, set by PostgreSQL |
| Writing `live` directly | Refused: "column "live" can only be updated to DEFAULT" |
| `NOT_CHARGED` with no `intent_closed_at` | Refused by `payment_attempt_intent_closed` |
| C2 (re-run 2026-12-11, PR #20 review): `CONFIRMED` with `cancel_requested_at` set | The first `OR` form **accepted** the row (`false OR false OR NULL`). The `CASE` form refused it |
| C2: `CANCELLED (PAYMENT_DECLINED)` with a cancel request | Refused by both forms |
| C2: `CANCELLED (CUSTOMER_CANCELLED)`, or `PAYMENT_UNKNOWN`, with a cancel request | Accepted, as intended |
| Q15: `NOT_CHARGED` with no `pi_` and no code (a lost ID) | Refused by `payment_attempt_settled_has_intent` |
| Q15: `NOT_CHARGED` with no `pi_` and code `amount_too_small` | Accepted; `live = false` |
| Q15: `NOT_CHARGED` with both a `pi_` and a code; `DECLINED` with a code and no `pi_` | Both refused |
| Q15: refund `PENDING` → `FAILED` with no `re_` and no code; then with code `charge_already_refunded` | Refused; then accepted |
| Q15: storage of the new `NULL` column (200,000 attempts, 20,000 refunds, after `VACUUM FULL`) | Table size and average row size unchanged (176 and 152 bytes) |
| Lease-guarded backoff (2026-12-11): claim 2 orders, the doorbell sets "now" on one, then one `UPDATE` sets `PAYMENT_UNKNOWN` and the backoff on both | Both became `PAYMENT_UNKNOWN`. The rung order kept the doorbell time; the other got the backoff |
| COM-106 (2026-12-12): claim with `LIMIT 1`; `LEAST` in the "unknown" write; the lease guard with `NULL` | One order claimed, oldest first; an earlier `next_check_at` stays; a rung order keeps its time and the other gets `NULL` |
| COM-106: `notification.type` | `ORDER_STOCK_UNAVAILABLE` accepted; another value refused |
| COM-106, E1: a 2nd attempt with `payment_attempt_one_open_per_order … WHERE live` | Refused while the 1st is `DECLINED` and open; accepted after it is closed |
| F33: a 2nd attempt for one order | Refused by `payment_attempt_one_per_order` |
| `CREATE UNIQUE INDEX CONCURRENTLY … WHERE live` | Built outside a transaction; refused inside one |
| `EXPLAIN ANALYZE` of 10 key queries on 200,000 orders | Every query used the index named in section 6 |
