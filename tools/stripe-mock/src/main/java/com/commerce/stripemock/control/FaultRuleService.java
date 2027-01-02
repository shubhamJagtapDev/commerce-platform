package com.commerce.stripemock.control;

import com.commerce.stripemock.platform.DatabaseTime;
import com.commerce.stripemock.platform.UuidV7Generator;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Owns the fault rules: the control API changes them, and the hooks use them up. */
@Service
class FaultRuleService {

    private final FaultRules rules;
    private final EntityManager entityManager;
    private final UuidV7Generator ids;
    private final Clock clock;

    FaultRuleService(FaultRules rules, EntityManager entityManager, UuidV7Generator ids, Clock clock) {
        this.rules = rules;
        this.entityManager = entityManager;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    FaultRule add(String scenario, FaultOperation operation, FaultAction action, int times) {
        var rule = new FaultRule(ids.next(), scenario, operation, action, times, DatabaseTime.now(clock));
        entityManager.persist(rule);
        return rule;
    }

    /** The oldest first. Also the rules that are used up, so that a test can see that they were used. */
    List<FaultRule> list(String scenario) {
        return rules.findByScenarioOrderByCreatedAtAscIdAsc(scenario);
    }

    @Transactional
    void delete(UUID id) {
        if (rules.deleteRule(id) == 0) {
            throw new FaultRuleNotFoundException();
        }
    }

    @Transactional
    void deleteAll(String scenario) {
        rules.deleteRulesOf(scenario);
    }

    /**
     * Finds the oldest rule that matches, and uses it once (schema.md, section 6.6). It commits at once, or with the
     * transaction of its caller.
     */
    @Transactional
    Optional<FaultRule> useOldest(String scenario, FaultOperation operation) {
        Optional<FaultRule> rule = rules.lockOldest(scenario, operation, Limit.of(1));
        rule.ifPresent(FaultRule::useOnce);
        return rule;
    }
}
