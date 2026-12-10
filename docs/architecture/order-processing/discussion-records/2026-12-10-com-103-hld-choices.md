# Discussion record: COM-103 high-level design and its choices

> **Dates:** 2026-12-08 (design written), 2026-12-09 to 2026-12-10 (grilling session on the choices)
> **Ticket:** [COM-103](https://shubhamjagtap.atlassian.net/browse/COM-103), map [COM-91](https://shubhamjagtap.atlassian.net/browse/COM-91)
> **Output:** [`hld.md`](../hld.md), [`domain-and-states.md`](../domain-and-states.md), [`flows.md`](../flows.md); amendments to [ORD-I1-DEC-004](../decisions/ORD-I1-DEC-004-checkout-reservation-and-states.md), [ORD-I1-DEC-005](../decisions/ORD-I1-DEC-005-recovery-job-and-webhook.md), [ORD-I1-DEC-006](../decisions/ORD-I1-DEC-006-testing-observability-ids-errors.md); two lines in [`fault-testing.md`](../fault-testing.md) (F33)
> **Format:** grilling in rounds. Each question had context, a worked example, options and a recommendation mapped to its reasons. The product owner answered each one.

This record says what was decided and why. A reader must be able to defend each decision from this file alone. Choice IDs (C1, C1b, …) match [`hld.md`, section 12](../hld.md#12-choices-this-design-makes).

## Contents

1. [Decision summary](#1-decision-summary)
2. [Principles that recur](#2-principles-that-recur)
3. [How the design was written](#3-how-the-design-was-written)
4. [A declined payment that can still charge (C1, C1b)](#4-a-declined-payment-that-can-still-charge-c1-c1b)
5. [Unknown outcomes, young attempts and who confirms (C3, C9b, C9c)](#5-unknown-outcomes-young-attempts-and-who-confirms-c3-c9b-c9c)
6. [Provider statuses and bad tokens (C4, C5)](#6-provider-statuses-and-bad-tokens-c4-c5)
7. [Who owns the webhook (C6)](#7-who-owns-the-webhook-c6)
8. [Webhook events that need no action (C11)](#8-webhook-events-that-need-no-action-c11)
9. [Checkout lines (C7)](#9-checkout-lines-c7)
10. [One attempt per order (C8)](#10-one-attempt-per-order-c8)
11. [A replay of the same Pay key (C8a)](#11-a-replay-of-the-same-pay-key-c8a)
12. [The Pay request loses the race to recover (C9)](#12-the-pay-request-loses-the-race-to-recover-c9)
13. [Customer cancel: reason, repeats and wording (C2, C10, C10b)](#13-customer-cancel-reason-repeats-and-wording-c2-c10-c10b)
14. [Database outage (C11b, C11c)](#14-database-outage-c11b-c11c)
15. [Idempotency keys and the later cart service (C12, C12b, C12c)](#15-idempotency-keys-and-the-later-cart-service-c12-c12b-c12c)
16. [Duplicate orders (C13)](#16-duplicate-orders-c13)
17. [Corrections](#17-corrections)
18. [Deferred](#18-deferred)
19. [Unverified facts](#19-unverified-facts)
20. [Reading list](#20-reading-list)
21. [PR #19 review: fixes and choice C14](#21-pr-19-review-fixes-and-choice-c14)

## 1. Decision summary

| # | Decision | One-line justification |
| --- | --- | --- |
| C1 | A `DECLINED` attempt also records whether its PaymentIntent is closed. If it is open, the attempt is live | A declined PaymentIntent can still succeed (spike), so stock must stay reserved until it is closed |
| C1b | The `client_secret` never leaves the server and is never logged | It removes one of the three ways an open PaymentIntent could be charged, at no cost |
| C2 | A set `cancel_requested_at` always ends as `CUSTOMER_CANCELLED` | One rule for success, decline and never charged; the customer's request came first |
| C3 | A `CREATED` attempt past grace with no provider answer becomes `UNKNOWN`; the alert threshold is a config property | `UNKNOWN` is the watched state for "we do not know" |
| C4 | `canceled` = a cancel that worked; `requires_action` = never charged | No money moved in either case |
| C5 | Bad token format: `400`, no attempt. Provider rejects the token: never-charged path | A rejected confirm moves no money; the I1 core has one attempt per order |
| C6 | `ordering` owns the webhook endpoint; `payment` verifies and stores | One dependency direction, and the doorbell decision is order data |
| C7 | The same SKU on two lines: `400` that names the SKU | One line = one SKU = one reservation; defence in depth behind the cart's merge |
| C8 | A second Pay with a new key: `409 payment-already-attempted` | No second PaymentIntent for one order |
| C8a | A same-key Pay replay never calls the provider: `202` with the order while not final | Every reply is true when sent; Pay always has a committed state to answer from |
| C9 | A Pay whose guarded change lost answers from the current order | The loser is a no-op, and the shopper sees the truth |
| C9b | `recover` skips a young attempt for every trigger | One simple rule; a fast path gains little |
| C9c | Only the Pay request confirms; the token is never stored | A charge only at a time someone chose, under the order lock and expiry check |
| C10 | A repeat cancel changes nothing; the original reason stays | The goal is met or in progress; history stays true; cancel needs no key |
| C10b | Shopper word "Cancelling…" | Without it the shopper sees "Waiting for payment" after clicking Cancel |
| C11 | Verified events for an unknown order or an unused type: store, `2xx`, wake nothing | No redelivery can ever succeed |
| C11b | Database unavailable: `503` + `Retry-After` | It tells the client "temporary: retry with the same key" |
| C11c | A "Database outage" part in the HLD, including commits with an unknown result | The outage behaviour must be written, not assumed |
| C12 | The UI owns the checkout key in I1; later the cart service owns it as cart ID + version | The key protects only requests that carry the same key |
| C12b | The Pay key: one per order, kept under the order ID | C8, C8a and the outage answer need a stable Pay key |
| C12c | The cart-service key is recorded in the HLD, the COM-91 map and this record, not in the cart baseline | Each place has one job; the baseline preserves approved sources |
| C13 | No duplicate check on order content, and no soft warning | A shop wants every order; a reorder is often a manual retry |
| C14 | A cancel that arrives before the confirm is sent stops the confirm (added after the PR #19 review) | We do not take money we would refund at once |

## 2. Principles that recur

| Principle | Where it decided something |
| --- | --- |
| **Money first, then stock.** Stock is released only when no payment can still succeed (DEC-004 rule 13) | C1, C3, C4, C9c, outage |
| **The committed state is the truth.** Every reply and every decision reads it | C8a, C9, C10, outage |
| **Guarded changes make the second writer a no-op** (O9) | C9, C10, the webhook redelivery, the job after an outage |
| **Only one place moves money.** Confirm happens only in the Pay request | C9c, C8a, the T2/T3 outage rows |
| **A retry must be safe and must be told it is safe.** Same key, redelivery, or next job run | C8a, C11, C11b, C12, C12b |
| **The database enforces the rule where it can** (clean-schema preference) | C7 (`UNIQUE (order_id, sku)`), C8 (one attempt per order) |
| **Keep one dependency direction**, `ordering → payment` | C6 |
| **Prefer one simple rule over a special path** | C2, C9b, C10 |
| **Product goal: take every order a shopper wants** | C13 |

## 3. How the design was written

**Problem.** COM-103 asked for a high-level design built from the closed decisions DEC-001 to DEC-007. It needed context and module diagrams, the local deployment, an explicit invariants list, state machines with every exit, and sequence diagrams for the named flows.

**Forces.** The product owner set four rules during the session:
- "Don't read that skill that is an old one. Use your own understanding." The old staff-software-engineer skill and its templates were not used.
- "Refer to our style of writing an design that we have from your memory." The style is diagrams first, short text, the invariants list as the only long prose, and every HTTP status named and explained. The catalog `design.md` is the model.
- "But do mention all the invariants and edge cases required for the design, okay?"
- The work had to start from the latest `main`, because the product owner had not pulled the latest decision changes first.

**Decision.** Three documents:

| Document | Holds |
| --- | --- |
| `hld.md` | Invariants (stock, money, orders and recovery, webhooks, boundaries, tests), context, modules, data ownership, transactions, recovery, deployment, observability, security seams, edge cases EC1 to EC88, choices, gaps, later documents |
| `domain-and-states.md` | The domain model, design terms, state machines for the order, payment attempt, refund and stock reservation, the provider-answer mapping, the allowed combinations, the shopper words |
| `flows.md` | The HTTP statuses, then one sequence diagram per flow |

Where the decision records were silent or in conflict, the design made a choice and listed it in section 12 for the product owner to confirm. That list is the subject of the rest of this record.

**Rejected alternatives.**
- One large document. Rejected: the state machines and flows are long, and the companion split matches the ticket's three outputs.
- The old skill's HLD template. Rejected by the product owner.

**Accepted cost.** The Mermaid diagrams were checked by hand only. The CLI render was blocked in the session.

## 4. A declined payment that can still charge (C1, C1b)

**Problem.** DEC-004 rule 4 calls `DECLINED` final. Rule 13 releases stock only when no attempt is non-final. Rule 5 says a declined PaymentIntent "stays usable and can still succeed later", so it must be cancelled before the stock is released. If that cancel fails (F11), rule 4 lets the stock go while the PaymentIntent can still take money.

**Forces.**
- The COM-98 spike saw it: "Confirm a declined intent again → 200, same intent `succeeded`, new Charge" (`spikes/stripe/observed-behaviour.md`).
- After a decline, Stripe returns the PaymentIntent to `requires_payment_method` so that the customer can try again. It is not closed.
- The cancel call itself can fail, for example by a timeout.

**Who can confirm an open PaymentIntent in I1?** The product owner asked this ("how does that, hell, happen?"), because the first example said "someone confirms it with a good card".

| Path | Possible in I1? |
| --- | --- |
| Our own code confirms again (a bug, a confirm replay, E1 code shipped early) | Only through a bug. DEC-005 rule 9 forbids a confirm replay |
| Another process with our secret API key | Yes: a support script, or a second service on the account |
| A browser with the PaymentIntent's `client_secret` and Stripe.js | Only if the `client_secret` leaks. We confirm on the server, so the browser never needs it |
| The shopper on purpose | No. The shopper has only a token |

**Options.**

| Option | How it works | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- |
| (a) `DECLINED` + `intentClosed` | The attempt keeps `DECLINED` and records a separate fact "PaymentIntent closed". Live = `CREATED`, `UNKNOWN`, or `DECLINED` with the PaymentIntent open | Keeps the decline code; rules 4, 5 and 13 all hold; the release rule is unchanged | One column (COM-104) | **Chosen** |
| (b) Keep `CREATED` until the cancel works | No `DECLINED` until the PaymentIntent is closed | No new column | Loses the decline code; the decline looks like "no answer" | Rejected |
| (c) A new state `DECLINED_OPEN` | One more state | Explicit | One more state in every table and test helper, for the same meaning as (a) | Rejected |
| C1b: forbid `client_secret` leaving the server | An invariant (B5) | Removes the leak path | None | **Chosen** |

```mermaid
stateDiagram-v2
    [*] --> CREATED
    CREATED --> DECLINED: 402 card error
    state DECLINED {
        [*] --> intent_open
        intent_open --> intent_closed: PaymentIntent cancel worked
    }
    note right of DECLINED
        intent_open counts as live:
        stock stays reserved,
        order stays due, cancel gets 202
    end note
```

**Decision.** (a), and C1b yes.

**Worked example.**
1. The order is ₹1,499 for one `SKU-MUG`. The provider replies `402 card_declined`.
2. We save `DECLINED`, with the PaymentIntent open.
3. Our cancel call times out.
4. The order stays `AWAITING_PAYMENT` with the mug reserved and the order due, using backoff.
5. `recover` retries the cancel. When it works: `intentClosed`, `CANCELLED (PAYMENT_DECLINED)`, then the stock is released.
6. If the cancel is refused because the payment succeeded, the success rule (DEC-005 rule 12) applies.

Without (a), the sweep would release the mug at step 4. A later confirm through one of the paths above would leave us with money for an order we cannot fill.

**How the design already carries (a).**

| Place | What it does |
| --- | --- |
| `domain-and-states.md` §1, §2, §4, §8 | `intentClosed` on the attempt, the live-attempt definition, the composite state, the allowed combination `AWAITING_PAYMENT` + `DECLINED` + open + `ACTIVE` |
| `flows.md` §3 | The decline is saved before the cancel call; a failed cancel keeps the order due |
| `hld.md` §7 | The `recover` branch "DECLINED, PaymentIntent open → cancel PaymentIntent" |
| M7, DEC-004 rules 13 and 16 | The release rule and the cancel `202` read "live", so they need no change |

**Accepted cost.** Stock stays reserved longer, but only when the cancel call itself fails. This is the same trade-off as DEC-004 cost 2.

**Reviewer questions.**
- *If only a bug can confirm again, why pay for this?* The cost is one column and a retry, and only after a failed cancel. The loss it prevents is a charge for an order we cannot fill. Rule 5 already chose "cancel before release"; C1 only makes the states match it.
- *Does `DECLINED` stop being final?* No. The attempt's money outcome is final. The PaymentIntent closure is a separate fact.
- *What happens to E1?* In E1 the PaymentIntent is reused after a decline (DEC-004 rule 5), so it stays open on purpose. The attempt is not live then, because E1's next attempt owns it. E1 must restate this when it is designed.

**Links.** DEC-004 rules 4, 5 and 13; F11; COM-98 spike; B5; `hld.md` C1 and C1b.

## 5. Unknown outcomes, young attempts and who confirms (C3, C9b, C9c)

**Problem.** Three gaps hang together:
- A `CREATED` attempt is past the grace period, and the provider gives no answer. Which states? (C3)
- `flows.md` §4 said "the webhook can win while the request still waits", but the `recover` flowchart skips young attempts. (C9b)
- May `recover` ever confirm? (C9c)

**Forces.**
- **The grace period** (DEC-004 rule 15) is about twice the total provider call time, every SDK retry included. Example: one call up to 10 s with 2 retries is about 30 s in total, so the grace period is about 60 s. COM-106 sets the value.
- **A young attempt** is a `CREATED` attempt with `now − created_at` less than the grace period. Its request may still be inside its provider calls.
- **The grace period exists** to stop `recover` from acting on a payment in flight. Without it, `recover` would see `requires_payment_method` with no error while the confirm is still on its way, cancel the PaymentIntent and release the stock. That is the lock-order race in `flows.md` §10.
- T2 sets `next_check_at = created_at + grace`. A sweep before then skips the order.

**Options.**

| Option | How it works | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- |
| C3 (a) `UNKNOWN` + `PAYMENT_UNKNOWN` + backoff | Past grace with no answer, the attempt becomes `UNKNOWN` | The gauge and the 6-hour alert watch it; the shopper sees "Checking payment" | None new | **Chosen**, alert threshold as a config property |
| C3 (b) Keep `CREATED`, retry quietly | No state change | — | A stuck payment hides in a state no alert watches | Rejected |
| C9b (a) Skip young attempts for every trigger | One rule: "a young attempt belongs to its request" | Simple; one test path | `recover` settles first only when the request is slower than grace, or after a `202` | **Chosen** |
| C9b (b) A success-only fast path | For a young attempt, apply only `succeeded`, which is never ambiguous | Confirms up to about 60 s sooner, but only if the request died | One more branch, more F18 and F25 variants | Rejected: little gain |
| C9c invariant | Only the Pay request confirms; `recover` never confirms; the token is never stored | Money moves only at a chosen time, under the order lock and expiry check (M5) | None | **Chosen** (M15) |

**Decision.** C3 (a), C9b (a), C9c yes.

**How `recover` handles an unknown attempt.** The product owner checked their understanding, and this was confirmed with one refinement:
- The job and the webhook doorbell both call the same `recover`.
- Each run that gets no answer moves `next_check_at` to the next backoff step: 30 s, 1 m, 2 m, 5 m, 15 m, then hourly.
- `recover` does not select orders by state. It claims any due order, locks it, reads the attempt, and picks a branch from the attempt state:
  - `UNKNOWN` (or `CREATED` past grace) with a PaymentIntent ID: retrieve;
  - without an ID: replay the create with the same key.
- The final write is guarded on the expected state.
- The alert reads the age of the oldest `UNKNOWN` attempt.

**Worked example: case 4, a stalled request.**
1. The shopper clicks Pay. T2 commits `CREATED`.
2. The create call works, and T3 saves `pi_123`.
3. The thread stalls before its confirm reaches Stripe, for example in a long GC pause, and the grace period ends.
4. `recover` retrieves `pi_123`: `requires_payment_method`, no error. It cancels the PaymentIntent: `NOT_CHARGED`, `CANCELLED (PAYMENT_NOT_COMPLETED)`.
5. The confirm then reaches Stripe and fails, because a `canceled` PaymentIntent never succeeds (seen in the spike).
6. The thread's guarded write matches 0 rows. It answers from the current order (C9).

If the late confirm reaches Stripe **before** our cancel, the cancel is refused because the payment succeeded, and the success rule applies. Both orders are safe.

**Accepted cost.** A shopper whose request stalls past grace loses the order without being charged. This is rare, and E1 later allows paying again on the same order.

**Reviewer questions.**
- *The product owner first thought `recover` cancels because it has no token. Is that the reason?* No. It cancels because of the never-charged rule, the grace assumption that the request is dead, and money first. It would not confirm even with a token (C9c).
- *Why not store the token so that `recover` can finish the payment?* A `ctoken_` works only once (spike). Confirming from `recover` could charge after the 10-minute hold, at a time nobody chose. Not storing it also keeps payment data out of our database.
- *Is the grace period a guarantee?* No, it is an estimate. That is why the guarded change and C9 exist for a request that is slower than grace.

**Links.** DEC-004 rules 14 and 15; DEC-005 rules 8, 9, 11, 12 and new rule 13; M15; EC26, EC27a, EC31, EC35; F18, F24, F25.

## 6. Provider statuses and bad tokens (C4, C5)

**Problem.** The provider-answer table did not map two PaymentIntent statuses, and the design did not say what a bad payment token does.

**Forces.**
- `canceled` appears when our cancel worked but its reply was lost (an F11 variant).
- `requires_action` means 3-D Secure, which the I1 core tokens do not trigger.
- A token can be bad in format (`abc`, empty), which we can check before any call. It can also have a good format and be rejected by the provider: `400 resource_missing` on confirm, a `4xx` but not the `402` card error.

**Options.**

| Option | How it works | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- |
| C4 `canceled` (a) as a cancel that worked | `DECLINED` closed if `last_payment_error`, else `NOT_CHARGED` | A `canceled` PaymentIntent can never charge, which is what the cancel was for | None | **Chosen** |
| C4 `canceled` (b) unexpected state + alert | — | — | Alerts on a normal lost-reply case | Rejected |
| C4 `requires_action` (a) never-charged rule | Cancel, `NOT_CHARGED`, release | Closes the risk; a refused cancel goes to rule 12 | None | **Chosen** |
| C4 `requires_action` (b) `UNKNOWN` | — | — | Holds stock for a state we can settle | Rejected |
| C5 (a) format check + never-charged path | Bad format: `400`, no attempt. Provider rejects: cancel, `NOT_CHARGED`, `PAYMENT_NOT_COMPLETED` | Cheap guard; uses an existing rule | Shopper checks out again in I1 core | **Chosen** |
| C5 (b) `400` and keep the order open | Allow another Pay | Friendlier | Breaks one attempt per order; needs E1 early | Rejected |

**Decision.** (a) for each.

**Worked example.** The UI sends `"paymentToken": "pm_expired123"`.
1. T2 commits `CREATED`.
2. The create works, and T3 saves the ID.
3. Confirm returns `400 resource_missing`. The card was never tried.
4. `recover` (or the request) cancels the PaymentIntent: `NOT_CHARGED`, `CANCELLED (PAYMENT_NOT_COMPLETED)`.

**Accepted cost.** In the I1 core, a rejected token costs the shopper a new checkout.

**Reviewer questions.**
- *Why check the format at all?* It stops junk before we spend the only attempt the order has.
- *Can `requires_action` happen in I1?* Only through a stripe-mock rule or a bug. The rule exists so that no status is unmapped.

**Links.** DEC-005 rules 11 and 14; EC14, EC15, EC24, EC25.

## 7. Who owns the webhook (C6)

**Problem.** The doorbell (DEC-005 rule 4) has two kinds of work:
- `payment` work: verify the signature and store the event;
- `ordering` work: read the order state and set `next_check_at`.

One module must own the endpoint.

**Forces.**
- `ordering → payment` already exists through `PaymentGateway`.
- Rule 7 decides from the order state: payment events skip a `CONFIRMED` order, and refund events always wake the order.
- Rule 4 needs the event insert and the `next_check_at` change in one commit, before the `2xx`.
- I2 will split `payment` out.

**Options.**

| Option | How it works | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- |
| (a) `ordering` owns the endpoint | `ordering` passes the raw body and header to a `payment` use case, which verifies, stores and returns the order ID; `ordering` applies rule 7 and commits | One dependency direction, enforced by architecture tests; rule 7 stays with order data; the secret stays in `payment`; one commit; the `payment` use case moves out unchanged at I2 | The HTTP endpoint moves at I2 | **Chosen** |
| (b) `payment` owns it and calls an `ordering` port | `ordering` implements a port that `payment` defines | Endpoint already in place for I2 | `payment` must know rule 7 (order logic), and a runtime cycle hides behind the port | Rejected |

**Decision.** (a). The product owner asked for the full reason to be written, because it is an architecture decision. It is in `hld.md` §4.

**Worked example.**
1. `payment_intent.succeeded` arrives.
2. `ordering` passes it to `payment`, which verifies it, inserts the event (the unique `event_id` drops duplicates), and returns the order ID from `metadata.order_id`.
3. `ordering` sees the order is not `CONFIRMED`. It sets `next_check_at = now` and commits with the event row.
4. It replies `200` and submits `recover` to the `payment-resolver` pool.

**Accepted cost.** The endpoint moves when `payment` becomes a service.

**Reviewer questions.**
- *Does `ordering` see the signing secret?* No. It passes bytes through.
- *Why not let `payment` publish an in-process event?* That is (b) with an event bus in place of a port. `payment` would still decide which orders to wake.

**Links.** DEC-005 rules 4, 6 and 7; B1; `hld.md` §4 and §5.

## 8. Webhook events that need no action (C11)

**Problem.** Rule 4 relies on redelivery after a non-`2xx`. Two kinds of verified event can never lead to action: an event for an unknown order, and an event of a type we do not use.

**Forces.**
- Unknown orders arise after `./dev reset` or a Testcontainers restart, from a second system on the same test account, or from a Dashboard refund on a payment that is not ours.
- Within our design, a `payment_intent.*` event for our own order always finds it. T2 commits before create (rule 14), and T3 saves the ID before confirm.
- Stripe retries a non-`2xx` for days (see [Unverified facts](#19-unverified-facts)).

**Options.**

| Option | How it works | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- |
| (a) Store, `2xx`, `WARN` + counter for an unknown order, `DEBUG` for an unused type, wake nothing | — | Evidence kept; no useless retries; a second system becomes visible | One row per event | **Chosen** |
| (b) `404` or another `4xx` | — | — | Days of redelivery that can never succeed; false delivery alerts | Rejected |
| (c) `2xx` without storing | — | Quiet | Evidence lost | Rejected |

**Decision.** (a). Also: the endpoint subscribes only to the event types we use. A bad signature still gets `4xx` and is not stored. A database failure still gets `5xx`.

**Worked example.** After `./dev reset`, stripe-mock redelivers `payment_intent.succeeded` for `pi_123` with an order ID that does not exist. We store it, log `WARN`, count it, and reply `200`.

**Reviewer questions.**
- *Could `WARN` hide a real bug?* The counter makes repeats visible. In production, a steady count would point to a second system on the account.

**Links.** DEC-005 rule 4; W1, W2, W4; EC70, EC71.

## 9. Checkout lines (C7)

**Problem.** The checkout reserves one conditional update per line, in SKU order. It writes one line and one reservation per line. No rule covered two lines with the same SKU.

**Options.** The cart holds 2 + 1 of `SKU-TEE-M`, and `on_hand` is 5.

| Option | How it works | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- |
| (a) Refuse: `400` that names the SKU | Validation before any database work | One line = one SKU = one reservation; allows `UNIQUE (order_id, sku)`; the stored order equals the request | The client must merge lines | **Chosen** |
| (b) Merge on the server | One line of qty 3 | Lenient | Hides a client bug; the stored lines differ from the request, so the fingerprint needs a merge rule | Rejected |
| (c) Accept as sent | Two updates of one row, two reservations | No validation | Every later step handles split rows; a unique constraint would turn it into a `500` | Rejected |

**Decision.** (a). The product owner added the context: "in my cart design … if the same item is added more than once, then those get merged. That merging job is done by the cart service, so we can add this validation from our side … just to be on the safer side." I1 has no cart service (the cart lives in the UI's `localStorage`), so until then this check is the only server-side guard.

**Reviewer questions.**
- *Why `400` and not `422`?* The request shape is wrong. Nothing about stock or price is wrong.
- *Do `qty ≤ 0` and empty lists follow the same path?* Yes, as EC5. COM-105 fixes the statuses.

**Links.** DEC-004 rules 8 and 19; EC5.

## 10. One attempt per order (C8)

**Problem.** DEC-004 rule 5 allows one attempt per order in the I1 core, but no reply was named for a second Pay with a **new** key.

**Forces.** A second key comes from two tabs, a UI that lost its key, a client bug or a script. Without a rule, the second request creates a second PaymentIntent and can charge twice.

**Worked example: two tabs.**

| Time | Tab A, key `KA` | Tab B, key `KB` |
| --- | --- | --- |
| 10:00:00.000 | T2 locks the order, no attempt, commits `CREATED` | |
| 10:00:00.010 | create, confirm | T2 waits for the lock |
| 10:00:00.020 | | Gets the lock, sees an attempt: `409 payment-already-attempted`, no provider call |

**The T2 checks, in order, under the order lock.**

| # | Check | Reply if it fails |
| --- | --- | --- |
| 0 | Token format (before the lock) | `400` |
| 1 | Key already used? | Replay (C8a) |
| 2 | Order `AWAITING_PAYMENT`? | `409 order-not-payable` |
| 3 | Clock after the lock, before `expiresAt`? | `409 reservation-expired` |
| 4 | No attempt yet? | `409 payment-already-attempted` |

Check 4 is needed as well as check 2. After C1, a declined order with an open PaymentIntent is still `AWAITING_PAYMENT`.

Because check 2 runs first, a second Pay with a new key gets `payment-already-attempted` only while the order is still `AWAITING_PAYMENT`. Once the first payment has moved the order on, it gets `order-not-payable`. The PR #19 review found that F33 (a) assumed one type; the test now accepts either.

**Options.**

| Option | How it works | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- |
| (a) `409 payment-already-attempted`, lock + database constraint | Two layers | No second charge; cheap refusal; a clear problem type the UI can act on | None | **Chosen** |
| (b) Treat the new key as a replay | Return the existing result | Fewer errors | Blurs what a key means; hides client bugs | Rejected |
| (c) Allow a new attempt after a final one | — | Retry after a decline | That is E1, out of I1 core | Rejected |

**Decision.** (a). COM-104 adds "one attempt per order". E1 relaxes it to a partial unique index on non-final attempts.

**Links.** DEC-004 rules 5 and 14; M1; F33 (a); EC12, EC13.

## 11. A replay of the same Pay key (C8a)

The product owner asked for this section to carry extra detail.

**Problem.** The shopper clicks Pay. The request reaches us, but the reply never reaches the browser (a timeout, a reload, a dropped network). The UI sends the same key and body again. This is not a second attempt (C8). It is the same request, and we must answer it again without charging again.

**What the server holds when the replay arrives.** T2 commits the attempt as `CREATED`, with the Pay key, before any provider call (DEC-004 rule 14). A replay therefore always finds the attempt by its key, and that attempt is the source of truth.

**Forces.**
- A replay must never charge again.
- The not-final phase can be short (the request is still inside its calls) or long (`UNKNOWN` for up to 6 hours, C3).
- The text written in the earlier session said `409 idempotency-key-in-progress`. Its goal was "one problem type for still running keeps checkout and Pay the same for the UI".
- Checkout and Pay differ in one real way:
  - Checkout commits nothing while it runs (DEC-004 rule 2), so there is no resource to point to. `409 in-progress` is the only honest reply.
  - Pay commits its attempt and order before the provider call, so there is always a state to answer from.
- Many HTTP clients treat `409` as an error that must not be retried (see [Unverified facts](#19-unverified-facts)).

**Worked example.** The ₹1,499 order, key `KP`, token `pm_visa`.

| Time | What happens |
| --- | --- |
| 10:00:00 | T2 commits `CREATED` (key `KP`), then calls create and confirm |
| 10:00:04 | The browser times out at 4 s and retries with `KP`: **Replay 1** |
| 10:00:09 | The confirm reply is lost. The server saves `UNKNOWN` and replies `202`; that reply is lost too |
| 10:00:30 | The shopper reloads; the UI retries with `KP`: **Replay 2** |
| 10:02:00 | `recover` retrieves `succeeded`: `CONFIRMED` |
| 10:05:00 | The UI retries again with `KP`: **Replay 3** |

```mermaid
sequenceDiagram
    actor S as Shopper UI
    participant O as ordering
    participant DB as PostgreSQL
    S->>O: Pay, key KP (Replay 2)
    O->>DB: find the attempt by KP
    DB-->>O: attempt UNKNOWN, order PAYMENT_UNKNOWN
    Note over O: no provider call
    O-->>S: 202 with the current order ("Checking payment")
    S->>O: Pay, key KP (Replay 3, after recover)
    O->>DB: find the attempt by KP
    DB-->>O: attempt SUCCEEDED, order CONFIRMED
    O-->>S: 201 with the current order
```

**Options.**

| Option | Replays 1 and 2 | Replay 3 | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- | --- |
| (a) The earlier text | `409 idempotency-key-in-progress` | `201` (C9) | Same problem type as checkout | False at Replay 2: no request is in progress, only the payment is pending. `409` for hours during `UNKNOWN`. Clients may stop retrying | Rejected |
| (b) Answer from the current state | `202` with the current order | `201` (C9) | Every reply is true when sent. No new UI path: the UI already handles `202` from Pay. No "in progress" lock for Pay: the attempt row is the lock, and a crashed request needs no special case | Pay and checkout use different "wait" codes | **Chosen** |
| (c) Save the first reply and send it again | Replay 1: nothing saved yet, so it needs a rule. Replay 2: the saved `202` | The saved `202`, stale | Classic idempotency store | Stale answers; still needs a rule for Replay 1 | Rejected |
| (d) Run the provider steps again | — | — | — | Relies on Stripe keys (about 24 h) to stop a second charge, and DEC-005 rule 9 forbids a confirm replay | Rejected |

**Decision.** (b).

| Current state | Reply |
| --- | --- |
| Attempt `CREATED` or `UNKNOWN` | `202` with the current order |
| Attempt `DECLINED` (PaymentIntent open or closed) | `402`, as the first reply did and as Stripe replays a saved `402` |
| Attempt `NOT_CHARGED` | The cancelled order (COM-105 names the status) |
| Attempt `SUCCEEDED` | `201` for `CONFIRMED`, else the cancelled order with its refund |

The PR #19 review found that "not final" was ambiguous for a `DECLINED` attempt whose PaymentIntent is still open (C1): the attempt is final, but the order is not. The table now keys the reply on the attempt state, so that case gets `402`.
| Same key, different body | `422` (the fingerprint rule is map fog) |

**Thought process.** The question was not "which code is nicer". It was "what is true when the replay arrives". At Replay 1 the request may still run. At Replay 2 it has finished, and only the money is pending. A single reply that is true at both moments is "accepted, not final yet": `202`. Checking whether a request is still running would need an "in progress" record with a lease, and a crashed request would leave it stuck. With (b), the attempt row answers every replay the same way, whether its request is alive, finished or dead. The difference from checkout is principled: checkout has no committed resource while it runs, so it keeps `409 in-progress`.

**Accepted cost.** The UI handles two different "wait" replies: `409 in-progress` from checkout and `202` from Pay. Both lead to the same UI action: load the state and poll.

**Reviewer questions.**
- *Is `202` for a replay that never started anything new misleading?* No. `202` means "accepted, result not final". It does not mean "created". The body is the order, which is the resource the client needs.
- *What if the original request is still mid-call when Replay 1 arrives?* Replay 1 reads `CREATED` and replies `202`. The original thread later replies too. Both replies are true, and neither calls the provider twice.
- *Does this weaken the idempotency fog item?* It shrinks it. Only checkout needs the "in progress" lock now.

**Changes made.** `hld.md` EC13 and the C8a row; `flows.md` §2; F33 (b) now expects `202` (it expected `409 idempotency-key-in-progress`), and F33 (a) names `409 payment-already-attempted`; DEC-004 rule 20; DEC-006 marks `idempotency-key-in-progress` as checkout only.

**Links.** DEC-004 rules 14 and 20; DEC-005 rule 9; M1, O11; EC13; F33.

## 12. The Pay request loses the race to recover (C9)

**Problem.** The Pay thread (from the confirm reply) and `recover` (from a retrieve) can both learn one result. Each saves it with a guarded change, for example `UPDATE payment_attempt SET status = 'SUCCEEDED' … WHERE id = :id AND status IN ('CREATED', 'UNKNOWN')`. What does the Pay thread do when its guard matches 0 rows?

**Forces.** Under C9b, the race happens only when the Pay thread is slower than the grace period (a GC pause, a starved thread, a lock or connection wait), or after it replied `202`.

**Worked cases.** The ₹1,499 order, grace 60 s, the Pay thread stalls past grace.

| Case | `recover` did first | The Pay thread holds | Pay reply |
| --- | --- | --- | --- |
| 1 | `succeeded` → `CONFIRMED`, allocated | Success | `201` with `CONFIRMED` |
| 2 | Cancel requested; `succeeded` → `CANCELLED (CUSTOMER_CANCELLED)` + refund | Success | The cancelled order, refund pending (COM-105 names the status) |
| 3 | Decline → `DECLINED`, PaymentIntent cancelled → `CANCELLED (PAYMENT_DECLINED)` | `402` | `402` with the order |
| 4 | Stalled before confirm; never charged → cancelled → `PAYMENT_NOT_COMPLETED` | The confirm fails at Stripe | The cancelled order; no money moved |

**Options.**

| Option | How it works | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- |
| (a) Change nothing, re-read, answer from the current state | Same mapping as C8a | The truth; one reply rule for all Pay answers (O11) | None | **Chosen** |
| (b) Return an error (`409`, `500`) | "My write lost" | — | Case 1: a paid shopper sees a failure | Rejected |
| (c) Overwrite with the thread's result | — | — | Case 4: overwrites a true `NOT_CHARGED`; breaks O9 | Rejected |

**Decision.** (a). Also C9b (a), see section 5.

**Reviewer questions.**
- *Can the Pay thread's view ever be more correct than the committed state?* No. The committed state comes from a retrieve, or from a guarded write that won. The thread's view can only be older.

**Links.** O9, O11; DEC-004 rule 20; EC26, EC27, EC27a.

## 13. Customer cancel: reason, repeats and wording (C2, C10, C10b)

**Problem.** DEC-004 rule 16 covered a cancel with no live attempt (cancel at once), a cancel with a live attempt (`202`, settle the money first), and a cancel after `CONFIRMED` (`409`). Three gaps remained:
- the reason when a pending cancel ends in a decline;
- a cancel on an order that is already `CANCELLED`, or a second cancel while one is pending;
- what the shopper sees while a cancel waits.

**Forces.** A cancel reaches a `CANCELLED` order in four ways: a lost `200` and a retry; expiry first; a decline first on an old page; a second click after a `202` that `recover` finished.

**Options.**

| Option | How it works | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- |
| C2 (a) `CUSTOMER_CANCELLED` | Every outcome after a cancel request | One rule, matching DEC-005 rules 11 and 12 | The order reason no longer says "declined"; the attempt still does | **Chosen** |
| C2 (b) `PAYMENT_DECLINED` | — | Records the decline on the order | Two rules for one situation | Rejected |
| C10 (a) No change; reply with the current order and its original reason; a repeat while pending gets `202` and keeps the first `cancel_requested_at` | — | The goal is met; history stays true; cancel is naturally idempotent, so it needs no key | None | **Chosen** |
| C10 (b) `409 order-not-cancellable` | — | — | A false error for a met goal | Rejected |
| C10 (c) Rewrite the reason to `CUSTOMER_CANCELLED` | — | — | Rewrites history; analytics count an expiry as a customer cancel | Rejected |
| C10b "Cancelling…" | A shopper word while `cancel_requested_at` is set and the order is not final | The page matches what the shopper did | None | **Chosen** |

**The product owner's follow-up.** "Because 202, I think it is created … it may show that, 'Okay, we created two cancellation requests.'" Answer:
- `202` is **Accepted** ("not final yet, check again"). **Created** is `201`.
- No cancellation row exists. A cancel sets one field on the order, `cancel_requested_at`, and the path `/cancellation` is singular.
- A second request finds the field set, keeps the first value, and writes nothing. Both `202` replies carry the same order body with the same `cancelRequestedAt`, so the UI can see it is the same request.

This question exposed the missing shopper word, C10b.

**Worked example.**

| Time | Action | Reply |
| --- | --- | --- |
| 10:03:00 | Cancel #1, live attempt: `cancel_requested_at = 10:03:00` | `202`, `cancelRequestedAt: 10:03:00` |
| 10:03:20 | Cancel #2 | `202`, the same body, nothing written |
| 10:04:10 | `recover` settles: never charged → `CANCELLED (CUSTOMER_CANCELLED)` | — |
| 10:05:00 | Cancel #3 | The cancelled order (COM-105 names the status) |

Expiry case: `expiresAt` was 10:10. The sweep sets `CANCELLED (RESERVATION_EXPIRED)` at 10:10:20. A cancel at 10:12 gets the order with reason `RESERVATION_EXPIRED`, unchanged.

**Reviewer questions.**
- *Why does `CONFIRMED` still get `409` when `CANCELLED` does not?* For a `CONFIRMED` order the shopper's goal is not met. Cancel after confirmation is out of I1 scope (O7).

**Links.** DEC-004 rule 16; DEC-005 rules 11 and 12; EC44, EC46, EC47; `domain-and-states.md` §9.

## 14. Database outage (C11b, C11c)

**Problem.** The product owner asked: "Our core reliability is guaranteed primarily by our database, so what if any sort of requests comes … when our core DB is down or can't serve the db requests?" The callers are checkout, Pay, status reads, cancel, the recovery job and webhooks.

**Forces.**
- The database is the only record of truth. When we cannot commit, we must not move money or stock.
- The design already commits the record before the provider call (rule 14) and never calls the provider inside a transaction.
- A commit can fail **after** the database stored the data: the reply was lost, not the data. A side agent raised this after the first draft.
- On 2026-12-03 (COM-33) the product owner removed Catalog's `503` mapping, and COM-90 still has an open conflict about it.

**The strategy for each caller.**

| Caller | Fails at | What is true | Reply | Recovers by |
| --- | --- | --- | --- | --- |
| Checkout | T1 | Nothing committed, or committed with the reply lost | `503` | Same-key retry (C12); finds the order through the idempotency record if it was stored |
| Pay | T2 | No attempt, or the attempt committed with the reply lost; no provider call either way | `503` | Same-key retry (C12b) |
| Pay | T3 | A PaymentIntent exists; no confirm (confirm needs a saved ID) | `503` | `recover` replays the create or retrieves, then cancels: never charged |
| Pay | T4 | Money may have moved | `503` | `recover` after grace, and the webhook redelivery |
| Read | Query | — | `503`, no cache | Retry. A stale "Waiting for payment" after a payment would be false |
| Cancel | Its transaction | Nothing changed, or saved with the reply lost | `503` | Retry; idempotent (C10) |
| Webhook | Insert | The signature is still checked first | `503` | Redelivery; a duplicate after a stored commit is a no-op (W2) |
| Job | Claim or apply | No change, or a guarded change saved | `ERROR` log, metric | The next run |

```mermaid
flowchart LR
    REQ["Request"] -->|"commit fails or result unknown"| R503["503 + Retry-After<br/>no provider call"]
    R503 -->|"same key"| REQ
    WH["Webhook"] -->|"store fails"| W503["503"] -->|"redelivery"| WH
    JOB["Job run"] -->|"fails"| LOG["ERROR + metric"] -->|"30 s"| JOB
```

**A commit whose result is unknown.** Only the T2 and T3 rows cost the shopper. An example:
1. The attempt is stored, but the service sees an error, so it replies `503` and never charges.
2. Retries with the same key find the attempt and get `202` (C8a never calls the provider).
3. After grace, `recover` makes the first create, finds it never charged, and cancels it.
4. The order ends `CANCELLED (PAYMENT_NOT_COMPLETED)`, and the shopper checks out again.

No money moves. The end state is the same as F24. This is EC87.

**Options for the status code.**

| Option | Gains | Costs | Verdict |
| --- | --- | --- | --- |
| (a) `503 Service Unavailable` + `Retry-After` + `service-unavailable` | Tells the client "temporary: retry with the same key", the safe action for checkout, Pay and cancel | Differs from Catalog today | **Chosen**: "go for 503 with its valid reason" |
| (b) `500`, as Catalog now | Same as Catalog | Reads as a defect; the client cannot know a retry is safe | Rejected for order processing |

COM-90 is not decided by this. Catalog keeps `500` until the product owner reviews COM-90.

**Side effects accepted or handled.**
- Holds last longer, because expiry cannot run. This is the same trade-off as DEC-004 cost 2.
- A backlog after a long outage: 50 orders per 30 s is about 100 a minute. The job runs again at once after a full batch (COM-106).
- Fail fast: a bounded Hikari `connectionTimeout` and a statement timeout (coding standard §6).
- Readiness: the readiness group is configured to include the database check.
- An alert "Database unavailable".

**When a job run fails.** The product owner asked what "the task keeps running after a run throws" means, and what the job does when the database fails.

- **The concern.** The job has no caller to send a `503` to. Its "reply" is what happens to the *next* run. If a failure stopped the scheduler, nothing would expire holds or settle payments again, and no request would notice. This is a silent stop, and it is worse than a failed run.
- **What Spring does.** For a repeating `@Scheduled` task, Spring catches the failure, logs it and keeps the schedule. This was checked in the Spring source after the session.
- **What our job does (first guard, not relying on Spring):**
  - The claim query fails (database down): catch it, log `ERROR`, count it, end the run. Nothing was claimed, so nothing is lost. The next run 30 s later tries again.
  - `recover` fails for one order: catch it per order, go on with the batch. That order's lease runs out and it is due again.
- **The worse case is a hang, not a throw.** With `fixedDelay`, a hung run blocks every later run. Every call in a run has a deadline: the statement timeout, the pool wait and the provider timeouts.
- **Catch every cause.** A gauge "time since the last finished job run" and an alert "Recovery job stalled" fire whatever the reason.

Worked example: the database goes down at 10:00:00.
1. The run at 10:00:10 fails at the claim query: `ERROR` log, the failed-runs counter goes up, the run ends.
2. Runs at 10:00:40, 10:01:10 and later fail the same way. After several failed runs, "Database unavailable" fires.
3. The database returns at 10:05:00. The run at 10:05:10 claims 50 due orders. Because the batch was full, the job runs again at once until fewer than 50 are due.
4. Holds that passed `expiresAt` during the outage expire now. Payments in `UNKNOWN` are retrieved.

**Decision.** C11b `503`. C11c "a big yes": a "Database outage" part in `hld.md` §7, O12, and EC78 to EC88.

**Reviewer questions.**
- *Could the Pay thread call the provider after an unknown commit?* No. After any commit error, no provider call follows (O12). That is why a stored-but-unconfirmed T2 ends never charged and not charged twice.
- *Why no cached order reads?* A stale state about money is worse than "try again".
- *Does the job crash during an outage?* No. A run fails, logs, and the next run tries again. State lives in the database, so no catch-up state is lost.
- *What if the job itself stops?* See "When a job run fails" below.

**Links.** DEC-005 rule 15; DEC-006 (errors); O12; EC78 to EC88; COM-90 (Catalog, not affected); coding standard §6.

## 15. Idempotency keys and the later cart service (C12, C12b, C12c)

**Problem.** O1 ("one checkout key gives at most one order") protects only requests that carry the same key. The rule for when the UI makes a key decides whether O1 works. The outage answer ("retry with the same key") depends on it too.

**Options.**

| Option | How it works | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- |
| (a) The UI makes the key at "Place order" and keeps it with the cart in `localStorage` | Same key for clicks, retries, reloads, `503` and other tabs; a new key after a cart change or a final reply (`201`, `422 price-changed`, insufficient stock); the button is disabled while running | Works in I1 with no server cart | Not shared across devices | **Chosen for I1** |
| (b) A new key per click | — | — | Each double-click or reload makes an order and reserves stock again | Rejected |
| (c) The server makes the key from a cart ID | — | Works across devices | I1 has no server cart | **Deferred to the cart service**, refined below |

**The product owner on option (c):** "This is actually the responsibility of the cart service, to me: to generate a unique cart ID for every new cart and use that as the idempotency key."

**The refinement: cart ID + cart version.**

| Step | Cart | Key = cart ID | Key = cart ID + version |
| --- | --- | --- | --- |
| 1 | `C7` v3: 2 mugs, checkout | `C7` → `O1` | `C7:v3` → `O1` |
| 2 | Reply lost; retry | `C7` → `O1` ✔ | `C7:v3` → `O1` ✔ |
| 3 | Adds a plate (v4), checks out | `C7`, different body → `422`, the shopper is stuck | `C7:v4` → new checkout ✔ |
| 4 | After `O1`, a new cart | Needs a new ID anyway | The cart is consumed; the new cart is `C8` ✔ |

The Pay key stays order-scoped, because Pay acts on an order, not a cart.

**C12b, the Pay key.**
- The UI makes it once per order and keeps it under the order ID.
- The I1 core never replaces it.
- E1 adds a new key after a final non-success.

**C12c, where the cart-service key is written.**

| Place | Content | Why |
| --- | --- | --- |
| `hld.md` C12 row | A "Later" line | Readers see that the UI rule is temporary |
| COM-91 map, "Out of scope" | One line | A later charting session finds it |
| This record | The full reasoning | It feeds the cart design |

`docs/product/cart-requirements-baseline.md` is not edited. It preserves the approved sources as they are (its §1). `CF-CART-007` already asks that cart changes be safe to retry.

**Worked example (C12).**

| Time | Event | Key | Result |
| --- | --- | --- | --- |
| 10:00:00 | Opens "Place order" | `K1` | — |
| 10:00:01 | Clicks, slow | `K1` | Running |
| 10:00:03 | Reload, click | `K1` | `409 in-progress` |
| 10:00:04 | Retry | `K1` | `201` `O1` (replay) |
| 10:00:06 | Second tab, same cart | `K1` | `O1`, not a second order |

**Accepted cost.**
- EC3c: a lost `201` followed by a cart change gives a second order. The first order expires after 10 minutes, and no money moves.
- EC3d: two devices give two orders until the cart service exists.

**Reviewer questions.**
- *Why is `422 price-changed` final for the key?* The shopper must see the new price, so the next try is a different checkout.
- *Why keep the key after a `503`?* The commit may have been stored (section 14). The same key finds it.

**Links.** O1, O2; DEC-004 rule 21; EC3a, EC3c, EC3d; cart baseline `CF-CART-007`.

## 16. Duplicate orders (C13)

**Problem.** Should the server refuse a checkout that looks like a recent one (same customer, same lines, same total, within minutes) even with a new key?

**Forces.** Different keys come from two devices, a lost `201` followed by a cart change, or a real repeat purchase. A content check cannot tell these apart.

**Options.** At 10:00 the shopper orders 1 × `SKU-MUG` (₹499). At 10:03 they order the same cart again as a gift.

| Option | 10:03 result | Verdict |
| --- | --- | --- |
| (a) No content check | `O2` is created; each order needs its own Pay | **Chosen** |
| (b) Hard block | `409 duplicate-order`; the gift purchase fails | Rejected |
| (c) Soft warning ("You placed this order 3 minutes ago") | Needs a confirm flag and a lookup | **Dropped**, not deferred |

**Decision.** (a). In the product owner's words: "What is the objective of any commerce site? As many orders as possible. If the customer wants to place the same order multiple times, we should not block them." And: a customer reordering after a failed order is "just their way of retrying manually", and the design already tells them why the first order failed or was cancelled.

The second point also shows a flaw in (c). A naive warning would fire on exactly that manual retry, because it would match the cancelled order. If anyone raises (c) again, it must ignore cancelled orders.

**Accepted cost.** An unwanted duplicate costs a 10-minute hold if unpaid. If it is paid, the shopper made two separate Pay actions.

**Links.** DEC-004 rule 19; EC3b.

## 17. Corrections

| # | First said | Caught by | Changed to |
| --- | --- | --- | --- |
| 1 | The C1 example: "someone confirms the still-open intent with a good card", as if it were a normal path | Product owner ("how does that … happen?") | Three real paths: our bug, another process with our key, a leaked `client_secret`. This led to C1b |
| 2 | `flows.md` §4: "the webhook can win while the request still waits" | Assistant, while preparing C9 | It contradicted the flowchart that skips young attempts. C9b keeps the skip; the text now says when `recover` can settle first |
| 3 | C8a written in the earlier session as `409 idempotency-key-in-progress` | Assistant, during C8a | False during long `UNKNOWN` phases. Changed to `202` (option b). F33 expectations updated |
| 4 | Product owner's guess: `recover` cancels because it has no token | Assistant | It cancels because of the never-charged rule, the grace assumption and money first. It never confirms (C9c) |
| 5 | Product owner's guess: `202` means "created", so two cancellations might exist | Assistant | `202` is Accepted. A cancel is one field on the order |
| 6 | The assistant said the HLD edge cases did not list a repeat cancel while pending | Assistant, while editing | EC46 already listed it. It was extended to keep the first `cancel_requested_at` |
| 7 | The outage table assumed "a failed commit saved nothing" | Side agent | A commit can be stored with its reply lost. A table per transaction, EC87 and EC88, and O12 now say "failed or unknown commit" |
| 8 | Product owner's idea: the cart ID alone as the checkout key | Assistant | Cart ID + cart version, and the cart is consumed on checkout; the Pay key stays order-scoped |
| 9 | The HLD said "Spring Boot readiness includes the database" | Assistant, while writing this record | It does not by default. The readiness group must be configured to include the database check. `hld.md` fixed |
| 10 | No shopper word for "cancel pending" | Product owner's `202` question | C10b "Cancelling…" |
| 11 | Seven design defects and eleven small errors in the first version of PR #19 | Code review by a separate agent | See [section 21](#21-pr-19-review-fixes-and-choice-c14) |

## 18. Deferred

| Item | Owner |
| --- | --- |
| The "PaymentIntent closed" column; one attempt per order; `UNIQUE (order_id, sku)`; no token or `client_secret` column | Schema, COM-104 |
| Final statuses and problem types (`payment-already-attempted`, `service-unavailable`, C9 and C10 statuses), `Retry-After`, no key for cancel, how the checkout and Pay keys are sent | API, COM-105 |
| Grace period value, the alert threshold property, the drain loop after a full batch, Hikari `connectionTimeout` and statement timeout, database outage tests, the unknown-event counter | LLD, COM-106 |
| Checkout idempotency record (shape, fingerprint, retention, "in progress" lock) | COM-91 map fog |
| Server-made checkout key (cart ID + version) and cross-device protection | The cart service; COM-91 "Out of scope" |
| Paying again on the same order after a decline or never charged; relaxing the one-attempt constraint; restating C1 for a reused PaymentIntent | Extension E1 |
| Catalog's `503` versus `500` | COM-90 |
| Named owners for the alerts, including "Database unavailable" | COM-102 or operations |

## 19. Unverified facts

These external facts support decisions, but the session did not confirm them from a primary source.

| Fact | Used by | Status |
| --- | --- | --- |
| Stripe retries a failed webhook delivery for up to about 3 days in live mode. Test-mode retry behaviour may be shorter | C11, C11b, the webhook outage row | Not checked in this session |
| Stripe keeps idempotency keys for at least 24 hours | C8a, option (d) | From DEC-005 rule 9; not checked again |
| Many HTTP clients treat `409` as not retryable | C8a | General experience, not checked |
| A PostgreSQL commit can be stored while the client sees a connection error | Section 14 | General database behaviour, not tested here |
| Spring Boot's readiness group does not include the database check by default | Section 14, correction 9 | Not checked in this session |

**Checked after the session:** a repeating Spring `@Scheduled` task keeps running after a run throws. In `spring-context` 7.1.0, `DelegatingErrorHandlingRunnable` catches every `Throwable` and passes it to `TaskUtils.getDefaultErrorHandler(true)`, which is `LOG_AND_SUPPRESS_ERROR_HANDLER`. See section 14, "When a job run fails".

The spike did confirm three facts: a declined PaymentIntent can be confirmed again and succeed; a `canceled` PaymentIntent never succeeds; a ConfirmationToken works once.

## 20. Reading list

- [COM-103](https://shubhamjagtap.atlassian.net/browse/COM-103) and the map [COM-91](https://shubhamjagtap.atlassian.net/browse/COM-91)
- [`hld.md`](../hld.md), sections 2, 4, 7, 11 and 12; [`flows.md`](../flows.md); [`domain-and-states.md`](../domain-and-states.md)
- [ORD-I1-DEC-004](../decisions/ORD-I1-DEC-004-checkout-reservation-and-states.md), [ORD-I1-DEC-005](../decisions/ORD-I1-DEC-005-recovery-job-and-webhook.md), [ORD-I1-DEC-006](../decisions/ORD-I1-DEC-006-testing-observability-ids-errors.md)
- [COM-98 Stripe spike](../spikes/stripe/README.md) and [observed behaviour](../spikes/stripe/observed-behaviour.md)
- [`fault-testing.md`](../fault-testing.md): F11, F18, F24, F25, F33
- [COM-100 record](2026-12-07-com-100-ui-prototype.md) (shopper words), [COM-101 record](2026-12-07-com-101-fault-testing.md)
- [`docs/product/cart-requirements-baseline.md`](../../../product/cart-requirements-baseline.md), `CF-CART-007`

## 21. PR #19 review: fixes and choice C14

A separate agent reviewed PR #19 with the `code-review` skill. It confirmed that no path releases stock while a payment can still succeed, charges twice, or calls the provider after a failed or unknown commit. The product owner accepted every fix and option B below.

### Design defects fixed

| # | Defect | Failure it caused | Fix |
| --- | --- | --- | --- |
| 1 | In the `recover` flowchart, a failed cancel of a declined PaymentIntent went to the "no answer" box: attempt `UNKNOWN`, order `PAYMENT_UNKNOWN` | F11 would overwrite the decline, against C1, EC17 and the attempt state machine | A separate box: the attempt stays `DECLINED` with the PaymentIntent open, the order keeps its state, backoff (`hld.md` §7, DEC-005 rule 13) |
| 2 | No allowed state for `PAYMENT_UNKNOWN` + `DECLINED` with an open PaymentIntent | Lost confirm reply, then a decline found, then the cancel fails: the state-check helper reports a bug | A new row in the allowed combinations and exit row 14 (`domain-and-states.md`) |
| 3 | No alert for a declined PaymentIntent that stays open | Cancels fail for hours, stock stays held, and no payment alert fires, against DEC-004 rule 13 | The gauge and the 6-hour alert watch the oldest **live** attempt (`hld.md` §9, DEC-005 rule 8, DEC-006) |
| 4 | F33 (a) assumed `payment-already-attempted`, but the status check runs first | A flaky test on a slow machine | The test accepts either `409` type; C8 names when each one applies |
| 5 | O4 said a settled order always has `next_check_at = null`, but rule 7 makes it due again | A late event breaks O4 until `recover` runs | O4 and the combinations note name the exception |
| 6 | EC12 and M5 ignored same-key replays | A replay on a `CONFIRMED` order: EC12 said `409`, C9 said `201` | Both now say "a Pay with a new key" |
| 7 | C8a's "not final" was ambiguous for a declined attempt with an open PaymentIntent | `202` or `402` for the same replay | The reply is keyed on the attempt state (section 11) |

### Small errors fixed

- `flows.md` §2 showed `payment` writing `next_check_at`, which `ordering` owns.
- The shared-transaction list in `hld.md` §5 was incomplete. It is now a table of every transaction that crosses modules, because it is the I2 trigger list.
- The commit-unknown row for T3 said "as T2". With the ID saved, `recover` retrieves instead of creating; the end state is the same (EC87).
- C5 did not say what happens when the request's own cancel fails after a rejected token. The attempt stays `CREATED`, the reply is `202`, and `recover` cancels after the grace period.
- Wrong references and counts:
  - the `NOT_CHARGED` label was too narrow;
  - "the first four rows" is now "rows 2 to 5";
  - §10 said "two rows" above four bullets;
  - C11c now says EC78 to EC88.
- C12c was missing from `hld.md` §12. `order-not-payable` was missing from DEC-006. This record gave a definite `200` that COM-105 owns.

### Option A: lease length (note only)

One `recover` run with SDK retries can come close to the 2-minute lease. COM-106 must make the lease longer than the bound of one run. Guarded changes keep an overlap safe, so this is a sizing note, not a design change.

### Option B: cancel before confirm (C14)

**Problem.** A cancel can arrive while a young attempt waits for its create reply. Before C14, the Pay request still sent the confirm, the card was charged, and `recover` then refunded it (EC36).

**Options.**

| Option | How it works | Gains | Costs | Verdict |
| --- | --- | --- | --- | --- |
| (a) Keep the charge, then refund | No change | Simple | Money taken and returned; the shopper sees a charge and a refund | Rejected |
| (b) T3 checks `cancel_requested_at` under the order lock | T3 locks the order, saves the ID, reads the flag; if set, no confirm and the request cancels the PaymentIntent | No charge when the cancel came first | T3 takes the order lock; one more fault variant | **Chosen** |
| (c) The cancel request itself cancels the PaymentIntent | The cancel calls the provider | Faster | Breaks "a young attempt belongs to its request" (C9b) and races the Pay thread | Rejected |

**Worked example (F20 (d)).**
1. The Pay request commits `CREATED` and calls create. stripe-mock holds the create reply.
2. The shopper cancels. A live attempt exists, so we save `cancel_requested_at` and reply `202`.
3. The create reply arrives. T3 locks the order, saves `pi_123` and sees the flag. No confirm is sent.
4. The request cancels `pi_123`: attempt `NOT_CHARGED`, `CANCELLED (CUSTOMER_CANCELLED)`, stock released. No charge, no refund.

**Accepted cost.** A cancel that arrives after T3 has committed still ends in a charge and a refund (EC36). The window gets smaller but does not close. If the request's own cancel fails, the attempt stays `CREATED` and `recover` settles it after the grace period.

**Reviewer questions.**
- *Does T3 now take the order lock while a provider call runs?* No. T3 is a short transaction between create and confirm. No lock spans a provider call (S6).
- *Does the lock order still hold?* Yes. T3 locks the order row first, then the attempt (S7).

**Links.** `hld.md` C14, EC36, EC36a, §5, §6; DEC-004 rules 16 and 20; `fault-testing.md` F20 (d).
