# Product Search — Notes for the search session

> **Status:** Findings from 2026-11-29. Nothing here is decided.
> **Evidence:** Throwaway PostgreSQL 18.4 container with 11 sample products. The scripts are not in the repository.

## 1. The documented paths stop gateway startup

```mermaid
flowchart LR
    A["GET /products/search"] --> V{GatewayRouteValidator}
    B["GET /products/{productId}"] --> V
    V --> X["Ambiguous gateway routes: startup fails"]
```

The validator treats a path variable as a match for `search`. This comes from code inspection, not a startup test.
**Possible fix:** `GET /products?q=…` for search and `GET /products/{productId}` for detail.

## 2. The stop-word rule can hide expected results

Under [CAT-SRCH-DEC-008](../postgresql-search-product-detail/decisions/CAT-SRCH-DEC-008-field-normalization-websearch.md), a stop word must match the brand.

```mermaid
flowchart LR
    Q["shoes for women"] --> S["shoe"] & F["for"] & W["women"]
    F --> B{"Brand named 'for'?"} -- no --> Z[0 results]
```

The DEC-008 query was written by hand for this test. The sample data had two women's shoes.

## 3. One text configuration can avoid the custom query compiler

```sql
CREATE TEXT SEARCH DICTIONARY eng_nostop (TEMPLATE = snowball, Language = english);
CREATE TEXT SEARCH CONFIGURATION catalog_search (COPY = pg_catalog.english);
ALTER TEXT SEARCH CONFIGURATION catalog_search
    ALTER MAPPING FOR asciiword, asciihword, hword_asciipart, word, hword, hword_part
    WITH eng_nostop;
```

It uses one stemmer for all fields and keeps stop words. `websearch_to_tsquery` then works without a compiler.

| Query | DEC-008 | One configuration | English query, stop words ignored |
|---|---|---|---|
| `Nike running` | 2 | 2 | 2 |
| `On running` | 1 | 1 | 5 |
| `shoes for women` | **0** | 1 | 2 |
| `the north face jacket` | 1 | 1 | 1 |
| `Nike -red` | 1 | 1 | 1 |
| `Nike OR Adidas` | 3 | 3 | 3 |

**Costs of one configuration**

- A brand named `Run` matches `running`.
- The query `On` also matches `Slip-on` in a product name.
- A phrase can match across two fields: `"shoes nike"` matched name + brand.

**Idea, not tested:** keep stop words only in the brand field, with the same stemmer. Run the strict query first. If it has no match, ignore stop words.

```mermaid
flowchart LR
    Q[Query] --> S{Strict query has a match?}
    S -- yes --> R1[Strict results]
    S -- no --> R2[Results without stop words]
```

## Effect of the new catalog design

The search documents expect `catalog_public_listing` and publication tables. [CAT-PC-DEC-001](../product-catalog/decisions/CAT-PC-DEC-001-current-public-content.md) removes both. Search must read `product` and `product_variant`, and it must decide where the lowest price is stored. A main-category filter must include child categories.
