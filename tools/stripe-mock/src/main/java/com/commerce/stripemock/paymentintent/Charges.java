package com.commerce.stripemock.paymentintent;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

@Repository
public interface Charges extends JpaRepository<Charge, String> {

    /** The charge that decides {@code last_payment_error}, or {@code null} before the first charge. */
    default @Nullable Charge latestOf(PaymentIntent intent) {
        String chargeId = intent.getLatestChargeId();
        return chargeId == null ? null : findById(chargeId).orElseThrow();
    }

    /** Refunds of one charge run one at a time. Lock the charge before you read its refunds. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            "select charge from Charge charge where charge.paymentIntentId = :intentId and charge.status = ChargeStatus.SUCCEEDED")
    Optional<Charge> lockSucceededCharge(String intentId);
}
