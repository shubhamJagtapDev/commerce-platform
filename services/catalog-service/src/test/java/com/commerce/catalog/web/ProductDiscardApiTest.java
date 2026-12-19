package com.commerce.catalog.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.commerce.catalog.catalogsecurity.models.GrantStatus;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;

/** Discard of a draft that was never published: what a maintainer sends and receives, through the Catalog HTTP API. */
@SpringBootTest(
        properties = {
            "commerce.local-bearer.enabled=false",
            "CATALOG_IDEMPOTENCY_HMAC_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class ProductDiscardApiTest extends ProductPublishTestSupport {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    @Test
    void discardOfADraftReturnsDiscardedAndALaterReadIsNotFound() throws Exception {
        String subject = activeMaintainer();
        String id = createdProductId(subject, COMPLETE);
        Counts before = counts();

        MockHttpServletResponse response = discard(subject, id, newKey(), 0);

        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(response.getHeader("Idempotency-Replayed")).isNull();
        JsonNode receipt = body(response);
        assertThat(receipt.get("operation").asString()).isEqualTo("DISCARD");
        assertThat(receipt.get("productId").asString()).isEqualTo(id);
        assertThat(receipt.get("variantId").isNull()).isTrue();
        assertThat(receipt.get("state").asString()).isEqualTo("DISCARDED");
        assertThat(receipt.get("version").asLong()).isEqualTo(1);
        assertProblem(read(subject, id), 404, "PRODUCT_NOT_FOUND");
        Counts after = counts();
        assertThat(after.products()).isEqualTo(before.products() - 1);
        assertThat(after.drafts()).isEqualTo(before.drafts() - 1);
        assertThat(after.draftVariants()).isEqualTo(before.draftVariants() - 2);
        assertThat(after.commands()).isEqualTo(before.commands() + 1);
    }

    @Test
    void retryReturnsTheStoredReceiptAndTheCommandRowStays() throws Exception {
        String subject = activeMaintainer();
        String id = createdProductId(subject, COMPLETE);
        String key = newKey();
        MockHttpServletResponse first = discard(subject, id, key, 0);
        Counts rows = counts();

        MockHttpServletResponse retry = discard(subject, id, key, 0);

        assertThat(retry.getStatus()).as(retry.getContentAsString()).isEqualTo(200);
        assertThat(retry.getHeader("Idempotency-Replayed")).isEqualTo("true");
        assertThat(body(retry)).isEqualTo(body(first));
        assertThat(body(retry).get("state").asString()).isEqualTo("DISCARDED");
        assertThat(counts()).isEqualTo(rows);
        assertThat(jdbc.queryForObject(
                        "select count(*) from product_command where product_id = ?::uuid and operation = 'DISCARD'"
                                + " and result_state = 'DISCARDED'",
                        Integer.class,
                        id))
                .isEqualTo(1);
    }

    @Test
    void sameKeyForAnotherRequestIsAConflictAndTheDiscardStays() throws Exception {
        String subject = activeMaintainer();
        String id = createdProductId(subject, COMPLETE);
        String other = createdProductId(subject, COMPLETE);
        String key = newKey();
        assertThat(discard(subject, id, key, 0).getStatus()).isEqualTo(200);

        assertProblem(discard(subject, other, key, 0), 409, "IDEMPOTENCY_CONFLICT");
        assertProblem(publish(subject, id, key, 0), 409, "IDEMPOTENCY_CONFLICT");
        assertThat(read(subject, other).getStatus()).isEqualTo(200);
    }

    @Test
    void publishedOrWithdrawnProductIsAConflictAndNothingChanges() throws Exception {
        String subject = activeMaintainer();
        String published = publishedProduct(subject, TWO_SELLABLE);
        String withdrawn = publishedProduct(subject);
        assertThat(withdrawVariant(subject, withdrawn, VARIANT, newKey(), 1).getStatus())
                .isEqualTo(200);
        JsonNode publishedBefore = body(read(subject, published));
        JsonNode withdrawnBefore = body(read(subject, withdrawn));
        Counts rows = counts();

        assertProblem(discard(subject, published, newKey(), 1), 409, "LIFECYCLE_CONFLICT");
        assertProblem(discard(subject, withdrawn, newKey(), 2), 409, "LIFECYCLE_CONFLICT");

        assertThat(body(read(subject, published))).isEqualTo(publishedBefore);
        assertThat(body(read(subject, withdrawn))).isEqualTo(withdrawnBefore);
        assertThat(counts()).isEqualTo(rows);
    }

    @Test
    void oldVersionIsAConflictWithTheCurrentVersion() throws Exception {
        String subject = activeMaintainer();
        String id = createdProductId(subject, COMPLETE);
        replace(subject, id, 0, COMPLETE);
        Counts rows = counts();

        MockHttpServletResponse response = discard(subject, id, newKey(), 0);

        assertProblem(response, 409, "VERSION_CONFLICT");
        assertThat(body(response).get("currentVersion").asLong()).isEqualTo(1);
        assertThat(counts()).isEqualTo(rows);
        assertThat(discard(subject, id, newKey(), 1).getStatus()).isEqualTo(200);
    }

    @Test
    void discardedProductCannotBeDiscardedAgainWithAnotherKey() throws Exception {
        String subject = activeMaintainer();
        String id = createdProductId(subject, COMPLETE);
        assertThat(discard(subject, id, newKey(), 0).getStatus()).isEqualTo(200);

        assertProblem(discard(subject, id, newKey(), 1), 404, "PRODUCT_NOT_FOUND");
    }

    @Test
    void checksRunInOrderProductVersionState() throws Exception {
        String subject = activeMaintainer();
        String published = publishedProduct(subject);

        assertProblem(discard(subject, UUID.randomUUID().toString(), newKey(), 9), 404, "PRODUCT_NOT_FOUND");
        assertProblem(discard(subject, published, newKey(), 9), 409, "VERSION_CONFLICT");
        assertProblem(discard(subject, published, newKey(), 1), 409, "LIFECYCLE_CONFLICT");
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
                "{\"expectedVersion\": 0, \"force\": true}"
            })
    void unreadableRequestGetsBadRequest(String request) throws Exception {
        String subject = activeMaintainer();
        String id = createdProductId(subject, COMPLETE);
        Counts rows = counts();

        assertProblem(discardRaw(subject, id, newKey(), request), 400, "INVALID_REQUEST");
        assertProblem(discard(subject, "not-an-id", newKey(), 0), 400, "INVALID_REQUEST");
        assertThat(counts()).isEqualTo(rows);
    }

    @Test
    void discardNeedsATokenAndAnActiveGrant() throws Exception {
        String id = createdProductId(activeMaintainer(), COMPLETE);
        String revoked = "revoked-" + UUID.randomUUID();
        insertGrant(revoked, GrantStatus.REVOKED);
        Counts rows = counts();

        MockHttpServletResponse anonymous = mvc.perform(post(PRODUCTS + "/" + id + "/discard")
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\": 0}"))
                .andReturn()
                .getResponse();

        assertThat(anonymous.getStatus()).isEqualTo(401);
        assertProblem(discard("stranger", id, newKey(), 0), 403, "FORBIDDEN");
        assertProblem(discard(revoked, id, newKey(), 0), 403, "FORBIDDEN");
        assertThat(counts()).isEqualTo(rows);
    }
}
