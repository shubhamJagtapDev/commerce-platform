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

/** A discard changes all or nothing: races, failed writes, readers during the commit, and revocation. */
@SpringBootTest(
        properties = {
            "commerce.local-bearer.enabled=false",
            "CATALOG_IDEMPOTENCY_HMAC_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class ProductDiscardAtomicityTest extends ProductPublishTestSupport {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    @Test
    void sameDiscardTwiceAtOnceIsAppliedOnce() throws Exception {
        String subject = activeMaintainer();
        String id = createdProductId(subject, COMPLETE);
        String key = newKey();
        List<MockHttpServletResponse> responses = new ArrayList<>();

        try (ExecutorService callers = Executors.newFixedThreadPool(2)) {
            Callable<MockHttpServletResponse> command = () -> discard(subject, id, key, 0);
            for (Future<MockHttpServletResponse> result : callers.invokeAll(List.of(command, command))) {
                responses.add(result.get(10, TimeUnit.SECONDS));
            }
        }

        assertThat(responses).extracting(MockHttpServletResponse::getStatus).containsExactly(200, 200);
        assertThat(body(responses.get(0))).isEqualTo(body(responses.get(1)));
        assertThat(jdbc.queryForObject(
                        "select count(*) from product_command where product_id = ?::uuid and operation = 'DISCARD'",
                        Integer.class,
                        id))
                .isEqualTo(1);
        assertProblem(read(subject, id), 404, "PRODUCT_NOT_FOUND");
    }

    @Test
    @Timeout(30)
    void discardAndPublishAtOnceLeaveExactlyOneOutcome() throws Exception {
        String first = activeMaintainer();
        String second = activeMaintainer();
        String id = createdProductId(first, COMPLETE);
        List<MockHttpServletResponse> responses = new ArrayList<>();

        try (ExecutorService callers = Executors.newFixedThreadPool(2);
                Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock =
                    holder.prepareStatement("select id from product where id = ?::uuid for update")) {
                lock.setString(1, id);
                lock.executeQuery().close();
            }
            Future<MockHttpServletResponse> discard = callers.submit(() -> discard(first, id, newKey(), 0));
            Future<MockHttpServletResponse> publish = callers.submit(() -> publish(second, id, newKey(), 0));
            awaitBlockedCommands(2);
            holder.commit();
            responses.add(discard.get(10, TimeUnit.SECONDS));
            responses.add(publish.get(10, TimeUnit.SECONDS));
        }

        // Either discard wins and publish finds no product, or publish wins and discard finds a published one.
        boolean discarded = responses.get(0).getStatus() == 200;
        if (discarded) {
            assertProblem(responses.get(1), 404, "PRODUCT_NOT_FOUND");
            assertProblem(read(first, id), 404, "PRODUCT_NOT_FOUND");
        } else {
            assertProblem(responses.get(0), 409, "VERSION_CONFLICT");
            assertThat(responses.get(1).getStatus()).isEqualTo(200);
            assertThat(body(read(first, id)).get("state").asString()).isEqualTo("PUBLISHED");
        }
    }

    @Test
    void grantRevokedWhileTheDiscardWaitsMeansNoChange() throws Exception {
        String subject = activeMaintainer();
        String id = createdProductId(subject, COMPLETE);
        JsonNode before = body(read(subject, id));

        try (ExecutorService caller = Executors.newSingleThreadExecutor();
                Connection revocation = dataSource.getConnection()) {
            revocation.setAutoCommit(false);
            update(
                    revocation,
                    "update catalog_maintainer_grant set status = 'REVOKED', revoked_at = now() where subject = ?",
                    subject);
            Future<MockHttpServletResponse> command = caller.submit(() -> discard(subject, id, newKey(), 0));
            awaitBlockedCommands(1);
            revocation.commit();

            assertProblem(command.get(10, TimeUnit.SECONDS), 403, "FORBIDDEN");
        }
        assertThat(body(read(activeMaintainer(), id))).isEqualTo(before);
    }

    @ParameterizedTest
    @CsvSource({"product,delete", "product_draft,delete", "product_draft_variant,delete", "product_command,insert"})
    void failureAtEachWriteKeepsTheProductAndTheDraft(String failingTable, String event) throws Exception {
        String subject = activeMaintainer();
        String id = createdProductId(subject, COMPLETE);
        String key = newKey();
        JsonNode before = body(read(subject, id));
        Counts rows = counts();

        jdbc.execute("create function fail_write() returns trigger language plpgsql as"
                + " $$ begin raise exception 'injected failure'; end $$");
        jdbc.execute("create trigger fail_write before " + event + " on " + failingTable
                + " for each row execute function fail_write()");
        try {
            assertThatThrownBy(() -> discard(subject, id, key, 0)).hasStackTraceContaining("injected failure");
        } finally {
            jdbc.execute("drop trigger fail_write on " + failingTable);
            jdbc.execute("drop function fail_write()");
        }

        assertThat(body(read(subject, id))).isEqualTo(before);
        assertThat(counts()).isEqualTo(rows);
        assertThat(discard(subject, id, key, 0).getStatus()).isEqualTo(200);
    }

    @Test
    @Timeout(30)
    void readerSeesTheWholeProductOrNothing() throws Exception {
        String subject = activeMaintainer();
        String id = createdProductId(subject, COMPLETE);
        JsonNode before = body(read(subject, id));
        jdbc.execute("create function pause_command() returns trigger language plpgsql as"
                + " $$ begin perform pg_advisory_xact_lock(4244); return new; end $$");
        jdbc.execute("create trigger pause_command before insert on product_command"
                + " for each row execute function pause_command()");
        try (ExecutorService caller = Executors.newSingleThreadExecutor();
                Connection gate = dataSource.getConnection()) {
            gate.createStatement().execute("select pg_advisory_lock(4244)");
            try {
                Future<MockHttpServletResponse> command = caller.submit(() -> discard(subject, id, newKey(), 0));
                awaitBlockedCommands(1);
                assertThat(body(read(subject, id))).isEqualTo(before);

                gate.createStatement().execute("select pg_advisory_unlock(4244)");
                do {
                    MockHttpServletResponse response = read(subject, id);
                    if (response.getStatus() == 200) {
                        assertThat(body(response)).isEqualTo(before);
                    } else {
                        assertProblem(response, 404, "PRODUCT_NOT_FOUND");
                    }
                } while (!command.isDone());
                assertThat(command.get(10, TimeUnit.SECONDS).getStatus()).isEqualTo(200);
            } finally {
                gate.createStatement().execute("select pg_advisory_unlock_all()");
            }
        } finally {
            jdbc.execute("drop trigger pause_command on product_command");
            jdbc.execute("drop function pause_command()");
        }
        assertProblem(read(subject, id), 404, "PRODUCT_NOT_FOUND");
    }
}
