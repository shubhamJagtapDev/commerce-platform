# Discussion record: COM-113 stripe-mock schema, API and flows

> **Dates:** 2026-12-21 (phase plan, schema round, API round, flows), 2026-12-22 (review, decisions D1 to D5, control contract)
> **Ticket:** [COM-113](https://shubhamjagtap.atlassian.net/browse/COM-113). Related: [COM-136](https://shubhamjagtap.atlassian.net/browse/COM-136), [COM-116](https://shubhamjagtap.atlassian.net/browse/COM-116), [COM-121](https://shubhamjagtap.atlassian.net/browse/COM-121), [COM-119](https://shubhamjagtap.atlassian.net/browse/COM-119), [COM-137](https://shubhamjagtap.atlassian.net/browse/COM-137), [COM-124](https://shubhamjagtap.atlassian.net/browse/COM-124), [COM-133](https://shubhamjagtap.atlassian.net/browse/COM-133)
> **Output:** [`stripe-mock/schema.md`](../stripe-mock/schema.md), [`stripe-mock/api.md`](../stripe-mock/api.md), [`stripe-mock/flows.md`](../stripe-mock/flows.md), [`contracts/openapi/stripe-mock-control-v1.yaml`](../../../../contracts/openapi/stripe-mock-control-v1.yaml); amendments to [ORD-I1-DEC-007](../decisions/ORD-I1-DEC-007-stripe-mock.md) and to [`spikes/stripe/observed-behaviour.md`](../spikes/stripe/observed-behaviour.md)
> **Format:** grilling in rounds. At the product owner's request, each question had background, a worked example, the options, and a recommendation that says why it is better. The product owner answered by number.

This record says what was decided and why. A reader must be able to defend each decision from this file alone.

**IDs.** Schema questions Q1 to Q11 became choices **C1 to C11** ([`schema.md`, section 9](../stripe-mock/schema.md#9-choices-made-in-com-113)). API questions Q1 to Q10 became choices **A1 to A12** ([`api.md`, section 7](../stripe-mock/api.md#7-choices-made-in-com-113)). Review decisions are **D1 to D5**. Planning questions are **P1 to P21** here (the session called them Q1 to Q21). Decision numbers ("decision 19") refer to ORD-I1-DEC-007. F-numbers refer to [`fault-testing.md`](../fault-testing.md).

**State of this record.** It reflects the documents as committed on branch `docs/COM-113-stripe-mock-design` at `f13de00`. A parallel LLD session changes the same documents. That session recorded its changes in [section 24](#24-amendments-after-this-record) on 2026-12-22 and 2026-12-23. Where a section below differs from a row there, the row is correct. A section with such a change has an **Amended** note.

## Contents

1. [Decision summary](#1-decision-summary)
2. [Principles that recur](#2-principles-that-recur)
3. [How the session ran](#3-how-the-session-ran)
4. [Phases, owners and the document set (P1 to P21)](#4-phases-owners-and-the-document-set-p1-to-p21)
5. [How Stripe objects are stored (C1, A6)](#5-how-stripe-objects-are-stored-c1-a6)
6. [The latest charge link (C2)](#6-the-latest-charge-link-c2)
7. [What a charge stores (C3)](#7-what-a-charge-stores-c3)
8. [The refund total and the refund create checks (C4)](#8-the-refund-total-and-the-refund-create-checks-c4)
9. [The idempotency key lock (C5, A4, D3)](#9-the-idempotency-key-lock-c5-a4-d3)
10. [The scenario label (C6)](#10-the-scenario-label-c6)
11. [The webhook sender (C7, D2) and the delivery-plan hook](#11-the-webhook-sender-c7-d2-and-the-delivery-plan-hook)
12. [Refund timers (C8)](#12-refund-timers-c8)
13. [Phase 2 columns and the send counter (C9)](#13-phase-2-columns-and-the-send-counter-c9)
14. [Schema name and retention (C10)](#14-schema-name-and-retention-c10)
15. [The journal (C11, A10, A12, D5)](#15-the-journal-c11-a10-a12-d5)
16. [How strict `/v1` is (A1, A2, A3, A11)](#16-how-strict-v1-is-a1-a2-a3-a11)
17. [The refund list (A7)](#17-the-refund-list-a7)
18. [Control API endpoints, errors and contract (A8, A9, D4)](#18-control-api-endpoints-errors-and-contract-a8-a9-d4)
19. [The decline gap in the order service (D1, COM-137)](#19-the-decline-gap-in-the-order-service-d1-com-137)
20. [The review method](#20-the-review-method)
21. [Corrections](#21-corrections)
22. [Deferred](#22-deferred)
23. [Unverified facts](#23-unverified-facts)
24. [Amendments after this record](#24-amendments-after-this-record)
25. [Reading list](#25-reading-list)

## 1. Decision summary

| # | Decision | One-line justification |
|---|---|---|
| P1–P21 | Design phase (COM-113) → scaffold (COM-136, Claude) → phase 1 (COM-116, COM-121: the product owner codes, Claude writes tests first) → phase 2 (COM-119: Claude codes) | The product owner learns by building the core; faults plug in later behind two hooks |
| Docs | Five documents in `stripe-mock/`: `schema.md` → `api.md` → `flows.md` → `lld.md` → `spec.md`; a control YAML; no `/v1` YAML | Each document has one job; `lld.md` holds all coding design; DEC-007 decision 7 stays closed |
| C1 | Typed columns for simple fields; `metadata` as `jsonb`; nested reply objects built in code; event body and saved reply as exact `text` | Each fact is stored once and the database can check it; replayed bytes never change |
| C2 | `payment_intent.latest_charge_id` with a two-column foreign key to `charge (payment_intent_id, id)` | The database refuses a latest charge of another intent |
| C3 | One `charge` row per confirm that reaches a card, with `payment_method` and the decline codes | The card decides refund behaviour, and each charge can use a different card |
| C4 | Refund total checked in code under `FOR UPDATE` on the charge; no trigger | Stripe's reply comes from code anyway; a test tool needs one guard, tested by a race test |
| C5 | A committed claim row; the reply is saved in the processing transaction; startup deletes claims with no reply | Instant `409`, short transactions, crash-safe |
| C6 | Label stored in phase 1: generated on `payment_intent`, set at create on `refund`, copied to `event` | Phase 2 matches rules with `WHERE scenario_label = ?`; one definition of the rule |
| C7, D2 | Sender lease on `event.next_attempt_at`; one event per claim; the result is recorded only if the lease still holds | No transaction over HTTP; restart-safe; no double write of one try |
| C8 | `refund.auto_change_at`; the next state comes from the current state | Restart-safe timer with one column |
| C9 | Phase 2 columns only in COM-119 migrations; `try_number` counts every send | Phase 1 tables hold only what phase 1 uses |
| C10 | Schema `stripe_mock`; only `idempotency_record` is cleaned up | Matches the order service; test data stays for tests to read |
| C11 | UUIDv7 journal IDs; `fault_rule_id` with no foreign key | The journal still names a rule after its scenario is deleted |
| A1 | Unknown parameter → `400 parameter_unknown` | A client bug shows up in tests, as on Stripe |
| A2 | Valid Stripe feature that stripe-mock lacks → `400`, no `code`, message names stripe-mock | Honest reply; the order service treats it as a refusal |
| A3 | A `pm_` value not in the list → `400 resource_missing` (changed from `404` after the review) | The list is the complete set; a typo is not a success |
| A4, D3 | New `Request-Id` on every reply; a replay adds `Original-Request` | Stripe's recorded traffic shows this |
| A5 | Refund of an intent with no successful charge → `400`, no code, Stripe's exact message | Seen in test mode on 2026-12-21 |
| A6 | `last_payment_error` is `null` after a cancel | Seen in test mode; the first recommendation was wrong |
| A7 | Refund list: `payment_intent` and `limit` only, no cursors | No test has more than 10 refunds for one intent |
| A8, D4 | Keep `DELETE /_control/scenarios/{scenario}`; remove `DELETE /_control/faults?scenario=`; add `DELETE /_control/faults/{id}` | One way to delete a scenario; F12 needs to delete one rule |
| A9 | Control problems: `invalid-request`, `fault-rule-not-found`, `refund-not-found`, `refund-not-pending`, `internal-error`; deletes and the journal never `404` for "nothing there" | Repository problem style; "nothing happened" is a valid answer |
| A10 | Journal `entries` is one list, `kind` = `call`, `delivery` or `drop` | A test checks order without a merge; a drop must be provable |
| A12, D5 | Journal `objects`: the scenario's intents, charges and refunds with status | Tests count "exactly 1 charge" directly |
| D1 | A `canceled` intent is always `NOT_CHARGED` in the order service (COM-137) | Real Stripe clears the decline on cancel, so the decline branch never runs |
| Persistence | JPA and Hibernate only (amended: no native SQL, [row 1](#24-amendments-after-this-record)) | HQL, Hibernate's own query language, supports both special statements |
| Contract | Rule body is a `oneOf` of five shapes; new violation code `NOT_ALLOWED`; spent rules listed; key delete covers every API key | The contract refuses the same bodies as `fault_rule_action_shape` |

## 2. Principles that recur

| Principle | Where it decided something |
|---|---|
| **Copy real Stripe, and prove it.** The product owner: "first verify the real behaviors for each in the test mode of Stripe so that our API doc is accurate and based on the observed results." Each reply is tagged seen, doc or mock | A3, A5, A6, D3, refund create checks (section 8) |
| **The database refuses bad rows; code gives the Stripe reply.** Check constraints guard each row; code guards rules across rows when the reply must be Stripe-shaped | C2, C3, C4, C6, `fault_rule_action_shape` |
| **One source of truth.** A fact stored once, other values built from it | C1 (`last_payment_error` from the charge), C6 (one label rule) |
| **No transaction stays open over a wait or an HTTP call** (coding standard 6.3) | C5, C7, D2 |
| **Restart safety comes from the database, not memory** | C5 startup cleanup, C7 lease, C8 timer |
| **Phase 1 holds only what phase 1 uses; phase 2 plugs in at two hooks** | P3, C9, provisional event columns |
| **Design fixes guarantees; `lld.md` fixes the code.** The product owner: the LLD "includes all the combined coding details required to build the thing, and it feeds from the API flows and schema." | Form binding, timers, persistence, threads |
| **Simple beats fast for a local test tool** | C4 (no trigger), D2 (one event at a time), A7 (no cursors) |

## 3. How the session ran

```mermaid
flowchart LR
    P["Planning grill<br/>P1–P21"] --> S["Schema round<br/>Q1–Q11 → C1–C11"]
    S --> DDL["DDL run on<br/>PostgreSQL 18.4"]
    DDL --> A["API round<br/>Q1–Q10 → A1–A11"]
    A --> SB1["Stripe test mode:<br/>A5, A6"]
    SB1 --> F["flows.md"]
    F --> R["Two parallel<br/>reviewers"]
    R --> SB2["Stripe test mode:<br/>review claims"]
    SB2 --> D["D1–D5"]
    D --> Y["Control YAML"]
```

- The product owner asked for more context in the schema round: "Give me a detailed context for each question you have, with a work example, clear explanations what you're recommending, how it makes it better, and the options." Every later question used that format.
- Follow-up questions from the product owner, each answered in this record: form encoding and Spring (section 5), how `last_payment_error` is built and its trade-offs (section 5), why option A for the key lock (section 9), who changes a refund and whether its events are parallel (section 12), which parameters are body fields (section 16), "limit-based pagination" (section 17), parallel sends with WebClient (section 11), the parity of `latest_charge` (section 19), what the delivery-plan hook is (section 11).
- Every DDL change ran on `postgres:18.4`. The last run refused 30 of 30 bad rows ([`schema.md`, section 11](../stripe-mock/schema.md#11-verification-on-postgresql-184)).
- Jira changes went through the `jira-ticket-editor` sub-agent after the product owner agreed each one.

## 4. Phases, owners and the document set (P1 to P21)

> **Amended:** both statements that this section calls "native query" work in HQL, Hibernate's own query language. Standard JPQL cannot express them, but HQL can, so no `nativeQuery = true` is needed ([row 1](#24-amendments-after-this-record)).

**Problem.** COM-113 was one implementation spec. The product owner wanted to build the core of stripe-mock personally and have Claude add faults later: "Build the core set of Stripe APIs with minimal testing… In later phases, we can add the fault-testing rule engine, the control API." The plan must keep phase 2 from rewriting phase 1 code.

**Forces.** Faults need positions inside the idempotency flow (`delay before_processing` holds the key; `error 500` is saved for the key). COM-121's fault actions read `fault_rule`, which COM-119 creates. Failing tests cannot merge to `main`.

**Options.**

| Option | How it works | Gains | Costs | Verdict |
|---|---|---|---|---|
| Phases with two named hooks (P3) | Phase 1 calls a `/v1` hook and a delivery-plan hook that do nothing | Phase 2 adds code only behind the hooks | Hooks must be designed now | **Chosen** |
| Phases with no hooks | Phase 2 changes phase 1 code where needed | Less design now | Phase 2 restructures the idempotency code | Rejected |
| One phase, Claude codes all | The 2026-12-18 decision | Fast | The product owner does not learn the core | Rejected by the product owner |
| Design in one spec file | One `stripe-mock-spec.md` | One file | Mixes tables, wire format, flows and code | Rejected (P12, P4 answer) |

**Decision.**
- Refunds and their timers are in phase 1; `settle` is in phase 2 (P1). The test image and SDK time measurement are in phase 2 (P2).
- Claude writes black-box `stripe-java` tests first, on the product owner's branch (P5, P21). On a failure, Claude reports and changes nothing without approval (P8). In phase 2, Claude changes phase 1 code only at the hooks (P9).
- "Minimal testing" removes only fault, journal and control tests from phase 1 (P6). Two tests may use the `event` table: "uncommitted event never sent" and "sent after restart" (P7).
- The product owner added a design phase before phase 1 (P4 answer). Folder `docs/architecture/order-processing/stripe-mock/` (P12). No `/v1` YAML (P13). The control YAML is written now at `contracts/openapi/stripe-mock-control-v1.yaml`, so `scripts/verify-contracts.sh` covers it (P14). One docs PR (P15).
- The project setup became its own ticket, COM-136, coded by Claude (P16 answer, P18). The product owner writes the migrations (P19) and the hook interfaces (P20).
- On 2026-12-21 the product owner added `lld.md`. It holds all coding design: class and package layout, start-up, request reading, reply building, error mapping, background jobs, Spring mechanisms, threads and persistence. The product owner writes it with Claude in a dedicated session.
- Persistence: "I was thinking of solely using JPA or Hibernate." Agreed for `lld.md`, with native SQL for two statements (table below).

| `schema.md` statement | JPA and Hibernate |
|---|---|
| `SELECT … FOR UPDATE` | `@Lock(PESSIMISTIC_WRITE)` |
| `FOR UPDATE SKIP LOCKED` | `@Lock(PESSIMISTIC_WRITE)` with lock timeout hint `-2` |
| `metadata jsonb` | `@JdbcTypeCode(SqlTypes.JSON)` on `Map<String, String>` |
| Generated `scenario_label` | read-only mapping with `@Generated` |
| Key claim `ON CONFLICT DO NOTHING` | **native query**: JPQL has no such clause, and catching the duplicate-key error marks the transaction for rollback |
| Retention batch delete | **native query**: JPQL has no `LIMIT` in a subquery |

**Accepted cost.** The design phase delays coding by a few days. The hooks fix two interfaces before any code exists.

**Reviewer questions.**
- *Why not let phase 2 change phase 1 code freely?* Because the owner of phase 1 code is the product owner, and the hooks make the phase 2 change small and reviewable.
- *How do red tests reach `main`?* They do not. Tests are the first commit on the ticket branch; one PR merges tests and code together (P21).
- *Why is the persistence choice not in `schema.md`?* `schema.md` fixes tables and SQL behaviour. How code produces that SQL is coding design, so it is in `lld.md`.

**Links.** DEC-007 decisions 7 and 18; COM-113, COM-136, COM-116, COM-121, COM-119.

## 5. How Stripe objects are stored (C1, A6)

> **Amended:** form fields are read by our own `StripeForm` class, not by Spring data binding ([row 2](#24-amendments-after-this-record)).

**Problem.** A Stripe object has simple fields (`amount`, `status`) and nested ones (`metadata`, `last_payment_error`, `next_action`). Some bytes must never change: a retry sends the same event, and a replay sends the exact first reply.

**Forces.** The database should check what it can. A stored copy of a nested value can disagree with its source. `jsonb` changes key order and spacing.

**Options.**

| Option | How it works | Gains | Costs | Verdict |
|---|---|---|---|---|
| A: typed columns, `metadata` `jsonb`, nested objects built in code | One column per fact; `last_payment_error` built from the failed latest charge; `next_action` built from `status = requires_action` | Each fact stored once; checks possible | One join per intent reply | **Chosen** |
| B: whole reply in one `jsonb` | Store the reply JSON | Less code | No checks; a state change edits JSON | Rejected |
| C: every nested field as columns | Columns for `last_payment_error` too | No build step | The decline code is on both intent and charge | Rejected |
| `jsonb` for event body and saved reply | — | Queryable | Key order and spacing change, so bytes differ | Rejected: use `text` |

**Decision.** Option A. "Simple columns" means typed columns, not text: `amount bigint > 0`, `currency char(3) ^[a-z]{3}$`, `status` with 4 values, `canceled_at` only when canceled. Reply fields with no column: `object`, `livemode`, `amount_received`, `last_payment_error`, `next_action`.

**How `last_payment_error` is built** (the product owner asked: "Do we need to generate it in the application code itself for a particular API response?" Yes):

| Intent `status` | Latest charge | `last_payment_error` |
|---|---|---|
| `requires_payment_method` | `failed` | built from the charge: `type: card_error`, `code` = `failure_code`, `decline_code`, `charge` = ID, fixed message per code |
| `requires_payment_method` | none | `null` |
| `succeeded` | `succeeded` | `null` |
| `requires_action` | any | `null` |
| `canceled` | any | `null` (A6, seen) |

**Trade-offs given to the product owner.**

| | A: build in code | B: store `last_payment_error` |
|---|---|---|
| Source of truth | the charge only | charge and intent; they can disagree |
| Decline, then success | becomes `null` by itself | code must clear it; forgetting is a bug |
| Database checks | possible on charge columns | none inside JSON |
| Read cost | one join | none |
| Old replies | unaffected (saved bytes) | unaffected |

**Form encoding (follow-up).** The product owner asked: "the main data that will be sent by the Stripe SDK will be form-encoded… does Spring already have some kind of library that does this transformation?" `stripe-java` sends `application/x-www-form-urlencoded` with bracket keys:

```
amount=129900&currency=inr
&automatic_payment_methods[enabled]=true
&automatic_payment_methods[allow_redirects]=never
&metadata[order_id]=O-42
```

Spring data binding fills a record through its constructor (Spring 6.1+), reads `metadata[order_id]` into `Map<String, String> metadata`, and `@BindParam` maps snake_case names. Hibernate saves the map to `jsonb` with `@JdbcTypeCode(SqlTypes.JSON)`. Fallback: read `MultiValueMap<String, String>` and split bracket keys (about 20 lines). The binding is unproven for snake_case nested keys in Spring Boot 4.1, so a binding test belongs in COM-136. The how goes in `lld.md`; `api.md` describes only the wire format.

**Worked example.** `pi_A` declined once: `status = requires_payment_method`, `latest_charge = ch_1` (failed, `card_declined`, `generic_decline`). The reply builder joins `ch_1` and returns the error. After a second confirm with `pm_card_visa`, `latest_charge = ch_2` (succeeded), so `last_payment_error` is `null` with no extra write.

**Accepted cost.** One join on every intent reply, and the rule lives in code.

**Reviewer questions.**
- *Why `text` for the saved reply?* Stripe replays the exact first reply; `jsonb` would reorder keys.
- *What if the build rule is wrong?* Every reply is wrong in the same way, so one test finds it. Saved replays are not affected.
- *Why is `null` right after a cancel?* Stripe test mode returned `null` in the cancel reply and on retrieve (2026-12-21).

**Links.** `schema.md` sections 2.1 and 3; `api.md` A6; [`observed-behaviour.md`, added checks](../spikes/stripe/observed-behaviour.md).

## 6. The latest charge link (C2)

**Problem.** `latest_charge` names the newest charge of an intent. One intent can have several charges (declines, then one success).

**Options.**

| Option | How it works | Gains | Costs | Verdict |
|---|---|---|---|---|
| A: store with two-column FK | `(id, latest_charge_id)` → `charge (payment_intent_id, id)` | Database refuses a charge of another intent; read is one join | Insert charge, then update intent, in one transaction | **Chosen** |
| B: find newest at read time | order by `created_at` | No column | Extra query per read; random IDs do not sort by time; no rule stops a wrong link | Rejected |

**Worked example.**

| charge | payment_intent_id | status |
|---|---|---|
| `ch_1` | `pi_A` | failed |
| `ch_2` | `pi_A` | succeeded |
| `ch_9` | `pi_B` | succeeded |

`pi_A.latest_charge` must be `ch_2`. The FK refuses `pi_A → ch_9`. The DDL test proved it.

**Accepted cost.** A fixed write order.

**Reviewer questions.**
- *Does the FK block a `NULL` latest charge?* No. `MATCH SIMPLE` skips a row with a `NULL` column; the reviewer confirmed it.
- *Why not trust code?* A one-line FK removes a class of bugs.

**Links.** `schema.md` 2.1.

## 7. What a charge stores (C3)

**Problem.** DEC-007 has an internal `charge` table and no `/v1/charges`. Its columns must support refund behaviour.

**Options.**

| Option | How it works | Verdict |
|---|---|---|
| A: `id`, `payment_intent_id`, `amount`, `currency`, `status`, `payment_method`, `failure_code`, `decline_code`, `created_at` | `payment_method` on the charge | **Chosen** |
| B: `payment_method` on the intent | — | Rejected: wrong after a decline and a new confirm with another card |

**Decision.** Option A. A check allows failure columns only when `status = failed`. A partial unique index `charge_one_success_per_intent` refuses a second `succeeded` charge (Claude added it; the product owner accepted it at review).

**Worked example.**

| Confirm with | Charge | Refund later |
|---|---|---|
| `pm_card_visa` | succeeded | succeeded |
| `pm_card_refundFail` | succeeded | succeeded, then failed 10 s later |
| `pm_card_pendingRefund` | succeeded | pending, then succeeded (doc) |
| `pm_card_chargeDeclined` | failed, `card_declined`, `generic_decline` | not allowed |
| `pm_card_authenticationRequired` | **no charge**; intent `requires_action` (seen) | — |

**Accepted cost.** None of note.

**Reviewer questions.**
- *Why does `requires_action` make no charge?* The spike saw no charge for it.
- *Why the one-success index?* An intent can succeed once; the database should refuse a second success.

**Links.** `schema.md` 2.1; `api.md` section 4.

## 8. The refund total and the refund create checks (C4)

> **Amended:** an unknown intent gives `404`, the "no successful charge" error is not saved, and there is no refund minimum ([rows 3 to 5](#24-amendments-after-this-record)). The sentence "Checks 1 to 3 are not saved" is now "Checks 1 to 4".

**Problem.** Refunds of a charge (`pending` + `succeeded`) must not add up to more than the charge. Two concurrent refunds can both pass a naive check.

**Worked example (the race).** Charge `ch_2` is 1000; two refunds of 600 with different keys:

```
Call 1: reads refunded = 0 → 600 ≤ 1000 → insert
Call 2: reads refunded = 0 → 600 ≤ 1000 → insert     ← total 1200, wrong
```

With `SELECT … FROM charge WHERE id = ? FOR UPDATE`, call 2 waits, then reads 600 and refuses.

**Options.**

| Option | How it works | Gains | Costs | Verdict |
|---|---|---|---|---|
| A: code under a row lock | lock the charge, sum, compare | One code path; Stripe reply comes from code anyway | A missing lock is a bug | **Chosen** |
| B: A plus a trigger (like order-service M10) | PL/pgSQL guard | Database refuses even if code forgets | Product owner writes PL/pgSQL and its error mapping | Rejected |

**Decision.** Option A. A phase 1 black-box test of two concurrent refunds catches a missing lock.

**Refund create checks, after test mode (2026-12-22).** The review questioned the first table; the sandbox settled it:

| Case | Real Stripe | First draft |
|---|---|---|
| Unknown intent | `resource_missing`, `param: id` | `param: payment_intent` |
| Amount > what is left (3000 left, 4000 asked) | **no** code, `param: amount`, "Refund amount (₹40.00) is greater than unrefunded amount on charge (₹30.00)" | `charge_already_refunded` |
| Nothing left | `charge_already_refunded`, "Charge ch_… has already been refunded." | correct |
| 1 minor unit | `amount_too_small`, "Refund amount must be at least ₹0.93." | not covered |
| Intent with no successful charge (A5) | `invalid_request_error`, no code, "This PaymentIntent (pi_…) does not have a successful charge to refund." | guessed, same text |

Checks 1 to 3 are not saved for the key (no claim, or the claim is deleted). The later checks run under the lock and are saved.

**Accepted cost.** The database alone does not guard the total.

**Reviewer questions.**
- *Is READ COMMITTED enough?* Yes, under `FOR UPDATE` on the charge; the reviewer checked races with the timer and settle too.
- *Can the lock order deadlock?* No cycle: confirm locks pi → charge, refund locks charge → refund, timer and settle lock refund only.
- *Why is the A5 status `400`?* The CLI showed the body only; the status follows Stripe's error rules (section 23).

**Links.** `schema.md` 6.3; `api.md` 3.5, A5; `flows.md` flow 6.

## 9. The idempotency key lock (C5, A4, D3)

> **Amended:** a call saves or deletes only its own claim, by request ID; a key that is too long gives `idempotency_error` ([rows 6 and 7](#24-amendments-after-this-record)).

**Problem.** Stripe rules (decisions 10 to 13): the first call with a key runs; a second call while the first runs gets `409 idempotency_key_in_use`; a later call gets the saved reply. Phase 2 hook positions must work with the lock: a delay before processing, a delay after processing, and an error.

**Forces.** No open transaction over a wait (coding standard 6.3). A crash must not block a key forever. The F-tests expect `409` at once.

**Options.**

| Option | How it works | Gains | Costs | Verdict |
|---|---|---|---|---|
| A: committed claim | insert a row with no reply and commit; save the reply in the processing transaction | Instant `409`; short transactions; clear row states | A crash leaves a claim; fixed by a startup delete | **Chosen** |
| B: row in an open transaction | keep the insert open until the reply is saved | No leftover claims | Call 2 **waits** and then gets a replay, not `409`; breaks 6.3; `after_processing` still needs a commit first | Rejected |
| C: advisory lock | `pg_advisory_lock` on the key | No row | Holds a pool connection during a delay; hard to see when debugging | Rejected |

The product owner said "I still don't get why option A is better", so the worked timelines below were given.

**Worked example: option A (key `K1`).**

| Step | Who | SQL | Row after |
|---|---|---|---|
| 1 | Call 1 | `INSERT (K1, hashX, NULL, NULL)`, commit | claim |
| 2 | Call 1 | one transaction: lock `pi_A`, `succeeded`, insert `ch_2`, insert `evt_1`, `UPDATE … SET response_status = 200, response_body = …`, commit | 200, body |
| 3 | Call 1 | send reply | — |
| 4 | Retry `K1` | insert finds row; hash matches; reply exists | replay saved bytes |

`delay before_processing` 5 s: at 0 s the claim commits; at 2 s call 2 sees `response_status = NULL` and gets `409` at once; at 5 s call 1 processes.

App stops during step 2: PostgreSQL rolls back step 2; the claim stays; at startup, rows with `response_status = NULL` are deleted; a retry runs as new. The delete is safe because a claim with no reply proves step 2 did not commit. It needs one process per database.

**Worked example: option B fails.**

| Time | What happens |
|---|---|
| 0 s | Call 1 inserts, does not commit |
| 2 s | Call 2's insert **blocks** |
| 5 s | Call 1 commits; call 2 gets duplicate key, reads the reply → replay |

Call 2 gets a replay after 5 s instead of `409` at 2 s. That is not Stripe's behaviour.

```mermaid
stateDiagram-v2
    [*] --> Claimed: claim insert commits
    Claimed --> Saved: processing transaction commits the reply
    Claimed --> [*]: lookup 404/400 or fault 429/400/403 deletes the claim
    Claimed --> [*]: startup deletes claims with no reply
    Saved --> Saved: same key and body → replay
    Saved --> [*]: retention (24 h) or DELETE /_control/idempotency-keys/{key}
```

**Safety rules added after the review.**
- A claim that disappears between `ON CONFLICT DO NOTHING` and the read (another call deleted it) is claimed again.
- The saved-reply `UPDATE` must change exactly 1 row, else roll back. Case: `DELETE /_control/idempotency-keys/{key}` during a `delay before_processing`.
- A key outside 1 to 255 characters gets a Stripe-shaped `400` before the claim, not a constraint error.
- Fault `error 500` is saved for the key; fault `429`, `400`, `403` delete the claim.
- The key is scoped by `api_key_hash` (SHA-256), so the API key is not stored in plain text.

**`Request-Id` on a replay (A4, D3).** First decision (A4): send a `Request-Id` header and fill the event `request` field; a replay repeats the first `Request-Id`. The review found that Stripe was not seen to do this, and Stripe's recorded traffic shows `original-request` next to `request-id`. The product owner: "go with your recommendation because it is the way… the SDK is also maybe expecting the same thing." Now every reply has a new `Request-Id`, and a replay adds `Original-Request: <saved request_id>`. Timer events have `request: {id: null, idempotency_key: null}`.

**Accepted cost.** A startup delete that is safe only with one process per database. Each local run, test and image has its own database.

**Reviewer questions.**
- *Why not one transaction for claim and work?* It makes call 2 wait instead of getting `409`, and it holds a transaction over a delay.
- *What if two processes share a database?* The startup delete could remove a live claim. The design states one process per database.
- *Why must the `UPDATE` change exactly one row?* Otherwise a state change commits with no saved reply.

**Links.** DEC-007 decisions 10 to 13; `schema.md` 6.1, 6.2, 6.7; `api.md` 2.3 to 2.5; `flows.md` flow 5.

## 10. The scenario label (C6)

> **Amended:** the label is read before the claim, not only before the hook ([row 8](#24-amendments-after-this-record)).

**Problem.** Phase 2 rules match calls by a label that names one test run. Usually it is `metadata[order_id]`; stripe-mock's own tests use `metadata[scenario]`.

**Options.**

| Option | How it works | Gains | Costs | Verdict |
|---|---|---|---|---|
| A: store in phase 1 | generated `payment_intent.scenario_label = coalesce(metadata->>'scenario', metadata->>'order_id')`; refund label set at create; event label copied | One rule in PostgreSQL; plain `WHERE` in phase 2 | Phase 1 carries a column it does not read | **Chosen** |
| B: compute each time | — | No column | Refund calls need an extra lookup; journal parses event JSON | Rejected |
| C: add in phase 2 | migration fills old rows | Phase 1 smaller | Changes phase 1 tables later | Rejected |

A generated column reads only its own row, so it cannot do the refund fallback to its intent's label.

**Correction to the product owner's summary.** The product owner said the label depends on whether the call comes from the order service. It depends on which metadata key the create has:

| Metadata on create | `scenario_label` |
|---|---|
| `order_id=O-42` | `O-42` |
| `scenario=F06:run-7` | `F06:run-7` |
| both | `F06:run-7` (`scenario` wins) |
| neither | `NULL`: no rule can match (decision 19) |

**Label before the hook (review).** For confirm, retrieve, cancel and refund calls, the label is on a stored object, but the hook ran before the object load. Fix: a short read with no lock gets the label before the hook; an unknown ID has no label, so no rule matches, and the next step gives `resource_missing`.

**Worked example.** Create `pi_A` with `metadata[order_id]=O-42` → label `O-42`. A refund with no metadata takes `O-42`. Event `evt_7` (`refund.created`) copies `O-42`. `GET /_control/scenarios/O-42/journal` lists all of them.

**Accepted cost.** An extra read before the hook in phase 2.

**Reviewer questions.**
- *Can code set the label?* No. PostgreSQL computes it; the DDL test refused a write.
- *Why can two runs never share rules?* Each label is used by one run (decision 20).

**Links.** DEC-007 decisions 19, 20; `schema.md` 2.1; `flows.md` flows 11, 13.

## 11. The webhook sender (C7, D2) and the delivery-plan hook

> **Amended:** the lease is 15 s (the example below uses 30 s), and the hook is `DeliveryHook` with two methods, fixed in `lld.md` and not in `spec.md` ([rows 9 to 11](#24-amendments-after-this-record)).

**Problem.** An event row is written in the same transaction as its state change. A background sender must deliver it, survive a restart, and never send an uncommitted event.

**Options for the claim (C7).**

| Option | How it works | Gains | Costs | Verdict |
|---|---|---|---|---|
| A: lease | claim with `FOR UPDATE SKIP LOCKED`, move `next_attempt_at` forward, commit, send, record | No transaction over HTTP; restart-safe | One duplicate after a crash (Stripe also delivers at least once) | **Chosen** |
| B: hold the row lock during HTTP | — | No duplicate | Breaks 6.3; a slow receiver holds a connection | Rejected |
| C: in-memory queue after commit | — | Fast | Lost on restart | Rejected |

**Worked example.**

```
12:00:00  confirm commits pi_A=succeeded + evt_1 (pending, next_attempt_at=12:00:00)
12:00:01  sender claims evt_1: next_attempt_at = 12:00:31 (lease), commit
12:00:01  sender POSTs (no open transaction)
12:00:02  reply 200 → delivered, webhook_delivery try 1 = 200, commit
```

If the app stops at 12:00:01, the lease ends at 12:00:31 and the event is sent again.

**Batch or one at a time (D2).** The review found that a batch of 10 events with one lease can outlive the lease: event 10 starts about 90 s later with a 10 s timeout, an overlapping run claims it again, and both runs write the same `try_number`. The product owner asked about parallel sends: "can we send it in parallel using something like a web client, all at once, and have an acknowledgement for each sent event… or is it not required for our use case at all?"

| Option | How it works | Gains | Costs | Verdict |
|---|---|---|---|---|
| One at a time, `RestClient` | claim 1, send, record if the lease still holds | Simple, correct, easy to debug | Slower (local volumes are tiny) | **Chosen** |
| Batch with a long lease | lease ≥ batch × timeout + margin | Fewer claims | Long leases delay recovery | Rejected |
| WebClient `Flux.flatMap(send, concurrency)` | send N at once, record each in a short transaction | Parallel | Reactive code in a blocking MVC/JPA app; adds `spring-webflux`; record steps must leave reactive threads; harder errors and tests | Rejected: no test needs it |
| `RestClient` on virtual threads | one virtual thread per event | Parallel with blocking code | More moving parts | Left open for `lld.md` |

The product owner: "In that case, we can go with claiming one at a time… just use a normal REST client… claim one, then send one, then record one."

```mermaid
sequenceDiagram
    participant S as Sender
    participant DB as PostgreSQL
    participant OS as Order service
    S->>DB: claim 1 due event FOR UPDATE SKIP LOCKED,<br/>next_attempt_at = lease_until, commit
    S->>OS: POST /webhooks/stripe (signed), no transaction
    OS-->>S: reply or timeout
    S->>DB: record only if next_attempt_at = lease_until:<br/>webhook_delivery row; delivered or next retry
```

**Other review fixes.**
- A new event sets `next_attempt_at = :now` from the application clock, the clock tests control. `DEFAULT now()` stays only for the migration.
- Migration V4 marks old events `delivered`, so the first COM-121 start does not send every old event.
- The retry limit counts failed sends before the first 2xx, not `try_number`. Otherwise a failed duplicate copy could mark a delivered event `failed`.
- Retries at 1 s, 5 s, 25 s; a duplicate copy is one send and is never retried.

**The delivery-plan hook (follow-up).** The product owner asked what "delivery-plan hook, send once" means. Before the first send of an event, the sender asks: "How do I deliver this event?"

| Phase | Rule | Plan | Effect |
|---|---|---|---|
| 1 | none | send once, now | retries on non-2xx |
| 2 | `duplicate`, `count: 2` | send, then 2 extra copies | order service gets `evt_A` 3 times and stores it once (F13) |
| 2 | `drop` | do not send | journal shows a `drop`; order service recovers by polling |
| 2 | `delay`, `millis: 30000` | first send at now + 30 s | event arrives late |

The hook interface goes in `spec.md`; the send path in `flows.md`.

**Accepted cost.** At-least-once delivery; the order service must store each event ID once (it already does).

**Reviewer questions.**
- *What stops two runs writing the same try?* The record step matches only `next_attempt_at = :lease_until`.
- *Why not WebClient?* One receiver, few events, a blocking app; parallel sending gives no test new behaviour.
- *Is the uncommitted event safe?* The sender reads only committed rows; a phase 1 test inserts without commit and expects no delivery.

**Links.** DEC-007 decisions 15 to 17; `schema.md` 2.2, 6.5; `flows.md` flows 8, 9, 12.

## 12. Refund timers (C8)

**Problem.** `pm_card_refundFail` goes `succeeded` → `failed` after 10 s; `pm_card_pendingRefund` goes `pending` → `succeeded`. No API call causes the change.

**Options.**

| Option | How it works | Verdict |
|---|---|---|
| A: `refund.auto_change_at` | next state from the current status; check allows it only for `pending` or `succeeded`; partial index; settle clears it | **Chosen** |
| B: in-memory `ScheduledExecutorService` | — | Rejected: lost on restart |
| C: `refund_timer` table | — | Rejected: a table for one value |

**Follow-up: who changes the refund, and are the two events parallel?** A background timer task inside stripe-mock runs about every second:

```sql
SELECT … FROM stripe_mock.refund WHERE auto_change_at <= now() … FOR UPDATE SKIP LOCKED
```

```
timer task, one transaction:
  refund re_1: status=failed, failure_reason=expired_or_canceled_card, auto_change_at=NULL
  INSERT event evt_8 refund.updated  (pending)
  INSERT event evt_9 refund.failed   (pending)
commit
… later, the sender sends evt_8 and evt_9, each with its own retries
```

The two events are not parallel: both rows commit together, and the sender sends them later. Arrival order is not guaranteed; Stripe sent them in the same second.

The product owner said the mechanism belongs to the LLD. Split: `schema.md` (column, check, index, query), `flows.md` (steps), `spec.md` (guarantees: database only, one transaction per refund, about 1 s late at most), `lld.md` (`@Scheduled` or another mechanism).

**Accepted cost.** A polling query every second.

**Reviewer questions.**
- *What if the app restarts at 12:00:05?* The time is in the database, so the change still happens.
- *Can the timer race settle?* Both lock the refund row; the second sees the new status.

**Links.** `schema.md` 2.1, 6.4; `flows.md` flow 7.

## 13. Phase 2 columns and the send counter (C9)

**Problem.** Flyway migrations never change after they run. The product owner writes phase 1 migrations; Claude writes phase 2 ones.

**Options.**

| Option | Verdict |
|---|---|
| A: phase 1 tables hold only phase 1 columns; COM-119 adds its own | **Chosen** |
| B: add all columns now, unused | Rejected: columns phase 1 code never reads |
| One counter `try_number` for every send | **Chosen** |
| Two counters (`copy_number`, `try_number`) | Rejected: more columns, little gain |

**Worked example.** Rule `duplicate, count 2`; the first send fails:

| try_number | reply | why |
|---|---|---|
| 1 | 500 | first send |
| 2 | 200 | retry after 1 s |
| 3 | 200 | copy 1 |
| 4 | 200 | copy 2 |

**Provisional phase 2 `event` columns:** `delivery_planned_at`, `extra_sends_remaining`, status `dropped`, `delivery_rule_id`. They become final with the hook interface in `spec.md`.

**Accepted cost.** The journal cannot say why a send happened; phase 2 can add a column if needed.

**Links.** `schema.md` 2.3, section 8.

## 14. Schema name and retention (C10)

| Option | Verdict |
|---|---|
| Schema `stripe_mock`, created by Flyway | **Chosen**: matches the order service; clear names in `psql` |
| `public` | Rejected: no real gain |
| Clean only `idempotency_record` (24 h) | **Chosen**: a retry after 24 h runs as new, as on Stripe |
| Clean everything | Rejected: tests read objects, events and journal; `./dev-order-service reset` clears all |

**Worked example.** Key `K1` saved Monday 10:00 is deleted after Tuesday 10:00; a retry then runs as a new call.

**Links.** DEC-007 decision 13; `schema.md` section 7.

## 15. The journal (C11, A10, A12, D5)

> **Amended:** replays and `409`s also get a row, and a call that fails the parameter checks gets none ([row 12](#24-amendments-after-this-record)).

**Problem.** A fault test asks "what happened in scenario `O-42`?" It checks counts and order, and it must prove that a rule was applied (fault guide, invariant 7 and rule 5 of 8.1).

**Options.**

| Option | How it works | Verdict |
|---|---|---|
| `fault_rule_id`, no FK | ID stays after a scenario delete | **Chosen** (C11) |
| FK `ON DELETE SET NULL` | journal loses the rule | Rejected |
| FK `ON DELETE RESTRICT` | scenario delete fails | Rejected |
| One `entries` list with `kind` | test checks order directly | **Chosen** (A10) |
| Two lists, `calls` and `deliveries` | test must merge to check "replay before webhook" | Rejected |
| Add `objects` (intents, charges, refunds with status) | count directly | **Chosen** (D5) |
| Count objects from call statuses | a `200` confirm can be `requires_action` with no charge | Rejected |

**Changes during the session.**
- `drop` entry kind (flows session): a dropped event has no send, so it needs its own entry.
- Timing (review): a processed call's row commits right after the processing transaction, **before** an `after_processing` wait; `at` is arrival time. Otherwise F06 cannot see the call while the reply is held.
- `delivery_rule_id` and `delivery_planned_at` are set for every webhook rule, not only `drop`, so deliveries show their rule.
- UUIDv7 IDs; sort by time, then ID.

**Worked example (F06).**

```
1. call     payment_intent.confirm  pi_A  K1  status 200  rule 0193…a1 (delay after_processing)
2. delivery evt_1 payment_intent.succeeded  try 1  reply 200
3. call     payment_intent.confirm  pi_A  K1  replayed  status 200
objects: paymentIntents [pi_A succeeded], charges [ch_2 succeeded], refunds []
```

**Accepted cost.** Two extra indexes (`payment_intent_scenario`, `refund_scenario`) for the object reads.

**Reviewer questions.**
- *Why not copy deliveries into `journal_entry`?* The journal reads `webhook_delivery` joined to `event`; a copy could drift.
- *Why is a call with no label not journaled?* No rule can match it.

**Links.** `schema.md` 2.3; `api.md` 6.4; fault guide invariants 2 and 7, fact 5.

## 16. How strict `/v1` is (A1, A2, A3, A11)

**Problem.** The order service sends a fixed parameter set (its `lld.md`, section 4.2). stripe-mock must expose client bugs, not hide them.

**Options.**

| Point | Option | Verdict |
|---|---|---|
| Unknown parameter (A1) | `400 parameter_unknown` | **Chosen**: a bug such as `metadata_order=O-42` shows in tests |
| | ignore, `200` | Rejected: bug stays hidden until real Stripe |
| Valid Stripe feature not built (A2) | `400`, no code, message names stripe-mock | **Chosen** |
| | `parameter_unknown` | Rejected: suggests Stripe does not know it |
| `pm_` not in the list (A3) | `resource_missing` | **Chosen** |
| | treat as success | Rejected: a typo looks like a success |

**Follow-up: which parameters are body fields?** The product owner asked: "I think we need the payment_method on create, right?… `manual` and `confirmation token`…" Every value in a `POST` body is a parameter.

| Call | The order service sends | It does not send |
|---|---|---|
| Create | `amount`, `currency`, `metadata[order_id]`, `automatic_payment_methods[...]` | `payment_method`, `capture_method`, `confirm` |
| Confirm | `payment_method` (tests) or `confirmation_token` (browser) | — |

`payment_method` goes on confirm. `capture_method=manual` holds money for a later `/capture`; the order service captures at once, so stripe-mock refuses it. A `confirmation_token` exists only at real Stripe; tests use `pm_card_*`.

**A3 status change.** First `404`. Review and test mode: Stripe loads the intent first and returns `resource_missing`, `param: payment_method`, **with** `error.payment_intent`; Stripe's recorded traffic shows `400`. A `404` comes for an unknown intent or refund, in the path or in a parameter (amended, [row 3](#24-amendments-after-this-record)). Checked again on 2026-12-22, now with the HTTP status: `400` for the unknown card, also on a canceled intent.

**Smaller choices (A11), accepted by the product owner.** Bearer auth only; port 8084; `Stripe-Version` read and ignored; `Idempotency-Key` on `GET` ignored; unknown path `404` "Unrecognized request URL"; `request_hash` = SHA-256 of method, path and sorted form parameters; refund with no `amount` refunds the rest; optional `cancellation_reason`; Stripe's text where seen; settle to `failed` uses `failure_reason=declined`. `Stripe-Should-Retry` is `false` for 400, 401, 402, 403, 404, `true` for 409, absent for 429 and 500.

**Accepted cost.** Each endpoint must list every accepted parameter.

**Reviewer questions.**
- *Does strictness break the order service?* No. It maps a `400` with no code to `Refused(type)`.
- *How is a new card added?* Add it to `api.md` section 4 when a test needs it.

**Links.** DEC-007 decisions 6, 7; `api.md` 2.2, 2.6, 3.2, section 4.

## 17. The refund list (A7)

**Options.**

| Option | Verdict |
|---|---|
| `payment_intent` (required) and `limit` (1–100, default 10); `has_more` correct; no cursors | **Chosen** |
| All of Stripe's list parameters | Rejected: no test has more than 10 refunds for one intent |

**Follow-up.** The product owner asked: "you are specifically saying we use limit-based pagination instead of cursor-based?" There is no pagination at all: a list returns at most `limit` items, and `has_more` says whether more exist. A cursor parameter gets the A2 reply.

**Worked example.** An intent with 2 refunds: `{object: "list", data: [re_2, re_1], has_more: false, url: "/v1/refunds"}`, newest first. Unknown intent: `404 resource_missing`, `param: payment_intent` (seen; amended from `400`, [row 3](#24-amendments-after-this-record)).

**Links.** `api.md` 3.7.

## 18. Control API endpoints, errors and contract (A8, A9, D4)

**Problem.** The control API is ours (decision 18): JSON, camelCase, RFC 9457. It needs a minimal endpoint set and a contract that refuses the same rules as the database.

**Options.**

| Point | Option | Verdict |
|---|---|---|
| Two scenario deletes (A8) | keep `DELETE /_control/scenarios/{scenario}` only | **Chosen**; DEC-007 amended |
| | keep both as aliases | Rejected: two paths to test |
| Delete one rule (D4) | add `DELETE /_control/faults/{id}` (`204`, `404 fault-rule-not-found`) | **Chosen**: F12 "Then remove the retrieve rule" |
| | rely on the scenario delete | Rejected: works only while F12's other rules are used up |
| Bad body name (A9) | `invalid-request` | **Chosen**: order service and catalog use it (first draft said `validation-failed`) |
| Empty journal | `200` with empty lists | **Chosen**: "nothing happened" is valid |
| Delete of unknown scenario or key | `204` | **Chosen**: idempotent delete |
| Problem `code` | upper case, hyphens → underscores (`REFUND_NOT_PENDING`) | **Chosen** after review |
| `error 400`/`403` code | optional | **Chosen**: F34 (c) sends a `403` with no code; DEC-007 amended |

**Contract choices (2026-12-22).** The product owner confirmed `NOT_ALLOWED`, the list of spent rules and the key delete for every API key on 2026-12-23, with no change.

| Point | Choice | Reason |
|---|---|---|
| Rule body | `oneOf` of five shapes: `/v1` delay, `/v1` error, webhook delay, drop, duplicate | refuses the same bodies as `fault_rule_action_shape`; an Ajv test accepted 7 good and refused 18 bad bodies |
| Violation codes | `REQUIRED`, `INVALID`, `UNKNOWN`, new `NOT_ALLOWED` | a member exists but the action type does not allow it, e.g. `phase` in a webhook delay |
| `GET /_control/faults` | lists rules with `remaining` 0 too | a test sees that a rule was used |
| Key delete | deletes the key for every API key | the control API has no Stripe API key |
| Upper limits | `millis`, `times`, `count` ≤ 2147483647; `scenario` 1–500 | the database column types and checks are the source |

**Worked example (F34 (c)).** `{"scenario": "…", "operation": "refund.create", "action": {"type": "error", "status": 403}}` → `201`. The same body with `"status": 500, "code": "x"` → `400 invalid-request`, violation `action.code` `NOT_ALLOWED`.

**Accepted cost.** The contract file is the second guard to keep in step with the database check.

**Reviewer questions.**
- *Why a YAML for control but not `/v1`?* Control is our API; Stripe's OpenAPI `v2152` is the `/v1` reference (decision 7).
- *Is `/_control` safe with no auth?* The app starts only under `local` or `test`, and `local` binds `127.0.0.1` (decision 23).

**Links.** DEC-007 decisions 18, 22, 23 and its 2026-12-21 amendment; `api.md` section 6; the control YAML.

## 19. The decline gap in the order service (D1, COM-137)

**Problem.** The order-service design reads a decline from a `canceled` intent, but real Stripe clears `last_payment_error` on cancel (A6).

| File | Text |
|---|---|
| order-service `lld.md` 4.1 | `Canceled(declineCode?)` |
| `lld.md` 4.2 | retrieve `canceled` → `Canceled(decline code or none)` |
| `lld.md` 6.3 | `NOT_CHARGED`, or `DECLINED` if the `canceled` answer carries a decline (C4) |
| `domain-and-states.md`, HLD C4 | the same rule |

**Worked example.** (1) A card is declined, but the reply is lost; the attempt is `UNKNOWN`. (2) The order expires; `recover` cancels; that reply is lost too. (3) The next `recover` retrieves `canceled` with no `last_payment_error`. (4) The order service records `NOT_CHARGED` / `PAYMENT_NOT_COMPLETED` instead of `DECLINED` / `PAYMENT_DECLINED`. No money is wrong.

**Options.**

| Option | How it works | Verdict |
|---|---|---|
| A: remove the decline branch | a `canceled` intent is always `NOT_CHARGED` | **Chosen** |
| B: read the decline from `latest_charge` | `expand[]=latest_charge`; stripe-mock adds `expand` | Rejected: one more Stripe feature for a rare case |

The product owner: "remove the canceled decline branch… If option B of D1 is not too big, but no, that already is too big."

**Follow-up: parity.** The product owner asked whether option A creates a gap because real Stripe has the decline on `latest_charge`. It does not: Stripe returns `latest_charge` as an ID only; the reason is on the Charge and needs `expand` or a charge call. With option A, the order service reads the same data from both.

**Decision.** Fix in the order-service docs through COM-137 (relates to COM-113; blocks COM-124 and COM-133). No order-service document changes in the COM-113 PR.

**Accepted cost.** In a rare double-loss case, the reason says "not completed".

**Links.** COM-137, COM-124, COM-133; `api.md` open point 3.

## 20. The review method

**Problem.** The product owner asked: "how we can run fresh review sessions… Should we do it all at once… or in separate ones in parallel?"

| Option | Cost | Verdict |
|---|---|---|
| 4 topic reviewers (consistency, Stripe accuracy, order-service fit, database) | about 4 units | Rejected: cost |
| 2 reviewers: A = consistency + order-service fit; B = Stripe accuracy + database | about 2 units | **Chosen**: each pair reads the same files |
| 1 reviewer | 1 unit | Rejected: most likely to miss issues |
| `/code-review` skill | — | Rejected: it reviews code diffs against the coding standard, not design documents |

The docs were committed first (`9458b71`) so reviewers read a fixed version, and fixes became new commits. Result: 31 findings, 9 duplicates, 0 false. Claude checked Stripe claims in the test sandbox before applying them.

## 21. Corrections

| What was first proposed | Who caught it | What changed |
|---|---|---|
| Keep `last_payment_error` after a cancel (API Q6) | Stripe test mode, at the product owner's request | `null` (A6) |
| Unknown `pm_` → `404`, checked before the intent | Reviewer B; sandbox | `400`, after the intent load, with `error.payment_intent` |
| Refund amount > left → `charge_already_refunded` | Reviewer B; sandbox | no code, `param: amount`; `amount_too_small` added |
| Refund of unknown intent → `param: payment_intent` | sandbox | `param: id` |
| Replay repeats the first `Request-Id` (A4) | Reviewer B | new `Request-Id` plus `Original-Request` (D3) |
| Sender claims 10 events per lease | Reviewer B | one event, lease check on record (D2) |
| New events due by the database clock | Reviewer B | `next_attempt_at = :now` from the application clock |
| V4 makes old events due | Reviewer B | V4 marks them `delivered` |
| Retry limit by `try_number` | Reviewer B | counts failed sends before the first 2xx |
| Journal row after the `after_processing` wait | Reviewer A | row commits before the wait; `at` = arrival |
| `delivery_rule_id` only for `drop` | Reviewer A | every webhook rule |
| `error 403` must have a code | Claude, while writing flows (F34 (c)) | code optional; DEC-007 amended |
| Dropped events invisible in the journal | Claude, while writing flows | `drop` entry and `delivery_rule_id` |
| "Every refund error is saved" | Reviewer A | only the checks after the claim and lookup |
| "A validation `400` deletes the claim" | Reviewers A and B | parameter `400`s take no claim |
| Hook before the label read | Reviewers A and B | label read with no lock first |
| Wrong DEC-007 numbers (20→19, 21→20, 17→16) | Reviewer A | fixed |
| "All rows seen" for test payment methods | Reviewers A and B | pending → succeeded tagged doc |
| Problem `code` "upper case" | Reviewer A | hyphens → underscores |
| Bad-body type `validation-failed` | Claude, from repo style | `invalid-request` |
| F-numbers in flow 11 guessed | Claude | built by a script from `fault-testing.md` |
| DDL check count "40", then "31" | Claude | 29, later 30 bad rows |
| Control `FaultRuleRequest` closed, so the `201` example failed | Redocly lint | open `FaultRuleShape` |
| Q8 (API) "no caller deletes one rule" | Reviewer A (F12) | `DELETE /_control/faults/{id}` (D4) |

**Closed inconsistency.** `api.md` choice row A3 and its section 4 still said `404` for an unknown `pm_` value. The LLD session corrected both to `400` on 2026-12-22. `schema.md`, `flows.md` and DEC-007 have no `404` for it.

## 22. Deferred

| Item | Owner |
|---|---|
| ~~Hook interfaces; webhook timeout value; retry count~~ | Done in `lld.md`, sections 7 and 10.1 |
| Final phase 2 `event` columns | design session at the start of COM-119 |
| Test lists incl. "uncommitted event never sent" and "sent after restart" | `spec.md` (COM-113) |
| ~~Form reading, jobs, threads, error mapping, persistence, class layout~~ | Done in `lld.md` |
| ~~Binding test for snake_case nested keys~~ | Not needed: Spring data binding is not used (row 2) |
| Order-service decline branch | COM-137 |
| `expand[]=latest_charge` | a later ticket, only if production needs the exact reason |
| ~~Contract choices `NOT_ALLOWED`, spent rules listed, key delete for every API key~~ | Confirmed by the product owner on 2026-12-23, with no change |

## 23. Unverified facts

| Fact | Status |
|---|---|
| HTTP status `400` for A5 and the new refund errors | **Seen** on 2026-12-22 with `--show-headers`. An unknown intent gives `404`, not `400` |
| A replay gets a new `Request-Id` plus `Original-Request` | Inferred from Stripe's recorded traffic, not seen on a replay |
| `idempotency_error` type on the `409` | Code seen; type not seen (tagged mock) |
| Spring 6.1+ record binding of snake_case nested keys in Spring Boot 4.1 | Not tested, and not used |
| Hibernate lock timeout `-2` gives `SKIP LOCKED` on PostgreSQL | **Tested** on 2026-12-22 (Hibernate 7.4.1, PostgreSQL 18.4) |
| `pm_card_pendingRefund` later succeeds | Stripe docs only |
| Refund minimum ₹0.93 | Seen for INR. 49 paise and 30 US cents were accepted, so the limit depends on the exchange rate. Not copied |

## 24. Amendments after this record

The LLD session records here each change to `schema.md`, `api.md` or `flows.md` that changes a decision above. The contract YAML did not change. The choices of the LLD itself (L1 to L33) are in [`lld.md`, section 15](../stripe-mock/lld.md#15-choices-made-in-this-session). "Test mode" means the checks in [`observed-behaviour.md`](../spikes/stripe/observed-behaviour.md#added-checks-com-113-2026-12-22).

| # | Date | Section | Change | Reason |
|---|---|---|---|---|
| 1 | 2026-12-22 | 1, 4 | **No native SQL.** The key claim and the retention delete are HQL: they use entity names, and Hibernate writes the SQL | Tests: Hibernate 7.4.1 accepts `on conflict do nothing`, and `limit` in a subquery. Eight claims at once gave one insert |
| 2 | 2026-12-22 | 5 | **`StripeForm` reads the form**, not Spring data binding. A name sent twice keeps its last value, also in `request_hash` | Spring ignores unknown names by default, but A1 must refuse them. The hash needs every field. Test mode: `amount` sent twice used the last one |
| 3 | 2026-12-22 | 8, 16, 17 | **Unknown intent on refund create and refund list: `404`**, not `400` | Test mode showed the status. The first checks had seen only the body |
| 4 | 2026-12-22 | 8 | **"No successful charge" (A5) is not saved for the key.** Other refund state errors stay saved | Test mode: the same key gave `400` before the payment and `200` after it. So a refund that came too early can be retried |
| 5 | 2026-12-22 | 8 | **No refund minimum.** Any amount from 1 is accepted; `0` gives `parameter_invalid_integer`. `amount.minimum-minor` is for create only | Test mode accepted 49 paise and 30 US cents. The real limit follows the exchange rate |
| 6 | 2026-12-22 | 9 | **`save` and the claim delete also match `request_id`** | Design review: call A waits in a `delay before_processing`, a test deletes key `K1`, and call B claims `K1`. Without the request ID, A saves its reply into B's claim |
| 7 | 2026-12-22 | 9 | **A key over 255 characters: type `idempotency_error`**, not `invalid_request_error`. An unreadable form gives `400` "Invalid request body." | Test mode for the key. For the form, a test showed that Spring Boot would send `500` for a client error |
| 8 | 2026-12-22 | 10 | **The label is read before the claim** | A replay and a `409` never reach the old position, but the journal needs their label |
| 9 | 2026-12-22 | 11, 22 | **Webhook times fixed:** connect 2 s, reply 10 s, lease 15 s. Two keys replace `webhook.timeout` | The lease must be longer than both timeouts together. A longer lease only delays the resend after a crash |
| 10 | 2026-12-22 | 11, 13, 22 | **The delivery hook is `shouldSend` and `afterSend`**, not a returned plan. The interface is in `lld.md` 7.2 | The phase 1 sender only knows "send" or "skip". All drop, delay and copy logic stays in phase 2, whose columns do not exist in phase 1 |
| 11 | 2026-12-22 | 11 | **Retry index: `retry-backoff[earlier failures]`, from 0.** The list length is the number of retries | `flows.md` and `lld.md` differed. One reading made the first retry wait 5 s, not 1 s |
| 12 | 2026-12-22 | 15 | **The hook position before the reply also runs for replays, `409` and `404`**, and writes the journal row. Calls that fail the parameter checks get no row | F05 expects "2 create calls (the second replayed)". Before, a replay never reached the hook |
| 13 | 2026-12-23 | 15 | **`objectId` of a replayed create** is read from the saved reply text. No new column | `idempotency_record` stores no object ID, so the journal would show `null` for a known payment |
| 14 | 2026-12-23 | 18, 22 | **Three contract choices confirmed** as written: `NOT_ALLOWED`, spent rules listed, key delete for every API key | `NOT_ALLOWED` tells a wrong place from a wrong name. A spent rule proves that the fault happened. stripe-mock accepts one API key, so a key exists only once |

**Also corrected, with no change to a decision:** row A3 of `api.md` (section 21); the error text in the two-refunds race of `flows.md` (the charge has 400 left, so it is not "already refunded"); `;` in the sequence diagrams of `flows.md`, which stopped 6 diagrams from rendering.

**A difference to know.** Section 12 says "one transaction per refund". `schema.md` 6.4 and `lld.md` 10.2 use one transaction for up to 50 due refunds. The documents are correct.

## 25. Reading list

- [ORD-I1-DEC-007 stripe-mock](../decisions/ORD-I1-DEC-007-stripe-mock.md)
- [`stripe-mock-why.md`](../stripe-mock-why.md)
- [`spikes/stripe/observed-behaviour.md`](../spikes/stripe/observed-behaviour.md)
- [`fault-testing.md`](../fault-testing.md)
- Order-service [`lld.md`](../lld.md), sections 4.1, 4.2, 6.3
- [Stripe idempotent requests](https://docs.stripe.com/api/idempotent_requests)
- [Stripe error codes](https://docs.stripe.com/error-codes)
- [Stripe testing: refunds](https://docs.stripe.com/testing#refunds)
- [Stripe recorded traffic: confirm with an unknown payment method](https://github.com/stripe/stripe-ios/blob/master/StripePayments/StripePaymentsTestUtils/Resources/recorded_network_traffic/STPPaymentHandlerFunctionalTests/testconfirmpaymentintentsavedpmsendsanalytic/0000_post_v1_payment_intents_pi_3P20wFFY0qyl6XeW0dSOQ6W7_confirm.tail)
- [Public log: refund amount greater than unrefunded amount](https://gist.github.com/joshuapaling/0c9f0755c835f51724005a0c666ac596)
- Stripe OpenAPI tag `v2152`
