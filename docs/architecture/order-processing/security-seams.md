# Order processing: security seams register

Order processing runs without authentication or authorization until the
security iteration (I4). This register records each place where trust is
assumed today, so that I4 starts from a complete list.

Add a row in the same change that creates the seam. Do not remove a row
until I4 closes it; mark it closed and link the change.

## Endpoint inventory

Paths are final (COM-105, [`api.md`](api.md)). Every shopper endpoint gets the customer from one `CustomerIdResolver`. In I1 the resolver trusts the `X-Customer-Id` header; in I4 the gateway relays the customer's bearer token, and the resolver verifies it. Ownership is already checked in I1: every order and notification query is scoped to the resolved customer, and another customer's resource gets `404`. So I4 changes the source of the ID, not the checks.

| Endpoint | Caller | Trust assumed today | I4 must add | Status |
| --- | --- | --- | --- | --- |
| Every `/api/v1/**` endpoint | Shopper UI | The `X-Customer-Id` header is trusted as sent: anyone can type any customer's ID. The resolver only checks that the customer exists | The resolver verifies the relayed bearer token (JWKS) and reads the customer from it; the header is refused. The order service, not only the gateway, checks the token | Open |
| `POST /api/v1/checkouts` | Shopper UI | As above; the checkout key is scoped to the customer | Covered by the row above | Open |
| `POST /api/v1/orders/{orderId}/payment-attempts` | Shopper UI | As above; ownership checked (`404` for another customer's order) | Covered by the row above | Open |
| `POST /api/v1/orders/{orderId}/cancellation` | Shopper UI | As above; ownership checked | Decide whether an operator role may cancel | Open |
| `GET /api/v1/orders/{orderId}`, `GET /api/v1/orders` | Shopper UI | As above; ownership checked | Covered by the row above | Open |
| `GET /api/v1/notifications`, `POST /api/v1/notifications/{notificationId}/read` | Shopper UI | As above; ownership checked | Covered by the row above | Open |
| Advisory stock availability (`GET /dev/products` in I1) | Shopper UI | Public dev data | A public availability read with the real catalog; rate limit belongs to I5 | Open |
| `POST /webhooks/stripe` | Payment provider | HMAC signature over the raw body with a shared secret; events older than 5 minutes refused | Secret from a secret store, rotation, no secret in logs; the I4 gateway route must not change the body bytes | Open |

## Dev-only and test-only surfaces

These must never be reachable in a production deployment.

| Surface | Risk if exposed | I4 must add | Status |
| --- | --- | --- | --- |
| stripe-mock `/_control/**` (faults, journal, refund settle, idempotency-key delete) | Anyone can force lost replies, errors or missing webhooks, and read test traffic | Today: startup refuses any profile other than `local` or `test`; `local` binds `127.0.0.1`; in a Testcontainers container it is reachable only through the mapped test port ([DEC-007](decisions/ORD-I1-DEC-007-stripe-mock.md) decision 23). I4: prove it is never deployed | Open |
| Monolith fault points (`fault-injection` profile), and `POST /dev/fault-points/{name}/arm`, which arms them for demos ([`fault-testing.md`](fault-testing.md) section 5) | A request could crash or halt the service (`Runtime.halt`) | Profile cannot be activated in production; a startup check rejects it. The points are one AOP aspect that exists only in this profile ([`lld.md`, 13.1](lld.md#131-fault-points)). The arm endpoint needs both `dev-ui` and `fault-injection`, and binds `127.0.0.1` | Open |
| Order service `GET /dev/orders/{orderId}` (attempts, refunds, journal), `/dev/stock`, `/dev/products`, `/dev/customers` (`dev-ui` profile; contract [`order-processing-dev-v1.yaml`](../../../contracts/openapi/order-processing-dev-v1.yaml)) | Anyone can read payment attempts, raw decline codes, stock counters, customer IDs and provider traffic | Profile cannot be activated in production; a startup check rejects it | Open |
| Order service `POST /dev/orders/{orderId}/faults`, `POST /dev/orders/{orderId}/expiry` and `POST /dev/recovery-runs` (`dev-ui` profile) | Anyone can force provider faults through our service, end another customer's hold, or run the recovery job at will | Same as above. I1 plan: `dev-ui` binds `127.0.0.1` only | Open |
| `devcustomer` module | Fake customer directory accepts any seeded ID | Replaced by the identity-access adapter | Open |
| `devcatalog` module | Seeded prices are trusted at checkout | Replaced by the catalog adapter | Open |

## Data and secrets

| Item | Trust assumed today | I4 must add | Status |
| --- | --- | --- | --- |
| Payment provider API key | Local configuration file | Secret store; never in events, logs or the repository | Open |
| Webhook signing secret | Local configuration file | Secret store and rotation | Open |
| Card data | Never reaches our service; the provider tokenizes it | Keep it that way; check logs and events for leaks | Open |

## Later iterations

Add rows here when they arrive: service-to-service calls (I2), broker
access and event content (I3), workflow engine access (I6).
I6 comes after the security iteration, so I6 closes its own rows.
