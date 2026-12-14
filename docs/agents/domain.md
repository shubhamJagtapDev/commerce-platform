# Domain Documentation

## Before exploring a capability

1. Read the root `GLOSSARY-MAP.md`.
2. Read the glossary for each relevant context, when it exists.
3. Read relevant decisions under
   `docs/architecture/<capability-slug>/decisions/`, including
   supersession links.

For work spanning contexts, read each affected context's vocabulary
and decisions. The same word may have different meanings in different
contexts.

Missing glossaries are expected during setup. Proceed silently and
create them only when domain terms are resolved.

## Vocabulary

Use the owning context's defined terms in issues, designs, code, and
tests. Keep glossaries focused on domain vocabulary; implementation
details belong in technical documentation.

Update `GLOSSARY-MAP.md` when a context or glossary location changes.
The map routes readers; definitions belong in the context glossaries.

## Decision records

Preserve the repository's existing convention:
`docs/architecture/<capability-slug>/decisions/<decision-id>.md`.

Current areas include:

- Identity Access: `customer-identity-access`
- Catalog: `product-catalog` is the current source. Its `README.md`
  lists what it replaces in the older areas `catalog-foundation` and
  `catalog-lifecycle-public-discovery`. Search has
  `postgresql-search-product-detail`

Place new decisions with the capability they govern. Preserve stable
identifiers and approved history. Surface conflicts explicitly;
superseding a decision requires a linked replacement.
