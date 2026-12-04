-- Product identity, private draft content, and the command record for safe retry and audit.
-- Public variants and the publish rules come with the publish slice.

CREATE DOMAIN inr_amount AS numeric
    CHECK (VALUE BETWEEN 0.01 AND 999999999.99 AND scale(VALUE) <= 2);

-- One option name or value: never NULL, never blank.
CREATE DOMAIN option_text AS varchar(50)
    CHECK (VALUE IS NOT NULL AND btrim(VALUE) <> '');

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

-- Maintainer list by state, paged by ID.
CREATE INDEX product_state_id ON product (state, id);
-- Deletion of command rows after 90 days.
CREATE INDEX product_command_applied_at ON product_command (applied_at, id);
