package com.commerce.catalog.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commerce.catalog.domain.DraftProposal;
import com.commerce.catalog.domain.DraftResult;
import com.commerce.catalog.domain.DraftRules;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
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

/** Direct SQL probes: the database rejects bad draft data even when the Java checks are bypassed. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers(disabledWithoutDocker = true)
class ProductDraftSchemaTest {
    private static final String RUNNING = "c06d9ed6-c9bb-4167-8b88-bc671d7d6885";
    private static final String STRIDEWELL = "37a75c04-777c-4785-8db6-7723773408bc";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    @Autowired
    private JdbcTemplate jdbc;

    private final UUID productId = UUID.randomUUID();

    @BeforeEach
    void insertProduct() {
        jdbc.update(
                "insert into product (id, state, version, created_at, updated_at) values (?, 'DRAFT', 0, now(), now())",
                productId);
    }

    @Test
    void completeDraftWithTwoOptionsIsAccepted() {
        assertThatCode(() -> {
                    insertDraft(STRIDEWELL, RUNNING, "{Size,Colour}");
                    insertVariant("{M,Red}", "800.00");
                    insertVariant("{M,Blue}", null);
                })
                .doesNotThrowAnyException();
    }

    @Test
    void unknownBrandIsRejected() {
        assertRejected(() -> insertDraft(UUID.randomUUID().toString(), RUNNING, "{}"), "brand");
    }

    @Test
    void unknownCategoryIsRejected() {
        assertRejected(() -> insertDraft(STRIDEWELL, UUID.randomUUID().toString(), "{}"), "category");
    }

    @Test
    void twoValuesForOneOptionNameAreRejected() {
        insertDraft(STRIDEWELL, RUNNING, "{Size}");

        assertRejected(() -> insertVariant("{M,Red}", null), "option_count");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"\"}", "{\"  \"}", "{NULL}"})
    void blankOptionTextIsRejected(String options) {
        assertRejected(() -> insertDraft(STRIDEWELL, RUNNING, options), "option_text");

        insertDraft(STRIDEWELL, RUNNING, "{Size}");
        assertRejected(() -> insertVariant(options, null), "option_text");
    }

    @Test
    void duplicateOptionNamesAreRejected() {
        assertRejected(() -> insertDraft(STRIDEWELL, RUNNING, "{Size,Size}"), "option_names");
    }

    @Test
    void threeOptionNamesAreRejected() {
        assertRejected(() -> insertDraft(STRIDEWELL, RUNNING, "{Size,Colour,Fit}"), "option_names");
    }

    @Test
    void duplicateOptionValuesAreRejected() {
        insertDraft(STRIDEWELL, RUNNING, "{Size}");
        insertVariant("{M}", null);

        assertRejected(() -> insertVariant("{M}", null), "option_values");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.00", "-1", "0.001", "800.123", "1000000000.00", "NaN"})
    void invalidPriceIsRejected(String price) {
        insertDraft(STRIDEWELL, RUNNING, "{}");

        assertRejected(() -> insertVariant("{}", price), "inr_amount");
    }

    @Test
    void longDescriptionThatIsNotAnObjectIsRejected() {
        insertDraft(STRIDEWELL, RUNNING, "{}");

        assertRejected(
                () -> jdbc.update(
                        "update product_draft set long_description = '[]'::jsonb where product_id = ?", productId),
                "long_description");
    }

    @Test
    void measuredLongDescriptionTextEqualsTheStoredText() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("a", "quote \" slash \\ / controls \b\f\n\r\t\u0001\u001f delete \u007f text \u00e9 \uD83D\uDC5F");
        value.put("b", List.of(0, new BigDecimal("1.50"), new BigDecimal("1E+3"), new BigDecimal("1E-5")));
        value.put("c", List.of(Map.of(), List.of(), true, new BigInteger("12345678901234567890123")));
        value.put("d", Collections.singletonMap("none", null));
        DraftProposal.Variant variant =
                new DraftProposal.Variant(UUID.randomUUID().toString(), List.of(), false, null);

        DraftResult result = new DraftRules(brand -> true, category -> true)
                .check(new DraftProposal(null, null, null, RUNNING, List.of(), value, List.of(), List.of(variant)));
        String measured = ((DraftResult.Valid) result).draft().longDescription();

        assertThat(jdbc.queryForObject("select ?::jsonb::text", String.class, measured))
                .isEqualTo(measured);
    }

    @Test
    void publicFieldsStayEmptyWhileTheProductIsADraft() {
        assertRejected(
                () -> jdbc.update("update product set name = 'Leak' where id = ?", productId),
                "product_public_content");
    }

    @Test
    void oneKeyOfOneGrantIsStoredOnce() {
        UUID grantId = UUID.randomUUID();
        jdbc.update(
                "insert into catalog_maintainer_grant (id, issuer, subject, created_at, updated_at)"
                        + " values (?, 'issuer', ?, now(), now())",
                grantId,
                grantId.toString());
        insertCommand(grantId);

        assertRejected(() -> insertCommand(grantId), "idempotency_key");
    }

    private void insertDraft(String brandId, String categoryId, String optionNames) {
        jdbc.update(
                "insert into product_draft (product_id, brand_id, category_id, image_urls, option_names)"
                        + " values (?, ?::uuid, ?::uuid, '{}', ?::option_text[])",
                productId,
                brandId,
                categoryId,
                optionNames);
    }

    private void insertVariant(String optionValues, @Nullable String price) {
        jdbc.update(
                "insert into product_draft_variant (product_id, variant_id, option_values, price, sellable)"
                        + " values (?, ?, ?::option_text[], ?::numeric, true)",
                productId,
                UUID.randomUUID(),
                optionValues,
                price);
    }

    private void insertCommand(UUID grantId) {
        jdbc.update(
                "insert into product_command (id, grant_id, idempotency_key, request_hash, operation, product_id,"
                        + " result_state, result_version, applied_at)"
                        + " values (?, ?, '0123456789abcdef', sha256('x'), 'CREATE_DRAFT', ?, 'DRAFT', 0, now())",
                UUID.randomUUID(),
                grantId,
                productId);
    }

    private static void assertRejected(Runnable change, String rule) {
        assertThatThrownBy(change::run).isInstanceOf(DataAccessException.class).hasMessageContaining(rule);
    }
}
