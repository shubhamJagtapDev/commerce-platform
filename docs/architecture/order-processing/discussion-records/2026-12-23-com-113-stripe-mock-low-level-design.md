# Discussion record: COM-113 stripe-mock low-level design

> **Dates:** 2026-12-22 (six question rounds, draft, design review), 2026-12-23 (three decisions after the review, contract choices)
> **Ticket:** [COM-113](https://shubhamjagtap.atlassian.net/browse/COM-113). Builds from it: [COM-136](https://shubhamjagtap.atlassian.net/browse/COM-136), [COM-116](https://shubhamjagtap.atlassian.net/browse/COM-116), [COM-121](https://shubhamjagtap.atlassian.net/browse/COM-121), [COM-119](https://shubhamjagtap.atlassian.net/browse/COM-119)
> **Output:** [`stripe-mock/lld.md`](../stripe-mock/lld.md) (commit `a92de5c`), and corrections to [`schema.md`](../stripe-mock/schema.md), [`api.md`](../stripe-mock/api.md), [`flows.md`](../stripe-mock/flows.md) and [`observed-behaviour.md`](../spikes/stripe/observed-behaviour.md)
> **Earlier record:** [COM-113 stripe-mock schema, API and flows](2026-12-22-com-113-stripe-mock-design.md). It holds the reasons for C1 to C11, A1 to A12 and D1 to D5.
> **Governing decision:** [ORD-I1-DEC-007](../decisions/ORD-I1-DEC-007-stripe-mock.md)
> **Format:** grilling in rounds. Each question had context, background, a worked example, options and a recommendation.

This record says what was decided and why. A reader must be able to defend each decision from this file alone.

**IDs.** Questions Q1 to Q30 became choices **L1 to L30** with the same numbers ([`lld.md`, section 15](../stripe-mock/lld.md#15-choices-made-in-this-session)). The three decisions after the review are **L31 to L33** (the session called them D1 to D3; that is not the D1 to D5 of the earlier record). Review findings are **R1 to R13**. F-numbers refer to [`fault-testing.md`](../fault-testing.md).

## Contents

1. [Decision summary](#1-decision-summary)
2. [Principles that recur](#2-principles-that-recur)
3. [How the session ran](#3-how-the-session-ran)
4. [Depth of the document, and the phase 2 split (L1, L30)](#4-depth-of-the-document-and-the-phase-2-split-l1-l30)
5. [Packages and the architecture test (L3, L29)](#5-packages-and-the-architecture-test-l3-l29)
6. [Database access and entity links (L2, L11)](#6-database-access-and-entity-links-l2-l11)
7. [State rules on the entities (L12)](#7-state-rules-on-the-entities-l12)
8. [Commit or undo, and unexpected errors (L4, L10)](#8-commit-or-undo-and-unexpected-errors-l4-l10)
9. [The key claim in code (L7)](#9-the-key-claim-in-code-l7)
10. [The shared path of a `/v1` call (L8)](#10-the-shared-path-of-a-v1-call-l8)
11. [Reading and checking the form (L9)](#11-reading-and-checking-the-form-l9)
12. [Copying Stripe with evidence (L5, L6)](#12-copying-stripe-with-evidence-l5-l6)
13. [One JSON text (L13)](#13-one-json-text-l13)
14. [Test cards and the caller of an event (L14, L15)](#14-test-cards-and-the-caller-of-an-event-l14-l15)
15. [The `/v1` hook (L16, L17, L18, L31, L33)](#15-the-v1-hook-l16-l17-l18-l31-l33)
16. [The webhook hook (L19)](#16-the-webhook-hook-l19)
17. [Startup cleanup (L20)](#17-startup-cleanup-l20)
18. [Threads and polling (L21, L22)](#18-threads-and-polling-l21-l22)
19. [Webhook times and shutdown (L23, L24)](#19-webhook-times-and-shutdown-l23-l24)
20. [Configuration, database limits and logs (L25, L26, L28)](#20-configuration-database-limits-and-logs-l25-l26-l28)
21. [Tests: time and the hook paths (L27, L32)](#21-tests-time-and-the-hook-paths-l27-l32)
22. [Small details](#22-small-details)
23. [The design review](#23-the-design-review)
24. [Corrections](#24-corrections)
25. [Deferred](#25-deferred)
26. [Unverified facts](#26-unverified-facts)
27. [Reading list](#27-reading-list)

## 1. Decision summary

| # | Decision | One-line justification |
|---|---|---|
| L1 | The LLD shows the shape: names, signatures, step order. Hook interfaces are fixed here | The product owner writes the code by hand; full code would remove the learning |
| L2 | JPA with Hibernate only | The product owner's choice; every special statement works in HQL |
| L3 | Flat packages by capability, with `control` apart | One owner for each rule, and one wall between the phases |
| L4 | Return a reply to commit and save it; throw to undo | A `402` must commit; an exception would roll it back |
| L5 | Four document conflicts corrected with new Stripe evidence | Tests are written from these documents |
| L6 | Four more Stripe rules copied | DEC-007: "copy Stripe exactly" |
| L7 | Claim a key with `insert … on conflict do nothing` | A duplicate is a normal case, not an exception |
| L8 | One class, `StripeCalls`, runs the shared steps; one filter checks the API key | The order is visible and easy to debug |
| L9 | One class, `StripeForm`, reads and checks parameters | Unknown names must be refused, and the hash needs every field |
| L10 | Unexpected error: roll back, release the claim, log, `500 api_error` | A retry with the same key must work |
| L11 | Entities hold plain IDs | No hidden queries, and no hard two-column mapping |
| L12 | State rules are methods on the entity | Eight short methods; a separate domain class would copy the same fields |
| L13 | A reply becomes text once, inside the transaction | A replay must be equal byte for byte |
| L14 | One `TestCard` enum | Confirm and refund use the same table |
| L15 | `Caller` is a parameter | A missing caller does not compile |
| L16 | `/v1` hook: `beforeProcessing` and `beforeReply`, with a `Decision` between them | One rule lookup per call, and each position is visible |
| L17 | `beforeReply` runs for every call that passes the parameter checks | F05 counts the replay |
| L18 | Phase 1 code reads the label for every call | Simplest, and phase 1 tests run it |
| L19 | Webhook hook: `shouldSend` and `afterSend` | The sender knows only "send" or "skip" |
| L20 | Startup cleanup with `SmartInitializingSingleton` | It runs before the port opens |
| L21 | Virtual threads for requests; a pool of 3 for jobs | One slow job must not stop the others |
| L22 | Jobs poll the database | One simple loop also covers retries and restarts |
| L23 | Connect 2 s, reply 10 s, lease 15 s | The lease must be longer than one send |
| L24 | Shutdown waits up to 2 s | Normal calls finish; a held call must not block `stop` |
| L25 | Only values that a person or a test changes are configuration | Fewer keys |
| L26 | Database limits as in the order service | A clear error is better than a silent hang |
| L27 | Tests use short real times, not a fake clock | The tests exist before the code |
| L28 | Plain-text logs with label and request ID; health only | A local tool; nobody watches metrics |
| L29 | Two architecture rules | They protect the one wall |
| L30 | Phase 2 classes are designed in a session at COM-119 | The hooks are enough for phase 1 |
| L31 | The object ID of a replayed create is read from the saved text | No fact is stored twice |
| L32 | Seven phase 1 tests with stub hooks | The do-nothing hooks never run the refuse and skip paths |
| L33 | If `beforeReply` fails, log it and send the real reply | The journal observes a call; it must not change it |

## 2. Principles that recur

| Principle | Where it decided something |
|---|---|
| **Prove it, do not assume it.** The product owner chose "stronger evidence for the stripe thing. Just to double-check what the API doc is saying is consistent" | L5, L6. The check found four more wrong rules |
| **Visible beats hidden.** The product owner on L15: "easily visible instead of hiding things in the thread-local thing" | L4, L8, L11, L15, L16 |
| **Keep it simple.** The product owner on L3: "keep it simple" | L3, L18, L22, L28, L29 |
| **Phase 2 must not change phase 1 code** | L16, L17, L19, L30, R7 |
| **No wait and no HTTP call inside a transaction** (coding standard 6.3) | L16, L23, section 16 |
| **The database is the memory** | L10, L20, L22, L24 |
| **It is a test tool.** Accept a rare manual step instead of more machinery | L10 (restart cleanup), L22 (polling), L24, L28 |

## 3. How the session ran

```mermaid
flowchart LR
    R1["1. Foundations<br/>Q1–Q5"] --> SB["Stripe test mode<br/>and JPA tests"]
    SB --> R2["2. /v1 path<br/>Q6–Q10"]
    R2 --> R3["3. Replies<br/>Q11–Q15"]
    R3 --> R4["4. Hooks<br/>Q16–Q19"]
    R4 --> R5["5. Background<br/>Q20–Q24"]
    R5 --> R6["6. Cross-cutting<br/>Q25–Q30"]
    R6 --> D["Draft lld.md"]
    D --> RV["Independent review<br/>R1–R13"]
    RV --> F["L31–L33"]
```

- The product owner set the rule at the start: "Don't make consequential assumptions or decisions on your own. Let's discuss them first and have a common understanding."
- Six questions were asked again with a longer example: Q12, Q13, Q15, Q17, Q19 and Q27. Each one was accepted after a step-by-step timeline.
- Facts were tested in scratch applications (Spring Boot 4.1.0, Hibernate 7.4.1, PostgreSQL 18.4) before a question or the document used them. [`lld.md`, section 16](../stripe-mock/lld.md#16-what-was-tested) lists them.

## 4. Depth of the document, and the phase 2 split (L1, L30)

**Problem.** COM-113 asks for "all the coding details". It also says that `spec.md` fixes the hook interfaces, but `spec.md` is written after `lld.md`.

**Forces.** The product owner writes phase 1 by hand to learn it. Claude writes phase 1 tests first, from the documents. Claude writes phase 2.

**Options.**

| Option | How it works | Gains | Costs | Verdict |
|---|---|---|---|---|
| L1 A: outline | "`ConfirmPaymentIntent` locks the intent and saves the result" | Short | Decisions stay open | Rejected |
| L1 B: shape | Names, signatures, step order, transaction limits, code only for Spring traps | Clear, and the code is still yours to write | Needs care to be exact | **Chosen** |
| L1 C: full code | Complete method bodies | Nothing left to decide | Removes the learning; gets old quickly | Rejected |
| L30 A: phase 1 in full, phase 2 as hooks, fault behaviour and columns | A second session designs the classes | Short now; reviewable | One more session | **Chosen** |
| L30 B: both phases in full | — | One session | Long; you do not need it for your code | Rejected |

**Decision.** B and A. The hook signatures are fixed in `lld.md`, and `spec.md` copies them, because the hooks sit inside the pipeline code.

The product owner on L30: "Later, when we start phase two, we can have a separate … LLD session for a more detailed breakdown of its … behavior and everything, and its shape."

**Accepted cost.** COM-113 asks the LLD for every detail, so that ticket needs one changed line. The change is not applied yet ([section 25](#25-deferred)).

**Reviewer questions.**
- *Is a shape enough to build from?* An independent reviewer attacked it as if writing the code. It found 13 gaps, all closed.
- *Why not wait with the hooks until phase 2?* You write the calls to them in phase 1.

**Links.** `lld.md` sections 0, 7, 17; COM-119.

## 5. Packages and the architecture test (L3, L29)

**Problem.** The coding standard forbids global `controller` and `repository` packages. Phase 2 code must stay behind the hooks.

**Options.**

| Option | How it works | Verdict |
|---|---|---|
| L3 A: `paymentintent`, `refund`, `stripeapi`, `webhook`, `platform`, `control` | Flat packages by capability | **Chosen** |
| L3 B: one flat package | — | Rejected: nothing separates the phases |
| L3 C: public and private sub-packages, as in the order service | — | Rejected: too much structure for a small tool |
| L29 A: two rules (nobody uses `control`; no cycles) | ArchUnit | **Chosen** |
| L29 B: the order service's seven rules | ArchUnit | Rejected: too many here |
| L29 C: no test | — | Rejected: the wall would depend on memory |

**Worked example.** Somebody imports `control.FaultRule` in `StripeCalls`. The code compiles, but the test fails and names the class.

**Follow-up: do controllers in different packages work?** The product owner asked whether all endpoints register by themselves, and whether one dispatcher routes them. Yes to both. The application class is in the root package, so Spring scans everything below it. One `DispatcherServlet` on port 8084 chooses by method **and** path. A test with two controllers showed it.

**Accepted cost.** Two small rules do not catch every bad dependency.

**Reviewer questions.**
- *Did the design obey its own rule?* Not at first. The review (R4) found that `StripeReplies` took a `TestCard`, which makes a cycle. It now takes plain values.
- *How does `control` reach phase 1 types?* `lld.md` 7.3 lists what is `public` from the start (R7).

**Links.** `lld.md` 2.1 to 2.3, 7.3; coding standard, section 5.

## 6. Database access and entity links (L2, L11)

**Problem.** `schema.md` gives exact SQL, but no document said which Java tool runs it. The statements include claims, `SKIP LOCKED` and leases.

**Options.**

| Option | Gains | Costs | Verdict |
|---|---|---|---|
| L2 A: `JdbcClient` | Runs the tested SQL as written; the order service uses it for the same kind of work | Manual row mapping | Recommended first, rejected by the product owner |
| L2 B: JPA with Hibernate | Dirty checking; less mapping | Special statements need HQL; some mapping traps | **Chosen by the product owner** |
| L2 C: both | — | Two styles in one small application | Rejected |
| L11 A: `@ManyToOne`, `@OneToOne` | Easy navigation | Hidden queries; the two-column foreign key `(id, latest_charge_id)` shares the intent's own `id` and is hard to map | Rejected |
| L11 B: plain ID fields | Each read is a visible line; the database still checks the foreign keys | One extra line to load a charge | **Chosen** |

**Decision.** JPA only, with plain IDs. The recommendation was `JdbcClient`. After the choice, tests checked that JPA can do every statement:

| Need | Result |
|---|---|
| Key claim, 8 calls at once | 1 insert |
| `SKIP LOCKED` | Two transactions got two different events |
| Charge, then link from the intent, in one commit | Accepted by both foreign keys |
| Retention delete with `limit` in a subquery | Works |

**Follow-up: do we use native SQL?** The product owner asked: "I believe we are using some kind of native SQL over JPA or Hibernate right?" No. Two queries are **HQL**, Hibernate's larger version of JPQL. They use entity names, and Hibernate writes the SQL:

| Level | You write | Used |
|---|---|---|
| JPQL | entity and field names | yes |
| HQL | entity and field names, plus `on conflict do nothing` and `limit` in a subquery | yes, two queries |
| Native SQL | table and column names, `nativeQuery = true` | no |

**Follow-up: does Hibernate save a change by itself?** Yes, for an entity that was loaded in the same transaction. A new row still needs `persist`.

**Traps found by tests.** A generated column must be read-only. `char(3)` needs an explicit type. Enum names are upper case, but the database has lower case. The repository's `save` runs a useless `SELECT`, because our IDs are set in code. A broken constraint appears at the commit.

**Accepted cost.** HQL ties the code to Hibernate.

**Reviewer questions.**
- *Why is this different from the order service?* The product owner prefers JPA, and tests showed no statement that it cannot do.
- *Is `FOR NO KEY UPDATE` weaker than `FOR UPDATE`?* Hibernate writes the first one. Two of them still block each other, so the rules hold.

**Links.** `lld.md` section 8; `schema.md` section 6; earlier record, section 24, row 1.

## 7. State rules on the entities (L12)

**Problem.** Some fields must change together. A canceled intent needs its status, time and reason in one step, or the database check fails.

**Forces.** The root `AGENTS.md` asks for separate HTTP objects, domain objects and entities.

**Options.**

| Option | How it works | Gains | Costs | Verdict |
|---|---|---|---|---|
| A: methods on the entity | `intent.cancel(reason, now)` | One class holds the data and its rules | An exception to the rule | **Chosen** |
| B: domain class, entity and mapper | The same methods, plus `mapper.copyTo(intent, entity)` | Follows the rule | Three classes with the same fields; a forgotten copy saves nothing | Rejected |
| C: setters, rules in each use case | — | Short entity | Rules get repeated or forgotten | Rejected |

**Worked example.** The product owner worried that "the entity classes will have a lot of methods". The full list is short:

| Entity | Methods |
|---|---|
| Intent | `canConfirm`, `canCancel`, `succeed`, `decline`, `requireAction`, `cancel` |
| Refund | `settle`, `fail` |
| Charge | none: it never changes |

Option B has the same methods in another class. Rules over several rows, such as "refunds ≤ charge", stay in the use case.

**Accepted cost.** A recorded exception to `AGENTS.md`. Catalog's `ProductEntity` already uses this style.

**Reviewer questions.**
- *When would B be right?* When the domain and the tables have different shapes. Here they are the same.

**Links.** `lld.md` 5.2.

## 8. Commit or undo, and unexpected errors (L4, L10)

**Problem.** Some error replies must commit, and others must leave no trace.

**Forces.** Spring rolls back when an unchecked exception leaves the transaction. A claim with no reply blocks its key with `409`.

**Options.**

| Option | How it works | Verdict |
|---|---|---|
| L4 A: throw for every error | — | Rejected: a `402` loses its charge, event and saved reply, and a retry runs the card again |
| L4 B: throw, with `noRollbackFor` | An annotation lists the types that commit | Rejected: the commit rule is hidden |
| L4 C: return to commit, throw to undo | One rule for all use cases | **Chosen** |
| L10 A: `500 api_error`, release the claim, log | A retry runs normally | **Chosen** |
| L10 B: save the `500` for the key | — | Rejected: a bug would look like a planned Stripe fault |
| L10 C: Spring's default error | — | Rejected: `stripe-java` cannot read it |

The product owner on L4: "makes the code simple and clear".

**Worked example.**

| Confirm of | Must hold after | Code |
|---|---|---|
| a declined card | failed charge, event, saved `402` | returns |
| an unknown intent | nothing; claim released | throws |

**Follow-up: how can we delete the claim if the connection is lost?** One lost connection is not a stopped database. The same request takes another connection from the pool.

| Case | Claim | Retry with the same key |
|---|---|---|
| One connection drops | Released at once | Runs normally |
| Whole database is down | Removed at the next start | `500`, then `409` until the restart |
| stripe-mock crashes | Removed at the next start | Runs normally |
| The commit worked, its answer was lost | Stays: the reply is saved | Gets the saved reply |

**After the review.** `releaseClaim` accepts "no claim" (a `GET` has none), tries twice and never throws (R2). A failed claim is also released (R10).

**Accepted cost.** After a full database outage, a key can give `409` until the next restart.

**Reviewer questions.**
- *Why not expire old claims?* The restart cleanup exists already, and a held call can keep a claim for 90 s on purpose.
- *Is the broad `catch` allowed?* Yes, at a transport boundary (coding standard, section 4).

**Links.** `lld.md` 3.2 to 3.4; `api.md` 2.3; DEC-007 decision 11.

## 9. The key claim in code (L7)

**Problem.** Two calls with one key can arrive together. Exactly one must run, and the other must get `409` at once.

**Options.**

| Option | How it works | Verdict |
|---|---|---|
| A: `persist`, catch the duplicate, read in a new transaction | — | Rejected: an exception for a normal case. In a test, the next read in that transaction failed |
| B: HQL `insert … on conflict do nothing` | Returns 1 or 0 | **Chosen** |
| C: native SQL | The same | Rejected: outside the JPA model |

**Decision.** B, in its own short transaction, so other calls see the claim at once. A claim that disappears during the check is tried again, up to 3 times.

**Worked example: why a call checks its request ID (R3).**

| Step | What happens |
|---|---|
| 1 | Call A claims `K1` and waits in a `delay before_processing` |
| 2 | A test deletes `K1` through the control API |
| 3 | Call B claims `K1` again |
| 4 | A wakes up and saves its reply |

With only "key and no reply" in the `WHERE`, A would save into **B's** claim. With `requestId` as well, A changes 0 rows and rolls back.

**Accepted cost.** None of note.

**Reviewer questions.**
- *Can the claim delete remove a saved reply?* No. The `WHERE` also needs "no reply". A test showed 0 rows.
- *Why must `save` use the default propagation?* A saved fault `500` has no open transaction. `MANDATORY` would break it, and no phase 1 black-box test would show it (R6).

**Links.** `lld.md` section 4; `schema.md` 6.1, 6.2; DEC-007 decisions 10 to 13.

## 10. The shared path of a `/v1` call (L8)

**Problem.** Every call needs the same steps in one order: API key, path, parameters, claim, hook, work, save, hook, reply.

**Options.**

| Option | Verdict |
|---|---|
| A: servlet filter for everything | Rejected: it runs before the parameter checks, so the order is wrong |
| B: custom annotation with an aspect | Rejected: the flow is hidden |
| C: one class, `StripeCalls`, plus a small filter for the API key and `Request-Id` | **Chosen** |

**Decision.** C. The key check needs a filter, because it comes before the `404` for an unknown path. A test showed `401` before `404`.

**Worked example.**

```java
var command = ConfirmCommand.from(id, form);        // bad parameter: throws before the claim
return calls.run(call, caller -> confirmPaymentIntent.run(command, caller));
```

**After the review.** `StripeReplies` is now the one place that makes a response (R8). Before, a `401` and a parameter `400` had no `Stripe-Should-Retry` header.

**Accepted cost.** Each controller method must call `StripeCalls` itself.

**Reviewer questions.**
- *Why `TransactionTemplate` in `StripeCalls`?* An annotated method called from its own class gets no transaction, with no warning.
- *Why is a wrong method a `404`?* Spring's default is `405`, but Stripe sends `404` (seen).

**Links.** `lld.md` 3.1, 3.2, 3.5, 3.6; `api.md` 2.3, 2.4; DEC-007 decision 6.

## 11. Reading and checking the form (L9)

**Problem.** Unknown parameters must get `400 parameter_unknown` (A1), and the request hash needs every field.

**Options.**

| Option | Verdict |
|---|---|
| A: Spring data binding with Bean Validation | Rejected: by default it ignores unknown names; Stripe errors and the hash need extra work |
| B: one small class, `StripeForm` | **Chosen** |

This replaces the binding idea of the earlier record (its section 5).

**Worked example.** A caller sends `metadata_order=O-42` by mistake. Binding drops it silently, and the payment gets no label. `StripeForm` refuses it, as Stripe does.

**Follow-up: "What do you mean by 'if a name is sent twice, the last value wins'?"** `amount=1000&amount=2000` created a payment of **2000** at Stripe. `StripeForm` does the same, and the hash uses the same value.

**After the review.**

| Finding | Correction |
|---|---|
| R9: a broken `%` code, too many fields or a 3 MB form gave `500` (test) | `400` "Invalid request body." |
| R12: `payment_method_types[0]` would be "unknown", not "not supported" | Unsupported names match before the first `[` |
| R13: no place checked the key length | `StripeCall.of`, after the parameters |

**Accepted cost.** Each endpoint lists its accepted names by hand.

**Links.** `lld.md` 3.1; `api.md` 2.2, 2.5; A1, A2.

## 12. Copying Stripe with evidence (L5, L6)

**Problem.** The committed documents had four conflicts. Claude writes tests from them, so a conflict gives a test that fails against correct code.

**Options.**

| Option | Verdict |
|---|---|
| L5 A: correct all, and cite `api.md` as the evidence | Recommended first, not chosen |
| L5 B: correct them, and run the Stripe checks again | **Chosen by the product owner** |
| L5 C: only list the conflicts in the LLD | Rejected: the wrong text stays |
| L6 A: copy the four new Stripe rules | **Chosen** |
| L6 B: keep `api.md` and list the differences | Rejected: DEC-007 says "copy Stripe exactly" |

**Why B was the better choice.** It confirmed the four corrections **and** found four rules in `api.md` that were wrong:

| # | Case | `api.md` said | Stripe test mode |
|---|---|---|---|
| 1 | Refund create or list, unknown intent | `400` | `404` |
| 2 | Refund with no successful charge | saved for the key | **not** saved |
| 3 | Refund below 50 minor units | refused | 49 paise and 30 US cents succeeded |
| 4 | Key over 255 characters | `invalid_request_error` | `idempotency_error` |

**Worked example: two refunds of 600 on a charge of 1000.** The product owner asked what the conflict was exactly, because "only one of them will succeed".

| Step | What happens | Left |
|---|---|---|
| 1 | A locks the charge; B waits | 1000 |
| 2 | A succeeds | 400 |
| 3 | B asks for 600 | 400 |
| 4 | B gets `400`: "Refund amount ($6.00) is greater than unrefunded amount on charge ($4.00)" | 400 |

`flows.md` said `charge_already_refunded` for step 4. That code is only for a charge with nothing left.

**How "saved for the key" was proved.** An error body holds the ID of its request. Each call was sent twice with one key. If the second body names the first request, Stripe replayed it. A `402` and a `parameter_missing` were the controls.

**Two known differences stay.**

| Case | Stripe | stripe-mock | Why it is safe |
|---|---|---|---|
| Confirm on a `succeeded` intent | `400`, not saved | `400`, saved | A paid intent stays paid, so the retry gets the same error |
| Confirm on a `canceled` intent | Longer message, with `param` | Shorter message | The SDK chooses its exception by status and `type`; our code reads the `code` |

**Accepted cost.** The exact refund minimum is not copied, because it follows the exchange rate.

**Links.** [`observed-behaviour.md`, 2026-12-22](../spikes/stripe/observed-behaviour.md#added-checks-com-113-2026-12-22); `api.md` A13; earlier record, section 24, rows 3 to 7; [DEC-003](../decisions/ORD-I1-DEC-003-payment-provider-and-fake-stripe.md).

## 13. One JSON text (L13)

**Problem.** One confirm needs its reply in three places: the event row, the saved reply and the HTTP reply. A replay must return the same bytes (DEC-007 decision 12).

**Options.**

| Option | Verdict |
|---|---|
| A: reply records, converted to a `String` once, inside the transaction | **Chosen** |
| B: return the object, and Spring writes the JSON | Rejected: the text is made twice and can differ |
| C: build the JSON with maps | Rejected: a wrong field name compiles |

**Worked example.** The product owner asked for "a more detailed, richer live example".

| Place | When |
|---|---|
| `event.body` | before the commit |
| `idempotency_record.response_body` | before the commit |
| HTTP reply | after the commit |

The first two are columns in the same transaction, so the text must exist **before** the commit. With option B, somebody could later tell Spring to leave out empty fields. Then the first reply and its replay would differ.

**Follow-up: what goes into `event.body`?** Also JSON text. The reply **object** goes inside the event, and the whole event is converted once. Putting the reply **text** inside would give a string with `\"`.

**Accepted cost.** Controllers return `ResponseEntity<String>`, so the return type does not show the reply shape.

**Reviewer questions.**
- *Is the field order stable?* Yes. A test showed that a record keeps its component order.
- *Is `metadata` order stable?* No. `jsonb` can change it, so no test may compare it.

**Links.** `lld.md` 6.1, 6.2; C1.

## 14. Test cards and the caller of an event (L14, L15)

**Test cards.** `api.md` lists seven cards. Confirm and refund both need the table.

| Option | Verdict |
|---|---|
| One enum, `TestCard` | **Chosen**: one row for each card |
| Configuration file | Rejected: nothing needs to change it without code |
| `if` statements in both use cases | Rejected: the same card is described twice |

**The caller.** Each event names the call that caused it (`Request-Id` and key). The HTTP layer knows these values, but the event is written deep in the use case.

| Option | Verdict |
|---|---|
| A: a `Caller` parameter; the timer passes `Caller.NONE` | **Chosen** |
| B: a `ThreadLocal` | Rejected: if somebody forgets to set it, the event silently says "no call" |

**Worked example.** One order, paid with `pm_card_refundFail`:

| Time | Cause | Event | `request` |
|---|---|---|---|
| 12:00:00 | confirm, `K1` | `payment_intent.succeeded` | `req_A`, `K1` |
| 12:05:00 | refund create, `R1` | `refund.created` | `req_B`, `R1` |
| 12:05:10 | refund timer | `refund.updated`, `refund.failed` | `null`, `null` |

The product owner noted that the order service does not use this field. That is correct: it uses the webhook only as a doorbell, and then asks for the current state by ID. The field helps a person who debugs.

**Accepted cost.** One more parameter in each use case.

**Links.** `lld.md` 5.4, 6.3; `api.md` section 4, A4.

## 15. The `/v1` hook (L16, L17, L18, L31, L33)

**Problem.** Phase 2 must wait before processing, wait after saving, or replace the work with an error. It must do this without a change to phase 1 code.

**Forces.** One rule is used once per call. The journal must list every labelled call. No wait may run inside a transaction.

**Options.**

| Question | Option | Verdict |
|---|---|---|
| Shape (L16) | A: `beforeProcessing` → `Decision`, and `beforeReply` | **Chosen** |
| | B: one `around(call, process)` | Rejected: the hook controls when your code runs |
| | C: three methods | Rejected: two of them look for a rule at the same position |
| Which calls (L17) | A: every call that passes the parameter checks | **Chosen** |
| | B: only processed calls | Rejected: a replay leaves no journal row |
| Label (L18) | A: phase 1 reads it for every call | **Chosen** |
| | B: a function that reads it on request | Rejected: phase 1 tests never run it |
| | C: phase 2 finds it | Rejected: the label rules live in two places |
| Object ID of a replayed create (L31) | A: read `id` from the saved text | **Chosen** |
| | B: a new column | Rejected: stores one fact twice |
| | C: allow `null` | Rejected: a test cannot see which payment was replayed |
| `beforeReply` fails (L33) | A: log, and send the real reply | **Chosen** |
| | B: send `500` | Rejected: says that a charged payment failed |

The product owner on L16: "It expresses the intent of the hooks more clearly."

**Worked example: one confirm, four situations.**

| Situation | `beforeProcessing` | Work | `beforeReply` | Caller sees |
|---|---|---|---|---|
| Phase 1 | `Proceed` | runs | nothing | `200` |
| F09, slow | waits 90 s | runs after the wait | nothing | timeout; a retry gets `409` meanwhile |
| F07, error | `Refuse(500, save)` | does not run | nothing | `500`; a retry gets the same |
| F06, lost reply | `Proceed` | runs | waits 90 s | timeout; a retry gets the saved `200` |

**Worked example: why replays reach `beforeReply` (F05).** This was a gap in the committed design.

```mermaid
sequenceDiagram
    participant O as Order service
    participant S as StripeCalls
    participant J as Journal
    O->>S: create, key K0
    S->>J: row 1
    Note over O: reply lost, timeout
    O->>S: create again, key K0
    S->>J: row 2, replayed
    S-->>O: saved reply
```

F05 expects "2 create calls (the second replayed)". A replay takes an early exit, so without L17 row 2 is missing, and the test fails although both services work. A replay skips `beforeProcessing`, because that method uses up a rule.

**L33, the shop camera.** The product owner asked whether a missing journal row fails tests. The journal is like a camera in a shop: it records the sale, but it is not part of the sale. A test that counts rows fails in **both** options, and that is right, because it can no longer prove what happened. Option B adds a second, false problem: the order service would mark a charged payment as unknown.

**Accepted cost.** One extra label read for each call in phase 1.

**Reviewer questions.**
- *Can the hooks express every fault scenario?* The review walked F05 to F34 and found none that they cannot express, after R1, R2, R5, R6 and R7 were closed.
- *How does phase 2 plug in?* It deletes the two do-nothing classes and adds its own. No other phase 1 class changes.
- *Is a held call expensive?* It holds a virtual thread, but no connection and no lock.

**Links.** `lld.md` 7.1; `flows.md` 11; DEC-007 decisions 18 to 22; F05, F06, F07, F09, F12.

## 16. The webhook hook (L19)

**Problem.** Phase 2 must drop, delay or duplicate a webhook. Its columns do not exist in phase 1.

**Options.**

| Option | How it works | Gains | Costs | Verdict |
|---|---|---|---|---|
| A: `shouldSend` and `afterSend` | The hook changes the event; the sender only sends or skips | All fault state stays in phase 2 | The hook must leave the event "not due" when it says skip | **Chosen** |
| B: the hook returns a plan, and the sender performs it | `switch` over send, drop, delay, duplicate | The plan is one value | You write fault code in phase 1 and need phase 2 columns | Rejected |

This replaces the "delivery plan" of the earlier record.

**Worked example: duplicate, `count 2` (F13).**

| Round | `shouldSend` | Send | `afterSend` | Copies left |
|---|---|---|---|---|
| 1 | finds the rule, `true` | try 1 → `200` | makes it due again | 2 → 1 |
| 2 | `true` | try 2 → `200` | makes it due again | 1 → 0 |
| 3 | `true` | try 3 → `200` | nothing | 0 |

The sender does not know that it sends copies.

**After the review (R1).** The first text set the lease after `shouldSend` in every case. A dropped event would become pending again and go out 15 s later. No phase 1 test would show it, because the do-nothing hook always says "send". The lease is now set only after `true`.

**Accepted cost.** A wrong hook can make the sender find the same event again and again. The interface comment says so.

**Reviewer questions.**
- *Can a failed copy mark a delivered event as failed?* No. `afterSend` runs last and can change the event again.

**Links.** `lld.md` 7.2, 10.1; `flows.md` 12; C7, C9; DEC-007 decisions 16 and 17.

## 17. Startup cleanup (L20)

**Problem.** After a crash, a claim with no reply stays. The cleanup deletes **every** such claim, so it must not run while calls arrive.

**Options.**

| Option | Verdict |
|---|---|
| A: `ApplicationRunner` | Rejected: a test showed that the port is already open |
| B: `SmartInitializingSingleton` | **Chosen**: the port is still closed |

**Worked example with A.** The port opens. A confirm claims `K1`. The cleanup deletes `K1`, a live claim. The confirm cannot save its reply and rolls back with `500`.

**Follow-up: "Will it work for our use case now?"** The product owner had read that Spring skips lazy and prototype beans. Our bean is a normal singleton, so it runs. A test with Flyway and JPA deleted the one leftover claim and kept the saved reply.

**Accepted cost.** The bean must not be lazy. It also needs one process for each database (C5).

**Links.** `lld.md` 11.1; `schema.md` 6.7.

## 18. Threads and polling (L21, L22)

**Problem.** Three jobs repeat, and a request can be held for 90 s.

**Options.**

| Question | Option | Verdict |
|---|---|---|
| Threads (L21) | A: Spring's defaults with virtual threads | Rejected: all jobs share one thread |
| | B: virtual threads for requests, and 3 named job threads | **Chosen** |
| Finding work (L22) | A: poll every 200 ms, and look again at once after a send | **Chosen** |
| | B: the confirm wakes the sender | Rejected: retries and restarts still need the poll |
| | C: `LISTEN/NOTIFY` | Rejected: the same, with more code |

**Worked example.** In a test, a fast job ran 2 times in 4 s, because a slow job blocked the shared thread. With 3 threads, it ran 39 times.

**Follow-ups.**
- *Do we configure virtual threads?* One line, `spring.threads.virtual.enabled: true`. "Request" means a call that stripe-mock **receives**. The outgoing webhook runs on a job thread.
- *Would a production system use a broker?* The product owner is right that a broker removes most of the polling. Workers read from the broker. A relay still finds new outbox rows, by polling or by reading the database's change log. Our `event` table is the same outbox idea without the broker.

The product owner accepted the load: "It's fine as a test, as we are building this as just a test tool."

**Accepted cost.** About five small queries each second.

**Links.** `lld.md` 10, 11.2; order-service [`lld.md`, section 11](../lld.md#11-threads).

## 19. Webhook times and shutdown (L23, L24)

**Options.**

| Option | Connect | Reply | Lease | Verdict |
|---|---|---|---|---|
| L23 A | 2 s | 10 s | 15 s | **Chosen** |
| L23 B | 1 s | 3 s | 5 s | Rejected: a slow or debugged order service gets extra copies |
| L23 C | 2 s | 10 s | 60 s | Rejected: a long wait after a crash |

| Option | Verdict |
|---|---|
| L24 A: wait up to 30 s (default) | Rejected: `stop` hangs because of a fault rule |
| L24 B: wait up to 2 s | **Chosen** |
| L24 C: do not wait | Rejected: also cuts normal calls |

**What the three times mean.** The product owner described the connect and reply times correctly. The lease is different: it does not stop a send. It says "do not touch this event until then", and it matters only after a crash.

**Worked example.** The sender takes `evt_1` at 12:00:00 and writes 12:00:15. stripe-mock crashes at 12:00:01 and runs again at 12:00:06. At 12:00:15, the event is due, and it is sent again.

**After the review (R11).** Documents used two different retry indexes. One reading made the first retry wait 5 s, not 1 s. The rule is now `retry-backoff[earlier failures]`, from 0, and the list length is the number of retries.

**Accepted cost.** One hanging receiver delays other webhooks by up to 10 s, because events go out one at a time (D2 of the earlier record).

**Links.** `lld.md` 10.1, 11.3, 12; C7; DEC-007 decision 17.

## 20. Configuration, database limits and logs (L25, L26, L28)

| Question | Option | Verdict |
|---|---|---|
| Keys (L25) | A: only values that a person or a test changes | **Chosen** |
| | B: everything, also batch sizes | Rejected: keys that nobody changes |
| Limits (L26) | A: 3 s for a lock, 5 s for a statement, 10 connections | **Chosen** |
| | B: no limits | Rejected: a bug looks like a hang |
| Logs (L28) | A: one plain line for each call and each webhook try, plus health | **Chosen** |
| | B: JSON logs, metrics and alerts, as in the order service | Rejected: nobody watches them here |

**Worked example (L26).** You pause a confirm in the debugger, inside its transaction. A cancel of the same intent waits 3 s and then gets a clear `500` with a log line.

**The log format.** The product owner pointed to the order service's `application-idea.yml`. Its pattern works, with two changes. It goes into the main file, because there is only one format. The color setting stays in the `idea` profile, or it would write color codes into the log file. The label and the request ID are on each line, so a search for `O-42` shows the whole payment.

**Accepted cost.** No metrics.

**Links.** `lld.md` 12, 13.

## 21. Tests: time and the hook paths (L27, L32)

**Problem.** A refund fails after 10 s, and a key expires after 24 h. A test cannot wait that long. Also, the do-nothing hooks never refuse and never skip, so black-box tests cannot run that code.

**Options.**

| Question | Option | Verdict |
|---|---|---|
| Time (L27) | A: short real times through configuration | **Chosen** |
| | B: a fake clock | Rejected, see below |
| Hook paths (L32) | A: seven tests with stub hooks | **Chosen** |
| | B: no tests; COM-119 may repair the paths | Rejected: errors appear weeks later, in your code |

**Worked example (L27).** A test sets `refund.fail-delay=200ms` and the timer to 50 ms, creates a refund, and asks until it is `failed`. It takes about 0.3 s.

| | A: short times | B: fake clock |
|---|---|---|
| The test must know | HTTP and configuration keys | your class and method names |
| Does the real timer run? | yes | no |
| Webhook signatures | work | can break: `stripe-java` uses the real clock |

The tests are written **before** your code, so they cannot know your class names. That decides it.

**Worked example (L32).** R1 is exactly such an error: every phase 1 test would pass, and a dropped webhook would still go out in phase 2.

**Accepted cost.** The stub-hook tests know the hook interfaces, so they are not pure black-box tests.

**Reviewer questions.**
- *Do short times hide a wrong default?* One small test checks the normal values.
- *How does the restart test work?* The first start uses a 1 h poll, so the event stays unsent. The second start uses 50 ms and sends it.

**Links.** `lld.md` section 14; COM-116, COM-121.

## 22. Small details

The product owner confirmed these on the decision page, and asked about two of them.

| Detail | Reason |
|---|---|
| Wrong method on a known path → `404` | Seen at Stripe |
| `GET` calls take no claim, but both hooks run | F12 needs a fault on retrieve |
| `POST` with no key runs, with no claim | See below |
| A claim that disappears is tried 3 times, then `409` | A bounded loop |
| Times are cut to microseconds | See below |
| The generated label column is read-only in the entity | A test showed that Hibernate fails otherwise |
| Redirects are not followed; a `302` is a failed send | Only `2xx` means delivered |

**`POST` with no key.** The product owner: "I'm not feeling right with it, but you can give your side of the point of view properly for this thing." The doubt was fair: without a key, a repeated refund can create a second one.

| Option | Verdict |
|---|---|
| Accept it, with no claim | **Chosen** |
| Refuse it with `400` | Rejected: it protects nothing |

The SDK source decided it. `stripe-java` 31.2.0 adds a random key to every `POST` that has none. So the order service can never send a call without a key, and a refusal would not find a forgotten one. Only a manual call, for example with `curl`, has no key.

**Microseconds.** Java can hold nine digits after the second, but PostgreSQL stores six. In a test, a saved time that was read back was not equal in Java. The cut applies to every stored time. The sender compares its lease this way.

**Links.** `lld.md` 3.5, 4, 5.5; order-service `DatabaseTime`.

## 23. The design review

The product owner asked for a review in a separate Opus agent at medium effort, with a prompt "asking it to attack the design, find gaps, ambiguous assumptions". It could test, but not edit. It knew that L1 to L30 were decided, and could challenge one only with a concrete failure.

**Result:** 13 findings, no blocker, **all valid**. The main session checked each one, and repeated the test of R9.

| # | Finding | Outcome |
|---|---|---|
| R1 | A lease after "skip" undoes a drop or a delay | Corrected (section 16) |
| R2 | Release of a claim that does not exist; a failed release escapes | Corrected (section 8) |
| R3 | A call can save into another call's claim | Corrected (section 9) |
| R4 | A signature breaks the package rule | Corrected (section 5) |
| R5 | A replayed create has no object ID | Decision L31 |
| R6 | No phase 1 test runs the refuse and skip paths | Decision L32; propagation corrected |
| R7 | The hook types are not complete | Corrected (section 5) |
| R8 | Errors outside `StripeCalls` miss a header | Corrected (section 10) |
| R9 | A broken form gives `500` | Corrected (section 11) |
| R10 | Failures before and after the `try` | Corrected (section 8), and decision L33 |
| R11 | Two retry indexes; a short list retries forever | Corrected (section 19) |
| R12 | Unsupported parameters cannot be expressed | Corrected (section 11) |
| R13 | No place checks the key length | Corrected (section 11) |

**What it attacked and found sound:** the races (same key, confirm against cancel, two refunds, timer against refund), the lock order, a lost commit answer, and the lease against the timeouts.

## 24. Corrections

| What was first proposed | Who caught it | What changed |
|---|---|---|
| Cite `api.md` as evidence for the Stripe checks (Q5 A) | Product owner chose a new check | Four more wrong rules found (section 12) |
| `flows.md`: `charge_already_refunded` when 400 is left | Claude, while preparing Q5 | `400` with no `code` and `param: amount` |
| `api.md` A3 and section 4: `404` for an unknown card | Claude, while preparing Q5 | `400` |
| `observed-behaviour.md`: refunding too much gives `charge_already_refunded` | Stripe test mode | Marked as replaced |
| Diagrams in `flows.md` | Product owner saw one broken diagram | `;` ends a line in Mermaid; 6 diagrams repaired |
| Two statements need native SQL (earlier record) | Tests on PostgreSQL 18.4 | HQL can do both |
| "Queries are JPQL" in the LLD draft | Product owner's question about native SQL | "JPQL, or HQL where JPQL is not enough" |
| Each job waits one interval before its first run (round 6) | Claude, while explaining Q27 | Withdrawn: the restart test does not need it |
| "`stripe-java` sends a key when its retries are on" as the reason for "no key" | Product owner's doubt, then the SDK source | It sends one on **every** `POST` |
| The LLD draft, 13 points | Independent review | Section 23 |
| The control YAML "changed on disk after `f13de00`" (message from the earlier session) | `git diff` | It did not change |

## 25. Deferred

| Item | Owner |
|---|---|
| `spec.md`: guarantees, hook interfaces, test lists for the four build tickets | COM-113, next step |
| Jira: COM-113 names the separate phase 2 design session | Proposed with `spec.md`; needs the product owner's approval |
| Jira: COM-116 and COM-121 list the seven hook tests | The same |
| Phase 2 classes, control API code, journal queries, final `event` columns | Design session at the start of COM-119 |
| RFC 9457 errors for an unknown `/_control` path | COM-119 |
| Test image and its health wait | COM-119 |
| Names of the database variables, scripts, scaffold | COM-136 |
| Order-service decline branch | [COM-137](https://shubhamjagtap.atlassian.net/browse/COM-137) |

The three contract choices (`NOT_ALLOWED`, spent rules listed, key delete for every API key) are confirmed. Their reasons are in the [earlier record, section 18](2026-12-22-com-113-stripe-mock-design.md#18-control-api-endpoints-errors-and-contract-a8-a9-d4).

## 26. Unverified facts

| Fact | Status |
|---|---|
| The full `StripeCalls` example | Not compiled. Its parts were tested one by one |
| Mapping of `refund` and `webhook_delivery` | Not tested. The other four tables passed `ddl-auto: validate` |
| An empty `Idempotency-Key` header at Stripe | Not checked: the CLI adds its own key. stripe-mock treats it as no key |
| `Original-Request` on a replay | From Stripe's recorded traffic. The CLI did not show it, or `Idempotent-Replayed` |
| Release of a claim on a second connection after a lost one | By design of the pool; not tested |
| Spring Boot's default shutdown wait of 30 s | From knowledge. A test with a 3 s limit took about 7 s with a held call |
| `stripe-java` compares the signature time with the real clock | From knowledge |
| How production relays read a change log | General knowledge, for a side question only |

## 27. Reading list

- [`stripe-java` 31.2.0, `StripeRequest`](https://github.com/stripe/stripe-java/blob/v31.2.0/src/main/java/com/stripe/net/StripeRequest.java): a `POST` with no key gets a random one
- [`stripe-java` 31.2.0, `LiveStripeResponseGetter`](https://github.com/stripe/stripe-java/blob/v31.2.0/src/main/java/com/stripe/net/LiveStripeResponseGetter.java): how a status becomes an exception
- [ORD-I1-DEC-007 stripe-mock](../decisions/ORD-I1-DEC-007-stripe-mock.md)
- [Fault-testing guide](../fault-testing.md)
- [Java and Spring Boot coding standards](../../../development/java-spring-boot-coding-standards.md)
- Order-service [`lld.md`](../lld.md), sections 4.2, 8.1, 9 and 11
- [Stripe: idempotent requests](https://docs.stripe.com/api/idempotent_requests)
