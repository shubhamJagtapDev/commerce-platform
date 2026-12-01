DROP TABLE catalog_foundation_marker;

-- Main categories (level 1) and subcategories (level 2). The composite foreign key
-- lets the database reject a third level: a parent must itself be a main category.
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
