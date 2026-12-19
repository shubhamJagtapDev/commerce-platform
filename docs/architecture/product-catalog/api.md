# Product Catalog — Maintainer API

> Base path: `/api/v1/catalog/maintenance`. Encode this contract in `contracts/openapi/catalog-v1.yaml` during implementation. Keep the existing probe unchanged.

## Endpoints

```mermaid
flowchart LR
    subgraph Read
        R1["GET /products"]
        R2["GET /products/{id}"]
        R3["GET /categories"]
        R4["GET /brands"]
    end
    subgraph Change["Change: Idempotency-Key required"]
        C1["POST /products"]
        C2["PUT /products/{id}/draft"]
        C3["POST /products/{id}/publish"]
        C4["POST /products/{id}/withdraw"]
        C5["POST /products/{id}/reactivate"]
        C6["POST /products/{id}/discard"]
        C7["POST /products/{id}/variants/{variantId}/withdraw"]
    end
```

| Endpoint | Body | Success | Allowed state |
|---|---|---|---|
| `POST /products` | `draft` | `201 Created` + `Location` | New |
| `PUT /products/{id}/draft` | `expectedVersion`, `draft` | `200 OK` | Any |
| `POST …/publish` | `expectedVersion` | `200 OK` | `DRAFT`, `PUBLISHED` |
| `POST …/withdraw` | `expectedVersion` | `200 OK` | `PUBLISHED` |
| `POST …/reactivate` | `expectedVersion` | `200 OK` | `WITHDRAWN` |
| `POST …/discard` | `expectedVersion` | `200 OK` | `DRAFT` |
| `POST …/variants/{variantId}/withdraw` | `expectedVersion` | `200 OK` | `PUBLISHED`, variant sellable |

## Request path

```mermaid
sequenceDiagram
    actor M as Maintainer
    participant G as Gateway
    participant C as Catalog
    M->>G: request + session
    G->>G: session, origin, CSRF, size, capacity
    G->>C: request + server-held token
    C->>C: token, active grant, request
    C-->>G: result
    G-->>M: result
```

The body never contains an owner, role, or grant.

## Draft

A draft can be incomplete. Supplied values must still be valid. `PUT` replaces the complete draft.

| Field | Draft | To publish |
|---|---|---|
| `name` | Optional, at most 200 characters | Required |
| `shortDescription` | Optional, at most 2,000 characters | Required |
| `brandId` | Optional, must exist | Required |
| `categoryId` | Required, main category or subcategory | Required |
| `imageUrls` | 0 to 10 unique HTTPS URLs, at most 2,048 characters each, without credentials or fragment | Optional |
| `longDescription` | JSON object or null, at most 32 KiB as stored | Optional |
| `optionNames` | 0 to 2 different names, at most 50 characters each | Same |
| `variants` | 1 to 100 | At least one sellable |

| Variant field | Rule |
|---|---|
| `variantId` | UUID from the client. Unique in the product |
| `optionValues` | One value for each option name. Unique in the draft |
| `sellable` | Intended offer state, not stock |
| `price` | Required if `sellable` at publish. `{ "amount": "800.00", "currency": "INR" }` |

`sellable` is required. An ID has the canonical 36-character form. Missing `imageUrls`, `optionNames`, or `optionValues` means an empty list. Variants are returned in ID order.

Text is trimmed and Unicode NFC. A supplied text is not blank. Lengths count characters after trimming. `amount` is a decimal string from `0.01` to `999999999.99` with at most two decimals. It has no leading zeros and is never rounded. Unknown fields are rejected, except in `longDescription`.

## Examples

**Create**

```http
POST /api/v1/catalog/maintenance/products
Idempotency-Key: 7f3c9a52-0d1e-4b6f-9c41-2a6f0e7b8d10
Content-Type: application/json

{
  "draft": {
    "name": "Cloud Runner",
    "shortDescription": "Everyday running shoe",
    "brandId": "6f6f1c1e-5a0b-4b57-9a77-0c8a4d1b2e01",
    "categoryId": "197f6853-810b-49a5-ad42-bd2379e7297e",
    "imageUrls": [],
    "longDescription": null,
    "optionNames": ["Size"],
    "variants": [
      {
        "variantId": "d0087074-1f29-4ca4-ac87-3582d1770765",
        "optionValues": ["M"],
        "sellable": true,
        "price": { "amount": "800.00", "currency": "INR" }
      }
    ]
  }
}
```

