package com.commerce.catalog.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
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

/** Create, replace, read, list, and safe retry of a private draft, through the Catalog HTTP API with PostgreSQL. */
@SpringBootTest(
        properties = {
            // ./dev exports the local setting, and it must not change this test.
            "commerce.local-bearer.enabled=false",
            "CATALOG_IDEMPOTENCY_HMAC_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class ProductDraftApiTest {
    private static final String ISSUER = "http://issuer.example";
    private static final String PRODUCTS = "/api/v1/catalog/maintenance/products";
    private static final String RUNNING = "c06d9ed6-c9bb-4167-8b88-bc671d7d6885";
    private static final String STRIDEWELL = "37a75c04-777c-4785-8db6-7723773408bc";
    private static final String VARIANT = "d0087074-1f29-4ca4-ac87-3582d1770765";
    private static final String COMPLETE = """
            {"draft": {
              "name": " Cloud Runner ",
              "shortDescription": "Everyday running shoe",
              "brandId": "%s",
              "categoryId": "%s",
              "imageUrls": ["https://img.example/front.png", "https://img.example/back.png"],
              "longDescription": {"care": {"wash": "cold"}, "weight": 1.50, "extra": [1, null]},
              "optionNames": ["Size", "Colour"],
              "variants": [
                {"variantId": "%s", "optionValues": ["M", "Red"], "sellable": true,
                 "price": {"amount": "800.5", "currency": "INR"}}
              ]
            }}""".formatted(STRIDEWELL, RUNNING, VARIANT);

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
    void createReturnsAReceiptAndTheLocationOfThePrivateDraft() throws Exception {
        String subject = activeMaintainer();

        MockHttpServletResponse response = create(subject, newKey(), COMPLETE);

        assertThat(response.getStatus()).isEqualTo(201);
        JsonNode receipt = body(response);
        String productId = receipt.get("productId").asString();
        assertThat(response.getHeader("Location")).isEqualTo(PRODUCTS + "/" + productId);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(response.getHeader("Idempotency-Replayed")).isNull();
        assertThat(receipt.propertyNames())
                .containsExactlyInAnyOrder(
                        "commandId", "operation", "productId", "variantId", "state", "version", "appliedAt");
        assertThat(receipt.get("operation").asString()).isEqualTo("CREATE_DRAFT");
        assertThat(receipt.get("variantId").isNull()).isTrue();
        assertThat(receipt.get("state").asString()).isEqualTo("DRAFT");
        assertThat(receipt.get("version").asLong()).isZero();
        assertThat(Instant.parse(receipt.get("appliedAt").asString())).isBeforeOrEqualTo(Instant.now());
    }

    @Test
    void readReturnsTheCompleteDraftAndNoPublicContent() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);

        MockHttpServletResponse response = read(subject, "/" + productId);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(body(response)).isEqualTo(json.readTree("""
                        {"productId": "%s", "state": "DRAFT", "version": 0, "firstPublishedAt": null,
                         "draft": {
                           "name": "Cloud Runner",
                           "shortDescription": "Everyday running shoe",
                           "brandId": "%s",
                           "categoryId": "%s",
                           "imageUrls": ["https://img.example/front.png", "https://img.example/back.png"],
                           "longDescription": {"care": {"wash": "cold"}, "weight": 1.50, "extra": [1, null]},
                           "optionNames": ["Size", "Colour"],
                           "variants": [
                             {"variantId": "%s", "optionValues": ["M", "Red"], "sellable": true,
                              "price": {"amount": "800.50", "currency": "INR"}}
                           ]
                         },
                         "public": null}""".formatted(productId, STRIDEWELL, RUNNING, VARIANT)));
        assertThat(response.getContentAsString()).contains("1.50");
    }

    @Test
    void incompleteDraftIsSaved() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, draft("\"variants\": [" + defaultVariant() + "]"));

        JsonNode draft = body(read(subject, "/" + productId)).get("draft");

        assertThat(draft.get("name").isNull()).isTrue();
        assertThat(draft.get("shortDescription").isNull()).isTrue();
        assertThat(draft.get("brandId").isNull()).isTrue();
        assertThat(draft.get("longDescription").isNull()).isTrue();
        assertThat(draft.get("imageUrls")).isEmpty();
        assertThat(draft.get("optionNames")).isEmpty();
        assertThat(draft.get("variants").get(0).get("price").isNull()).isTrue();
    }

    @Test
    void hundredVariantsAreSavedInOneCommand() throws Exception {
        String subject = activeMaintainer();
        List<String> variants = new ArrayList<>();
        for (int size = 0; size < 100; size++) {
            variants.add("{\"variantId\": \"%s\", \"optionValues\": [\"S%d\"], \"sellable\": false}"
                    .formatted(UUID.randomUUID(), size));
        }

        String productId = createdProductId(
                subject, draft("\"optionNames\": [\"Size\"], \"variants\": [" + String.join(",", variants) + "]"));

        assertThat(body(read(subject, "/" + productId)).get("draft").get("variants"))
                .hasSize(100);
    }

    @Test
    void invalidValuesGetAFieldListAndNothingIsSaved() throws Exception {
        String subject = activeMaintainer();
        String key = newKey();
        String invalid = """
                {"draft": {
                  "name": "   ",
                  "brandId": "%s",
                  "optionNames": ["Size"],
                  "longDescription": [],
                  "imageUrls": ["http://img.example/secret.png"],
                  "variants": [
                    {"variantId": "%s", "optionValues": ["M"], "sellable": true,
                     "price": {"amount": "800.005", "currency": "INR"}}
                  ]
                }}""".formatted(UUID.randomUUID(), VARIANT);
        Counts before = counts();

        MockHttpServletResponse response = create(subject, key, invalid);

        assertProblem(response, 422, "DRAFT_INVALID");
        JsonNode problem = body(response);
        assertThat(problem.get("type").asString()).isEqualTo("urn:commerce:problem:draft-invalid");
        List<String> violations = new ArrayList<>();
        problem.get("violations")
                .forEach(violation -> violations.add(violation.get("field").asString() + " "
                        + violation.get("code").asString()));
        assertThat(violations)
                .containsExactlyInAnyOrder(
                        "name BLANK",
                        "brandId UNKNOWN",
                        "categoryId REQUIRED",
                        "imageUrls[0] INVALID",
                        "longDescription INVALID",
                        "variants[0].price.amount INVALID");
        assertThat(response.getContentAsString()).doesNotContain("800.005", "secret.png");
        assertThat(counts()).isEqualTo(before);

        // A failed command stores no receipt, so the same key can carry the corrected request.
        assertThat(create(subject, key, COMPLETE).getStatus()).isEqualTo(201);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "{",
                "null",
                "[]",
                "{}",
                "{\"draft\": null}",
                "{\"draft\": {}, \"owner\": \"me\"}",
                "{\"draft\": {\"brandName\": \"On\"}}",
                "{\"draft\": {\"variants\": [{\"stock\": 5}]}}",
                "{\"draft\": {\"variants\": [{\"price\": {\"amount\": \"1.00\", \"tax\": \"0\"}}]}}",
                "{\"draft\": {\"variants\": [{\"price\": {\"amount\": 800.00, \"currency\": \"INR\"}}]}}",
                "{\"draft\": {\"variants\": [{\"sellable\": \"true\"}]}}",
                "{\"draft\": {\"variants\": [{\"sellable\": 1}]}}",
                "{\"draft\": {\"name\": 5}}",
                "{\"draft\": {\"name\": true}}",
                "{\"draft\": {\"imageUrls\": \"https://img.example/a.png\"}}",
                "{\"draft\": {\"name\": \"A\", \"name\": \"B\"}}",
                "{\"draft\": {}} {}"
            })
    void unreadableRequestGetsBadRequest(String request) throws Exception {
        Counts before = counts();

        assertProblem(create(activeMaintainer(), newKey(), request), 400, "INVALID_REQUEST");

        assertThat(counts().withoutGrants()).isEqualTo(before.withoutGrants());
    }

    @Test
    void unknownFieldsAreAcceptedOnlyInTheLongDescription() throws Exception {
        String subject = activeMaintainer();

        String productId = createdProductId(
                subject,
                draft("\"longDescription\": {\"anything\": {\"goes\": 1e2}}, \"variants\": [" + defaultVariant()
                        + "]"));

        assertThat(body(read(subject, "/" + productId))
                        .get("draft")
                        .get("longDescription")
                        .get("anything")
                        .get("goes")
                        .asInt())
                .isEqualTo(100);
    }

    @Test
    void longDescriptionLimitMatchesTheStoredSize() throws Exception {
        String subject = activeMaintainer();
        // As stored, {"k": "..."} adds nine bytes around the value.
        String largest = "x".repeat(32_768 - 9);
        String request = "\"longDescription\":{\"k\":\"%s\"}, \"variants\": [%s]";

        assertThat(create(subject, newKey(), draft(request.formatted(largest, defaultVariant())))
                        .getStatus())
                .isEqualTo(201);
        assertProblem(
                create(subject, newKey(), draft(request.formatted(largest + "x", defaultVariant()))),
                422,
                "DRAFT_INVALID");
    }

    @Test
    void wrongMediaTypeIsRejected() throws Exception {
        for (MediaType type : List.of(MediaType.APPLICATION_XML, MediaType.TEXT_PLAIN)) {
            MockHttpServletResponse response = mvc.perform(post(PRODUCTS)
                            .with(token(activeMaintainer()))
                            .header("Idempotency-Key", newKey())
                            .contentType(type)
                            .content("<draft/>"))
                    .andReturn()
                    .getResponse();

            assertProblem(response, 415, "UNSUPPORTED_MEDIA_TYPE");
        }
    }

    @Test
    void bodyOver256KibIsRejected() throws Exception {
        String subject = activeMaintainer();
        String padding = " ".repeat(262_144 - COMPLETE.getBytes(StandardCharsets.UTF_8).length);

        assertThat(create(subject, newKey(), COMPLETE + padding).getStatus()).isEqualTo(201);
        assertProblem(create(subject, newKey(), COMPLETE + padding + " "), 413, "REQUEST_TOO_LARGE");
    }

    @Test
    void missingOrMalformedKeyIsRejected() throws Exception {
        String subject = activeMaintainer();

        for (String key :
                List.of("", "short", "x".repeat(15), "x".repeat(129), "0123456789abcde!", "0123456789 abcdef")) {
            assertProblem(create(subject, key, COMPLETE), 400, "INVALID_REQUEST");
        }
        assertProblem(
                mvc.perform(post(PRODUCTS)
                                .with(token(subject))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(COMPLETE))
                        .andReturn()
                        .getResponse(),
                400,
                "INVALID_REQUEST");
        assertThat(create(subject, "x".repeat(16), COMPLETE).getStatus()).isEqualTo(201);
        assertThat(create(subject, "x".repeat(128), COMPLETE).getStatus()).isEqualTo(201);
    }

    @Test
    void retryReturnsTheSameReceiptAndCreatesNothing() throws Exception {
        String subject = activeMaintainer();
        String key = newKey();
        MockHttpServletResponse first = create(subject, key, COMPLETE);
        Counts after = counts();

        MockHttpServletResponse retry = create(subject, key, COMPLETE);

        assertThat(retry.getStatus()).isEqualTo(201);
        assertThat(retry.getHeader("Idempotency-Replayed")).isEqualTo("true");
        assertThat(retry.getHeader("Location")).isEqualTo(first.getHeader("Location"));
        assertThat(retry.getContentAsString()).isEqualTo(first.getContentAsString());
        assertThat(counts()).isEqualTo(after);
    }

    @Test
    void sameKeyTwiceAtOnceCreatesOneProductWithOneReceipt() throws Exception {
        String subject = activeMaintainer();
        String key = newKey();
        Counts before = counts();
        CountDownLatch start = new CountDownLatch(1);
        Callable<MockHttpServletResponse> attempt = () -> {
            start.await();
            return create(subject, key, COMPLETE);
        };

        List<MockHttpServletResponse> responses = new ArrayList<>();
        try (ExecutorService callers = Executors.newFixedThreadPool(2)) {
            List<Future<MockHttpServletResponse>> attempts = List.of(callers.submit(attempt), callers.submit(attempt));
            start.countDown();
            for (Future<MockHttpServletResponse> response : attempts) {
                responses.add(response.get(10, TimeUnit.SECONDS));
            }
        }

        assertThat(responses)
                .allSatisfy(response -> assertThat(response.getStatus()).isEqualTo(201));
        assertThat(responses.get(0).getContentAsString())
                .isEqualTo(responses.get(1).getContentAsString());
        assertThat(responses)
                .filteredOn(response -> "true".equals(response.getHeader("Idempotency-Replayed")))
                .hasSize(1);
        assertThat(counts().products()).isEqualTo(before.products() + 1);
        assertThat(counts().commands()).isEqualTo(before.commands() + 1);
    }

    @Test
    void sameKeyWithAnotherBodyIsAConflict() throws Exception {
        String subject = activeMaintainer();
        String key = newKey();
        create(subject, key, COMPLETE);
        Counts after = counts();

        // One more space is another request: the hash covers the exact bytes.
        assertProblem(create(subject, key, COMPLETE + " "), 409, "IDEMPOTENCY_CONFLICT");

        assertThat(counts()).isEqualTo(after);
    }

    @Test
    void twoMaintainersCanUseTheSameKey() throws Exception {
        String key = newKey();

        String first =
                body(create(activeMaintainer(), key, COMPLETE)).get("productId").asString();
        String second =
                body(create(activeMaintainer(), key, COMPLETE)).get("productId").asString();

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void requestWithoutTokenGetsUnauthorized() throws Exception {
        MockHttpServletResponse response = mvc.perform(post(PRODUCTS)
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(COMPLETE))
                .andReturn()
                .getResponse();

        assertThat(response.getStatus()).isEqualTo(401);
        for (String path : List.of("?state=DRAFT", "/" + UUID.randomUUID())) {
            assertThat(mvc.perform(get(PRODUCTS + path))
                            .andReturn()
                            .getResponse()
                            .getStatus())
                    .isEqualTo(401);
        }
    }

    @Test
    void maintainerWithoutAnActiveGrantGetsNoDataAndNoChange() throws Exception {
        String productId = createdProductId(activeMaintainer(), COMPLETE);
        String revoked = "revoked-" + UUID.randomUUID();
        insertGrant(revoked, GrantStatus.REVOKED);
        Counts before = counts();

        for (String subject : List.of("no-grant-" + UUID.randomUUID(), revoked)) {
            assertProblem(create(subject, newKey(), COMPLETE), 403, "FORBIDDEN");
            assertProblem(read(subject, "/" + productId), 403, "FORBIDDEN");
            assertProblem(read(subject, "/" + UUID.randomUUID()), 403, "FORBIDDEN");
            assertProblem(read(subject, "?state=DRAFT"), 403, "FORBIDDEN");
        }
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void maintainerWithoutAnActiveGrantGetsForbiddenBeforeAnyRequestCheck() throws Exception {
        String revoked = "revoked-" + UUID.randomUUID();
        insertGrant(revoked, GrantStatus.REVOKED);
        Counts before = counts();

        for (String subject : List.of("no-grant-" + UUID.randomUUID(), revoked)) {
            assertProblem(create(subject, "short", COMPLETE), 403, "FORBIDDEN");
            assertProblem(create(subject, newKey(), "{"), 403, "FORBIDDEN");
            assertProblem(create(subject, newKey(), "{\"draft\": {\"owner\": 1}}"), 403, "FORBIDDEN");
            assertProblem(create(subject, newKey(), draft("\"name\": \" \", \"variants\": []")), 403, "FORBIDDEN");
            assertProblem(create(subject, newKey(), COMPLETE + " ".repeat(262_144)), 403, "FORBIDDEN");
            assertProblem(
                    mvc.perform(post(PRODUCTS)
                                    .with(token(subject))
                                    .header("Idempotency-Key", newKey())
                                    .contentType(MediaType.APPLICATION_XML)
                                    .content("<draft/>"))
                            .andReturn()
                            .getResponse(),
                    403,
                    "FORBIDDEN");
            assertProblem(read(subject, "/not-an-id"), 403, "FORBIDDEN");
            assertProblem(read(subject, "?state=draft&limit=0&after=x"), 403, "FORBIDDEN");
            assertProblem(read(subject, ""), 403, "FORBIDDEN");
            assertProblem(fetch("/api/v1/catalog/maintenance/categories?limit=51", subject), 403, "FORBIDDEN");
            assertProblem(fetch("/api/v1/catalog/maintenance/brands?after=x", subject), 403, "FORBIDDEN");
        }
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void revokedGrantGetsForbiddenOnRetry() throws Exception {
        String subject = activeMaintainer();
        String key = newKey();
        create(subject, key, COMPLETE);
        jdbc.update(
                "update catalog_maintainer_grant set status = 'REVOKED', revoked_at = now() where subject = ?",
                subject);

        assertProblem(create(subject, key, COMPLETE), 403, "FORBIDDEN");
    }

    @Test
    void grantThatIsRevokedWhileTheCommandWaitsCausesNoChange() throws Exception {
        String subject = activeMaintainer();
        Counts before = counts();

        try (ExecutorService caller = Executors.newSingleThreadExecutor();
                Connection revocation = dataSource.getConnection()) {
            revocation.setAutoCommit(false);
            update(
                    revocation,
                    "update catalog_maintainer_grant set status = 'REVOKED', revoked_at = now() where subject = ?",
                    subject);
            Future<MockHttpServletResponse> command = caller.submit(() -> create(subject, newKey(), COMPLETE));
            awaitBlockedCommands(1);
            revocation.commit();

            assertProblem(command.get(10, TimeUnit.SECONDS), 403, "FORBIDDEN");
        }
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void failureBeforeCommitLeavesNothing() throws Exception {
        String subject = activeMaintainer();
        String key = newKey();
        Counts before = counts();
        failBeforeCommit(() -> create(subject, key, COMPLETE));
        assertThat(counts()).isEqualTo(before);

        assertThat(create(subject, key, COMPLETE).getStatus()).isEqualTo(201);
    }

    @Test
    void replaceReturnsAReceiptWithTheNextVersionAndSavesTheNewDraft() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);

        MockHttpServletResponse response =
                replace(subject, productId, newKey(), replacement(0, COMPLETE.replace("Cloud Runner", "Cloud 2")));

        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(response.getHeader("Idempotency-Replayed")).isNull();
        JsonNode receipt = body(response);
        assertThat(receipt.get("operation").asString()).isEqualTo("REPLACE_DRAFT");
        assertThat(receipt.get("productId").asString()).isEqualTo(productId);
        assertThat(receipt.get("variantId").isNull()).isTrue();
        assertThat(receipt.get("state").asString()).isEqualTo("DRAFT");
        assertThat(receipt.get("version").asLong()).isEqualTo(1);
        JsonNode product = body(read(subject, "/" + productId));
        assertThat(product.get("version").asLong()).isEqualTo(1);
        assertThat(product.get("draft").get("name").asString()).isEqualTo("Cloud 2");
    }

    @Test
    void identicalContentAndAChangeOfOneVariantEachIncreaseTheVersionByOne() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);

        assertThat(replacedVersion(subject, productId, replacement(0, COMPLETE)))
                .isEqualTo(1);
        assertThat(replacedVersion(subject, productId, replacement(1, COMPLETE.replace("800.5", "950"))))
                .isEqualTo(2);

        JsonNode product = body(read(subject, "/" + productId));
        assertThat(product.get("version").asLong()).isEqualTo(2);
        assertThat(product.get("draft")
                        .get("variants")
                        .get(0)
                        .get("price")
                        .get("amount")
                        .asString())
                .isEqualTo("950.00");
    }

    @Test
    void categoryAndBrandAreReplacedTogether() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);
        String casual = "99ec387e-4122-4cb6-8275-41dba9214760";
        String on = "c3325565-f7c9-4d3c-afcf-f115dca9d554";

        replacedVersion(
                subject,
                productId,
                replacement(0, COMPLETE.replace(RUNNING, casual).replace(STRIDEWELL, on)));

        JsonNode draft = body(read(subject, "/" + productId)).get("draft");
        assertThat(draft.get("categoryId").asString()).isEqualTo(casual);
        assertThat(draft.get("brandId").asString()).isEqualTo(on);
    }

    @Test
    void oldVersionIsAConflictWithTheCurrentVersionAndChangesNothing() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);
        replacedVersion(subject, productId, replacement(0, COMPLETE.replace("Cloud Runner", "Newer")));
        JsonNode before = body(read(subject, "/" + productId));
        Counts countsBefore = counts();

        for (long staleOrFutureVersion : new long[] {0, 2}) {
            MockHttpServletResponse response =
                    replace(subject, productId, newKey(), replacement(staleOrFutureVersion, COMPLETE));

            assertProblem(response, 409, "VERSION_CONFLICT");
            assertThat(body(response).get("type").asString()).isEqualTo("urn:commerce:problem:version-conflict");
            assertThat(body(response).get("currentVersion").asLong()).isEqualTo(1);
        }
        assertThat(body(read(subject, "/" + productId))).isEqualTo(before);
        assertThat(counts()).isEqualTo(countsBefore);
    }

    @Test
    void oneOfTwoEditsOfOneVersionAtOnceSucceeds() throws Exception {
        // Two maintainers, because the grant lock already orders the commands of one maintainer.
        String first = activeMaintainer();
        String second = activeMaintainer();
        String productId = createdProductId(first, COMPLETE);
        List<MockHttpServletResponse> responses = new ArrayList<>();

        try (ExecutorService callers = Executors.newFixedThreadPool(2);
                Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            lockProduct(holder, productId);
            List<Future<MockHttpServletResponse>> edits = new ArrayList<>();
            for (String subject : List.of(first, second)) {
                edits.add(callers.submit(() -> replace(subject, productId, newKey(), replacement(0, COMPLETE))));
            }
            awaitBlockedCommands(2);
            holder.commit();
            for (Future<MockHttpServletResponse> edit : edits) {
                responses.add(edit.get(10, TimeUnit.SECONDS));
            }
        }

        assertThat(responses).extracting(MockHttpServletResponse::getStatus).containsExactlyInAnyOrder(200, 409);
        assertThat(body(read(first, "/" + productId)).get("version").asLong()).isEqualTo(1);
    }

    @Test
    void optionNamesAndVariantsAreReplacedTogether() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);
        String other = UUID.randomUUID().toString();
        String oneOption = """
                "optionNames": ["Size"], "variants": [
                  {"variantId": "%s", "optionValues": ["L"], "sellable": false},
                  {"variantId": "%s", "optionValues": ["M"], "sellable": false}]""".formatted(VARIANT, other);

        replacedVersion(subject, productId, replacement(0, draft(oneOption)));
        // The two variants exchange their option values.
        replacedVersion(
                subject,
                productId,
                replacement(
                        1,
                        draft(oneOption
                                .replace("\"L\"", "\"X\"")
                                .replace("\"M\"", "\"L\"")
                                .replace("\"X\"", "\"M\""))));

        JsonNode draft = body(read(subject, "/" + productId)).get("draft");
        assertThat(draft.get("optionNames")).extracting(JsonNode::asString).containsExactly("Size");
        assertThat(draft.get("variants"))
                .extracting(variant -> variant.get("variantId").asString() + " "
                        + variant.get("optionValues").get(0).asString())
                .containsExactlyInAnyOrder(VARIANT + " M", other + " L");
        assertThat(draft.get("name").isNull()).isTrue();
        assertThat(draft.get("imageUrls")).isEmpty();

        replacedVersion(subject, productId, replacement(2, COMPLETE));

        assertThat(body(read(subject, "/" + productId)).get("draft").get("variants"))
                .hasSize(1);
    }

    @Test
    void retryReturnsTheOriginalReceiptAlsoAfterANewerReplacement() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);
        String key = newKey();
        String request = replacement(0, COMPLETE.replace("Cloud Runner", "First"));
        MockHttpServletResponse original = replace(subject, productId, key, request);
        replacedVersion(subject, productId, replacement(1, COMPLETE.replace("Cloud Runner", "Newer")));
        Counts before = counts();

        MockHttpServletResponse retry = replace(subject, productId, key, request);

        assertThat(retry.getStatus()).isEqualTo(200);
        assertThat(retry.getHeader("Idempotency-Replayed")).isEqualTo("true");
        assertThat(body(retry)).isEqualTo(body(original));
        assertThat(counts()).isEqualTo(before);
        JsonNode product = body(read(subject, "/" + productId));
        assertThat(product.get("version").asLong()).isEqualTo(2);
        assertThat(product.get("draft").get("name").asString()).isEqualTo("Newer");
    }

    @Test
    void retryOfAFailedReplacementIsANewCommand() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);
        String key = newKey();
        String request = replacement(0, COMPLETE);
        failBeforeCommit(() -> replace(subject, productId, key, request));
        replacedVersion(subject, productId, replacement(0, COMPLETE));

        MockHttpServletResponse retry = replace(subject, productId, key, request);

        assertProblem(retry, 409, "VERSION_CONFLICT");
        assertThat(body(retry).get("currentVersion").asLong()).isEqualTo(1);
    }

    @Test
    void sameReplacementTwiceAtOnceIsAppliedOnceWithOneReceipt() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);
        String key = newKey();
        List<MockHttpServletResponse> responses = new ArrayList<>();

        try (ExecutorService callers = Executors.newFixedThreadPool(2)) {
            Callable<MockHttpServletResponse> command =
                    () -> replace(subject, productId, key, replacement(0, COMPLETE));
            for (Future<MockHttpServletResponse> result : callers.invokeAll(List.of(command, command))) {
                responses.add(result.get(10, TimeUnit.SECONDS));
            }
        }

        assertThat(responses).extracting(MockHttpServletResponse::getStatus).containsExactly(200, 200);
        assertThat(body(responses.get(0))).isEqualTo(body(responses.get(1)));
        assertThat(body(read(subject, "/" + productId)).get("version").asLong()).isEqualTo(1);
    }

    @Test
    void keyOfAnotherRequestIsAConflict() throws Exception {
        String subject = activeMaintainer();
        String createKey = newKey();
        String productId =
                body(create(subject, createKey, COMPLETE)).get("productId").asString();
        String otherProductId = createdProductId(subject, COMPLETE);
        String key = newKey();
        replace(subject, productId, key, replacement(0, COMPLETE));

        assertProblem(replace(subject, productId, key, replacement(1, COMPLETE)), 409, "IDEMPOTENCY_CONFLICT");
        assertProblem(replace(subject, otherProductId, key, replacement(0, COMPLETE)), 409, "IDEMPOTENCY_CONFLICT");
        assertProblem(
                replace(subject, otherProductId, createKey, replacement(0, COMPLETE)), 409, "IDEMPOTENCY_CONFLICT");
        assertThat(body(read(subject, "/" + otherProductId)).get("version").asLong())
                .isZero();
    }

    @Test
    void replaceChecksTheKeyThenTheProductAndVersionThenTheDraft() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);
        String usedKey = newKey();
        replace(subject, productId, usedKey, replacement(0, COMPLETE));
        String invalid = draft("\"variants\": []");
        String unknown = UUID.randomUUID().toString();
        Counts before = counts();

        assertProblem(replace(subject, unknown, newKey(), replacement(0, invalid)), 404, "PRODUCT_NOT_FOUND");
        assertProblem(replace(subject, unknown, usedKey, replacement(0, COMPLETE)), 409, "IDEMPOTENCY_CONFLICT");
        assertProblem(replace(subject, productId, usedKey, replacement(0, invalid)), 409, "IDEMPOTENCY_CONFLICT");
        assertProblem(replace(subject, productId, newKey(), replacement(0, invalid)), 409, "VERSION_CONFLICT");
        assertProblem(replace(subject, productId, newKey(), replacement(1, invalid)), 422, "DRAFT_INVALID");
        assertThat(counts()).isEqualTo(before);
        assertThat(body(read(subject, "/" + productId)).get("version").asLong()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{}",
                "{\"expectedVersion\": 0}",
                "{\"draft\": {}}",
                "{\"expectedVersion\": null, \"draft\": {}}",
                "{\"expectedVersion\": -1, \"draft\": {}}",
                "{\"expectedVersion\": \"0\", \"draft\": {}}",
                "{\"expectedVersion\": 0.5, \"draft\": {}}",
                "{\"expectedVersion\": true, \"draft\": {}}",
                "{\"expectedVersion\": 99999999999999999999, \"draft\": {}}",
                "{\"expectedVersion\": 0, \"draft\": {}, \"state\": \"PUBLISHED\"}"
            })
    void unreadableReplacementGetsBadRequest(String request) throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);

        assertProblem(replace(subject, productId, newKey(), request), 400, "INVALID_REQUEST");
    }

    @Test
    void replaceNeedsAnActiveGrantAndAReadableProductId() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);

        assertProblem(replace(subject, "not-an-id", newKey(), replacement(0, COMPLETE)), 400, "INVALID_REQUEST");
        assertProblem(replace("stranger", productId, newKey(), replacement(0, COMPLETE)), 403, "FORBIDDEN");
        assertThat(body(read(subject, "/" + productId)).get("version").asLong()).isZero();
    }

    @Test
    void failureDuringReplaceKeepsTheOldDraft() throws Exception {
        String subject = activeMaintainer();
        String productId = createdProductId(subject, COMPLETE);
        JsonNode before = body(read(subject, "/" + productId));
        Counts countsBefore = counts();
        String key = newKey();
        String request = replacement(0, draft("\"variants\": [" + defaultVariant() + "]"));

        failBeforeCommit(() -> replace(subject, productId, key, request));

        assertThat(body(read(subject, "/" + productId))).isEqualTo(before);
        assertThat(counts()).isEqualTo(countsBefore);
        assertThat(replace(subject, productId, key, request).getStatus()).isEqualTo(200);
    }

    @Test
    void unknownProductIsNotFoundAndMalformedIdIsABadRequest() throws Exception {
        String subject = activeMaintainer();

        assertProblem(read(subject, "/" + UUID.randomUUID()), 404, "PRODUCT_NOT_FOUND");
        assertProblem(read(subject, "/not-an-id"), 400, "INVALID_REQUEST");
        assertProblem(read(subject, "/1-1-1-1-1"), 400, "INVALID_REQUEST");
    }

    @Test
    void listShowsTheDraftWithItsPrivateName() throws Exception {
        String subject = activeMaintainer();
        String named = createdProductId(subject, COMPLETE);
        String unnamed = createdProductId(subject, draft("\"variants\": [" + defaultVariant() + "]"));

        List<JsonNode> items = allProducts(subject, 50);

        assertThat(items).extracting(item -> item.get("productId").asString()).contains(named, unnamed);
        JsonNode item = items.stream()
                .filter(candidate -> named.equals(candidate.get("productId").asString()))
                .findFirst()
                .orElseThrow();
        assertThat(item).isEqualTo(json.readTree("""
                {"productId": "%s", "version": 0, "state": "DRAFT", "name": "Cloud Runner"}""".formatted(named)));
        assertThat(items)
                .filteredOn(
                        candidate -> unnamed.equals(candidate.get("productId").asString()))
                .singleElement()
                .satisfies(
                        candidate -> assertThat(candidate.get("name").isNull()).isTrue());
    }

    @Test
    void listPagesCoverEveryDraftOnceInIdOrder() throws Exception {
        String subject = activeMaintainer();
        for (int product = 0; product < 5; product++) {
            createdProductId(subject, COMPLETE);
        }
        Integer drafts = jdbc.queryForObject("select count(*) from product where state = 'DRAFT'", Integer.class);

        List<String> ids = allProducts(subject, 2).stream()
                .map(item -> item.get("productId").asString())
                .toList();

        assertThat(ids)
                .hasSize(drafts == null ? -1 : drafts)
                .doesNotHaveDuplicates()
                .isSorted();
    }

    @Test
    void listHasADefaultLimitOfTwentyAndFiltersByState() throws Exception {
        String subject = activeMaintainer();
        for (int product = 0; product < 21; product++) {
            createdProductId(subject, COMPLETE);
        }

        MockHttpServletResponse response = read(subject, "?state=DRAFT");

        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(body(response).get("items")).hasSize(20);
        assertThat(body(response).get("hasMore").asBoolean()).isTrue();
        for (String state : List.of("PUBLISHED", "WITHDRAWN")) {
            JsonNode page = body(read(subject, "?state=" + state));
            assertThat(page.get("items")).isEmpty();
            assertThat(page.get("hasMore").asBoolean()).isFalse();
            assertThat(page.get("nextAfter").isNull()).isTrue();
        }
    }

    @Test
    void badListParameterIsRejected() throws Exception {
        String subject = activeMaintainer();

        for (String query : List.of(
                "",
                "?state=",
                "?state=draft",
                "?state=DISCARDED",
                "?state=DRAFT&limit=0",
                "?state=DRAFT&limit=51",
                "?state=DRAFT&limit=x",
                "?state=DRAFT&after=x")) {
            assertProblem(read(subject, query), 400, "INVALID_REQUEST");
        }
    }

    private MockHttpServletResponse create(String subject, String key, String request) throws Exception {
        return mvc.perform(post(PRODUCTS)
                        .with(token(subject))
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andReturn()
                .getResponse();
    }

    private MockHttpServletResponse replace(String subject, String productId, String key, String request)
            throws Exception {
        return mvc.perform(put(PRODUCTS + "/" + productId + "/draft")
                        .with(token(subject))
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andReturn()
                .getResponse();
    }

    /** A create request turned into a replace request of one version. */
    private static String replacement(long expectedVersion, String createRequest) {
        return createRequest.replaceFirst("\\{", "{\"expectedVersion\": " + expectedVersion + ", ");
    }

    private long replacedVersion(String subject, String productId, String request) throws Exception {
        MockHttpServletResponse response = replace(subject, productId, newKey(), request);
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        return body(response).get("version").asLong();
    }

    /** The command row is the last write, so every earlier write has happened when this trigger fails. */
    private void failBeforeCommit(Callable<MockHttpServletResponse> command) {
        jdbc.execute("create function fail_command() returns trigger language plpgsql as"
                + " $$ begin raise exception 'injected failure'; end $$");
        jdbc.execute("create trigger fail_command before insert on product_command"
                + " for each row execute function fail_command()");
        try {
            assertThatThrownBy(command::call).hasStackTraceContaining("injected failure");
        } finally {
            jdbc.execute("drop trigger fail_command on product_command");
            jdbc.execute("drop function fail_command()");
        }
    }

    private String createdProductId(String subject, String request) throws Exception {
        MockHttpServletResponse response = create(subject, newKey(), request);
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
        return body(response).get("productId").asString();
    }

    private MockHttpServletResponse read(String subject, String path) throws Exception {
        return fetch(PRODUCTS + path, subject);
    }

    private MockHttpServletResponse fetch(String uri, String subject) throws Exception {
        return mvc.perform(get(uri).with(token(subject))).andReturn().getResponse();
    }

    private List<JsonNode> allProducts(String subject, int limit) throws Exception {
        List<JsonNode> items = new ArrayList<>();
        String after = "";
        boolean hasMore = true;
        while (hasMore) {
            JsonNode page = body(read(subject, "?state=DRAFT&limit=" + limit + after));
            page.get("items").forEach(items::add);
            hasMore = page.get("hasMore").asBoolean();
            after = "&after=" + page.get("nextAfter").asString("");
        }
        return items;
    }

    private JsonNode body(MockHttpServletResponse response) throws Exception {
        return json.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private void assertProblem(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        assertThat(body(response).get("code").asString()).isEqualTo(code);
    }

    /** Waits until PostgreSQL reports this many sessions that another session blocks. */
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

    private static void lockProduct(Connection connection, String productId) throws SQLException {
        try (PreparedStatement statement =
                connection.prepareStatement("select id from product where id = ?::uuid for update")) {
            statement.setString(1, productId);
            assertThat(statement.executeQuery().next()).isTrue();
        }
    }

    private static String draft(String fields) {
        return "{\"draft\": {\"categoryId\": \"" + RUNNING + "\", " + fields + "}}";
    }

    private static String defaultVariant() {
        return "{\"variantId\": \"" + UUID.randomUUID() + "\", \"optionValues\": [], \"sellable\": true}";
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }

    private Counts counts() {
        return new Counts(
                count("catalog_maintainer_grant"),
                count("product"),
                count("product_draft"),
                count("product_draft_variant"),
                count("product_command"));
    }

    private int count(String table) {
        Integer rows = jdbc.queryForObject("select count(*) from " + table, Integer.class);
        return rows == null ? 0 : rows;
    }

    private record Counts(int grants, int products, int drafts, int variants, int commands) {
        Counts withoutGrants() {
            return new Counts(0, products, drafts, variants, commands);
        }
    }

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
