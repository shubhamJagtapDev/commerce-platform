# E-commerce order processing pipeline

Your pipeline's core job is to keep three promises: one intended order per checkout, no overselling, and money that always matches order state. Of the 30 concepts, 15 belong in the first version, 11 follow once you load and break it, and 4 wait for measured need.

This assumes a Java service you own, one PostgreSQL primary, an external payment provider that supports idempotency keys, and stock that your pipeline controls. It also assumes payment is taken during checkout. If your settled design differs, the stages that touch that choice change.

## The pipeline

@reference commerce order pipeline widget.png
Read the main path downward. A payment timeout does not tell you whether money moved, so it must never lead straight to cancellation or a new charge.

## Stage by stage

Each stage has one question it must survive: what happens if this runs twice, stalls, or crashes halfway?

### 1. Accept the checkout request

- **Idempotency keys:** create one key per checkout attempt and reuse it on every retry. Store the key, a hash of the request and the result, unique per customer. The same key with a different body is an error.
- **Rate limiting:** limit by customer and client, to contain bots and double-submit loops. It does not replace idempotency.
- **Timeouts:** set one overall deadline. Each later call gets only the time that remains.
- **Correlation IDs and tracing:** start the trace here and keep the order ID in every log line.
- **Backpressure and graceful degradation:** when the pipeline is full, refuse early with a clear retry response. If you instead answer `202 Accepted`, first store the request durably.

### 2. Create the order

Insert the order, its lines, the idempotency record and an `order.created` outbox event in one transaction.

- **Outbox pattern:** the order and the intent to publish commit together.
- **Price snapshot:** copy price, tax, discount and currency onto the order. A cached catalog price may be shown to a shopper, but checkout validates it against the authoritative source.
- **Write amplification:** each index on orders and lines adds work to every insert.

### 3. Reserve stock

This is the main concurrency problem. Start with one conditional update per item:

Representative shape of a guarded change, not working code:

```text
change the row ONLY IF the business rule still holds
then check how many rows changed
0 rows -> the rule failed or someone else got there first
```

- Do all items, reservation rows, the order state change and the outbox event in one transaction. If any item fails, roll it all back, then record the cancellation in a new transaction.
- Update items in a fixed order, such as by SKU, to reduce deadlocks. Still retry the whole transaction if one occurs.
- **Optimistic locking:** the condition above is an atomic check-and-change. Use a version column when a decision depends on values read earlier.
- **Pessimistic locking:** use `SELECT ... FOR UPDATE` when several rows must be read and judged together. Never hold the lock while calling the payment provider.
- **Hot partitions:** a flash-sale SKU makes every checkout queue on one row. Keep the transaction short first. Later options are admission limits or splitting stock into buckets, which makes "sold out" harder to compute.
- **Reservation expiry:** give each hold an expiry time. The expiry job and the confirm step must lock the same rows and recheck state, so only one wins. If the rule compares the clock, take the lock first, then check the time.

### 4. Take payment

Commit `PAYMENT_PENDING` and a payment attempt record with its provider key **before** calling the provider. Make the call outside any database transaction.

| Provider outcome | What it means | What the pipeline does |
| --- | --- | --- |
| Success | Money step happened | Move to confirm |
| Definite decline | It did not happen | Cancel and release stock, or allow a new attempt with a new key |
| Failure known to occur before processing | It did not happen | Retry with the same key, backoff and jitter |
| Timeout or lost reply | Unknown | Move to `PAYMENT_UNKNOWN`, then query the provider, await its webhook, or retry with the same key if its rules allow |

- **Timeouts, retry, circuit breaker, bulkhead:** bound each call, retry only what is safe, stop calling a failing provider and keep payment threads or permits separate.
- **Idempotency keys:** one key per payment attempt, saved before the call. Check how long the provider keeps keys.
- **Webhooks:** verify the signature. Expect duplicates and out-of-order delivery. Deduplicate by provider event ID and allow only legal state changes.
- **Reconciliation:** a scheduled job compares old pending or unknown orders with the provider. This catches the webhook that never arrives.
- **Late success:** if payment succeeds after the stock hold expired or the order was cancelled, either reserve again or void or refund. Record which.

### 5. Confirm the order

Apply the same guarded shape to the order status: move to `CONFIRMED` only from a payment state that allows it.

In the same transaction, turn the stock hold into a committed allocation and write `order.confirmed` to the outbox. If the update changes no row, reread the order and roll back. Another worker may have confirmed it already, or it may be cancelled and need a refund.

