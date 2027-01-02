# stripe-mock — Schema design

> **Status:** Proposed, 2026-12-21 ([COM-113](https://shubhamjagtap.atlassian.net/browse/COM-113))
> **Builds on:** [ORD-I1-DEC-007](../decisions/ORD-I1-DEC-007-stripe-mock.md) (decisions 1–23, the table list, states, test inputs), [`observed-behaviour.md`](../spikes/stripe/observed-behaviour.md) (what real Stripe did)
> **Companions:** [`api.md`](api.md), [`flows.md`](flows.md), [`lld.md`](lld.md) and [`spec.md`](spec.md) follow this document in the COM-113 PR.
> **Amended:** 2026-12-21 (COM-113 API session, [`api.md`](api.md)): `idempotency_record.request_id` (choice A4); `last_payment_error` on a canceled intent is `null` (open point 1, seen in Stripe test mode).
> **Evidence:** The DDL in section 2 ran on PostgreSQL 18.4 (`postgres:18.4`, the image in `deployment/local/compose.yaml`). Section 11 lists what was tested.

This document fixes the tables, columns, constraints and indexes of stripe-mock. For each table it names the ticket that adds it, and the code that writes and reads it. It does not reopen DEC-007. The choices made in the COM-113 schema session on 2026-12-21 are in [section 9](#9-choices-made-in-com-113).

The schema fixes **what is stored** and **which statements touch it**. How the code does it (classes, jobs, threads, Spring mechanisms) is in [`lld.md`](lld.md).

## Contents

1. [Overview](#1-overview)
2. [DDL](#2-ddl)
3. [Reply fields with no column](#3-reply-fields-with-no-column)
4. [Invariants and the constraints that protect them](#4-invariants-and-the-constraints-that-protect-them)
5. [Indexes and the queries they serve](#5-indexes-and-the-queries-they-serve)
6. [Key statements](#6-key-statements)
7. [Retention and cleanup](#7-retention-and-cleanup)
8. [Migrations](#8-migrations)
9. [Choices made in COM-113](#9-choices-made-in-com-113)
10. [Open points](#10-open-points)
11. [Verification on PostgreSQL 18.4](#11-verification-on-postgresql-184)

## 1. Overview

One database, `stripe_mock`, owned by the role `stripe_mock_app` (DEC-007 decision 4). All tables are in one PostgreSQL schema, also named `stripe_mock` (C10). Flyway creates the schema (`spring.flyway.schemas=stripe_mock`).

Solid lines are foreign keys. `journal_entry.fault_rule_id` and `event_delivery_plan.rule_id` hold an ID with no foreign key (C11).

```mermaid
erDiagram
    payment_intent ||--o{ charge : "has"
    payment_intent |o--o| charge : "latest_charge_id"
    charge ||--o{ refund : "refunded by"
    event ||--o{ webhook_delivery : "sent as"
    fault_rule |o..o{ journal_entry : "fault_rule_id, no FK"
    event ||--o| event_delivery_plan : "planned by"
    fault_rule |o..o{ event_delivery_plan : "rule_id, no FK"

    payment_intent {
        text id PK "pi_ + 24"
        bigint amount
        char currency "lower case"
        text status
        text capture_method
        boolean redirects_allowed
        jsonb metadata
        text scenario_label "generated"
        text latest_charge_id FK "same intent"
        timestamptz canceled_at
        text cancellation_reason
    }
    charge {
        text id PK "ch_ + 24"
        text payment_intent_id FK
        text status "succeeded, failed"
        text payment_method "pm_..."
        text failure_code
        text decline_code
    }
    refund {
        text id PK "re_ + 24"
        text charge_id FK
        bigint amount
        text status "pending, succeeded, failed"
        jsonb metadata
        text scenario_label "set at create"
        timestamptz auto_change_at "timer"
    }
    idempotency_record {
        bytea api_key_hash PK
        text idempotency_key PK
        bytea request_hash
        text request_id "req_ + 14"
        smallint response_status "NULL = claim"
        text response_body
    }
    event {
        text id PK "evt_ + 24"
        text type
        text scenario_label
        text body "exact bytes sent"
        text delivery_status "COM-121"
        timestamptz next_attempt_at "COM-121"
    }
    webhook_delivery {
        uuid id PK "UUIDv7"
        text event_id FK
        integer try_number
        smallint reply_status
        text failure
    }
    fault_rule {
        uuid id PK "UUIDv7"
        text scenario
        text operation
        text action_type
        integer times
        integer remaining
    }
    journal_entry {
        uuid id PK "UUIDv7"
        text scenario_label
        text operation
        smallint response_status
        uuid fault_rule_id "no FK"
    }
    event_delivery_plan {
        text event_id PK, FK
        uuid rule_id "no FK, NULL = no rule"
        text action "drop, delay, duplicate"
        integer extra_sends "duplicate only"
        timestamptz planned_at
    }
```

### Who adds, writes and reads each table

| Table | Added by | Written by | Read by |
|---|---|---|---|
| `payment_intent` | COM-116 | `/v1` PaymentIntent calls | `/v1` calls, reply builder, fault engine (label) |
| `charge` | COM-116 | confirm | reply builder (`latest_charge`, `last_payment_error`), refund create |
| `refund` | COM-116 | refund create, refund timer, settle call (COM-119) | `/v1` refund calls, refund timer, fault engine (label) |
| `idempotency_record` | COM-116 | every `POST /v1` call, startup cleanup, retention cleanup, `DELETE /_control/idempotency-keys/{key}` (COM-119) | every `POST /v1` call |
| `event` | COM-116 (columns for delivery: COM-121) | the transaction that changes an object (COM-116); webhook sender (COM-121) | webhook sender, journal (COM-119) |
| `webhook_delivery` | COM-121 | webhook sender | journal (COM-119), phase 1 tests |
| `fault_rule` | COM-119 | `POST /_control/faults`, `DELETE /_control/faults/{id}`, `DELETE /_control/scenarios/{scenario}`, the two hooks (`remaining`) | the two hooks, `GET /_control/faults` |
| `journal_entry` | COM-119 | the `/v1` hook | `GET /_control/scenarios/{scenario}/journal` |
| `event_delivery_plan` | COM-119 | the delivery hook | the delivery hook, the journal |

COM-116 and COM-121 are phase 1: you write the code and the migrations (COM-113 grilling Q19). COM-119 is phase 2: Claude adds its own migrations, and changes no phase 1 migration (C9).

## 2. DDL

Each table is shown in the ticket that adds it. Wire IDs are `text` primary keys: a prefix and 24 random base62 characters (DEC-007 decision 5). New internal IDs are UUIDv7.

### 2.1 COM-116: objects, idempotency and event rows

```sql
CREATE TABLE stripe_mock.payment_intent (
    id                  text PRIMARY KEY
        CONSTRAINT payment_intent_id_format CHECK (id ~ '^pi_[0-9A-Za-z]{24}$'),
    amount              bigint NOT NULL CONSTRAINT payment_intent_amount_positive CHECK (amount > 0),
    currency            char(3) NOT NULL CONSTRAINT payment_intent_currency_format CHECK (currency ~ '^[a-z]{3}$'),
    status              text NOT NULL
        CONSTRAINT payment_intent_status CHECK (status IN
            ('requires_payment_method', 'requires_action', 'succeeded', 'canceled')),
    capture_method      text NOT NULL
        CONSTRAINT payment_intent_capture_method CHECK (capture_method IN ('automatic', 'automatic_async')),
    redirects_allowed   boolean NOT NULL,
    metadata            jsonb NOT NULL DEFAULT '{}'
        CONSTRAINT payment_intent_metadata_object CHECK (jsonb_typeof(metadata) = 'object'),
    scenario_label      text GENERATED ALWAYS AS
                            (coalesce(metadata ->> 'scenario', metadata ->> 'order_id')) STORED,
    latest_charge_id    text,
    canceled_at         timestamptz,
    cancellation_reason text
        CONSTRAINT payment_intent_cancellation_reason CHECK (cancellation_reason IN
            ('duplicate', 'fraudulent', 'requested_by_customer', 'abandoned')),
    created_at          timestamptz NOT NULL,
    CONSTRAINT payment_intent_canceled_at_iff_canceled
        CHECK ((status = 'canceled') = (canceled_at IS NOT NULL)),
    CONSTRAINT payment_intent_reason_only_canceled
        CHECK (cancellation_reason IS NULL OR status = 'canceled'),
    CONSTRAINT payment_intent_succeeded_has_charge
        CHECK (status <> 'succeeded' OR latest_charge_id IS NOT NULL)
);
```

- **`amount` minimum.** The database only refuses `amount <= 0`. The minimum (default 50 minor units) is configuration, so code checks it and returns `400 amount_too_small` (DEC-007 decision 9).
- **`capture_method`.** Stripe returns `automatic_async` when the caller sends none (seen in the spike). `manual` is not stored, because capture is not implemented. The reply to `manual` is in `api.md`.
- **`redirects_allowed`** is `false` only when the create sent `automatic_payment_methods[allow_redirects]=never`. A confirm with no `return_url` on an intent with `redirects_allowed = true` gets the Stripe `400` with no `code` (DEC-007 amendment 2026-12-13).
- **`metadata`** stores the form fields `metadata[<key>]=<value>` as a JSON object of strings. The wire format is in [`api.md`](api.md), section 2.2; how Spring binds it to a `Map<String, String>` is in `lld.md`. Stripe's limits (50 keys, key up to 40 characters, value up to 500 characters) are checked in code, because the reply must be Stripe's `400`.
- **`scenario_label` (C6)** is computed by PostgreSQL from `metadata`. Code cannot set it. `metadata[scenario]` wins over `metadata[order_id]`:

  | Metadata on the create | `scenario_label` |
  |---|---|
  | `order_id=O-42` (the order service) | `O-42` |
  | `scenario=F06:run-7` (stripe-mock's own tests) | `F06:run-7` |
  | both | `F06:run-7` |
  | neither | `NULL`: no fault rule matches (DEC-007 decision 19) |

  It is `STORED`, because PostgreSQL 18's default `VIRTUAL` column cannot be indexed.
- **`latest_charge_id` (C2)** has a two-column foreign key, added after `charge` exists (below). The database refuses a latest charge of another intent. Write order in one transaction: insert the charge, then update the intent.
- **No column for `amount_received`, `last_payment_error`, `next_action`** (C1): see [section 3](#3-reply-fields-with-no-column).

```sql
CREATE TABLE stripe_mock.charge (
    id                text PRIMARY KEY
        CONSTRAINT charge_id_format CHECK (id ~ '^ch_[0-9A-Za-z]{24}$'),
    payment_intent_id text NOT NULL REFERENCES stripe_mock.payment_intent (id),
    amount            bigint NOT NULL CONSTRAINT charge_amount_positive CHECK (amount > 0),
    currency          char(3) NOT NULL CONSTRAINT charge_currency_format CHECK (currency ~ '^[a-z]{3}$'),
    status            text NOT NULL CONSTRAINT charge_status CHECK (status IN ('succeeded', 'failed')),
    payment_method    text NOT NULL CONSTRAINT charge_payment_method_format CHECK (payment_method ~ '^pm_'),
    failure_code      text,
    decline_code      text,
    created_at        timestamptz NOT NULL,
    CONSTRAINT charge_intent_and_id UNIQUE (payment_intent_id, id),
    CONSTRAINT charge_failure_code_iff_failed CHECK ((status = 'failed') = (failure_code IS NOT NULL)),
    CONSTRAINT charge_decline_code_only_failed CHECK (decline_code IS NULL OR status = 'failed')
);

CREATE UNIQUE INDEX charge_one_success_per_intent
    ON stripe_mock.charge (payment_intent_id) WHERE status = 'succeeded';

ALTER TABLE stripe_mock.payment_intent
    ADD CONSTRAINT payment_intent_latest_charge_fk
    FOREIGN KEY (id, latest_charge_id) REFERENCES stripe_mock.charge (payment_intent_id, id);
```

- **One row for each confirm that reaches a card (C3).** A decline makes a `failed` charge, and the intent goes back to `requires_payment_method`. `pm_card_authenticationRequired` makes **no** charge, because the intent goes to `requires_action` (seen in the spike).
- **`payment_method` decides refund behaviour.** The refund code reads it:

  | `charge.payment_method` | A refund of this charge |
  |---|---|
  | `pm_card_visa` (and other success cards) | `succeeded` |
  | `pm_card_refundFail` | `succeeded`, then `failed` after `refund.fail-delay` |
  | `pm_card_pendingRefund` | `pending`, then `succeeded` after `refund.pending-settle-delay` |

  It is on the charge, not on the intent, because each confirm can use a different card.
- **`charge_one_success_per_intent`** makes "one intent is charged once" a database rule. A second `succeeded` charge for one intent is refused, whatever the code does.
- **`charge_intent_and_id`** exists only as the target of the two-column foreign key from `payment_intent`. It also serves "charges of an intent", because `payment_intent_id` is its first column.
- The charge `amount` and `currency` equal the intent's. That rule crosses rows, so the confirm code holds it.

```sql
CREATE TABLE stripe_mock.refund (
    id                          text PRIMARY KEY
        CONSTRAINT refund_id_format CHECK (id ~ '^re_[0-9A-Za-z]{24}$'),
    charge_id                   text NOT NULL REFERENCES stripe_mock.charge (id),
    amount                      bigint NOT NULL CONSTRAINT refund_amount_positive CHECK (amount > 0),
    status                      text NOT NULL
        CONSTRAINT refund_status CHECK (status IN ('pending', 'succeeded', 'failed')),
    metadata                    jsonb NOT NULL DEFAULT '{}'
        CONSTRAINT refund_metadata_object CHECK (jsonb_typeof(metadata) = 'object'),
    scenario_label              text,
    pending_reason              text
        CONSTRAINT refund_pending_reason CHECK (pending_reason IN ('insufficient_funds')),
    failure_reason              text,
    failure_balance_transaction text
        CONSTRAINT refund_failure_txn_format CHECK (failure_balance_transaction ~ '^txn_[0-9A-Za-z]{24}$'),
    auto_change_at              timestamptz,
    created_at                  timestamptz NOT NULL,
    CONSTRAINT refund_pending_reason_iff_pending
        CHECK ((status = 'pending') = (pending_reason IS NOT NULL)),
    CONSTRAINT refund_failure_reason_iff_failed
        CHECK ((status = 'failed') = (failure_reason IS NOT NULL)),
    CONSTRAINT refund_failure_txn_iff_failed
        CHECK ((status = 'failed') = (failure_balance_transaction IS NOT NULL)),
    CONSTRAINT refund_auto_change_by_status CHECK (
        CASE status
            WHEN 'pending'   THEN auto_change_at IS NOT NULL
            WHEN 'succeeded' THEN true
            ELSE                  auto_change_at IS NULL
        END)
);

CREATE INDEX refund_charge ON stripe_mock.refund (charge_id);
CREATE INDEX refund_due ON stripe_mock.refund (auto_change_at) WHERE auto_change_at IS NOT NULL;
```

- **`payment_intent` and `currency` in the reply come from the charge.** They are not stored twice. The code reads the charge and the refunds with separate queries (amended 2026-12-30, COM-147). A join saves a round trip on retrieve and list, but it needs an extra class for the joined fields, and this internal tool has little traffic. Refund create must not join them: it reads the refunds in a new statement **after** the lock on the charge (6.3).
- **`scenario_label` (C6)** is set by code at create: the refund's own `metadata[scenario]`, else the label of its intent. A generated column can read only its own row, so it cannot do the fallback. The spike showed that the order service creates refunds with no metadata, so the fallback is the usual case.
- **`auto_change_at` (C8)** is the time of the next automatic change. The new state comes from the current state:

  | Status now | At `auto_change_at` it becomes | Events written in the same transaction |
  |---|---|---|
  | `succeeded` (refundFail card) | `failed`, `failure_reason=expired_or_canceled_card`, a new `txn_` ID | `refund.updated`, `refund.failed` |
  | `pending` (pendingRefund card) | `succeeded`, `pending_reason` cleared | `refund.updated` |

  `refund_auto_change_by_status` makes a `pending` refund always have a time, and a `failed` refund never have one. A `succeeded` refund has a time only for the refundFail card. `POST /_control/refunds/{id}/settle` (COM-119) clears the time and sets the final state.
- **Refund total and "refund after a failed refund"** are code rules under a lock on the charge row (C4, section 6.3).

```sql
CREATE TABLE stripe_mock.idempotency_record (
    api_key_hash    bytea NOT NULL
        CONSTRAINT idempotency_record_api_key_hash_length CHECK (octet_length(api_key_hash) = 32),
    idempotency_key text NOT NULL
        CONSTRAINT idempotency_record_key_length CHECK (length(idempotency_key) BETWEEN 1 AND 255),
    request_hash    bytea NOT NULL
        CONSTRAINT idempotency_record_request_hash_length CHECK (octet_length(request_hash) = 32),
    request_id      text NOT NULL
        CONSTRAINT idempotency_record_request_id_format CHECK (request_id ~ '^req_[0-9A-Za-z]{14}$'),
    response_status smallint
        CONSTRAINT idempotency_record_response_status CHECK (response_status BETWEEN 200 AND 599),
    response_body   text,
    created_at      timestamptz NOT NULL,
    PRIMARY KEY (api_key_hash, idempotency_key),
    CONSTRAINT idempotency_record_reply_complete
        CHECK ((response_status IS NULL) = (response_body IS NULL))
);

CREATE INDEX idempotency_record_created_at ON stripe_mock.idempotency_record (created_at);
```

- **A row has two states (C5).** `response_status IS NULL` is a **claim**: a call is working on this key. A filled row is a **saved reply**. `idempotency_record_reply_complete` refuses a half-saved reply.
- **`api_key_hash`** is the SHA-256 of the API key. DEC-007 decision 10 scopes a key by API key. The hash keeps the key out of the table in plain text.
- **`request_hash`** is the SHA-256 of the method, the path and the form parameters in a fixed order. The same key with another hash gets `400 idempotency_error`. The fixed order is defined in `api.md`.
- **`request_id`** is the `Request-Id` of the first call, made at the claim. A replay gets a new `Request-Id` and sends this value in the `Original-Request` header, as Stripe does ([`api.md`](api.md), choice A4).
- **`response_body`** is the exact reply text. A replay sends it unchanged, with `Idempotent-Replayed: true`. `Stripe-Should-Retry` comes from the saved status, so no header is stored.
- Only `POST /v1` calls use this table. Stripe ignores `Idempotency-Key` on `GET`.

```sql
CREATE TABLE stripe_mock.event (
    id             text PRIMARY KEY CONSTRAINT event_id_format CHECK (id ~ '^evt_[0-9A-Za-z]{24}$'),
    type           text NOT NULL
        CONSTRAINT event_type CHECK (type IN (
            'payment_intent.succeeded', 'payment_intent.payment_failed', 'payment_intent.canceled',
            'refund.created', 'refund.updated', 'refund.failed')),
    scenario_label text,
    body           text NOT NULL,
    created_at     timestamptz NOT NULL
);
```

- **An event row is written in the same transaction as the object change** (DEC-007 decision 16). If the change rolls back, the event never existed. The phase 1 test "uncommitted event never sent" depends on this.
- **`body` is the full event JSON as exact text (C1):** `id, object, api_version, created, data.object, livemode, pending_webhooks, request, type` (DEC-007 decision 15). It is a snapshot: `data.object` is the object at the moment of the change. Every send, retries included, signs and sends these bytes. `text` keeps the bytes; `jsonb` would change key order and spacing.
- **`scenario_label`** is copied from the object (C6).
- COM-116 writes event rows but has no delivery columns. COM-121 adds them, with defaults, so COM-116 code still works. COM-121 then changes one COM-116 statement: the event insert also sets `next_attempt_at = :now` (section 2.2).

### 2.2 COM-121: webhook delivery

```sql
ALTER TABLE stripe_mock.event
    ADD COLUMN delivery_status text NOT NULL DEFAULT 'pending'
        CONSTRAINT event_delivery_status CHECK (delivery_status IN ('pending', 'delivered', 'failed')),
    ADD COLUMN next_attempt_at timestamptz DEFAULT now(),
    ADD CONSTRAINT event_next_attempt_iff_pending
        CHECK ((delivery_status = 'pending') = (next_attempt_at IS NOT NULL));

CREATE INDEX event_due ON stripe_mock.event (next_attempt_at) WHERE delivery_status = 'pending';

CREATE TABLE stripe_mock.webhook_delivery (
    id           uuid PRIMARY KEY,
    event_id     text NOT NULL REFERENCES stripe_mock.event (id),
    try_number   integer NOT NULL CONSTRAINT webhook_delivery_try_number_positive CHECK (try_number >= 1),
    attempted_at timestamptz NOT NULL,
    reply_status smallint CONSTRAINT webhook_delivery_reply_status CHECK (reply_status BETWEEN 100 AND 599),
    failure      text CONSTRAINT webhook_delivery_failure CHECK (failure IN ('timeout', 'connection_error')),
    CONSTRAINT webhook_delivery_try_unique UNIQUE (event_id, try_number),
    CONSTRAINT webhook_delivery_reply_or_failure CHECK ((reply_status IS NULL) = (failure IS NOT NULL))
);
```

- **`delivery_status` and `next_attempt_at` (C7).** A new event is `pending` and due at once. The insert sets `next_attempt_at = :now` from the application clock, the same clock as every other time in section 6, so a test that moves the clock still sees its events sent. The `DEFAULT now()` exists only for the migration (below) and for COM-116 code that predates COM-121. `next_attempt_at` has three uses:

  | Use | Value |
  |---|---|
  | New event | the insert time: due now |
  | Claimed by the sender (lease) | now + lease (longer than the HTTP timeout) |
  | Waiting for a retry | now + 1 s, 5 s or 25 s (`webhook.retry-backoff`) |

  It is `NULL` only when the event is final: `delivered` (a 2xx reply) or `failed` (the last retry also failed).
- **`webhook_delivery` has one row for each finished send** (DEC-007 decision 17, COM-121): event ID, try number and reply. A send with no HTTP reply has `failure` instead of `reply_status`. A send cut by a crash has no row; the lease then sends again with the same try number.
- **`try_number` (C9)** counts every send of one event: 1, 2, 3 … It counts retries, and in phase 2 also duplicates. `webhook_delivery_try_unique` refuses a repeated number. The phase 1 limit is 4 sends: the first and 3 retries.
- The ID is UUIDv7, so rows sort by creation time (C11).

### 2.3 COM-119: fault rules and journal

```sql
CREATE TABLE stripe_mock.fault_rule (
    id            uuid PRIMARY KEY,
    scenario      text NOT NULL CONSTRAINT fault_rule_scenario_length CHECK (length(scenario) BETWEEN 1 AND 500),
    operation     text NOT NULL
        CONSTRAINT fault_rule_operation CHECK (operation IN (
            'payment_intent.create', 'payment_intent.confirm', 'payment_intent.retrieve', 'payment_intent.cancel',
            'refund.create', 'refund.retrieve', 'refund.list',
            'webhook.payment_intent.succeeded', 'webhook.payment_intent.payment_failed',
            'webhook.payment_intent.canceled', 'webhook.refund.created', 'webhook.refund.updated',
            'webhook.refund.failed')),
    action_type   text NOT NULL
        CONSTRAINT fault_rule_action_type CHECK (action_type IN ('delay', 'error', 'drop', 'duplicate')),
    action_phase  text CONSTRAINT fault_rule_action_phase CHECK (action_phase IN ('before_processing', 'after_processing')),
    action_millis integer CONSTRAINT fault_rule_action_millis_positive CHECK (action_millis > 0),
    action_status smallint CONSTRAINT fault_rule_action_status CHECK (action_status IN (400, 403, 429, 500)),
    action_code   text,
    action_count  integer CONSTRAINT fault_rule_action_count_positive CHECK (action_count > 0),
    times         integer NOT NULL CONSTRAINT fault_rule_times_positive CHECK (times >= 1),
    remaining     integer NOT NULL,
    created_at    timestamptz NOT NULL,
    CONSTRAINT fault_rule_remaining_range CHECK (remaining BETWEEN 0 AND times),
    CONSTRAINT fault_rule_action_shape CHECK (
        CASE action_type
            WHEN 'delay' THEN
                action_millis IS NOT NULL AND action_status IS NULL AND action_code IS NULL AND action_count IS NULL
                AND (action_phase IS NOT NULL) = (operation NOT LIKE 'webhook.%')
            WHEN 'error' THEN
                operation NOT LIKE 'webhook.%' AND action_status IS NOT NULL
                AND action_phase IS NULL AND action_millis IS NULL AND action_count IS NULL
                AND (action_code IS NULL OR action_status IN (400, 403))
            WHEN 'drop' THEN
                operation LIKE 'webhook.%' AND action_phase IS NULL AND action_millis IS NULL
                AND action_status IS NULL AND action_code IS NULL AND action_count IS NULL
            ELSE -- duplicate
                operation LIKE 'webhook.%' AND action_count IS NOT NULL AND action_phase IS NULL
                AND action_millis IS NULL AND action_status IS NULL AND action_code IS NULL
        END)
);

CREATE INDEX fault_rule_match ON stripe_mock.fault_rule (scenario, operation, created_at, id) WHERE remaining > 0;
```

- **One row is one `POST /_control/faults` body** (DEC-007 decisions 19–22). The nested `action` object of the request is stored as flat `action_*` columns. The contract `contracts/openapi/stripe-mock-control-v1.yaml` gives the request shape.
- **`fault_rule_action_shape`** allows only the action combinations of DEC-007:

  | `action_type` | Operations | Required | Not allowed |
  |---|---|---|---|
  | `delay` | `/v1` | `action_phase`, `action_millis` | status, code, count |
  | `delay` | `webhook.*` | `action_millis` | phase, status, code, count |
  | `error` | `/v1` | `action_status`. `action_code` is optional for `400` and `403` (F34 (c) uses a `403` with no code), and not allowed for `429` and `500` | phase, millis, count |
  | `drop` | `webhook.*` | — | all `action_*` |
  | `duplicate` | `webhook.*` | `action_count` | phase, millis, status, code |

  The API validates first and returns RFC 9457 errors. The constraint is the last guard.
- **`remaining`** starts at `times`, drops by 1 on each use, and a rule at 0 no longer matches. The oldest matching rule is used first (DEC-007 decision 22). See section 6.6.

```sql
CREATE TABLE stripe_mock.journal_entry (
    id              uuid PRIMARY KEY,
    scenario_label  text NOT NULL,
    operation       text NOT NULL
        CONSTRAINT journal_entry_operation CHECK (operation IN (
            'payment_intent.create', 'payment_intent.confirm', 'payment_intent.retrieve', 'payment_intent.cancel',
            'refund.create', 'refund.retrieve', 'refund.list')),
    object_id       text,
    idempotency_key text,
    replayed        boolean NOT NULL,
    response_status smallint NOT NULL CONSTRAINT journal_entry_response_status CHECK (response_status BETWEEN 200 AND 599),
    fault_rule_id   uuid,
    occurred_at     timestamptz NOT NULL,
    CONSTRAINT journal_entry_replay_has_key CHECK (NOT replayed OR idempotency_key IS NOT NULL)
);

CREATE INDEX journal_entry_scenario ON stripe_mock.journal_entry (scenario_label, occurred_at, id);
CREATE INDEX event_scenario ON stripe_mock.event (scenario_label, created_at) WHERE scenario_label IS NOT NULL;
CREATE INDEX payment_intent_scenario ON stripe_mock.payment_intent (scenario_label) WHERE scenario_label IS NOT NULL;
CREATE INDEX refund_scenario ON stripe_mock.refund (scenario_label) WHERE scenario_label IS NOT NULL;
```

- **One row for each `/v1` call that has a label.** A call with no label is not journaled, because no rule can match it.
- **`object_id`** is empty when the call failed before an object was known, for example a create refused by a fault `error`.
- **`fault_rule_id` has no foreign key (C11).** `DELETE /_control/scenarios/{scenario}` deletes the rules, but the journal must still name the rule that fired.
- **Deliveries are not copied into the journal.** `GET …/journal` reads them from `webhook_delivery`, joined to `event` by `scenario_label`. `event_scenario` serves that join. It is created by COM-119, because phase 1 has no query for it.
- **Objects of a scenario (D5).** The journal also lists the scenario's intents, charges and refunds, so a test can count "1 charge" directly. `payment_intent_scenario` and `refund_scenario` serve those reads; charges come through their intent.

**The webhook plan (final, COM-153, 2027-01-01).** The delivery hook asks for a rule once for each event. The answer is one row, so it survives a restart.

```sql
ALTER TABLE stripe_mock.event
    DROP CONSTRAINT event_delivery_status,
    ADD CONSTRAINT event_delivery_status CHECK (delivery_status IN ('pending', 'delivered', 'failed', 'dropped'));

CREATE TABLE stripe_mock.event_delivery_plan (
    event_id    text PRIMARY KEY REFERENCES stripe_mock.event (id),
    rule_id     uuid,
    action      text CONSTRAINT event_delivery_plan_action CHECK (action IN ('drop', 'delay', 'duplicate')),
    extra_sends integer CONSTRAINT event_delivery_plan_extra_sends_positive CHECK (extra_sends > 0),
    planned_at  timestamptz NOT NULL,
    CONSTRAINT event_delivery_plan_rule_has_action CHECK ((rule_id IS NULL) = (action IS NULL)),
    CONSTRAINT event_delivery_plan_extra_sends_iff_duplicate
        CHECK ((action IS NOT DISTINCT FROM 'duplicate') = (extra_sends IS NOT NULL))
);
```

| Row | Meaning |
|---|---|
| no row | The hook was not asked yet, or the event has no label |
| `rule_id` is `NULL` | The hook was asked, and no rule matched. It does not ask again |
| `action = 'delay'` | The wait was applied. The next claim finds the row and sends |
| `action = 'duplicate'` | `extra_sends` copies follow the first `2xx`. Section 6.8 counts them |

- **The row never changes.** The number of sent copies comes from `webhook_delivery`, so no counter can disagree with the rows.
- **`event` gets no fault column.** It gets only the final status `dropped`, which `event_next_attempt_iff_pending` already covers.
- **`rule_id` has no foreign key (C11),** because a test can delete the rule. The journal still names it, which proves that the rule was applied (fault guide, rule 5 of 8.1).

The hook interface is `DeliveryHook` in [`lld.md`, 7.2](lld.md#72-deliveryhook-around-each-webhook-send).

## 3. Reply fields with no column

Code builds these fields each time it makes a reply (C1). Each fact is stored once.

| Reply field | Built from |
|---|---|
| `object` | fixed: `"payment_intent"`, `"refund"`, `"event"` |
| `livemode` | fixed: `false` |
| `created` | `created_at` as Unix seconds |
| PaymentIntent `amount_received` | `amount` when `status = succeeded`, else `0` |
| PaymentIntent `latest_charge` | `latest_charge_id` |
| PaymentIntent `last_payment_error` | the latest charge, rule below |
| PaymentIntent `next_action` | fixed `use_stripe_sdk` object when `status = requires_action`, else `null` |
| Refund `payment_intent`, `currency` | the refunded charge |

**`last_payment_error` rule.** The reply builder gets the intent and its latest charge. When the call did not make that charge, the code reads it by its primary key. This second read is safe, because a charge never changes (amended 2026-12-29, COM-145):

| Intent `status` | Latest charge | `last_payment_error` |
|---|---|---|
| `requires_payment_method` | `failed` | `{type: card_error, code: failure_code, decline_code, charge: id, message}` |
| `requires_payment_method` | none | `null` |
| `requires_action` | any | `null` |
| `succeeded` | `succeeded` | `null` |
| `canceled` | any | `null`: a cancel clears it (seen in Stripe test mode on 2026-12-21) |

The `message` text comes from a fixed map in code, keyed by `decline_code`. A decline followed by a success gives `null` with no extra write, because the latest charge is now the success. The `402` decline error uses the same builder for `error.payment_intent`.

Replays and webhooks do not use this builder for old data. A replay sends the saved `response_body`, and an event sends its stored `body`.

## 4. Invariants and the constraints that protect them

"Database" means that PostgreSQL refuses a wrong row whatever the code does. "Code" means a use case enforces it, and a phase 1 test proves it.

| Rule | Database rule | Kind | Also needs code |
|---|---|---|---|
| Wire IDs have the Stripe form | `*_id_format` | `CHECK` | ID generator |
| An intent is charged at most once | `charge_one_success_per_intent` | Partial `UNIQUE` | Lock the intent before the confirm (6.2) |
| `latest_charge` belongs to the intent | `payment_intent_latest_charge_fk` | Two-column `FOREIGN KEY` | — |
| A `succeeded` intent names its charge | `payment_intent_succeeded_has_charge` | `CHECK` | — |
| Cancel fields only on a canceled intent | `payment_intent_canceled_at_iff_canceled`, `payment_intent_reason_only_canceled` | `CHECK` | — |
| Decline data only on a failed charge | `charge_failure_code_iff_failed`, `charge_decline_code_only_failed` | `CHECK` | — |
| Refund fields match the refund status | `refund_pending_reason_iff_pending`, `refund_failure_reason_iff_failed`, `refund_failure_txn_iff_failed` | `CHECK` | — |
| A `pending` refund always changes later; a `failed` one never | `refund_auto_change_by_status` | `CHECK` | — |
| Refunds ≤ charge amount | — (crosses rows) | — | Sum under `FOR UPDATE` on the charge (6.3) |
| No new refund after a failed refund of the charge | — (crosses rows) | — | Same lock (6.3) |
| Charge amount and currency = intent's | — (crosses rows) | — | Confirm code |
| The label rule exists once | `payment_intent.scenario_label` | Generated column | Refund fallback in code |
| One claim per key | `idempotency_record_pkey` | `PRIMARY KEY` | Claim first (6.1) |
| A saved reply is complete | `idempotency_record_reply_complete` | `CHECK` | — |
| State change, event and saved reply commit together | — | Transaction | One transaction (6.2) |
| An event exists only if its change committed | — | Transaction | Insert in the change's transaction |
| A pending event is always due | `event_next_attempt_iff_pending` | `CHECK` | — |
| One row per send number | `webhook_delivery_try_unique` | `UNIQUE` | — |
| A send has a reply or a failure | `webhook_delivery_reply_or_failure` | `CHECK` | — |
| A rule has a valid action | `fault_rule_action_shape` | `CHECK` | Bean Validation first |
| `0 ≤ remaining ≤ times` | `fault_rule_remaining_range` | `CHECK` | Decrement in one statement (6.6) |
| One plan per event | `event_delivery_plan_pkey` | `PRIMARY KEY` | — |
| A plan has a rule and its action, or neither | `event_delivery_plan_rule_has_action` | `CHECK` | — |
| A copy count only on `duplicate` | `event_delivery_plan_extra_sends_iff_duplicate` | `CHECK` | — |

## 5. Indexes and the queries they serve

The plans were checked with `EXPLAIN` on PostgreSQL 18.4 (section 11). The tables stay small in local and test use, so each index serves a named query, not a size target.

| Index | Kind | Serves |
|---|---|---|
| `payment_intent_pkey (id)` | Primary key | every intent call |
| `charge_intent_and_id (payment_intent_id, id)` | Unique | `latest_charge` foreign key |
| `charge_one_success_per_intent (payment_intent_id) WHERE status = 'succeeded'` | Partial unique | "one charge per intent" guard; find the charge to refund |
| `refund_charge (charge_id)` | B-tree | refund total; refund list, after a read of the intent and its latest charge |
| `refund_due (auto_change_at) WHERE auto_change_at IS NOT NULL` | Partial | refund timer claim (6.4) |
| `idempotency_record_pkey (api_key_hash, idempotency_key)` | Primary key | claim, replay, `DELETE /_control/idempotency-keys/{key}` |
| `idempotency_record_created_at (created_at)` | B-tree | retention batch (section 7) |
| `event_due (next_attempt_at) WHERE delivery_status = 'pending'` | Partial | sender claim (6.5) |
| `webhook_delivery_try_unique (event_id, try_number)` | Unique | try count; deliveries of an event |
| `fault_rule_match (scenario, operation, created_at, id) WHERE remaining > 0` | Partial | rule match (6.6) |
| `journal_entry_scenario (scenario_label, occurred_at, id)` | B-tree | journal read |
| `event_scenario (scenario_label, created_at) WHERE scenario_label IS NOT NULL` | Partial | journal read: deliveries and drops of a scenario |
| `payment_intent_scenario (scenario_label)`, `refund_scenario (scenario_label)`, both `WHERE scenario_label IS NOT NULL` | Partial | journal read: objects of a scenario |
| `event_delivery_plan_pkey (event_id)` | Primary key | plan of an event; journal read |

## 6. Key statements

`:now` is the time from the application clock, cut to microseconds. The code writes these statements with JPA ([`lld.md`, 8](lld.md#8-persistence-with-jpa)). Hibernate locks with `FOR NO KEY UPDATE`, which blocks another such lock in the same way as `FOR UPDATE`. Lock order, to prevent deadlocks: `payment_intent` → `charge` → `refund`.

### 6.1 Claim an idempotency key (C5)

```sql
INSERT INTO stripe_mock.idempotency_record
       (api_key_hash, idempotency_key, request_hash, request_id, created_at)
VALUES (:api_key_hash, :key, :request_hash, :request_id, :now)
ON CONFLICT DO NOTHING;
-- autocommit: the claim is visible to other calls at once
```

If no row was inserted, read the existing row. If the row is gone (its call deleted the claim between the insert and the read), try the claim again:

| Existing row | Reply |
|---|---|
| other `request_hash` | `400 idempotency_error` |
| same hash, `response_status IS NULL` (claim) | `409 idempotency_key_in_use` |
| same hash, reply saved | the saved `response_status` and `response_body`; a new `Request-Id`; `Original-Request` = the saved `request_id`; `Idempotent-Replayed: true` |

Parameter errors never reach the claim ([`api.md`, 2.3](api.md#23-order-of-checks-and-which-replies-are-saved-for-the-key)). After the claim, a `404` (unknown object), a `400` for an unknown card, a `400` for a refund with no successful charge, a fault `429`, `400` or `403`, and any other error before 6.2 commits delete the claim: `DELETE … WHERE api_key_hash = :h AND idempotency_key = :key AND request_id = :request_id AND response_status IS NULL`. So a retry is not blocked. The request ID limits the delete to the call's own claim.

How the three `/v1` hook positions use this:

| Hook position | What the table holds |
|---|---|
| `delay before_processing` | The committed claim during the wait. A retry gets `409`. No transaction is open. |
| `delay after_processing` | The reply is saved by 6.2 before the wait. A retry gets the replay (the lost-reply case, F06). |
| `error 500` | `response_status = 500` and the `api_error` body, saved with no state change. A retry gets the saved `500`. |

### 6.2 The processing transaction

One transaction holds the whole state change. Example, a confirm that succeeds:

```sql
BEGIN;
SELECT … FROM stripe_mock.payment_intent WHERE id = :pi FOR UPDATE;      -- serializes calls on one intent
INSERT INTO stripe_mock.charge (…) VALUES (:ch, :pi, …, 'succeeded', :pm, NULL, NULL, :now);
UPDATE stripe_mock.payment_intent SET status = 'succeeded', latest_charge_id = :ch WHERE id = :pi;
INSERT INTO stripe_mock.event (id, type, scenario_label, body, created_at)
VALUES (:evt, 'payment_intent.succeeded', :label, :event_json, :now);
UPDATE stripe_mock.idempotency_record
   SET response_status = 200, response_body = :reply_json
 WHERE api_key_hash = :h AND idempotency_key = :key AND request_id = :request_id AND response_status IS NULL;
-- must update exactly 1 row when the call has a key; 0 rows → ROLLBACK and reply 500
COMMIT;
```

The state change, the event and the saved reply commit together, or nothing commits. The saved-reply `UPDATE` must change exactly one row. It changes none only if the claim was deleted meanwhile, for example by `DELETE /_control/idempotency-keys/{key}` during a `delay before_processing` (**phase 2**). Then the transaction rolls back, so no change exists without its saved reply. A decline is the same with a `failed` charge, status `requires_payment_method`, event `payment_intent.payment_failed`, and a saved `402`.

### 6.3 Refund create: total limit and earlier failures (C4)

```sql
BEGIN;
SELECT id, amount FROM stripe_mock.charge
 WHERE payment_intent_id = :pi AND status = 'succeeded' FOR UPDATE;      -- the charge to refund
SELECT coalesce(sum(amount) FILTER (WHERE status IN ('pending', 'succeeded')), 0) AS refunded,
       bool_or(status = 'failed')                                          AS has_failed
  FROM stripe_mock.refund WHERE charge_id = :ch;
-- no charge found                    → 400, "does not have a successful charge to refund"; ROLLBACK, claim deleted (not saved)
-- has_failed                         → 400, "A previous attempt to refund charge … failed" (no code)
-- refunded = charge amount           → 400 charge_already_refunded
-- refunded + :amount > charge amount → 400, no code, param amount, "Refund amount … is greater than unrefunded amount …"
INSERT INTO stripe_mock.refund (…) VALUES (…);
INSERT INTO stripe_mock.event (…) VALUES (… 'refund.created' …);
UPDATE stripe_mock.idempotency_record SET … ;                            -- as in 6.2
COMMIT;
```

The lock on the charge row makes a second refund call wait. It then sees the first refund in its sum.

### 6.4 Refund timer claim (C8)

```sql
BEGIN;
SELECT id, status FROM stripe_mock.refund
 WHERE auto_change_at <= :now
 ORDER BY auto_change_at
 LIMIT 50
 FOR UPDATE SKIP LOCKED;
-- for each row: UPDATE to the next state (table in 2.1), auto_change_at = NULL, insert its events
COMMIT;
```

The timer reads only the database, so a restart does not lose a change. `SKIP LOCKED` lets a settle call (COM-119) that holds a row proceed without a wait.

### 6.5 Webhook sender claim (C7)

```sql
-- 1. claim ONE event: short transaction
BEGIN;
SELECT id, body FROM stripe_mock.event
 WHERE delivery_status = 'pending' AND next_attempt_at <= :now
 ORDER BY next_attempt_at
 LIMIT 1
 FOR UPDATE SKIP LOCKED;
UPDATE stripe_mock.event SET next_attempt_at = :lease_until WHERE id = :evt;   -- :lease_until = :now + :lease
COMMIT;

-- 2. send it over HTTP, with no open transaction

-- 3. record: short transaction, only if this run still holds the lease
BEGIN;
UPDATE stripe_mock.event
   SET delivery_status = :final_or_pending,        -- 'delivered' on 2xx; 'failed' after the 4th failed send
       next_attempt_at = :next_or_null             -- :now + backoff[earlier failures], from 0, or NULL when final
 WHERE id = :evt AND next_attempt_at = :lease_until;
-- 0 rows: another run took the event after the lease ended → ROLLBACK, record nothing
INSERT INTO stripe_mock.webhook_delivery
VALUES (:uuidv7, :evt, :try_number, :attempted_at, :reply_status, :failure);
COMMIT;
```

- **One event per claim (review D2).** The lease covers one send, so "longer than the HTTP timeout" is enough. A batch would need a lease as long as all its sends. Local volumes are small, so one at a time costs nothing that a test can see. How the loop runs is in [`lld.md`, 10.1](lld.md#101-webhooksender-com-121).
- **The lease check in step 3.** The `UPDATE` matches only if `next_attempt_at` still equals this run's `:lease_until`. If the send took longer than the lease and another run claimed the event, this run records nothing, so two runs never write the same `try_number`.
- `:try_number` is the count of existing `webhook_delivery` rows for the event, plus 1. If the app stops during step 2, the lease ends and the event is sent again. Delivery is "at least once", as with real Stripe.

### 6.6 Fault rule match (COM-119)

```sql
WITH next_rule AS (
    SELECT id FROM stripe_mock.fault_rule
     WHERE scenario = :label AND operation = :operation AND remaining > 0
     ORDER BY created_at, id
     LIMIT 1
     FOR UPDATE)
UPDATE stripe_mock.fault_rule r
   SET remaining = remaining - 1
  FROM next_rule n
 WHERE r.id = n.id
RETURNING r.*;
```

**In the code:** HQL has no `UPDATE … RETURNING`. So `FaultRuleService.useOldest` runs the `SELECT … FOR NO KEY UPDATE` and the `UPDATE` as two statements in one short transaction (COM-154). The row lock gives the same result.

The lock finds the oldest matching rule and uses it once. Two concurrent calls cannot both use the last `remaining`: the second waits for the row lock, then sees `remaining = 0` and takes the next matching rule, if there is one.

### 6.7 Startup: remove claims left by a stop

```sql
DELETE FROM stripe_mock.idempotency_record WHERE response_status IS NULL;
```

This is safe: a claim with no reply proves that 6.2 did not commit, because the reply commits only with the work. It assumes **one stripe-mock process per database**, which is true for `local`, `test` and the test image (DEC-007 decisions 3 and 23).

### 6.8 Copies sent (COM-119)

```sql
SELECT max(try_number) - min(try_number) FILTER (WHERE reply_status BETWEEN 200 AND 299) AS copies_sent
  FROM stripe_mock.webhook_delivery
 WHERE event_id = :event_id;
```

`NULL` means no `2xx` yet, so a failure is a normal failed try. From the first `2xx`, each later row is a copy. The subtraction is correct, because `try_number` has no gaps: the sender counts the rows while it holds the lock on the event.

### 6.9 Journal read (COM-119)

Six reads in one read-only `REPEATABLE READ` transaction, so that all parts show the same moment.

```sql
-- call entries
SELECT * FROM stripe_mock.journal_entry WHERE scenario_label = :label ORDER BY occurred_at, id;

-- delivery entries
SELECT d.attempted_at, e.id, e.type, d.try_number, d.reply_status, d.failure, p.rule_id
  FROM stripe_mock.event e
  JOIN stripe_mock.webhook_delivery d ON d.event_id = e.id
  LEFT JOIN stripe_mock.event_delivery_plan p ON p.event_id = e.id
 WHERE e.scenario_label = :label ORDER BY d.attempted_at, d.id;

-- drop entries
SELECT p.planned_at, e.id, e.type, p.rule_id
  FROM stripe_mock.event e
  JOIN stripe_mock.event_delivery_plan p ON p.event_id = e.id
 WHERE e.scenario_label = :label AND e.delivery_status = 'dropped' ORDER BY p.planned_at, e.id;

-- objects
SELECT id, status FROM stripe_mock.payment_intent WHERE scenario_label = :label ORDER BY created_at, id;

SELECT ch.id, ch.payment_intent_id, ch.status
  FROM stripe_mock.charge ch JOIN stripe_mock.payment_intent pi ON pi.id = ch.payment_intent_id
 WHERE pi.scenario_label = :label ORDER BY ch.created_at, ch.id;

SELECT r.id, ch.payment_intent_id, r.status
  FROM stripe_mock.refund r JOIN stripe_mock.charge ch ON ch.id = r.charge_id
 WHERE r.scenario_label = :label ORDER BY r.created_at, r.id;
```

The code merges the three lists of entries by time, then by ID.

**In the code (COM-155):** the reads are HQL in `JournalEntries`. The plan table and the drop entries come with slice 119-4. Until then, the code runs five of the six reads, and `faultRuleId` of a delivery is `null`.

## 7. Retention and cleanup

| Table | Kept for | Cleanup |
|---|---|---|
| `idempotency_record` | `stripe-mock.idempotency.retention` (default 24 h, DEC-007 decision 13) | Bounded batch, below; also `DELETE /_control/idempotency-keys/{key}` (COM-119) |
| All other tables | Until `./dev-order-service reset` drops the database | None. It is local test data, and tests read it (C10). |

```sql
DELETE FROM stripe_mock.idempotency_record
 WHERE (api_key_hash, idempotency_key) IN (
       SELECT api_key_hash, idempotency_key FROM stripe_mock.idempotency_record
        WHERE created_at < :now - :retention
        ORDER BY created_at LIMIT 500);
```

Run it until a batch is not full. After the delete, a retry with an old key runs as a new call, as on real Stripe.

## 8. Migrations

The database starts empty. One Flyway history covers the schema. Migrations never change after they run outside an ephemeral database (coding standard 6.4). The names are a suggestion; the content per ticket is fixed. The table shows the committed files of COM-116, so the later numbers moved up by one (amended 2026-12-30, COM-147).

| Ticket | Migration | Content |
|---|---|---|
| COM-136 | — | Flyway configured, no tables (grilling Q19) |
| COM-116 | `V001__create_payment_objects.sql` | `payment_intent` |
| COM-116 | `V002__create_idempotency_record.sql` | `idempotency_record`, its index |
| COM-116 | `V003__create_charge_and_event.sql` | `charge`, its indexes, the latest-charge foreign key, `event` (no delivery columns) |
| COM-116 | `V004__create_refund.sql` | `refund`, its indexes |
| COM-121 | `V005__add_webhook_delivery.sql` | `event` delivery columns, `event_due`, `webhook_delivery`. Then `UPDATE event SET delivery_status = 'delivered', next_attempt_at = NULL`, so events written before COM-121 are not all sent at its first start |
| COM-119 | `V006__create_fault_rule.sql` | `fault_rule`, `fault_rule_match` |
| COM-119 | `V007__create_journal_entry.sql` | `journal_entry`, its index, `event_scenario`, `payment_intent_scenario`, `refund_scenario` |
| COM-119 | `V008__create_event_delivery_plan.sql` | `event_delivery_plan`, and the status `dropped` on `event` |

## 9. Choices made in COM-113

The product owner confirmed each choice in the COM-113 schema session on 2026-12-21.

| # | Point | Answer |
|---|---|---|
| C1 | How to store Stripe objects | Typed columns for simple fields; `metadata` as `jsonb`; nested reply objects built in code (section 3). The event body and the saved reply are exact `text`. |
| C2 | `latest_charge` | Stored, with a two-column foreign key that proves the charge belongs to the intent |
| C3 | Charge columns | One row per confirm that reaches a card; `payment_method` decides refund behaviour; decline codes on the charge |
| C4 | Refund total limit | Code under `FOR UPDATE` on the charge; no trigger |
| C5 | Idempotency lock | A committed claim row; the reply is saved in the processing transaction; startup deletes leftover claims; key scoped by the API key's SHA-256 |
| C6 | Scenario label | Stored in phase 1: generated on `payment_intent`, set at create on `refund`, copied on `event` |
| C7 | Webhook sender claim | Lease on `event.next_attempt_at`; the HTTP call runs with no open transaction |
| C8 | Refund timers | `refund.auto_change_at`; the next state comes from the current state |
| C9 | Phase 2 state | Added by COM-119 migrations only; `try_number` counts every send of an event. Since COM-153 the webhook plan has its own table |
| C10 | Schema name and retention | Schema `stripe_mock`; only `idempotency_record` is cleaned up |
| C11 | Journal keys | UUIDv7 IDs; `fault_rule_id` with no foreign key |

## 10. Open points

1. ~~`last_payment_error` on a canceled intent after a decline.~~ Closed on 2026-12-21: Stripe test mode returned `null` after the cancel ([`observed-behaviour.md`](../spikes/stripe/observed-behaviour.md#added-checks-com-113-2026-12-21)). Section 3 says so.
2. ~~Provisional `event` columns for the delivery plan.~~ Closed on 2027-01-01 (COM-153): the table `event_delivery_plan` (section 2.3).
3. ~~`request_hash` parameter order.~~ Closed: [`api.md`](api.md), section 2.5. How Spring binds the form body is in `lld.md`.

## 11. Verification on PostgreSQL 18.4

On 2026-12-21, the DDL in section 2 ran in a `postgres:18.4` container, in migration order. Then a test script ran good rows and 30 bad rows. Each bad row was refused by the named rule:

| Area | Refused as expected |
|---|---|
| `payment_intent` | a latest charge of another intent (foreign key); `succeeded` with no charge; `canceled` with no time; a reason without `canceled`; array `metadata`; a write to `scenario_label`; upper-case currency; a bad ID |
| `charge` | a second `succeeded` charge for one intent; `failed` with no code; a decline code on a success |
| `refund` | `pending` with no time; `failed` with a time; `failed` with no `txn_`; `succeeded` with `pending_reason` |
| `idempotency_record` | a bad request ID; a second claim of one key; a status with no body |
| `event`, `webhook_delivery` | `delivered` that is still due; a repeated try number; a reply and a failure together |
| `fault_rule` | webhook `delay` with a phase; `/v1` `delay` with no phase; `error` on a webhook; `500` with a code; `429` with a code; `drop` on `/v1`; `remaining > times`; `remaining < 0` |
| `journal_entry` | a replay with no key |

Also checked:
- `scenario_label` gave `O-42`, `F06:run-7` (both keys sent) and `NULL` (no keys).
- `ON CONFLICT DO NOTHING` on an existing claim inserted nothing.
- `DELETE` of a scenario's rules kept its journal rows.
- `EXPLAIN` used `fault_rule_match` (with `LockRows`) for 6.6, `event_due` for 6.5, `refund_due` for 6.4, `refund_charge` for the refund total, and `charge_intent_and_id` with `refund_charge` for the refund list. That list plan was for the earlier design with a join. Since COM-147, the list reads the intent, its latest charge and then the refunds, and was not checked again with `EXPLAIN`.

**Added on 2027-01-01 (COM-153).** The migrations `V001` to `V005` and then the COM-119 tables of section 2.3 ran in a `postgres:18.4` container:
- `event_delivery_plan` refused a `duplicate` with no count, a count with no `duplicate`, and a rule with no action.
- The query of 6.8 gave `NULL`, 0, 1, 2 after the replies `500`, `200`, `500`, `200`.
- The delivery and drop reads of 6.9 gave the expected rows. The charge and refund reads ran on empty tables only.
- Two calls at the same moment, with two rules of one use each: the first used the older rule, and the second used the next one.
