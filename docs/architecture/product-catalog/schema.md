# Product Catalog — Schema

> PostgreSQL 18. The DDL below ran on PostgreSQL 18.4 after V001 and V002, on an empty database. It is a reference, not a migration file.

## Tables

```mermaid
erDiagram
    category |o--o{ category : "parent of"
    category ||--o{ product_draft : classifies
    category |o--o{ product : classifies
    brand |o--o{ product_draft : names
    brand |o--o{ product : names
    product ||--|| product_draft : "private copy"
    product ||--o{ product_variant : "public variants"
    product_draft ||--o{ product_draft_variant : "draft variants"
    catalog_maintainer_grant ||--o{ product_command : "made by"

    category {
        uuid id PK
        uuid parent_id "empty = main category"
        varchar name
    }
    brand {
        uuid id PK
        varchar name
    }
    product {
        uuid id PK
        varchar state
        bigint version
        varchar name "public, empty in DRAFT"
        uuid brand_id FK
        varchar brand_name "name at last publish"
        uuid category_id FK
    }
    product_variant {
        uuid product_id PK
        uuid variant_id PK
        varchar_array option_names
        varchar_array option_values
        inr_amount price
        boolean sellable
        boolean listed
    }
    product_draft {
        uuid product_id PK
        varchar name "may be empty"
        uuid brand_id FK "may be empty"
        uuid category_id FK
        varchar_array option_names
    }
    product_draft_variant {
        uuid product_id PK
        uuid variant_id PK
        varchar_array option_values
        inr_amount price
        boolean sellable
    }
    product_command {
        uuid id PK
        uuid grant_id FK
        varchar idempotency_key
        varchar operation
        uuid product_id "no FK, survives discard"
    }
```

| Table | Purpose |
|---|---|
| `category` | Main categories and subcategories, seed data |
| `brand` | Brand names, seed data |
| `product` | Identity, state, version, and current public content |
| `product_variant` | Public variants. Rows are never deleted |
| `product_draft`, `product_draft_variant` | Private content |
| `product_command` | Safe retry and audit |

The existing V002 tables keep their names. New tables have no `catalog_` prefix.

## How the main ideas work

**One category reference.** The most specific category is stored. `level` and `parent_level` let a foreign key say "a parent must be a main category". Costs: [CAT-PC-DEC-002](decisions/CAT-PC-DEC-002-one-category-table.md).

```mermaid
flowchart TD
    F["Footwear: level 1"] --> R["Running: level 2"]
    R -. rejected .-> T["Third level"]
    P[product] -. category_id .-> R
```

**Variant key.** `(product_id, variant_id)` is unique.

| product_id | variant_id | Meaning | Result |
|---|---|---|---|
| P1 shoe | V1 | Size M | Accepted |
| P2 mug | V1 | Default | Accepted: different product |
| P1 shoe | V1 | Size XL | Rejected: pair exists |

**Option names.** A draft stores them once. A public variant keeps its own copy, because its meaning never changes.

```mermaid
flowchart LR
    D["draft names: Size, Colour"] --> DV["draft variant values: M, Red"]
    DV -- publish --> V4["V4: Size M, Colour Red, listed"]
    V1["V1: Size M, not listed"]
```

`option_count` makes the database require one value for each draft option name. A product without options has empty arrays and one default variant.

**Listed and sellable.**

| listed | sellable | Meaning |
|---|---|---|
| true | true | Can be bought while the product is `PUBLISHED` |
| true | false | Shown as unavailable |
| false | false | Removed by a later publish. Still found by ID |
| false | true | Rejected |

**Brand name.** Publish copies `brand.name` to `product.brand_name`. A later brand rename waits for the next publish.

**Price.** `inr_amount` accepts 0.01 to 999,999,999.99 with at most two decimals. It rejects other values and does not round.

## Verified behavior

