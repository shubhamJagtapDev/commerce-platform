# PROTOTYPE: order flow click-through (COM-100)

Throwaway. This branch is never merged.

Run: `open services/order-processing-service/prototype-ui/click-through.html`

## Question

How does the shopper and developer flow feel? Which reads and fields does it need?

## Answer

- Two switchable views: shopper (from layout A) and developer (from layout C).
- The shopper sees order and refund status only. Developer data uses `/dev/...` endpoints.
- New values: `PAYMENT_NOT_COMPLETED`, `NOT_CHARGED`, `STOCK_UNAVAILABLE`.
- A per-order expiry button replaces the short TTL. At 0:00, **Pay** is disabled.

All scenarios, worked examples, field lists and open points:
`docs/architecture/order-processing/discussion-records/2026-12-07-com-100-ui-prototype.md`
(a copy is on this branch).

## Files

| File | What it is |
| --- | --- |
| `click-through.html` | The accepted two-view prototype |
| `before-design.html` | Two views, before the `frontend-design` trial and the 2026-12-07 decisions |
| `three-layouts.html` | The three layouts that were compared |
