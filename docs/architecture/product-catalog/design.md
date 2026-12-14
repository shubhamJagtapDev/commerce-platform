# Product Catalog — Design

## Invariants

| # | Always true | Requirement |
|---|---|---|
| 1 | Only an active maintainer grant can change the catalog | `CF-CAT-001` |
| 2 | Draft content is never public before a successful publish | `CF-CAT-002` |
| 3 | A reader sees the complete old or the complete new public content | `CF-CAT-006`, `CF-CAT-009` |
| 4 | A failed command changes nothing | `CF-CAT-009` |
| 5 | A published product has at least one sellable variant with a price | `CF-CAT-008`, `CF-INV-001` |
| 6 | A published product or public variant is never deleted | `CF-CAT-004`, `CF-INV-002` |
| 7 | The options of a public variant never change | `CF-INV-010` |
| 8 | A product has one main category and at most one subcategory of it | `CF-CAT-005` |
| 9 | A product has at most two option names | `CF-CAT-008` |
| 10 | A price is an exact INR amount and is never rounded | `CF-CAT-007` |
| 11 | One key of one maintainer changes the catalog at most once in 90 days | Safe retry |
| 12 | An old version never overwrites a newer one | Safe concurrent edits |

## Private and public content

```mermaid
flowchart LR
    subgraph Private["Private: maintainer only"]
        D[product_draft] --> DV[product_draft_variant]
    end
    subgraph Public["Public"]
        P[product] --> V[product_variant]
    end
    Private -- "publish = validate + copy, one commit" --> Public
```

| Step | Draft price | Public price | Customer sees |
|---|---|---|---|
| Create | 800 | empty | Nothing |
| Publish | 800 | 800 | 800 |
| Edit the draft | **900** | 800 | 800 |
| Publish fails | 900 | 800 | 800 |
| Publish succeeds | 900 | **900** | 900 |
| Withdraw | 900 | 900, `WITHDRAWN` | Not discoverable |

A read of a product with its variants uses one statement or one snapshot. See [CAT-PC-DEC-001](decisions/CAT-PC-DEC-001-current-public-content.md).

## Product states

```mermaid
stateDiagram-v2
    [*] --> DRAFT: create
    DRAFT --> DRAFT: replace draft
    DRAFT --> PUBLISHED: publish
    DRAFT --> [*]: discard
    PUBLISHED --> PUBLISHED: publish again / replace draft
    PUBLISHED --> PUBLISHED: withdraw variant, others sellable
    PUBLISHED --> WITHDRAWN: withdraw product
    PUBLISHED --> WITHDRAWN: withdraw last sellable variant
    WITHDRAWN --> WITHDRAWN: replace draft
    WITHDRAWN --> PUBLISHED: reactivate
```

- Create starts at version 0. Each later command adds 1.
- An invalid transition returns `409 Conflict`.
- Discard works only before the first publish. A published product is never deleted.
- Sellable does not mean in stock. Inventory is outside this scope.
- **Exception until COM-40:** `PUBLISHED --> PUBLISHED: publish again` is not built yet. A publish of a product that is already `PUBLISHED` returns `409 LIFECYCLE_CONFLICT`. COM-32 does not define this case, so this is a deliberate stop. COM-40 replaces it with the republish copy.

## Publish

Reactivate uses the same steps, but starts from `WITHDRAWN`.

```mermaid
sequenceDiagram
    actor M as Maintainer
    participant G as Gateway
    participant C as ProductCommands
    participant D as Domain
    participant DB as PostgreSQL
    M->>G: publish + key + expectedVersion
    G->>G: session, CSRF, size, capacity
    G->>C: server token + request
    C->>DB: begin, lock active grant
    C->>DB: command row for grant + key?
    alt same request already done
        DB-->>M: stored receipt
    else new command
        C->>DB: lock product, compare version
        C->>D: state allows publish? draft complete?
        C->>DB: copy draft to public content
        C->>DB: insert product_command, commit
        C-->>M: receipt
    end
```

The copy runs in this order, so that an old and a new variant can use the same options:

```mermaid
flowchart LR
    A[Update product content and state] --> B["Removed variants: listed = false, sellable = false"] --> C[Insert or update draft variants]
```

## Change a published product

The draft stays after publish. A maintainer edits the same draft and publishes it again.

```mermaid
sequenceDiagram
    actor M as Maintainer
    participant DR as Draft
    participant PU as Public content
    Note over DR,PU: Published: draft 800, public 800
    M->>DR: replace draft, price 950
    Note over DR,PU: draft 950, public still 800
    M->>PU: publish
    Note over DR,PU: draft 950, public 950
```

