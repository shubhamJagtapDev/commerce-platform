# Catalog

This context defines catalog content and permission to maintain it.

## Language

**Catalog maintainer**:
A person who can request protected catalog changes. An active maintainer grant is required to perform those changes.
_Avoid_: Customer, catalog administrator

**Maintainer grant**:
Catalog's authorization for a particular maintainer to perform protected catalog operations.
_Avoid_: Login, customer account

**Product**:
A stable catalog identity that a customer can discover after publication. Withdrawal does not remove the identity.
_Avoid_: Listing, item

**Draft**:
The private proposed content of a product. Only a catalog maintainer can see it.
_Avoid_: Candidate, revision

**Public content**:
The content that the last successful publish made public. A product has only one current public content.
_Avoid_: Publication, snapshot, listing

**Category**:
The single most specific classification of a product: a main category or one of its immediate subcategories.
_Avoid_: Tag, collection

**Brand**:
The name under which a product is sold. Public content keeps the brand name from its last publish.
_Avoid_: Seller, manufacturer

**Variant**:
A selectable form of a product, such as one size. Its meaning never changes after it becomes public.
_Avoid_: SKU, option

**Sellable**:
Offered for selection in the catalog. It makes no claim about stock.
_Avoid_: Available, in stock
