package com.commerce.stripemock.paymentintent;

import org.jspecify.annotations.Nullable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
interface Charges extends JpaRepository<Charge, String> {

    /** The charge that decides {@code last_payment_error}, or {@code null} before the first charge. */
    default @Nullable Charge latestOf(PaymentIntent intent) {
        String chargeId = intent.getLatestChargeId();
        return chargeId == null ? null : findById(chargeId).orElseThrow();
    }
}