| Change | How | Same variant ID? |
|---|---|---|
| Name, text, images, brand, category | Edit draft, publish | Yes |
| Price or `sellable` | Edit draft, publish | Yes |
| Add a variant | Add to the draft, publish | New ID |
| Remove a variant | Remove from the draft, publish | Old ID stays, not listed |
| Change an option, for example M to XL | Remove the old variant, add a new one, publish | New ID |
| Stop sale of a variant now | Withdraw variant | Yes |

There is one draft for each product. Publish makes **all** draft edits public together. To undo an unfinished edit, read `public` from `GET /products/{id}` and replace the draft with it. After that, an urgent change can be published alone.

## Withdraw a variant

```mermaid
flowchart TD
    W[Withdraw variant] --> A["Public variant: sellable = false"]
    W --> B["Same variant in the draft: sellable = false, if present"]
    A --> Q{Another sellable variant?}
    Q -- yes --> P[Product stays PUBLISHED]
    Q -- no --> X[Product becomes WITHDRAWN, same commit]
```

Example: Size M and Size L are sellable. Withdraw M, and the product stays `PUBLISHED`. Withdraw L, and the product becomes `WITHDRAWN`. Other private draft edits stay private.

Withdraw product changes only the state. A variant can be bought only if the product is `PUBLISHED` and the variant is `sellable`. Reactivate needs at least one sellable variant in the draft.

## Retry and concurrent changes

```mermaid
flowchart TD
    R[Command] --> A{Active grant?}
    A -- no --> F[403]
    A -- yes --> K{Row for grant + key?}
    K -- same request --> S[Stored receipt, no change]
    K -- other request --> C[409 IDEMPOTENCY_CONFLICT]
    K -- no row --> V{expectedVersion matches?}
    V -- no --> VC[409 VERSION_CONFLICT]
    V -- yes --> OK[Apply and commit]
```

| Problem | Protection |
|---|---|
| Lost response, then retry | Command row for grant + key |
| Two edits of one version | Product lock + version |
| Grant revoked during a command | Grant lock. The first transaction to get the lock wins |
| Failure before commit | Complete rollback |

Lock order is always grant, then product. Commands of one maintainer run one at a time. Version increases once for each command, including a draft change that edits only variants. See [CAT-PC-DEC-003](decisions/CAT-PC-DEC-003-one-command-table.md).

## Timeouts

```mermaid
flowchart LR
    G["Gateway: 1,000 ms total"] --> P["Wait for a connection: 250 ms"] --> T["Transaction: no Catalog limit"]
```

Each use case uses Spring `@Transactional`. The product owner removed the 500 ms transaction limit on 2026-12-03: it is too much for the current stage. Consequences:

- A transaction that waits for a lock has no Catalog limit. The gateway returns `504` after 1,000 ms, but Catalog can still commit later. Retry with the same key.
- A wait for a connection over 250 ms is an unexpected failure: `500`, not `503`.

These are starting values. Measure and change them later. The connection limit also affects the COM-46 probe, so its tests must run again. The service does not retry a change automatically. After a timeout, the result is unknown: retry with the same key.

## Code layout

```mermaid
flowchart LR
    W["web: controllers, request/, response/"] --> A["application: ProductCommands, ProductQueries"]
    A --> D["domain: Draft, Variant, Money, PublishPolicy"]
    A --> P["persistence: entities, repositories"]
    P --> D
    A --> S["catalogsecurity: grant check"]
    P --> DB[(PostgreSQL)]
```

| Folder | Contains | Annotations |
|---|---|---|
| `web` | DTOs and controllers. Only `web` uses the DTOs | Draft values have no Bean Validation: the domain reports them by field |
| `application` | Command steps, transaction, `CommandReceipt`, `ProductView` | `@Service`, `@Transactional` |
| `domain` | Plain Java values and rules. It does not copy every table | None |
| `persistence` | One entity for each table, and conversion to domain | `@Entity` |

A request becomes a domain value, and then an entity:

```mermaid
flowchart LR
    J1[JSON] --> RQ[ReplaceDraftRequest] --> DR[Draft] --> E[ProductDraftEntity] --> T[(table)]
    CR[CommandReceipt] --> RS[ReceiptResponse] --> J2[JSON]
```

## Where each rule lives

```mermaid
flowchart TD
    W["web: is the request readable? 400"] --> D["domain: does it obey the rules? 422 or 409"] --> DB["database: final protection"]
```

