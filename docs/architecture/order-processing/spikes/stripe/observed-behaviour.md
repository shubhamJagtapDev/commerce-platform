# Stripe observed behaviour (COM-98)

Facts only. For choices and their reasons, see [README.md](README.md).

Tags: **seen** means observed in our test sandbox on 2026-12-04. **doc** means from Stripe documentation, not seen.

All runs used API version `2025-12-15.clover`. One trial used `2026-11-18.endive`: it rejects `payment_method_types` with a 400 (seen).

## Flow 1: create and confirm
| Case | HTTP | Result | Tag |
|---|---|---|---|
| Create, no PaymentMethod | 200 | `requires_payment_method`, `latest_charge` null | seen |
| Confirm with `pm_card_visa` | 200 | `succeeded`, `amount_received` = amount, `latest_charge` set | seen |
| Create with `confirm=true` | 200 | `succeeded` in one call | seen |
| `metadata` on create | - | Returned on confirm and retrieve | seen |
| Generic decline | 402 | `card_error` / `card_declined` / `generic_decline` | seen |
| Insufficient funds | 402 | `card_declined` / `insufficient_funds` | seen |
| Any decline: embedded `error.payment_intent` | - | `requires_payment_method`, `payment_method` null, `last_payment_error` set, `latest_charge` = failed charge | seen |
| Confirm a declined intent again | 200 | Same intent `succeeded`, new Charge | seen |
| `pm_card_authenticationRequired` | 200 | `requires_action`, `next_action.type=use_stripe_sdk` | seen |
| Same, `error_on_requires_action=true` | 402 | `authentication_required` / `authentication_not_handled`; intent `requires_payment_method`, no Charge | seen |
| Server confirm, dynamic payment methods, no `return_url` | 400 | `invalid_request_error`, no `code` field | seen |
| Header on the 402 and 400 replies checked | - | `stripe-should-retry: false` | seen |
| `capture_method` when we send none | - | `automatic_async`, not `automatic` | seen |