**Receipt: every change returns this shape**

```json
{
  "commandId": "cba700dd-579c-493d-8914-1f940a3411e2",
  "operation": "CREATE_DRAFT",
  "productId": "b375f54a-4e57-4d78-91e8-70c4ad604477",
  "variantId": null,
  "state": "DRAFT",
  "version": 0,
  "appliedAt": "2026-11-29T09:00:00Z"
}
```

`operation` is `CREATE_DRAFT`, `REPLACE_DRAFT`, `PUBLISH`, `WITHDRAW_PRODUCT`, `WITHDRAW_VARIANT`, `REACTIVATE`, or `DISCARD`. After discard, `state` is `DISCARDED`. A retry returns the same status and receipt with `Idempotency-Replayed: true`, even if the product changed later. Use GET for the current state.

**Publish**

```http
POST /api/v1/catalog/maintenance/products/b375f54a-4e57-4d78-91e8-70c4ad604477/publish
Idempotency-Key: 0f0b4d3e-1f6a-4c0e-8a55-9d3f5b7c1a22
Content-Type: application/json

{ "expectedVersion": 0 }
```

**Problem**

```json
{
  "type": "urn:commerce:problem:publication-incomplete",
  "title": "The draft is not complete",
  "status": 422,
  "code": "PUBLICATION_INCOMPLETE",
  "violations": [{ "field": "brandId", "code": "REQUIRED" }]
}
```

`violations` is present for `DRAFT_INVALID` and `PUBLICATION_INCOMPLETE`. `field` is a path inside the draft, for example `variants[0].price.amount`.

| Violation `code` | Meaning |
|---|---|
| `REQUIRED` | The value is missing |
| `BLANK` | The text is empty after trimming |
| `TOO_LONG` | Too many characters, or too many stored bytes |
| `TOO_MANY` | Too many list elements |
| `DUPLICATE` | An earlier element has this value |
| `INVALID` | Wrong format, or outside the range |
| `UNKNOWN` | No such category or brand |
| `COUNT_MISMATCH` | Not one option value for each option name |

**Replace a draft**

```http
PUT /api/v1/catalog/maintenance/products/b375f54a-4e57-4d78-91e8-70c4ad604477/draft
Idempotency-Key: 5b1f7c20-9a4e-4d83-9f0a-1c2d3e4f5a6b
Content-Type: application/json

{ "expectedVersion": 0, "draft": { "categoryId": "197f6853-810b-49a5-ad42-bd2379e7297e", "variants": [ { "variantId": "d0087074-1f29-4ca4-ac87-3582d1770765", "sellable": false } ] } }
```

A missing or negative `expectedVersion` returns `400`. A `409 VERSION_CONFLICT` problem has `currentVersion`:

```json
{
  "type": "urn:commerce:problem:version-conflict",
  "title": "Version conflict",
  "status": 409,
  "code": "VERSION_CONFLICT",
  "currentVersion": 1
}
```

**Publish a product or publish its changes**

`POST …/publish` with `{ "expectedVersion": 2 }` copies the complete draft to the public content in one commit. The receipt has `operation` `PUBLISH`, `state` `PUBLISHED`, and the next version. Images and a long description are optional. A draft needs these parts:

| Missing part | Violation `field` | `code` |
|---|---|---|
| Name, short description, or brand | `name`, `shortDescription`, `brandId` | `REQUIRED` |
| No sellable variant | `variants` | `REQUIRED` |
| Sellable variant without a price | `variants[0].price.amount` | `REQUIRED` |

A draft with missing parts returns `422 PUBLICATION_INCOMPLETE` with all violations and changes nothing. A withdrawn product returns `409 LIFECYCLE_CONFLICT`. A retry with the same key returns the stored receipt and publishes nothing twice. The checks run in the order of the check table below, then the state, then the completeness of the draft, then variant identity.