| Java only | Java and database | Database only |
|---|---|---|
| Image URL format | Required public fields | No third category level |
| 1 to 100 variants in a draft | Price range and decimals | Public variant options never change |
| Same option names on listed variants | One value for each option name, not blank | A public product or variant is not deleted |
| Draft complete before publish | One sellable variant when published | Unique grant + key |
| Other state transitions | Long description object and size | No return to `DRAFT` |

The database-only rules still need a clear error. For example, a changed variant option returns `409 VARIANT_IDENTITY_CONFLICT`.

## Tests

```mermaid
flowchart LR
    T2[Gateway tests] --> G[Gateway] --> C[Catalog HTTP API]
    T1[Main tests] --> C --> DB[("PostgreSQL 18, Testcontainers")]
```

Most tests use the Catalog HTTP API with a real database. A few gateway tests check routes and security. Small unit tests cover rules with many cases, such as prices.

| Required race or failure test | Expected result |
|---|---|
| Same key twice at once | One change, same receipt |
| Two edits of one version | One succeeds, one gets `409` |
| Grant revoked during a command | Revoked first: no change. Command first: it commits |
| Read during publish | Complete old or complete new content |
| Failure before commit | No change |
| Edit that changes only a draft variant | Version increases by exactly 1 |

## Changes to existing code

| Place | Now | Needed |
|---|---|---|
| `GatewayRouteRegistry` | Permits one configured Catalog route | Each catalog route listed explicitly, no catch-all |
| `CatalogGatewayRequestFilter` | Requires a body length on every request | Accept a GET without a body |
| Gateway `SecurityConfiguration` | Explicit rule for the probe only | Explicit rule for the maintenance paths |
| Local bearer CSRF exception | Probe path only | Maintenance writes in local development |
| Catalog `SecurityConfiguration` | Denies the new paths | Authenticated maintenance paths |
| Hikari connection timeout | 2,000 ms | 250 ms |

## Later cleanup

Old code that works now, but must change before a non-local deployment. Each item needs its own ticket.

| Item | Now | Needed |
|---|---|---|
| COM-46 authorization probe | A wait for a connection over 250 ms returns `500` | Remove the probe, or give it the product command error mapping |
| `500` responses | Spring's default error body, without `code` | A problem response with `INTERNAL_ERROR` that hides details |
| Database waits | No transaction limit, and no `503` mapping | Decide a limit and map it to `503 DEPENDENCY_UNAVAILABLE` |

## Rules for every catalog ticket

These rules apply to each new ticket. A ticket that adds a failure or a route follows them without a new decision.

```mermaid
flowchart LR
    F["New failure"] --> PC["Add a ProblemCode constant"] --> EX["Throw a CatalogProblemException subclass"] --> GH["GlobalProblemHandler maps it"]
```

| When the ticket adds | Do this | Enforced by |
|---|---|---|
| A failure the client sees | Add one `ProblemCode` constant. It sets status, title, and the `urn:commerce:problem:` type. Throw a `CatalogProblemException` subclass. Do not add an `@ExceptionHandler` | `ArchitectureRulesTest` |
| A problem with extra data, such as `violations` | Add the field to `CatalogProblemException` and map it once in `GlobalProblemHandler`. `PUBLICATION_INCOMPLETE` and `DRAFT_INVALID` are the first users | Review |
| A gateway route | Add the route in `application.yml`. Add the same method and path to the maintainer rules in the gateway `SecurityConfiguration`. For a change, also add it to the CSRF rule for local bearer access | `MaintainerRouteSecurityTest` checks the maintainer rule. `MaintainerWriteCsrfTest` checks the CSRF rule |
| A catalog command | Add a numbered folder under `07 - Catalog maintenance` in the Postman collection. Give it a description with the sequence and the expected results. Make it create its own data | Review |
| A state or status value | Use an enum, not a string literal | Review |
| A new `*Exception` class | It extends `CatalogProblemException` | `ArchitectureRulesTest` |
| A command or a request check | Follow the check order in [api.md](api.md#status-code-glossary). That table is the one source: change it first, then make other documents and contracts match it | Review |

Add each new code to the status table in [api.md](api.md#status-code-glossary).

## Security and privacy

- The gateway checks the session, origin, and CSRF. Catalog checks the token and the active grant again.
- Logs contain the route, result, and correlation ID. They contain no bodies, tokens, or keys.
- Image URLs are public data. Catalog does not download them.
- A scheduled job deletes `product_command` rows after 90 days, in batches of at most 500.
