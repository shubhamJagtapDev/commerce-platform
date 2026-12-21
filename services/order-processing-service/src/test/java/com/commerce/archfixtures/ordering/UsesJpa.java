package com.commerce.archfixtures.ordering;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

/** Breaks rule 5: ordering uses JdbcClient. */
@Entity
class UsesJpa {
    @Id
    long id;
}
