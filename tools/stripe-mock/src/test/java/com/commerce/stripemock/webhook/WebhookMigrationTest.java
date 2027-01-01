package com.commerce.stripemock.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.commerce.stripemock.StripeMockDatabase;
import com.commerce.stripemock.support.StripeMockTestApplication;
import com.commerce.stripemock.support.StripeRows;
import com.commerce.stripemock.support.TestKeys;
import com.commerce.stripemock.support.UncommittedEvent;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** The first start with the sender, on a database that COM-116 already used (schema.md, section 8). */
class WebhookMigrationTest {

    private static final String LAST_VERSION_OF_COM_116 = "4";

    private final TestKeys keys;

    WebhookMigrationTest(TestInfo test) {
        this.keys = new TestKeys(test);
    }

    /** T121-06. The new event arrives, so the sender ran. It takes the oldest event first, so it did not see the old one. */
    @Test
    void anEventFromBeforeTheMigrationIsNeverSent() throws Exception {
        String oldLabel = keys.next();
        String newLabel = keys.next();
        String oldEventId = "evt_000000000000000000000001";
        DriverManagerDataSource database = StripeMockDatabase.newDatabase(LAST_VERSION_OF_COM_116);
        JdbcClient.create(database)
                .sql("""
                        insert into stripe_mock.event (id, type, scenario_label, body, created_at)
                        values (?, 'payment_intent.succeeded', ?, ?, now() - interval '1 day')
                        """)
                .params(oldEventId, oldLabel, "{\"order_id\":\"" + oldLabel + "\"}")
                .update();

        try (StripeMockTestApplication stripeMock = StripeMockTestApplication.start(
                "--STRIPE_MOCK_DB_URL=" + database.getUrl(), "--stripe-mock.webhook.poll-interval=50ms")) {
            try (UncommittedEvent newEvent = UncommittedEvent.insert(stripeMock, newLabel)) {
                newEvent.commit();
            }
            await().atMost(Duration.ofSeconds(15))
                    .untilAsserted(() -> assertThat(stripeMock.receiver().deliveriesWith(newLabel))
                            .hasSize(1));

            StripeRows rows = new StripeRows(stripeMock);
            assertThat(stripeMock.receiver().deliveriesWith(oldLabel)).isEmpty();
            assertThat(rows.deliveryStatus(oldEventId)).isEqualTo("delivered");
            assertThat(rows.deliveries(oldEventId)).isEmpty();
        }
    }
}
