package com.commerce.catalog.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Direct SQL probes: the database protects public content even when the Java checks are bypassed. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers(disabledWithoutDocker = true)
class PublicContentSchemaTest {
    private static final String RUNNING = "c06d9ed6-c9bb-4167-8b88-bc671d7d6885";
    private static final String STRIDEWELL = "37a75c04-777c-4785-8db6-7723773408bc";
    private static final String PUBLISH = """
            update product set state = 'PUBLISHED', name = 'A', short_description = 'B', brand_id = ?::uuid,
                brand_name = 'Stridewell', category_id = ?::uuid, image_urls = '{}', first_published_at = now()
            where id = ?
            """;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    @Autowired
    private JdbcTemplate jdbc;

    private final UUID productId = UUID.randomUUID();

    @BeforeEach
    void insertPublishedProduct() {
        insertDraftProduct(productId);
        jdbc.update(
                "insert into product_variant (product_id, variant_id, option_names, option_values, price, sellable,"
                        + " listed) values (?, ?, '{Size}', '{M}', 800.00, true, true)",
                productId,
                UUID.randomUUID());
        jdbc.update(PUBLISH, STRIDEWELL, RUNNING, productId);
    }

    @Test
    void publicVariantCannotBeDeleted() {
        assertRejected("delete from product_variant where product_id = ?", "a public variant cannot be deleted");
    }

    @ParameterizedTest
    @ValueSource(strings = {"PUBLISHED", "WITHDRAWN"})
    void publicProductCannotBeDeleted(String state) {
        jdbc.update("update product set state = ? where id = ?", state, productId);

        assertRejected("delete from product where id = ?", "a published product cannot be deleted");
    }

    @Test
    void draftProductCanBeDeleted() {
        UUID draft = UUID.randomUUID();
        insertDraftProduct(draft);

        assertThat(jdbc.update("delete from product where id = ?", draft)).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"variant_id = gen_random_uuid()", "option_values = '{XL}'", "option_names = '{Width}'"})
    void identityAndOptionsOfAPublicVariantCannotChange(String change) {
        assertRejected(
                "update product_variant set " + change + " where product_id = ?",
                "identity and options of a public variant cannot change");
    }

    @Test
    void priceOfAPublicVariantCanChange() {
        assertThat(jdbc.update("update product_variant set price = 900 where product_id = ?", productId))
                .isEqualTo(1);
    }

    @Test
    void publishedProductCannotReturnToDraft() {
        assertRejected("update product set state = 'DRAFT' where id = ?", "product_public_content");
        assertRejected(
                "update product set state = 'DRAFT', name = null, short_description = null, brand_id = null,"
                        + " brand_name = null, category_id = null, image_urls = null, first_published_at = null"
                        + " where id = ?",
                "a published product cannot become a draft");
    }

    @Test
    void lastSellableVariantCannotStopWhileTheProductIsPublished() {
        assertRejected("update product_variant set sellable = false where product_id = ?", "no sellable variant");
    }

    @Test
    void productWithoutASellableVariantCannotBePublished() {
        UUID empty = UUID.randomUUID();
        insertDraftProduct(empty);

        assertThatThrownBy(() -> jdbc.update(PUBLISH, STRIDEWELL, RUNNING, empty))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("no sellable variant");
    }

    private void insertDraftProduct(UUID id) {
        jdbc.update(
                "insert into product (id, state, version, created_at, updated_at) values (?, 'DRAFT', 0, now(), now())",
                id);
    }

    private void assertRejected(String sql, String rule) {
        assertThatThrownBy(() -> jdbc.update(sql, productId))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining(rule);
    }
}
