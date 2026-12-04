package com.commerce.catalog.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commerce.catalog.catalogsecurity.models.GrantStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(
        properties = {
            // ./dev exports the local setting, and it must not change this test.
            "commerce.local-bearer.enabled=false",
            "CATALOG_IDEMPOTENCY_HMAC_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class MaintenanceListsApiTest {
    private static final String ISSUER = "http://issuer.example";
    private static final String CATEGORIES = "/api/v1/catalog/maintenance/categories";
    private static final String BRANDS = "/api/v1/catalog/maintenance/brands";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void requestWithoutTokenGetsUnauthorized() throws Exception {
        mvc.perform(get(CATEGORIES)).andExpect(status().isUnauthorized());
        mvc.perform(get(BRANDS)).andExpect(status().isUnauthorized());
    }

    @Test
    void validTokenWithoutGrantGetsForbiddenAndNoData() throws Exception {
        mvc.perform(get(CATEGORIES).with(token("no-grant-" + UUID.randomUUID())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.items").doesNotExist());
        mvc.perform(get(BRANDS).with(token("no-grant-" + UUID.randomUUID())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.items").doesNotExist());
    }

    @Test
    void revokedGrantGetsForbidden() throws Exception {
        String subject = "revoked-" + UUID.randomUUID();
        insertGrant(subject, GrantStatus.REVOKED);

        mvc.perform(get(CATEGORIES).with(token(subject))).andExpect(status().isForbidden());
    }

    @Test
    void activeMaintainerReadsAllCategoriesInIdOrderWithParents() throws Exception {
        String subject = activeMaintainer();

        JsonNode body = read(CATEGORIES + "?limit=50", subject);

        List<String> ids = new ArrayList<>();
        body.get("items").forEach(item -> ids.add(item.get("categoryId").asText()));
        assertThat(ids).hasSize(16).isSorted();
        assertThat(body.get("hasMore").asBoolean()).isFalse();
        assertThat(body.get("nextAfter").isNull()).isTrue();

        JsonNode running = byName(body.get("items"), "Running");
        JsonNode footwear = byName(body.get("items"), "Footwear");
        assertThat(running.get("parentId").asText())
                .isEqualTo(footwear.get("categoryId").asText());
        assertThat(footwear.get("parentId").isNull()).isTrue();
        JsonNode bags = byName(body.get("items"), "Bags");
        assertThat(bags.get("parentId").isNull()).isTrue();
        body.get("items")
                .forEach(item -> assertThat(item.get("parentId").asText(""))
                        .isNotEqualTo(bags.get("categoryId").asText()));
    }

    @Test
    void categoryPagesCoverEveryCategoryOnceWithoutOverlap() throws Exception {
        String subject = activeMaintainer();
        List<String> seen = new ArrayList<>();
        String after = null;
        int pages = 0;

        boolean hasMore = true;
        while (hasMore) {
            JsonNode page = read(CATEGORIES + "?limit=5" + (after == null ? "" : "&after=" + after), subject);
            page.get("items").forEach(item -> seen.add(item.get("categoryId").asText()));
            hasMore = page.get("hasMore").asBoolean();
            after = page.get("nextAfter").isNull()
                    ? null
                    : page.get("nextAfter").asText();
            assertThat(hasMore).isEqualTo(after != null);
            pages++;
        }

        assertThat(pages).isEqualTo(4);
        assertThat(seen).hasSize(16).doesNotHaveDuplicates().isSorted();
    }

    @Test
    void brandsAreListedByIdWithDefaultLimit() throws Exception {
        String subject = activeMaintainer();

        JsonNode body = read(BRANDS, subject);

        List<String> ids = new ArrayList<>();
        body.get("items").forEach(item -> ids.add(item.get("brandId").asText()));
        assertThat(ids).hasSize(9).isSorted();
        assertThat(byNameKey(body.get("items"), "On")).isNotNull();
        assertThat(body.get("hasMore").asBoolean()).isFalse();
    }

    @Test
    void brandPageStopsAtTheLimit() throws Exception {
        String subject = activeMaintainer();

        JsonNode body = read(BRANDS + "?limit=4", subject);

        assertThat(body.get("items")).hasSize(4);
        assertThat(body.get("hasMore").asBoolean()).isTrue();
        assertThat(body.get("nextAfter").asText())
                .isEqualTo(body.get("items").get(3).get("brandId").asText());
    }

    @Test
    void responsesAreNotCached() throws Exception {
        String subject = activeMaintainer();

        mvc.perform(get(CATEGORIES).with(token(subject)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(get(BRANDS).with(token(subject)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test
    void badLimitOrCursorGetsBadRequest() throws Exception {
        String subject = activeMaintainer();

        for (String query :
                List.of("?limit=0", "?limit=51", "?limit=-1", "?limit=abc", "?after=not-a-uuid", "?after=")) {
            for (String path : List.of(CATEGORIES, BRANDS)) {
                mvc.perform(get(path + query).with(token(subject)))
                        .andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                        .andExpect(jsonPath("$.type").value("urn:commerce:problem:invalid-request"));
            }
        }
    }

    @Test
    void unlistedCatalogPathStaysClosed() throws Exception {
        String subject = activeMaintainer();

        mvc.perform(get("/api/v1/catalog/maintenance/unknown").with(token(subject)))
                .andExpect(status().isForbidden());
    }

    private String activeMaintainer() {
        String subject = "maintainer-" + UUID.randomUUID();
        insertGrant(subject, GrantStatus.ACTIVE);
        return subject;
    }

    private void insertGrant(String subject, GrantStatus status) {
        Instant now = Instant.now();
        jdbc.update(
                """
                insert into catalog_maintainer_grant
                    (id, issuer, subject, status, version, created_at, updated_at, revoked_at)
                values (?, ?, ?, ?, 0, ?, ?, ?)
                """,
                UUID.randomUUID(),
                ISSUER,
                subject,
                status.name(),
                java.sql.Timestamp.from(now),
                java.sql.Timestamp.from(now),
                status == GrantStatus.REVOKED ? java.sql.Timestamp.from(now) : null);
    }

    private JwtRequestPostProcessor token(String subject) {
        return jwt().jwt(token -> token.issuer(ISSUER).subject(subject));
    }

    private JsonNode read(String uri, String subject) throws Exception {
        MvcResult result = mvc.perform(get(uri).with(token(subject)))
                .andExpect(status().isOk())
                .andReturn();
        return json.readTree(result.getResponse().getContentAsString());
    }

    private static JsonNode byName(JsonNode items, String name) {
        for (JsonNode item : items) {
            if (name.equals(item.get("name").asText())) {
                return item;
            }
        }
        throw new AssertionError("No item named " + name);
    }

    private static JsonNode byNameKey(JsonNode items, String name) {
        return byName(items, name);
    }
}
