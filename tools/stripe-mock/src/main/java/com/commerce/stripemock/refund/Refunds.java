package com.commerce.stripemock.refund;

import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
interface Refunds extends JpaRepository<Refund, String> {

    /** For the refund total. Lock the charge first, or another refund can commit after this read. */
    List<Refund> findAllByChargeId(String chargeId);

    /** Newest refunds first. The ID is the tiebreaker for refunds created at the same time. */
    List<Refund> findByChargeIdOrderByCreatedAtDescIdDesc(String chargeId, Limit limit);
}
