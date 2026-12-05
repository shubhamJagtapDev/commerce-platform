# Why we build our own stripe-mock

> **Status:** Explanation of an accepted decision. The decision is in [ORD-I1-DEC-003](decisions/ORD-I1-DEC-003-payment-provider-and-fake-stripe.md) and [ORD-I1-DEC-007](decisions/ORD-I1-DEC-007-stripe-mock.md). This page records the reasons in full, so that anyone can explain them in a review, a design discussion or an interview.
> **Written:** 2026-12-05 (COM-99). External facts were checked on that date against the sources at the end.

## The short answer

> The order service must survive the bad days of a payment provider: a charge whose reply is lost, a `500`, a `429`, a webhook that arrives twice, late or never, and a refund that succeeds and then fails. These failures are the reason our recovery job, webhook doorbell and idempotency design exist. To prove that design, every one of those failures must be repeatable on demand, in seconds, offline and in parallel tests.
>
> **Stripe test mode** is the real behaviour, but it cannot produce `500` or `429` on demand, and it is slow, shared and online. **Stripe's own `stripe/stripe-mock`** is stateless by design and returns success instead of errors, so it cannot model a payment at all. **WireMock** can inject faults, but every test would have to script Stripe's state machine, idempotency rules and webhook signatures again, by hand. Those scripts are themselves unverified copies of Stripe.
>
> So we write the Stripe behaviour **once**, in one small stateful server that speaks Stripe's real wire format, and add a fault-control API. We keep it honest by running the same adapter tests against real Stripe test mode.

## 1. What the order service must prove

The I1 design makes claims about money. Each claim needs a test that forces the matching failure. The claims come from [DEC-004](decisions/ORD-I1-DEC-004-checkout-reservation-and-states.md) and [DEC-005](decisions/ORD-I1-DEC-005-recovery-job-and-webhook.md):

| # | Claim we must prove | Failure we must force |
| --- | --- | --- |
| 1 | A lost reply never causes a double charge, and the order still ends correctly. | Stripe charges the card, but the reply never reaches us. |
| 2 | A timeout before Stripe acts is resolved by `recover` (retrieve), not by guessing. | The call times out before Stripe processes it. |
| 3 | A `500` or `429` keeps the payment attempt open and is retried with the same idempotency key. | Stripe returns `500` or `429`. |
| 4 | A replayed `500` is handled (open point 2 of the spike). | The same key replays a saved `500`. |
| 5 | Two concurrent calls with one key do not create two charges. | Stripe returns `409 idempotency_key_in_use`. |
| 6 | A duplicate webhook is processed once. | The same event `id` arrives twice. |
| 7 | An old webhook cannot move an order backwards. | Events arrive out of order. |
| 8 | A missing webhook does not leave an order stuck. The recovery job finds it. | An event is never delivered. |
| 9 | A refund that fails later is detected and alerts a person. | A refund goes `succeeded` → `failed` after a delay. |
| 10 | A decline cancels the PaymentIntent, and the order follows DEC-004 rule 5. | The card is declined, and the intent stays usable. |

The fault scorecard (DEC-001 rule 5, DEC-006) runs these scenarios in **every** iteration, I1 to I6. So they must be cheap, fast and reliable to run, many times, for a long time.

```mermaid
flowchart LR
    C["Design claims<br/>(DEC-004, DEC-005)"] --> S["Fault scenarios<br/>F01, F02, …"]
    S --> R["Fault scorecard<br/>every iteration"]
    S -->|"each needs"| F["A forced provider failure<br/>on demand, repeatable"]
```

## 2. The options in detail

### 2.1 Stripe test mode (sandbox)

**What it is.** The real Stripe API with test keys. It is real behaviour: real states, real idempotency, real webhooks, real test cards. Our COM-98 spike used it.

**What it does well.**
- It is the truth. If test mode does something, Stripe does it.
- Test cards give declines (`pm_card_chargeDeclined`), 3-D Secure (`pm_card_authenticationRequired`) and asynchronous refunds (`pm_card_refundFail`, `pm_card_pendingRefund`).
- `stripe listen` forwards webhooks to `localhost`. `stripe trigger` creates example events. Note: `stripe trigger` sends real API requests, so it also creates real objects in the account.

**What it cannot do, concretely.**

