package com.commerce.catalog.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.commerce.catalog.catalogsecurity.models.GrantStatus;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** First publish of a draft, through the Catalog HTTP API with PostgreSQL, and the database rules of public content. */
@SpringBootTest(
        properties = {
            "commerce.local-bearer.enabled=false",
            "CATALOG_IDEMPOTENCY_HMAC_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class ProductPublishApiTest {
    private static final String ISSUER = "http://issuer.example";
    private static final String PRODUCTS = "/api/v1/catalog/maintenance/products";
    private static final String RUNNING = "c06d9ed6-c9bb-4167-8b88-bc671d7d6885";
    private static final String STRIDEWELL = "37a75c04-777c-4785-8db6-7723773408bc";
    private static final String VARIANT = "d0087074-1f29-4ca4-ac87-3582d1770765";
    private static final String COMPLETE =
            """
            {"draft": {
              "name": "Cloud Runner",
              "shortDescription": "Everyday running shoe",
              "brandId": "%s",
              "categoryId": "%s",
              "imageUrls": ["https://img.example/front.png"],
              "longDescription": {"care": {"wash": "cold"}},
              "optionNames": ["Size", "Colour"],
              "variants": [
                {"variantId": "%s", "optionValues": ["M", "Red"], "sellable": true,
                 "price": {"amount": "800.5", "currency": "INR"}},
                {"variantId": "%s", "optionValues": ["L", "Red"], "sellable": false}
              ]
            }}""".formatted(STRIDEWELL, RUNNING, VARIANT, "0e5f1b52-3b50-4d3b-8a4a-5d4a0a1c2b11");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void publishMakesTheWholeOfferPublicAndKeepsTheDraft() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);

        MockHttpServletResponse response = publish(subject, productId, newKey(), 0);

        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(response.getHeader("Idempotency-Replayed")).isNull();
        JsonNode receipt = body(response);
        assertThat(receipt.get("operation").asString()).isEqualTo("PUBLISH");
        assertThat(receipt.get("productId").asString()).isEqualTo(productId);
        assertThat(receipt.get("variantId").isNull()).isTrue();
        assertThat(receipt.get("state").asString()).isEqualTo("PUBLISHED");
        assertThat(receipt.get("version").asLong()).isEqualTo(1);

        JsonNode product = body(read(subject, productId));
        assertThat(product.get("state").asString()).isEqualTo("PUBLISHED");
        assertThat(product.get("version").asLong()).isEqualTo(1);
        assertThat(product.get("firstPublishedAt").isNull()).isFalse();
        assertThat(product.get("public")).isEqualTo(json.readTree("""
                {"name": "Cloud Runner", "shortDescription": "Everyday running shoe",
                 "brandId": "%s", "brandName": "Stridewell", "categoryId": "%s",
                 "imageUrls": ["https://img.example/front.png"],
                 "longDescription": {"care": {"wash": "cold"}},
                 "optionNames": ["Size", "Colour"],
                 "variants": [
                   {"variantId": "0e5f1b52-3b50-4d3b-8a4a-5d4a0a1c2b11", "optionValues": ["L", "Red"],
                    "sellable": false, "price": null},
                   {"variantId": "%s", "optionValues": ["M", "Red"], "sellable": true,
                    "price": {"amount": "800.50", "currency": "INR"}}
                 ]}""".formatted(STRIDEWELL, RUNNING, VARIANT)));
        assertThat(product.get("draft").get("name").asString()).isEqualTo("Cloud Runner");
    }

    @Test
    void publishWithoutImagesAndLongDescriptionSucceeds() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(
                subject,
                draft("\"name\": \"A\", \"shortDescription\": \"B\", \"brandId\": \"" + STRIDEWELL
                        + "\", \"variants\": [" + sellableVariant() + "]"));

        assertThat(publish(subject, productId, newKey(), 0).getStatus()).isEqualTo(200);

        JsonNode published = body(read(subject, productId)).get("public");
        assertThat(published.get("imageUrls")).isEmpty();
        assertThat(published.get("longDescription").isNull()).isTrue();
        assertThat(published.get("optionNames")).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "'\"shortDescription\": \"B\", \"brandId\": \"BRAND\"'|name REQUIRED",
                "'\"name\": \"A\", \"brandId\": \"BRAND\"'|shortDescription REQUIRED",
                "'\"name\": \"A\", \"shortDescription\": \"B\"'|brandId REQUIRED",
            })
    void incompleteDraftIsRefusedWithAFieldListAndNothingChanges(String fields, String violation) throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(
                subject, draft(fields.replace("BRAND", STRIDEWELL) + ", \"variants\": [" + sellableVariant() + "]"));

        assertIncomplete(subject, productId, List.of(violation));
    }

    @Test
    void draftWithoutASellableVariantOrWithoutItsPriceIsRefused() throws Exception {
        String subject = activeMaintainer();
        String named = "\"name\": \"A\", \"shortDescription\": \"B\", \"brandId\": \"" + STRIDEWELL + "\", ";
        String unsellable =
                "{\"variantId\": \"11111111-1111-4111-8111-111111111111\", \"optionValues\": [\"S\"], \"sellable\": false}";
        String noPrice =
                "{\"variantId\": \"22222222-2222-4222-8222-222222222222\", \"optionValues\": [\"L\"], \"sellable\": true}";

        assertIncomplete(
                subject,
                createdProductId(
                        subject, draft(named + "\"optionNames\": [\"Size\"], \"variants\": [" + unsellable + "]")),
                List.of("variants REQUIRED"));
        assertIncomplete(
                subject,
                createdProductId(
                        subject,
                        draft(named + "\"optionNames\": [\"Size\"], \"variants\": [" + unsellable + "," + noPrice
                                + "]")),
                List.of("variants[1].price.amount REQUIRED"));
    }

    @Test
    void everyMissingFieldIsListedAtOnce() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, draft("\"variants\": [" + noPriceVariant() + "]"));

        assertIncomplete(
                subject,
                productId,
                List.of(
                        "name REQUIRED",
                        "shortDescription REQUIRED",
                        "brandId REQUIRED",
                        "variants[0].price.amount REQUIRED"));
    }

    @Test
    @Timeout(30)
    void readerSeesNoPublicContentBeforeTheCommitAndAllOfItAfter() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);
        int variantsBefore = count("product_variant");
        jdbc.execute("create function pause_command() returns trigger language plpgsql as"
                + " $$ begin perform pg_advisory_xact_lock(4242); return new; end $$");
        jdbc.execute("create trigger pause_command before insert on product_command"
                + " for each row execute function pause_command()");
        try (ExecutorService caller = Executors.newSingleThreadExecutor();
                Connection gate = dataSource.getConnection()) {
            gate.createStatement().execute("select pg_advisory_lock(4242)");
            try {
                // Every write of the publish has happened when the command row waits for the gate.
                Future<MockHttpServletResponse> command = caller.submit(() -> publish(subject, productId, newKey(), 0));
                awaitBlockedCommands(1);

                JsonNode before = body(read(subject, productId));
                assertThat(before.get("state").asString()).isEqualTo("DRAFT");
                assertThat(before.get("public").isNull()).isTrue();
                assertThat(count("product_variant")).isEqualTo(variantsBefore);

                gate.createStatement().execute("select pg_advisory_unlock(4242)");
                assertThat(command.get(10, TimeUnit.SECONDS).getStatus()).isEqualTo(200);
            } finally {
                // The pool keeps the connection, so the session lock must be released here.
                gate.createStatement().execute("select pg_advisory_unlock_all()");
            }
        } finally {
            jdbc.execute("drop trigger pause_command on product_command");
            jdbc.execute("drop function pause_command()");
        }

        JsonNode after = body(read(subject, productId));
        assertThat(after.get("state").asString()).isEqualTo("PUBLISHED");
        assertThat(after.get("public").get("variants")).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"product", "product_variant", "product_command"})
    void failureAtEachWriteLeavesTheProductADraft(String failingTable) throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);
        String key = newKey();
        JsonNode draftBefore = body(read(subject, productId));
        Counts before = counts();
        String event = "product".equals(failingTable) ? "update" : "insert";

        jdbc.execute("create function fail_write() returns trigger language plpgsql as"
                + " $$ begin raise exception 'injected failure'; end $$");
        jdbc.execute("create trigger fail_write before " + event + " on " + failingTable
                + " for each row execute function fail_write()");
        try {
            assertThatThrownBy(() -> publish(subject, productId, key, 0)).hasStackTraceContaining("injected failure");
        } finally {
            jdbc.execute("drop trigger fail_write on " + failingTable);
            jdbc.execute("drop function fail_write()");
        }

        assertThat(body(read(subject, productId))).isEqualTo(draftBefore);
        assertThat(counts()).isEqualTo(before);
        assertThat(publish(subject, productId, key, 0).getStatus()).isEqualTo(200);
    }

    @Test
    void retryReturnsTheStoredReceiptAndPublishesOnce() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);
        String key = newKey();
        MockHttpServletResponse first = publish(subject, productId, key, 0);
        Counts after = counts();

        MockHttpServletResponse retry = publish(subject, productId, key, 0);

        assertThat(retry.getStatus()).isEqualTo(200);
        assertThat(retry.getHeader("Idempotency-Replayed")).isEqualTo("true");
        assertThat(body(retry)).isEqualTo(body(first));
        assertThat(counts()).isEqualTo(after);
        assertThat(body(read(subject, productId)).get("version").asLong()).isEqualTo(1);
    }

    @Test
    void samePublishTwiceAtOnceIsAppliedOnce() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);
        String key = newKey();
        int variantsBefore = count("product_variant");
        List<MockHttpServletResponse> responses = new ArrayList<>();

        try (ExecutorService callers = Executors.newFixedThreadPool(2)) {
            Callable<MockHttpServletResponse> command = () -> publish(subject, productId, key, 0);
            for (Future<MockHttpServletResponse> result : callers.invokeAll(List.of(command, command))) {
                responses.add(result.get(10, TimeUnit.SECONDS));
            }
        }

        assertThat(responses).extracting(MockHttpServletResponse::getStatus).containsExactly(200, 200);
        assertThat(body(responses.get(0))).isEqualTo(body(responses.get(1)));
        assertThat(count("product_variant")).isEqualTo(variantsBefore + 2);
        assertThat(body(read(subject, productId)).get("version").asLong()).isEqualTo(1);
    }

    @Test
    void sameKeyForAnotherRequestIsAConflict() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);
        String otherProductId = createdProductId(subject, COMPLETE);
        String key = newKey();
        publish(subject, productId, key, 0);

        assertProblem(publish(subject, otherProductId, key, 0), 409, "IDEMPOTENCY_CONFLICT");
        assertThat(body(read(subject, otherProductId)).get("state").asString()).isEqualTo("DRAFT");
    }

    @Test
    void oldVersionIsAConflictWithTheCurrentVersion() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);
        Counts before = counts();

        MockHttpServletResponse response = publish(subject, productId, newKey(), 3);

        assertProblem(response, 409, "VERSION_CONFLICT");
        assertThat(body(response).get("currentVersion").asLong()).isZero();
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void withdrawnProductCannotBePublished() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);
        publish(subject, productId, newKey(), 0);
        jdbc.update("update product set state = 'WITHDRAWN', version = version + 1 where id = ?::uuid", productId);
        Counts before = counts();

        MockHttpServletResponse response = publish(subject, productId, newKey(), 2);

        assertProblem(response, 409, "LIFECYCLE_CONFLICT");
        assertThat(body(response).get("type").asString()).isEqualTo("urn:commerce:problem:lifecycle-conflict");
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void publishChecksTheProductThenTheKeyAndVersionThenTheState() throws Exception {
        String subject = activeMaintainer();
        String incomplete = createdProductId(subject, draft("\"variants\": [" + sellableVariant() + "]"));

        assertProblem(publish(subject, UUID.randomUUID().toString(), newKey(), 0), 404, "PRODUCT_NOT_FOUND");
        assertProblem(publish(subject, incomplete, newKey(), 7), 409, "VERSION_CONFLICT");
        assertProblem(publish(subject, incomplete, newKey(), 0), 422, "PUBLICATION_INCOMPLETE");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "{",
                "{}",
                "{\"expectedVersion\": null}",
                "{\"expectedVersion\": -1}",
                "{\"expectedVersion\": \"0\"}",
                "{\"expectedVersion\": 0.5}",
                "{\"expectedVersion\": 0, \"draft\": {}}"
            })
    void unreadableRequestGetsBadRequest(String request) throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);

        assertProblem(publishRaw(subject, productId, newKey(), request), 400, "INVALID_REQUEST");
        assertProblem(publishRaw(subject, "not-an-id", newKey(), "{\"expectedVersion\": 0}"), 400, "INVALID_REQUEST");
    }

    @Test
    void publishNeedsAToken() throws Exception {
        MockHttpServletResponse response = mvc.perform(post(PRODUCTS + "/" + UUID.randomUUID() + "/publish")
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\": 0}"))
                .andReturn()
                .getResponse();

        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    void publishNeedsAnActiveGrantEvenForAnUnknownProduct() throws Exception {
        String productId = createdProductId(activeMaintainer(), COMPLETE);
        String revoked = "revoked-" + UUID.randomUUID();
        insertGrant(revoked, GrantStatus.REVOKED);
        int variantsBefore = count("product_variant");

        assertProblem(publish("stranger", productId, newKey(), 0), 403, "FORBIDDEN");
        assertProblem(publish(revoked, UUID.randomUUID().toString(), newKey(), 0), 403, "FORBIDDEN");
        assertProblem(publishRaw(revoked, productId, "short", "{"), 403, "FORBIDDEN");
        assertThat(count("product_variant")).isEqualTo(variantsBefore);
    }

    @Test
    void grantRevokedWhilePublishWaitsMeansNoChange() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);
        Counts before = counts();

        try (ExecutorService caller = Executors.newSingleThreadExecutor();
                Connection revocation = dataSource.getConnection()) {
            revocation.setAutoCommit(false);
            update(
                    revocation,
                    "update catalog_maintainer_grant set status = 'REVOKED', revoked_at = now() where subject = ?",
                    subject);
            Future<MockHttpServletResponse> command = caller.submit(() -> publish(subject, productId, newKey(), 0));
            awaitBlockedCommands(1);
            revocation.commit();

            assertProblem(command.get(10, TimeUnit.SECONDS), 403, "FORBIDDEN");
        }
        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.queryForObject("select state from product where id = ?::uuid", String.class, productId))
                .isEqualTo("DRAFT");
    }

    @Test
    void publishThatWinsTheGrantLockCommitsBeforeALaterRevocation() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);

        assertThat(publish(subject, productId, newKey(), 0).getStatus()).isEqualTo(200);
        jdbc.update(
                "update catalog_maintainer_grant set status = 'REVOKED', revoked_at = now() where subject = ?",
                subject);

        assertThat(jdbc.queryForObject("select state from product where id = ?::uuid", String.class, productId))
                .isEqualTo("PUBLISHED");
    }

    @Test
    void databaseRejectsDeletionOfPublicContent() throws Exception {
        String productId = publishedProduct();

        assertRejected("delete from product_variant where product_id = ?::uuid", productId);
        assertThatThrownBy(() -> jdbc.update("delete from product where id = ?::uuid", productId))
                .hasMessageContaining("a published product cannot be deleted");
        assertRejected("delete from product_variant where product_id = ?::uuid and sellable", productId);
    }

    @Test
    void databaseRejectsAChangeOfTheIdentityOrOptionsOfAPublicVariant() throws Exception {
        String productId = publishedProduct();

        assertRejected(
                "update product_variant set variant_id = gen_random_uuid() where product_id = ?::uuid", productId);
        assertRejected("update product_variant set option_values = '{XL,Red}' where product_id = ?::uuid", productId);
        assertRejected(
                "update product_variant set option_names = '{Width,Colour}' where product_id = ?::uuid", productId);
        assertThat(jdbc.update(
                        "update product_variant set price = 900 where product_id = ?::uuid and sellable", productId))
                .isEqualTo(1);
    }

    @Test
    void databaseRejectsAReturnToDraftAndAPublishedProductWithoutASellableVariant() throws Exception {
        String productId = publishedProduct();

        assertRejected("update product set state = 'DRAFT' where id = ?::uuid", productId);
        assertRejected(
                "update product set state = 'DRAFT', name = null, short_description = null, brand_id = null,"
                        + " brand_name = null, category_id = null, image_urls = null, first_published_at = null"
                        + " where id = ?::uuid",
                productId);
        assertRejected(
                "update product_variant set sellable = false where product_id = ?::uuid and sellable", productId);
    }

    @Test
    void databaseRejectsAPublishedProductThatHasNoVariant() {
        UUID productId = UUID.randomUUID();
        jdbc.update(
                "insert into product (id, state, version, created_at, updated_at) values (?, 'DRAFT', 0, now(), now())",
                productId);

        assertThatThrownBy(() -> jdbc.update("""
                        update product set state = 'PUBLISHED', name = 'A', short_description = 'B', brand_id = ?::uuid,
                            brand_name = 'Stridewell', category_id = ?::uuid, image_urls = '{}',
                            first_published_at = now() where id = ?
                        """, STRIDEWELL, RUNNING, productId))
                .hasMessageContaining("no sellable variant");
    }

    private void assertIncomplete(String subject, String productId, List<String> expected) throws Exception {
        Counts before = counts();

        MockHttpServletResponse response = publish(subject, productId, newKey(), 0);

        assertProblem(response, 422, "PUBLICATION_INCOMPLETE");
        JsonNode problem = body(response);
        assertThat(problem.get("type").asString()).isEqualTo("urn:commerce:problem:publication-incomplete");
        List<String> violations = new ArrayList<>();
        problem.get("violations")
                .forEach(violation -> violations.add(violation.get("field").asString() + " "
                        + violation.get("code").asString()));
        assertThat(violations).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(counts()).isEqualTo(before);
        JsonNode product = body(read(subject, productId));
        assertThat(product.get("state").asString()).isEqualTo("DRAFT");
        assertThat(product.get("version").asLong()).isZero();
        assertThat(product.get("public").isNull()).isTrue();
    }

    private String publishedProduct() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);
        assertThat(publish(subject, productId, newKey(), 0).getStatus()).isEqualTo(200);
        return productId;
    }

    private void assertRejected(String sql, String productId) {
        assertThatThrownBy(() -> jdbc.update(sql, productId)).isInstanceOf(Exception.class);
        assertThat(jdbc.queryForObject("select state from product where id = ?::uuid", String.class, productId))
                .isEqualTo("PUBLISHED");
    }

    private MockHttpServletResponse publish(String subject, String productId, String key, long expectedVersion)
            throws Exception {
        return publishRaw(subject, productId, key, "{\"expectedVersion\": " + expectedVersion + "}");
    }

    private MockHttpServletResponse publishRaw(String subject, String productId, String key, String request)
            throws Exception {
        return mvc.perform(post(PRODUCTS + "/" + productId + "/publish")
                        .with(token(subject))
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andReturn()
                .getResponse();
    }

    private String createdProductId(String subject, String request) throws Exception {
        MockHttpServletResponse response = mvc.perform(post(PRODUCTS)
                        .with(token(subject))
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andReturn()
                .getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
        return body(response).get("productId").asString();
    }

    private MockHttpServletResponse read(String subject, String productId) throws Exception {
        return mvc.perform(get(PRODUCTS + "/" + productId).with(token(subject)))
                .andReturn()
                .getResponse();
    }

    private JsonNode body(MockHttpServletResponse response) throws Exception {
        return json.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private void assertProblem(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(body(response).get("code").asString()).isEqualTo(code);
    }

    private void awaitBlockedCommands(int expected) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            Integer blocked = jdbc.queryForObject(
                    "select count(*) from pg_stat_activity where cardinality(pg_blocking_pids(pid)) > 0",
                    Integer.class);
            if (blocked != null && blocked >= expected) {
                return;
            }
            Thread.onSpinWait();
        }
        throw new AssertionError("The commands did not wait for a lock");
    }

    private static void update(Connection connection, String sql, String parameter) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, parameter);
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
    }

    private static String draft(String fields) {
        return "{\"draft\": {\"categoryId\": \"" + RUNNING + "\", " + fields + "}}";
    }

    private static String sellableVariant() {
        return "{\"variantId\": \"" + UUID.randomUUID() + "\", \"optionValues\": [], \"sellable\": true,"
                + " \"price\": {\"amount\": \"10.00\", \"currency\": \"INR\"}}";
    }

    private static String noPriceVariant() {
        return "{\"variantId\": \"" + UUID.randomUUID() + "\", \"optionValues\": [], \"sellable\": true}";
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }

    private Counts counts() {
        return new Counts(
                count("product"),
                count("product_draft"),
                count("product_draft_variant"),
                count("product_variant"),
                count("product_command"));
    }

    private int count(String table) {
        Integer rows = jdbc.queryForObject("select count(*) from " + table, Integer.class);
        return rows == null ? 0 : rows;
    }

    private record Counts(int products, int drafts, int draftVariants, int publicVariants, int commands) {}

    private String activeMaintainer() {
        String subject = "maintainer-" + UUID.randomUUID();
        insertGrant(subject, GrantStatus.ACTIVE);
        return subject;
    }

    private void insertGrant(String subject, GrantStatus status) {
        Timestamp now = Timestamp.from(Instant.now());
        @Nullable Timestamp revokedAt = status == GrantStatus.REVOKED ? now : null;
        jdbc.update("""
                insert into catalog_maintainer_grant
                    (id, issuer, subject, status, version, created_at, updated_at, revoked_at)
                values (?, ?, ?, ?, 0, ?, ?, ?)
                """, UUID.randomUUID(), ISSUER, subject, status.name(), now, now, revokedAt);
    }

    private JwtRequestPostProcessor token(String subject) {
        return jwt().jwt(token -> token.issuer(ISSUER).subject(subject));
    }
}
