package com.commerce.stripemock.webhook;

import com.commerce.stripemock.platform.DatabaseTime;
import com.commerce.stripemock.platform.StripeIds;
import com.commerce.stripemock.stripeapi.EventCaller;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Component
public class EventWriter {
    private final EntityManager entityManager;
    private final Clock clock;
    private final StripeIds ids;
    private final JsonMapper jsonMapper;

    public EventWriter(EntityManager entityManager, Clock clock, StripeIds ids, JsonMapper jsonMapper) {
        this.entityManager = entityManager;
        this.clock = clock;
        this.ids = ids;
        this.jsonMapper = jsonMapper;
    }

    /**
     * {@code dataObject} is the reply object of the change. {@code MANDATORY}: without an open transaction this throws,
     * because an event must commit together with its change, or not at all.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void write(EventType eventType, Object dataObject, @Nullable String label, EventCaller caller) {
        String id = ids.event();
        Instant now = DatabaseTime.now(clock);
        String body = jsonMapper.writeValueAsString(EventReply.of(id, eventType, dataObject, caller, now));
        entityManager.persist(new Event(id, eventType, label, body, now));
    }
}
