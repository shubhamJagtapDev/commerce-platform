# CAT-PC-DEC-004 — Variant, price, and command rules

> **Status:** Accepted by the product owner, 2026-11-29
> **Supersedes:** The published-sellability condition in E5, the stored-currency rule in P1, and the separate republish command, all from the Phase 1 design

| Rule | Decision | Cost |
|---|---|---|
| Variant meaning | After a variant becomes public, the database rejects deletion and a change to its ID or options. Price and sellability can change | Stricter than E5: a public variant that was never sellable is also fixed |
| Variant key | `(product_id, variant_id)` is the key. The same variant ID under another product is a different variant | A cart line must store both IDs |
| Option names | Stored once on `product_draft` and on each `product_variant`. Not stored on `product`. A calculated `option_count` forces one value for each name in drafts | Publish must give all listed variants the same names |
| Currency | No `currency` column. The `inr_amount` type accepts only valid INR amounts. The API returns `INR` | A second currency needs a migration |
| Publish | One `publish` command replaces publish and republish | The command record alone does not show if it was the first publish. Use `first_published_at` |
| Other commands | Create, replace draft, withdraw product, withdraw variant, reactivate, discard | Reactivate stays separate because `CF-CAT-009` requires it |

The withdrawal rule P3 is unchanged: withdrawal of the last sellable variant also withdraws the product in the same commit.
