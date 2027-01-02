package com.commerce.stripemock.refund;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.stereotype.Repository;

@Repository
interface Refunds extends JpaRepository<Refund, String> {

    /** {@code null} for an unknown refund, or one without a label. */
    @Query("select refund.scenarioLabel from Refund refund where refund.id = :id")
    @Nullable
    String findLabel(String id);

    /** For the refund total. Lock the charge first, or another refund can commit after this read. */
    List<Refund> findAllByChargeId(String chargeId);

    /** Newest refunds first. The ID is the tiebreaker for refunds created at the same time. */
    List<Refund> findByChargeIdOrderByCreatedAtDescIdDesc(String chargeId, Limit limit);

    /**
     * The refunds that must change now, the oldest time first. {@code -2} is Hibernate's {@code SKIP LOCKED}: a refund
     * that another transaction holds is left out, and the next run finds it.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("select refund from Refund refund where refund.autoChangeAt <= :now order by refund.autoChangeAt asc")
    List<Refund> lockDue(Instant now, Limit limit);
}
