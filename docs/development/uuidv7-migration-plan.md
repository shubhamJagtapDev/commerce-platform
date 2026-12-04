# UUIDv7 Migration Plan

> **Status:** Planned, not started. Decided by the product owner on 2026-12-03.
> **When:** Any time before the first non-local deployment. Do it together with the first order-processing code, so that all services choose the generator once.

## Why

The services create IDs with `UUID.randomUUID()`, which is UUID version 4. A v4 ID is random, so each new row goes to a random place in the primary key index. A UUIDv7 ID starts with the time in milliseconds, so new rows go to the end of the index.

```mermaid
flowchart LR
    V4["v4: random"] --> R["Insert anywhere in the index"]
    V7["v7: time first, then random"] --> E["Insert at the end of the index"]
```

## Cost now or later

The cost is the same. No data migration is necessary:

- PostgreSQL stores both versions in the same `uuid` column. No schema change is necessary.
- Existing rows keep their v4 IDs. Old and new IDs can be in one table.
- The change replaces the calls that create an ID. Nothing reads the version of an ID.

## IDs that the services create

| Service | Place | ID |
|---|---|---|
| Catalog | `application/ProductCommands` | Product ID and command ID |
| Catalog | `catalogsecurity/CreateAuthorizationProbe` | Probe ID and idempotency claim ID. The probe is old code |
| Catalog | `catalogsecurity/LocalCatalogMaintainerGrantFixture` | Local grant ID |
| Identity Access | `auth/services/BffSessionService` | Session ID |
| Identity Access | `auth/models/BffSessionAuthorityEntity` | Session authority ID |
| Identity Access | `customeraccount/services/CustomerAccountService` | Customer account ID |

Not in scope:

- `X-Correlation-Id` in the gateway. It is not a stored key.
- A Catalog `variantId`. The client supplies it.

## Steps

1. Choose one generator. Use a small class in each service, or the same library version in each service. Do not add a shared module: the repository rules forbid cross-service code.
2. Each service gets one place that creates IDs, for example an `IdGenerator` bean. The bean also makes IDs predictable in tests.
3. Replace each `UUID.randomUUID()` call in the table above.
4. Test that a new ID has version 7, and that two IDs from one thread are in time order.
5. Run `./dev test` and `./dev verify`.

## Risk

A v7 ID shows when the row was created. No API uses an ID as a secret: session handles and CSRF tokens are separate values. Check this again for each new ID before the change.
