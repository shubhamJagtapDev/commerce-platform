# ORD-I1-DEC-006 — Testing, observability, IDs, errors and the prototype UI

> **Status:** Accepted by the product owner, 2026-12-03
> **Amended:** 2026-12-05 after COM-99: stripe-mock runs as a separate process (Testcontainers image in JUnit), not in-process; provider-fault rules use per-run scenario labels. See [ORD-I1-DEC-007](ORD-I1-DEC-007-stripe-mock.md).
> **Amended:** 2026-12-07, fault-testing guide link and crash mechanics, after COM-101.
> **Amended:** 2026-12-07, prototype UI, after COM-100. See the [COM-100 record](../discussion-records/2026-12-07-com-100-ui-prototype.md).
> **Amended:** 2026-12-11, errors and prototype UI, after COM-105: the final problem types, and the UI's retry rule for `503`. The product owner accepted the changes on 2026-12-11. See [`api.md`](../api.md).
> **Amended:** 2026-12-10, observability, errors and prototype UI, after the COM-103 grilling session. The product owner accepted the changes on 2026-12-10. See [`hld.md`, section 12](../hld.md#12-choices-this-design-makes).
> **Amended:** 2026-12-12, testing, after COM-106 ([`lld.md`](../lld.md)): the scenario label is the order ID (L13); fault points use Spring AOP (L14); API tests check the contract (L15); `./dev-order-service` runs the tests and flows (L18).

## Testing

| Layer | Proves |
| --- | --- |
| JUnit + Testcontainers (PostgreSQL and a stripe-mock image) | **Correctness. The merge gate.** Concurrency, races, crashes and rollback, using an injected clock and latches. |
| Postman collection in `postman/` | Contract and flows over real HTTP against the running stack, including fault flows. Runs in `./dev-order-service verify`, also in CI. |
| Prototype UI | Manual exploration and demo. |
| Fault scorecard | Comparison between iterations. Each scenario F01, F02, … is re-run every iteration. |
| Stripe contract smoke (S13) | The same adapter tests pass against Stripe test mode. It also checks that a `refund.failed` event reaches our webhook receiver, which the spike saw only in the Events API. |

- **Provider faults** are set through stripe-mock `POST /_control/faults`. Each rule is scoped by a scenario label. For the order service the label is the order ID, which `StripeAdapter` sends as `metadata[order_id]` on every "create PaymentIntent" ([`lld.md`, 13.2](../lld.md#132-the-scenario-label-is-the-order-id)). Tests check what the provider saw through the scenario journal. See [ORD-I1-DEC-007](ORD-I1-DEC-007-stripe-mock.md).
- **Crash faults** use named fault points, active only under the `fault-injection` profile. One AOP aspect holds them, so the business code has no test line ([`lld.md`, 13.1](../lld.md#131-fault-points)).
- A **fault-testing guide** ([`fault-testing.md`](../fault-testing.md), COM-101) documents each scenario: what it tests, setup, steps, expected result, layer and scorecard column. Crash faults use `InjectedCrash` (an `Error`) in JUnit and `Runtime.halt` in demos; see the guide, section 5.

## Observability

- I1 produces signals: Spring Boot structured JSON logs with `orderId`, `paymentAttemptId` and `checkoutKey` in MDC; Micrometer stage timers (reserve, provider call, confirm, recover) with p95/p99; outcome counters labelled by result only; two stuck-work gauges (oldest non-final order age; oldest live attempt age, which covers `UNKNOWN`, `CREATED` past grace and `DECLINED` with an open PaymentIntent); a failed-refunds gauge (count of `FAILED` refunds not yet handled by a person); Hikari pool metrics; a counter of webhook events for an unknown order (C11); a counter of `503` replies and failed job runs, and a "Database unavailable" alert (C11b); a gauge of the time since the last finished job run, and a "Recovery job stalled" alert.
- The first slice of I2 builds the platform (`grafana/otel-lgtm`: collector, Prometheus, Loki, Tempo, Grafana), dashboards and alert rules, and captures the I1 baseline before the split. There is no separate observability iteration.

## IDs and errors

- Internal IDs are **UUIDv7**, generated in the application with `java-uuid-generator`, wrapped in strong ID records (`OrderId`, `PaymentAttemptId`, …).
- Customer-facing order number: `ORD-YYMM-XXXXXX` (6 Crockford Base32 characters), unique constraint, one retry on collision.
- Errors follow RFC 9457 `ProblemDetail` with one `OrderingProblem` enum and one global `@RestControllerAdvice`. Types are `urn:commerce:problem:<type>`, as in catalog. The final list (COM-105, [`api.md`, section 5](../api.md#5-problem-type-catalogue)): `invalid-request` (`400`, with `violations`; covers C5 and C7), `webhook-signature-invalid` (`400`), `payment-declined` and `payment-not-completed` (`402`), `order-not-found` and `notification-not-found` (`404`), `insufficient-stock`, `price-changed`, `idempotency-key-in-progress` (checkout only), `reservation-expired`, `order-not-payable`, `payment-already-attempted` (C8), `order-not-cancellable` (`409`), `request-too-large` (`413`), `unsupported-media-type` (`415`), `idempotency-key-reused-with-different-request` (`422`), `internal-error` (`500`), `service-unavailable` (`503` with `Retry-After: 5`, C11b). Dev only: `expiry-change-not-allowed`, `fault-point-not-found`.

## Prototype UI

- Pages: products (with advisory availability), cart (`localStorage`), place order (10-minute countdown), payment page (test PaymentMethod choice), order status (polls), my orders, notification bell, dev panel (fault rules, end one hold soon).
- Two switchable views. The **shopper view** shows order status and refund status, and no internal data. The **developer view** shows payment attempts, stock counters, the provider journal and fault controls.
- Developer data and actions use `/dev/...` endpoints of the order service, active only in the `dev-ui` profile. The browser never calls stripe-mock; the order service does.
- `POST /dev/orders/{id}/expiry` replaces the global "short TTL" for demos.
- At 0:00 the page shows "Time is up" and disables **Pay**.
- While a cancel waits for the money, the shopper sees "Cancelling…" (C10b).
- The UI keeps the checkout key and the Pay key in `localStorage` (C12, C12b).
- On `503`, the UI retries up to 3 times with the same key (`Retry-After`, then backoff with jitter), then shows "Try again" (COM-105, A17).
- Plain HTML and vanilla JavaScript with no build tool, served by the monolith under a `dev-ui` profile. A prototype click-through comes first.

## Build slices (Jira tickets after the spec is complete)

S0 Stripe spike (done 2026-12-04) · S1 skeleton, modules, boundary tests, dev seeds · S2 checkout, reserve, idempotency · S3 stripe-mock v1 · S4 payment attempt, gateway, adapter · S5 recovery job · S6 webhook doorbell · S7 cancel and refunds · S8 in-app notifications · S9 observability minimum · S10 Postman and fault flows · S11 prototype UI · S12 fault-testing guide and scorecard v1 · S13 Stripe contract smoke · E1 retry after a decline or a never-charged attempt · E2 OTP / 3-D Secure.
