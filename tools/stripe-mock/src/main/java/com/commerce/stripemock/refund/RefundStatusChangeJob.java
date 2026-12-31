package com.commerce.stripemock.refund;

import com.commerce.stripemock.paymentintent.Charges;
import com.commerce.stripemock.platform.DatabaseTime;
import com.commerce.stripemock.platform.StripeIds;
import com.commerce.stripemock.stripeapi.EventCaller;
import com.commerce.stripemock.webhook.EventType;
import com.commerce.stripemock.webhook.EventWriter;
import java.time.Clock;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Changes a refund after its {@code 200} (flows.md, section 7). The time of the change is in the row and not in memory, so
 * a stop loses nothing.
 */
@Component
class RefundStatusChangeJob {
    private static final int BATCH_SIZE = 50;
    /** The failure reason of the refundFail card (api.md, section 4). */
    private static final String EXPIRED_OR_CANCELED_CARD = "expired_or_canceled_card";

    private final Refunds refundsRepo;
    private final Charges chargesRepo;
    private final StripeIds ids;
    private final Clock clock;
    private final EventWriter eventWriter;

    RefundStatusChangeJob(
            Refunds refundsRepo, Charges chargesRepo, StripeIds ids, Clock clock, EventWriter eventWriter) {
        this.refundsRepo = refundsRepo;
        this.chargesRepo = chargesRepo;
        this.ids = ids;
        this.clock = clock;
        this.eventWriter = eventWriter;
    }

    /** One transaction for the batch: the locks, the changes and their events. */
    @Scheduled(fixedDelayString = "${stripe-mock.refund.timer-interval}")
    @Transactional
    void changeDueRefunds() {
        refundsRepo.lockDue(DatabaseTime.now(clock), Limit.of(BATCH_SIZE)).forEach(this::changeStatus);
    }

    /** The status of now decides the next one, so the row needs no column for it. */
    private void changeStatus(Refund refund) {
        switch (refund.getStatus()) {
            case SUCCEEDED -> {
                refund.fail(EXPIRED_OR_CANCELED_CARD, ids.balanceTransaction());
                writeEvents(refund, EventType.REFUND_UPDATED, EventType.REFUND_FAILED);
            }
            case PENDING -> {
                refund.settle();
                writeEvents(refund, EventType.REFUND_UPDATED);
            }
            case FAILED -> throw new IllegalStateException("A failed refund is final: " + refund.getId());
        }
    }

    /** Call it after the change: the event shows the new state. */
    private void writeEvents(Refund refund, EventType... types) {
        var charge = chargesRepo.findById(refund.getChargeId()).orElseThrow();
        var reply = RefundReply.of(refund, charge);
        for (EventType type : types) {
            eventWriter.write(type, reply, refund.getScenarioLabel(), EventCaller.NONE);
        }
    }
}