- **Strong consistency:** every decision about stock, payment and order state reads the primary.
- **Replication lag:** a new order must not seem to vanish from "My orders". Read it from the primary, or wait until the replica has caught up.

### 6. Hand off to supporting features

- **At-least-once delivery:** email, fulfillment, analytics and search can each receive an event more than once.
- **Consumer deduplication:** each consumer records the event ID in the same transaction as its local effect. For an outside effect such as shipping, it also passes a stable key to that system.
- **Change Data Capture:** start with a polling relay. CDC can replace it later without changing the event contract.
- **Dead-letter queue:** park poison messages, alert on them and redrive them safely. A parked `order.confirmed` means a paid order may never ship, so give it an owner and a response time.
- **Ordering:** include an order version in each event, so a consumer can spot old or missing events.

### Cancellation and compensation

One database transaction cannot cover your database and the payment provider. Use an explicit state machine with a compensating action for each completed step: release stock, void an authorization or refund a charge. This is usually called a **saga**. It is not one of the 30 topics, nor is **reconciliation**, but your pipeline needs both. Compensations can fail too, so persist them, make them idempotent and retry them.

## All 30 concepts mapped

**V1** is needed for a correct, debuggable pipeline. **V2** comes when you load-test and inject faults. **Later** needs a measurement or a new requirement first. Stage numbers match the diagram.

| Concept | Stage | Use in your order pipeline | When |
| --- | --- | --- | --- |
| Idempotency keys | 1, 4, 6 | One checkout creates one order; one payment attempt charges at most once, within the provider's key rules | V1 |
| Timeouts | 1, 4 | Overall checkout deadline; bounded database, provider and publish calls | V1 |
| Retry with backoff and jitter | 3, 4, 6 | Retry deadlocked transactions, safe provider calls and failed deliveries, with a limit | V1 |
| Connection pooling | 2, 3, 5 | Bounded database pool; no connection held during the payment call | V1 |
| Reading query plans | All | Check order lookup, pending-order sweeps, outbox polling and expiry queries | V1 |
| Index selectivity | All | Unique idempotency key; partial indexes for unpublished events and active holds; customer plus time for history | V1 |
| Optimistic locking | 3, 5 | Conditional stock decrement; guarded order state changes | V1 |
| Pessimistic locking | 3, expiry | Row locks where several values are judged together; `SKIP LOCKED` to share out jobs | V1 |
| Strong vs eventual consistency | All | Strong for stock, payment and order state; eventual for email, search and analytics | V1 |
| Outbox pattern | 2, 3, 5 | State change and event commit together | V1 |
| At-least-once delivery | 6 | Events are redelivered until handled; consumers tolerate repeats | V1 |
| Dead-letter queues | 6 | Park poison events, alert the owner, redrive safely | V1 |
| Correlation IDs and tracing | All | Follow one order through request, provider, webhook, outbox and consumers | V1 |
| p95/p99 latency | 1 to 5 | Measure checkout and each stage from the start | V1 |
| SLOs and error budgets | All | Targets for checkout success, time to a final state and event delay | V1 |
| Rate limiting | 1 | Limit checkout and payment attempts per customer and client | V2 |
| Backpressure | 1, 6 | Bounded queues; refuse early; slow the relay when consumers lag | V2 |
| Circuit breakers | 4 | Stop calls to a failing payment provider and probe for recovery | V2 |
| Bulkheads | 4, 6 | Separate limits for payment, webhooks, relay and optional calls | V2 |
| Graceful degradation | 1, 4 | Drop recommendations first; never skip the stock or payment check | V2 |
| Tail latency amplification | 1 | Checkout that calls pricing, tax, shipping and fraud checks is exposed to each one's slow tail | V2 |
| Write amplification | 2, 3 | Each order writes several rows, indexes and log records | V2 |
| Read amplification | History, admin | Avoid one query per order line in history and admin views | V2 |
| Hot partitions | 3 | A flash-sale SKU row serializes checkouts | V2 |
| Cache invalidation | Before 1 | Catalog, price and stock displays may be cached; checkout rechecks the source | V2 |
| Cache stampede protection | Before 1 | A sale starting or a popular product expiring must not flood the database | V2 |
| Change Data Capture | 6 | Replace outbox polling, or feed analytics, when polling no longer meets the need | Later |
| Replication lag | After 5 | Matters once order reads go to replicas | Later |
| Sharding keys | Storage | Only when one primary cannot cope. Customer ID keeps history together; stock follows SKU, so checkout may then cross shards | Later |
| Consistent hashing | Storage, workers | Place keys across changing nodes if your shard or worker design needs it | Later |

