# Product Catalog

> **Status:** Design agreed by the product owner, 2026-11-29. Implemented: category and brand lists (COM-31), private draft create and read (COM-33), draft replace with version conflicts (COM-35), first publish (COM-32), publish of changes (COM-40), variant withdrawal (COM-38), discard of a never published draft (COM-34).
> **Scope:** Product catalog setup and maintenance. Product search and public product detail have a separate session.

A catalog maintainer prepares a private draft and publishes it. Customers later see only the published content.

```mermaid
flowchart LR
    M[Catalog maintainer] --> GW[Gateway] --> C[Catalog service] --> DB[(Catalog PostgreSQL)]
    C -. later session .-> S[Search and public detail]
```

## Read in this order

| File | Answers |
|---|---|
| [design.md](design.md) | How does it work? States, publish, retry, code layout, tests. Rules every ticket follows: see the [Catalog `AGENTS.md`](../../../services/catalog-service/AGENTS.md) |
| [schema.md](schema.md) | What is stored, and which rules does the database enforce? |
| [api.md](api.md) | What can a maintainer send and receive? What does each status code mean? |
| [decisions/](decisions/) | Why this design, and what does it cost? |

## Scope

| Included | Not included |
|---|---|
| Draft, publish, withdraw, reactivate, discard | Search and public product detail |
| Variants, INR prices, categories, brands | Inventory, SKU, media upload |
| Safe retry, version conflicts, audit | Category or brand management API |
| Gateway routes for maintainers | Load tests, per-maintainer rate limits |

The per-maintainer rate limit is deferred, not removed. It must be complete before a non-local deployment.

## What this replaces

The original documents are unchanged. For the product catalog, this folder controls.

| New file | Replaces for the catalog |
|---|---|
| `design.md` | [Catalog foundation HLD](../catalog-foundation/hld.md), [lifecycle HLD](../catalog-lifecycle-public-discovery/hld.md), [LLD](../catalog-lifecycle-public-discovery/lld.md), and the Phase 1 implementation plan |
| `schema.md` | [Phase 1 schema](../catalog-foundation/schema-design.md) |
| `api.md` | [Maintainer API](../catalog-lifecycle-public-discovery/api-design.md) |
| `decisions/` | The decisions named in each record. Other parts of [CAT-P1-DEC-001](../catalog-foundation/decisions/CAT-P1-DEC-001-phase-1-contract.md) stay valid unless these files differ |

Product requirements stay in the [catalog requirements baseline](../../product/catalog-search-requirements-baseline.md). PR #6 is closed and is not an input.

## Done means

- The tests at both boundaries in [design.md](design.md#tests) pass.
- `./dev test` and `./dev verify` pass.
- A Postman demo runs create → publish → edit → publish again → withdraw.

The performance targets in the baseline stay as targets. This iteration makes no performance claim.
