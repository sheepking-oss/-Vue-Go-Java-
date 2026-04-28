package com.fulfillment.service;

import com.fulfillment.entity.Order;
import com.fulfillment.entity.StatusTransitionRule;
import com.fulfillment.repository.OrderRepository;
import com.fulfillment.repository.StatusTransitionRuleRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.annotation.PostConstruct;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class StatusTransitionRuleEngine {

    private final StatusTransitionRuleRepository ruleRepository;
    private final OrderRepository orderRepository;

    private final Map<String, ConditionEvaluator> conditionEvaluators = new LinkedHashMap<>();
    private final Map<String, ActionExecutor> actionExecutors = new LinkedHashMap<>();

    @FunctionalInterface
    public interface ConditionEvaluator {
        boolean evaluate(EvaluationContext context);
    }

    @FunctionalInterface
    public interface ActionExecutor {
        ExecutionResult execute(EvaluationContext context, Map<String, Object> params);
    }

    public static class EvaluationContext {
        private final String parentOrderNo;
        private final Order sourceOrder;
        private final List<Order> allChildren;
        private final Map<Long, List<Order>> childrenByWarehouse;
        private final String fromStatus;
        private final String toStatus;
        private final Map<String, Object> metadata;

        public EvaluationContext(String parentOrderNo, Order sourceOrder, List<Order> allChildren,
                                  Map<Long, List<Order>> childrenByWarehouse,
                                  String fromStatus, String toStatus) {
            this.parentOrderNo = parentOrderNo;
            this.sourceOrder = sourceOrder;
            this.allChildren = allChildren;
            this.childrenByWarehouse = childrenByWarehouse;
            this.fromStatus = fromStatus;
            this.toStatus = toStatus;
            this.metadata = new HashMap<>();
        }

        public String getParentOrderNo() { return parentOrderNo; }
        public Order getSourceOrder() { return sourceOrder; }
        public List<Order> getAllChildren() { return allChildren; }
        public Map<Long, List<Order>> getChildrenByWarehouse() { return childrenByWarehouse; }
        public String getFromStatus() { return fromStatus; }
        public String getToStatus() { return toStatus; }
        public Map<String, Object> getMetadata() { return metadata; }
    }

    public static class ExecutionResult {
        private final boolean success;
        private final String targetStatus;
        private final Map<String, Object> resultData;
        private final String errorMessage;

        private ExecutionResult(boolean success, String targetStatus, 
                                Map<String, Object> resultData, String errorMessage) {
            this.success = success;
            this.targetStatus = targetStatus;
            this.resultData = resultData;
            this.errorMessage = errorMessage;
        }

        public static ExecutionResult success(String targetStatus) {
            return new ExecutionResult(true, targetStatus, new HashMap<>(), null);
        }

        public static ExecutionResult success(String targetStatus, Map<String, Object> data) {
            return new ExecutionResult(true, targetStatus, data, null);
        }

        public static ExecutionResult fail(String errorMessage) {
            return new ExecutionResult(false, null, new HashMap<>(), errorMessage);
        }

        public boolean isSuccess() { return success; }
        public String getTargetStatus() { return targetStatus; }
        public Map<String, Object> getResultData() { return resultData; }
        public String getErrorMessage() { return errorMessage; }
    }

    public static class RuleResult {
        private final boolean matched;
        private final StatusTransitionRule matchedRule;
        private final ExecutionResult executionResult;
        private final int priority;

        private RuleResult(boolean matched, StatusTransitionRule matchedRule, 
                            ExecutionResult executionResult, int priority) {
            this.matched = matched;
            this.matchedRule = matchedRule;
            this.executionResult = executionResult;
            this.priority = priority;
        }

        public static RuleResult match(StatusTransitionRule rule, ExecutionResult result) {
            return new RuleResult(true, rule, result, rule.getPriority());
        }

        public static RuleResult noMatch() {
            return new RuleResult(false, null, null, Integer.MIN_VALUE);
        }

        public boolean isMatched() { return matched; }
        public StatusTransitionRule getMatchedRule() { return matchedRule; }
        public ExecutionResult getExecutionResult() { return executionResult; }
        public int getPriority() { return priority; }
    }

    @PostConstruct
    public void init() {
        registerConditionEvaluators();
        registerActionExecutors();
        ensureDefaultRules();
    }

    private void registerConditionEvaluators() {
        conditionEvaluators.put(StatusTransitionRule.RuleCondition.ALL_CHILDREN_COMPLETED, this::allChildrenCompleted);
        conditionEvaluators.put(StatusTransitionRule.RuleCondition.ALL_CHILDREN_CANCELLED, this::allChildrenCancelled);
        conditionEvaluators.put(StatusTransitionRule.RuleCondition.ANY_CHILD_EXCEPTION, this::anyChildException);
        conditionEvaluators.put(StatusTransitionRule.RuleCondition.ANY_CHILD_SHIPPING, this::anyChildShipping);
        conditionEvaluators.put(StatusTransitionRule.RuleCondition.ANY_CHILD_COMPLETED, this::anyChildCompleted);
        conditionEvaluators.put(StatusTransitionRule.RuleCondition.MIXED_STATUS, this::mixedStatus);
        conditionEvaluators.put(StatusTransitionRule.RuleCondition.PERCENTAGE_THRESHOLD, this::percentageThreshold);
        conditionEvaluators.put(StatusTransitionRule.RuleCondition.WAREHOUSE_BASED, this::warehouseBased);
    }

    private void registerActionExecutors() {
        actionExecutors.put(StatusTransitionRule.ActionType.UPDATE_PARENT_STATUS, this::updateParentStatus);
        actionExecutors.put(StatusTransitionRule.ActionType.UPDATE_ALL_CHILDREN, this::updateAllChildren);
        actionExecutors.put(StatusTransitionRule.ActionType.TRIGGER_AGGREGATION, this::triggerAggregation);
        actionExecutors.put(StatusTransitionRule.ActionType.SEND_NOTIFICATION, this::sendNotification);
        actionExecutors.put(StatusTransitionRule.ActionType.CREATE_EXCEPTION, this::createException);
    }

    @Transactional
    public void ensureDefaultRules() {
        long count = ruleRepository.count();
        if (count > 0) {
            log.info("规则已存在，跳过默认规则创建");
            return;
        }

        log.info("创建默认状态流转规则...");

        List<StatusTransitionRule> defaultRules = createDefaultRules();
        ruleRepository.saveAll(defaultRules);

        log.info("创建了 {} 条默认规则", defaultRules.size());
    }

    private List<StatusTransitionRule> createDefaultRules() {
        List<StatusTransitionRule> rules = new ArrayList<>();

        StatusTransitionRule exceptionRule = new StatusTransitionRule();
        exceptionRule.setRuleName("异常优先规则");
        exceptionRule.setRuleType(StatusTransitionRule.RuleType.CHILD_TO_PARENT);
        exceptionRule.setRuleCondition(StatusTransitionRule.RuleCondition.ANY_CHILD_EXCEPTION);
        exceptionRule.setActionType(StatusTransitionRule.ActionType.UPDATE_PARENT_STATUS);
        exceptionRule.setPriority(100);
        exceptionRule.setDescription("任何子单异常时，父单标记为异常");
        Map<String, Object> exceptionParams = new HashMap<>();
        exceptionParams.put("targetStatus", "EXCEPTION");
        exceptionRule.setActionParams(exceptionParams);
        exceptionRule.setIsActive(true);
        rules.add(exceptionRule);

        StatusTransitionRule allCompletedRule = new StatusTransitionRule();
        allCompletedRule.setRuleName("全部完成规则");
        allCompletedRule.setRuleType(StatusTransitionRule.RuleType.CHILD_TO_PARENT);
        allCompletedRule.setRuleCondition(StatusTransitionRule.RuleCondition.ALL_CHILDREN_COMPLETED);
        allCompletedRule.setActionType(StatusTransitionRule.ActionType.UPDATE_PARENT_STATUS);
        allCompletedRule.setPriority(90);
        allCompletedRule.setDescription("所有子单完成时，父单标记为完成");
        Map<String, Object> completedParams = new HashMap<>();
        completedParams.put("targetStatus", "COMPLETED");
        allCompletedRule.setActionParams(completedParams);
        allCompletedRule.setIsActive(true);
        rules.add(allCompletedRule);

        StatusTransitionRule allCancelledRule = new StatusTransitionRule();
        allCancelledRule.setRuleName("全部取消规则");
        allCancelledRule.setRuleType(StatusTransitionRule.RuleType.CHILD_TO_PARENT);
        allCancelledRule.setRuleCondition(StatusTransitionRule.RuleCondition.ALL_CHILDREN_CANCELLED);
        allCancelledRule.setActionType(StatusTransitionRule.ActionType.UPDATE_PARENT_STATUS);
        allCancelledRule.setPriority(80);
        allCancelledRule.setDescription("所有子单取消时，父单标记为取消");
        Map<String, Object> cancelledParams = new HashMap<>();
        cancelledParams.put("targetStatus", "CANCELLED");
        allCancelledRule.setActionParams(cancelledParams);
        allCancelledRule.setIsActive(true);
        rules.add(allCancelledRule);

        StatusTransitionRule anyShippingRule = new StatusTransitionRule();
        anyShippingRule.setRuleName("发货中规则");
        anyShippingRule.setRuleType(StatusTransitionRule.RuleType.CHILD_TO_PARENT);
        anyShippingRule.setRuleCondition(StatusTransitionRule.RuleCondition.ANY_CHILD_SHIPPING);
        anyShippingRule.setActionType(StatusTransitionRule.ActionType.UPDATE_PARENT_STATUS);
        anyShippingRule.setPriority(70);
        anyShippingRule.setDescription("任何子单发货中时，父单标记为发货中");
        Map<String, Object> shippingParams = new HashMap<>();
        shippingParams.put("targetStatus", "SHIPPING");
        anyShippingRule.setActionParams(shippingParams);
        anyShippingRule.setIsActive(true);
        rules.add(anyShippingRule);

        StatusTransitionRule anyCompletedRule = new StatusTransitionRule();
        anyCompletedRule.setRuleName("部分完成规则");
        anyCompletedRule.setRuleType(StatusTransitionRule.RuleType.CHILD_TO_PARENT);
        anyCompletedRule.setRuleCondition(StatusTransitionRule.RuleCondition.ANY_CHILD_COMPLETED);
        anyCompletedRule.setActionType(StatusTransitionRule.ActionType.UPDATE_PARENT_STATUS);
        anyCompletedRule.setPriority(60);
        anyCompletedRule.setDescription("任何子单完成时，父单标记为发货中");
        Map<String, Object> partCompletedParams = new HashMap<>();
        partCompletedParams.put("targetStatus", "SHIPPING");
        anyCompletedRule.setActionParams(partCompletedParams);
        anyCompletedRule.setIsActive(true);
        rules.add(anyCompletedRule);

        StatusTransitionRule mixedRule = new StatusTransitionRule();
        mixedRule.setRuleName("混合状态规则");
        mixedRule.setRuleType(StatusTransitionRule.RuleType.CHILD_TO_PARENT);
        mixedRule.setRuleCondition(StatusTransitionRule.RuleCondition.MIXED_STATUS);
        mixedRule.setActionType(StatusTransitionRule.ActionType.TRIGGER_AGGREGATION);
        mixedRule.setPriority(50);
        mixedRule.setDescription("混合状态时触发详细聚合");
        mixedRule.setIsActive(true);
        rules.add(mixedRule);

        return rules;
    }

    public List<RuleResult> evaluateRules(EvaluationContext context, String ruleType) {
        List<StatusTransitionRule> rules = ruleRepository.findApplicableRules(ruleType, context.getFromStatus());
        
        List<RuleResult> results = new ArrayList<>();
        
        for (StatusTransitionRule rule : rules) {
            ConditionEvaluator evaluator = conditionEvaluators.get(rule.getRuleCondition());
            if (evaluator == null) {
                log.warn("未找到条件计算器: {}", rule.getRuleCondition());
                continue;
            }

            try {
                boolean matched = evaluator.evaluate(context);
                if (matched) {
                    ActionExecutor executor = actionExecutors.get(rule.getActionType());
                    if (executor == null) {
                        log.warn("未找到动作执行器: {}", rule.getActionType());
                        results.add(RuleResult.match(rule, ExecutionResult.fail("无执行器")));
                        continue;
                    }

                    ExecutionResult result = executor.execute(context, rule.getActionParams());
                    results.add(RuleResult.match(rule, result));
                }
            } catch (Exception e) {
                log.error("规则评估失败: {}", rule.getRuleName(), e);
            }
        }

        results.sort(Comparator.comparingInt(RuleResult::getPriority).reversed());
        return results;
    }

    public Optional<RuleResult> getHighestPriorityResult(List<RuleResult> results) {
        return results.stream()
            .filter(RuleResult::isMatched)
            .filter(r -> r.getExecutionResult() != null && r.getExecutionResult().isSuccess())
            .findFirst();
    }

    private boolean allChildrenCompleted(EvaluationContext context) {
        return context.getAllChildren().stream()
            .allMatch(o -> "COMPLETED".equals(o.getStatus()));
    }

    private boolean allChildrenCancelled(EvaluationContext context) {
        return context.getAllChildren().stream()
            .allMatch(o -> "CANCELLED".equals(o.getStatus()));
    }

    private boolean anyChildException(EvaluationContext context) {
        return context.getAllChildren().stream()
            .anyMatch(o -> "EXCEPTION".equals(o.getStatus()));
    }

    private boolean anyChildShipping(EvaluationContext context) {
        return context.getAllChildren().stream()
            .anyMatch(o -> "SHIPPING".equals(o.getStatus()));
    }

    private boolean anyChildCompleted(EvaluationContext context) {
        return context.getAllChildren().stream()
            .anyMatch(o -> "COMPLETED".equals(o.getStatus()));
    }

    private boolean mixedStatus(EvaluationContext context) {
        long distinctStatusCount = context.getAllChildren().stream()
            .map(Order::getStatus)
            .distinct()
            .count();
        return distinctStatusCount > 1;
    }

    private boolean percentageThreshold(EvaluationContext context) {
        long total = context.getAllChildren().size();
        if (total == 0) return false;

        long completedCount = context.getAllChildren().stream()
            .filter(o -> "COMPLETED".equals(o.getStatus()))
            .count();

        double percentage = (double) completedCount / total * 100;
        return percentage >= 50;
    }

    private boolean warehouseBased(EvaluationContext context) {
        return !context.getChildrenByWarehouse().isEmpty();
    }

    private ExecutionResult updateParentStatus(EvaluationContext context, Map<String, Object> params) {
        String targetStatus = (String) params.get("targetStatus");
        if (targetStatus == null) {
            return ExecutionResult.fail("目标状态未指定");
        }
        return ExecutionResult.success(targetStatus, params);
    }

    private ExecutionResult updateAllChildren(EvaluationContext context, Map<String, Object> params) {
        return ExecutionResult.success(null, params);
    }

    private ExecutionResult triggerAggregation(EvaluationContext context, Map<String, Object> params) {
        Map<String, Object> result = new HashMap<>();
        result.put("triggerAggregation", true);
        result.put("parentOrderNo", context.getParentOrderNo());
        return ExecutionResult.success(null, result);
    }

    private ExecutionResult sendNotification(EvaluationContext context, Map<String, Object> params) {
        Map<String, Object> result = new HashMap<>(params);
        result.put("notificationType", params.getOrDefault("type", "STATUS_CHANGE"));
        return ExecutionResult.success(null, result);
    }

    private ExecutionResult createException(EvaluationContext context, Map<String, Object> params) {
        Map<String, Object> result = new HashMap<>(params);
        result.put("createException", true);
        return ExecutionResult.success(null, result);
    }

    public List<StatusTransitionRule> getAllActiveRules() {
        return ruleRepository.findByIsActiveTrueOrderByPriorityDesc();
    }

    public StatusTransitionRule createRule(StatusTransitionRule rule) {
        return ruleRepository.save(rule);
    }

    public void deactivateRule(Long ruleId) {
        ruleRepository.findById(ruleId).ifPresent(rule -> {
            rule.setIsActive(false);
            ruleRepository.save(rule);
        });
    }
}
