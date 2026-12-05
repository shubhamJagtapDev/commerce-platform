# fake-stripe: proposed API subset (input for COM-99)

This is a proposal. COM-99 decides it. Decided on 2026-12-05: see [ORD-I1-DEC-007](../../decisions/ORD-I1-DEC-007-stripe-mock.md).

Version `2025-12-15.clover`. Requests are form-encoded, replies are JSON. Behaviour: see [observed-behaviour.md](observed-behaviour.md).

## Endpoints
| Endpoint | Used by |
|---|---|
| `POST /v1/payment_intents` (without confirm) | payment attempt |
| `POST /v1/payment_intents/{id}/confirm` | payment attempt, E1 |
| `GET /v1/payment_intents/{id}` | recover |
| `POST /v1/payment_intents/{id}/cancel` | expiry, decline cleanup, customer cancel |
| `POST /v1/refunds` | refunds |
| `GET /v1/refunds/{id}` and `GET /v1/refunds?payment_intent=` | recover |

Not needed: search, Checkout Sessions, capture.

## Fields
- PaymentIntent: `id, object, amount, amount_received, currency, status, metadata, latest_charge, last_payment_error, next_action, canceled_at, cancellation_reason`.
- Refund: `id, object, amount, currency, status, payment_intent, charge, metadata, failure_reason, failure_balance_transaction`.
- Error: `error.{type, code?, decline_code?, message, payment_intent?}`.
- Headers: read `Idempotency-Key`; send `Idempotent-Replayed`, `Stripe-Should-Retry`.

## States
`requires_payment_method` -> `succeeded` | `canceled`; decline returns to `requires_payment_method`.
`requires_action` only for E2. Refund: `pending` | `succeeded` -> `failed`; `succeeded` -> `failed` is allowed.

## Test inputs
Confirm takes `payment_method=pm_*`. `confirmation_token=ctoken_*` is for real Stripe.

`pm_card_visa`, `pm_card_visa_chargeDeclined`, `pm_card_visa_chargeDeclinedInsufficientFunds`, `pm_card_authenticationRequired`, `pm_card_pendingRefund`, `pm_card_refundFail`.

## Errors to copy
402 `card_declined`; 400 `payment_intent_unexpected_state` (with the intent), `charge_already_refunded`, `parameter_missing`, `idempotency_error`, refund-after-failed-refund; 404 `resource_missing`; 409 `idempotency_key_in_use`.

## Idempotency rules
Save status and body after execution starts (also 402 and 500). Do not save validation errors or 429. Replay the saved bytes. 409 while the first call runs. Keys can be removed after 24 h.

## Webhooks
`payment_intent.succeeded|payment_failed|canceled`, `refund.created|updated|failed`.
Header `Stripe-Signature: t=..,v1=HMAC_SHA256(secret, t + "." + rawBody)`. Send the pinned `api_version` in each event. A different version can stop the SDK from giving a typed object (not tested).

## Faults (documented behaviour only)
timeout, lost reply after the charge, 500, 429, 409, duplicate, late, missing and out-of-order webhooks, key expiry.
429 and 5xx bodies come from documentation, not from observation.
