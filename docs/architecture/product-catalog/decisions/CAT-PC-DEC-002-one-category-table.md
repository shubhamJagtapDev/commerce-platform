# CAT-PC-DEC-002 — One category table

> **Status:** Accepted by the product owner, 2026-11-29
> **Supersedes:** The separate main-category and subcategory tables in the [Phase 1 schema](../../catalog-foundation/schema-design.md)

One `category` table holds main categories and subcategories. A product stores one `category_id`: its most specific category. The main category comes from `parent_id`. Categories are reviewed seed data and rarely change.

```mermaid
flowchart TD
    F["Footwear (main)"] --> R["Running (subcategory)"]
    F --> O["Formal (subcategory)"]
    P1["product: Pegasus"] -. category_id .-> R
    P2["product: Plain Shoe"] -. category_id .-> F
```

## Costs

| # | Cost | Why it is accepted / control |
|---|---|---|
| 1 | Two calculated columns, `level` and `parent_level`, that readers must learn | They let a foreign key forbid a third level without a trigger |
| 2 | A main-category filter must include child categories. A filter on `category_id` alone missed one of two products in the test | The child list is small. Fix the filter in the search session |
| 3 | The main-category name needs a join to the parent row | The table is small and static |
| 4 | **Moving a subcategory to another main category changes published products immediately, without republish.** The test confirmed this | Treat a move as a reviewed data change. Not possible through an API |
| 5 | Renaming a category also changes published products immediately. Brand names do not behave this way | Same control as cost 4 |
| 6 | Main-category sort or filter cannot use one index on the product | Revisit in the search session with measured plans |

## Enforced by the database (tested on PostgreSQL 18.4)

No third level, no self-parent, no move of a main category that has children, and no deletion of a category in use.

## Later option

A UI can read a denormalized category tree from a cache. The cache is outside the first version. It must be refreshed after each category change, and the current performance baseline requires evidence before a cache is added.
