# Order processing: security seams register

Order processing runs without authentication or authorization until the
security iteration (I6). This register records each place where trust is
assumed today, so that I6 starts from a complete list.

Add a row in the same change that creates the seam. Do not remove a row
until I6 closes it; mark it closed and link the change.

## Endpoint inventory

Paths are drafts until the I1 build spec fixes them.

| Endpoint | Caller | Trust assumed today | I6 must add | Status |
| --- | --- | --- | --- | --- |
| `POST /checkouts` | Shopper UI | Customer ID is taken from the request body | Customer ID from the authenticated identity; reject a mismatch | Open |
| `POST /orders/{id}/payment-attempts` | Shopper UI | Anyone who knows the order ID can pay for it | Only the owning customer can start a payment attempt | Open |
| `POST /orders/{id}/cancellation` | Shopper UI | Anyone who knows the order ID can cancel it | Only the owning customer (or an operator role) can cancel | Open |
| `GET /orders/{id}` | Shopper UI | Anyone who knows the order ID can read it | Only the owning customer or an operator can read it | Open |
| Order history read (path not fixed) | Shopper UI | Any customer ID can be listed | Only the authenticated customer's own orders | Open |
| Notification read (path not fixed) | Shopper UI | Any customer's notifications can be read | Only the authenticated customer's own notifications | Open |
| Stock availability read (path not fixed) | Shopper UI | Public read | Decide whether it stays public; rate limit belongs to I5 | Open |
| Dev catalog and dev customer reads | Shopper UI | Public dev data | Remove with the dev modules | Open |
| `POST /webhooks/payment-provider` | Payment provider | Signature verified with a shared secret | Secret from a secret store, rotation, no secret in logs | Open |

## Dev-only and test-only surfaces

These must never be reachable in a production deployment.

| Surface | Risk if exposed | I6 must add | Status |
| --- | --- | --- | --- |
| stripe-mock `/_control/**` (faults, journal, refund settle, idempotency-key delete) | Anyone can force lost replies, errors or missing webhooks, and read test traffic | Today: startup refuses any profile other than `local` or `test`; `local` binds `127.0.0.1`; in a Testcontainers container it is reachable only through the mapped test port ([DEC-007](decisions/ORD-I1-DEC-007-stripe-mock.md) decision 23). I6: prove it is never deployed | Open |
| Monolith fault points (`fault-injection` profile), and the `/dev` endpoint that arms them for demos ([`fault-testing.md`](fault-testing.md) section 5) | A request could crash or halt the service (`Runtime.halt`) | Profile cannot be activated in production; a startup check rejects it. The arm endpoint needs both `dev-ui` and `fault-injection`, and binds `127.0.0.1` | Open |
| Order service `/dev/orders/{id}`, `/dev/stock`, provider journal read (`dev-ui` profile) | Anyone can read payment attempts, stock counters and provider traffic | Profile cannot be activated in production; a startup check rejects it | Open |
| Order service `/dev/orders/{id}/faults` and `/dev/orders/{id}/expiry` (`dev-ui` profile) | Anyone can force provider faults through our service, or end another customer's hold | Same as above. I1 plan: `dev-ui` binds `127.0.0.1` only | Open |
| `devcustomer` module | Fake customer directory accepts any seeded ID | Replaced by the identity-access adapter | Open |
| `devcatalog` module | Seeded prices are trusted at checkout | Replaced by the catalog adapter | Open |

## Data and secrets

| Item | Trust assumed today | I6 must add | Status |
| --- | --- | --- | --- |
| Payment provider API key | Local configuration file | Secret store; never in events, logs or the repository | Open |
| Webhook signing secret | Local configuration file | Secret store and rotation | Open |
| Card data | Never reaches our service; the provider tokenizes it | Keep it that way; check logs and events for leaks | Open |

## Later iterations

Add rows here when they arrive: service-to-service calls (I2), broker
access and event content (I3), workflow engine access (I4).
