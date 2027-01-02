# stripe-mock — API design

> **Status:** Proposed, 2026-12-21 ([COM-113](https://shubhamjagtap.atlassian.net/browse/COM-113))
> **Builds on:** [ORD-I1-DEC-007](../decisions/ORD-I1-DEC-007-stripe-mock.md) (endpoints, fields, states, test inputs, errors, rules), [`schema.md`](schema.md) (what each call reads and writes), [`observed-behaviour.md`](../spikes/stripe/observed-behaviour.md) (what real Stripe did)
> **Reference for `/v1`:** Stripe's OpenAPI description, tag [`v2152`](https://github.com/stripe/openapi/tree/v2152), API version `2025-12-15.clover`. stripe-mock has no YAML of its own for `/v1` (DEC-007 decision 7).
> **Contract for `/_control`:** [`stripe-mock-control-v1.yaml`](../../../../contracts/openapi/stripe-mock-control-v1.yaml) (written later in the COM-113 PR)
> **Companions:** [`flows.md`](flows.md), [`lld.md`](lld.md) and [`spec.md`](spec.md) follow this document.

This document fixes the wire behaviour of stripe-mock: paths, parameters, replies, headers, errors and webhook events. It does not reopen DEC-007. The choices made in the COM-113 API session on 2026-12-21 are in [section 7](#7-choices-made-in-com-113).

How the code does it (form binding, classes, error mapping in Java) is in [`lld.md`](lld.md).

## Contents

0. [How to read this document](#0-how-to-read-this-document)
1. [Overview](#1-overview)
2. [Rules for every `/v1` call](#2-rules-for-every-v1-call)
3. [`/v1` endpoints](#3-v1-endpoints)
4. [Test payment methods](#4-test-payment-methods)
5. [Webhook events](#5-webhook-events)
6. [Control API](#6-control-api)
7. [Choices made in COM-113](#7-choices-made-in-com-113)
8. [Open points](#8-open-points)

## 0. How to read this document

- **"seen"** means that real Stripe gave this reply in our test sandbox ([`observed-behaviour.md`](../spikes/stripe/observed-behaviour.md)). **"doc"** means it comes from Stripe's documentation. **"mock"** means stripe-mock's own choice where Stripe was not observed. A test may depend on a "seen" reply word for word. For a "mock" reply, a test depends only on the status, `type` and `code`. "seen (code)" means that Stripe's status, `type` and `code` were seen, but the message text is mock.
- `A` numbers are the choices of this document (section 7). `C` numbers are the choices of [`schema.md`](schema.md#9-choices-made-in-com-113).
- `{id}` in a path is a path parameter. Phase 2 (COM-119) items are marked **phase 2**.

## 1. Overview

stripe-mock has two APIs on one port, `8084` (COM-136).

| API | Paths | Style | Callers |
|---|---|---|---|
| `/v1` | `/v1/payment_intents…`, `/v1/refunds…` | A copy of Stripe: form requests, snake_case JSON replies, the Stripe error body (DEC-007 decision 6) | The order service through `stripe-java` 31.2.0; stripe-mock's own tests |
| Control | `/_control/**` | Our repository standard: JSON, camelCase, RFC 9457 problems (DEC-007 decision 18) | Order-service tests, Postman fault flows, the UI fault panel (**phase 2**) |

stripe-mock also **sends** webhooks to the order service: `POST /webhooks/stripe` (section 5).

| `/v1` endpoint | Operation name (fault rules, journal) | Writes an event |
|---|---|---|
| `POST /v1/payment_intents` | `payment_intent.create` | — |
| `POST /v1/payment_intents/{id}/confirm` | `payment_intent.confirm` | `payment_intent.succeeded` or `payment_intent.payment_failed` |
| `GET /v1/payment_intents/{id}` | `payment_intent.retrieve` | — |
| `POST /v1/payment_intents/{id}/cancel` | `payment_intent.cancel` | `payment_intent.canceled` |
| `POST /v1/refunds` | `refund.create` | `refund.created` |
| `GET /v1/refunds/{id}` | `refund.retrieve` | — |
| `GET /v1/refunds?payment_intent=` | `refund.list` | — |
| (refund timer, no call) | — | `refund.updated`, and `refund.failed` for a refund that fails |

## 2. Rules for every `/v1` call

### 2.1 Authentication

Every `/v1` call needs `Authorization: Bearer <key>`. stripe-java sends exactly this. The one valid key is `stripe-mock.api-key` (default `sk_test_stripe_mock`, DEC-007 decision 8).

| Request | Reply |
|---|---|
| No `Authorization` header | `401 invalid_request_error`, no `code`: "You did not provide an API key." (mock) |
| Another key, or another scheme (for example `Basic`) | `401 invalid_request_error`, no `code`: "Invalid API Key provided: sk_test_****…" with the last 4 characters (mock; the status, type and missing code are seen) |

### 2.2 Request format

Requests are `application/x-www-form-urlencoded`, as stripe-java sends them. Nested values use bracket keys:

```
POST /v1/payment_intents
amount=129900&currency=inr&automatic_payment_methods[enabled]=true
&automatic_payment_methods[allow_redirects]=never&metadata[order_id]=O-42
```

| Value | Rule | Bad value |
|---|---|---|
| Integer (`amount`, `limit`) | `^[0-9]+$` | `400 invalid_request_error`, `code: parameter_invalid_integer`, `param` (mock) |
| Boolean | `true` or `false` | `400 invalid_request_error`, no `code`, `param`: "Invalid boolean: …" (mock) |
| Choice (`allow_redirects`, `cancellation_reason`, …) | One of the listed values | `400 invalid_request_error`, no `code`, `param`: "Invalid <param>: must be one of …" (mock) |
| `metadata[<key>]` | Up to 50 keys; key up to 40 characters; value up to 500 characters. An empty value is left out | `400 invalid_request_error`, no `code`, `param: metadata` (mock; the limits are doc) |

**Unknown parameters (A1).** Each endpoint in section 3 lists the parameters it accepts. Any other parameter gets `400 invalid_request_error`, `code: parameter_unknown`, `param: <name>`, "Received unknown parameter: <name>" (doc). Example: `metadata_order=O-42` (a typo for `metadata[order_id]`) is refused, as Stripe would refuse it.

**Stripe features that stripe-mock does not have (A2).** These parameters are valid on Stripe, but stripe-mock refuses them with `400 invalid_request_error`, no `code`, `param: <name>`, "stripe-mock does not support <param>=<value>. See docs/architecture/order-processing/stripe-mock/api.md." (mock):

| Parameter | Endpoint | What it does on Stripe | Why stripe-mock does not need it |
|---|---|---|---|
| `confirm=true` | create | Create and confirm in one call | The order service creates, saves the ID, then confirms (spike README) |
| `payment_method` | create | Attach a card at create | The order service sends the card at confirm |
| `capture_method=manual` | create | Authorize now, capture later with `/capture` | The order service captures at once (`automatic_async`) |
| `automatic_payment_methods[enabled]=false`, `payment_method_types` | create | Choose payment methods by hand | The order service sends `enabled=true` (its LLD 4.2) |
| `confirmation_token` | confirm | Confirm with a token from Stripe.js in a browser (`ctoken_…`) | Tests use the test payment methods of section 4. A `ctoken_` exists only at real Stripe (DEC-007) |
| `error_on_requires_action` | confirm | Fail instead of `requires_action` | Not used |
| `charge`, `reason` | refund create | Refund by charge ID; give a reason | The order service sends `payment_intent` and `amount` (its LLD 4.2) |
| `starting_after`, `ending_before` | refund list | Cursor paging | A test never has more than `limit` refunds (A7) |

**Other headers.** `Stripe-Version` is read and ignored; replies always use `2025-12-15.clover`. `Idempotency-Key` on a `GET` is ignored, as on Stripe.

**Unknown path.** `404 invalid_request_error`, no `code`: "Unrecognized request URL (POST: /v1/…)." (mock; the form is doc).

### 2.3 Order of checks, and which replies are saved for the key

```mermaid
flowchart TD
    A["1. API key"] -->|bad| R401["401"]
    A --> B["2. Path"] -->|unknown| R404u["404 Unrecognized request URL"]
    B --> C["3. Parameters: unknown, not supported,<br/>missing, bad value, amount minimum,<br/>Idempotency-Key length"] -->|bad| R400v["400, not saved"]
    C --> L["Read the label with no lock<br/>(unknown ID: no label)"] --> D{"POST with<br/>Idempotency-Key?"}
    D -->|yes| E["4. Claim the key (schema 6.1)"]
    E -->|other body| R400i["400 idempotency_error"]
    E -->|claim exists| R409["409 idempotency_key_in_use"]
    E -->|reply saved| RR["replay the saved reply"]
    E -->|claimed| H
    D -->|no| H["5. The /v1 hook, before processing (phase 2)"]
    H --> F["6. Load the objects"] -->|"not found"| R404["404 resource_missing (unknown card: 400),<br/>claim deleted"]
    F --> G["7. State checks + processing,<br/>one transaction (schema 6.2)"]
    G --> S["200, 402 or a state 400:<br/>saved with the change"]
    G -->|"refund, no successful charge"| R400n["400, claim deleted"]
```

The rule follows Stripe's documentation: a reply is saved for the key only if the endpoint started to run. Validation failures, and conflicts with a call that is still running, are not saved (doc). The order-service tests depend on two "seen" cases: a `402` is replayed, and a `400 parameter_missing` is not saved.

| Reply | Saved for the key? |
|---|---|
| `401`, unknown path, every parameter `400` (step 3) | No. No claim is taken. |
| `400 idempotency_error`, `409 idempotency_key_in_use` | No. The existing row is not changed. |
| `resource_missing`: `404`, or `400` for an unknown card (step 6) | No. The claim is deleted (seen 2026-12-22). |
| `400` refund of an intent with no successful charge (3.5, check 4) | No. The claim is deleted. The same key works after the intent is paid (seen 2026-12-22). |
| `200`; `402`; the other state `400`s of section 3 | Yes, in the processing transaction |
| Fault `error 500` (**phase 2**) | Yes, with no state change |
| Fault `error 429`, `400`, `403` (**phase 2**) | No. The claim is deleted (DEC-007 fault actions). |

A `POST` with no `Idempotency-Key` runs steps 5 to 7 with no claim. stripe-java 31.2.0 adds a random key to every `POST` that has none (SDK source), so only a manual call has no key.

### 2.4 Reply headers

| Header | When | Value |
|---|---|---|
| `Content-Type` | always | `application/json` |
| `Request-Id` | always | `req_` + 14 base62 characters, new for every reply (A4) |
| `Original-Request` | only on a replay | the saved `Request-Id` of the first call (A4; seen in Stripe's recorded traffic, not in our sandbox) |
| `Stripe-Version` | always | `2025-12-15.clover` |
| `Idempotent-Replayed` | only on a replay | `true` (seen) |
| `Stripe-Should-Retry` | by status, below | — |

| Status | `Stripe-Should-Retry` | stripe-java with retries on |
|---|---|---|
| `400`, `401`, `402`, `403`, `404` | `false` (seen on `400` and `402`) | No retry (seen) |
| `409 idempotency_key_in_use` | `true` (mock) | Retries with the same key (seen for `409`) |
| `429`, `500` (**phase 2** faults) | not sent | `429`: no retry (seen). `500`: retries (seen) |

A replay sends the header for its saved status.

### 2.5 Idempotency

The rules are DEC-007 decisions 10 to 13. The table and its statements are in [`schema.md`, 6.1](schema.md#61-claim-an-idempotency-key-c5).

- **Scope:** the key is scoped by API key (`api_key_hash`).
- **Same body?** `request_hash` is the SHA-256 of this text, in UTF-8:

  ```
  POST\n
  /v1/payment_intents/pi_A/confirm\n
  payment_method=pm_card_visa\n
  ```

  The first line is the method, and the second is the path. Then comes one line for each form parameter, `name=value`, decoded from the URL encoding and sorted by name in byte order. Bracket names stay as they are (`metadata[order_id]=O-42`). Parameter order on the wire does not change the hash. A name that is sent twice gives one line, with its last value.
- **Replay:** the saved status, the exact saved body, a new `Request-Id`, `Original-Request` with the first call's ID, and `Idempotent-Replayed: true`. A replay after a state change returns the old body (seen).
- **Retention:** 24 h by default (`stripe-mock.idempotency.retention`). After that, the key is new again. `DELETE /_control/idempotency-keys/{key}` deletes it at once (**phase 2**).

### 2.6 Error body

```json
{
  "error": {
    "type": "invalid_request_error",
    "code": "parameter_missing",
    "param": "amount",
    "message": "Missing required param: amount."
  }
}
```

| Member | When |
|---|---|
| `type` | always: `invalid_request_error`, `card_error`, `idempotency_error`, `api_error` or `rate_limit_error` |
| `code` | when the catalogue below names one; left out otherwise (seen: several Stripe errors have no `code`) |
| `decline_code` | `card_error` only |
| `param` | when one parameter caused the error |
| `message` | always |
| `payment_intent` | `402` declines and `payment_intent_unexpected_state`: the full PaymentIntent object (section 2.7), as on Stripe (seen) |

Stripe also sends `doc_url` and `request_log_url` (seen). stripe-mock leaves them out, because they link to Stripe's Dashboard and documentation. The order service reads neither.

**Error catalogue.**

| Status | `type` | `code` / `decline_code` | Endpoint | Message | Tag |
|---|---|---|---|---|---|
| 400 | `invalid_request_error` | `parameter_missing` | any | "Missing required param: <param>." | seen (code) |
| 400 | `invalid_request_error` | `parameter_unknown` | any | "Received unknown parameter: <param>" | doc |
| 400 | `invalid_request_error` | `parameter_invalid_integer` | any | "Invalid integer: <value>" | mock |
| 400 | `invalid_request_error` | — | any | bad boolean, bad choice, metadata limits, not supported (2.2) | mock |
| 400 | `invalid_request_error` | `amount_too_small` | create | "Amount must be at least 50 minor units." | seen (code) |
| 400 | `invalid_request_error` | `parameter_invalid_integer` | refund create | "This value must be greater than or equal to 1." (`param: amount`; `amount=0`) | seen (2026-12-22) |
| 400 | `invalid_request_error` | `parameter_invalid_integer` | refund list | "This value must be greater than or equal to 1." (`param: limit`; `limit=0`), "This value must be less than or equal to 100." (`param: limit`; `limit=101`) | mock |
| 400 | `idempotency_error` | — | any `POST` | "Idempotent key length is <n> characters long, which is outside accepted lengths. Idempotent Keys must be 1-255 characters long." (`param` left out) | seen (2026-12-22) |
| 400 | `invalid_request_error` | — | any | "Invalid request body." (a broken `%` code, more than 1000 parameters, or a form over 2 MB; `param` left out) | mock |
| 400 | `invalid_request_error` | — | create | "Invalid currency: <value>." (not 3 lower-case letters) | mock |
| 400 | `invalid_request_error` | — | confirm | "This PaymentIntent requires a return_url because it allows redirect-based payment methods. Pass return_url, or create the PaymentIntent with automatic_payment_methods[allow_redirects]=never." | seen (status, type, no code); message mock |
| 400 | `invalid_request_error` | `payment_intent_unexpected_state` | confirm, cancel | section 3 | seen (code) |
| 400 | `invalid_request_error` | — | refund create | "This PaymentIntent (<pi>) does not have a successful charge to refund." | seen |
| 400 | `invalid_request_error` | `charge_already_refunded` | refund create | "Charge <ch> has already been refunded." (nothing is left) | seen (2026-12-22) |
| 400 | `invalid_request_error` | — | refund create | "Refund amount (<amount> <currency>) is greater than unrefunded amount on charge (<left> <currency>)", `param: amount` | seen (no code, `param`, 2026-12-22); amount format mock |
| 400 | `invalid_request_error` | `resource_missing` | confirm | "No such PaymentMethod: '<pm>'" (`param: payment_method`, with `error.payment_intent`) | seen (2026-12-22) |
| 400 | `invalid_request_error` | — | refund create | "A previous attempt to refund charge <ch> failed." | seen |
| 400 | `idempotency_error` | — | any `POST` | "Keys for idempotent requests can only be used with the same parameters they were first used with." | seen (type) |
| 401 | `invalid_request_error` | — | any | section 2.1 | seen (no code) |
| 402 | `card_error` | `card_declined` / `generic_decline` | confirm | "Your card was declined." | seen (codes) |
| 402 | `card_error` | `card_declined` / `insufficient_funds` | confirm | "Your card has insufficient funds." | seen (codes) |
| 404 | `invalid_request_error` | `resource_missing` | any | "No such payment_intent: '<id>'" (`param: intent` in the path, `param: id` on refund create, `param: payment_intent` on the refund list), "No such refund: '<id>'" (`param: id`) | seen (2026-12-22 for the parameter forms) |
| 404 | `invalid_request_error` | — | unknown path | section 2.2 | mock |
| 409 | `idempotency_error` | `idempotency_key_in_use` | any `POST` | "There is currently another in-progress request using this Idempotent Key …" | seen (status, code); type mock |
| 400 | `invalid_request_error` | from the rule, if any | **phase 2** fault | "Fault injected by stripe-mock." | mock |
| 403 | `invalid_request_error` | from the rule, if any | **phase 2** fault | "Fault injected by stripe-mock." | mock |
| 429 | `rate_limit_error` | — | **phase 2** fault | "Too many requests (fault injected by stripe-mock)." | doc (shape) |
| 500 | `api_error` | — | **phase 2** fault | "An unknown error occurred (fault injected by stripe-mock)." | doc (shape) |

### 2.7 Objects

**PaymentIntent.** These are the DEC-007 fields, plus `created` and `livemode`, which every Stripe object has. Fields with no column are built as in [`schema.md`, section 3](schema.md#3-reply-fields-with-no-column).

```json
{
  "id": "pi_3Up5ylE6KOxF1i3d0LZjE2J2",
  "object": "payment_intent",
  "amount": 129900,
  "amount_received": 0,
  "currency": "inr",
  "status": "requires_payment_method",
  "capture_method": "automatic_async",
  "created": 1766300000,
  "livemode": false,
  "metadata": { "order_id": "O-42" },
  "latest_charge": "ch_3Up5ylE6KOxF1i3d0kePeSuD",
  "last_payment_error": {
    "type": "card_error",
    "code": "card_declined",
    "decline_code": "generic_decline",
    "charge": "ch_3Up5ylE6KOxF1i3d0kePeSuD",
    "message": "Your card was declined."
  },
  "next_action": null,
  "canceled_at": null,
  "cancellation_reason": null
}
```

| Field | Value |
|---|---|
| `amount_received` | `amount` when `succeeded`, else `0` |
| `last_payment_error` | from the latest charge when `requires_payment_method` and that charge `failed`; else `null`. A cancel clears it (seen, 2026-12-21) |
| `next_action` | when `requires_action`: `{"type": "use_stripe_sdk", "use_stripe_sdk": {"type": "three_d_secure_redirect"}}`; else `null` (the `type` is seen; the inner object is mock) |
| `canceled_at` | Unix seconds when `canceled` |

**Refund.**

```json
{
  "id": "re_3Up5ylE6KOxF1i3d0abcdEFG",
  "object": "refund",
  "amount": 129900,
  "currency": "inr",
  "status": "pending",
  "payment_intent": "pi_3Up5ylE6KOxF1i3d0LZjE2J2",
  "charge": "ch_3Up5ylE6KOxF1i3d0kePeSuD",
  "created": 1766300100,
  "metadata": {},
  "failure_reason": null,
  "failure_balance_transaction": null,
  "pending_reason": "insufficient_funds"
}
```

**List.** `{"object": "list", "data": [...], "has_more": false, "url": "/v1/refunds"}`.

All timestamps are Unix seconds. JSON keys are in the order shown, so a stored reply and a stored event are easy to read in tests.

## 3. `/v1` endpoints

Each endpoint lists its parameters (anything else is A1 or A2), its checks in order after section 2.3 step 3, and its replies.

### 3.1 `POST /v1/payment_intents` (create)

| Parameter | Required | Rule |
|---|---|---|
| `amount` | yes | integer ≥ `stripe-mock.amount.minimum-minor` (default 50) |
| `currency` | yes | 3 lower-case letters (DEC-007 decision 9) |
| `automatic_payment_methods[enabled]` | no | `true` only (A2) |
| `automatic_payment_methods[allow_redirects]` | no | `always` (default) or `never` → `redirects_allowed` |
| `capture_method` | no | `automatic_async` (default) or `automatic`; `manual` is A2 |
| `metadata[<key>]` | no | 2.2 |

| Case | Reply | Saved | Event |
|---|---|---|---|
| Good | `200`, a new PaymentIntent, `requires_payment_method` | yes | — |
| `amount` or `currency` missing | `400 parameter_missing` | no | — |
| `amount` below the minimum | `400 amount_too_small` | no | — |

Stripe sends `payment_intent.created`. DEC-007 decision 15 does not list it, so stripe-mock does not write it.

### 3.2 `POST /v1/payment_intents/{id}/confirm`

| Parameter | Required | Rule |
|---|---|---|
| `payment_method` | yes (mock: Stripe also allows a card attached earlier) | a test payment method of section 4 |
| `return_url` | no | any non-empty text |

Checks, in order:

| # | Check | Reply | Saved | Event |
|---|---|---|---|---|
| 1 | `payment_method` missing | `400 parameter_missing` | no | — |
| 2 | Intent not found | `404 resource_missing`, `param: intent` | no | — |
| 3 | `payment_method` not in section 4 (A3) | `400 resource_missing`, `param: payment_method`, with `error.payment_intent` (Stripe loads the intent first; seen 2026-12-22) | no | — |
| 4 | Status `succeeded` or `canceled` | `400 payment_intent_unexpected_state`, with `payment_intent`: "You cannot confirm this PaymentIntent because it has a status of <status>." | yes | — |
| 5 | `redirects_allowed` and no `return_url` | `400`, no `code` (2.6) | yes | — |
| 6 | Outcome of the payment method (section 4) | `200` or `402` | yes | see section 4 |

Confirm is allowed from `requires_payment_method` and `requires_action`. A declined intent can be confirmed again and succeed (seen).

### 3.3 `GET /v1/payment_intents/{id}`

No parameters. `200` with the PaymentIntent, or `404 resource_missing`, `param: intent`.

### 3.4 `POST /v1/payment_intents/{id}/cancel`

| Parameter | Required | Rule |
|---|---|---|
| `cancellation_reason` | no | `duplicate`, `fraudulent`, `requested_by_customer`, `abandoned` |

| Case | Reply | Saved | Event |
|---|---|---|---|
| Not found | `404 resource_missing`, `param: intent` | no | — |
| `requires_payment_method` or `requires_action` | `200`, `canceled`, `canceled_at` set, `last_payment_error` `null` | yes | `payment_intent.canceled` |
| `succeeded` or `canceled` | `400 payment_intent_unexpected_state`, with `payment_intent`: "You cannot cancel this PaymentIntent because it has a status of <status>." | yes | — |

The order service tells "already paid" from "already canceled" by `error.payment_intent.status` (its LLD 4.2). Both are seen.

### 3.5 `POST /v1/refunds` (create)

| Parameter | Required | Rule |
|---|---|---|
| `payment_intent` | yes | `pi_…` |
| `amount` | no | integer ≥ 1. Left out: what is left of the charge. Stripe's real minimum depends on the exchange rate (₹0.93 seen), so stripe-mock does not copy it |
| `metadata[<key>]` | no | 2.2 |

Checks, in order, under the lock on the charge ([`schema.md`, 6.3](schema.md#63-refund-create-total-limit-and-earlier-failures-c4)):

| # | Check | Reply | Saved |
|---|---|---|---|
| 1 | `payment_intent` missing | `400 parameter_missing` | no |
| 2 | `amount` is `0` | `400 parameter_invalid_integer`, `param: amount` (seen 2026-12-22) | no |
| 3 | Intent not found | `404 resource_missing`, `param: id` (seen 2026-12-22) | no |
| 4 | No `succeeded` charge (new, declined, canceled, `requires_action`) | `400`, no `code`: "does not have a successful charge to refund" | no (seen 2026-12-22) |
| 5 | A refund of the charge `failed` | `400`, no `code`: "A previous attempt to refund charge … failed." | yes |
| 6 | Nothing left | `400 charge_already_refunded` | yes |
| 7 | `amount` > what is left | `400`, no `code`, `param: amount`: "Refund amount … is greater than unrefunded amount on charge …" | yes |
| 8 | Good | `200`, a new Refund, by the charge's payment method (section 4) | yes |

Event `refund.created`, in the same transaction. Its `scenario_label` is the refund's `metadata[scenario]`, else the intent's label (C6).

### 3.6 `GET /v1/refunds/{id}`

No parameters. `200` with the Refund, or `404 resource_missing`, `param: id`.

### 3.7 `GET /v1/refunds?payment_intent=…` (list)

| Parameter | Required | Rule |
|---|---|---|
| `payment_intent` | yes (mock: Stripe can list all refunds) | `pi_…` |
| `limit` | no | 1 to 100, default 10 |

`200` with a list of the intent's refunds, newest first (`created_at`, then `id`, both descending). It holds at most `limit` items. `has_more` is `true` when more exist; there is no way to fetch them (A7). An unknown intent gets `404 resource_missing`, `param: payment_intent` (seen 2026-12-22).

## 4. Test payment methods

This list is complete (A3). Another `pm_` value gets `400 resource_missing`, "No such PaymentMethod: '<pm>'" (3.2, check 3; seen 2026-12-22). A test that needs a new card adds a row here first.

| `payment_method` | Confirm | Charge row | Event | A refund of this charge |
|---|---|---|---|---|
| `pm_card_visa` | `200 succeeded` | `succeeded` | `payment_intent.succeeded` | `succeeded` |
| `pm_card_refundFail` | `200 succeeded` | `succeeded` | `payment_intent.succeeded` | `succeeded`, then `failed` after `refund.fail-delay` (default 10 s), `failure_reason=expired_or_canceled_card`, a new `failure_balance_transaction` (`txn_…`) |
| `pm_card_pendingRefund` | `200 succeeded` | `succeeded` | `payment_intent.succeeded` | `pending`, `pending_reason=insufficient_funds`, then `succeeded` after `refund.pending-settle-delay` (default 10 s) |
| `pm_card_visa_chargeDeclined`, `pm_card_chargeDeclined` | `402 card_declined` / `generic_decline`; intent `requires_payment_method` | `failed` | `payment_intent.payment_failed` | not allowed (3.5 check 4) |
| `pm_card_visa_chargeDeclinedInsufficientFunds` | `402 card_declined` / `insufficient_funds`; intent `requires_payment_method` | `failed` | `payment_intent.payment_failed` | not allowed |
| `pm_card_authenticationRequired` | `200 requires_action`, `next_action.type=use_stripe_sdk` | none | — (Stripe's `payment_intent.requires_action` is not in DEC-007) | not allowed |

All rows are seen in the spike, except the later `succeeded` of `pm_card_pendingRefund`, which is doc ([Stripe testing, refunds](https://docs.stripe.com/testing#refunds)). The 10 s delays replace Stripe's 2 minutes for refundFail (seen) and Stripe's unobserved delay for pendingRefund (DEC-007 config block).

## 5. Webhook events

### 5.1 Event body

The body is written once, in the transaction that changes the object, and stored as exact text ([`schema.md`, 2.1](schema.md#21-com-116-objects-idempotency-and-event-rows)). Every send uses the same bytes.

```json
{
  "id": "evt_3Up5ylE6KOxF1i3d0xYzAbCd",
  "object": "event",
  "api_version": "2025-12-15.clover",
  "created": 1766300001,
  "data": { "object": { "id": "pi_3Up5ylE6KOxF1i3d0LZjE2J2", "object": "payment_intent", "status": "succeeded", "...": "..." } },
  "livemode": false,
  "pending_webhooks": 1,
  "request": { "id": "req_UnIohhfaaelXl4", "idempotency_key": "K1" },
  "type": "payment_intent.succeeded"
}
```

| Key | Value |
|---|---|
| `data.object` | The object as a `/v1` reply would show it at that moment (2.7) |
| `pending_webhooks` | `1` (one endpoint) |
| `request` | Caused by a call: `{"id": <its Request-Id>, "idempotency_key": <its key or null>}`. Caused by the refund timer or a settle call: `{"id": null, "idempotency_key": null}` (A4) |

| Cause | Events, in one transaction |
|---|---|
| Confirm succeeds | `payment_intent.succeeded` |
| Confirm is declined (`402`) | `payment_intent.payment_failed` |
| Cancel succeeds | `payment_intent.canceled` |
| Refund create | `refund.created` |
| Timer: `succeeded` → `failed` | `refund.updated`, `refund.failed` |
| Timer: `pending` → `succeeded` | `refund.updated` |
| Settle call (**phase 2**): `pending` → `succeeded` | `refund.updated` |
| Settle call (**phase 2**): `pending` → `failed` | `refund.updated`, `refund.failed` |

Events in one transaction are sent one by one. Their order of arrival is not fixed; real Stripe sent `refund.failed` and `charge.refund.updated` in the same second (seen).

### 5.2 Delivery request

```
POST http://localhost:<order-service-port>/webhooks/stripe
Content-Type: application/json; charset=utf-8
User-Agent: Stripe/1.0 (+https://stripe.com/docs/webhooks)
Stripe-Signature: t=1766300002,v1=5257a869e7ecebeda32affa62cdca3fa51cad7e77a0e56ff536d0ce8e108d8bd

<the stored body>
```

- **Signature** (DEC-007 decision 16): `v1` = lower-case hex of HMAC-SHA256(`stripe-mock.webhook.signing-secret`, `t + "." + body`). `t` is the Unix time of **this send**, so each retry has a new `t` and a new `v1`. stripe-java's `Webhook.constructEvent` accepts it (seen).
- **Reply:** any `2xx` means delivered. Another status, a timeout or a connection error means "try again".
- **Timeout:** 2 s to connect (`stripe-mock.webhook.connect-timeout`) and 10 s for the reply (`stripe-mock.webhook.reply-timeout`). See [`lld.md`, 10.1](lld.md#101-webhooksender-com-121).
- **Retries:** after 1 s, 5 s and 25 s (`stripe-mock.webhook.retry-backoff`), with the same event ID and body. After the third retry fails, the event is `failed` and is not sent again. The limit counts failed sends **before the first `2xx`**; extra copies of a `duplicate` rule (**phase 2**) are one send each and are not retried. Each send writes one `webhook_delivery` row ([`schema.md`, 6.5](schema.md#65-webhook-sender-claim-c7)).

## 6. Control API

**Phase 2** (COM-119). The authoritative contract is `contracts/openapi/stripe-mock-control-v1.yaml`. This section explains it. `/_control` has no authentication; the app starts only under the `local` or `test` profile (DEC-007 decision 23).

### 6.1 Endpoints

| Endpoint | Body | Reply |
|---|---|---|
| `POST /_control/faults` | rule (6.2) | `201`, the rule with `id` and `remaining` |
| `GET /_control/faults?scenario=…` | — | `200 {"rules": [...]}`, oldest first, also rules with `remaining` 0. `scenario` is required |
| `DELETE /_control/faults/{id}` | — | `204`; `404 fault-rule-not-found` if no rule has this ID. Deletes one rule (D4: F12 removes its retrieve rule while other rules stay) |
| `DELETE /_control/scenarios/{scenario}` | — | `204`. Deletes the scenario's rules; objects, events and journal rows stay |
| `GET /_control/scenarios/{scenario}/journal` | — | `200`, the journal (6.4). A scenario with no calls gives an empty list |
| `POST /_control/refunds/{id}/settle` | `{"status": "succeeded" \| "failed"}` | `204`. The refund leaves `pending`; events as in 5.1. `failed` sets `failure_reason=declined` and a new `txn_…` |
| `DELETE /_control/idempotency-keys/{key}` | — | `204`, also when the key does not exist. The control API has no Stripe API key, so the key is deleted for every API key |

`DELETE /_control/faults?scenario=` from the first DEC-007 text is removed (A8), and `DELETE /_control/faults/{id}` is added (D4). DEC-007 is amended in this PR.

### 6.2 Rule body

```json
{
  "scenario": "O-42",
  "operation": "payment_intent.confirm",
  "action": { "type": "delay", "phase": "after_processing", "millis": 90000 },
  "times": 1
}
```

| Member | Rule |
|---|---|
| `scenario` | 1 to 500 characters |
| `operation` | one of the operation names in section 1, or `webhook.<event type>` |
| `action.type` | `delay`, `error`, `drop`, `duplicate` |
| `action.phase` | `before_processing` or `after_processing`; required for a `/v1` `delay`, not allowed otherwise |
| `action.millis` | ≥ 1; required for `delay` |
| `action.status` | `400`, `403`, `429` or `500`; required for `error` |
| `action.code` | optional for `error` `400` and `403` (F34 (c) sends a `403` with no code); not allowed for `429` and `500` |
| `action.count` | ≥ 1; required for `duplicate` |
| `times` | ≥ 1, default 1 |

These are the rules of [`schema.md`, 2.3](schema.md#23-com-119-fault-rules-and-journal) (`fault_rule_action_shape`). The API checks them first, with Bean Validation. The reply `201` adds `id` (UUIDv7), `remaining` (= `times`) and `createdAt`.

### 6.3 Problems

Each problem is RFC 9457 `application/problem+json`. The `type` is `urn:commerce:problem:<type>` and `code` is the same name in upper case with hyphens replaced by underscores (`REFUND_NOT_PENDING`), as in the order service ([its `api.md`, 2.4](../api.md#24-errors)).

| Type | Status | When | Extra members |
|---|---|---|---|
| `invalid-request` | 400 | a bad rule or settle body; a bad path or query value; `scenario` missing on `GET /_control/faults` | `violations[{field, code}]`, `code` one of `REQUIRED`, `INVALID`, `UNKNOWN` (no such member) and `NOT_ALLOWED` (the action type or operation does not allow the member, for example `phase` in a webhook `delay`) |
| `fault-rule-not-found` | 404 | delete of an unknown rule | — |
| `refund-not-found` | 404 | settle of an unknown refund | — |
| `refund-not-pending` | 409 | settle of a refund that is not `pending` | — |
| `not-found` | 404 | an unknown `/_control` path, or a method that the path does not have (COM-153) | — |
| `internal-error` | 500 | anything else | — |

A body that is not a JSON object gives one violation with the field `body`. An unknown member or a wrong JSON type stops the reading, so only the first one is reported. All other violations come together (COM-154). A member with the value `null` counts as not sent, although the contract does not list `null`.

### 6.4 Journal

Two parts: `entries`, one list in time order (A10), and `objects`, the scenario's objects now (D5). Calls come from `journal_entry`. Deliveries come from `webhook_delivery` joined to `event`, and drops from `event` rows with `delivery_status = dropped` ([`schema.md`, 2.3](schema.md#23-com-119-fault-rules-and-journal)).

```json
{
  "scenario": "O-42",
  "entries": [
    { "kind": "call", "at": "2026-12-21T10:00:00.120Z", "operation": "payment_intent.confirm",
      "objectId": "pi_3Up5ylE6KOxF1i3d0LZjE2J2", "idempotencyKey": "K1", "replayed": false,
      "status": 200, "faultRuleId": "0193f000-0000-7000-8000-0000000000a1" },
    { "kind": "delivery", "at": "2026-12-21T10:00:00.400Z", "eventId": "evt_3Up5ylE6KOxF1i3d0xYzAbCd",
      "eventType": "payment_intent.succeeded", "tryNumber": 1, "replyStatus": 200, "failure": null,
      "faultRuleId": null },
    { "kind": "call", "at": "2026-12-21T10:01:30.200Z", "operation": "payment_intent.confirm",
      "objectId": "pi_3Up5ylE6KOxF1i3d0LZjE2J2", "idempotencyKey": "K1", "replayed": true,
      "status": 200, "faultRuleId": null }
  ],
  "objects": {
    "paymentIntents": [ { "id": "pi_3Up5ylE6KOxF1i3d0LZjE2J2", "status": "succeeded" } ],
    "charges":        [ { "id": "ch_3Up5ylE6KOxF1i3d0kePeSuD", "paymentIntent": "pi_3Up5ylE6KOxF1i3d0LZjE2J2", "status": "succeeded" } ],
    "refunds":        []
  }
}
```

Each object has `id` and `status`; charges and refunds also have `paymentIntent`. `objects` lets a fault test count directly, for example "exactly 1 charge, `succeeded`" or "0 refunds" (fault guide, invariant 2 and fact 5). Counting from call statuses would be fragile: a `200` confirm can be `requires_action` with no charge. Charges belong to the scenario through their intent.

A dropped event (**phase 2** `drop` rule) has no send, so it has its own entry. Fault-guide rule 5 needs it: a test proves that the drop was applied.

```json
{ "kind": "drop", "at": "2026-12-21T10:00:00.300Z", "eventId": "evt_…", "eventType": "payment_intent.succeeded",
  "faultRuleId": "0193f000-0000-7000-8000-0000000000a6" }
```

Entries are sorted by `at`, then by ID. The example is F06: a `delay after_processing` rule holds the first reply for 90 s, the webhook arrives meanwhile, and the client's retry gets the replay.

## 7. Choices made in COM-113

The product owner confirmed each choice in the COM-113 API session on 2026-12-21.

| # | Point | Answer |
|---|---|---|
| A1 | Unknown parameters | Strict: `400 parameter_unknown`, as on Stripe (2.2) |
| A2 | Stripe features that stripe-mock does not have | `400 invalid_request_error`, no `code`, a message that names stripe-mock (2.2) |
| A3 | A `pm_` value that is not listed | `400 resource_missing` (corrected from `404`; Stripe test mode, 2026-12-22); section 4 is the complete list |
| A4 | `Request-Id` and the event `request` | A new `Request-Id` on every reply; a replay adds `Original-Request` with the first call's ID (`idempotency_record.request_id`), as in Stripe's recorded traffic (changed after the review, D3); events name the call that caused them |
| A5 | Refund of an intent with no successful charge | `400`, no `code`, Stripe's message, checked in test mode on 2026-12-21 |
| A6 | `last_payment_error` after a cancel | `null`, checked in test mode on 2026-12-21 |
| A7 | Refund list | `payment_intent` and `limit` only; `has_more` is correct; no cursors |
| A8 | Two endpoints that delete a scenario's rules | Keep `DELETE /_control/scenarios/{scenario}`; remove `DELETE /_control/faults?scenario=` (DEC-007 amended). After the review (D4): add `DELETE /_control/faults/{id}` for F12 |
| A13 | Four rules checked again in test mode (LLD session, 2026-12-22) | An unknown intent in a refund parameter gives `404`; the `400` for a refund with no successful charge is not saved for the key; a refund has no 50-unit minimum; a key that is too long gives `idempotency_error` |
| A12 | Objects in the journal (review, D5) | The journal reply adds `objects`: the scenario's intents, charges and refunds with their status |
| A9 | Control API errors | 400 for a bad body; 404 and 409 for settle; journal and deletes never `404`. The bad-body type is named `invalid-request`, the name the order service and catalog use |
| A10 | Journal shape | One list with `kind` = `call`, `delivery`, or `drop` (a dropped event; added in the flows session, for fault-guide rule 5) |
| A11 | Smaller choices | Bearer auth only; `Stripe-Version` ignored; `Idempotency-Key` on `GET` ignored; unknown path `404`; `request_hash` form (2.5); a refund with no `amount` refunds the rest; optional `cancellation_reason`; Stripe's message text where seen; a settle to `failed` uses `failure_reason=declined` |

## 8. Open points

1. ~~The HTTP status of the A5 refund error.~~ Closed on 2026-12-22: Stripe test mode returned `400` ([`observed-behaviour.md`](../spikes/stripe/observed-behaviour.md#added-checks-com-113-2026-12-22)).
2. ~~The webhook timeout.~~ Closed on 2026-12-22: two keys, `connect-timeout` 2 s and `reply-timeout` 10 s ([`lld.md`, 12](lld.md#12-configuration)).
3. **The order service reads a decline from a canceled intent (review D1).** Its LLD (4.1 `Canceled(declineCode?)`, 4.2, 6.3 `closed`), `domain-and-states.md` and HLD choice C4 record `DECLINED` when a `canceled` intent carries `last_payment_error`. Real Stripe clears it on cancel (A6), so that branch never runs. The product owner chose on 2026-12-22 to remove it: a `canceled` intent is always `NOT_CHARGED`. [COM-137](https://shubhamjagtap.atlassian.net/browse/COM-137) changes the order-service documents. stripe-mock is not affected: it returns `latest_charge` as an ID and `last_payment_error: null`, as Stripe does.
