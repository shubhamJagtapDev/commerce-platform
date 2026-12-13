# Order processing I1 — API design

> **Status:** Proposed, 2026-12-11 ([COM-105](https://shubhamjagtap.atlassian.net/browse/COM-105))
> **Map:** [Order processing I1 — wayfinder map](https://shubhamjagtap.atlassian.net/browse/COM-91)
> **Amended:** 2026-12-12 (COM-106, [`lld.md`](lld.md)): `type` of a notification has a second value, `ORDER_STOCK_UNAVAILABLE` (3.6, L12); dev operations declare `400` (3.8); the contract test tool and the scenario label are decided (section 7, L13 and L15).
> **Amended:** 2026-12-13 (review of PR #22): a replayed `price-changed` answer for a removed product gets `400` (3.1); the arm endpoint has no `400` (S10 card).
> **Contracts:** [`order-processing-v1.yaml`](../../../contracts/openapi/order-processing-v1.yaml) (shopper API and webhook) · [`order-processing-dev-v1.yaml`](../../../contracts/openapi/order-processing-dev-v1.yaml) (`/dev` only)
> **Sources:** [`hld.md`](hld.md), [`flows.md`](flows.md), [`schema.md`](schema.md), [ORD-I1-DEC-004](decisions/ORD-I1-DEC-004-checkout-reservation-and-states.md), [ORD-I1-DEC-006](decisions/ORD-I1-DEC-006-testing-observability-ids-errors.md), the [COM-100 record](discussion-records/2026-12-07-com-100-ui-prototype.md)
> **Reasons and worked examples:** [COM-105 discussion record](discussion-records/2026-12-11-com-105-api-design.md)

This document fixes the wire contract of the order service: paths, headers, bodies, HTTP statuses and problem types. It does not change any behaviour that the HLD and the schema decided. The YAML files are the authoritative contracts (coding standard, section 7). This document explains them.

## Contents

0. [How to read this document](#0-how-to-read-this-document)
1. [Slice cards](#1-slice-cards)
2. [Rules for every endpoint](#2-rules-for-every-endpoint)
3. [Endpoints](#3-endpoints)
4. [Status code glossary](#4-status-code-glossary)
5. [Problem type catalogue](#5-problem-type-catalogue)
6. [Choices made in COM-105](#6-choices-made-in-com-105)
7. [Open points](#7-open-points)

## 0. How to read this document

- **Build a slice:** start at its [slice card](#1-slice-cards). The card lists the endpoints, the inputs, every reply and the tests. Read the [rules for every endpoint](#2-rules-for-every-endpoint) once.
- **In the YAML:** every operation has a tag that names its slice, for example `S2 checkout`. Swagger UI groups operations by tag, so one slice shows as one group.
- **Short paths in other documents.** The HLD, flows and fault guide write `POST /checkouts` or `POST /orders/{id}/payment-attempts`. The full path has the `/api/v1` prefix: `POST /api/v1/checkouts`.
- `EC` numbers are edge cases in [`hld.md`, section 11](hld.md#11-edge-cases). `F` numbers are fault scenarios in [`fault-testing.md`](fault-testing.md). `C` numbers are HLD choices; `Q` numbers are schema choices; `A` numbers are the choices of this document ([section 6](#6-choices-made-in-com-105)).

## 1. Slice cards

One card for each build slice that adds endpoints. A delivery ticket links its card. Each card ends with the tests that prove it; each slice also adds a contract test for its operations (tool: [section 7](#7-open-points)).

Each card lists its replies in two rows. **Out** lists the replies that belong to this slice's own logic. **Common** lists the shared replies that the operations of this slice can also send, exactly as the YAML declares them. A card is complete when both rows match the YAML for its operations.

The common replies come from shared code. The first slice that adds an endpoint builds this code, and later slices reuse it. A slice does not write its own `413` or `500` logic, but its contract test checks that its operations send them.

| Reply | When | Made by | Sent by |
| --- | --- | --- | --- |
| `400 invalid-request` | A path ID is not a UUID, a query parameter is out of range, or a body field breaks a rule ([2.4](#24-errors), [2.9](#29-limits)) | Bean Validation and the shared `@RestControllerAdvice` | Every operation with a path ID, a query or a body, also dev. The webhook uses `400 webhook-signature-invalid` instead |
| `404 order-not-found` | No such order, or another customer's order ([2.2](#22-customer-identity)) | The use case; 0 rows from a query scoped by `customer_id` | Every operation with `{orderId}` |
| `413 request-too-large` | The body is above 16 KiB (shopper) or 256 KiB (webhook) | A body size limit before the controller | Operations with a body: checkout, Pay, webhook |
| `415 unsupported-media-type` | The body is not `application/json` | Spring content negotiation, mapped by the shared advice | Checkout and Pay |
| `500 internal-error` | A defect. Not final for a checkout or Pay key: the UI keeps the key | The shared advice, the fallback for any unexpected exception | Checkout and Pay (the YAML declares it where the UI must keep the key) |
| `503 service-unavailable` + `Retry-After: 5` | The database is down ([2.7](#27-database-down)) | The shared advice, from the database connection exceptions | Every operation, also dev |


### S2 — Checkout

| | |
| --- | --- |
| **Endpoints** | `POST /api/v1/checkouts` · `GET /api/v1/orders/{orderId}` · `GET /dev/products` · `GET /dev/customers` · `GET /dev/stock` |
| **In** | `Idempotency-Key`, `X-Customer-Id`; body `{lines[{sku, quantity}], expectedTotal}` |
| **Out** | `201` + `Location` + Order · `409 insufficient-stock` (`rejectedSku`) · `409 price-changed` (`expectedTotal`, `currentTotal`, `lines`) · `409 idempotency-key-in-progress` + `Retry-After: 1` · `422 idempotency-key-reused-with-different-request`. A replay keeps its status and adds `Idempotency-Replayed: true`. `GET /api/v1/orders/{orderId}`: `200` + Order. `GET /dev/products`, `/dev/customers`, `/dev/stock`: `200` |
| **Common** | `400 invalid-request` (`violations`; also a missing key) · `404 order-not-found` (GET order) · `413` · `415` · `500` (checkout; not final: the UI keeps the key) · `503` + `Retry-After: 5` |
| **Read** | [3.1](#31-post-apiv1checkouts), [3.2](#32-get-apiv1ordersorderid), [2.3](#23-idempotency-keys), [3.8](#38-dev-endpoints) |
| **Proves** | EC1–EC7, EC3a, EC78, EC88; F01, F02, F03 |

### S4 — Pay

| | |
| --- | --- |
| **Endpoints** | `POST /api/v1/orders/{orderId}/payment-attempts` · `GET /dev/orders/{orderId}` |
| **In** | `Idempotency-Key` (the Pay key), `X-Customer-Id`; body `{paymentToken}` |
| **Out** | `201` + `Location` + Order (charged) · `202` + Order (not known yet) · `402 payment-declined` (`reason`, `order`) · `402 payment-not-completed` (`order`) · `200` + Order (cancelled, card not declined) · `409 reservation-expired` · `409 order-not-payable` · `409 payment-already-attempted`, in the check order of [3.3](#33-post-apiv1ordersorderidpayment-attempts) (A23). A replay takes its status from the current attempt and order and adds `Idempotency-Replayed: true`. `GET /dev/orders/{orderId}`: `200` |
| **Common** | `400 invalid-request` (also a bad token format) · `404 order-not-found` · `413` · `415` · `500` (not final: the UI keeps the Pay key) · `503` + `Retry-After: 5` |
| **Read** | [3.3](#33-post-apiv1ordersorderidpayment-attempts), [3.8](#38-dev-endpoints) |
| **Proves** | EC11–EC33, EC79–EC81, EC87; F05–F12, F19, F33, F34 (a) |

### S5 — Recovery job

| | |
| --- | --- |
| **Endpoints** | `POST /dev/recovery-runs` · `POST /dev/orders/{orderId}/expiry` |
| **Out** | `200 {claimed, settled}` · `204` · `409 expiry-change-not-allowed` |
| **Common** | `400 invalid-request` (expiry) · `404 order-not-found` (expiry) · `503` + `Retry-After: 5` |
| **Read** | [3.8](#38-dev-endpoints) |
| **Proves** | EC8, EC76; F04, F18 (Postman variants) |

### S6 — Webhook doorbell

| | |
| --- | --- |
| **Endpoints** | `POST /webhooks/stripe` |
| **In** | `Stripe-Signature`; the raw body bytes |
| **Out** | `200` (stored or ignored) · `400 webhook-signature-invalid` |
| **Common** | `413` (above 256 KiB) · `503` + `Retry-After: 5` |
| **Read** | [3.7](#37-post-webhooksstripe) — the raw-body rule first |
| **Proves** | EC64–EC72, EC83; F13–F16 |

### S7 — Cancel and refunds

| | |
| --- | --- |
| **Endpoints** | `POST /api/v1/orders/{orderId}/cancellation` |
| **In** | `X-Customer-Id`; no body, no key |
| **Out** | `200` + Order (cancelled now, or already cancelled) · `202` + Order (waits for the money) · `409 order-not-cancellable` |
| **Common** | `400 invalid-request` (a path ID that is not a UUID) · `404 order-not-found` · `503` + `Retry-After: 5` |
| **Read** | [3.4](#34-post-apiv1ordersorderidcancellation) |
| **Proves** | EC36–EC37, EC42–EC48; F20 (a)–(d), F21–F23 |

### S8 — Notifications

| | |
| --- | --- |
| **Endpoints** | `GET /api/v1/notifications` · `POST /api/v1/notifications/{notificationId}/read` |
| **Out** | `200 {unreadCount, items, hasMore, nextAfter}` · `204` · `404 notification-not-found` |
| **Common** | `400 invalid-request` (`after`, `limit`, or a path ID that is not a UUID) · `503` + `Retry-After: 5` |
| **Read** | [3.6](#36-notifications) |

### S10 — Postman and fault flows

| | |
| --- | --- |
| **Endpoints** | `POST /dev/orders/{orderId}/faults` · `POST /dev/fault-points/{name}/arm` |
| **Out** | `204` · `404 fault-point-not-found` (arm) |
| **Common** | `400 invalid-request` (faults) · `404 order-not-found` (faults) · `503` + `Retry-After: 5` |
| **Read** | [3.8](#38-dev-endpoints) |

### S11 — Prototype UI

| | |
| --- | --- |
| **Endpoints** | `GET /api/v1/orders` (history) |
| **Out** | `200 {items[OrderSummary], hasMore, nextAfter}` |
| **Common** | `400 invalid-request` (`after` or `limit`) · `503` + `Retry-After: 5` |
| **Read** | [3.5](#35-get-apiv1orders), and the UI rules in [2.3](#23-idempotency-keys) and [2.7](#27-database-down) |

## 2. Rules for every endpoint

### 2.1 Three areas, three trust levels

```mermaid
flowchart LR
    UI["Browser<br/>(prototype UI)"] -->|"/api/v1/**<br/>X-Customer-Id"| API["Shopper API"]
    UI -->|"/dev/**<br/>dev-ui profile, 127.0.0.1"| DEV["Dev surfaces"]
    STRIPE["Stripe / stripe-mock"] -->|"/webhooks/stripe<br/>Stripe-Signature"| WH["Webhook endpoint"]
    API --> SVC["order service"]
    DEV --> SVC
    WH --> SVC
```

| Area | Prefix | Caller | Trust today | Contract file |
| --- | --- | --- | --- | --- |
| Shopper API | `/api/v1` | The UI (in I4: through the gateway) | `X-Customer-Id` header ([2.2](#22-customer-identity)) | `order-processing-v1.yaml` |
| Provider callback | `/webhooks/stripe` | Stripe or stripe-mock | HMAC signature | `order-processing-v1.yaml` |
| Dev surfaces | `/dev` | The developer view and Postman | None; profile `dev-ui` binds `127.0.0.1` only | `order-processing-dev-v1.yaml` |

- **`/api/v1`** is the prefix that catalog and identity-access use. In I4 the gateway adds one route with the same style. A breaking change ships as `/api/v2` next to `v1`.
- **`/webhooks/stripe`** names the caller. The body and the `Stripe-Signature` header are Stripe's format. A second provider needs its own parser and secret, so it gets its own path. Inside the service, the payment port stays neutral.
- **`/dev`** holds every stand-in: the dev catalog, the dev customers, internals and fault controls. Deleting the dev surface later deletes one prefix and one contract file.

### 2.2 Customer identity

I1 has no login (security arrives in I4). Every shopper endpoint reads the customer from **one** component, the `CustomerIdResolver`. Only the source of the ID changes in I4; paths and bodies stay the same.

```mermaid
sequenceDiagram
    participant UI as Browser
    participant GW as identity-access<br/>(BFF + gateway)
    participant R as CustomerIdResolver
    participant UC as Use case
    Note over UI,UC: I1 (now)
    UI->>R: X-Customer-Id: 0193…c1
    R->>R: CustomerDirectory: known customer?
    R->>UC: CustomerId
    Note over UI,UC: I4 (later)
    UI->>GW: session cookie (opaque)
    GW->>R: Authorization: Bearer <JWT> (token relay, as for catalog)
    R->>R: verify signature (JWKS), read sub
    R->>UC: CustomerId
```

| Rule | Detail |
| --- | --- |
| Header | `X-Customer-Id: <uuid>`, required on every `/api/v1` operation. Missing, malformed or unknown → `400 invalid-request` (violation field `X-Customer-Id`). |
| Ownership | Every order and notification query adds `customer_id = :customerId`. Another customer's order or notification → `404`, never `403`, so a caller cannot learn that it exists ([OWASP API1:2023](https://owasp.org/API-Security/editions/2023/en/0xa1-broken-object-level-authorization/)). |
| Trust | I1 trusts the header. Anyone can type any header, so this is a recorded seam in [`security-seams.md`](security-seams.md), closed by I4. Why a header is not proof: [discussion record, A6](discussion-records/2026-12-11-com-105-api-design.md#a6-customer-identity-and-why-a-header-is-not-proof). |
| Checkout key scope | The checkout key belongs to one customer: `(customer_id, checkout_key)` ([`schema.md`, 7.1](schema.md#71-t1-checkout-claim-the-key-then-reserve-under-a-savepoint-q4)). |

### 2.3 Idempotency keys

**Header.** `Idempotency-Key`, pattern `^[A-Za-z0-9_-]{16,64}$`: 16 to 64 characters, the length that the schema stores for both keys (`checkout_request.checkout_key`, `payment_attempt.pay_key`). A `crypto.randomUUID()` key has 36. Catalog allows up to 128; this contract follows its own schema. Required on checkout and Pay. Missing or malformed → `400 invalid-request`. Cancel and "mark as read" take no key: a repeat changes nothing (C10).

| Key | Made by | When | Kept | Scope | Identifies |
| --- | --- | --- | --- | --- | --- |
| Checkout key | The UI, `crypto.randomUUID()` | When the shopper opens "Place order" | `localStorage`, with the cart | Customer | Customer + key; the body must match (hash, O2) |
| Pay key | The UI, `crypto.randomUUID()` | Once per order, at the first Pay | `localStorage`, under the order ID | Order | Order ID + key; the token is ignored (C8a, Q10) |

A client key needs only to be unique and hard to guess, so a v4 UUID is right. The UUIDv7 rule applies to IDs that the server stores and sorts.

**Client lifecycle of the checkout key (C12).**

```mermaid
stateDiagram-v2
    [*] --> Held: shopper opens "Place order"<br/>key = crypto.randomUUID()
    Held --> Held: click, double-click, reload, timeout,<br/>409 in-progress, 503, 500 → send the SAME key
    Held --> [*]: final reply → forget the key<br/>201 · 409 insufficient-stock · 409 price-changed
    Held --> [*]: cart changes → forget the key
```

- The UI disables the button while a request runs. This is a convenience; the key is the protection.
- `500` is not final: the UI keeps the key, and the next click runs a clean checkout ([`schema.md`, 7.2](schema.md#72-the-order-number-retry-q5)).
- `422 idempotency-key-reused-with-different-request` means a UI bug (the cart changed but the key did not). The UI forgets the key and makes a new one.

**Client lifecycle of the Pay key (C12b).** The UI makes it once per order and never replaces it in the I1 core. Every Pay click, reload and retry for that order sends it. E1 adds a new key after a final non-success.

**Replies.**

| Situation | Reply |
| --- | --- |
| New key | The normal reply |
| Same key, the first request finished | `Idempotency-Replayed: true`. Checkout: the same status as the first reply, with the **current** order, or the stored stock answer, or `price-changed` with **current** prices (Q4b). Pay: the status comes from the **current** attempt and order (C8a), so it can differ from the first reply. Example: a first `202` becomes `201` once the charge is known |
| Same key, the first checkout still runs | `409 idempotency-key-in-progress` + `Retry-After: 1`. Pay never gets this: its attempt row is the lock (C8a) |
| Same checkout key, different body | `422 idempotency-key-reused-with-different-request` |
| Retention | Checkout keys: 24 hours (`schema.md`, section 8). After that, the same key is a new checkout. Pay keys live on the attempt |

Example: a double-click (EC3a).

```http
POST /api/v1/checkouts            Idempotency-Key: 9f1c2b7e-4a3d-4e8b-a1f0-6c2d9e8b7a10
→ 201 Created                     Location: /api/v1/orders/0193b0f2-7c1e-7a3b-9f0e-5d2c8a1b4e6f

POST /api/v1/checkouts            Idempotency-Key: 9f1c2b7e-4a3d-4e8b-a1f0-6c2d9e8b7a10
→ 201 Created                     Location: /api/v1/orders/0193b0f2-7c1e-7a3b-9f0e-5d2c8a1b4e6f
                                  Idempotency-Replayed: true
```

A Postman flow proves "double-click → one order" with this pair: two calls, one `orderId`, the header on the second.

### 2.4 Errors

Every error is an RFC 9457 problem (`application/problem+json`) with `type`, `title`, `status`, and a `code` (the enum constant, as in catalog). The `type` is `urn:commerce:problem:<code in lowercase with hyphens>`. Clients branch on `type`, never on `status` alone: `409` has seven meanings here. Error replies never hold stack traces, SQL, provider codes or secrets.

**Which status? One test.**

```mermaid
flowchart TD
    A{"Is the request<br/>well formed?"} -->|no| B["400 invalid-request<br/>(or 413, 415)"]
    A -->|yes| C{"Same checkout key,<br/>different body?"}
    C -->|yes| D["422 idempotency-key-reused-<br/>with-different-request"]
    C -->|no| E{"Does the server state allow it?<br/>Would the SAME request<br/>succeed if the state changed?"}
    E -->|"no, the state clashes"| F["409 Conflict<br/>stock · price · expiry · not payable ·<br/>already attempted · not cancellable · key busy"]
    E -->|yes| G["process it"]
```

- **`409` for stock and price (A2).** The last mug: Ben's checkout gets `409 insufficient-stock` at 10:00:01, and the **same bytes** succeed at 10:10:01 after another hold expired. The request did not change; the state did. A changed price is the same case: the shopper's view is out of date (optimistic concurrency).
- **`422` has one meaning (A4):** a checkout key reused with a different body. The same request fails every time, whatever the state. This follows the [IETF Idempotency-Key draft](https://datatracker.ietf.org/doc/draft-ietf-httpapi-idempotency-key-header/).
- **Validation (A14).** One `invalid-request` with a `violations` list, as in catalog. A violation names the field and a code (`REQUIRED`, `INVALID`, `DUPLICATE`, `UNKNOWN`, `TOO_MANY`). It never repeats the rejected value. An unknown SKU is `400`, not `404`: the URL exists, and one value in the body points at nothing.

```json
{
  "type": "urn:commerce:problem:invalid-request",
  "title": "Invalid request",
  "status": 400,
  "code": "INVALID_REQUEST",
  "violations": [ { "field": "lines[3].sku", "code": "DUPLICATE" } ]
}
```

### 2.5 Money

Money is an object in minor units (paise), as DEC-003 decided: `{"amountMinor": 49900, "currency": "INR"}` is ₹499.00. An integer cannot have rounding errors, and the object keeps amount and currency together. `currency` accepts only `INR` in I1. Catalog's maintainer API uses a decimal string (`"499.00"`); the `ProductPricing` adapter converts between the two, and nothing else does.

### 2.6 Pages

Lists use keyset pages with catalog's shape, newest first:

```
GET /api/v1/orders?limit=20                 → { "items": [20], "hasMore": true,  "nextAfter": "0193…c4" }
GET /api/v1/orders?limit=20&after=0193…c4   → { "items": [7],  "hasMore": false, "nextAfter": null }
```

- `after` is the last ID of the previous page. IDs are UUIDv7, which sort by creation time, so `ORDER BY id DESC` is "newest first" and `id < :after` is "older than". The indexes `orders_customer_history` and `notification_customer` serve it.
- `limit`: 1 to 50, default 20. A bad `after` or `limit` → `400`.
- Why not `?page=3`: an order that arrives while the shopper pages would shift every row, so page 2 would repeat a row, and deep pages get slow ([Use The Index, Luke: no offset](https://use-the-index-luke.com/no-offset)).

### 2.7 Database down

When the database is unavailable, every endpoint replies `503 service-unavailable` with `Retry-After: 5` (C11b, O12). No reply is served from a cache.

The UI rule: retry **automatically** up to 3 times with the **same** key, waiting `Retry-After`, then 10 s, then 20 s, each with a small random delay (jitter). Then show "We are having trouble. Your order is safe." and a **Try again** button. The same key makes every retry safe: it can never create a second order or a second charge. The backoff and jitter stop all open pages from hitting a recovering database at the same moment ([AWS: backoff and jitter](https://aws.amazon.com/blogs/architecture/exponential-backoff-and-jitter/)).

### 2.8 Caching

Every `/api/v1` and `/dev` reply has `Cache-Control: no-store`. Order replies hold personal data and change every few seconds.

There is no `ETag` in I1. The order page polls every 2 s; a conditional `GET` (`If-None-Match` → `304`) would save bytes, but not requests or database reads. Its version would also have to cover data from several modules (a refund change does not touch the order row), and a wrong version hides a real change behind a `304`. If polling load matters later, Server-Sent Events are the first option (I5). Full explanation: [discussion record, A18](discussion-records/2026-12-11-com-105-api-design.md#a18-why-no-etag-in-i1).

### 2.9 Limits

| Input | Limit | Over the limit |
| --- | --- | --- |
| Body of a shopper request | 16 KiB | `413 request-too-large` |
| Body of a webhook | 256 KiB | `413 request-too-large` |
| Lines per checkout | 1 to 50 | `400`, `REQUIRED` or `TOO_MANY` |
| Quantity per line | 1 to 99 | `400`, `INVALID` |
| Page size | 1 to 50, default 20 | `400` |
| Unknown JSON field | refused | `400`, `UNKNOWN` |
| Content type of a body | `application/json` | `415 unsupported-media-type` |

## 3. Endpoints

### 3.1 `POST /api/v1/checkouts`

Creates the order and reserves every line in one transaction (DEC-004 rules 1, 2). Flow: [`flows.md`, 1](flows.md#1-checkout).

```http
POST /api/v1/checkouts
Idempotency-Key: 9f1c2b7e-4a3d-4e8b-a1f0-6c2d9e8b7a10
X-Customer-Id: 0193a7e2-1b4c-7d5e-8f60-718293a4b5c6
Content-Type: application/json

{
  "lines": [
    { "sku": "MUG-01", "quantity": 2 },
    { "sku": "TEE-02", "quantity": 1 }
  ],
  "expectedTotal": { "amountMinor": 149700, "currency": "INR" }
}
```

| Status | Problem type | When | Body | UI does | Key |
| --- | --- | --- | --- | --- | --- |
| `201` | — | Order created, all lines reserved. `Location: /api/v1/orders/{orderId}` | Order (`AWAITING_PAYMENT`, `expiresAt`) | Goes to the payment page | Forget |
| `400` | `invalid-request` | Missing or bad key or customer; no lines; more than 50 lines; quantity outside 1–99; the same SKU twice (C7, `DUPLICATE`); unknown SKU (`UNKNOWN`), also when a `price-changed` answer is replayed and the product was removed in the meantime; unknown field | Violations | Fixes the request (a UI bug) | Keep |
| `409` | `insufficient-stock` | A line has not enough stock. No order exists (EC1) | `rejectedSku` | Names the SKU, goes back to the cart, re-reads availability | Forget |
| `409` | `price-changed` | The re-priced total differs from `expectedTotal`. No order exists (EC2) | `expectedTotal`, `currentTotal`, `lines[{sku, unitPrice}]` | Shows the new prices, asks again | Forget |
| `409` | `idempotency-key-in-progress` | The same key is still running (EC3) | `Retry-After: 1` | Waits, sends again | Keep |
| `413` / `415` | `request-too-large` / `unsupported-media-type` | Body above 16 KiB / not JSON | — | — | Keep |
| `422` | `idempotency-key-reused-with-different-request` | The same key with a different body (EC4) | — | Makes a new key (the cart changed) | Forget |
| `500` | `internal-error` | A defect, for example two order-number collisions in a row | — | Shows an error; the next click retries | Keep |
| `503` | `service-unavailable` | The database is down (EC78, EC88) | `Retry-After: 5` | Retries ([2.7](#27-database-down)) | Keep |

`insufficient-stock` names one SKU: T1 reserves in SKU order and stops at the first short line. Listing every short SKU would hold more row locks on hot SKUs only to roll them back.

```json
{
  "type": "urn:commerce:problem:insufficient-stock",
  "title": "Not enough stock",
  "status": 409,
  "code": "INSUFFICIENT_STOCK",
  "rejectedSku": "TEE-02"
}
```

```json
{
  "type": "urn:commerce:problem:price-changed",
  "title": "Prices changed",
  "status": 409,
  "code": "PRICE_CHANGED",
  "expectedTotal": { "amountMinor": 149700, "currency": "INR" },
  "currentTotal":  { "amountMinor": 159700, "currency": "INR" },
  "lines": [
    { "sku": "MUG-01", "unitPrice": { "amountMinor": 54900, "currency": "INR" } },
    { "sku": "TEE-02", "unitPrice": { "amountMinor": 49900, "currency": "INR" } }
  ]
}
```

### 3.2 `GET /api/v1/orders/{orderId}`

The order view. The same `Order` shape is the body of every order reply: checkout, Pay, cancel and this read (A7). The order page polls it every 2 s while the order can change.

```json
{
  "orderId": "0193b0f2-7c1e-7a3b-9f0e-5d2c8a1b4e6f",
  "orderNumber": "ORD-2612-7KQ3M9",
  "status": "AWAITING_PAYMENT",
  "cancelReason": null,
  "cancelRequested": false,
  "paymentInProgress": false,
  "createdAt": "2026-12-11T10:00:00Z",
  "expiresAt": "2026-12-11T10:10:00Z",
  "serverTime": "2026-12-11T10:00:00.120Z",
  "total": { "amountMinor": 149700, "currency": "INR" },
  "lines": [
    { "sku": "MUG-01", "name": "Blue mug", "quantity": 2,
      "unitPrice": { "amountMinor": 49900, "currency": "INR" } },
    { "sku": "TEE-02", "name": "Red tee", "quantity": 1,
      "unitPrice": { "amountMinor": 49900, "currency": "INR" } }
  ],
  "refunds": []
}
```

| Field | Meaning |
| --- | --- |
| `status` | `AWAITING_PAYMENT`, `PAYMENT_UNKNOWN`, `CONFIRMED`, `CANCELLED` |
| `cancelReason` | Set if and only if `CANCELLED`: `PAYMENT_DECLINED`, `PAYMENT_NOT_COMPLETED`, `RESERVATION_EXPIRED`, `CUSTOMER_CANCELLED`, `STOCK_UNAVAILABLE` |
| `cancelRequested` | The customer asked to cancel, and the money is still settling (C10b) |
| `paymentInProgress` | The order has a live attempt (C1) |
| `expiresAt`, `serverTime` | The countdown. `serverTime` corrects a wrong clock on the shopper's computer |
| `lines[].unitPrice` | The price snapshot taken at checkout |
| `lines[].name` | The product name **at checkout**: a snapshot, like `unitPrice` (A21). A later rename or a product removed from sale does not change it |
| `refunds[]` | `{amount, status}`, status `PENDING`, `SUCCEEDED`, `FAILED`, oldest first. The I1 core creates at most one, but the schema allows more (partial refunds in I3; the manual remedy for a `FAILED` refund) |

**Facts, not words.** The server sends facts. The UI chooses the words:

| Facts | Shopper sees |
| --- | --- |
| `AWAITING_PAYMENT`, `cancelRequested: false` | "Waiting for payment" + countdown |
| `AWAITING_PAYMENT` or `PAYMENT_UNKNOWN`, `cancelRequested: true` | "Cancelling…" |
| `PAYMENT_UNKNOWN` | "Checking payment" |
| `CONFIRMED` | "Order placed" |
| `CANCELLED` + reason; refund `PENDING` / `SUCCEEDED` / `FAILED` | "Cancelled: …"; "Refund in progress" / "Refunded" / "We will contact you" |

Attempt internals (status, raw decline code, provider IDs) appear only in `GET /dev/orders/{orderId}`.

| Status | Problem type | When |
| --- | --- | --- |
| `200` | — | Order |
| `400` | `invalid-request` | Bad `orderId` format, missing or unknown customer |
| `404` | `order-not-found` | No such order, or another customer's order |
| `503` | `service-unavailable` | The database is down (EC82) |

### 3.3 `POST /api/v1/orders/{orderId}/payment-attempts`

The Pay request (DEC-004 rules 14, 15, 20, 22). Flows: [`flows.md`, 2–4](flows.md#2-pay-success).

```http
POST /api/v1/orders/0193b0f2-7c1e-7a3b-9f0e-5d2c8a1b4e6f/payment-attempts
Idempotency-Key: 4b8e1d22-9c0a-4f6e-b3d1-0e7a5c9f2b18
X-Customer-Id: 0193a7e2-1b4c-7d5e-8f60-718293a4b5c6
Content-Type: application/json

{ "paymentToken": "pm_card_visa" }
```

`paymentToken` is a Stripe confirmation token (`ctoken_…`) or a test PaymentMethod (`pm_…`). It is used once for the confirm and is never stored or logged (DEC-004 rule 22). The amount comes from the order, never from the request (M6).

**The status tells what happened to the money. The body always shows the order (A8).**

```mermaid
flowchart TD
    P["Pay"] --> C1{"1. token format ok?<br/>(before the lock)"}
    C1 -->|"no"| R400["400 invalid-request"]
    C1 -->|"yes: take the order lock"| C2{"2. same Pay key as<br/>the order's attempt?"}
    C2 -->|"yes"| REPLAY["answer from the attempt<br/>(C8a) + Idempotency-Replayed"]
    C2 -->|"no"| C3{"3. order<br/>AWAITING_PAYMENT?"}
    C3 -->|"no: CANCELLED<br/>(RESERVATION_EXPIRED)"| R409a["409 reservation-expired"]
    C3 -->|"no: any other state"| R409b["409 order-not-payable"]
    C3 -->|"yes"| C4{"4. clock before<br/>expiresAt?"}
    C4 -->|"no"| R409a
    C4 -->|"yes"| C5{"5. order has<br/>an attempt?"}
    C5 -->|"yes (another key)"| R409c["409 payment-already-attempted"]
    C5 -->|"no"| ATT["attempt CREATED → provider"]
    ATT --> OUT{"Outcome"}
    REPLAY --> OUT
    OUT -->|"charged, CONFIRMED"| R201["201 + Location + Order"]
    OUT -->|"not known yet"| R202["202 + Order"]
    OUT -->|"declined"| R402a["402 payment-declined<br/>reason + order"]
    OUT -->|"never charged"| R402b["402 payment-not-completed<br/>order"]
    OUT -->|"cancelled, card not declined"| R200["200 + Order"]
```

**The check order (A23).** The first match answers.

1. Token format, before the lock → `400`.
2. The same Pay key as the order's attempt → the replay answer (C8a). No other check runs.
3. The order is not `AWAITING_PAYMENT` → `409 reservation-expired` if it is `CANCELLED (RESERVATION_EXPIRED)`, else `409 order-not-payable` (C8).
4. The clock is at or past `expiresAt` → `409 reservation-expired` (EC11).
5. The order has an attempt → `409 payment-already-attempted` (EC13).

Two worked examples:

- **The replay comes first.** The card is charged at 10:09:58. The save fails, and the shopper gets `503`. The UI retries with the same key at 10:10:03, after `expiresAt`. Check 2 answers from the attempt: `201`, or `202` while `recover` settles it. If the clock were checked first, a charged shopper would read "reservation expired".
- **The expiry job wins the lock (F18 (b), EC34).** The job cancels the order at 10:10:00 (`RESERVATION_EXPIRED`). The Pay request then takes the lock with a new key. Check 3 answers `409 reservation-expired`, not `order-not-payable`, because the cause is the expiry. The UI shows the same "Your reservation expired" text in both race orders.
- **The status comes before the clock.** Asha pays at 10:02, and the order is `CONFIRMED`. At 10:15 another tab sends Pay with a new key. Check 3 answers `409 order-not-payable`. If the clock were checked first, every new-key Pay on a confirmed order would answer "reservation expired", because a confirmed order is past its `expiresAt` for good. That would be false, and it would break C8.

| Status | Problem type | What happened to the money | Order after the request | Cases |
| --- | --- | --- | --- | --- |
| `201` | — | Charged | `CONFIRMED`. `Location: /api/v1/orders/{orderId}` | EC19 (after recovery), EC26, EC49 |
| `202` | — | Not known yet | `AWAITING_PAYMENT` or `PAYMENT_UNKNOWN` with a live attempt | EC18–EC21, EC27, EC31, EC87; a rejected token whose PaymentIntent cancel failed (EC15); C14 when its cancel fails |
| `402` | `payment-declined` | Not charged: the card was declined | `CANCELLED (PAYMENT_DECLINED)`; `CANCELLED (CUSTOMER_CANCELLED)` when a cancel request came first (C2); or still `AWAITING_PAYMENT` when the PaymentIntent cancel failed (C1) | EC16, EC17, EC44 |
| `402` | `payment-not-completed` | Not charged: the payment never went through | `CANCELLED (PAYMENT_NOT_COMPLETED)` | EC15, EC27a, EC32a |
| `200` | — | Card not declined: not charged because a cancel request came first, or charged and refunded | Not charged: `CANCELLED (CUSTOMER_CANCELLED)` (C14). Refunded: `CANCELLED` with `CUSTOMER_CANCELLED`, `STOCK_UNAVAILABLE`, or any reason for a late success (EC50) | C14 (EC36a), EC50, EC51 |
| `400` | `invalid-request` | Nothing happened | unchanged | EC14; missing key |
| `404` | `order-not-found` | Nothing happened | — | Unknown order, or another customer's |
| `409` | `reservation-expired` | Nothing happened; no attempt, no provider call | unchanged | EC11, EC34 (checks 3 and 4) |
| `409` | `order-not-payable` | Nothing happened | unchanged | EC12 (new key; any state except `CANCELLED (RESERVATION_EXPIRED)`) |
| `409` | `payment-already-attempted` | Nothing happened | unchanged | EC13, C8 (new key) |
| `503` | `service-unavailable` | Depends on the step; never a double charge | — | EC79–EC81, EC87 |

**Same-key replays (C8a).** A replay never calls the provider. It answers with the same table, from the current attempt and order, and adds `Idempotency-Replayed: true`. `CREATED` or `UNKNOWN` → `202`; `DECLINED` → `402 payment-declined`; `NOT_CHARGED` → `402 payment-not-completed` or `200` (`CUSTOMER_CANCELLED`); `SUCCEEDED` → `201`, or `200` with the refund. The token in a repeated request is ignored: after a reload, Stripe.js makes a new `ctoken_` for the same payment (Q10).

**Decline reasons (A9).** The `402 payment-declined` problem carries our own `reason`, never Stripe's raw `decline_code`:

| Stripe `decline_code` | `reason` | UI text (owned by the UI) |
| --- | --- | --- |
| `insufficient_funds` | `INSUFFICIENT_FUNDS` | "Your card does not have enough funds." |
| `expired_card` | `CARD_EXPIRED` | "Your card has expired." |
| `incorrect_cvc`, `incorrect_number` | `CARD_DETAILS_INCORRECT` | "Some card details are not correct." |
| `processing_error` | `PROCESSING_ERROR` | "We could not process your payment." |
| `fraudulent`, `stolen_card`, `lost_card`, `generic_decline`, any other | `CARD_DECLINED` | "Your card was declined." |

Every text continues: "You were not charged. Place the order again to try once more." Fraud codes fold into `CARD_DECLINED`, as [Stripe advises](https://docs.stripe.com/declines/codes), so that a card thief does not learn which cards are flagged. The raw code is kept on the attempt, logged, and shown in `/dev/orders/{orderId}`. A second provider maps its codes onto the same five reasons.

```json
{
  "type": "urn:commerce:problem:payment-declined",
  "title": "Payment declined",
  "status": 402,
  "code": "PAYMENT_DECLINED",
  "reason": "PROCESSING_ERROR",
  "order": { "orderId": "0193b0f2-…", "status": "CANCELLED", "cancelReason": "PAYMENT_DECLINED", "…": "…" }
}
```

The `order` member holds the full `Order` shape (RFC 9457 extension member), so the UI renders the order page from one reply.

### 3.4 `POST /api/v1/orders/{orderId}/cancellation`

The customer cancel (DEC-004 rule 16, C2, C10, C14). No body, no key: a repeat changes nothing. Flow: [`flows.md`, 8](flows.md#8-customer-cancel).

| Status | Problem type | When | Body |
| --- | --- | --- | --- |
| `200` | — | No live attempt: cancelled now, stock released (EC42) | Order `CANCELLED (CUSTOMER_CANCELLED)` |
| `200` | — | Already `CANCELLED`, for any reason (EC47). The original reason stays | Order |
| `202` | — | A live attempt: `cancel_requested_at` is set, the money settles first (EC36, EC43, EC44, EC48). A repeat gets `202` again; the first time stays (EC46) | Order, `cancelRequested: true` |
| `404` | `order-not-found` | Unknown order, or another customer's | — |
| `409` | `order-not-cancellable` | `CONFIRMED` (EC45). Cancel after confirmation is I3 | — |
| `503` | `service-unavailable` | The database is down (EC82) | `Retry-After: 5` |

Example: Asha's order expired, but an old tab still shows **Cancel**. She clicks it and gets `200` with "Cancelled: time ran out". The reply is true, and her goal is met; a `409` would show an error for something that is already done.

### 3.5 `GET /api/v1/orders`

The customer's order history, newest first ([2.6](#26-pages)). Each row is an `OrderSummary`: a summary plus up to three preview lines (A12). The full lines come only from `GET /api/v1/orders/{orderId}`, when the shopper opens one order. The UI never calls it once per row (that would be 21 HTTP calls for one page: the N+1 problem).

```json
{
  "items": [
    {
      "orderId": "0193b0f2-7c1e-7a3b-9f0e-5d2c8a1b4e6f",
      "orderNumber": "ORD-2612-7KQ3M9",
      "status": "CONFIRMED",
      "cancelReason": null,
      "createdAt": "2026-12-11T10:00:00Z",
      "total": { "amountMinor": 149700, "currency": "INR" },
      "itemCount": 3,
      "lineCount": 2,
      "previewLines": [
        { "sku": "MUG-01", "name": "Blue mug", "quantity": 2 },
        { "sku": "TEE-02", "name": "Red tee", "quantity": 1 }
      ],
      "refundStatus": null
    }
  ],
  "hasMore": false,
  "nextAfter": null
}
```

| Field | Meaning |
| --- | --- |
| `itemCount` | Units in the order (2 mugs + 1 tee = 3) |
| `lineCount` | Lines in the order. The UI shows "+N more" as `lineCount − previewLines.length` |
| `previewLines` | The first three lines in SKU order, with the names stored at checkout. One batch query loads them for the whole page |
| `refundStatus` | The status of the order's newest refund, or `null` |

Statuses: `200`, `400` (bad `after`, `limit` or customer), `503`.

### 3.6 Notifications

`GET /api/v1/notifications?after=&limit=` → `200`:

```json
{
  "unreadCount": 1,
  "items": [
    { "notificationId": "0193b0f3-…", "type": "ORDER_CONFIRMED",
      "orderId": "0193b0f2-…", "orderNumber": "ORD-2612-7KQ3M9",
      "createdAt": "2026-12-11T10:01:12Z", "readAt": null }
  ],
  "hasMore": false,
  "nextAfter": null
}
```

`orderNumber` is stored on the notification row when the confirm transaction (T4) writes it (A22). The read uses one query on the `notification` schema and never reads `ordering`. The order number never changes after checkout, so the stored copy cannot go stale. In I3, an "order confirmed" event can carry the same value to a separate notification service (event-carried state transfer), and the consumer then needs no call back to `ordering`.

`POST /api/v1/notifications/{notificationId}/read` → `204`. A repeat keeps the first `readAt` and returns `204` again. Another customer's notification → `404 notification-not-found`. There is no "mark all read" in I1. `type` has two values: `ORDER_CONFIRMED`, and `ORDER_STOCK_UNAVAILABLE` for a customer who paid but whose stock is gone (F30, L12). The second one means: "This item is no longer available. We are refunding your payment." The UI owns the words. No other cancelled order gets a notification.

### 3.7 `POST /webhooks/stripe`

The doorbell (DEC-005, C6, C11). Stripe or stripe-mock calls it. Flow: [`flows.md`, 6](flows.md#6-webhook-doorbell).

| Status | Problem type | When |
| --- | --- | --- |
| `200` | — | The signature is valid, and the event is stored. Also a duplicate (W2), an unknown order (C11, `WARN` + counter) or an unused type (C11, `DEBUG`). Empty body |
| `400` | `webhook-signature-invalid` | `Stripe-Signature` missing, wrong, or older than 5 minutes (EC64). Nothing is stored |
| `413` | `request-too-large` | Body above 256 KiB |
| `503` | `service-unavailable` | The database is down after the signature check (EC83). Stripe retries |

Any non-`2xx` makes Stripe retry for about 3 days. So every verified event gets `200`, even when we ignore it, and only a bad signature or a temporary failure gets something else.

**The raw-body rule.** Stripe signs the **exact bytes** of the body: `v1 = HMAC-SHA256(secret, t + "." + rawBody)`. The endpoint must verify those bytes **before** any JSON parsing:

```java
@PostMapping(path = "/webhooks/stripe", consumes = MediaType.APPLICATION_JSON_VALUE)
ResponseEntity<Void> receive(@RequestBody byte[] rawBody,
                             @RequestHeader("Stripe-Signature") String signature) {
    String payload = new String(rawBody, StandardCharsets.UTF_8);
    Event event = Webhook.constructEvent(payload, signature, signingSecret);   // verify, then parse
```

- Do **not** bind the body to a DTO or a `Map`. Spring's message converter (Jackson) would read the stream once and keep only the object. Writing it back as JSON gives different bytes (whitespace, key order, Unicode escapes, dropped unknown fields), and **every** signature fails.
- Nothing on the path may change the body: no body-rewriting filter, and in I4 no gateway filter that touches JSON. A filter that only reads a copy (`ContentCachingRequestWrapper`) is fine.
- **Guard test:** a fixture with pretty-printed JSON and a non-ASCII character (`"Zoë"`), signed over its file bytes and sent as those bytes. It fails if anything re-serialises the body.
- Full explanation: [discussion record, A15](discussion-records/2026-12-11-com-105-api-design.md#a15-the-webhook-raw-body-trap). References: [Stripe: verify signatures](https://docs.stripe.com/webhooks#verify-events), [Stripe: signature errors](https://docs.stripe.com/webhooks/signature).

### 3.8 Dev endpoints

All are in [`order-processing-dev-v1.yaml`](../../../contracts/openapi/order-processing-dev-v1.yaml). They are active only in the `dev-ui` profile, which binds `127.0.0.1`. A startup check refuses the profile in production (B3, EC77). They take no `X-Customer-Id`.

| Endpoint | Reply | Slice | Notes |
| --- | --- | --- | --- |
| `GET /dev/products` | `200 [{sku, name, unitPrice, available}]` | S2 | Dev catalog with advisory availability (DEC-002 rule 7). Every seeded row ([`lld.md`, 15](lld.md#15-local-stack-and-scripts)) |
| `GET /dev/customers` | `200 [{customerId, name}]` | S2 | Dev customer directory. Every seeded row |
| `GET /dev/stock` | `200 [{sku, onHand, reserved, available}]` | S2 | Stock counters |
| `GET /dev/orders/{orderId}` | `200 {order, attempts, refunds, journal}` | S4 | Attempt status, `live`, `intentClosed`, raw `declineCode`, `createRefusedCode`, provider IDs; refunds with provider IDs; the stripe-mock journal for the order. The label is the order ID |
| `POST /dev/orders/{orderId}/faults` | `204` | S10 | Body `{operation, action, times}`; `times` is 1 or more with no upper limit, as in stripe-mock (F12 needs 20). The service adds the order ID as the scenario label and forwards the rule to stripe-mock `POST /_control/faults`. The browser never calls stripe-mock |
| `POST /dev/orders/{orderId}/expiry` | `204`, `409 expiry-change-not-allowed` | S5 | Body `{expiresInSeconds}` (1–600; 600 is the TTL). It only shortens a hold. `409` when the order is not `AWAITING_PAYMENT`, has a live attempt (EC76), or the new `expiresAt` would be later than the current one (DEC-004 rule 12) |
| `POST /dev/fault-points/{name}/arm` | `204`, `404 fault-point-not-found` | S10 | `name` is an `enum` of the four names in [`fault-testing.md`, section 5](fault-testing.md#fault-point-names). Needs `dev-ui` **and** `fault-injection`. Arms the point once; in the demo it calls `Runtime.halt` |
| `POST /dev/recovery-runs` | `200 {claimed, settled}` | S5 | Runs `recoveryJob.runOnce()` now, with the same lease and grace rules. Postman uses it instead of waiting for the 30-second schedule (fault guide 8.1) |

Both `faults` and `journal` work per order: the scenario label is the order ID (L13 in [`lld.md`](lld.md#132-the-scenario-label-is-the-order-id)).

A path ID that is not a UUID, or a bad body, gets `400 invalid-request`, as on the shopper endpoints.

## 4. Status code glossary

| Status | General meaning | In this API |
| --- | --- | --- |
| `200 OK` | It worked; the body is the result | Reads; cancel finished or already cancelled; Pay ended in another cancelled outcome; webhook stored |
| `201 Created` | A new resource exists | Checkout created an order; Pay charged and confirmed. Both send `Location` |
| `202 Accepted` | Accepted, but the result is not final; ask again later | Pay result not known yet; cancel waits for the money. Nothing new is promised |
| `204 No Content` | It worked; nothing to return | Mark as read; dev actions |
| `400 Bad Request` | The request is malformed | `invalid-request` (violations); `webhook-signature-invalid` |
| `402 Payment Required` | The payment did not go through | `payment-declined`, `payment-not-completed`. No money moved |
| `404 Not Found` | No such resource **for this caller** | An unknown order or notification, or another customer's |
| `409 Conflict` | The request clashes with the current state | Stock, price, expiry, not payable, already attempted, not cancellable, key in progress |
| `413 Content Too Large` | The body is too big | Above 16 KiB (shopper) or 256 KiB (webhook) |
| `415 Unsupported Media Type` | The body is not JSON | — |
| `422 Unprocessable Content` | This request can never be processed as sent | Only: a checkout key reused with a different body |
| `500 Internal Server Error` | A defect | Not final for the checkout key: the UI keeps it |
| `503 Service Unavailable` | Temporary; try later | The database is down. Always with `Retry-After: 5` |

## 5. Problem type catalogue

Each type is `urn:commerce:problem:<type>`, and `code` is the same name in upper case with underscores. One `OrderingProblem` enum holds them (DEC-006); one `@RestControllerAdvice` maps them.

| Type | Status | Extra members | Section |
| --- | --- | --- | --- |
| `invalid-request` | 400 | `violations[{field, code}]` | 2.4 |
| `webhook-signature-invalid` | 400 | — | 3.7 |
| `payment-declined` | 402 | `reason`, `order` | 3.3 |
| `payment-not-completed` | 402 | `order` | 3.3 |
| `order-not-found` | 404 | — | 3.2 |
| `notification-not-found` | 404 | — | 3.6 |
| `insufficient-stock` | 409 | `rejectedSku` | 3.1 |
| `price-changed` | 409 | `expectedTotal`, `currentTotal`, `lines` | 3.1 |
| `idempotency-key-in-progress` | 409 | header `Retry-After: 1` | 2.3 |
| `reservation-expired` | 409 | — | 3.3 |
| `order-not-payable` | 409 | — | 3.3 |
| `payment-already-attempted` | 409 | — | 3.3 |
| `order-not-cancellable` | 409 | — | 3.4 |
| `request-too-large` | 413 | — | 2.9 |
| `unsupported-media-type` | 415 | — | 2.9 |
| `idempotency-key-reused-with-different-request` | 422 | — | 2.3 |
| `internal-error` | 500 | — | 3.1 |
| `service-unavailable` | 503 | header `Retry-After: 5` | 2.7 |
| `expiry-change-not-allowed` | 409 | — | 3.8 (dev) |
| `fault-point-not-found` | 404 | — | 3.8 (dev) |

## 6. Choices made in COM-105

The product owner confirmed every choice on 2026-12-11, in a grilling session. Options, worked examples and references: [COM-105 discussion record](discussion-records/2026-12-11-com-105-api-design.md).

| # | Choice |
| --- | --- |
| A1 | Three areas: `/api/v1` (shopper), `/webhooks/stripe` (provider), `/dev` (dev only) |
| A2 | `409` for `insufficient-stock` **and** `price-changed`. Test: would the same request succeed if the state changed? |
| A3 | Keys in the `Idempotency-Key` header, 16–64 characters as the schema stores them, required on checkout and Pay; the UI uses `crypto.randomUUID()` |
| A4 | `409 idempotency-key-in-progress` + `Retry-After: 1`; `422 idempotency-key-reused-with-different-request` (IETF draft). `422` has no other use |
| A5 | A replay adds `Idempotency-Replayed: true`, also on same-key Pay answers. A checkout replay keeps its first status; a Pay replay takes its status from the current attempt and order (C8a) |
| A6 | `CustomerIdResolver`: `X-Customer-Id` in I1, the relayed bearer token in I4. Ownership is checked from I1; another customer's resource is `404` |
| A7 | One `Order` shape for every order reply; money `{amountMinor, currency}`; facts, not words; internals only in `/dev` |
| A8 | Pay: the status tells the money story. `201`, `202`, `402 payment-declined`, new `402 payment-not-completed`, `200` for other cancelled outcomes |
| A9 | Five decline `reason` values; fraud codes fold into `CARD_DECLINED`; raw codes only in logs, the attempt and `/dev` |
| A10 | `insufficient-stock` names one `rejectedSku`; `price-changed` sends both totals and current prices |
| A11 | Cancel: `200` cancelled now or already, `202` waiting, `409` once confirmed |
| A12 | History: keyset pages (catalog shape), newest first by UUIDv7; rows carry up to three `previewLines` |
| A13 | Notifications: per-item `readAt`, `POST …/read` → `204`, repeatable; no mark-all in I1 |
| A14 | One `400 invalid-request` with `violations`; limits in [2.9](#29-limits) |
| A15 | Webhook: `200` stored or ignored, `400` bad signature, `413`, `503`; verify the raw bytes before parsing |
| A16 | Dev endpoints in their own contract file; new `POST /dev/recovery-runs` |
| A17 | `503` + `Retry-After: 5`; the UI retries 3 times with the same key, with backoff and jitter |
| A18 | `Cache-Control: no-store`; no `ETag` in I1 |
| A19 | Request bodies as in [3.1](#31-post-apiv1checkouts) and [3.3](#33-post-apiv1ordersorderidpayment-attempts); `Location` on both `201`s; `urn:commerce:problem:<type>`; `INR` only |
| A20 | The whole contract is written now; slice cards and per-slice tags make it readable one slice at a time |
| A21 | `order_line.product_name` stores the name at checkout, from the same `ProductPricing` reply as the price. Order reads never call the catalog |
| A22 | `notification.order_number` stores the order number when T4 writes the notification. The notification read never reads `ordering` |
| A23 | One Pay check order: token, same-key replay, status (`CANCELLED (RESERVATION_EXPIRED)` → `reservation-expired`), clock, attempt ([3.3](#33-post-apiv1ordersorderidpayment-attempts)) |

**Amended by these choices:** DEC-004 rule 21 and HLD choice C12 (`422 price-changed` → `409`), DEC-006 (the final problem list), [`flows.md`, section 0](flows.md#0-http-statuses-used-in-the-flows) and the checkout flow, the Pay check order in `flows.md` section 2 (A23), HLD EC2, EC5, EC47, EC64, C9 and section 14, [`schema.md`](schema.md) (`order_line.product_name`, A21; `notification.order_number`, A22), F03 and F16 in [`fault-testing.md`](fault-testing.md), the webhook path in the HLD, `flows.md` and DEC-007, [`security-seams.md`](security-seams.md) and the [query register](database-query-register.md).

## 7. Open points

| Point | Owner |
| --- | --- |
| **Contract drift test.** Decided: API tests check real requests and replies against the YAML, and a second test compares the endpoint lists ([`lld.md`, 13.4](lld.md#134-the-contract-test), L15) | Built in S1 |
| **Catalog's idempotency rules.** Catalog replies `409` for a key reused with a different body and accepts keys up to 128 characters; order processing replies `422` (A4) and accepts up to 64, the length its schema stores. Align them in a later catalog ticket | Catalog backlog |
| **`400` on dev operations.** Done: the dev contract declares it | — |
| **Scenario label for one order.** Decided: the order ID (L13) | — |
| **Notifications for a cancelled or refunded order** (F30). Decided: only `ORDER_STOCK_UNAVAILABLE` (L12) | — |
| **E1 replies** (retry after a decline): a new key after a final non-success, an attempt limit and its problem type | E1 |
| **Conditional `GET` or Server-Sent Events** for polling | I5, only if polling load shows in the numbers |
