package com.commerce.catalog.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.commerce.catalog.catalogsecurity.models.GrantStatus;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The requests, assertions, and database helpers of the publish and withdraw tests. Each test class has its own
 * database.
 */
abstract class ProductPublishTestSupport {
    static final String ISSUER = "http://issuer.example";
    static final String PRODUCTS = "/api/v1/catalog/maintenance/products";
    static final String RUNNING = "c06d9ed6-c9bb-4167-8b88-bc671d7d6885";
    static final String STRIDEWELL = "37a75c04-777c-4785-8db6-7723773408bc";
    static final String VARIANT = "d0087074-1f29-4ca4-ac87-3582d1770765";
    static final String LARGE = "0e5f1b52-3b50-4d3b-8a4a-5d4a0a1c2b11";
    static final String COMPLETE = """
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
            }}""".formatted(STRIDEWELL, RUNNING, VARIANT, LARGE);
    /** COMPLETE, but size L is also sellable, for 900 INR. */
    static final String TWO_SELLABLE = COMPLETE.replace(
            "\"sellable\": false}", "\"sellable\": true, \"price\": {\"amount\": \"900.00\", \"currency\": \"INR\"}}");

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DataSource dataSource;

    final ObjectMapper json = new ObjectMapper();

    MockHttpServletResponse publish(String subject, String productId, String key, long expectedVersion)
            throws Exception {
        return publishRaw(subject, productId, key, "{\"expectedVersion\": " + expectedVersion + "}");
    }

    MockHttpServletResponse publishRaw(String subject, String productId, String key, String request) throws Exception {
        return command(subject, PRODUCTS + "/" + productId + "/publish", key, request);
    }

    MockHttpServletResponse withdrawVariant(
            String subject, String productId, String variantId, String key, long expectedVersion) throws Exception {
        return withdrawVariantRaw(subject, productId, variantId, key, "{\"expectedVersion\": " + expectedVersion + "}");
    }

    MockHttpServletResponse withdrawVariantRaw(
            String subject, String productId, String variantId, String key, String request) throws Exception {
        return command(subject, PRODUCTS + "/" + productId + "/variants/" + variantId + "/withdraw", key, request);
    }

    MockHttpServletResponse discard(String subject, String productId, String key, long expectedVersion)
            throws Exception {
        return discardRaw(subject, productId, key, "{\"expectedVersion\": " + expectedVersion + "}");
    }

    MockHttpServletResponse discardRaw(String subject, String productId, String key, String request) throws Exception {
        return command(subject, PRODUCTS + "/" + productId + "/discard", key, request);
    }

    private MockHttpServletResponse command(String subject, String path, String key, String request) throws Exception {
        return mvc.perform(post(path)
                        .with(token(subject))
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andReturn()
                .getResponse();
    }

    void replace(String subject, String productId, long version, String request) throws Exception {
        var payload = (ObjectNode) json.readTree(request);
        payload.put("expectedVersion", version);
        MockHttpServletResponse response = mvc.perform(put(PRODUCTS + "/" + productId + "/draft")
                        .with(token(subject))
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload.toString()))
                .andReturn()
                .getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
    }

    String publishedProduct(String subject) throws Exception {
        return publishedProduct(subject, COMPLETE);
    }

    /** A product at version 1, published from the given create request. */
    String publishedProduct(String subject, String request) throws Exception {
        String id = createdProductId(subject, request);
        assertThat(publish(subject, id, newKey(), 0).getStatus()).isEqualTo(200);
        return id;
    }

    String createdProductId(String subject, String request) throws Exception {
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

    MockHttpServletResponse read(String subject, String productId) throws Exception {
        return mvc.perform(get(PRODUCTS + "/" + productId).with(token(subject)))
                .andReturn()
                .getResponse();
    }

    JsonNode body(MockHttpServletResponse response) throws Exception {
        return json.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    void assertProblem(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(body(response).get("code").asString()).isEqualTo(code);
    }

    static String draft(String fields) {
        return "{\"draft\": {\"categoryId\": \"" + RUNNING + "\", " + fields + "}}";
    }

    static String sellableVariant() {
        return "{\"variantId\": \"" + UUID.randomUUID() + "\", \"optionValues\": [], \"sellable\": true,"
                + " \"price\": {\"amount\": \"10.00\", \"currency\": \"INR\"}}";
    }

    static String noPriceVariant() {
        return "{\"variantId\": \"" + UUID.randomUUID() + "\", \"optionValues\": [], \"sellable\": true}";
    }

    static String newKey() {
        return UUID.randomUUID().toString();
    }

    Counts counts() {
        return new Counts(
                count("product"),
                count("product_draft"),
                count("product_draft_variant"),
                count("product_variant"),
                count("product_command"));
    }

    int count(String table) {
        Integer rows = jdbc.queryForObject("select count(*) from " + table, Integer.class);
        return rows == null ? 0 : rows;
    }

    record Counts(int products, int drafts, int draftVariants, int publicVariants, int commands) {}

    String activeMaintainer() {
        String subject = "maintainer-" + UUID.randomUUID();
        insertGrant(subject, GrantStatus.ACTIVE);
        return subject;
    }

    void insertGrant(String subject, GrantStatus status) {
        Timestamp now = Timestamp.from(Instant.now());
        @Nullable Timestamp revokedAt = status == GrantStatus.REVOKED ? now : null;
        jdbc.update("""
                insert into catalog_maintainer_grant
                    (id, issuer, subject, status, version, created_at, updated_at, revoked_at)
                values (?, ?, ?, ?, 0, ?, ?, ?)
                """, UUID.randomUUID(), ISSUER, subject, status.name(), now, now, revokedAt);
    }

    JwtRequestPostProcessor token(String subject) {
        return jwt().jwt(token -> token.issuer(ISSUER).subject(subject));
    }

    void awaitBlockedCommands(int expected) {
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

    static void update(Connection connection, String sql, String parameter) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, parameter);
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
    }
}
