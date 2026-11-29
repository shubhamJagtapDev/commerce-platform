# CAT-PC-DEC-001 — Keep current public content only

> **Status:** Accepted by the product owner, 2026-11-29
> **Supersedes:** E1 and the publication and listing parts of E2 in [CAT-P1-DEC-001](../../catalog-foundation/decisions/CAT-P1-DEC-001-phase-1-contract.md)

A product has one private draft and one public copy. Publish validates the draft and copies it to the public tables in one transaction. There is no publication history and no separate listing table, because no approved requirement reads old content.

```mermaid
flowchart LR
    subgraph Private
        D[product_draft] --> DV[product_draft_variant]
    end
    subgraph Public
        P[product] --> V[product_variant]
    end
    Private -- "publish: validate + copy, one commit" --> Public
```

## Consequences

- A failed publish changes nothing that is public.
- Removed: sealed publications, the publication pointer, listing-equivalence guards, and listing rebuild.
- Old public content cannot be recovered. Orders must store their own price snapshot.
- A read of a product with its variants must use one statement or one snapshot. Two separate reads across a republish returned mixed content in a PostgreSQL 18.4 test.
- Drafts stay in relational tables. A JSONB draft was rejected because it moves checks into application code.
