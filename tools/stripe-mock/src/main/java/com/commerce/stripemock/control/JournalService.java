package com.commerce.stripemock.control;

import com.commerce.stripemock.platform.UuidV7Generator;
import com.commerce.stripemock.stripeapi.CallResult;
import com.commerce.stripemock.stripeapi.StripeCall;
import jakarta.persistence.EntityManager;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Owns the journal: the hook adds the calls of a label, and the control API reads them. */
@Service
class JournalService {

    /** PostgreSQL orders a UUID in the same way as its text. {@code UUID.compareTo} does not. */
    private static final Comparator<JournalReply.Entry> BY_TIME_THEN_ID =
            Comparator.comparing(JournalReply.Entry::at).thenComparing(JournalReply.Entry::id);

    private final JournalEntries entries;
    private final EntityManager entityManager;
    private final UuidV7Generator ids;

    JournalService(JournalEntries entries, EntityManager entityManager, UuidV7Generator ids) {
        this.entries = entries;
        this.entityManager = entityManager;
        this.ids = ids;
    }

    /** The call must have a label. */
    @Transactional
    void add(StripeCall call, @Nullable UUID faultRuleId, CallResult result) {
        entityManager.persist(new JournalEntry(ids.next(), call, faultRuleId, result));
    }

    /** {@code REPEATABLE_READ}: all reads show the same moment, so a charge never appears without its intent. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    JournalReply read(String label) {
        Stream<JournalReply.Entry> calls = entries.findByScenarioLabelOrderByOccurredAtAscIdAsc(label).stream()
                .map(JournalReply.CallEntry::of);
        List<JournalReply.Entry> merged = Stream.concat(calls, entries.findDeliveries(label).stream())
                .sorted(BY_TIME_THEN_ID)
                .toList();
        var objects = new JournalReply.JournalObjects(
                entries.findPaymentIntents(label), entries.findCharges(label), entries.findRefunds(label));
        return new JournalReply(label, merged, objects);
    }
}
