package com.commerce.stripemock.paymentintent;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

@Repository
public interface PaymentIntents extends JpaRepository<PaymentIntent, String> {
    /** Calls that change one intent run one at a time. This must be the first read of the intent in a transaction. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select intent from PaymentIntent intent where intent.id = :id")
    Optional<PaymentIntent> lockById(String id);

    /**
     * {@code null} for an unknown intent, or one without a label. It loads no entity, so {@link #lockById} stays the
     * first read of the intent.
     */
    @Query("select intent.scenarioLabel from PaymentIntent intent where intent.id = :id")
    @Nullable
    String findLabel(String id);
}
