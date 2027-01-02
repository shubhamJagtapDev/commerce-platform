package com.commerce.stripemock.webhook;

import com.commerce.stripemock.platform.DatabaseTime;
import com.commerce.stripemock.platform.LogField;
import com.commerce.stripemock.platform.StripeMockProperties;
import com.commerce.stripemock.platform.UuidV7Generator;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends the committed events, one at a time: claim, send, record (lld.md, section 10.1). The claim and the record are two
 * short transactions, and the HTTP call is between them. {@link DeliveryHook} runs in both.
 */
@Slf4j
@Component
class WebhookSender {

    /** The first send is not a retry, so an event is sent one time more than this. */
    private final int maxRetries;

    private final Events eventsRepo;
    private final WebhookDeliveries deliveriesRepo;
    private final EntityManager entityManager;
    private final TransactionTemplate transaction;
    private final WebhookClient client;
    private final DeliveryHook hook;
    private final UuidV7Generator uuids;
    private final Clock clock;
    private final Duration lease;
    /** The wait after each failed send. Entry 0 is the wait after the first one. */
    private final List<Duration> retryBackoff;

    WebhookSender(
            Events eventsRepo,
            WebhookDeliveries deliveriesRepo,
            EntityManager entityManager,
            TransactionTemplate transaction,
            WebhookClient client,
            DeliveryHook hook,
            UuidV7Generator uuids,
            Clock clock,
            StripeMockProperties properties) {
        this.eventsRepo = eventsRepo;
        this.deliveriesRepo = deliveriesRepo;
        this.entityManager = entityManager;
        this.transaction = transaction;
        this.client = client;
        this.hook = hook;
        this.uuids = uuids;
        this.clock = clock;
        this.lease = properties.webhook().lease();
        this.retryBackoff = properties.webhook().retryBackoff();
        this.maxRetries = retryBackoff.size();
    }

    /** What the claim transaction found. */
    private sealed interface ClaimOutcome {}

    private record NothingDue() implements ClaimOutcome {}

    /** The hook said no. Another event can still be due. */
    private record Skipped() implements ClaimOutcome {}

    /** What the send and the record need from the event, after its transaction has ended. */
    private record EventClaim(
            String eventId, EventType type, @Nullable String label, String body, Instant leaseUntil)
            implements ClaimOutcome {}

    /**
     * Not transactional on purpose: the HTTP call must run with no open transaction. It sends until nothing is due, or
     * until a stop interrupts the thread.
     */
    @Scheduled(fixedDelayString = "${stripe-mock.webhook.poll-interval}")
    void sendDueEvents() {
        while (!Thread.currentThread().isInterrupted()) {
            // Commits before the send, so a slow receiver holds no connection and no row lock.
            ClaimOutcome claim = transaction.execute(_ -> claimNextEvent());
            if (claim instanceof NothingDue) {
                return;
            }
            if (!(claim instanceof EventClaim eventClaim)) {
                continue;
            }
            if (eventClaim.label() != null) {
                MDC.put(LogField.LABEL, eventClaim.label());
            }
            try {
                WebhookSendResult result = client.send(eventClaim.eventId(), eventClaim.body());
                if (result.failure() != null && Thread.currentThread().isInterrupted()) {
                    // A stop of this application cut the send, so this is no failure of the receiver. Without a
                    // row, the event is sent again when its lease ends, with the same try number.
                    log.warn("{} {} was cut by a stop", eventClaim.eventId(), eventClaim.type().value);
                    return;
                }
                // A second transaction: the one of the claim ended before the webhook send.
                transaction.executeWithoutResult(_ -> recordResult(eventClaim, result));
            } finally {
                // The thread belongs to a pool, so the next job would show this label.
                MDC.remove(LogField.LABEL);
            }
        }
    }

    /**
     * Moves the next attempt to the end of the lease, so no other run takes the event during the webhook send. After a crash,
     * nobody has to clean up: the lease ends, and the event is due again.
     *
     * <p>After a {@code false} of the hook, the event stays as the hook set it. A lease would undo a dropped or a later
     * event.
     */
    private ClaimOutcome claimNextEvent() {
        Instant now = DatabaseTime.now(clock);
        List<Event> dueEvents = eventsRepo.lockDue(now, Limit.of(1));
        if (dueEvents.isEmpty()) {
            return new NothingDue();
        }
        Event event = dueEvents.getFirst();
        if (!hook.shouldSend(event)) {
            return new Skipped();
        }
        Instant leaseUntil = DatabaseTime.of(now.plus(lease));
        event.dueAt(leaseUntil);
        return new EventClaim(event.getId(), event.getType(), event.getScenarioLabel(), event.getBody(), leaseUntil);
    }

    /**
     * The delivery row and the new state of the event commit together. Each result gets a row, also a failure: the rows
     * are the only counter of the tries.
     */
    private void recordResult(EventClaim eventClaim, WebhookSendResult webhookSendResult) {
        Event event = eventsRepo.lockById(eventClaim.eventId()).orElseThrow();

        // An equal time proves that no other run claimed the event after us. The lock keeps this true until the commit.
        // DatabaseTime makes the times comparable: PostgreSQL stores microseconds.
        if (!eventClaim.leaseUntil().equals(event.getNextAttemptAt())) {
            log.warn("{} was sent, but its lease ended and another run took it", eventClaim.eventId());
            return;
        }
        // Each earlier row is a failed send, unless the hook made a delivered event due again. Then the hook sets the
        // state again below. Count before "persist", or Hibernate writes the new row first and counts it too.
        int earlierTries = deliveriesRepo.countByEventId(event.getId());
        int tryNumber = earlierTries + 1;
        WebhookDelivery deliveryRecord =
                new WebhookDelivery(uuids.next(), eventClaim.eventId(), tryNumber, webhookSendResult);
        entityManager.persist(deliveryRecord);
        if (webhookSendResult.delivered()) {
            log.info("{} {} try {} → {}", event.getId(), event.getType().value, tryNumber, webhookSendResult.text());
            event.markDelivered();
        } else if (earlierTries < maxRetries) {
            Duration wait = retryBackoff.get(earlierTries);
            // The wait starts now, at the end of the send. A slow send could use up a wait that starts with it.
            Instant nextRetryAttemptAt = DatabaseTime.now(clock).plus(wait);
            event.dueAt(nextRetryAttemptAt);
            log.warn(
                    "{} {} try {} → {}, next try in {} ms",
                    event.getId(),
                    event.getType().value,
                    tryNumber,
                    webhookSendResult.text(),
                    wait.toMillis());
        } else {
            // No wait is left in the list. This state is final: nothing sends the event again.
            event.markFailed();
            log.warn(
                    "{} {} try {} → {}, no try is left",
                    event.getId(),
                    event.getType().value,
                    tryNumber,
                    webhookSendResult.text());
        }
        // Last, because the hook may replace the state that is set above.
        hook.afterSend(event, webhookSendResult);
    }
}
