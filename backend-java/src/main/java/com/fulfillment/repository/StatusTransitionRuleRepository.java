package com.fulfillment.repository;

import com.fulfillment.entity.StatusTransitionRule;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface StatusTransitionRuleRepository extends JpaRepository<StatusTransitionRule, Long> {

    List<StatusTransitionRule> findByIsActiveTrueOrderByPriorityDesc();

    List<StatusTransitionRule> findByRuleTypeAndIsActiveTrueOrderByPriorityDesc(String ruleType);

    @Query("SELECT r FROM StatusTransitionRule r WHERE r.ruleType = :ruleType AND r.isActive = true " +
           "AND (r.fromStatus IS NULL OR r.fromStatus = :fromStatus) " +
           "ORDER BY r.priority DESC")
    List<StatusTransitionRule> findApplicableRules(
        @Param("ruleType") String ruleType,
        @Param("fromStatus") String fromStatus
    );

    List<StatusTransitionRule> findByRuleConditionAndIsActiveTrueOrderByPriorityDesc(String ruleCondition);

    Optional<StatusTransitionRule> findByRuleNameAndIsActiveTrue(String ruleName);

    @Query("SELECT r FROM StatusTransitionRule r WHERE r.isActive = true ORDER BY r.ruleType, r.priority DESC")
    List<StatusTransitionRule> findAllActiveRules();
}