For a published product, publish replaces the public content and keeps `firstPublishedAt`. Omitted variants become unlisted and unsellable. A new ID can reuse their options. An existing ID, including an unlisted one, must keep its option names and values. A change returns `409 VARIANT_IDENTITY_CONFLICT` and leaves the previous public content intact.

**Withdraw a variant**

`POST …/variants/{variantId}/withdraw` with `{ "expectedVersion": 4 }` stops the sale of one public variant now. It does not publish the draft.

| Before | After, in one commit |
|---|---|
| Public variant `sellable` | `false`. The variant stays listed and keeps its price |
| Same variant in the draft | `sellable` `false`. A variant that the draft does not have is not added |
| Other draft edits | Unchanged and private |
| Product state | `PUBLISHED` if another public variant is sellable, otherwise `WITHDRAWN` |

The receipt has `operation` `WITHDRAW_VARIANT`, the `variantId`, the resulting `state`, and the next version. The checks run in the order of the check table below, then the state, then the variant:

| Failure | Response |
|---|---|
| Product is not `PUBLISHED` | `409 LIFECYCLE_CONFLICT` |
| No public variant has the ID. A variant only in the draft is not public | `404 VARIANT_NOT_FOUND` |
| Variant is not sellable, also after a publish removed it | `409 LIFECYCLE_CONFLICT` |

**Discard a draft**

`POST …/discard` with `{ "expectedVersion": 0 }` deletes a product that was never published, with its draft and draft variants. The command row stays. The receipt has `operation` `DISCARD`, `state` `DISCARDED`, and the next version. A later `GET` of the product returns `404 PRODUCT_NOT_FOUND`. A retry with the same key and the same bytes returns the same receipt with `Idempotency-Replayed: true`. A failure before the commit keeps the product and the draft. The checks run in the order of the check table below, then the state:

| Failure | Response |
|---|---|
| Product is `PUBLISHED` or `WITHDRAWN` | `409 LIFECYCLE_CONFLICT`. Nothing changes |

**Read one product**: `GET /products/{id}` returns the private draft and the public content from one snapshot.

```mermaid
flowchart LR
    G["GET /products/{id}"] --> D["draft: what the next publish would use"]
    G --> P["public: current or last public content"]
    P -. "copy old values, PUT draft" .-> D
```

```json
{
  "productId": "b375f54a-4e57-4d78-91e8-70c4ad604477",
  "state": "PUBLISHED",
  "version": 4,
  "firstPublishedAt": "2026-11-29T09:05:00Z",
  "draft": { "name": "Cloud 2" },
  "public": { "name": "Cloud" }
}
```

The example shows one field of each object.

| Product state | `draft` | `public` |
|---|---|---|
| `DRAFT` | Present | `null` |
| `PUBLISHED` | Present | Current public content |
| `WITHDRAWN` | Present | Last public content |

`public` has the draft fields plus `brandName`, with listed variants only. Remove `brandName` before `PUT /draft`. Only maintainers can use this endpoint.

**Lists**: `after` (last ID) and `limit`. Order is by ID.

| List | Limit | Returns |
|---|---|---|
| `GET /products?state=` | Default 20, maximum 50 | `productId`, `version`, `state`, draft `name` |
| `GET /categories` | Default 50, maximum 50 | `categoryId`, `parentId`, `name` |
| `GET /brands` | Default 50, maximum 50 | `brandId`, `name` |

`state` is required and is `DRAFT`, `PUBLISHED`, or `WITHDRAWN`.

Each list returns `items`, `hasMore`, and `nextAfter`. Every response has `Cache-Control: no-store`.

## Retry rules

```mermaid
sequenceDiagram
    actor M as Maintainer
    participant C as Catalog
    M->>C: publish, key K, version 0
    C-->>C: commit
    Note over M,C: response lost
    M->>C: publish, key K, version 0, same bytes
    C-->>M: same receipt, no second publish
```

- Use a new random key for each new command: 16 to 128 characters from `A-Z a-z 0-9 _ -`.
- A retry must use the same method, path, and body bytes. The request hash covers all three.
- The same key with another request returns `409 IDEMPOTENCY_CONFLICT`.
- Keys stay valid for 90 days. After that, the same key is a new command.
- The grant is checked again before a stored receipt is returned.
- A failed command stores no receipt.

