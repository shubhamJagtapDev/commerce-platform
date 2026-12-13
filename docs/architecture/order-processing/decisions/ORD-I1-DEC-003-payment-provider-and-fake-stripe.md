# ORD-I1-DEC-003 — Payment provider, stripe-mock and the provider port

> **Status:** Accepted by the product owner, 2026-12-03
> **Amended:** 2026-12-04, items 2, 3, 6, 7 and 8, after the COM-98 Stripe spike. The product owner accepted the changes on 2026-12-04.
> **Amended:** 2026-12-05, items 2, 3, 5 and 8, after COM-99: "fake-stripe" is renamed **stripe-mock**; the subset and fault rules are in [ORD-I1-DEC-007](ORD-I1-DEC-007-stripe-mock.md). The file name keeps the old term so that existing links work.
> **Amended:** 2026-12-13, item 2, after the PR #22 review (RV8 in [`lld.md`, section 17](../lld.md#corrected-after-the-review-of-pr-22)): SDK retries are off, and `StripeAdapter` owns the tries. The product owner accepted the change on 2026-12-13.

```mermaid
flowchart TD
    O["ordering"] --> P["payment module"]
    P --> G["PaymentGateway<br/>(our port, provider-neutral)"]
    G --> S["StripeAdapter<br/>(real code, Stripe wire format)"]
    S -->|"base URL"| F["stripe-mock<br/>(separate process, I1)"]
    S -->|"base URL + keys"| R["Stripe test mode<br/>(contract smoke)"]
    G -.-> RZ["RazorpayAdapter<br/>(later map)"]
```

## Decisions

| # | Decision |
| --- | --- |
| 1 | `PaymentGateway` is shaped by our domain, not by Stripe. It is an anti-corruption layer, so a later Razorpay adapter needs no domain change. |
| 2 | `StripeAdapter` is production code. Moving from stripe-mock to Stripe test mode changes only the base URL and keys. It uses the `stripe-java` SDK `31.2.0` (the spike saw it accept our base URL) and pins API version `2025-12-15.clover`, the account version on which all spike flows ran. Timeouts are set explicitly. SDK retries are off, and `StripeAdapter` counts its own tries ([`lld.md`, 8.1](../lld.md#who-repeats-a-call-and-why-also-after-a-429)). An SDK upgrade is an API upgrade and needs its own change. |
| 3 | **stripe-mock** is a small separate Spring Boot application in `tools/stripe-mock`. It implements a subset of the PaymentIntents API: create (with `Idempotency-Key`), confirm, retrieve, cancel, refund, and signed webhooks. [ORD-I1-DEC-007](ORD-I1-DEC-007-stripe-mock.md) fixes the subset, the fault rules and the scenario labels. It is not Stripe's official `stripe/stripe-mock`, which is stateless and was rejected. Its `/v1` endpoints copy Stripe's wire format exactly; this is a recorded exception to the coding standard (DEC-007 decision 6). |
| 4 | Fakes inject only **transport faults** and **documented Stripe behaviour**: timeouts, 5xx, 429, a lost reply after the charge, duplicate, late, missing and out-of-order webhooks, and idempotency key expiry. Never an invented Stripe state. |
| 5 | A **contract smoke slice** runs the same adapter tests against stripe-mock and against Stripe test mode. A difference means the fake is wrong. |
| 6 | A **Stripe spike** comes before the fake. The product owner already has a Stripe test account. The spike studies the PaymentIntent lifecycle, the statuses that allow a cancel, idempotent replay of a lost create, whether create and confirm are one call (`confirm=true`), webhooks through `stripe listen`, and Payment Element compared with hosted Checkout. Done on 2026-12-04 (COM-98). |
| 7 | One-step charge in I1 with `capture_method=automatic_async`, the Stripe default. It is still one step: there is no separate capture call. `balance_transaction` is empty at first; I1 does not read fees. |
| 8 | Our payment page is modelled on Payment Element: the card is tokenized in the browser and our server receives one **payment token**. The adapter sends a `ctoken_*` ConfirmationToken as `confirmation_token` and a `pm_*` PaymentMethod ID as `payment_method`. Real pages use ConfirmationToken; fault tests use `pm_card_*`. With stripe-mock the page offers test PaymentMethod IDs such as `pm_card_visa` and `pm_card_chargeDeclined`. There is no redirect in the I1 core. |
| 9 | OTP / 3-D Secure is extension E2. A `return_url` redirect is never treated as proof of payment. |
| 10 | Money is a `Money` value (`long` minor units and `Currency`). The database stores `amount_minor bigint` and `currency char(3)`. I1 uses INR only, with no tax, discounts or shipping fees. |
