package com.commerce.catalog.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.PreparedStatement;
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
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpServletResponse;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;

/** A variant withdrawal changes all or nothing: races, failed writes, readers during the commit, and revocation. */
@SpringBootTest(
        properties = {
            "commerce.local-bearer.enabled=false",
            "CATALOG_IDEMPOTENCY_HMAC_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class ProductWithdrawVariantAtomicityTest extends ProductPublishTestSupport {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    @Test
    @Timeout(30)
    void withdrawalsOfTheLastTwoVariantsAtOnceNeverLeaveAPublishedProductWithoutASellableVariant() throws Exception {
        String first = activeMaintainer();
        String second = activeMaintainer();
        String id = publishedProduct(first, TWO_SELLABLE);
        List<MockHttpServletResponse> responses = new ArrayList<>();

        try (ExecutorService callers = Executors.newFixedThreadPool(2);
                Connection holder = dataSource.getConnection()) {
            // Both commands read version 1 and wait for the product lock that this connection holds.
            holder.setAutoCommit(false);
            try (PreparedStatement lock =
                    holder.prepareStatement("select id from product where id = ?::uuid for update")) {
                lock.setString(1, id);
                lock.executeQuery().close();
            }
            Future<MockHttpServletResponse> sizeM =
                    callers.submit(() -> withdrawVariant(first, id, VARIANT, newKey(), 1));
            Future<MockHttpServletResponse> sizeL =
                    callers.submit(() -> withdrawVariant(second, id, LARGE, newKey(), 1));
            awaitBlockedCommands(2);
            holder.commit();
            responses.add(sizeM.get(10, TimeUnit.SECONDS));
            responses.add(sizeL.get(10, TimeUnit.SECONDS));
        }

        assertThat(responses).extracting(MockHttpServletResponse::getStatus).containsExactlyInAnyOrder(200, 409);
        JsonNode product = body(read(first, id));
        assertThat(product.get("state").asString()).isEqualTo("PUBLISHED");
        assertThat(product.get("version").asLong()).isEqualTo(2);
        assertThat(sellableVariants(id)).isEqualTo(1);

        String remaining = product.at("/public/variants/0/sellable").asBoolean() ? LARGE : VARIANT;
        assertThat(body(withdrawVariant(first, id, remaining, newKey(), 2))
                        .get("state")
                        .asString())
                .isEqualTo("WITHDRAWN");
        assertThat(sellableVariants(id)).isZero();
    }

    @Test
    void sameWithdrawalTwiceAtOnceIsAppliedOnce() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject, TWO_SELLABLE);
        String key = newKey();
        List<MockHttpServletResponse> responses = new ArrayList<>();

        try (ExecutorService callers = Executors.newFixedThreadPool(2)) {
            Callable<MockHttpServletResponse> command = () -> withdrawVariant(subject, id, VARIANT, key, 1);
            for (Future<MockHttpServletResponse> result : callers.invokeAll(List.of(command, command))) {
                responses.add(result.get(10, TimeUnit.SECONDS));
            }
        }

        assertThat(responses).extracting(MockHttpServletResponse::getStatus).containsExactly(200, 200);
        assertThat(body(responses.get(0))).isEqualTo(body(responses.get(1)));
        assertThat(body(read(subject, id)).get("version").asLong()).isEqualTo(2);
    }

    @Test
    void grantRevokedWhileTheWithdrawalWaitsMeansNoChange() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject, TWO_SELLABLE);
        JsonNode before = body(read(subject, id));

        try (ExecutorService caller = Executors.newSingleThreadExecutor();
                Connection revocation = dataSource.getConnection()) {
            revocation.setAutoCommit(false);
            update(
                    revocation,
                    "update catalog_maintainer_grant set status = 'REVOKED', revoked_at = now() where subject = ?",
                    subject);
            Future<MockHttpServletResponse> command =
                    caller.submit(() -> withdrawVariant(subject, id, VARIANT, newKey(), 1));
            awaitBlockedCommands(1);
            revocation.commit();

            assertProblem(command.get(10, TimeUnit.SECONDS), 403, "FORBIDDEN");
        }
        assertThat(body(read(activeMaintainer(), id))).isEqualTo(before);
    }

    @ParameterizedTest
    @CsvSource({"product,update", "product_variant,update", "product_draft_variant,update", "product_command,insert"})
    void failureAtEachWriteChangesNothing(String failingTable, String event) throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject, TWO_SELLABLE);
        String key = newKey();
        JsonNode before = body(read(subject, id));
        Counts rows = counts();

        jdbc.execute("create function fail_write() returns trigger language plpgsql as"
                + " $$ begin raise exception 'injected failure'; end $$");
        jdbc.execute("create trigger fail_write before " + event + " on " + failingTable
                + " for each row execute function fail_write()");
        try {
            assertThatThrownBy(() -> withdrawVariant(subject, id, VARIANT, key, 1))
                    .hasStackTraceContaining("injected failure");
        } finally {
            jdbc.execute("drop trigger fail_write on " + failingTable);
            jdbc.execute("drop function fail_write()");
        }

        assertThat(body(read(subject, id))).isEqualTo(before);
        assertThat(counts()).isEqualTo(rows);
        assertThat(withdrawVariant(subject, id, VARIANT, key, 1).getStatus()).isEqualTo(200);
    }

    @Test
    @Timeout(30)
    void readerSeesTheOldOrTheNewProductButNeverAMix() throws Exception {
        String subject = activeMaintainer();
        String id = publishedProduct(subject);
        JsonNode before = body(read(subject, id));
        jdbc.execute("create function pause_command() returns trigger language plpgsql as"
                + " $$ begin perform pg_advisory_xact_lock(4243); return new; end $$");
        jdbc.execute("create trigger pause_command before insert on product_command"
                + " for each row execute function pause_command()");
        try (ExecutorService caller = Executors.newSingleThreadExecutor();
                Connection gate = dataSource.getConnection()) {
            gate.createStatement().execute("select pg_advisory_lock(4243)");
            try {
                // The last sellable variant: the variant and the product state change in one commit.
                Future<MockHttpServletResponse> command =
                        caller.submit(() -> withdrawVariant(subject, id, VARIANT, newKey(), 1));
                awaitBlockedCommands(1);
                assertThat(body(read(subject, id))).isEqualTo(before);

                gate.createStatement().execute("select pg_advisory_unlock(4243)");
                do {
                    JsonNode product = body(read(subject, id));
                    boolean withdrawn = "WITHDRAWN".equals(product.get("state").asString());
                    assertThat(product.get("version").asLong()).isEqualTo(withdrawn ? 2 : 1);
                    assertThat(product.at("/public/variants/1/sellable").asBoolean())
                            .isEqualTo(!withdrawn);
                } while (!command.isDone());
                assertThat(command.get(10, TimeUnit.SECONDS).getStatus()).isEqualTo(200);
            } finally {
                // The pool keeps the connection, so the session lock must be released here.
                gate.createStatement().execute("select pg_advisory_unlock_all()");
            }
        } finally {
            jdbc.execute("drop trigger pause_command on product_command");
            jdbc.execute("drop function pause_command()");
        }
        assertThat(body(read(subject, id)).get("state").asString()).isEqualTo("WITHDRAWN");
    }

    private int sellableVariants(String productId) {
        Integer rows = jdbc.queryForObject(
                "select count(*) from product_variant where product_id = ?::uuid and sellable",
                Integer.class,
                productId);
        return rows == null ? 0 : rows;
    }
}