"V2" does not mean unimportant. If your first launch includes a flash sale, move rate limiting, backpressure and hot partitions into V1.

### Invariants to test

| Promise | Mechanisms | Test |
| --- | --- | --- |
| One order per checkout attempt | Idempotency key with a unique constraint | Send the same request 20 times at once |
| Stock never goes below zero | Conditional update and a `CHECK` constraint | 200 buyers compete for 10 units |
| No second charge for one attempt | Saved provider key, same-key retry | Lose the provider's reply |
| No paid order is stuck or forgotten | `PAYMENT_UNKNOWN`, webhook, reconciliation | Drop the webhook and kill the service |
| Every committed change gets published | Outbox and retrying relay | Crash after commit and before publish |
| A repeated event causes one effect | Consumer deduplication | Deliver each event twice and out of order |

## Failure cases to design before you code

| What goes wrong | Question your code must answer | Expected behaviour |
| --- | --- | --- |
| Customer double-clicks Pay | How do you know it is the same attempt? | Same key returns the same order, or reports it is still in progress |
| Crash after creating a `PENDING` order | Who moves it forward? | A durable worker or sweep resumes or cancels it; no order stays pending forever |
| Last unit, two buyers | Which operation decides? | One reservation succeeds in the database |
| Crash before the payment call | Was the provider called? | You cannot assume either way; recover by querying or reusing the saved key |
| Charge succeeds, reply is lost | What state is the order in? | `PAYMENT_UNKNOWN` until evidence arrives |
| Provider has no record yet | Is that a failure? | Not by itself; follow the provider's rules on when absence is final |
| Webhook and polling arrive together | Who confirms? | One guarded change wins; the other changes nothing |
| Stock hold expires as payment succeeds | Who wins? | Both lock and recheck; if the hold is gone, re-reserve or void or refund |
| Customer cancels during payment | Can you cancel at once? | Record the intent; resolve the payment first, then release, void or refund |
| Broker or a consumer is down | Can checkout continue? | Yes, while the outbox has room; alert on the oldest unpublished event |
| Refund call fails | Is the order finished? | No; the refund stays pending, is retried and gets an owner |

The six states in the diagram cover checkout only. Cancel requests, voids, refunds and returns need their own states or records. If you authorize first and capture later, add those states too.

## Boundaries with the agent-built features

Their design is settled, so use this list to check the contracts, not to redesign them.

- **One owner for order state.** Only your pipeline changes orders, stock holds and payment attempts. Other features ask through your interface and do not write your tables.
- **Events are a public contract.** Agree on event ID, type, schema version, order ID, order version, time and trace context, then each event's own fields.
- **Compatible changes.** Define which schema changes are allowed and how consumers treat unknown fields.
- **Delivery rules in writing.** Events can repeat, arrive late or, across retries and redrives, arrive out of order.
- **Defined interfaces.** For each call into or out of the pipeline, state the timeout, errors, which errors are retryable and the idempotency rule.
- **Isolation.** A slow or broken supporting feature must not block checkout. Anything checkout must call synchronously, such as pricing or tax, needs a stated failure behaviour.
- **Minimal data.** Never put card data or secrets in events or logs, and include only the personal data a consumer needs.
- **Acceptance tests you control.** Ask the agents to pass contract tests for repeated events, reordering, unknown fields and downtime. Review the tests themselves, not only the pass report.

## Your build order

You write the code. Move on when you can demonstrate the proof, not when the happy path works.

| Milestone | You build | Proof before moving on |
| --- | --- | --- |
| 1. Model | Invariants, state transitions, constraints, event contract | Every state has an exit or is deliberately final |
| 2. Create and reserve | Checkout idempotency, order transaction, stock reservation, request IDs | Duplicate-request and last-unit tests pass repeatedly |
| 3. Payment | Fake provider, deadlines, unknown state, webhook, reconciliation | Lost replies and missing webhooks end in the right state without a second charge |
| 4. Events | Outbox, relay, consumer contract, dead-letter handling | Crash and redelivery tests lose no committed event |
| 5. Expiry and compensation | Hold expiry, cancel, void and refund | Each race in the failure table has a test |
| 6. Observe | Stage p95/p99, traces, SLOs, alerts on stuck orders | You can explain one stuck order from its telemetry |
| 7. Harden | The V2 concepts, driven by load and fault tests | Each added pattern has before-and-after numbers |
