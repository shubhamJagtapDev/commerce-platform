# Discussion record: COM-105 API design

> **Ticket:** [COM-105](https://shubhamjagtap.atlassian.net/browse/COM-105) · **Map:** [COM-91](https://shubhamjagtap.atlassian.net/browse/COM-91)
> **Date:** 2026-12-11 · **Form:** grilling session in three rounds, then one question on how to write the contract
> **Result:** [`api.md`](../api.md), [`order-processing-v1.yaml`](../../../../contracts/openapi/order-processing-v1.yaml), [`order-processing-dev-v1.yaml`](../../../../contracts/openapi/order-processing-dev-v1.yaml)

This record keeps the options, worked examples and references behind each choice in [`api.md`, section 6](../api.md#6-choices-made-in-com-105). The product owner answered every question. Earlier decisions (HLD choices C1–C14, schema choices Q1–Q15) were inputs and were not reopened, except where a ticket asked for it (the `409` or `422` point).

## Contents

- [Inputs](#inputs)
- [The design tree](#the-design-tree)
- Round 1, foundations: [A1](#a1-path-layout) · [A2](#a2-409-or-422-for-stock-and-price) · [A3](#a3-how-keys-are-sent) · [A4](#a4-statuses-for-key-errors) · [A5](#a5-how-a-replay-is-marked) · [A6](#a6-customer-identity-and-why-a-header-is-not-proof)
- Round 2, shapes: [A7](#a7-the-order-view) · [A8](#a8-pay-replies) · [A9](#a9-decline-reasons) · [A10](#a10-checkout-error-bodies) · [A11](#a11-cancel-replies) · [A12](#a12-order-history-pages-and-preview-lines) · [A13](#a13-notification-read-state) · [A14](#a14-validation-and-limits)
- Round 3, edges: [A15](#a15-the-webhook-raw-body-trap) · [A16](#a16-dev-surfaces) · [A17](#a17-database-down) · [A18](#a18-why-no-etag-in-i1) · [A19](#a19-bodies-location-and-problem-types)
- [A20: how to write the contract](#a20-how-to-write-the-contract)
- [A21: the product name on the order line](#a21-the-product-name-on-the-order-line)
- [PR #21 review: limits checked against their sources](#pr-21-review-limits-checked-against-their-sources)
- [PR #21 second review: consistency across documents](#pr-21-second-review-consistency-across-documents)
- [A22: the order number on the notification](#a22-the-order-number-on-the-notification)
- [A23: the Pay check order](#a23-the-pay-check-order)
- [Documents amended](#documents-amended)
- [Checks](#checks)

## Inputs

- The ticket's open point: `409` or `422` for insufficient stock, and whether `422` stays for a changed price.
- Ticket comment (2026-12-07, from COM-100): final paths and fields for reads and dev endpoints; history pages; notification read-state; shopper words for `processing_error`; the new values `PAYMENT_NOT_COMPLETED`, `STOCK_UNAVAILABLE`, `NOT_CHARGED`.
- Ticket comment (2026-12-09, from COM-103): how the checkout key is sent; its client lifecycle; replay replies; whether the Pay key has the same lifecycle.
- [`hld.md`, section 14](../hld.md#14-what-later-documents-decide) and [`schema.md`, section 11](../schema.md#11-open-points): what COM-105 must decide.
- Repository facts: catalog uses `/api/v1`, `Idempotency-Key` with the pattern `^[A-Za-z0-9_-]{16,128}$`, `Idempotency-Replayed: true`, keyset pages `{items, hasMore, nextAfter}`, `urn:commerce:problem:<code>`, and one `409` for both key errors. The gateway already relays the customer's bearer token to catalog (`GatewayRequestPolicy`), and catalog checks it as an OAuth2 resource server.

## The design tree

```text
COM-105 API design
├─ Round 1: foundations ── A1 paths · A2 409/422 · A3 key transport · A4 key errors · A5 replay marker · A6 identity
├─ Round 2: shapes ─────── A7 order view · A8 Pay replies · A9 decline reasons · A10 checkout errors
│                          A11 cancel · A12 history (+ preview follow-up) · A13 notifications · A14 validation
├─ Round 3: edges ──────── A15 webhook · A16 dev surfaces · A17 database down · A18 caching · A19 bodies and URIs
├─ A20 how to write the contract (whole now, or per slice)
├─ A21 product name snapshot (raised by a side agent after the files were written)
└─ PR #21 second review: A22 order number snapshot · A23 Pay check order
```

Each round asked only questions whose prerequisites were settled. For example, A12 (history paths) waited for A6, because `?customerId=` would disappear if identity moved to a header.

## Round 1: foundations

### A1. Path layout

**Question.** Where does each endpoint live? The drafts used bare paths (`POST /checkouts`), and the webhook was `/webhooks/payment-provider`.

**Answer.** Three areas, three trust levels: `/api/v1/**` (shopper), `POST /webhooks/stripe` (provider), `/dev/**` (dev only, including the dev catalog and dev customers).

**Why.** `/api/v1` matches catalog and identity-access, so the I6 gateway route has the same style, and a breaking change can ship as `v2` next to `v1`. The webhook body and `Stripe-Signature` are Stripe's format, so a second provider needs its own parser, secret and path; the port inside the service stays neutral. Products and customers are stand-ins, so they live under `/dev` and disappear with it. A reviewer sees the trust level from the path, and a security rule can match on the prefix.

References: [Microsoft REST API guidelines: versioning](https://github.com/microsoft/api-guidelines/blob/vNext/azure/Guidelines.md#api-versioning) · [Zalando RESTful API guidelines](https://opensource.zalando.com/restful-api-guidelines/)

### A2. `409` or `422` for stock and price

**Question.** The ticket's open point. The product owner leaned to `409` for insufficient stock; `422 price-changed` was in several documents.

**Options.** (a) Stock `409`, price `422`. (b) Both `422`. (c) Both `409`, and `422` only for a reused key.

**Answer.** (c).

**The test.** "Would the exact same request succeed later if the server state changed?" Yes → `409`. No → `422` (or `400` when it is malformed).

**Worked example: the last mug.** `MUG-01` has one unit. Asha checks out at 10:00:00 (`201`). Ben sends the same request at 10:00:01 and gets `409 insufficient-stock`. At 10:10:01 Asha's hold has expired, and Ben's **same bytes** succeed. The request never changed; the state did. A changed price is the same: if the price goes back, the same request succeeds. It is optimistic concurrency, the same idea as an `ETag` mismatch, carried in the body.

**What the UI does.** It branches on the problem `type`, not on the status: `409` has seven meanings in this API (`insufficient-stock` → new key; `idempotency-key-in-progress` → same key). RFC 9457 makes `type` the field for client logic.

**Cost.** DEC-004 rule 21, HLD C12 and EC2, and `flows.md` changed from `422` to `409`. The UI logic does not change.

References: [RFC 9110 §15.5.10 (409)](https://www.rfc-editor.org/rfc/rfc9110#name-409-conflict) · [§15.5.21 (422)](https://www.rfc-editor.org/rfc/rfc9110#name-422-unprocessable-content) · [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) · [Optimistic offline lock (Fowler)](https://martinfowler.com/eaaCatalog/optimisticOfflineLock.html)

### A3. How keys are sent

**Answer.** An `Idempotency-Key` header, 16–64 characters (`^[A-Za-z0-9_-]{16,64}$`, the length the schema stores; corrected after the PR #21 review), required on checkout and Pay, `400` when missing. The UI makes keys with `crypto.randomUUID()`. Cancel takes no key (C10). The Pay key has the same transport and the C12b lifecycle (once per order, never replaced in the I1 core).

**Why a header.** The key describes the **request** ("this is the same click"), not the **purchase**. The server hashes the checkout body to detect a reused key (O2); with the key in the body, the hash would need a special case. Stripe, catalog and the IETF draft use a header. A v4 UUID is right for a client key: it only needs to be unique and hard to guess. The UUIDv7 rule is for IDs that the server stores and sorts.

References: [IETF draft: Idempotency-Key header](https://datatracker.ietf.org/doc/draft-ietf-httpapi-idempotency-key-header/) · [Stripe: idempotent requests](https://docs.stripe.com/api/idempotent_requests) · [Stripe blog: idempotency](https://stripe.com/blog/idempotency)

### A4. Statuses for key errors

| Case | IETF draft | Catalog | Answer |
| --- | --- | --- | --- |
| Key missing | `400` | `400` | `400` |
| Same key, first request still running | `409` | `409` | `409 idempotency-key-in-progress` + `Retry-After: 1` |
| Same key, different body | `422` | `409` | `422 idempotency-key-reused-with-different-request` |

**Why.** Tab A sends key `K1` with one mug; tab B sends `K1` with two mugs. Tab B fails **every time**, whatever the state, so A2's test gives `422`. "Still running" succeeds if you wait, so it is `409`, and `Retry-After: 1` matches the claim's `lock_timeout` of about 2 s. Catalog differs; aligning it is a later catalog ticket ([`api.md`, section 7](../api.md#7-open-points)).

References: [IETF draft, error scenarios](https://datatracker.ietf.org/doc/html/draft-ietf-httpapi-idempotency-key-header#name-error-scenarios) · [Brandur: Stripe-like idempotency keys in Postgres](https://brandur.org/idempotency-keys)

### A5. How a replay is marked

**Options.** (a) The same status + `Idempotency-Replayed: true`. (b) `200` instead of `201`. (c) No marker.

**Answer.** (a), also on every same-key Pay answer (C8a). Clarified in the second PR #21 review: a checkout replay keeps its first status; a Pay replay takes its status from the current attempt and order, so a first `202` can become `201`.

**Why.** The UI needs no new branch. A test can tell "one order + a replay" from "two new calls" without a second read. The Postman proof of "double-click → one order" becomes: two calls, one `orderId`, the header on the second. Catalog already does (a); Stripe sends `Idempotent-Replayed`.

### A6. Customer identity, and why a header is not proof

**Question.** I1 has no login. The drafts put `customerId` in the checkout body and in a query (`?customerId=`). I6 would then have to remove a body field and a query parameter, which is a breaking change.

**Answer.** One `CustomerIdResolver`. In I1 it reads `X-Customer-Id`; in I6 it verifies the bearer token that the gateway relays and reads the customer from it. Paths and bodies do not change. Ownership is checked from I1: every order and notification query is scoped to the customer, and another customer's resource is `404` (not `403`, so a caller cannot learn that it exists).

**The product owner's check.** "Is this because the gateway will relay the customer's token to the order service, as for catalog?" Yes. The browser holds only an opaque session cookie. identity-access (BFF and gateway) holds and refreshes the real tokens and relays `Authorization: Bearer …`. The order service verifies the token itself.

**Why a header is not proof** (the product owner asked). A header is text that the caller types; the server cannot tell who wrote it. `curl -H "X-Customer-Id: asha"` lets Ben read Asha's orders. A signed token is different: Keycloak signs it with a private key, and the service checks it with the public key (JWKS). Changing one character breaks the signature.

A common pattern is "the gateway checks the token, then sends `X-User-Id`". It is safe only while three network promises hold: nobody reaches the service except through the gateway (a debug port or `NodePort` breaks this); the gateway strips any client-sent `X-User-Id` (one new route that forgets the filter breaks this); no other internal caller is compromised. A signed token is a cryptographic promise that holds even when the network is wrong. This is zero trust, and it is why the coding standard says authorization is enforced at the owning boundary. Headers are fine for non-security data (`Accept`, `Idempotency-Key`, a trace ID). They are dangerous when the server decides **who you are** from them. `X-Forwarded-For` is another well-known example, often faked to get past IP rate limits.

In I1 the header is a deliberate seam, acceptable because I1 runs only locally with seeded customers. [`security-seams.md`](../security-seams.md) keeps it on I6's list.

References: [OWASP API1:2023 BOLA](https://owasp.org/API-Security/editions/2023/en/0xa1-broken-object-level-authorization/) · [NIST SP 800-207 Zero Trust](https://csrc.nist.gov/pubs/sp/800/207/final) · [OAuth 2.0 for browser-based apps (BFF)](https://datatracker.ietf.org/doc/draft-ietf-oauth-browser-based-apps/) · [Spring Security: resource server JWT](https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html) · [GitHub docs: 404 for private resources](https://docs.github.com/en/rest/using-the-rest-api/troubleshooting-the-rest-api#404-not-found-for-an-existing-resource)

## Round 2: shapes

### A7. The order view

**Answer.** One `Order` shape for every order reply (checkout, Pay, cancel, `GET`). Money is `{amountMinor, currency}`. The server sends facts (`status`, `cancelReason`, `cancelRequested`, `paymentInProgress`, `serverTime`); the UI chooses the words ("Cancelling…", "Checking payment"). Attempt internals appear only in `/dev`.

**Why.** One renderer in the UI, and O11 ("every reply is the true current state") becomes one DTO. Minor units avoid rounding errors (DEC-003); the object keeps amount and currency together. Catalog's decimal `Price` meets this shape only in the `ProductPricing` adapter. Text can change without a contract change.

References: [Fowler: Money](https://martinfowler.com/eaaCatalog/money.html) · [Stripe: minor units](https://docs.stripe.com/currencies#minor-units)

### A8. Pay replies

**Question.** C8a and C9 fixed which state each Pay answer reports. Open: the status for the cancelled outcomes.

**Answer.** The status tells what happened to the money; the body always shows the order. `201` charged; `202` not known yet; `402 payment-declined` and a new `402 payment-not-completed` (no money moved; the problem carries an `order` member); `200` + order for the other cancelled outcomes (`CUSTOMER_CANCELLED`, `STOCK_UNAVAILABLE`); `409` for expired, not payable, already attempted; `400` for a bad token format.

**Worked example.** A shopper reloads after 20 minutes, and Stripe rejects the old `ctoken_`. Nothing was charged; the order ends `PAYMENT_NOT_COMPLETED`. `402 payment-not-completed` says "your payment did not go through, you were not charged", and the UI shows the same payment-failed screen as for a decline. `200` would say "all fine" and hide the failure in the body.

References: [Stripe: errors and 402](https://docs.stripe.com/api/errors) · [RFC 9457 §3.2 extension members](https://www.rfc-editor.org/rfc/rfc9457#name-extension-members)

### A9. Decline reasons

**Question.** The shopper words for `processing_error` ("declined" is not exact).

**Answer.** The `402 payment-declined` problem carries our own `reason`: `INSUFFICIENT_FUNDS`, `CARD_EXPIRED`, `CARD_DETAILS_INCORRECT`, `PROCESSING_ERROR`, `CARD_DECLINED`. Fraud codes (`fraudulent`, `stolen_card`, `lost_card`) and any unmapped code fold into `CARD_DECLINED`. Raw codes stay in logs, on the attempt and in `/dev`. The UI owns the text; for `PROCESSING_ERROR` it is "We could not process your payment. You were not charged."

**Why.** Stripe advises not to reveal fraud signals, because they tell a card thief which cards are flagged. The coding standard forbids provider internals in error replies. A second provider maps onto the same five reasons.

Reference: [Stripe: decline codes](https://docs.stripe.com/declines/codes)

### A10. Checkout error bodies

**Answer.** `insufficient-stock` names one `rejectedSku`. `price-changed` carries `expectedTotal`, `currentTotal` and the current `lines[]`. Replays follow Q4b.

**Why one SKU.** T1 reserves in SKU order and stops at the first short line. Naming every short SKU would mean continuing to reserve after the failure, holding more row locks on hot SKUs (EC10) only to roll them back. The UI re-reads availability for the whole cart in any case.

### A11. Cancel replies

**Answer.** `200` when cancelled now or already cancelled (the original reason stays); `202` while the money settles, also on a repeat; `409 order-not-cancellable` once `CONFIRMED`.

**Worked example.** Asha's order expired, but an old tab shows **Cancel**. She clicks and gets `200` with "Cancelled: time ran out". The reply is true and her goal is met; a `409` would show an error for something already done.

### A12. Order history pages and preview lines

**Answer.** Keyset pages with catalog's shape (`?after=&limit=` → `{items, hasMore, nextAfter}`), newest first by the UUIDv7 `orderId`, `limit` 1–50 (default 20).

**Why keyset.** With `?page=3`, an order that arrives while the shopper pages shifts every row, so a page repeats a row, and deep pages are slow. UUIDv7 IDs sort by time, so `id < :after` means "older than", and the index `orders_customer_history` finds the spot directly.

**Follow-up from the product owner:** "Do we send the line items, or does the UI call `GET /orders/{id}` for each row?"

| Option | Row has | Cost |
| --- | --- | --- |
| A | Summary only | Weak: shoppers recognise an order by what is in it |
| **B (chosen)** | Summary + `previewLines` (at most 3) + `itemCount` + `lineCount` | Two queries per page: the orders, then **one** batch query for the lines of all orders on the page |
| C | All lines | Up to 20 × 50 = 1,000 lines per page; unbounded in practice |

The UI calls `GET /orders/{orderId}` only when the shopper opens one order. Calling it once per row would cost 21 HTTP calls for one page (the N+1 problem over the network).

References: [Use The Index, Luke: no offset](https://use-the-index-luke.com/no-offset) · [RFC 9562 UUIDv7](https://www.rfc-editor.org/rfc/rfc9562#name-uuid-version-7) · [N+1 query problem (Mihalcea)](https://vladmihalcea.com/n-plus-1-query-problem/)

### A13. Notification read-state

**Answer.** A per-item `readAt`; `POST /notifications/{id}/read` → `204`; a repeat keeps the first `readAt` (no key needed); `unreadCount` in the list; A12 paging; another customer's → `404`. No "mark all read" in I1: only "order confirmed" exists today. It is easy to add later.

### A14. Validation and limits

**Answer.** One `400 invalid-request` with `violations[{field, code}]`, catalog style; the rejected value is never repeated. Lines 1–50; quantity 1–99; the same SKU twice `DUPLICATE`; an unknown SKU or customer `UNKNOWN`; a bad token `INVALID`; unknown JSON fields refused; bodies above 16 KiB → `413`.

**Why an unknown SKU is `400`, not `404`.** `404` would say the URL `/checkouts` does not exist. The URL is fine; one value in the body points at nothing. The limits are generous for a shopper and small enough that one checkout cannot lock hundreds of stock rows.

## Round 3: edges

### A15. The webhook raw-body trap

**Answer.** `200` when stored or ignored (C11); `400 webhook-signature-invalid` for a missing, wrong or old signature; `503` when the database is down; `413` above 256 KiB. The signature is verified over the raw body before any JSON parsing.

**How the signature works.** Stripe and the service share a secret (`whsec_…`). Stripe sends `Stripe-Signature: t=…,v1=…` with `v1 = HMAC-SHA256(secret, t + "." + rawBody)` over the **exact bytes** of the body. The service computes the same value over the bytes it received. One different byte gives a completely different HMAC.

**The Spring trap** (new to the product owner). The natural controller binds the body to an object:

```java
@PostMapping("/webhooks/stripe")
ResponseEntity<Void> receive(@RequestBody StripeEventDto event,          // the trap
                             @RequestHeader("Stripe-Signature") String sig) {
    String payload = objectMapper.writeValueAsString(event);             // rebuild the body
    Webhook.constructEvent(payload, sig, secret);                        // always fails
```

```text
bytes from Stripe ──► HttpMessageConverter (Jackson) ──► StripeEventDto
 (pretty-printed)      reads the input stream ONCE        the original bytes are gone

StripeEventDto ──► writeValueAsString() ──► NEW bytes ≠ Stripe's bytes ──► HMAC mismatch
```

Before the method runs, Spring's message converter reads the request stream, which can be read only once, and keeps only the Java object. The JSON written back is equal in meaning but not in bytes:

| Stripe sent | Jackson writes | Cause |
| --- | --- | --- |
| Pretty-printed, newlines, 2-space indents | One compact line | Whitespace |
| `"name": "Zoë"` | `"name":"Zoë"`, or the reverse | Unicode escaping |
| 40 fields | The 6 fields in the DTO | Unknown fields dropped |
| `"amount": 49900` | `49900.0` with a `double` field | Number format |

So every webhook gets `400`, Stripe retries for about 3 days and can disable the endpoint, and the doorbell is silently broken (the job still settles orders, but slowly). A unit test that signs its own serialised JSON passes by accident; only real Stripe bytes expose the bug.

**The fix.** Bind `@RequestBody byte[]`, convert with an explicit UTF-8 charset, and call `Webhook.constructEvent` (verify, check the 5-minute tolerance, then parse). Nothing on the path may change the body: no body-rewriting filter, and in I6 no gateway filter that touches JSON. A filter that only reads a copy (`ContentCachingRequestWrapper`) is fine. The guard test sends a pretty-printed fixture with `"Zoë"`, signed over its file bytes.

References: [Stripe: verify signatures](https://docs.stripe.com/webhooks#verify-events) · [Stripe: signature errors](https://docs.stripe.com/webhooks/signature) · [Stripe: retries](https://docs.stripe.com/webhooks#retries) · [Spring MVC `@RequestBody`](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-controller/ann-methods/requestbody.html) · [RFC 2104 HMAC](https://www.rfc-editor.org/rfc/rfc2104)

### A16. Dev surfaces

**Answer.** A separate contract, `order-processing-dev-v1.yaml`, and a new `POST /dev/recovery-runs`.

**Why a separate file.** In one file, every reader of the real contract wades through fault buttons, and a contract diff flags each `/dev` change as an API change. Deleting the dev surface later means deleting one file.

**Why `recovery-runs`.** JUnit calls `recoveryJob.runOnce()` directly (fault guide 8.1, rule 1); Postman cannot. Without the endpoint, a Postman fault flow sleeps until the 30-second schedule comes round: slow and timing-dependent. The endpoint runs the same code with the same lease and grace rules; only the moment changes.

### A17. Database down

**Answer.** `503 service-unavailable` + `Retry-After: 5`. The UI retries up to 3 times with the same key (5 s, then 10 s, then 20 s, with jitter), then shows "Try again".

**Why.** A database restart or failover takes seconds; a shorter value only adds load while it recovers. The same key makes every retry safe. Backoff with jitter stops all open pages from retrying at the same moment (the thundering herd).

References: [AWS: exponential backoff and jitter](https://aws.amazon.com/blogs/architecture/exponential-backoff-and-jitter/) · [RFC 9110 Retry-After](https://www.rfc-editor.org/rfc/rfc9110#name-retry-after)

### A18. Why no `ETag` in I1

**Answer.** `Cache-Control: no-store` on every reply; no `ETag` in I1.

**What an `ETag` is** (expanded at the product owner's request). A version label on a reply. The client shows it back to ask "has it changed?":

```text
1st poll  GET /orders/0193…a1                        → 200  ETag: "v7"  + body
2nd poll  GET /orders/0193…a1  If-None-Match: "v7"   → 304 Not Modified (no body)
a refund changes the order → version v8
Nth poll  GET /orders/0193…a1  If-None-Match: "v7"   → 200  ETag: "v8"  + new body
```

| Use | Headers | Gives |
| --- | --- | --- |
| Conditional `GET` | `ETag` → `If-None-Match` → `304` | Skips an unchanged body |
| Optimistic locking | `ETag` → `If-Match` → `412` | Refuses a write when someone changed the resource since you read it |

**Why it does not pay off here.**

1. **It saves bytes, not work.** Over a 10-minute hold the page polls about 300 times. Every poll still reaches the server, and the server still reads the order to know whether `v7` is current. Only about 300 KiB of traffic is saved.
2. **A correct version is hard, and a wrong one is a bug.** The order view combines the order row, its lines and its refunds (in `payment`). A refund that moves to `SUCCEEDED` does not touch the order row. A version taken from the order row alone returns `304`, and the shopper sees "Refund pending" forever. A safe version spans modules, or is a hash of the whole body, which the server builds anyway.
3. **It conflicts with `no-store`.** With no stored copy, the browser has nothing to compare, so it never sends `If-None-Match`. It would need `private, no-cache` instead.

The write use (`If-Match`) is also not needed: commands are guarded by state rules, and the one "your view is stale" case (a changed price) is checked in the body. If polling load ever matters (I5), Server-Sent Events push the order when it changes, which removes the polls instead of making them cheaper.

References: [MDN: ETag](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/ETag) · [MDN: conditional requests](https://developer.mozilla.org/en-US/docs/Web/HTTP/Guides/Conditional_requests) · [RFC 9110 §13.1](https://www.rfc-editor.org/rfc/rfc9110#name-preconditions) · [MDN: Cache-Control no-store](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/Cache-Control#no-store) · [MDN: Server-Sent Events](https://developer.mozilla.org/en-US/docs/Web/API/Server-sent_events)

### A19. Bodies, `Location` and problem types

**Answer.** Checkout `{lines[{sku, quantity}], expectedTotal}`; Pay `{paymentToken}` (`ctoken_` or `pm_`, never stored or logged); cancel has no body. `Location: /api/v1/orders/{orderId}` on checkout `201` and Pay `201`. Problem types `urn:commerce:problem:<type>`, as in catalog. `INR` only.

## A20. How to write the contract

**Question** (from the product owner). Write the whole OpenAPI spec now, or grow it per slice, perhaps generated from springdoc annotations? A big spec at once is a lot to take in while implementing; a whole spec is easy to check against.

**Repository fact.** Catalog keeps a hand-written YAML, which the coding standard makes authoritative, and also has springdoc annotations for Swagger UI. No test compares the two: `scripts/verify-contracts.sh` checks only the file header.

| | A. Code-first (springdoc generates) | B. Whole spec now | C. Spec per slice |
| --- | --- | --- | --- |
| Design visible before code | No | Yes | One slice ahead |
| Matches the map destination ("nothing left to decide") | No | Yes | No |
| UI, Postman and a mock can start early | No | Yes | Partly |
| Easy to take in while building | Yes | No | Yes |
| Fits "the YAML is authoritative" | No | Yes | Yes |

**Answer.** B, with slice cards. The whole contract is decided and written now. `api.md` starts with one card per slice (endpoints, inputs, replies, tests), and every YAML operation is tagged by slice, so Swagger UI shows one slice at a time. A delivery ticket links one card, adds springdoc annotations for its endpoints (the AGENTS.md rule), and adds its operations to a contract drift test. The drift test tool is an open point for COM-106.

## A21. The product name on the order line

**Raised by** a side agent after the files were written. The first version filled `lines[].name` by asking `ProductPricing` at **read** time, because the schema stored no name on `order_line`.

**The problem.**

| Day | Catalog says | Old order showed (lookup at read time) |
| --- | --- | --- |
| 10 Dec | "Blue mug" | Blue mug |
| 20 Dec | renamed "Ocean mug 2.0" | Ocean mug 2.0: not what the customer bought |
| 05 Jan | `MUG-01` removed from sale | no name, or the read fails |

A rename is rare, but a product leaving the catalog is common. Names that were never stored cannot be recovered by a later migration.

**Answer.** Store the name at checkout: `order_line.product_name varchar(200) NOT NULL`, with a not-blank check. T1 takes it from the same `ProductPricing` reply as the price, so checkout makes no extra call. Reads use the stored name and never call the catalog, which removes a cross-module call from the order page and the history page. The name never comes from the client cart, for the same reason as the price (DEC-002 rule 6).

**The product owner's view.** This is deliberate denormalisation: without it, every read must call the catalog service. Large shops (Amazon, Flipkart) keep the name on a past order even when the product is no longer sold or is renamed; a renamed product acts as a new version, and only new orders show the new name. The catalog design under way keeps a withdrawn product readable but not sellable, and the cart checks whether a product is for sale. How the real catalog feeds `ProductPricing` later (it may act as a proxy) is still open for the product owner, and it does not change this column.

References: [Fowler: temporal property](https://martinfowler.com/eaaDev/TemporalProperty.html) · [Microsoft: denormalisation in data modelling](https://learn.microsoft.com/en-us/azure/cosmos-db/nosql/modeling-data#denormalization)

## PR #21 review: limits checked against their sources

The review found two limits that were taken from elsewhere without a check against this design's own sources. A full audit of every number in both contracts then found two more.

| # | Found by | Limit as written | Its source says | Fix |
| --- | --- | --- | --- | --- |
| 1 | Review | `Idempotency-Key` up to 128 characters, copied from catalog | `schema.md`: `checkout_key` and `pay_key` are `varchar(64)`, `CHECK (length BETWEEN 16 AND 64)`. A 65–128 character key would pass the contract and fail the insert | Pattern `^[A-Za-z0-9_-]{16,64}$`. The catalog follow-up now names both differences |
| 2 | Review | Dev fault rule `times` at most 10 | `fault-testing.md` F12: `retrieve → error 500`, 20 times; F08 (b): more times than the SDK retries. DEC-007: "`times` is 1 or more" | No upper limit, as in stripe-mock |
| 3 | Audit | `refunds` at most 1 per order; history row "the order's refund" | The schema has no "one refund per order" rule: partial refunds (I3) and the manual remedy for a `FAILED` refund can add more | No `maxItems`; `refundStatus` is the newest refund's status (query: `DISTINCT ON`, newest `created_at`) |
| 4 | Audit | Dev lists at most 100 rows | The seed data is map fog | Limit removed |

Checked and kept, with their source: `sku` ≤ 64 and `product_name` ≤ 200 (schema columns); `orderNumber` pattern (schema check); one attempt per order (`UNIQUE (order_id)`); lines 1–50 and quantity 1–99 (A14; scenarios use at most 2 units per line); `expiresInSeconds` ≤ 600 (it shortens a hold, and the TTL is 10 minutes); `paymentToken` ≤ 255 (Stripe's maximum object ID length). The `Stripe-Signature` length limit (1024) had no source and was removed; the 256 KiB body limit already bounds the request.

**Lesson for later tickets:** a limit in a contract comes from the schema, a decision or a scenario, and the contract says which one. A pattern from another service is a starting point, not a source.

## PR #21 second review: consistency across documents

An Opus sub-agent ran `/code-review` on the PR. It checked the PR against the coding standard and against every document the PR amends. The product owner chose option A: fix everything in this PR, also in `flows.md`, `hld.md` and `fault-testing.md`.

| # | Finding | Fix |
| --- | --- | --- |
| 1 | No single Pay check order. `flows.md` section 2 checked the status before the clock, so F18 (b) (the expiry job wins the lock) got `order-not-payable`, not the expected `reservation-expired`. The YAML did not say that a same-key replay comes first | A23 |
| 2 | A decline after a cancel request (C2, EC44) had no defined status: the `200` text claimed every `CUSTOMER_CANCELLED` outcome, and the `402` text left it out | `402 payment-declined` names `CANCELLED (CUSTOMER_CANCELLED)`. `200` means "card not declined": not charged (C14), or charged and refunded, also EC50 for any reason |
| 3 | `Notification.orderNumber` was required, but no query could fill it without a cross-schema read | A22 |
| 4 | `api.md` said a Pay replay keeps its first status; C8a computes it from the current state | `api.md` 2.3 and A5 corrected |
| 5 | The register had no rows for the dev products, customers, order view and expiry change; the dev stock row read one SKU; the order read did not say where `paymentInProgress` comes from | Rows added and corrected |
| 6 | The register said the order lock carries `customer_id`, but its SQL did not | Two rows: "Lock the order (shopper)", scoped, for T2 and cancel; "Lock the order (internal)" for T3, T4, `recover` and dev |
| 7 | The dev expiry change (1–600 s from now) could make a hold longer than the 10-minute TTL | It only shortens: a new `expiresAt` later than the current one gets `409 expiry-change-not-allowed` |
| 8 | F03, F16, EC47 and C9 still said "status from COM-105" | Each names its status |

Optional fixes taken: the Pay `200` text covers EC50; `Cache-Control: no-store` is declared on the `413`, `415` and `500` replies and on every dev reply; `DevRefund` shows `reason`, `failureReason` and `createRefusedCode` (F17, F34 (b)); the fault-point name is an `enum` of the four names in `fault-testing.md` section 5, so the `{1,64}` limit without a source is gone. The `orderNumber` pattern is also on `OrderSummary`.

Taken later, on the product owner's request (2026-12-12): every slice card has a **Common** row that lists the shared replies (`400`, `404`, `413`, `415`, `500`, `503`) exactly as the YAML declares them, and section 1 has a table that says when each one is sent and which shared code makes it. The S4 card now names the A23 check order and the Pay replay rule.

Not taken (optional): `400` on dev operations (now an open point for COM-106, with the drift test); a stated exception for the unbounded dev lists (the register rows say "dev only"); the "as in catalog" wording for `violations`.

## A22. The order number on the notification

**The problem.** The bell reply requires `orderNumber`, but `notification.notification` had no such column, and the application must not read across schemas (`schema.md`, section 3). The S8 builder had three bad choices: drop the field, join `ordering.orders`, or call `ordering` once per notification (N+1).

**Options.** (A) Store the number on the notification row at confirm. (B) A batch lookup through an `ordering` port, as for the refund status in the history.

| | A: snapshot | B: batch lookup |
| --- | --- | --- |
| Queries per page | 1 | 2 |
| Schema change | One column | None |
| Can the copy go stale? | No: the order number never changes after checkout | — |
| Module dependency | None new: T4 already writes the notification | New: `notification` reads `ordering`, while `ordering` already writes `notification`. A cycle |

**Answer.** A. T4 already holds the locked order, so it copies `order_number` into the row. The column has no format `CHECK`: `ordering` owns the format. This is the same idea as A21, and safer, because the value never changes.

**The product owner's view.** In I3 the system becomes event-driven, with Kafka as the broker. Ordering then stores an "order confirmed" event and publishes it, and a separate notification service consumes it. Writing the notification directly in T4 is the simpler way to make I1 work. A22 fits that future: the event carries the order number (event-carried state transfer), so the consumer never calls back to `ordering`. The event design itself is I3 work.

References: [microservices.io: database per service](https://microservices.io/patterns/data/database-per-service.html) · [Fowler: event-carried state transfer](https://martinfowler.com/articles/201701-event-driven.html)

## A23. The Pay check order

**The problem.** Two sources gave different results for one race. F18 (b): the expiry job cancels the order (`RESERVATION_EXPIRED`), then a Pay request takes the lock. `flows.md` checked the status first and answered `order-not-payable`; F18 (b) and the lock-order flow expect `reservation-expired`. Also, no source said that a same-key replay runs before the expiry check.

**Answer.** The first match answers:

1. Token format, before the lock → `400`.
2. The same Pay key as the order's attempt → the replay answer (C8a). No other check runs.
3. Not `AWAITING_PAYMENT` → `reservation-expired` for `CANCELLED (RESERVATION_EXPIRED)`, else `order-not-payable`.
4. Clock at or past `expiresAt` → `reservation-expired`.
5. An attempt exists → `payment-already-attempted`.

**Why.** Check 2 comes first: a shopper who was charged at 10:09:58, got `503`, and retries at 10:10:03 must learn about the charge, not read "reservation expired". Check 3 splits by cause, so the shopper sees the same "Your reservation expired" text whichever side of the race wins the lock. C8 stays true: once a payment has moved the order on, the status check answers `order-not-payable`. The order lock reads `cancel_reason` for check 3.

**Changed while writing, then accepted.** The order first shown to the product owner put the clock before the status: "clock past `expiresAt` or `CANCELLED (RESERVATION_EXPIRED)` → `reservation-expired`", then "other states → `order-not-payable`". While writing, one case broke it. Asha pays at 10:02 (`CONFIRMED`); at 10:15 another tab sends Pay with a new key. A confirmed order is past its `expiresAt` for good, so the clock-first order answers "reservation expired" to a shopper who paid. The status-first order answers `order-not-payable`, which is true and matches C8. A side agent flagged that the change was made without asking. The product owner reviewed it on 2026-12-12 and kept the status-first order: it gives the correct reply in every `RESERVATION_EXPIRED` case.

## Documents amended

| Document | Change |
| --- | --- |
| [DEC-004](../decisions/ORD-I1-DEC-004-checkout-reservation-and-states.md) rule 21 | `422 price-changed` → `409 price-changed` (A2) |
| [DEC-006](../decisions/ORD-I1-DEC-006-testing-observability-ids-errors.md) | The final problem type list; the UI's `503` retry rule |
| [DEC-007](../decisions/ORD-I1-DEC-007-stripe-mock.md) | Webhook path `POST /webhooks/stripe` |
| [`hld.md`](../hld.md) | EC2, EC5, EC47, EC64, C9, C12, the webhook path, section 14 (API done; drift test added to the LLD row) |
| [`flows.md`](../flows.md) | Section 0 final statuses; checkout flow; webhook path and `400`; the Pay check order (A23); EC47 `200` |
| [`fault-testing.md`](../fault-testing.md) | F03 `422`; F16 `400 webhook-signature-invalid` |
| [`schema.md`](../schema.md) | Section 11: the COM-105 point is done; `order_line.product_name` (A21); `notification.order_number` (A22) |
| [`security-seams.md`](../security-seams.md) | Final endpoint inventory; the `X-Customer-Id` seam; ownership in I1; new dev surfaces |
| [`database-query-register.md`](../database-query-register.md) | Ownership rule; resolve the customer; history preview and refund batches; unread count; the guarded mark-as-read; names stored on `order_line`, no catalog call on reads (A21); scoped shopper order lock; `order_number` on the notification (A22); dev endpoint rows |

Earlier discussion records are history and were not changed; where they say `422 price-changed`, this record supersedes them.

## Checks

| Check | Result |
| --- | --- |
| Both YAML files parse; every `$ref` resolves, also across the two files; every response has a description; every path parameter is declared; operation IDs are unique | Pass (local Ruby script) |
| `scripts/verify-contracts.sh` | Pass |
| The history preview query on PostgreSQL 18.4 (orders with 1, 3 and 5 lines) | Pass: at most 3 rows per order; `line_count` and `item_count` are the totals of the whole order |
| `order_line` with `product_name` on PostgreSQL 18.4: a blank or missing name is refused; the preview query returns the stored names | Pass |
| Redocly CLI 2.90.0 `lint` (recommended rules) on `order-processing-v1.yaml`, run by the product owner | Valid. 2 warnings, accepted: no `info.license` and a `localhost` server URL, the same as `catalog-v1.yaml` |
| PostgreSQL 18.4: the newest-refund query (one order with a `FAILED` then a `SUCCEEDED` refund, one with none) | Pass: `SUCCEEDED` for the first, no row (`null`) for the second |
| Redocly CLI `lint` on `order-processing-dev-v1.yaml`, run by the product owner | First run: 8 errors (`security-defined`) and 9 warnings. Fixed: explicit `security: []` on every dev operation, tag descriptions, and `503` on every dev operation. Accepted: `info-license`, and `operation-4xx-response` on the four operations that have no client error (three lists and `recovery-runs`) |
