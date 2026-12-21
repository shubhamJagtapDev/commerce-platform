package com.commerce.persistencefixture;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

/** A test-only entity. It is outside the application package, so only the platform tests find it. */
@Entity
@Table(schema = "platform_test", name = "jpa_row")
public class JpaRow {

    @Id
    private UUID id;

    @SuppressWarnings("UnusedVariable") // Hibernate reads it.
    private String label;

    @SuppressWarnings("NullAway.Init") // Hibernate fills the fields.
    protected JpaRow() {}

    public JpaRow(UUID id, String label) {
        this.id = id;
        this.label = label;
    }
}
