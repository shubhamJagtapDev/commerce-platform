package com.commerce.stripemock.control;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

@Repository
interface FaultRules extends JpaRepository<FaultRule, UUID> {

    /**
     * Waits for a rule that another call is using. If that call used the last one, PostgreSQL checks the row again and
     * gives the next rule that matches.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select rule from FaultRule rule
             where rule.scenario = :scenario and rule.operation = :operation and rule.remaining > 0
             order by rule.createdAt, rule.id
            """)
    Optional<FaultRule> lockOldest(String scenario, FaultOperation operation, Limit limit);

    List<FaultRule> findByScenarioOrderByCreatedAtAscIdAsc(String scenario);

    /** 0: no rule has this ID. */
    @Modifying
    @Query("delete from FaultRule rule where rule.id = :id")
    int deleteRule(UUID id);

    @Modifying
    @Query("delete from FaultRule rule where rule.scenario = :scenario")
    void deleteRulesOf(String scenario);
}