| Check | Result |
|---|---|
| Third category level | Rejected |
| Draft with an unknown brand | Rejected |
| Two values for one option name; duplicate option names | Rejected |
| Price with three decimals | Rejected |
| Publish with missing content, or without variants | Rejected |
| Replace variant ID for the same options in one publish | Accepted; old row kept, not listed |
| Change the options of a public variant | Rejected |
| Last sellable variant off while `PUBLISHED` | Rejected |
| Same change together with `WITHDRAWN` | Accepted |
| Delete a published or withdrawn product (explicit trigger `product_no_delete`, before the foreign keys are checked) | Rejected |
| Delete a public variant, or change its ID | Rejected |
| Return a published product to `DRAFT` | Rejected |
| Blank or NULL option name or value | Rejected |
| Edit a published product's draft | Public content unchanged until publish |
| Brand rename | Public name unchanged |
| Same grant + key twice | Rejected |
| Discard a draft | Accepted; command row kept |

Verified by COM-33 tests: JPA mapping of a draft, and two equal commands at once. Verified by COM-35 tests: version increments, and edits of one version at once. Verified by COM-32 tests: the first publish, a failure at each write, a read during publish, and the database rules of public content with direct SQL (migration V006). Verified by COM-38 tests: withdrawal of the last sellable variant together with `WITHDRAWN`, and two withdrawals at once. Verified by COM-34 tests: discard of a draft with the command row kept, and a failure at each delete. Not verified yet: query plans.

JPA note: the driver returns each element of an `option_text[]` column as `PGobject`. The entities read these columns as `varchar[]`.

The rules apply to INSERT, UPDATE, and DELETE. A database owner can still use `TRUNCATE` or disable a trigger.

## Indexes

| Index | Use |
|---|---|
| Primary keys | Load one product, its draft, and its variants |
| `product_state_id` | Maintainer list by state, paged by ID |
| `product_variant_listed_options` | No duplicate options among listed variants |
| `product_command` unique key | Retry lookup |
| `product_command_applied_at` | Delete rows after 90 days |

Search indexes belong to the search session.

## Seed data

A Flyway migration inserts this data with fixed UUIDs. Brand names are invented, except `On`. `On` is kept to test a brand that is also an English stop word.

```mermaid
flowchart LR
    A[Footwear] --> A1[Running] & A2[Casual]
    B[Clothing] --> B1[Shirts] & B2[Jackets]
    C["Bags, no subcategory"]
    D[Mobile Phones] --> D1[Smartphones] & D2[Phone Accessories]
    E[Home Electronics] --> E1[Televisions] & E2[Audio]
    F[Home and Kitchen] --> F1[Cookware] & F2[Storage]
```

Brands: Stridewell, On, Northtrail, Urban Loom, Zentriq, Novacell, Lumora, Echovale, Hearthline. The schema does not connect a brand to a category.

## Migration order

1. Do not edit V001 or V002.
2. V003: drop the unused `catalog_foundation_marker`, and create `category` and `brand`.
3. V004: insert the seed data.
4. V005: create the two value types, `product`, `product_draft`, `product_draft_variant`, and `product_command`.
5. V006 (COM-32): `product_variant` and the publish rules, as in the reference DDL below.

A local database that ran the V003–V005 of the closed PR #6 needs `./dev reset`. This command deletes local data.

## Reference DDL

