# ORD-I1-DEC-002 — Vocabulary and dev-only dependencies

> **Status:** Accepted by the product owner, 2026-12-03

The Ordering context uses the terms in [`GLOSSARY.md`](../../../../services/order-processing-service/GLOSSARY.md): checkout, order, order line, stock reservation, stock allocation, payment attempt, payment provider, reconciliation and compensation.

```mermaid
flowchart LR
    UI["Prototype UI<br/>(cart in localStorage)"] -->|"lines + expected total"| ORD["ordering"]
    ORD -->|"CustomerDirectory port"| DC["devcustomer<br/>(seeded table)"]
    ORD -->|"ProductPricing port"| DP["devcatalog<br/>(seeded SKUs and prices)"]
    ORD --> INV["inventory"]
    ORD --> PAY["payment"]
    ORD --> NOT["notification"]
```

## Decisions

| # | Decision |
| --- | --- |
| 1 | Use the glossary terms. Do not use "inventory check", "booking" or "hold" as synonyms for a stock reservation. |
| 2 | The pipeline words are precise: stock is **reserved** (an atomic claim), not "checked". An order is **created** at checkout and **confirmed** after payment. `OrderConfirmed` is an **event**, not an email. |
| 3 | `CustomerDirectory` is a port owned by `ordering`. `devcustomer` implements it with a small PostgreSQL table seeded by Flyway, not an in-memory map. A later identity-access adapter replaces it. |
| 4 | `ProductPricing` is a port owned by `ordering`. `devcatalog` implements it with seeded SKUs, names and unit prices. A later catalog adapter replaces it. |
| 5 | There is no cart service. The cart lives in the prototype UI. Checkout takes lines (`sku`, `quantity`) and the expected total the shopper saw. |
| 6 | Checkout re-prices every line from `ProductPricing`. A different total is rejected; the customer is never charged a price they did not see. |
| 7 | The availability shown in the UI is advisory only. It reserves nothing. Only the reservation at checkout decides. |
| 8 | The **payment module** is our code (payment attempts, reconciliation, refunds). The **payment provider** is the outside system (Stripe, or stripe-mock in local runs and tests). stripe-mock is our stateful stand-in, not Stripe's official `stripe/stripe-mock`; see [ORD-I1-DEC-007](ORD-I1-DEC-007-stripe-mock.md). |
