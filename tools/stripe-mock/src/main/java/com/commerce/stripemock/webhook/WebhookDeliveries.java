package com.commerce.stripemock.webhook;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
interface WebhookDeliveries extends JpaRepository<WebhookDelivery, UUID> {

    /** For the next try number. Lock the event first, or another run can add a row after this count. */
    int countByEventId(String eventId);
}
