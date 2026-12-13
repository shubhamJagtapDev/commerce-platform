# ORD-I1-DEC-005 — Recovery job, resolver and webhook doorbell

> **Status:** Accepted by the product owner, 2026-12-03
> **Amended:** 2026-12-03, rules 1, 7 and 10, after the design log found that a late success on a cancelled order was never refunded and that pending refunds were never retried.
> **Amended:** 2026-12-04, rules 1 and 10, after the PR #11 review found that `FAILED` refunds were defined as retried but left the queue. `FAILED` is now final and alerts a person.
> **Amended:** 2026-12-04, rules 1, 4, 9 and 10, after the COM-98 Stripe spike. The product owner accepted the changes on 2026-12-04. Open points from the spike are listed at the end.
> **Explained:** 2026-12-07 (COM-101): new section "Why the job runs inside the monolith". No rule changed.
> **Amended:** 2026-12-07, new rules 11 and 12, after COM-100 and the PR #17 review. See the [COM-100 record](../discussion-records/2026-12-07-com-100-ui-prototype.md), sections 7 and 8.
> **Amended:** 2026-12-10, rules 4 and 8, and new rules 13 to 15, after the COM-103 grilling session on the high-level design, and rules 8 and 13 again after the PR #19 review. The product owner accepted the changes on 2026-12-10. Each change names its choice in [`hld.md`, section 12](../hld.md#12-choices-this-design-makes).
> **Amended:** 2026-12-11, rule 11, after the PR #20 review (choice Q15 in [`schema.md`, section 10](../schema.md#10-choices-made-in-com-104)): a PaymentIntent create that the provider refuses with a `4xx` is also never charged. The product owner accepted the change on 2026-12-11.
> **Amended:** 2026-12-12, rules 2, 8, 13 and 15, after the COM-106 grilling session (choices L7, L10 and L11 in [`lld.md`, section 17](../lld.md#17-choices-made-in-com-106)): one order for each claim; the backoff is calculated from the age; a woken young attempt is retrieved and a success is applied at once. The product owner accepted the changes on 2026-12-12.
> **Amended:** 2026-12-13, rules 2, 8, 10, 11 and 15, after the PR #22 review (RV1 and RV3 to RV6 in [`lld.md`, section 17](../lld.md#corrected-after-the-review-of-pr-22)): the claim always takes one order; one alert for each stuck payment; a new "orders overdue" alert; what counts as a refusal. The product owner accepted the change on 2026-12-13.

Every non-final state needs an exit that does not depend on a request arriving. One `recover(orderId)` code path settles orders. Three triggers wake it.

```mermaid
flowchart LR
    J["@Scheduled job<br/>every 30 s"] -->|"claim due orders<br/>(lease)"| R["recover(orderId)"]
    W["Webhook<br/>verify, dedupe,<br/>next_check_at = now"] -->|"after commit,<br/>bounded pool"| R
    R -->|"retrieve current state"| S["Payment provider"]
    R -->|"guarded state change"| DB[("orders, attempts,<br/>reservations, refunds")]
```

## Decisions

| # | Decision |
| --- | --- |
| 1 | Each order has `next_check_at`: the time someone must look at it again. It becomes `null` only when the order is **settled**: final (`CONFIRMED` or `CANCELLED`) **and** without a `PENDING` refund. A `FAILED` refund does not keep the order due: the job cannot fix it (rule 10). A refund webhook makes a settled order due again (rule 4), because a `SUCCEEDED` refund can still become `FAILED`. |
| 2 | A Spring `@Scheduled(fixedDelay = 30 s)` job claims **one** due row with `UPDATE … WHERE id = (SELECT … LIMIT 1 FOR NO KEY UPDATE SKIP LOCKED) RETURNING id`, moving `next_check_at` forward 2 minutes as a **lease**. It handles that order, then claims the next. A run stops when nothing is due, or after 5 minutes (L7). No scheduler library. |
| 3 | A crashed worker's lease simply expires and the order is due again. Correctness comes from guarded state changes, not from the lease. |
| 4 | The webhook is a **doorbell**: verify `Stripe-Signature`, insert the event with a unique `event_id`, find the order, set `next_check_at = now`, and return `200` only after the commit, so that Stripe redelivers if we fail. Payment events find the order through PaymentIntent `metadata`. Refund events carry no `order_id` (seen in the spike), so they find the order through the saved PaymentIntent ID, which has a unique index. The webhook never acts on the event's content. **Placement (C6):** `ordering` owns the endpoint and the doorbell; `payment` verifies the signature, stores the event and returns the order ID, so the dependency stays `ordering → payment`. **Events that need no action (C11):** a verified event for an unknown order, or of a type we do not use, is stored and answered `2xx`, with a `WARN` log and a counter for an unknown order. It wakes nothing. A bad signature still gets `4xx`; a database failure still gets `5xx`. |
| 5 | `recover` always **retrieves** the current PaymentIntent state from the provider and applies a guarded change. Duplicate, late and out-of-order webhooks are therefore harmless. |
| 6 | After the webhook commits, `recover` runs at once on a named, bounded executor (`payment-resolver`, 2 threads, queue 100). A full queue drops the task; the job is the fallback. The immediate path claims the order through the same lease. |
| 7 | If the order is `CONFIRMED` when the webhook arrives, the event is stored and `recover` is not woken. For every other state, including `CANCELLED`, the webhook sets `next_check_at = now`, so a late success on a cancelled order is found and refunded. |
| 8 | Reconciliation backoff for `UNKNOWN`: 30 s, 1 m, 2 m, 5 m, 15 m, then hourly. The wait comes from the age of the attempt or refund ([`lld.md`, 7.5](../lld.md#75-when-is-the-next-check), L10); no column stores a step. A live attempt still unresolved after 6 h raises an alert with a named owner, once for each attempt: `UNKNOWN`, `CREATED` past grace, or `DECLINED` with an open PaymentIntent (C1). The 6 h threshold is a configuration property (C3). |
| 9 | A payment is two provider calls: create the PaymentIntent without confirm, save its ID, then confirm it with the payment token. Only confirm moves money. If the create reply was lost and no PaymentIntent ID is known, `recover` replays the create with the same idempotency key; the replay moves no money. If the confirm reply was lost, `recover` retrieves the PaymentIntent and never replays the confirm. One call with `confirm=true` works too, but there a late first execution of a lost create would charge at a time we did not choose. Stripe keeps keys for at least 24 h, so resolution must finish well inside that window. |
| 10 | Refunds have no `next_check_at` of their own. `recover(order)` retrieves the order's refunds, including `SUCCEEDED` ones, and applies `SUCCEEDED` → `FAILED` when the provider reports it. It retries the order's `PENDING` refunds with each refund's own idempotency key, using the same backoff. A refund still `PENDING` after 6 h raises an alert with a named owner. One queue (orders) and one code path cover payments and refunds. A refund create gives only the refund ID, and a retrieve gives its state, because a repeated create returns the saved first reply ([`lld.md`, 4.1](../lld.md#41-paymentgateway)). A transport failure (timeout, `5xx`, `429`) or a wrong API key (`401`, `403`) keeps the refund `PENDING`. Only a provider-reported refund failure makes it `FAILED`: final for that record, never retried, an immediate alert with a named owner, and counted by a failed-refunds gauge. The manual remedy (for example, a new refund by another method) is not specified yet. |
| 11 | **Never charged.** If the retrieve shows `requires_payment_method` **with no** `last_payment_error` for an attempt that is not final, `recover` cancels the PaymentIntent at once, before or after `expiresAt`. When the cancel works: attempt `NOT_CHARGED`, order `CANCELLED (PAYMENT_NOT_COMPLETED)`, stock released. If the customer asked to cancel, the reason is `CUSTOMER_CANCELLED`. If the cancel fails because the payment succeeded, rule 12 applies. With no answer, keep the stock and retry (rule 8). With `last_payment_error`, it is a decline (ORD-I1-DEC-004 rule 5). **Create refused (Q15):** if the provider refuses the create (`400` or `402`, but not `idempotency_error`), no PaymentIntent exists. The attempt becomes `NOT_CHARGED` with the refusal code and no PaymentIntent ID, and the order is cancelled and its stock released as above, with an `ERROR` log. The grace period for young attempts still applies (ORD-I1-DEC-004 rule 15). |
| 12 | **Success.** However the success is learned (the confirm reply, a retrieve, or a cancel refused because the payment succeeded), check `cancel_requested_at` in the same guarded change. Not set: confirm the order. Set: attempt `SUCCEEDED`, order `CANCELLED (CUSTOMER_CANCELLED)`, stock released, Refund record created (ORD-I1-DEC-004 rule 16). An order that is already `CANCELLED` is refunded (rule 7). |
| 13 | **Young attempts and no answer (C3, C9b, C9c).** A `CREATED` attempt younger than the grace period belongs to its Pay request. When a webhook or a cancel wakes it, `recover` retrieves the PaymentIntent (if its ID is saved) and applies only `succeeded`; any other answer changes nothing (amended by L11; before, `recover` skipped it for every trigger). Past the grace period it treats the request as dead. If the provider then gives no answer, the attempt becomes `UNKNOWN` and the order `PAYMENT_UNKNOWN`, with the rule 8 backoff. `recover` never confirms: a never-charged PaymentIntent is cancelled. If the cancel of a declined PaymentIntent gets no answer, the attempt stays `DECLINED` with the PaymentIntent open, the order keeps its state (`AWAITING_PAYMENT` or `PAYMENT_UNKNOWN`), the stock stays reserved, and the rule 8 backoff applies. A stalled confirm that reaches the provider later fails after our cancel, or makes our cancel fail and rule 12 applies. |
| 14 | **Other PaymentIntent statuses (C4).** A retrieve that shows `canceled` counts as a cancel that worked: the attempt is `DECLINED` with its PaymentIntent closed if `last_payment_error` is set, else `NOT_CHARGED`. `requires_action` (not reachable in the I1 core) follows rule 11. |
| 15 | **Database outage (C11b, C11c).** When a request cannot commit, it makes no provider call and replies `503` with `Retry-After` (problem type `service-unavailable`); the caller retries with the same key. A commit whose result is unknown is treated the same way; the next step finds the true state. The webhook checks the signature, then replies `503`, and the provider redelivers. A failed job run logs `ERROR` and the next run retries. The job catches failures itself, per run and per order, so one bad order never stops a run; Spring's log-and-suppress handler for repeating tasks is only the second guard. Every call in a run has a deadline, because a hung run would stop all later runs. A "recovery job stalled" alert fires when no run has finished well for 10 minutes. An "orders overdue" alert fires when the job runs but cannot keep up ([`lld.md`, 7.2](../lld.md#72-the-job)). The job has no batch: it takes one order after another (rule 2). See [`hld.md`, Database outage](../hld.md#database-outage). |

## Why the job runs inside the monolith

> Added 2026-12-07 (COM-101) after the product owner asked: "If our application fails and the job is inside it, the job never recovers the lost order or payment, right?" This section explains rule 2. It changes no rule.

**The job does not need to survive the crash.** The work that it must do is not kept in memory. It is kept in the **database**, as `next_check_at` on each order. When the application starts again, the first job run finds every order that became due while it was down.

**Worked example.**

```text
10:03:00  Payment attempt CREATED (committed), next_check_at = 10:03:30
10:03:02  Stripe charges the card. The application crashes before it saves the reply.
          ... application is down. Nothing happens.
          The database row still says "check me at 10:03:30". ...
10:20:00  The application starts again.
10:20:30  First job run: it claims the order, because 10:03:30 <= now.
          recover -> retrieve from Stripe -> succeeded -> CONFIRMED.
```

Nothing is lost. The order is only late. While the application is down:

- No new checkout or payment can start, because the same application serves them.
- Reserved stock stays reserved. This is safe (ORD-I1-DEC-004 rule 13).
- Stripe and stripe-mock keep retrying webhooks. The job catches anything they miss (rule 4).

**Options.**

| | Inside the monolith (`@Scheduled`, chosen) | Separate worker process |
| --- | --- | --- |
| The application crashes | Due work waits in the database until restart | The worker keeps running, but no new orders arrive, so it only settles old ones sooner |
| The worker crashes | Same as the application | Two processes to watch and restart instead of one |
| Code | One `recover` path in one deployable | The worker needs the ordering, inventory and payment code, so it is the same jar again, or a copy |
| Two copies running | Already safe: the lease with `FOR UPDATE SKIP LOCKED` lets several instances run the job (rule 2) | Same mechanism |
| Operations in I1 | One process | Two processes, two configurations |

**Why `@Scheduled` inside the monolith.** A separate worker does not remove the real risk, which is "nothing runs". The protection against that is **running two or more instances** of the application. The lease design already allows this, so no code changes. I2 proves that several instances are correct, and I5 measures their capacity ([`roadmap.md`, section 3](../roadmap.md#3-entry-and-exit-criteria), COM-102).

**The remaining risk** is a very long outage. After 24 hours, Stripe can forget an idempotency key (rule 9). The 6-hour alert (rule 8) fires long before that.

**Proof.** Fault scenarios F24, F25 and F27 in [`fault-testing.md`](../fault-testing.md) prove the restart and lease cases.

**Reviewer questions.**
- *Is a job inside the application a single point of failure?* No more than the application itself. Its state is in the database, and a restart resumes it. Two instances remove the single point, and the lease already supports them.
- *Why not a separate scheduler service or library?* It adds a deployable or a dependency and gives no extra correctness. Correctness comes from guarded state changes (rule 3).

## Open points from the Stripe spike

These points are not decided. They come from the COM-98 spike.

| # | Point | Affects |
| --- | --- | --- |
| 1 | If the `refund.failed` webhook is lost after a refund is `SUCCEEDED`, nothing notices it, because the order is no longer due. The spike suggests recording this as a known I1 risk. | Rules 1 and 10 |
| 2 | Stripe replays a saved `500` for the same idempotency key (documentation; it cannot be forced). A same-key retry of a create can then never succeed. An unconfirmed PaymentIntent moves no money, so a new key may be safe; this is not tested, and Stripe advises to reconcile first. | Rule 9 |
| 3 | The same applies to a saved `500` on a refund create. The spike suggests listing the refunds by `payment_intent` before a create with a new key. | Rule 10 |

