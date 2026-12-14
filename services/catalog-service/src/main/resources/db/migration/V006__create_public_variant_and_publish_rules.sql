-- Public variants and the database rules of public content. A variant row is never deleted, and its identity
-- and options never change after the first publish. Price and sellability can change.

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

-- Listed variants of one product never share their options.
CREATE UNIQUE INDEX product_variant_listed_options
    ON product_variant (product_id, option_values) WHERE listed;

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

-- A DRAFT row requires an empty first_published_at, so this also blocks a return to DRAFT.
CREATE TRIGGER product_first_published
BEFORE UPDATE ON product FOR EACH ROW
WHEN (OLD.first_published_at IS NOT NULL
    AND NEW.first_published_at IS DISTINCT FROM OLD.first_published_at)
EXECUTE FUNCTION reject_change('a published product cannot become a draft');

-- Rule 2: a published product has a sellable variant. Checked at commit, so that one transaction can write the
-- product and its variants in any order.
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