## Flow 2: cancel and refund
| Case | HTTP | Result | Tag |
|---|---|---|---|
| Cancel from `requires_payment_method` / `requires_action` | 200 | `canceled` | seen |
| Confirm a canceled intent | 400 | `payment_intent_unexpected_state`; error holds the intent | seen |
| Cancel a canceled or succeeded intent | 400 | `payment_intent_unexpected_state`; error holds the intent status | seen |
| Partial refund, then the rest | 200 | two Refund objects, `succeeded` | seen |
| Refund more than what is left | 400 | ~~`charge_already_refunded`~~ Replaced on 2026-12-22: that code comes only when nothing is left ([below](#added-checks-com-113-2026-12-22)) | seen |
| `pm_card_pendingRefund` | 200 | `pending`, `pending_reason=insufficient_funds` | seen |
| `pm_card_refundFail` | 200 | `succeeded`, about 2 min later `failed`, `failure_reason=expired_or_canceled_card`, `failure_balance_transaction` set | seen |
| Events for that failure | - | `refund.failed` and `charge.refund.updated`, same second | seen |
| PaymentIntent after the failed refund | - | still `succeeded` | seen |
| Refund statuses also include `requires_action`, `canceled` | - | mainly non-card methods | doc |

## Flow 2b: refund that fails (2025-12-15.clover)
| Case | HTTP | Result | Tag |
|---|---|---|---|
| `pm_card_refundFail` refund | 200 | `succeeded`, about 2 min later `failed` | seen |
| Money after failure | - | balance transaction `refund_failure`, positive amount (in the settlement currency) | seen |
| Same key after failure | 200 | `idempotent-replayed: true`, body still says `succeeded` | seen |
| New key after failure | 400 | `invalid_request_error`, no `code`: "A previous attempt to refund charge ... failed" | seen |
| List refunds by `payment_intent` | 200 | one refund, `failed`, with our refund metadata | seen |

## Flow 3: idempotency
| Case | HTTP | Result | Tag |
|---|---|---|---|
| Same key, same body | 200 | same object, `idempotent-replayed: true` | seen |
| Same key, different body | 400 | `idempotency_error` | seen |
| Replay of a decline | 402 | saved 402, replayed | seen |
| 400 `parameter_missing`, then same key with a good body | 200 | first reply was not saved | seen |
| Client timeout (0.9 s), retry same key | 200 | replayed: Stripe completed the first request | seen |
| Two concurrent calls, one key | 200 + 409 | `409` `idempotency_key_in_use` | seen |
| Replay after the intent was canceled | 200 | saved body says `requires_payment_method`; GET says `canceled` | seen |
| Search by `metadata` seconds later | 200 | found. Docs say search can lag: do not depend on it | seen |
| Saved 500 replayed; key pruned after 24 h | - | cannot be forced in test mode | doc |

## Flow 4: errors
| Case | HTTP | `type` / `code` | Tag |
|---|---|---|---|
| Bad key | 401 | `invalid_request_error`, no code | seen |
| Unknown id | 404 | `resource_missing` | seen |
| Missing parameter | 400 | `parameter_missing` | seen |
| Amount too small | 400 | `amount_too_small` (minimum is 50 US cents after conversion) | seen |
| 429, 5xx shapes | - | not forced in test mode | doc |

## Flow 5: webhooks (stripe listen)
| Case | Result | Tag |
|---|---|---|
| Event keys | `id, object, api_version, created, data.object, livemode, pending_webhooks, request, type` | seen |
| Success / decline / cancel | `payment_intent.succeeded` / `.payment_failed` / `.canceled` | seen |
| `metadata.order_id` on PaymentIntent events | present | seen |
| Resend | same event `id` delivered twice | seen |
| Resend of an older event | arrives after newer events | seen |
| Signature `t.rawBody`, HMAC-SHA256, `v1` | our check passes; the SDK accepts our own signature; one extra space fails | seen |
| Retry schedule after a non-2xx | not observed | doc |

## Flow 6: server confirmation and Checkout (API only)
| Case | HTTP | Result | Tag |
|---|---|---|---|
| Confirm with a ConfirmationToken (test helper) | 200 | `succeeded` | seen |
| Use the same token again | 400 | `payment_intent_confirmation_token_invalid` | seen |
| Token from a 3-D Secure card | 200 | `requires_action`, `use_stripe_sdk` | seen |
| Create a Checkout Session | 200 | `open`, `payment_intent` null, expires in 24 h | seen |
| Checkout `expires_at` = now + 10 min | 400 | minimum is 30 minutes | seen |
| Payment Element page (our server confirms) | - | one `succeeded` | seen |
| Hosted Checkout page (Stripe confirms) | - | `succeeded` | seen |
| 3-D Secure on the Element page | - | two tries ended `payment_intent_authentication_failure`; a 3DS success was NOT observed | seen |

## Java SDK 31.2.0
| Case | Result | Tag |
|---|---|---|
| `setApiBase` to a local stub | works | seen |
| Retries on 500, 409, read timeout | same `Idempotency-Key` each time | seen |
| `Stripe-Should-Retry: false` | no retry | seen |
| 429 without that header | no retry, `RateLimitException` | seen |
| No key given, retries on | SDK makes one key and reuses it | seen |
| Exceptions | `CardException` 402, `InvalidRequestException` 400, `ApiException` 500/409, `ApiConnectionException` timeout | seen |
| Builder defaults | connect 30 s, read 80 s, retries not set (0) | SDK source |

## Added checks
| Case | Result | Tag |
|---|---|---|
| PaymentIntent has `order_id`, refund created without metadata | `refund.*` and `charge.refund.updated` have NO `order_id`; `charge.refunded` and PaymentIntent events have it | seen (Events API; `refund.created`/`updated` also delivered to the receiver) |
| `refund.failed` delivered to our receiver | not observed; seen in the Events API only | - |
| `capture_method=automatic` | `latest_charge.balance_transaction` present in the reply | seen |
| `capture_method=automatic_async` | `succeeded`, `captured` true, `balance_transaction` null | seen |

## Expire a Checkout Session
| Case | HTTP | Result | Tag |
|---|---|---|---|
| Expire an `open` session at once | 200 | `expired` | seen |
| Expire an `expired` or `complete` session | 400 | `invalid_request_error`; only `open` can be expired | seen |

## Added checks (COM-113, 2026-12-21)
Run in the same test sandbox with the Stripe CLI, API version `2025-12-15.clover`.

| Case | HTTP | Result | Tag |
|---|---|---|---|
| Decline, then cancel: `last_payment_error` in the cancel reply and on retrieve | 200 | `null`; `status=canceled`, `latest_charge` still the failed charge, `cancellation_reason` null | seen |
| Refund `payment_intent=` an intent with no successful charge (new, declined, declined then canceled, `requires_action`) | 400 (the CLI did not show the status; `invalid_request_error` is a `400` in Stripe's error rules) | `invalid_request_error`, no `code`: "This PaymentIntent (pi_…) does not have a successful charge to refund." | seen (status: doc) |
| Every error body above | - | also holds `request_log_url` (a Dashboard link) | seen |

## Added checks (COM-113, 2026-12-22)
Run in the same test sandbox with the Stripe CLI and `--show-headers`, API version `2025-12-15.clover`. Amounts are USD cents where no currency is named.

| Case | HTTP | Result | Tag |
|---|---|---|---|
| Confirm with an unknown `pm_` value, on an open or a canceled intent | 400 | `resource_missing`, `param: payment_method`, with `error.payment_intent` | seen |
| Charge 1000, refund 600, then refund 600 | 400 | `invalid_request_error`, no `code`, `param: amount`: "Refund amount ($6.00) is greater than unrefunded amount on charge ($4.00)" | seen |
| Charge 1000, two refunds of 600 at the same moment | 200 + 400 | one `succeeded`; the other gets the same error as the row above | seen |
| Refund when nothing is left, with or without `amount` | 400 | `charge_already_refunded`: "Charge ch_… has already been refunded." | seen |
| Refund of an intent with no successful charge | 400 | no `code`: "This PaymentIntent (pi_…) does not have a successful charge to refund." | seen |
| Confirm an unknown intent | 404 | `resource_missing`, `param: intent` | seen |
| Refund create with an unknown `payment_intent` | 404 | `resource_missing`, `param: id` | seen |
| Refund list with an unknown `payment_intent` | 404 | `resource_missing`, `param: payment_intent` | seen |
| Refund 30, 49 or 50 of 1000 USD cents; 49 of 129900 INR paise | 200 | `succeeded` | seen |
| Refund 1 of 129900 INR paise | 400 | `amount_too_small`, no `param`: "Refund amount must be at least ₹0.93." | seen |
| Refund `amount=0` | 400 | `parameter_invalid_integer`, `param: amount` | seen |
| `amount` sent twice on create | 200 | the last value is used | seen |
| Unknown path, or a wrong method on a known path | 404 | no `code`: "Unrecognized request URL (DELETE: /v1/…)" | seen |
| `Idempotency-Key` of 256 characters | 400 | `idempotency_error`, no `code` | seen |

**Which errors are saved for the key.** Each call was sent twice with the same key. An error body holds the request ID in `request_log_url`. If the second body names the first request, Stripe replayed it.

| Error | Saved? | Tag |
|---|---|---|
| `402` decline (control: saved in Flow 3) | yes | seen |
| `400 parameter_missing` (control: not saved in Flow 3) | no | seen |
| Confirm on `canceled`; cancel on `succeeded` or `canceled` | yes | seen |
| Confirm on `succeeded` | no | seen |
| Confirm that needs a `return_url` | yes | seen |
| Refund more than what is left; `charge_already_refunded` | yes | seen |
| Refund with no successful charge. The same key gave `200` after the intent was paid | no | seen |
| Unknown `pm_` value; unknown intent on confirm and on refund create | no | seen |
