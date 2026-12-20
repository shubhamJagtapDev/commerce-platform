package com.commerce.orderprocessing.platform.persistence;

import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * A point inside the open transaction. A use case can undo the writes after it and keep the writes before it.
 *
 * <p>Spring's {@code PROPAGATION_NESTED} does not work with {@code JpaTransactionManager}, so this class sends the SQL.
 * Use it only where every write goes through {@code JdbcClient}: JPA would keep the removed rows in its memory.
 */
public final class Savepoint {

    private static final Pattern PLAIN_WORD = Pattern.compile("[a-z_]+");

    private final JdbcClient db;
    private final String name;

    private Savepoint(JdbcClient db, String name) {
        this.db = db;
        this.name = name;
    }

    /** The name is a constant in the code, never input. PostgreSQL accepts no parameter here. */
    public static Savepoint set(JdbcClient db, String name) {
        if (!PLAIN_WORD.matcher(name).matches()) {
            throw new IllegalArgumentException("A savepoint name has only lowercase letters and underscores");
        }
        db.sql("SAVEPOINT " + name).update();
        return new Savepoint(db, name);
    }

    /** Undoes the writes after {@link #set}. It also makes the transaction usable again after a SQL error. */
    public void rollBack() {
        db.sql("ROLLBACK TO SAVEPOINT " + name).update();
    }
}
