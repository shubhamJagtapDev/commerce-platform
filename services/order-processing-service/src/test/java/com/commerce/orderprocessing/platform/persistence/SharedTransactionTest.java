package com.commerce.orderprocessing.platform.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commerce.orderprocessing.platform.PlatformDatabaseTest;
import com.commerce.orderprocessing.shared.OrderId;
import com.commerce.persistencefixture.JpaRow;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.NestedTransactionNotSupportedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** One transaction manager for JPA and {@code JdbcClient}, and the savepoint (lld.md, sections 5.1 and 5.3). */
class SharedTransactionTest extends PlatformDatabaseTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcClient db;

    private final UUID jpaId = UUID.randomUUID();
    private final UUID sqlId = UUID.randomUUID();

    @Test
    void thereIsOneTransactionManagerAndItIsForJpa() {
        assertThat(context.getBeansOfType(PlatformTransactionManager.class).values())
                .singleElement()
                .isInstanceOf(JpaTransactionManager.class);
    }

    @Test
    void aJpaWriteAndASqlWriteCommitTogether() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            insertWithJpa();
            insertWithSql(sqlId);
            // The same connection: SQL sees the JPA row before the commit.
            assertThat(jpaRows()).isOne();
        });

        assertThat(jpaRows()).isOne();
        assertThat(sqlRows(sqlId)).isOne();
    }

    @Test
    void aJpaWriteAndASqlWriteRollBackTogether() {
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
                    insertWithJpa();
                    insertWithSql(sqlId);
                    throw new IllegalStateException("a later step fails");
                }))
                .hasMessage("a later step fails");

        assertThat(jpaRows()).isZero();
        assertThat(sqlRows(sqlId)).isZero();
    }

    @Test
    void aRollbackToTheSavepointKeepsTheEarlierWrite() {
        UUID later = UUID.randomUUID();

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            insertWithSql(sqlId);
            Savepoint savepoint = Savepoint.set(db, "reserve_lines");
            insertWithSql(later);
            savepoint.rollBack();
        });

        assertThat(sqlRows(sqlId)).isOne();
        assertThat(sqlRows(later)).isZero();
    }

    /** PostgreSQL stops a transaction after an error. The savepoint makes it usable again. */
    @Test
    void aRollbackToTheSavepointRepairsTheTransactionAfterAnError() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            insertWithSql(sqlId);
            Savepoint savepoint = Savepoint.set(db, "reserve_lines");
            assertThatThrownBy(() -> insertWithSql(sqlId)).isNotNull();
            savepoint.rollBack();
            assertThat(sqlRows(sqlId)).isOne();
        });

        assertThat(sqlRows(sqlId)).isOne();
    }

    @Test
    void aSavepointNameIsOnlyAPlainWord() {
        assertThatThrownBy(() -> Savepoint.set(db, "x; DROP TABLE y")).isInstanceOf(IllegalArgumentException.class);
    }

    /** Why {@link Savepoint} exists. If this test fails one day, Spring can replace the class. */
    @Test
    void springCannotSetASavepointWithThisTransactionManager() {
        TransactionTemplate nested = new TransactionTemplate(transactions);
        nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);

        assertThatThrownBy(() -> new TransactionTemplate(transactions)
                        .executeWithoutResult(outer -> nested.executeWithoutResult(inner -> {})))
                .isInstanceOf(NestedTransactionNotSupportedException.class);
    }

    @Test
    void theDriverRefusesAnInstantSoDatabaseTimeConvertsIt() {
        Instant now = Instant.parse("2026-12-20T10:15:30.123456Z");
        String insert = "INSERT INTO platform_test.sql_row (id, label, created_at) VALUES (:id, :label, :now)";
        Map<String, Object> row = Map.of("id", sqlId, "label", sqlId.toString());

        assertThatThrownBy(() -> db.sql(insert).params(row).param("now", now).update())
                .hasStackTraceContaining("java.time.Instant");

        db.sql(insert).params(row).param("now", DatabaseTime.toDatabase(now)).update();
        // Spring fills the record by column name, with our ID type and an Instant.
        assertThat(db.sql("SELECT id, created_at FROM platform_test.sql_row WHERE id = :id")
                        .param("id", sqlId)
                        .query(SqlRow.class)
                        .single())
                .isEqualTo(new SqlRow(new OrderId(sqlId), now));
    }

    record SqlRow(OrderId id, Instant createdAt) {}

    private void insertWithJpa() {
        entityManager.persist(new JpaRow(jpaId, "jpa"));
        entityManager.flush();
    }

    private void insertWithSql(UUID id) {
        db.sql("INSERT INTO platform_test.sql_row (id, label) VALUES (:id, :label)")
                .param("id", id)
                .param("label", id.toString())
                .update();
    }

    private int jpaRows() {
        return count("SELECT count(*) FROM platform_test.jpa_row WHERE id = :id", jpaId);
    }

    private int sqlRows(UUID id) {
        return count("SELECT count(*) FROM platform_test.sql_row WHERE id = :id", id);
    }

    private int count(String sql, UUID id) {
        return db.sql(sql).param("id", id).query(Integer.class).single();
    }
}
