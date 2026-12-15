package com.commerce.catalog.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.commerce.catalog.catalogsecurity.models.GrantStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

/** Publish of a draft: what a maintainer sends and receives, through the Catalog HTTP API. */
@SpringBootTest(
        properties = {
            "commerce.local-bearer.enabled=false",
            "CATALOG_IDEMPOTENCY_HMAC_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class ProductPublishApiTest extends ProductPublishTestSupport {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    @Test
    void newIdsAllowNewOptionNamesButRemovedIdsKeepTheirMeaning() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject);
        String changed = COMPLETE.replace("Size", "Fit")
                .replace(VARIANT, UUID.randomUUID().toString())
                .replace(LARGE, UUID.randomUUID().toString());
        replace(subject, id, 1, changed);
        assertThat(publish(subject, id, newKey(), 2).getStatus()).isEqualTo(200);
        JsonNode published = body(read(subject, id)).get("public");
        assertThat(published.at("/optionNames/0").asString()).isEqualTo("Fit");
        replace(subject, id, 3, COMPLETE.replace("Size", "Fit"));
        assertProblem(publish(subject, id, newKey(), 4), 409, "VARIANT_IDENTITY_CONFLICT");
        assertThat(body(read(subject, id)).get("public")).isEqualTo(published);
    }

    @Test
    void brandRenameWaitsForPublishEvenWithoutADraftChange() throws Exception {
        String subject = activeMaintainer();
        UUID brandId = UUID.randomUUID();
        jdbc.update("insert into brand (id, name) values (?, 'Original Stride')", brandId);
        String id = createdProductId(subject, COMPLETE.replace(STRIDEWELL, brandId.toString()));
        assertThat(publish(subject, id, newKey(), 0).getStatus()).isEqualTo(200);

        jdbc.update("update brand set name = 'New Stride' where id = ?", brandId);
        assertThat(body(read(subject, id)).at("/public/brandName").asString()).isEqualTo("Original Stride");
        assertThat(publish(subject, id, newKey(), 1).getStatus()).isEqualTo(200);
        assertThat(body(read(subject, id)).at("/public/brandName").asString()).isEqualTo("New Stride");
    }

    @Test
    void maintainerCanRestoreTheLastPublicContentAfterAnIncompleteEdit() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject);
        JsonNode original = body(read(subject, id));
        replace(subject, id, 1, COMPLETE.replace("\"Cloud Runner\"", "null"));
        assertProblem(publish(subject, id, newKey(), 2), 422, "PUBLICATION_INCOMPLETE");
        JsonNode edited = body(read(subject, id));
        assertThat(edited.get("public")).isEqualTo(original.get("public"));

        ObjectNode restored = (ObjectNode) edited.get("public");
        restored.remove("brandName");
        ObjectNode request = json.createObjectNode();
        request.set("draft", restored);
        replace(subject, id, 2, request.toString());
        assertThat(body(read(subject, id)).get("draft")).isEqualTo(original.get("draft"));
    }

    @ParameterizedTest
    @CsvSource({"Size,Fit", "Red,Blue"})
    void changingPublicOptionsRollsBackTheEntirePublish(String oldOption, String newOption) throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject);
        String changed = COMPLETE.replace(oldOption, newOption)
                .replace("Cloud Runner", "Other")
                .replace(LARGE, UUID.randomUUID().toString());
        replace(subject, id, 1, changed);
        JsonNode before = body(read(subject, id));
        Counts rows = counts();
        assertProblem(publish(subject, id, newKey(), 2), 409, "VARIANT_IDENTITY_CONFLICT");
        assertThat(body(read(subject, id))).isEqualTo(before);
        assertThat(counts()).isEqualTo(rows);
    }

    @Test
    void replacementCanReuseOptionsAndTheOriginalCanBeListedAgain() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject);
        String replacement = "fa7ed7ec-c88e-4c7b-aafa-b64ca419c165";
        replace(subject, id, 1, COMPLETE.replace(VARIANT, replacement));
        assertThat(publish(subject, id, newKey(), 2).getStatus()).isEqualTo(200);
        JsonNode variants = body(read(subject, id)).at("/public/variants");
        assertThat(variants).hasSize(2);
        assertThat(variants.at("/1/variantId").asString()).isEqualTo(replacement);
        // Unlisted variants are intentionally absent from the HTTP representation.
        assertThat(jdbc.queryForObject("""
                select not listed and not sellable from product_variant
                where product_id = ?::uuid and variant_id = ?::uuid
                """, Boolean.class, id, VARIANT)).isTrue();

        replace(subject, id, 3, COMPLETE);
        assertThat(publish(subject, id, newKey(), 4).getStatus()).isEqualTo(200);
        JsonNode restored = body(read(subject, id));
        assertThat(restored.at("/public/variants")).isEqualTo(restored.at("/draft/variants"));
        assertThat(restored.at("/public/variants/1/variantId").asString()).isEqualTo(VARIANT);
    }

    @Test
    void priceAndNameStayPrivateUntilTheNextPublish() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject);
        JsonNode original = body(read(subject, id));
        replace(subject, id, 1, COMPLETE.replace("800.5", "950.00").replace("Cloud Runner", "Runner II"));
        JsonNode edited = body(read(subject, id));
        assertThat(edited.get("public")).isEqualTo(original.get("public"));
        assertThat(edited.at("/draft/variants/1/price/amount").asString()).isEqualTo("950.00");

        String key = newKey();
        var receipt = publish(subject, id, key, 2);
        assertThat(receipt.getStatus()).isEqualTo(200);
        assertThat(body(receipt).get("version").asLong()).isEqualTo(3);
        assertThat(body(publish(subject, id, key, 2))).isEqualTo(body(receipt));
        JsonNode result = body(read(subject, id));
        assertThat(result.get("firstPublishedAt")).isEqualTo(original.get("firstPublishedAt"));
        assertThat(result.at("/public/name").asString()).isEqualTo("Runner II");
        assertThat(result.at("/public/variants/1/variantId").asString()).isEqualTo(VARIANT);
        assertThat(result.at("/public/variants")).isEqualTo(edited.at("/draft/variants"));
    }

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
    void sameKeyForAnotherRequestIsAConflict() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);
        String otherProductId = createdProductId(subject, COMPLETE);
        String key = newKey();
        publish(subject, productId, key, 0);

        assertProblem(publish(subject, otherProductId, key, 0), 409, "IDEMPOTENCY_CONFLICT");
        assertProblem(publish(subject, UUID.randomUUID().toString(), key, 0), 409, "IDEMPOTENCY_CONFLICT");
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
    void publishChecksTheProductThenTheVersionThenTheDraft() throws Exception {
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
}