```sql
CREATE DOMAIN inr_amount AS numeric
    CHECK (VALUE BETWEEN 0.01 AND 999999999.99 AND scale(VALUE) <= 2);

-- One option name or value: never NULL, never blank.
CREATE DOMAIN option_text AS varchar(50)
    CHECK (VALUE IS NOT NULL AND btrim(VALUE) <> '');

CREATE TABLE category (
    id           uuid PRIMARY KEY,
    parent_id    uuid,
    name         varchar(100) NOT NULL CHECK (btrim(name) <> ''),
    level        smallint GENERATED ALWAYS AS
                     (CASE WHEN parent_id IS NULL THEN 1 ELSE 2 END) STORED,
    parent_level smallint GENERATED ALWAYS AS
                     (CASE WHEN parent_id IS NULL THEN NULL ELSE 1 END) STORED,
    UNIQUE (id, level),
    FOREIGN KEY (parent_id, parent_level) REFERENCES category (id, level)
);

CREATE TABLE brand (
    id   uuid PRIMARY KEY,
    name varchar(200) NOT NULL UNIQUE CHECK (btrim(name) <> '')
);

-- Identity, lifecycle, and current public content.
CREATE TABLE product (
    id                 uuid PRIMARY KEY,
    state              varchar(16) NOT NULL CHECK (state IN ('DRAFT', 'PUBLISHED', 'WITHDRAWN')),
    version            bigint NOT NULL CHECK (version >= 0),
    name               varchar(200) CHECK (btrim(name) <> ''),
    short_description  varchar(2000) CHECK (btrim(short_description) <> ''),
    brand_id           uuid REFERENCES brand (id),
    brand_name         varchar(200) CHECK (btrim(brand_name) <> ''),
    category_id        uuid REFERENCES category (id),
    image_urls         text[] CHECK (cardinality(image_urls) <= 10),
    long_description   jsonb,
    first_published_at timestamptz,
    created_at         timestamptz NOT NULL,
    updated_at         timestamptz NOT NULL,
    CONSTRAINT product_long_description CHECK (long_description IS NULL OR
        (jsonb_typeof(long_description) = 'object' AND octet_length(long_description::text) <= 32768)),
    CONSTRAINT product_public_content CHECK (
        (state = 'DRAFT' AND num_nonnulls(name, short_description, brand_id, brand_name,
            category_id, image_urls, long_description, first_published_at) = 0)
        OR (state <> 'DRAFT' AND num_nulls(name, short_description, brand_id, brand_name,
            category_id, image_urls, first_published_at) = 0))
);

CREATE TABLE product_variant (
    product_id    uuid NOT NULL REFERENCES product (id),
    variant_id    uuid NOT NULL,
    option_names  option_text[] NOT NULL,
    option_values option_text[] NOT NULL,
    price         inr_amount,
    sellable      boolean NOT NULL,
    listed        boolean NOT NULL,
    PRIMARY KEY (product_id, variant_id),
    CHECK (cardinality(option_names) <= 2),
    CHECK (cardinality(option_names) = cardinality(option_values)),
    CHECK (NOT sellable OR (listed AND price IS NOT NULL))
);
CREATE UNIQUE INDEX product_variant_listed_options
    ON product_variant (product_id, option_values) WHERE listed;

CREATE TABLE product_draft (
    product_id        uuid PRIMARY KEY REFERENCES product (id),
    name              varchar(200) CHECK (btrim(name) <> ''),
    short_description varchar(2000) CHECK (btrim(short_description) <> ''),
    brand_id          uuid REFERENCES brand (id),
    category_id       uuid NOT NULL REFERENCES category (id),
    image_urls        text[] NOT NULL CHECK (cardinality(image_urls) <= 10),
    long_description  jsonb,
    option_names      option_text[] NOT NULL,
    option_count      smallint GENERATED ALWAYS AS (cardinality(option_names)) STORED,
    UNIQUE (product_id, option_count),
    CHECK (cardinality(option_names) <= 2),
    CHECK (cardinality(option_names) < 2 OR option_names[1] <> option_names[2]),
    CHECK (long_description IS NULL OR
        (jsonb_typeof(long_description) = 'object' AND octet_length(long_description::text) <= 32768))
);

CREATE TABLE product_draft_variant (
    product_id    uuid NOT NULL,
    variant_id    uuid NOT NULL,
    option_values option_text[] NOT NULL,
    option_count  smallint GENERATED ALWAYS AS (cardinality(option_values)) STORED,
    price         inr_amount,
    sellable      boolean NOT NULL,
    PRIMARY KEY (product_id, variant_id),
    UNIQUE (product_id, option_values),
    FOREIGN KEY (product_id, option_count) REFERENCES product_draft (product_id, option_count)
);

-- Safe retry and audit. No product FK: the row must survive discard.
CREATE TABLE product_command (
    id              uuid PRIMARY KEY,
    grant_id        uuid NOT NULL REFERENCES catalog_maintainer_grant (id),
    idempotency_key varchar(128) NOT NULL CHECK (length(idempotency_key) >= 16),
    request_hash    bytea NOT NULL CHECK (octet_length(request_hash) = 32),
    operation       varchar(32) NOT NULL CHECK (operation IN ('CREATE_DRAFT', 'REPLACE_DRAFT',
                        'PUBLISH', 'WITHDRAW_PRODUCT', 'WITHDRAW_VARIANT', 'REACTIVATE', 'DISCARD')),
    product_id      uuid NOT NULL,
    variant_id      uuid,
    result_state    varchar(16) NOT NULL
                        CHECK (result_state IN ('DRAFT', 'PUBLISHED', 'WITHDRAWN', 'DISCARDED')),
    result_version  bigint NOT NULL CHECK (result_version >= 0),
    applied_at      timestamptz NOT NULL,
    UNIQUE (grant_id, idempotency_key)
);

CREATE INDEX product_state_id ON product (state, id);
CREATE INDEX product_command_applied_at ON product_command (applied_at, id);

-- Rule 1: public identity and meaning never change.
CREATE FUNCTION reject_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '%', TG_ARGV[0] USING ERRCODE = '23514';
END $$;

CREATE TRIGGER product_variant_meaning
BEFORE UPDATE ON product_variant FOR EACH ROW
WHEN ((OLD.product_id, OLD.variant_id, OLD.option_names, OLD.option_values)
    IS DISTINCT FROM (NEW.product_id, NEW.variant_id, NEW.option_names, NEW.option_values))
EXECUTE FUNCTION reject_change('identity and options of a public variant cannot change');

CREATE TRIGGER product_variant_no_delete
BEFORE DELETE ON product_variant FOR EACH ROW
EXECUTE FUNCTION reject_change('a public variant cannot be deleted');

-- A published or withdrawn product is never deleted. Only a draft can be discarded.
CREATE TRIGGER product_no_delete
BEFORE DELETE ON product FOR EACH ROW
WHEN (OLD.state <> 'DRAFT')
EXECUTE FUNCTION reject_change('a published product cannot be deleted');

-- DRAFT requires an empty first_published_at, so this also blocks a return to DRAFT.
CREATE TRIGGER product_first_published
BEFORE UPDATE ON product FOR EACH ROW
WHEN (OLD.first_published_at IS NOT NULL
    AND NEW.first_published_at IS DISTINCT FROM OLD.first_published_at)
EXECUTE FUNCTION reject_change('a published product cannot become a draft');

-- Rule 2: a published product has a sellable variant. Checked at commit.
CREATE FUNCTION require_sellable_variant() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    target uuid := CASE WHEN TG_TABLE_NAME = 'product' THEN to_jsonb(NEW) ->> 'id'
                        ELSE to_jsonb(OLD) ->> 'product_id' END;
BEGIN
    IF EXISTS (SELECT 1 FROM product WHERE id = target AND state = 'PUBLISHED')
        AND NOT EXISTS (SELECT 1 FROM product_variant WHERE product_id = target AND sellable) THEN
        RAISE EXCEPTION 'published product % has no sellable variant', target USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER product_has_sellable_variant
AFTER INSERT OR UPDATE OF state ON product DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW WHEN (NEW.state = 'PUBLISHED') EXECUTE FUNCTION require_sellable_variant();

CREATE CONSTRAINT TRIGGER product_variant_keeps_sellable
AFTER UPDATE ON product_variant DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW WHEN (OLD.sellable) EXECUTE FUNCTION require_sellable_variant();
```
