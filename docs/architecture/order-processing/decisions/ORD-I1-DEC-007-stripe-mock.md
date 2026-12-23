# ORD-I1-DEC-007 — stripe-mock: API subset, fault rules and scenarios

> **Status:** Accepted by the product owner, 2026-12-05 (COM-99)
> **Amended:** 2026-12-07 (COM-101): the example scenario ID is now `F06-lost-confirm-reply`, as in the [catalog](../fault-testing.md). No rule changed.
> **Amended:** 2026-12-11 (COM-105): the webhook path is `POST /webhooks/stripe`. No rule changed.
> **Amended:** 2026-12-12, decisions 19 and 20, the label table and the open point, after COM-106 (choice L13 in [`lld.md`, section 17](../lld.md#17-choices-made-in-com-106)): the order service's label is the order ID, from `metadata[order_id]`. `metadata[scenario]` stays for stripe-mock's own tests. The product owner accepted the change on 2026-12-12.
> **Amended:** 2026-12-13, "Errors to copy", after the PR #22 review (RV2 and RV3 in [`lld.md`, section 17](../lld.md#corrected-after-the-review-of-pr-22)): the `400` for a confirm without `allow_redirects=never`, and a `403` as a fault. The product owner accepted the change on 2026-12-13.
> **Amended:** 2026-12-21, decision 18 and the rule endpoints, after COM-113 (choice A8 in [`stripe-mock/api.md`](../stripe-mock/api.md#7-choices-made-in-com-113)): the control contract is `contracts/openapi/stripe-mock-control-v1.yaml`, so the contract check covers it; `DELETE /_control/faults?scenario=` is removed, because `DELETE /_control/scenarios/{scenario}` does the same; the `code` of an `error 400` or `403` is optional, because F34 (c) sends a `403` with no code; `DELETE /_control/faults/{id}` deletes one rule, because F12 removes its retrieve rule while other rules stay. The product owner accepted the change on 2026-12-21.
> **Inputs:** [COM-98 spike](../spikes/stripe/README.md), [proposed subset](../spikes/stripe/fake-stripe-subset.md), [observed behaviour](../spikes/stripe/observed-behaviour.md), [ORD-I1-DEC-003](ORD-I1-DEC-003-payment-provider-and-fake-stripe.md), [ORD-I1-DEC-006](ORD-I1-DEC-006-testing-observability-ids-errors.md)

**stripe-mock** is our stateful stand-in for Stripe. It is a separate Spring Boot application. Older records call it "fake-stripe"; the two names mean the same thing.

stripe-mock is **not** Stripe's official [`stripe/stripe-mock`](https://github.com/stripe/stripe-mock). That tool is stateless and has no fault injection; the charting session rejected it.

## Terms in this record

A term has the meaning given here, in the context named. These are testing terms, not Ordering domain language, so they are not in the Ordering glossary.

| Term | Context | Meaning |
| --- | --- | --- |
| **stripe-mock** | Local runs and tests | Our separate process that copies a subset of the Stripe API and can inject faults on request. |
| **`/v1` API** | stripe-mock | The Stripe-compatible endpoints. `StripeAdapter` calls them through `stripe-java`, exactly as it calls Stripe. |
| **Control API** | stripe-mock | The `/_control/**` endpoints. Tests use them to set faults and read what stripe-mock saw. Real Stripe has no such API. |
| **Processing** | stripe-mock | stripe-mock's own work for one `/v1` call: change its state, save it in **its own** database, and queue webhook events. It never means a transaction in the order service. |
| **Fault scenario** | Order-service tests and the fault-testing guide | One named test case from the catalog, for example `F06-lost-confirm-reply` (catalog: [`fault-testing.md`](../fault-testing.md), COM-101). It gives the meaning ("the confirm reply is lost"). |
| **Scenario label** | stripe-mock | The text value that ties calls and rules to one test run. For the order service it is the order ID. stripe-mock's own tests use `<catalog id>:<run id>`, for example `F06-lost-confirm-reply:01JF…`. stripe-mock only matches it; it does not know what it means. |
| **Fault action** | stripe-mock code | One thing that stripe-mock *can* do instead of normal behaviour: `delay`, `error`, webhook `drop`, `duplicate`, `delay`. The list is fixed in code. |
| **Fault rule** | stripe-mock data | One instruction, sent by a test: "for this scenario label, on this operation, do this fault action, N times". Stored in stripe-mock's database. |
| **Journal** | stripe-mock | The ordered record of what stripe-mock saw and did for one scenario label: `/v1` calls and webhook delivery attempts. |

### Who owns what

| Layer | Example | Lives in | Written by |
| --- | --- | --- | --- |
| Fault action | `delay` with `phase: after_processing` | stripe-mock Java code | Us, once, when we build stripe-mock |
| Fault rule | "label `F06…:01JF…`, `payment_intent.confirm`, delay after processing, 1 time" | stripe-mock database, through `POST /_control/faults` | The test, at run time |
| Fault scenario | "F06: Stripe charges, but the confirm reply is lost" | Test code and `fault-testing.md` | Us, in the order-service tests (COM-101) |

stripe-mock starts with **zero** fault rules. With zero rules it behaves like Stripe.

## Component view

```mermaid
flowchart LR
    subgraph OS["order service (later)"]
        A["StripeAdapter<br/>stripe-java 31.2.0"]
        W["POST /webhooks/stripe"]
        T["tests, Postman fault flows,<br/>UI fault panel"]
    end
    subgraph SM["stripe-mock (tools/stripe-mock)"]
        V["/v1 API<br/>(Stripe wire format)"]
        C["/_control API<br/>(our API, RFC 9457)"]
        S["webhook sender"]
    end
    DB[("stripe_mock database<br/>compose PostgreSQL")]
    A -->|"Bearer sk_test_…, form body"| V
    T -->|"JSON"| C
    V --> DB
    C --> DB
    S -->|"Stripe-Signature"| W
    DB --> S
```

## Decisions

### Module, runtime and data

| # | Decision |
| --- | --- |
| 1 | stripe-mock is a Spring Boot `4.1.0`, Java 25 application in `tools/stripe-mock`, Gradle path `:tools:stripe-mock`. `tools/` shows that it is test infrastructure: it is not a bounded context and is never deployed. It joins the root `check`, the secret scan and the boundary script. The boundary script fails if any service's `build.gradle.kts` refers to `:tools:stripe-mock`. |
| 2 | It runs from an IntelliJ run configuration or from the terminal with `./gradlew :tools:stripe-mock:bootRun`. No container now. |
| 3 | Later, order-service JUnit tests start it as a **Testcontainers** image built from this module. This replaces "fake-stripe in-process" in DEC-006: a separate application cannot run inside another service's JVM without a Gradle dependency between modules, which AGENTS.md forbids. The root build creates the image before those tests run ([`lld.md`, 15](../lld.md#15-local-stack-and-scripts)). |
| 4 | It owns a `stripe_mock` database and a `stripe_mock_app` role on the compose PostgreSQL (`127.0.0.1:55432`). `deployment/local/postgres/init-databases.sh` creates the database and role, as for catalog and identity. Flyway migrations and the datasource configuration live in the stripe-mock project. An existing volume needs a one-time command, documented with the module; `./dev reset` is not needed. |
| 5 | Wire IDs use Stripe prefixes: `pi_`, `ch_`, `re_`, `evt_`, then 24 random base62 characters. The wire ID is the primary key (`text`). Fault-rule IDs are UUIDv7. |

Tables (purpose only; the build ticket designs the columns and constraints): `payment_intent`, `charge` (internal; no `/v1/charges` endpoint), `refund`, `idempotency_record`, `event`, `webhook_delivery`, `fault_rule`, `journal_entry`.

### `/v1` API: copy Stripe exactly

| # | Decision |
| --- | --- |
| 6 | `/v1/**` copies Stripe API version `2025-12-15.clover`: form-encoded bodies with bracket keys (`metadata[order_id]=…`), snake_case JSON replies, the Stripe `error` envelope and Stripe headers. **This is a recorded exception** to `docs/development/java-spring-boot-coding-standards.md` (RFC 9457, naming, JSON bodies): `stripe-java` expects Stripe's format, and wire compatibility is the purpose of stripe-mock. |
| 7 | The reference is Stripe's own OpenAPI spec: [`stripe/openapi`](https://github.com/stripe/openapi) tag **`v2152`**. `stripe-java` `31.2.0` names this tag in its `OPENAPI_VERSION` file and pins `ApiVersion.CURRENT = "2025-12-15.clover"` (checked 2026-12-05). We write no contract of our own for `/v1`. The contract smoke slice (DEC-003 item 5) is the check. |
| 8 | `/v1` accepts one configured secret key, default `sk_test_stripe_mock`. Any other key, or no key, gets `401` `invalid_request_error` with no `code`, as seen in the spike. |

**Endpoints.**

| Endpoint | Used by |
| --- | --- |
| `POST /v1/payment_intents` (no `confirm=true`) | payment attempt |
| `POST /v1/payment_intents/{id}/confirm` | payment attempt, E1 |
| `GET /v1/payment_intents/{id}` | recover |
| `POST /v1/payment_intents/{id}/cancel` | expiry, decline cleanup, customer cancel |
| `POST /v1/refunds` | refunds |
| `GET /v1/refunds/{id}` and `GET /v1/refunds?payment_intent=` | recover |

Not implemented: `confirm=true` on create, search, Checkout Sessions, capture, `/v1/charges`, `/v1/events`, `/v1/webhook_endpoints`, `confirmation_token` (`ctoken_*`). A `confirmation_token` gets a Stripe-shaped `400`.

**Fields.**
- PaymentIntent: `id, object, amount, amount_received, currency, status, capture_method, metadata, latest_charge, last_payment_error, next_action, canceled_at, cancellation_reason`.
- Refund: `id, object, amount, currency, status, payment_intent, charge, metadata, failure_reason, failure_balance_transaction, pending_reason`.
- Error: `error.{type, code?, decline_code?, message, payment_intent?}`.
- Headers: read `Idempotency-Key`; send `Idempotent-Replayed` and `Stripe-Should-Retry`.

**PaymentIntent states.**

```mermaid
stateDiagram-v2
    [*] --> requires_payment_method: create
    requires_payment_method --> succeeded: confirm, good card
    requires_payment_method --> requires_payment_method: confirm, decline (402)
    requires_payment_method --> requires_action: confirm, pm_card_authenticationRequired (E2)
    requires_payment_method --> canceled: cancel
    requires_action --> canceled: cancel
    succeeded --> [*]
    canceled --> [*]
```

A declined intent can be confirmed again and succeed (seen). Confirm on `canceled`, and cancel on `canceled` or `succeeded`, give `400 payment_intent_unexpected_state` with the intent in the error.

**Refund states.**

```mermaid
stateDiagram-v2
    [*] --> succeeded: create (pm_card_visa, pm_card_refundFail)
    [*] --> pending: create (pm_card_pendingRefund)
    succeeded --> failed: pm_card_refundFail only, after refund-fail delay
    pending --> succeeded: after pending-settle delay, or settle control call
    pending --> failed: settle control call
    failed --> [*]
    succeeded --> [*]
```

| Test input | Behaviour | Source |
| --- | --- | --- |
| `pm_card_visa` | Charge succeeds; refunds succeed at once. | seen |
| `pm_card_visa_chargeDeclined`, `pm_card_chargeDeclined` | `402` `card_declined` / `generic_decline`. | seen |
| `pm_card_visa_chargeDeclinedInsufficientFunds` | `402` `card_declined` / `insufficient_funds`. | seen |
| `pm_card_authenticationRequired` | `requires_action`, `next_action.type=use_stripe_sdk` (E2 only). | seen |
| `pm_card_refundFail` | Refund replies `succeeded`. After the refund-fail delay (default 10 s; Stripe: a few minutes) it becomes `failed`, `failure_reason=expired_or_canceled_card`, then `refund.updated` and `refund.failed`. | seen |
| `pm_card_pendingRefund` | Refund replies `pending`, `pending_reason=insufficient_funds`. After the pending-settle delay it becomes `succeeded`, then `refund.updated`. | seen (pending), [doc](https://docs.stripe.com/testing#refunds) (later success) |

**Errors to copy.** `402 card_declined`; `400 payment_intent_unexpected_state`, `charge_already_refunded`, `parameter_missing`, `amount_too_small`, `idempotency_error`, and refund-after-failed-refund (no `code`, message "A previous attempt to refund charge … failed"); `401` bad key; `404 resource_missing`; on confirm, `400 invalid_request_error` with no `code` when the create did not send `automatic_payment_methods[allow_redirects]=never` and the confirm has no `return_url` (seen; RV2 in [`lld.md`](../lld.md#corrected-after-the-review-of-pr-22)); `409 idempotency_key_in_use`. Fault-only: `403` (the key has no permission), `500 api_error` and `429 rate_limit_error`, shapes from Stripe documentation.

| # | Decision |
| --- | --- |
| 9 | Amount and currency: any lowercase 3-letter currency is accepted, with no conversion. Below a configurable minimum (default `50` minor units): `400 amount_too_small`. Missing `amount` or `currency`: `400 parameter_missing`. |

### Idempotency

| # | Decision |
| --- | --- |
| 10 | A key is scoped by the API key. The key is locked when the call arrives. A second call with the same key while the first runs gets `409 idempotency_key_in_use`. |
| 11 | stripe-mock saves the HTTP status and the raw reply body once processing starts, also for `402` and fault `500`. It does not save validation errors (`400` before processing) or `429`. |
| 12 | A replay returns the saved bytes with `Idempotent-Replayed: true`. The same key with a different body gives `400 idempotency_error`. A replay after a later state change still returns the old body (seen). |
| 13 | Retention is 24 h, configurable. `DELETE /_control/idempotency-keys/{key}` simulates key expiry. |

### Webhooks

| # | Decision |
| --- | --- |
| 14 | One endpoint URL and one signing secret come from `application.yml`. They play the role of the Stripe Dashboard. The order service reads the same `whsec_…` from its own configuration; it never registers itself. `/v1/webhook_endpoints` is not implemented. |
| 15 | Events: `payment_intent.succeeded`, `payment_intent.payment_failed`, `payment_intent.canceled`, `refund.created`, `refund.updated`, `refund.failed`. Keys as seen: `id, object, api_version, created, data.object, livemode, pending_webhooks, request, type`. `api_version` is `2025-12-15.clover`. |
| 16 | stripe-mock saves the event in the same transaction as the state change. A background sender delivers it after that transaction. Header `Stripe-Signature: t=<unix>,v1=<hex HMAC-SHA256(secret, t + "." + rawBody)>`. |
| 17 | After a non-2xx reply or a timeout, the sender tries again 3 times, with 1 s, 5 s and 25 s backoff (configurable). Each try uses the same event `id`. |

```yaml
stripe-mock:
  api-key: sk_test_stripe_mock
  webhook:
    url: http://localhost:<order-service-port>/webhooks/stripe
    signing-secret: whsec_stripe_mock_local   # same value in order-service config
    retry-backoff: [1s, 5s, 25s]
  refund:
    fail-delay: 10s
    pending-settle-delay: 10s
  idempotency:
    retention: 24h
  amount:
    minimum-minor: 50
```

Ports and final property names belong to the build ticket and the `./dev` wiring.

### Control API: fault rules and scenarios

| # | Decision |
| --- | --- |
| 18 | `/_control/**` is our API. It follows the repository standard: JSON, Bean Validation, RFC 9457 errors, springdoc annotations, a contract in `contracts/openapi/stripe-mock-control-v1.yaml` and a Postman folder. |
| 19 | Every fault rule has a scenario label. There are no global rules, so parallel tests cannot affect each other. A call with no scenario label never matches a rule. **Which label:** `metadata[scenario]` if the create has it, else `metadata[order_id]` (L13). |
| 20 | Every label is used by one run only. An order ID is a UUIDv7, and each test makes its own order. stripe-mock's own tests use `<catalog id>:<run id>`, with a UUIDv7 run id. Each run sets its rules again from test code. Old rules and old journal entries can never touch a new run. |
| 21 | No decline fault action. Declines come only from `pm_card_*`, so the same test also runs against real Stripe in the contract smoke slice. |
| 22 | When several rules match one call, the oldest rule is used first. Each use lowers its `remaining` count; a rule with `remaining = 0` no longer matches. |

**Rule shape.**

```json
POST /_control/faults
{
  "scenario": "F06-lost-confirm-reply:01JF…",
  "operation": "payment_intent.confirm",
  "action": { "type": "delay", "phase": "after_processing", "millis": 90000 },
  "times": 1
}
→ 201 { "id": "<uuidv7>", "scenario": "…", "operation": "…", "action": { … }, "times": 1, "remaining": 1 }

GET    /_control/faults?scenario=…
DELETE /_control/faults/{id}
```

`times` is 1 or more; the default is 1.

**Operations.** `payment_intent.create`, `payment_intent.confirm`, `payment_intent.retrieve`, `payment_intent.cancel`, `refund.create`, `refund.retrieve`, `refund.list`, and `webhook.<event type>` (for example `webhook.payment_intent.succeeded`).

**Fault actions on `/v1` operations.**

| Action | What stripe-mock does | Real-world meaning |
| --- | --- | --- |
| `delay`, `phase: before_processing`, `millis` | Waits, then processes normally. | Stripe is slow. If the client gives up during the wait, nothing has happened **yet**, but it still happens after the wait. A retry with the same key during the wait gets `409`; after the wait it gets the replay. |
| `delay`, `phase: after_processing`, `millis` | Processes and saves first (the charge exists), then waits before it replies. | Stripe charged the card, but the reply was lost on the network. |
| `error`, `status: 500` | Does not process. Returns the documented `api_error` body. The reply is saved for the key, so a replay returns the same `500`. | Stripe internal error. |
| `error`, `status: 429` | Does not process. Returns the documented `rate_limit_error` body. The reply is not saved. | Rate limit. |
| `error`, `status: 400` or `403`, with an optional `code` | Does not process. Returns the given error, with the `code` if one is given. The reply is not saved. | `400`: Stripe refuses our request (F34 (a), (b)). `403`: our key has no permission (F34 (c)). |

**Fault actions on `webhook.<event type>`.**

| Action | What stripe-mock does | Real-world meaning |
| --- | --- | --- |
| `drop` | Does not send the event. | The event is missing. |
| `duplicate`, `count` | Sends the same event `id` `count` extra times. | Stripe sends an event again. |
| `delay`, `millis` | Holds the event, so a later event can arrive first. | A late or out-of-order event. |

**Finding the scenario label on each call.** Only create carries `metadata`, so stripe-mock stores the label and finds it again later:

```mermaid
sequenceDiagram
    participant T as Test
    participant O as Order service
    participant A as StripeAdapter (production code)
    participant M as stripe-mock
    T->>O: checkout
    O-->>T: order 0193…a1
    T->>M: POST /_control/faults {scenario: 0193…a1, operation: payment_intent.confirm, …}
    T->>O: payment attempt
    O->>A: create payment attempt
    A->>M: POST /v1/payment_intents  metadata[order_id]=0193…a1
    M->>M: store pi_123 with its scenario label
    A->>M: POST /v1/payment_intents/pi_123/confirm  (no metadata)
    M->>M: load pi_123 → label → a rule matches → apply the fault action
    M-)O: webhook payment_intent.succeeded (data.object = pi_123 → same label)
```

The test does not call `/v1` itself. `StripeAdapter` does, and it sends `metadata[order_id]` in production too. So the order service has no test code for the label. stripe-mock's own tests call `/v1` directly and send `metadata[scenario]`.

| Call or event | The label comes from |
| --- | --- |
| `payment_intent.create` | `metadata[scenario]` in the request; if absent, `metadata[order_id]` (L13) |
| `payment_intent.confirm`, `.retrieve`, `.cancel` | The stored PaymentIntent |
| `refund.create` | The refund's `metadata[scenario]`; if absent, the parent PaymentIntent |
| `refund.retrieve`, `refund.list` | The stored refund, or the PaymentIntent named in `payment_intent=` |
| `payment_intent.*` events | The PaymentIntent in `data.object` |
| `refund.*` events | The refund in `data.object` |

**Other control endpoints.**

| Endpoint | Purpose |
| --- | --- |
| `GET /_control/scenarios/{scenario}/journal` | Ordered `/v1` calls (operation, object ID, idempotency key, replayed or not, HTTP status, fault rule applied) and webhook delivery attempts (event ID, type, try number, reply status). Tests use it to check, for example, "exactly one charge" or "event sent twice". |
| `DELETE /_control/scenarios/{scenario}` | Removes that label's fault rules. Housekeeping only: correctness depends on decision 20, not on this call. Stored Stripe objects stay, as in Stripe. |
| `POST /_control/refunds/{id}/settle` `{ "status": "succeeded" \| "failed" }` | Forces a `pending` refund to an outcome at once. No Stripe equivalent: it saves test time, and it gives a pending refund that fails. |
| `DELETE /_control/idempotency-keys/{key}` | Simulates key expiry. |

**Who calls the control API.** Order-service JUnit tests (arrange step), Postman fault flows (S10) and the prototype UI fault panel (S11). Nothing is loaded at startup.

### Security

| # | Decision |
| --- | --- |
| 23 | `/_control` has no authentication. The application refuses to start unless the active profile is `local` or `test`. Under `local` it binds `127.0.0.1`. Inside a Testcontainers container it binds all interfaces of the container only; the host port is the random one that Testcontainers maps. See `security-seams.md`. |

## Open point: scenario label propagation

> **Status:** Closed, 2026-12-12 (COM-106, choice L13). The heading stays, because other documents link to it.

**The gap was:** stripe-mock read the label only from `metadata[scenario]`, and nothing passed a label from the test, through the order service, to `StripeAdapter`.

**The answer:** the label is the order ID. `StripeAdapter` already sends `metadata[order_id]` on every create.

| Question | Answer |
| --- | --- |
| Entry: how does the label get into the order service? | It does not. The test reads the order ID from the checkout reply. Checkout never calls the provider, so the test can set its rule before Pay |
| Storage | None. The order ID is stable, so a create replay sends the same body, also after a crash (F24) and for a later try (E1) |
| Hand-off | None. `metadata[order_id]` is production data (DEC-005 rule 4) |
| Safety | No new trust seam. No endpoint accepts test input |

Rejected: a test-only header and a column for the label. They add test code to the service and a seam that production must ignore. A label kept only for one request also breaks the create replay. Full reasoning: [COM-106 discussion record, L13](../discussion-records/2026-12-12-com-106-low-level-design.md#l13-the-scenario-label).

## Rejected alternatives

Full reasoning, with sources and an explanation guide: [Why we build our own stripe-mock](../stripe-mock-why.md).

| Alternative | Why rejected |
| --- | --- |
| Stripe's official `stripe/stripe-mock` | Stateless ("Data you send on a `POST` request … will be completely ignored"), returns success instead of errors, and is locked to the latest API version while we pin `2025-12-15.clover`. |
| Stripe test mode as the merge gate | Cannot force `500` or `429`; a lost reply is a timing race; refund failure takes minutes; needs the network; parallel runs share one account. Kept as the judge in the contract smoke slice. |
| WireMock stubs in each test | Good fault and delay tools, but Stripe's states, idempotency rules, webhook signatures and retries would be scripted again in every test, and no single copy could be checked against Stripe. Added 2026-12-05; not in the original charting table. |
| Run stripe-mock inside the order-service JVM | Needs a Gradle dependency between modules (forbidden) and is not how `StripeAdapter` meets Stripe. |
| Tests expect a stripe-mock that is already running | Tests are no longer self-contained; the merge gate becomes fragile. |
| `services/stripe-mock` | `services/` holds deployed bounded contexts. Both folders need the same build-script lines. |
| RFC 9457 and JSON on `/v1` | `stripe-java` would fail to parse replies. |
| Implement `/v1/webhook_endpoints` | The order service never registers itself; configuration matches how Stripe is used. |
| A `decline` fault action | `pm_card_*` gives the same result and also runs against real Stripe. |
| Global fault rules | One test's fault would break a parallel test. |
| Fixed scenario labels (`F06`) | Rules and journal entries from an earlier run would leak into the next one, because data persists in PostgreSQL. |

## Links

- COM-99 (this decision), COM-98 (spike), COM-101 (fault scenario catalog)
- [stripe/openapi `v2152`](https://github.com/stripe/openapi/tree/v2152), [Testing: refunds](https://docs.stripe.com/testing#refunds), [Idempotent requests](https://docs.stripe.com/api/idempotent_requests), [Webhook signatures](https://docs.stripe.com/webhooks#verify-manually), [Error codes](https://docs.stripe.com/error-codes)
