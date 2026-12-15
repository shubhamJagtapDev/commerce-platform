package com.commerce.catalog.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpServletResponse;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** A publish changes all or nothing: failed writes, readers during the commit, retries, and grant revocation. */
@SpringBootTest(
        properties = {
            "commerce.local-bearer.enabled=false",
            "CATALOG_IDEMPOTENCY_HMAC_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class ProductPublishAtomicityTest extends ProductPublishTestSupport {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    @Test
    @Timeout(30)
    void everyReadDuringRepeatedPublishesSeesOneCompleteOffer() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject);
        String changed = COMPLETE.replace("Cloud Runner", "New Runner")
                .replace("800.5", "950.00")
                .replace(VARIANT, "fa7ed7ec-c88e-4c7b-aafa-b64ca419c165");
        try (ExecutorService writer = Executors.newSingleThreadExecutor()) {
            for (int round = 0; round < 10; round++) {
                long version = 2L * round + 2;
                replace(subject, id, version - 1, round % 2 == 0 ? changed : COMPLETE);
                JsonNode edited = body(read(subject, id));
                JsonNode oldOffer = edited.get("public");
                ObjectNode newOffer = (ObjectNode) edited.get("draft");
                newOffer.put("brandName", "Stridewell");

                var command = writer.submit(() -> publish(subject, id, newKey(), version));
                do {
                    JsonNode product = body(read(subject, id));
                    long observed = product.get("version").asLong();
                    assertThat(observed).isIn(version, version + 1);
                    assertThat(product.get("public")).isEqualTo(observed == version ? oldOffer : newOffer);
                } while (!command.isDone());
                assertThat(command.get(10, TimeUnit.SECONDS).getStatus()).isEqualTo(200);
                assertThat(body(read(subject, id)).get("public")).isEqualTo(newOffer);
            }
        }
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
}
