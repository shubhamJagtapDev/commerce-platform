# Order processing — Iteration roadmap

> **Status:** Accepted by the product owner, 2026-12-13 ([COM-102](https://shubhamjagtap.atlassian.net/browse/COM-102))
> **Map:** [Order processing I1 — wayfinder map](https://shubhamjagtap.atlassian.net/browse/COM-91)
> **Rules behind it:** [ORD-I1-DEC-001](decisions/ORD-I1-DEC-001-scope-and-iteration-ladder.md)

This document gives the order of the iterations, the reason for each move, and the condition that ends each iteration. It is not a detailed design. Each iteration from I2 to I6 gets its own map, which examines its part in depth.

> **Numbers in older records.** Before 2026-12-13, I4 was Temporal and I6 was security. The discussion records keep the old numbers, because they are history. All other documents use the new numbers.

## 1. The ladder

```mermaid
flowchart LR
    I1["I1 Modular monolith<br/>transactional correctness"] --> I2["I2 Services over HTTP<br/>partial failure, resilience,<br/>observability platform"]
    I2 --> I3["I3 Kafka + outbox<br/>choreographed saga<br/>email, shipping, invoice"]
    I3 --> I4["I4 Security<br/>identity, authorization,<br/>service-to-service trust"]
    I4 --> I5["I5 Scaling and stress test<br/>hot SKU, rate limits, caching"]
    I5 --> B(["Complete project<br/>tag: saga-baseline"])
    B -. "separate branch" .-> I6["I6 Temporal<br/>orchestrated saga,<br/>comparison report"]
```

**Why Temporal is last.** After I5, the project is complete and runs end to end. Temporal then replaces one part of a finished system, so the comparison between the two sagas is fair ([section 6](#6-i6-a-fair-comparison)).

**Why security comes before scaling.** The load numbers then include the cost of token checks. A rate limit for each customer also needs a verified customer identity.

## 2. The moves

Each **trigger scenario** first runs against the current iteration and shows its limit. The same scenario runs again after the move. The **honesty line** says if the move is necessary or a learning goal.

| Move | Trigger scenario | Current iteration shows | After the move | Honesty line |
| --- | --- | --- | --- | --- |
| I1 → I2 | A payment bug stops every process that it reaches | Checkout and order reads stop too, also with two copies of the monolith | Only payment stops; order reads continue | **Learning goal** at our scale |
| I2 → I3 | (a) [F26](fault-testing.md), a crash during confirm. (b) One of several consumers is slow or stopped | (a) The order is confirmed, but has no notification. (b) Ordering must track and retry each receiver | (a) The outbox keeps the event. (b) The consumer reads the missed events when it returns | **Learning goal** at our scale. (a) justifies only the outbox; (b) justifies the broker |
| I3 → I4 | A forged `X-Customer-Id` header | A shopper reads another customer's order | The request is refused | **Necessary** before any real deployment |
| I4 → I5 | A flash sale on one SKU | The load at which latency or errors exceed the limit | The limit is known, and each optimization has a number | Measurement is **necessary**. Each optimization needs a number that justifies it |
| I5 → I6 | A saga stops between two services | The time to find, explain and settle one stuck order | The same measurements with Temporal | **Learning goal** at our scale |

Large companies use the patterns of I2, I3 and I6 when team size, load or the cost of failure justifies them. Our scale does not.

### Failover is not the I1 → I2 trigger

Two copies of the monolith behind a load balancer also survive the loss of one copy. So failover alone does not justify separate services. The trigger is **fault isolation**: a fault that a second copy cannot fix. Failover is an I2 exit criterion instead.

### F26 alone does not justify Kafka

An outbox with a job that sends over HTTP also fixes F26. The broker earns its place when email, shipping and invoice all need `OrderConfirmed`: Ordering publishes once, and does not track each receiver. Moving the payment and stock steps to choreography is a learning goal.

## 3. Entry and exit criteria

The exit of one iteration is the entry of the next. **Every** iteration must:

1. run the full fault suite on its architecture;
2. fill its [scorecard](fault-testing.md#11-scorecard) column;
3. explain each "worse" result.

| Iteration | It also ends when |
| --- | --- |
| I1 | All build slices are done and the fault catalog check is green |
| I2 | Two instances of each service run with no double work. When one instance stops, the next request goes to the other. Circuit breaker and bulkhead tests pass |
| I3 | A broker outage loses no event, and a duplicate event has no second business effect |
| I4 | Every row in the [security register](security-seams.md) is closed or has an accepted reason. The real customer and catalog adapters work through the gateway |
| I5 | A report gives the maximum load, the first bottleneck, and before and after numbers for each optimization. `main` has the tag `saga-baseline` |
| I6 | The comparison report is on `main`. The Temporal branch stays unmerged |

I5 sets its target load at the start of its own map, because no measurements exist yet.

**Two or more instances** ([DEC-005](decisions/ORD-I1-DEC-005-recovery-job-and-webhook.md)): I2 proves that they are **correct** (leases, no double work, failover). I5 measures their **capacity**.

## 4. What each iteration adds

| Iteration | Main content |
| --- | --- |
| I2 | One service and one database for each module; service discovery and load balancing; circuit breakers, bulkheads, deadlines, and retries at one layer only; the observability platform |
| I3 | Kafka, outbox, consumer deduplication, limited retries, dead-letter topics, lag alerts; email, shipping and invoice consumers |
| I4 | Keycloak tokens, the gateway route, trust between services, broker access control, secrets, limits on payment tries; the real customer adapter; the real catalog adapter as a separate slice |
| I5 | Load and stress tests; hot SKU, rate limits, caching; tuning of the I2 and I3 limits with load numbers |
| I6 | Temporal for saga coordination only, with secured access; the comparison report |

### Rules for I2

- An open circuit breaker must not mark a payment as failed. An earlier call may have reached the provider, so `recover` still decides.
- Retry at one layer only. Three layers with 3 tries each can make 27 calls.
- A retry on another instance uses the same idempotency key. The first instance may have charged the card before it stopped.

I1 already has timeouts, at most two tries in Pay with a random wait, backoff in the recovery job, and bounded pools ([`lld.md`, section 8](lld.md)). It has no circuit breaker, and no bulkhead for each remote service.

### Rules for I3

**No HTTP fallback when the broker is down.** Events wait in the outbox, and the relay sends them when the broker returns. An HTTP fallback was rejected for these reasons:

| Problem | Why |
| --- | --- |
| Duplicates | The broker may have stored the event, but its reply was lost |
| Wrong order | A new event over HTTP can arrive before an older one in the broker |
| Overload | All traffic moves to HTTP services that were not sized for it |
| Two sagas | The fallback runs rarely, so its bugs appear during an outage |

The outbox gives at-least-once delivery. The relay can publish an event and stop before it marks the row as sent. So each consumer saves the event ID in the same transaction as its own change, and skips a known ID.

**The I3 map must decide:**

- how stock expiry checks the payment when a payment event is late (DEC-004: never release stock while a payment is unsettled);
- when a long outage pauses new checkouts, before the outbox grows too large;
- how email handles duplicates, because sending an email cannot join a database transaction.

## 5. New fault scenarios: first draft

This is a first list. Each iteration's map examines its scenarios in depth, and then adds them to the [fault catalog](fault-testing.md#12-adding-scenarios-in-a-later-iteration) with the next free IDs. They are not in the catalog now, because from slice S12 the catalog check fails for a `planned` row without a test.

| Iteration | New failures |
| --- | --- |
| I2 | Payment bug stops all copies (trigger); one instance stops during Pay; lost reservation reply; slow service; network partition; open circuit breaker during Pay; two recovery jobs |
| I3 | One slow or stopped consumer (trigger, part b); duplicate, out-of-order and poison messages; consumer lag; broker down; relay stops after it publishes |
| I4 | Forged customer header (trigger); expired or forged token; untrusted service call; unauthorized publish; dev endpoint enabled in production |
| I5 | Flash sale on one SKU (trigger); overload; stale cache; instance stopped under load |
| I6 | Saga stops between two services (trigger); worker crash; Temporal server down; workflow code changed while orders are in progress |

## 6. I6: a fair comparison

Only the saga coordination changes, so only it can explain a difference.

| Rule | Detail |
| --- | --- |
| Starting point | The Temporal branch starts from the tag `saga-baseline` |
| Same in both | Business rules, APIs, security level, load scripts, fault suite, stripe-mock delay |
| Same total budget | CPU and memory limits cover everything, including the Temporal server and its database |
| What changes | The code that decides the next step. Kafka still serves email, shipping and invoice |
| Repeats | Run each version five times. Compare the median and the spread |
| Tuning | Give both versions similar tuning effort |
| Freeze | No saga changes on `main` during I6 |
| Result | Only the comparison report goes to `main` |

**What the report compares.** Latency alone is not enough, because payment provider time can hide the difference. For example, 40 ms or 70 ms of coordination on top of an 800 ms provider call differs by less than 4% for the shopper.

| Measure | Question |
| --- | --- |
| Coordination overhead and throughput | What does the saga itself cost, without provider time? |
| Recovery time | A worker stops after payment. When does the order settle? |
| Fault results | Which scorecard rows are better or worse? |
| Traceability | How long does it take to explain one stuck order? |
| Change cost | How many files change to add one step, such as a fraud check? |
| Running cost | Which extra systems must run, and what do they use? |

## 7. Open point

**Named owner of each alert.** The [HLD, section 13](hld.md#13-known-gaps-and-open-points) gives this to the roadmap or to operations. COM-102 did not decide it. The proposal is to decide it in the I2 map, which brings the observability platform.

**Deployment step after I5 (decided 2026-12-18).** A complete cloud deployment of the whole system comes after I5 and before I6. Its own map decides the infrastructure. The MS project report comes after this step. The ladder in section 1, the iteration numbers and the `saga-baseline` tag do not show this step yet. The map that plans it decides them.

## 8. References

| Used in | Source | What we take from it |
| --- | --- | --- |
| I2 and later | [Shopify: 10 Tips for Building Resilient Payment Systems](https://shopify.engineering/building-resilient-payment-systems) (2022) | I2: low timeouts, circuit breakers (with the warning that they are not a complete solution), monitoring, correlation IDs. All: idempotency keys and reconciliation. I5: capacity, load tests for flash sales, and a benchmark gateway in place of the provider's sandbox, which is the role of stripe-mock here |
| I6 | [Temporal: Stripe Sessions 2025](https://temporal.io/in-use/stripe-sessions) | Stripe uses Temporal for critical workflows. This is a vendor source: the claim comes from Temporal, not from Stripe |
