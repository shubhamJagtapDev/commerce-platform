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
import tools.jackson.databind.node.ObjectNode;

/** Withdrawal of one public variant: what a maintainer sends and receives, through the Catalog HTTP API. */
@SpringBootTest(
        properties = {
            "commerce.local-bearer.enabled=false",
            "CATALOG_IDEMPOTENCY_HMAC_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class ProductWithdrawVariantApiTest extends ProductPublishTestSupport {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    private static final String SIZE_L_ONLY = """
            {"draft": {
              "name": "Cloud Runner",
              "shortDescription": "Everyday running shoe",
              "brandId": "%s",
              "categoryId": "%s",
              "optionNames": ["Size", "Colour"],
              "variants": [
                {"variantId": "%s", "optionValues": ["L", "Red"], "sellable": true,
                 "price": {"amount": "900.00", "currency": "INR"}}
              ]
            }}""".formatted(STRIDEWELL, RUNNING, LARGE);

    @Test
    void withdrawalOfOneOfTwoSellableVariantsKeepsTheProductPublished() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject, TWO_SELLABLE);

        MockHttpServletResponse response = withdrawVariant(subject, id, VARIANT, newKey(), 1);

        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(response.getHeader("Idempotency-Replayed")).isNull();
        JsonNode receipt = body(response);
        assertThat(receipt.get("operation").asString()).isEqualTo("WITHDRAW_VARIANT");
        assertThat(receipt.get("productId").asString()).isEqualTo(id);
        assertThat(receipt.get("variantId").asString()).isEqualTo(VARIANT);
        assertThat(receipt.get("state").asString()).isEqualTo("PUBLISHED");
        assertThat(receipt.get("version").asLong()).isEqualTo(2);

        JsonNode product = body(read(subject, id));
        assertThat(product.get("state").asString()).isEqualTo("PUBLISHED");
        assertThat(product.get("version").asLong()).isEqualTo(2);
        // Variants are in ID order: L (0e5f…) first, then M (d008…).
        assertThat(product.at("/public/variants/0/sellable").asBoolean()).isTrue();
        assertThat(product.at("/public/variants/1/variantId").asString()).isEqualTo(VARIANT);
        assertThat(product.at("/public/variants/1/sellable").asBoolean()).isFalse();
        assertThat(product.at("/public/variants/1/price/amount").asString()).isEqualTo("800.50");
    }

    @Test
    void withdrawalOfSizeMThenSizeLWithdrawsTheProductWithTheLastOne() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject, TWO_SELLABLE);

        assertThat(body(withdrawVariant(subject, id, VARIANT, newKey(), 1))
                        .get("state")
                        .asString())
                .isEqualTo("PUBLISHED");
        MockHttpServletResponse last = withdrawVariant(subject, id, LARGE, newKey(), 2);

        assertThat(last.getStatus()).as(last.getContentAsString()).isEqualTo(200);
        JsonNode receipt = body(last);
        assertThat(receipt.get("variantId").asString()).isEqualTo(LARGE);
        assertThat(receipt.get("state").asString()).isEqualTo("WITHDRAWN");
        assertThat(receipt.get("version").asLong()).isEqualTo(3);
        JsonNode product = body(read(subject, id));
        assertThat(product.get("state").asString()).isEqualTo("WITHDRAWN");
        assertThat(product.get("version").asLong()).isEqualTo(3);
        assertThat(product.at("/public/variants/0/sellable").asBoolean()).isFalse();
        assertThat(product.at("/public/variants/1/sellable").asBoolean()).isFalse();
    }

    @Test
    void otherPrivateDraftEditsStayPrivateAndUnchanged() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject, TWO_SELLABLE);
        replace(
                subject,
                id,
                1,
                TWO_SELLABLE.replace("Cloud Runner", "Runner II").replace("900.00", "950.00"));
        JsonNode before = body(read(subject, id));

        assertThat(withdrawVariant(subject, id, VARIANT, newKey(), 2).getStatus())
                .isEqualTo(200);

        JsonNode after = body(read(subject, id));
        ObjectNode expectedPublic = (ObjectNode) before.get("public").deepCopy();
        ((ObjectNode) expectedPublic.at("/variants/1")).put("sellable", false);
        assertThat(after.get("public")).isEqualTo(expectedPublic);
        assertThat(after.at("/public/name").asString()).isEqualTo("Cloud Runner");
        assertThat(after.at("/public/variants/0/price/amount").asString()).isEqualTo("900.00");
        ObjectNode expectedDraft = (ObjectNode) before.get("draft").deepCopy();
        ((ObjectNode) expectedDraft.at("/variants/1")).put("sellable", false);
        assertThat(after.get("draft")).isEqualTo(expectedDraft);
        assertThat(after.at("/draft/name").asString()).isEqualTo("Runner II");
        assertThat(after.at("/draft/variants/0/price/amount").asString()).isEqualTo("950.00");
    }

    @Test
    void withdrawnVariantStaysOffSaleAfterTheNextPublish() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject, TWO_SELLABLE);
        withdrawVariant(subject, id, VARIANT, newKey(), 1);

        assertThat(publish(subject, id, newKey(), 2).getStatus()).isEqualTo(200);

        JsonNode product = body(read(subject, id));
        assertThat(product.at("/public/variants/1/variantId").asString()).isEqualTo(VARIANT);
        assertThat(product.at("/public/variants/1/sellable").asBoolean()).isFalse();
    }

    @Test
    void variantMissingFromTheDraftIsNotAddedToIt() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject, TWO_SELLABLE);
        // The draft drops size M, but M stays public until the next publish.
        replace(subject, id, 1, SIZE_L_ONLY);
        JsonNode draftBefore = body(read(subject, id)).get("draft");
        assertThat(draftBefore.get("variants")).hasSize(1);

        MockHttpServletResponse response = withdrawVariant(subject, id, VARIANT, newKey(), 2);

        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        JsonNode after = body(read(subject, id));
        assertThat(after.get("draft")).isEqualTo(draftBefore);
        assertThat(after.at("/public/variants/1/sellable").asBoolean()).isFalse();
    }

    @Test
    void variantThatIsNotSellableIsAConflictAndNothingChanges() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject);
        Counts rows = counts();
        JsonNode before = body(read(subject, id));

        // Size L is public, but was never sellable.
        assertProblem(withdrawVariant(subject, id, LARGE, newKey(), 1), 409, "LIFECYCLE_CONFLICT");

        assertThat(body(read(subject, id))).isEqualTo(before);
        assertThat(counts()).isEqualTo(rows);
    }

    @Test
    void variantRemovedByAPublishIsNotSellableAndIsAConflict() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject, TWO_SELLABLE);
        replace(subject, id, 1, SIZE_L_ONLY);
        assertThat(publish(subject, id, newKey(), 2).getStatus()).isEqualTo(200);

        assertProblem(withdrawVariant(subject, id, VARIANT, newKey(), 3), 409, "LIFECYCLE_CONFLICT");
    }

    @Test
    void productThatIsNotPublishedIsAConflict() throws Exception {
        String subject = activeMaintainer();
        String draft = createdProductId(subject, TWO_SELLABLE);
        String withdrawn = publishedProduct(subject);
        assertThat(body(withdrawVariant(subject, withdrawn, VARIANT, newKey(), 1))
                        .get("state")
                        .asString())
                .isEqualTo("WITHDRAWN");
        Counts rows = counts();

        assertProblem(withdrawVariant(subject, draft, VARIANT, newKey(), 0), 409, "LIFECYCLE_CONFLICT");
        assertProblem(withdrawVariant(subject, withdrawn, VARIANT, newKey(), 2), 409, "LIFECYCLE_CONFLICT");
        assertThat(counts()).isEqualTo(rows);
    }

    @Test
    void unknownProductOrVariantIsNotFound() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject);
        String draftOnly = UUID.randomUUID().toString();
        replace(subject, id, 1, COMPLETE.replace(LARGE, draftOnly));
        Counts rows = counts();

        assertProblem(
                withdrawVariant(subject, UUID.randomUUID().toString(), VARIANT, newKey(), 0), 404, "PRODUCT_NOT_FOUND");
        MockHttpServletResponse unknown =
                withdrawVariant(subject, id, UUID.randomUUID().toString(), newKey(), 2);
        assertProblem(unknown, 404, "VARIANT_NOT_FOUND");
        assertThat(body(unknown).get("type").asString()).isEqualTo("urn:commerce:problem:variant-not-found");
        // A variant that only the draft has is not public yet.
        assertProblem(withdrawVariant(subject, id, draftOnly, newKey(), 2), 404, "VARIANT_NOT_FOUND");
        assertThat(counts()).isEqualTo(rows);
    }

    @Test
    void checksRunInOrderProductVersionStateVariantSale() throws Exception {
        String subject = activeMaintainer();
        String draft = createdProductId(subject, COMPLETE);
        String published = publishedProduct(subject);
        String unknown = UUID.randomUUID().toString();

        assertProblem(withdrawVariant(subject, unknown, unknown, newKey(), 9), 404, "PRODUCT_NOT_FOUND");
        assertProblem(withdrawVariant(subject, draft, unknown, newKey(), 9), 409, "VERSION_CONFLICT");
        assertProblem(withdrawVariant(subject, draft, unknown, newKey(), 0), 409, "LIFECYCLE_CONFLICT");
        assertProblem(withdrawVariant(subject, published, unknown, newKey(), 1), 404, "VARIANT_NOT_FOUND");
        assertProblem(withdrawVariant(subject, published, LARGE, newKey(), 1), 409, "LIFECYCLE_CONFLICT");
    }

    @Test
    void retryReturnsTheStoredReceiptEvenAfterALaterChange() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject, TWO_SELLABLE);
        String key = newKey();
        MockHttpServletResponse first = withdrawVariant(subject, id, VARIANT, key, 1);
        assertThat(withdrawVariant(subject, id, LARGE, newKey(), 2).getStatus()).isEqualTo(200);
        Counts rows = counts();

        MockHttpServletResponse retry = withdrawVariant(subject, id, VARIANT, key, 1);

        assertThat(retry.getStatus()).isEqualTo(200);
        assertThat(retry.getHeader("Idempotency-Replayed")).isEqualTo("true");
        assertThat(body(retry)).isEqualTo(body(first));
        assertThat(body(retry).get("state").asString()).isEqualTo("PUBLISHED");
        assertThat(counts()).isEqualTo(rows);
        assertThat(body(read(subject, id)).get("version").asLong()).isEqualTo(3);
    }

    @Test
    void sameKeyForAnotherRequestIsAConflict() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject, TWO_SELLABLE);
        String key = newKey();
        withdrawVariant(subject, id, VARIANT, key, 1);

        assertProblem(withdrawVariant(subject, id, LARGE, key, 2), 409, "IDEMPOTENCY_CONFLICT");
        assertProblem(publish(subject, id, key, 2), 409, "IDEMPOTENCY_CONFLICT");
        assertThat(body(read(subject, id)).at("/public/variants/0/sellable").asBoolean())
                .isTrue();
    }

    @Test
    void oldVersionIsAConflictWithTheCurrentVersion() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject, TWO_SELLABLE);
        replace(subject, id, 1, TWO_SELLABLE);
        Counts rows = counts();

        MockHttpServletResponse response = withdrawVariant(subject, id, VARIANT, newKey(), 1);

        assertProblem(response, 409, "VERSION_CONFLICT");
        assertThat(body(response).get("currentVersion").asLong()).isEqualTo(2);
        assertThat(counts()).isEqualTo(rows);
        assertThat(body(read(subject, id)).at("/public/variants/1/sellable").asBoolean())
                .isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "{",
                "{}",
                "{\"expectedVersion\": null}",
                "{\"expectedVersion\": -1}",
                "{\"expectedVersion\": \"1\"}",
                "{\"expectedVersion\": 1, \"variantId\": \"x\"}"
            })
    void unreadableRequestGetsBadRequest(String request) throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject, TWO_SELLABLE);

        assertProblem(withdrawVariantRaw(subject, id, VARIANT, newKey(), request), 400, "INVALID_REQUEST");
        assertProblem(withdrawVariant(subject, id, "not-an-id", newKey(), 1), 400, "INVALID_REQUEST");
        assertProblem(withdrawVariant(subject, "not-an-id", VARIANT, newKey(), 1), 400, "INVALID_REQUEST");
    }

    @Test
    void withdrawalNeedsATokenAndAnActiveGrant() throws Exception {
        String id = publishedProduct(activeMaintainer(), TWO_SELLABLE);
        String revoked = "revoked-" + UUID.randomUUID();
        insertGrant(revoked, GrantStatus.REVOKED);
        Counts rows = counts();

        MockHttpServletResponse anonymous = mvc.perform(post(PRODUCTS + "/" + id + "/variants/" + VARIANT + "/withdraw")
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\": 1}"))
                .andReturn()
                .getResponse();

        assertThat(anonymous.getStatus()).isEqualTo(401);
        assertProblem(withdrawVariant("stranger", id, VARIANT, newKey(), 1), 403, "FORBIDDEN");
        assertProblem(withdrawVariantRaw(revoked, id, "not-an-id", "short", "{"), 403, "FORBIDDEN");
        assertThat(counts()).isEqualTo(rows);
    }
}