## Status code glossary

```mermaid
flowchart TD
    A{Request readable?} -- no --> E400[400 Bad Request]
    A -- yes --> B{Who are you?}
    B -- unknown --> E401[401 Unauthorized]
    B -- known --> C{Allowed?}
    C -- no --> E403[403 Forbidden]
    C -- yes --> D{Resource exists?}
    D -- no --> E404[404 Not Found]
    D -- yes --> E{Fits the current state?}
    E -- no --> E409[409 Conflict]
    E -- yes --> F{Obeys the rules?}
    F -- no --> E422[422 Unprocessable Content]
    F -- yes --> OK[200 OK or 201 Created]
```

The diagram helps you choose a code. It does not define the order of checks.

Catalog checks a maintenance request in this order. The first failed check decides the response.

| Order | Check | Failure |
|---|---|---|
| 1 | Valid Catalog token | `401` |
| 2 | Active maintainer grant | `403`, also when the request is broken |
| 3 | Body is JSON and at most 256 KiB | `415`, `413` |
| 4 | Key, parameters, and JSON are readable | `400` |
| 5 | Key is not used by another request | `409` |
| 6 | Product exists | `404` |
| 7 | Version fits | `409` |
| 8 | Draft values obey the rules | `422` |

A caller without a grant therefore learns nothing about the request rules. The gateway checks its own size limit before Catalog, so it can return `413` first.

| Code and name | General meaning | Use it when you build an API | Catalog example and `code` |
|---|---|---|---|
| `200 OK` | Success | A read or change worked | Publish |
| `201 Created` | A new resource exists | A POST created something. Add `Location` | Create draft |
| `400 Bad Request` | The request format is not acceptable | Broken JSON, unknown field, missing header | `INVALID_REQUEST` |
| `401 Unauthorized` | "I do not know who you are" | Login is missing, invalid, or expired | `AUTHENTICATION_REQUIRED` |
| `403 Forbidden` | "I know you, but you may not do this" | Permission is missing | `FORBIDDEN` |
| `404 Not Found` | The resource does not exist | Unknown ID, or hide that it exists | `PRODUCT_NOT_FOUND`, `VARIANT_NOT_FOUND` |
| `409 Conflict` | The request conflicts with the current state | Old version, invalid state, duplicate | `VERSION_CONFLICT`, `LIFECYCLE_CONFLICT`, `IDEMPOTENCY_CONFLICT`, `VARIANT_IDENTITY_CONFLICT` |
| `413 Content Too Large` | The body is too large | Protect the server | Body over 256 KiB: `REQUEST_TOO_LARGE` |
| `415 Unsupported Media Type` | Wrong body format | Only certain formats are accepted | XML body: `UNSUPPORTED_MEDIA_TYPE` |
| `422 Unprocessable Content` | Readable, but a value breaks a rule | Business validation fails | `DRAFT_INVALID`, `PUBLICATION_INCOMPLETE` |
| `429 Too Many Requests` | Slow down | A rate or capacity limit is reached. Add `Retry-After` | `RATE_LIMITED` |
| `500 Internal Server Error` | An unexpected defect | Never on purpose. Do not expose details | `INTERNAL_ERROR` |
| `503 Service Unavailable` | Cannot answer now | A dependency is down or overloaded | `DEPENDENCY_UNAVAILABLE` |
| `504 Gateway Timeout` | The gateway stopped waiting | A backend is too slow | `GATEWAY_TIMEOUT` |

**First digit:** `2xx` success, `4xx` the client must change something, `5xx` the server has a problem.

**`400` or `422`?** Some APIs use `400` for both. This API separates a broken request from an invalid draft. A wrong JSON type, such as a number for `name`, and a repeated field are broken requests. A malformed ID or amount inside the draft is an invalid draft.

**After `503` or `504`,** the change may already be saved. Retry with the same key.

**After `409 VERSION_CONFLICT`,** read the product, decide again, and send a new key with the new version.

Problem types use `urn:commerce:problem:<code in lowercase with hyphens>`. Responses never repeat rejected values.

## Limits

Body 256 KiB, headers 16 KiB, and 20 concurrent requests for each gateway route. Per-maintainer rate limits are a later ticket.
