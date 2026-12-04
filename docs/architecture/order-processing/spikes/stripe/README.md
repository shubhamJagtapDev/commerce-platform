# Stripe PaymentIntents spike (COM-98)

Run on 2026-12-04 against a Stripe test sandbox, API `2025-12-15.clover`.

| File | Content |
| --- | --- |
| [observed-behaviour.md](observed-behaviour.md) | Facts, each marked seen or doc |
| [fake-stripe-subset.md](fake-stripe-subset.md) | Proposed input for COM-99 |
| [proposed-amendments.md](proposed-amendments.md) | Changes for the decision records |

The spike code is throwaway and is not part of this folder.

## Target payment flow

```mermaid
sequenceDiagram
    participant B as Browser
    participant O as Order service
    participant S as Stripe
    B->>S: card details
    S-->>B: payment token (ctoken_ or pm_)
    B->>O: pay order with token
    O->>S: create PaymentIntent (key, order_id)
    S-->>O: pi_ id, requires_payment_method
    O->>O: save pi_ id
    O->>S: confirm pi_ with token
    S-->>O: succeeded, or 402 decline
    opt decline
        O->>S: cancel pi_
    end
    S-)O: webhook (doorbell)
```

## Choices, reasons and alternatives

| Choice | Reason | Alternatives | Cost |
| --- | --- | --- | --- |
| PaymentIntents API in I1; study Checkout Sessions in a later iteration | We see each step and control it. The product owner wants to learn the mechanics before the abstraction | Checkout Sessions now (Stripe recommends it for most integrations) | More code; we own state handling and 3-D Secure |
| Server-side confirmation | Our server starts the charge after its own checks (order lock, expiry) | Confirm in the browser; hosted Checkout | We handle `requires_action` |
| Create, save the ID, then confirm | A replayed create moves no money. A lost confirm is resolved by retrieve | One call with `confirm=true` (works, seen) | One more provider call |
| Cancel after a decline (I1) | A declined intent can still succeed later (seen) | Leave it open; needed again for E1 retry | One more call |
| Refund `SUCCEEDED` -> `FAILED` allowed | Stripe did exactly this about 2 minutes later (seen) | Treat `succeeded` as final | One more transition to test |
| Find refund orders by saved PaymentIntent ID | Refund events carry no `order_id` (seen). Also covers Dashboard refunds | `order_id` in refund metadata | Needs a unique index |
| `automatic_async` capture | Stripe default. I1 does not read fees | `automatic`: fee data in the reply (seen) | `balance_transaction` is empty at first |
| Accept `ctoken_` and `pm_` tokens | Real pages use ConfirmationToken; fault tests use `pm_card_*` | PaymentMethod only (guide calls it legacy); ConfirmationToken only | Adapter picks the parameter |
| `stripe-java` `31.2.0` | Types, errors, retries, signature check. It accepts our base URL (seen) | Plain HTTP | SDK upgrade is an API upgrade |
| API `2025-12-15.clover` | The account version; all flows ran on it | `2026-11-18.endive`: breaking change for `payment_method_types` | A later upgrade is needed |

## Spec compared with observation

| Spec said | Observed | Result |
| --- | --- | --- |
| DEC-004 rule 5: a decline cancels the order | The PaymentIntent stays usable | Gap: cancel it |
| DEC-004 rule 6: `PENDING` -> `SUCCEEDED` or `FAILED` | `succeeded` -> `failed` | Wrong: add the transition |
| DEC-004 rule 6: same key returns the failed refund | Replay returns the saved `succeeded` body | Wrong reason; no-retry still holds |
| DEC-004 rule 6: a new key fails too | 400 "A previous attempt to refund charge ... failed" | Confirmed |
| DEC-005 rule 4: find the order by PaymentIntent metadata | Refund events have none | Gap for refunds |
| DEC-005 rule 9: replay a lost create | Works. With `confirm=true`, a late first execution would charge then | Changed to two calls |
| DEC-005 rule 10: timeout, `5xx`, `429` keep `PENDING`, same key | A saved `500` is replayed (doc) | Open point |
| DEC-003 item 7: `capture_method=automatic` | Default is `automatic_async` | Changed |
| DEC-003 item 8: server receives a PaymentMethod ID | Works; ConfirmationToken also works, once | Extended |
| Cancel before success; canceled never succeeds | Both seen | Confirmed |
| Replay of a create gives the same PaymentIntent | Seen; concurrent use gives 409 | Confirmed |
| Webhooks can repeat and arrive out of order | Seen by resend | Confirmed |

## PaymentIntents compared with Checkout Sessions

| Point | PaymentIntents | Hosted Checkout Session |
| --- | --- | --- |
| Who confirms | Our server | Stripe's page (seen) |
| ID at the start | `pi_` at create | `payment_intent` is null until the customer pays (seen) |
| 10-minute hold | We cancel the intent | `expires_at` minimum is 30 minutes (seen), but we can call `expire` at any time while `open` (seen) |
| Code and control | More of both | Less of both |

A Checkout Session can therefore meet the 10-minute hold: our job expires it. If the expire call fails because the session is `complete`, the customer paid. A later study must cover this race, the webhook events and the Elements variant of Checkout Sessions.

## Limitations of what we found

| Not observed | Why | Effect |
| --- | --- | --- |
| `429` and `5xx` reply shapes | `429` needs a flood; `5xx` cannot be forced | `fake-stripe` copies the documentation |
| Replayed `500` | Cannot be forced | Documentation only |
| Idempotency key removal | Needs more than 24 hours | Documentation only |
| Stripe's webhook redelivery timing | Needs a failing endpoint and hours | Documentation: live up to 3 days; sandbox 3 tries in some hours |
| `refund.failed` delivered to our receiver | Seen only in the Events API; redelivery attempt failed | Check in the contract smoke slice |
| A successful 3-D Secure | Both tries ended in authentication failure | Study in E2 |
| Real latency, load and live mode | Test mode only | No conclusion for I5 |
| Refund `requires_action`, `canceled`; `processing` | Mostly non-card methods | Outside I1 cards |

## Open points

1. A lost `refund.failed` webhook after `SUCCEEDED` is never noticed: the order is no longer due. Suggestion: record as a known I1 risk.
2. A saved `500` on create: an unconfirmed intent moves no money, so a new key may be safe. Not tested; Stripe advises to reconcile first.
3. A saved `500` on refund: list refunds by `payment_intent` before another create. Not accepted yet.
4. SDK retries multiply call time. The grace period (DEC-004 rule 15) must cover all tries. Set values in the low-level design.
5. The webhook must answer 2xx only after its commit, so that Stripe redelivers on our failure.

## Sources

- [PaymentIntent lifecycle](https://docs.stripe.com/payments/paymentintents/lifecycle)
- [Error handling](https://docs.stripe.com/error-low-level) and [idempotent requests](https://docs.stripe.com/api/idempotent_requests)
- [Webhooks](https://docs.stripe.com/webhooks), [refunds](https://docs.stripe.com/refunds), [refund test cards](https://docs.stripe.com/testing#refunds)
- [Server-side confirmation](https://docs.stripe.com/payments/finalize-payments-on-the-server)
- [Asynchronous capture](https://docs.stripe.com/payments/payment-intents/asynchronous-capture)
- [Expire a Checkout Session](https://docs.stripe.com/api/checkout/sessions/expire)