| Need | What happens in test mode | Evidence |
| --- | --- | --- |
| `500` on demand | Cannot be forced. | Spike: "`5xx` cannot be forced" |
| `429` on demand | Only by flooding the account. The sandbox limit is 25 requests per second. Stripe discourages load tests in a sandbox. | Spike; [rate limits](https://docs.stripe.com/rate-limits) |
| Replayed `500` | Cannot be forced. | Spike: "Documentation only" |
| Lost reply after the charge | Only imitated with a short client timeout. It is a race with Stripe's real latency. Sometimes Stripe finishes first and sometimes not. We cannot choose "before processing" or "after processing". | Spike: 0.9 s client timeout, Stripe completed the request |
| Refund `succeeded` → `failed` | Works, but takes about 2 minutes. | Spike |
| Dropped, duplicated, late webhook | Only by hand: stop the listener, or resend from the Dashboard or CLI. It cannot be scripted per test. | Spike: "Seen by resend" |
| Idempotency key expiry | Takes 24 hours. | Spike |
| Offline CI | Not possible. It needs the network and an account key in CI. | — |
| Parallel tests kept apart | One shared sandbox for all runs. Webhooks for one test can reach another test's listener. | — |

Stripe itself says this for load tests: "We generally discourage this practice because API limits are lower in a sandbox". It recommends "a configurable system for mocking out requests to the Stripe API, which you can enable for load tests" ([rate limits](https://docs.stripe.com/rate-limits)). That is the kind of system that we build.

**Verdict.** We keep test mode as the **judge**, not as the merge gate. The contract smoke slice (S13) runs the same adapter tests against it.

### 2.2 Stripe's official `stripe/stripe-mock`

**What it is.** A Go server: "a mock HTTP server based on the real Stripe API. It accepts the same requests and parameters that the Stripe API accepts, and rejects requests whose parameters are not recognized or have incorrect types." "It is powered by the Stripe OpenAPI specification". Its replies come from resource fixtures that "are hardcoded". Stripe uses it to test its own SDKs. It is "meant for basic sanity checks".

**What it does well.**
- Request validation against Stripe's real schema, with JSON Schema.
- Real reply shapes, so a client can check that it parses them.
- Fast, offline, free.

**What it cannot do, in its own words** ([README](https://github.com/stripe/stripe-mock)).

| Limitation (quoted) | What it means for us |
| --- | --- |
| "stripe-mock is stateless. Data you send on a `POST` request will be validated, but it will be completely ignored beyond that." | Create `pi_A`, then retrieve `pi_A`: we get a fixture, not our intent. There is no state machine, so there is no payment to test. |
| "Testing for specific responses and errors is currently not supported. It will return a success response instead of the desired error response." | No declines, no `400 payment_intent_unexpected_state`, no `409`, no `500`. Every failure scenario becomes a success. |
| "locked to the latest version of Stripe's API" | We pin `2025-12-15.clover`. The spike saw that the next version, `2026-11-18.endive`, rejects `payment_method_types` with a `400`. A mock that follows "latest" can break our tests, or pass them, for reasons that our pinned production code never meets. |
| "We are currently **not** planning to add statefulness or more sophisticated testing features" | We cannot wait for these features. They are not coming. |

The README does not mention idempotency replay, webhooks or fault injection. Stripe's own advice in the same README: "Always test changes to your Stripe integration against testmode."

**Verdict.** It answers "Is my request well formed?". We need the answer to "Does my order stay correct when Stripe fails?". Rejected.

### 2.3 WireMock (a general HTTP stub server)

This option was not in the original charting table (2026-12-03). It was added on 2026-12-05, because it is the strongest general-purpose alternative.

**What it is.** A widely used Java HTTP stub server. It runs in-process, standalone or in Testcontainers. Tests register stubs: "when this request matches, return this reply".

**What it does well, and it does a lot** ([WireMock docs](https://wiremock.org/docs/)).
- **Faults:** `EMPTY_RESPONSE`, `MALFORMED_RESPONSE_CHUNK`, `RANDOM_DATA_THEN_CLOSE`, `CONNECTION_RESET_BY_PEER`. The docs say that the last one "only seems to work properly on *nix OSs".
- **Delays:** fixed (`withFixedDelay`), random (log-normal, uniform), and chunked dribble (`withChunkedDribbleDelay`).
- **State:** "A scenario is essentially a state machine whose states can be arbitrarily assigned." It starts at `Scenario.STARTED`. Stubs match with `whenScenarioStateIs(...)` and move with `willSetStateTo(...)`.
- **Webhooks:** it "can make asynchronous outbound HTTP calls when an incoming request is matched to a specific stub", with templated bodies and delays.

**Why it is still the wrong tool for us.** WireMock gives *mechanisms*. It does not give *Stripe*. Each item below must be written by hand as stubs:

| Stripe behaviour we need | With WireMock | Cost |
| --- | --- | --- |
| Create `pi_X`, then confirm and retrieve **that** `pi_X` with its current status | A scenario is a named state machine, not a store of objects keyed by generated IDs. Many intents per test, each in its own state, need a custom extension or one scenario per intent. | Custom Java code |
| Idempotency: save the first reply, replay the same bytes, `400` on a changed body, `409` while running, do not save `429` or validation errors | No built-in concept. Every rule is custom logic. | Custom Java code |
| Decline, then confirm again and succeed (seen in the spike) | A state transition per test, scripted per test. | Script in every test |
| Refund `succeeded`, then `failed` later, with `refund.updated` and `refund.failed` | A timed state change plus two delayed webhooks, scripted. | Script in every test |
| `Stripe-Signature: t=…,v1=HMAC_SHA256(secret, t.rawBody)` on each webhook | The webhook page shows templating, but no HMAC helper. The signature covers the exact raw body and a timestamp. | Probably a custom extension (not confirmed) |
| Webhook retries with the same event `id` after a non-2xx reply | Not a built-in rule. | Custom Java code |
| "Charge exists, but the reply is lost" | Possible: change the state on match, then delay the reply. This part works well. | Script per test |
| Parallel tests kept apart | Scenario state is shared by name. Each test needs unique scenario names in every stub. | Discipline in every test |

**The real problem is where the Stripe knowledge lives.** With WireMock, Stripe's rules are copied into the stubs of each test. Every copy can be a little wrong, and no single place can be checked against real Stripe. When we find that Stripe behaves differently (as the spike did four times: refund `succeeded` → `failed`, refund events without `order_id`, `automatic_async`, the decline that keeps the intent usable), we must find and fix every copy.

Our stripe-mock puts that knowledge in **one** place, and the contract smoke slice checks that one place against real Stripe. A test then only says *which fault*. It does not say *how Stripe behaves*.

```mermaid
flowchart TB
    subgraph W["WireMock: Stripe rules copied into tests"]
        T1["Test F03<br/>stubs: states, idempotency, signature"]
        T2["Test F07<br/>stubs: states, idempotency, signature"]
        T3["Test F12<br/>stubs: states, idempotency, signature"]
    end
    subgraph O["stripe-mock: Stripe rules in one place"]
        M["stripe-mock<br/>states, idempotency, webhooks, signature"]
        U1["Test F03: 1 fault rule"] --> M
        U2["Test F07: 1 fault rule"] --> M
        U3["Test F12: 1 fault rule"] --> M
        M -.->|"checked by contract smoke"| S["Stripe test mode"]
    end
```

**A fair note.** If our stripe-mock were built on top of WireMock, with extensions for state, idempotency and signatures, it would still be "our own stripe-mock". The choice is not "WireMock or not". It is "Stripe behaviour written once, or in every test". We chose Spring Boot over WireMock extensions because the team learns Spring, the repository standards apply, and the state lives in PostgreSQL, where tests and people can inspect it.

**Verdict.** Excellent for a few transport faults on a simple API. Not a good fit for a stateful payment API whose rules we must also prove. Rejected as the main tool.

### 2.4 An in-process Java fake behind our port

**What it is.** A class in the order service that implements `PaymentGateway` directly, with no HTTP.

**Why rejected.** It skips everything between the port and Stripe: `StripeAdapter`, `stripe-java`, form encoding, SDK retries and their idempotency keys, timeouts, error-to-exception mapping (`CardException`, `ApiException`, …) and webhook signature checks. Those are exactly the places where payment bugs hide. It still has a place in unit tests of domain rules.

## 3. Side-by-side

| Behaviour the order service must survive | Stripe's stripe-mock | Stripe test mode | WireMock | In-process fake | **Our stripe-mock** |
| --- | --- | --- | --- | --- | --- |
| Create, then retrieve gives the **same** PaymentIntent | No: fixture | Yes | Custom code | Yes | **Yes** |
| Decline with `pm_card_chargeDeclined`, retry, succeed | No: "success instead of error" | Yes | Script per test | Yes | **Yes** |
| Idempotency replay, `409`, `400 idempotency_error` | No | Yes | Custom code | Custom code | **Yes** |
| Signed webhooks | No webhooks | Yes, via `stripe listen` | Custom signature | Not HTTP | **Yes** |
| Duplicate, late, missing, out-of-order webhooks on demand | No | By hand | Script per test | Not HTTP | **Yes, 1 rule** |
| Charge succeeds, reply lost | No | A timing race | Script per test | Not HTTP | **Yes, 1 rule** |
| Timeout before processing | No | A timing race | Yes | Not HTTP | **Yes, 1 rule** |
| `500`, replayed `500`, `429` | No | **Cannot be forced** | Yes (no replay rule) | Not HTTP | **Yes, 1 rule** |
| Refund `succeeded` → `failed` | No | Yes, about 2 min | Script per test | Custom code | **Yes, seconds** |
| Pinned API version `2025-12-15.clover` | No: latest only | Yes | Whatever we script | n/a | **Yes** |
| Tests the real `StripeAdapter` + `stripe-java` | Yes | Yes | Yes | **No** | **Yes** |
| Offline, fast, parallel tests kept apart | Offline, fast | **No** | Yes, with care | Yes | **Yes: per-run labels** |
| Stripe rules written in one place, checked against Stripe | n/a | n/a | **No: copied per test** | One place, not checked | **Yes: contract smoke** |

## 4. The layered approach: we use more than one tool

We do not throw the other tools away. Each one answers the question that it answers best:

```mermaid
flowchart TB
    U["Unit tests<br/>domain rules, no HTTP"] --> I
    I["Integration and fault tests (merge gate)<br/>real StripeAdapter + stripe-java → our stripe-mock"] --> C
    C["Contract smoke (S13)<br/>the same adapter tests → Stripe test mode"]
    C -->|"a difference means"| X["stripe-mock is wrong: fix it"]
```

- **Unit tests:** domain logic, with no provider.
- **Our stripe-mock:** every failure, on demand, in every build.
- **Stripe test mode:** the judge. It proves that stripe-mock still tells the truth.

## 5. What it costs, and how we control each cost

| Cost | Size | Control |
| --- | --- | --- |
| **Build** | One slice (S3). The subset is small: 7 endpoints, 6 event types, 4 fault actions, 4 extra control endpoints. | Subset fixed in DEC-007. Nothing outside it. |
| **Drift: the main risk.** stripe-mock can come to behave in a way that Stripe does not, and our tests then pass against a false Stripe. | High if nobody checks. | (1) Contract smoke slice, the same tests against test mode (DEC-003 item 5). (2) "No invented Stripe state" rule (DEC-003 item 4): only documented or observed behaviour. (3) Every behaviour in DEC-007 is tagged by source, *seen* or *doc*. (4) The `/v1` reference is fixed: `stripe/openapi` tag `v2152`. |
| **Maintenance on upgrades** | Each `stripe-java` or API version upgrade needs a check of stripe-mock. | DEC-003: an SDK upgrade is an API upgrade and has its own change. The contract smoke slice shows what changed. |
| **Running cost** | One more process and database locally. Later, one container in tests. | Same compose PostgreSQL; no new infrastructure. |
| **False confidence** | A green fault test proves only what stripe-mock models. | The fault-testing guide (COM-101) states which column each scenario proves. The "honesty line" rule (DEC-001) applies. |

## 6. When it would NOT be worth it

Be honest about this in any conversation:

- **A normal product team** that only needs a working Stripe checkout should usually **not** build this. Stripe test mode, plus WireMock for a few timeouts and `500`s, is cheaper and good enough.
- **Hosted Checkout:** if we used Stripe Checkout Sessions, Stripe would own most of the state. A mock would give less value. This is a later study (spike README).
- **Few failure modes:** if the business accepts manual fixes for rare failures, the build cost may not pay back.

It **is** worth it here because of three facts about this project:
1. The purpose of I1 to I6 is to **prove** failure handling and compare it across iterations (DEC-001). The fault scorecard cannot run without on-demand failures.
2. The failures that matter most (lost reply, `500`, `429`, missing webhook) are exactly the ones that test mode cannot force.
3. The project is also for learning. Building the mock teaches the provider's real contract (idempotency, states, webhooks) in depth.

## 7. How to explain it

### In one sentence

"We built a small, stateful, Stripe-compatible server with a fault-control API, because the failures that our payment design exists to handle (a lost reply, a 500, a missing webhook) cannot be forced in Stripe test mode, Stripe's own mock is stateless and always returns success, and WireMock would make every test rewrite Stripe's rules by hand. We keep it honest by running the same adapter tests against real Stripe test mode."

### In one minute

1. **The goal.** "Our order service makes promises about money: never double-charge, never lose an order, detect a refund that fails later. I wanted a test for each promise."
2. **The problem.** "Each test needs Stripe to fail in a specific way, every time, in seconds, in CI. Test mode cannot give me a 500 or a 429, and a lost reply there is a timing race."
3. **The obvious tools.** "Stripe's `stripe-mock` is stateless. Its README says that it ignores POST data and returns success instead of errors, and it follows only the latest API version, while we pin one. WireMock can inject faults, but Stripe's state machine, idempotency rules and webhook signatures would be hand-written in every test."
4. **The choice.** "So I wrote Stripe's behaviour once: a small Spring Boot server that speaks Stripe's wire format. The real SDK and adapter talk to it, and a test adds one fault rule, for example 'lose the reply after the next confirm'."
5. **The safety net.** "The same adapter tests also run against Stripe test mode. A difference means that the mock is wrong, not the code."
6. **The trade-off.** "It costs one build slice and some upkeep on SDK upgrades. For a normal checkout I would not do it. Here, proving failure handling is the point."

### Likely follow-up questions

| Question | Answer |
| --- | --- |
| "Isn't this reinventing the wheel?" | "The wheel that exists, Stripe's stripe-mock, does not turn: it is stateless by design, and Stripe says that it will not add state. The other wheel, WireMock, is a toolkit. I would still build the Stripe part on top of it." |
| "How do you know that your mock is right?" | "Three checks. Every behaviour comes from our test-mode spike or from Stripe docs, and each is tagged. The `/v1` reference is a fixed Stripe OpenAPI tag. And a contract smoke suite runs the same tests against real Stripe." |
| "Why not just use test mode in CI?" | "It cannot force 500 or 429, the lost reply is a race, refund failure takes minutes, it needs the network and a key, and parallel runs share one account. Stripe's own rate-limit docs suggest a mock for load tests." |
| "Why a separate process and not a class?" | "A class skips the SDK, HTTP, retries, error mapping and signature checks. Most payment bugs are there." |
| "What does a test look like?" | "Set one rule: scenario label, operation `payment_intent.confirm`, delay after processing, once. Run checkout. Assert that the order ends paid and that the journal shows exactly one charge." |
| "What would make you stop maintaining it?" | "A move to hosted Checkout, or the end of the fault scorecard. Then test mode plus WireMock would be enough." |

## Sources

Checked on 2026-12-05.

- Stripe: [`stripe/stripe-mock` README](https://github.com/stripe/stripe-mock) (stateless, success instead of errors, latest API version only, no plans for state, "basic sanity checks")
- Stripe: [Rate limits](https://docs.stripe.com/rate-limits) (live 100 requests per second; sandbox 25 requests per second; load testing advice)
- Stripe: [Testing: refunds](https://docs.stripe.com/testing#refunds), [Stripe CLI triggers](https://docs.stripe.com/stripe-cli/triggers)
- Stripe: [`stripe/openapi` tag `v2152`](https://github.com/stripe/openapi/tree/v2152), named by `stripe-java` `31.2.0`
- WireMock: [Simulating faults](https://wiremock.org/docs/simulating-faults/), [Stateful behaviour](https://wiremock.org/docs/stateful-behaviour/), [Webhooks and callbacks](https://wiremock.org/docs/webhooks-and-callbacks/)
- Our evidence: [COM-98 spike](spikes/stripe/README.md), [observed behaviour](spikes/stripe/observed-behaviour.md), [charting record, options for the fake](discussion-records/2026-12-03-i1-charting.md)
