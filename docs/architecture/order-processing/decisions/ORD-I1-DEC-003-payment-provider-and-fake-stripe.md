# ORD-I1-DEC-003 — Payment provider, fake-stripe and the provider port

> **Status:** Accepted by the product owner, 2026-12-03

```mermaid
flowchart TD
    O["ordering"] --> P["payment module"]
    P --> G["PaymentGateway<br/>(our port, provider-neutral)"]
    G --> S["StripeAdapter<br/>(real code, Stripe wire format)"]
    S -->|"base URL"| F["fake-stripe<br/>(separate process, I1)"]
    S -->|"base URL + keys"| R["Stripe test mode<br/>(contract smoke)"]
    G -.-> RZ["RazorpayAdapter<br/>(later map)"]
```

## Decisions

| # | Decision |
| --- | --- |
| 1 | `PaymentGateway` is shaped by our domain, not by Stripe. It is an anti-corruption layer, so a later Razorpay adapter needs no domain change. |
| 2 | `StripeAdapter` is production code. Moving from fake-stripe to Stripe test mode changes only the base URL and keys. |
| 3 | **fake-stripe** is a small separate process. It implements a subset of the PaymentIntents API: create (with `Idempotency-Key`), confirm, retrieve, cancel, refund, and signed webhooks. The exact subset is decided after the Stripe spike. |
| 4 | Fakes inject only **transport faults** and **documented Stripe behaviour**: timeouts, 5xx, 429, a lost reply after the charge, duplicate, late, missing and out-of-order webhooks, and idempotency key expiry. Never an invented Stripe state. |
| 5 | A **contract smoke slice** runs the same adapter tests against fake-stripe and against Stripe test mode. A difference means the fake is wrong. |
| 6 | A **Stripe spike** comes before the fake. The product owner already has a Stripe test account. The spike studies the PaymentIntent lifecycle, the statuses that allow a cancel, idempotent replay of a lost create, whether create and confirm are one call (`confirm=true`), webhooks through `stripe listen`, and Payment Element compared with hosted Checkout. |
| 7 | One-step charge (`capture_method=automatic`) in I1. |
| 8 | Our payment page is modelled on Payment Element: the card is tokenized in the browser and our server receives a PaymentMethod ID. With fake-stripe the page offers test PaymentMethod IDs such as `pm_card_visa` and `pm_card_chargeDeclined`. There is no redirect in the I1 core. |
| 9 | OTP / 3-D Secure is extension E2. A `return_url` redirect is never treated as proof of payment. |
| 10 | Money is a `Money` value (`long` minor units and `Currency`). The database stores `amount_minor bigint` and `currency char(3)`. I1 uses INR only, with no tax, discounts or shipping fees. |
