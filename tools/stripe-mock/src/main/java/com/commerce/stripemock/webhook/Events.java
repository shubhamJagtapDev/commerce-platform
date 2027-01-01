package com.commerce.stripemock.webhook;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.stereotype.Repository;

@Repository
interface Events extends JpaRepository<Event, String> {

    /**
     * The events that must be sent now, the oldest time first. {@code -2} is Hibernate's {@code SKIP LOCKED}: an event
     * that another transaction holds is left out, and a later run finds it.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("""
select event from Event event where event.deliveryStatus = DeliveryStatus.PENDING and event.nextAttemptAt <= :now
order by event.nextAttemptAt
""")
    List<Event> lockDue(Instant now, Limit limit);

    /**
     * For the result of a send. This must be the first read of the event in a transaction, or Hibernate gives the old
     * object. It waits for a locked event and does not skip it.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select event from Event event where event.id = :id")
    Optional<Event> lockById(String id);
}
