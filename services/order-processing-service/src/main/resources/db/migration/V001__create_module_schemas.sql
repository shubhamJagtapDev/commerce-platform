-- One schema for each module. A module owns the tables in its schema.
-- No tables here: each later migration adds the tables of the module that it first uses.
CREATE SCHEMA ordering;
CREATE SCHEMA inventory;
CREATE SCHEMA payment;
CREATE SCHEMA notification;
CREATE SCHEMA devcatalog;
CREATE SCHEMA devcustomer;
