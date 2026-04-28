package com.fulfillment.service;

import com.fulfillment.entity.*;
import com.fulfillment.enums.OrderStatus;
import com.fulfillment.repository.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ParentChildStatusControlService {

    private final OrderRepository orderRepository;
    private final OrderStatusSnapshotRepository snapshotRepository;
    private final StatusLinkageRecordRepository linkageRepository;
    private final WarehouseStatusAggregationRepository warehouseAggregationRepository;
    private final OrderAggregationRecordRepository aggregationRepository;
    private final StatusTransitionRuleEngine ruleEngine;
    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;

    private final Map<String, AggregationLock> aggregationLocks = new ConcurrentHashMap<>();

    private static class AggregationLock {
        private final String key;
        private final long timestamp;

        public AggregationLock(String key) {
            this.key = key;
            this.timestamp = System.currentTimeMillis();
        }

        public boolean isExpired() {
            return System.currentTimeMillis() - timestamp > 30000;
        }
    }

    public static class StatusChangeEvent {
        private final String orderNo;
        private final String parentOrderNo;
        private final Long warehouseId;
        private final String warehouseName;
        private final String fromStatus;
        private final String toStatus;
        private final String reason;
        private final String triggerSource;
        private final Map<String, Object> metadata;

        public StatusChangeEvent(String orderNo, String parentOrderNo, Long warehouseId,
                                  String warehouseName, String fromStatus, String toStatus,
                                  String reason, String triggerSource) {
            this.orderNo = orderNo;
            this.parentOrderNo = parentOrderNo;
            this.warehouseId = warehouseId;
            this.warehouseName = warehouseName;
            this.fromStatus = fromStatus;
            this.toStatus = toStatus;
            this.reason = reason;
            this.triggerSource = triggerSource;
            this.metadata = new HashMap<>();
        }

        public String getOrderNo() { return orderNo; }
        public String getParentOrderNo() { return parentOrderNo; }
        public Long getWarehouseId() { return warehouseId; }
        public String getWarehouseName() { return warehouseName; }
        public String getFromStatus() { return fromStatus; }
        public String getToStatus() { return toStatus; }
        public String getReason() { return reason; }
        public String getTriggerSource() { return triggerSource; }
        public Map<String, Object> getMetadata() { return metadata; }
    }

    @Transactional
    public void handleChildStatusChange(StatusChangeEvent event) {
        log.info("处理子单状态变更: 订单={}, 状态: {} -> {}", 
            event.getOrderNo(), event.getFromStatus(), event.getToStatus());

        Order child = orderRepository.findByOrderNo(event.getOrderNo())
            .orElseThrow(() -> new RuntimeException("子单不存在: " + event.getOrderNo()));

        String parentOrderNo = child.getParentOrderNo();
        if (parentOrderNo == null || parentOrderNo.isEmpty()) {
            log.info("无子单关系，无需聚合: {}", event.getOrderNo());
            return;
        }

        createStatusSnapshot(child, event);

        AggregationLock lock = aggregationLocks.putIfAbsent(parentOrderNo, 
            new AggregationLock(parentOrderNo));
        if (lock != null && !lock.isExpired()) {
            log.warn("聚合正在进行中，跳过: {}", parentOrderNo);
            return;
        }

        try {
            performAggregation(parentOrderNo, child, event);
        } finally {
            aggregationLocks.remove(parentOrderNo);
        }
    }

    @Transactional
    public void performAggregation(String parentOrderNo, Order sourceChild, StatusChangeEvent event) {
        log.info("执行聚合: 父单={}, 触发子单={}", parentOrderNo, sourceChild.getOrderNo());

        List<Order> allChildren = orderRepository.findByParentOrderNo(parentOrderNo);
        if (allChildren.isEmpty()) {
            log.warn("没有找到子单: {}", parentOrderNo);
            return;
        }

        Map<Long, List<Order>> childrenByWarehouse = allChildren.stream()
            .collect(Collectors.groupingBy(
                o -> o.getWarehouseId() != null ? o.getWarehouseId() : 0L
            ));

        StatusTransitionRuleEngine.EvaluationContext context = 
            new StatusTransitionRuleEngine.EvaluationContext(
                parentOrderNo, sourceChild, allChildren, childrenByWarehouse,
                event.getFromStatus(), event.getToStatus()
            );

        List<StatusTransitionRuleEngine.RuleResult> ruleResults = ruleEngine.evaluateRules(
            context, StatusTransitionRule.RuleType.CHILD_TO_PARENT
        );

        Optional<StatusTransitionRuleEngine.RuleResult> highestResult = 
            ruleEngine.getHighestPriorityResult(ruleResults);

        if (highestResult.isPresent()) {
            StatusTransitionRuleEngine.RuleResult result = highestResult.get();
            StatusTransitionRuleEngine.ExecutionResult execution = result.getExecutionResult();
            
            if (execution.getTargetStatus() != null) {
                applyTargetStatus(parentOrderNo, execution.getTargetStatus(), 
                    result.getMatchedRule(), event);
            }
        } else {
            applyDefaultAggregation(parentOrderNo, allChildren, event);
        }

        updateWarehouseAggregations(parentOrderNo, childrenByWarehouse);
        updateOverallAggregation(parentOrderNo, allChildren, sourceChild, event);

        publishAggregationEvent(parentOrderNo);
    }

    @Transactional
    protected void applyTargetStatus(String parentOrderNo, String targetStatus,
                                      StatusTransitionRule rule, StatusChangeEvent event) {
        log.info("应用规则结果: 父单={}, 目标状态={}, 规则={}", 
            parentOrderNo, targetStatus, rule.getRuleName());

        Order parent = orderRepository.findByOrderNo(parentOrderNo)
            .orElseThrow(() -> new RuntimeException("父单不存在: " + parentOrderNo));

        String oldStatus = parent.getStatus();
        if (oldStatus.equals(targetStatus)) {
            log.info("父单状态已为目标状态，无需变更: {}", targetStatus);
            return;
        }

        if (!OrderStatus.canTransition(oldStatus, targetStatus)) {
            log.warn("状态流转非法: {} -> {}", oldStatus, targetStatus);
            
            if ("EXCEPTION".equals(targetStatus)) {
                log.info("异常状态强制更新");
            } else {
                return;
            }
        }

        createLinkageRecord(parent, event, rule, targetStatus);

        parent.setStatus(targetStatus);
        
        switch (OrderStatus.fromCode(targetStatus)) {
            case SHIPPING:
                if (parent.getShipTime() == null) {
                    parent.setShipTime(LocalDateTime.now());
                }
                break;
            case COMPLETED:
                if (parent.getCompleteTime() == null) {
                    parent.setCompleteTime(LocalDateTime.now());
                }
                break;
            case CANCELLED:
                if (parent.getCancelTime() == null) {
                    parent.setCancelTime(LocalDateTime.now());
                    parent.setCancelReason(rule.getRuleName());
                }
                break;
            default:
                break;
        }

        orderRepository.save(parent);

        OrderStatusSnapshot snapshot = new OrderStatusSnapshot();
        snapshot.setOrderNo(parentOrderNo);
        snapshot.setParentOrderNo(parentOrderNo);
        snapshot.setSnapshotType(OrderStatusSnapshot.SnapshotType.PARENT_STATUS_CHANGE);
        snapshot.setFromStatus(oldStatus);
        snapshot.setToStatus(targetStatus);
        snapshot.setTriggerSource(OrderStatusSnapshot.TriggerSource.LINKAGE);
        snapshot.setTriggerOrderNo(event.getOrderNo());
        snapshot.setTriggerEventType("RULE_" + rule.getId());
        snapshot.setReason("规则触发: " + rule.getRuleName());
        snapshotRepository.save(snapshot);

        log.info("父单状态更新成功: {} -> {}", oldStatus, targetStatus);
    }

    @Transactional
    protected void applyDefaultAggregation(String parentOrderNo, 
                                             List<Order> allChildren,
                                             StatusChangeEvent event) {
        log.info("应用默认聚合逻辑: 父单={}", parentOrderNo);

        Order parent = orderRepository.findByOrderNo(parentOrderNo)
            .orElseThrow(() -> new RuntimeException("父单不存在: " + parentOrderNo));

        String oldStatus = parent.getStatus();
        String newStatus = calculateParentStatus(allChildren);

        if (oldStatus.equals(newStatus)) {
            log.info("父单状态未变化: {}", oldStatus);
            return;
        }

        if (!OrderStatus.canTransition(oldStatus, newStatus)) {
            log.warn("默认聚合状态流转非法: {} -> {}", oldStatus, newStatus);
            return;
        }

        createLinkageRecord(parent, event, null, newStatus);

        parent.setStatus(newStatus);
        
        switch (OrderStatus.fromCode(newStatus)) {
            case SHIPPING:
                if (parent.getShipTime() == null) {
                    parent.setShipTime(LocalDateTime.now());
                }
                break;
            case COMPLETED:
                if (parent.getCompleteTime() == null) {
                    parent.setCompleteTime(LocalDateTime.now());
                }
                break;
            default:
                break;
        }

        orderRepository.save(parent);

        OrderStatusSnapshot snapshot = new OrderStatusSnapshot();
        snapshot.setOrderNo(parentOrderNo);
        snapshot.setParentOrderNo(parentOrderNo);
        snapshot.setSnapshotType(OrderStatusSnapshot.SnapshotType.AGGREGATION_TRIGGER);
        snapshot.setFromStatus(oldStatus);
        snapshot.setToStatus(newStatus);
        snapshot.setTriggerSource(OrderStatusSnapshot.TriggerSource.AGGREGATION);
        snapshot.setTriggerOrderNo(event.getOrderNo());
        snapshot.setReason("默认聚合逻辑");
        snapshotRepository.save(snapshot);

        log.info("默认聚合更新父单状态: {} -> {}", oldStatus, newStatus);
    }

    private String calculateParentStatus(List<Order> children) {
        int total = children.size();
        if (total == 0) return OrderStatus.PENDING.getCode();

        long exceptionCount = children.stream()
            .filter(o -> OrderStatus.EXCEPTION.getCode().equals(o.getStatus()))
            .count();
        if (exceptionCount > 0) {
            return OrderStatus.EXCEPTION.getCode();
        }

        long completedCount = children.stream()
            .filter(o -> OrderStatus.COMPLETED.getCode().equals(o.getStatus()))
            .count();
        if (completedCount == total) {
            return OrderStatus.COMPLETED.getCode();
        }

        long cancelledCount = children.stream()
            .filter(o -> OrderStatus.CANCELLED.getCode().equals(o.getStatus()))
            .count();
        if (cancelledCount == total) {
            return OrderStatus.CANCELLED.getCode();
        }

        long shippingCount = children.stream()
            .filter(o -> OrderStatus.SHIPPING.getCode().equals(o.getStatus()))
            .count();
        if (shippingCount > 0 || completedCount > 0) {
            return OrderStatus.SHIPPING.getCode();
        }

        long allocatedCount = children.stream()
            .filter(o -> OrderStatus.ALLOCATED.getCode().equals(o.getStatus()))
            .count();
        if (allocatedCount == total - cancelledCount) {
            return OrderStatus.ALLOCATED.getCode();
        }

        return OrderStatus.PENDING.getCode();
    }

    @Transactional
    protected void updateWarehouseAggregations(String parentOrderNo,
                                                 Map<Long, List<Order>> childrenByWarehouse) {
        warehouseAggregationRepository.deleteByParentOrderNo(parentOrderNo);

        int sortOrder = 0;
        for (Map.Entry<Long, List<Order>> entry : childrenByWarehouse.entrySet()) {
            Long warehouseId = entry.getKey();
            List<Order> warehouseChildren = entry.getValue();

            if (warehouseChildren.isEmpty()) continue;

            WarehouseStatusAggregation wa = new WarehouseStatusAggregation();
            wa.setParentOrderNo(parentOrderNo);
            wa.setWarehouseId(warehouseId);

            Order sample = warehouseChildren.get(0);
            wa.setWarehouseName(sample.getWarehouseName() != null ? 
                sample.getWarehouseName() : "仓库" + warehouseId);

            wa.setTotalOrders(warehouseChildren.size());

            long pending = warehouseChildren.stream()
                .filter(o -> OrderStatus.PENDING.getCode().equals(o.getStatus())).count();
            long allocated = warehouseChildren.stream()
                .filter(o -> OrderStatus.ALLOCATED.getCode().equals(o.getStatus())).count();
            long shipping = warehouseChildren.stream()
                .filter(o -> OrderStatus.SHIPPING.getCode().equals(o.getStatus())).count();
            long completed = warehouseChildren.stream()
                .filter(o -> OrderStatus.COMPLETED.getCode().equals(o.getStatus())).count();
            long cancelled = warehouseChildren.stream()
                .filter(o -> OrderStatus.CANCELLED.getCode().equals(o.getStatus())).count();
            long exception = warehouseChildren.stream()
                .filter(o -> OrderStatus.EXCEPTION.getCode().equals(o.getStatus())).count();

            wa.setPendingCount((int) pending);
            wa.setAllocatedCount((int) allocated);
            wa.setShippingCount((int) shipping);
            wa.setCompletedCount((int) completed);
            wa.setCancelledCount((int) cancelled);
            wa.setExceptionCount((int) exception);

            String aggregatedStatus = calculateParentStatus(warehouseChildren);
            wa.setAggregatedStatus(aggregatedStatus);

            wa.recalculateRates();
            wa.setSortOrder(sortOrder++);
            wa.setFulfillmentPriority(WarehouseStatusAggregation.FulfillmentPriority.MEDIUM);
            wa.setChildOrderNos(warehouseChildren.stream()
                .map(Order::getOrderNo).collect(Collectors.toList()));
            wa.setIsActive(true);

            warehouseAggregationRepository.save(wa);
        }
    }

    @Transactional
    protected void updateOverallAggregation(String parentOrderNo,
                                              List<Order> allChildren,
                                              Order sourceChild,
                                              StatusChangeEvent event) {
        OrderAggregationRecord record = aggregationRepository.findByParentOrderNo(parentOrderNo)
            .orElse(new OrderAggregationRecord());

        record.setParentOrderNo(parentOrderNo);
        record.setTotalChildren(allChildren.size());

        long pending = allChildren.stream()
            .filter(o -> OrderStatus.PENDING.getCode().equals(o.getStatus())).count();
        long allocated = allChildren.stream()
            .filter(o -> OrderStatus.ALLOCATED.getCode().equals(o.getStatus())).count();
        long shipping = allChildren.stream()
            .filter(o -> OrderStatus.SHIPPING.getCode().equals(o.getStatus())).count();
        long completed = allChildren.stream()
            .filter(o -> OrderStatus.COMPLETED.getCode().equals(o.getStatus())).count();
        long cancelled = allChildren.stream()
            .filter(o -> OrderStatus.CANCELLED.getCode().equals(o.getStatus())).count();
        long exception = allChildren.stream()
            .filter(o -> OrderStatus.EXCEPTION.getCode().equals(o.getStatus())).count();

        record.setPendingCount((int) pending);
        record.setAllocatedCount((int) allocated);
        record.setShippingCount((int) shipping);
        record.setCompletedCount((int) completed);
        record.setCancelledCount((int) cancelled);
        record.setExceptionCount((int) exception);

        Order parent = orderRepository.findByOrderNo(parentOrderNo).orElse(null);
        if (parent != null) {
            record.setOverallStatus(parent.getStatus());
        } else {
            record.setOverallStatus(calculateParentStatus(allChildren));
        }

        record.recalculateRates();
        record.buildStatusSummary();
        record.setAggregationType(OrderAggregationRecord.AggregationType.AUTO);
        record.setAggregationRule(OrderAggregationRecord.AggregationRule.EXCEPTION_FIRST);

        long warehouseGroups = warehouseAggregationRepository.countWarehouseGroups(parentOrderNo);
        record.setWarehouseGroups((int) warehouseGroups);

        record.setLastTriggerChildId(sourceChild.getId());
        record.setLastTriggerChildNo(sourceChild.getOrderNo());
        record.setLastTriggerEvent(event.getTriggerSource());

        record.setNeedsAttention(exception > 0);
        if (exception > 0) {
            record.setAttentionReason("存在" + exception + "个异常子单");
        } else {
            record.setNeedsAttention(false);
            record.setAttentionReason(null);
        }

        Map<String, Object> frontendDisplay = buildFrontendDisplay(record, allChildren);
        record.setFrontendDisplay(frontendDisplay);

        record.setVersion(record.getVersion() + 1);
        record.setLastAggregatedAt(LocalDateTime.now());

        aggregationRepository.save(record);
    }

    private Map<String, Object> buildFrontendDisplay(OrderAggregationRecord record,
                                                       List<Order> allChildren) {
        Map<String, Object> display = new LinkedHashMap<>();

        display.put("parentOrderNo", record.getParentOrderNo());
        display.put("overallStatus", record.getOverallStatus());
        display.put("totalChildren", record.getTotalChildren());
        display.put("completionRate", String.format("%.1f%%", record.getOverallCompletionRate()));
        display.put("progressRate", String.format("%.1f%%", record.getOverallProgressRate()));
        display.put("statusSummary", record.getStatusSummary());
        display.put("needsAttention", record.getNeedsAttention());
        display.put("attentionReason", record.getAttentionReason());

        Map<String, Object> statusCounts = new LinkedHashMap<>();
        statusCounts.put("pending", record.getPendingCount());
        statusCounts.put("allocated", record.getAllocatedCount());
        statusCounts.put("shipping", record.getShippingCount());
        statusCounts.put("completed", record.getCompletedCount());
        statusCounts.put("cancelled", record.getCancelledCount());
        statusCounts.put("exception", record.getExceptionCount());
        display.put("statusCounts", statusCounts);

        List<Map<String, Object>> warehouseGroups = new ArrayList<>();
        List<WarehouseStatusAggregation> warehouseAggregations = 
            warehouseAggregationRepository.findActiveByParentOrder(record.getParentOrderNo());
        
        for (WarehouseStatusAggregation wa : warehouseAggregations) {
            Map<String, Object> group = new LinkedHashMap<>();
            group.put("warehouseId", wa.getWarehouseId());
            group.put("warehouseName", wa.getWarehouseName());
            group.put("aggregatedStatus", wa.getAggregatedStatus());
            group.put("totalOrders", wa.getTotalOrders());
            group.put("completedCount", wa.getCompletedCount());
            group.put("completionRate", String.format("%.1f%%", wa.getCompletionRate()));
            warehouseGroups.add(group);
        }
        display.put("warehouseGroups", warehouseGroups);

        return display;
    }

    private void createStatusSnapshot(Order child, StatusChangeEvent event) {
        OrderStatusSnapshot snapshot = new OrderStatusSnapshot();
        snapshot.setOrderNo(child.getOrderNo());
        snapshot.setParentOrderNo(child.getParentOrderNo());
        snapshot.setSnapshotType(OrderStatusSnapshot.SnapshotType.CHILD_STATUS_CHANGE);
        snapshot.setFromStatus(event.getFromStatus());
        snapshot.setToStatus(event.getToStatus());
        snapshot.setTriggerSource(event.getTriggerSource());
        snapshot.setWarehouseId(child.getWarehouseId() != null ? child.getWarehouseId() : 0L);
        snapshot.setWarehouseName(child.getWarehouseName());
        snapshot.setReason(event.getReason());

        Map<String, Object> snapshotData = new HashMap<>();
        snapshotData.put("orderNo", child.getOrderNo());
        snapshotData.put("parentOrderNo", child.getParentOrderNo());
        snapshotData.put("warehouseId", child.getWarehouseId());
        snapshotData.put("warehouseName", child.getWarehouseName());
        snapshotData.put("fromStatus", event.getFromStatus());
        snapshotData.put("toStatus", event.getToStatus());
        snapshot.setSnapshotDataMap(snapshotData);

        snapshotRepository.save(snapshot);
    }

    private void createLinkageRecord(Order parent, StatusChangeEvent event,
                                       StatusTransitionRule rule, String targetStatus) {
        StatusLinkageRecord linkage = new StatusLinkageRecord();
        linkage.setParentOrderNo(parent.getOrderNo());
        linkage.setSourceOrderNo(event.getOrderNo());
        linkage.setSourceFromStatus(event.getFromStatus());
        linkage.setSourceToStatus(event.getToStatus());
        linkage.setTargetOrderNo(parent.getOrderNo());
        linkage.setTargetFromStatus(parent.getStatus());
        linkage.setTargetToStatus(targetStatus);
        linkage.setLinkageType(StatusLinkageRecord.LinkageType.CHILD_TO_PARENT);
        linkage.setTriggerRule(rule != null ? rule.getRuleName() : "DEFAULT");
        linkage.setWarehouseId(event.getWarehouseId() != null ? event.getWarehouseId() : 0L);
        linkage.setWarehouseName(event.getWarehouseName());
        linkage.setReason(event.getReason());
        linkage.setExecuted(true);
        linkage.setSuccess(true);
        linkage.setExecutedAt(LocalDateTime.now());

        linkageRepository.save(linkage);
    }

    private void publishAggregationEvent(String parentOrderNo) {
        try {
            OrderAggregationRecord record = aggregationRepository.findByParentOrderNo(parentOrderNo)
                .orElse(null);
            if (record == null) return;

            Map<String, Object> event = new LinkedHashMap<>();
            event.put("eventType", "PARENT_STATUS_AGGREGATED");
            event.put("parentOrderNo", parentOrderNo);
            event.put("overallStatus", record.getOverallStatus());
            event.put("completionRate", record.getOverallCompletionRate());
            event.put("needsAttention", record.getNeedsAttention());
            event.put("timestamp", LocalDateTime.now().toString());

            rabbitTemplate.convertAndSend("order.exchange", "order.aggregated",
                objectMapper.writeValueAsString(event));

            log.debug("发布聚合事件: {}", parentOrderNo);
        } catch (Exception e) {
            log.warn("发布聚合事件失败: {}", parentOrderNo, e);
        }
    }

    @Transactional
    public void refreshParentStatus(String parentOrderNo) {
        log.info("手动刷新父单状态: {}", parentOrderNo);

        List<Order> allChildren = orderRepository.findByParentOrderNo(parentOrderNo);
        if (allChildren.isEmpty()) {
            log.warn("没有找到子单: {}", parentOrderNo);
            return;
        }

        Map<Long, List<Order>> childrenByWarehouse = allChildren.stream()
            .collect(Collectors.groupingBy(
                o -> o.getWarehouseId() != null ? o.getWarehouseId() : 0L
            ));

        updateWarehouseAggregations(parentOrderNo, childrenByWarehouse);

        Order sampleChild = allChildren.get(0);
        StatusChangeEvent event = new StatusChangeEvent(
            sampleChild.getOrderNo(),
            parentOrderNo,
            sampleChild.getWarehouseId(),
            sampleChild.getWarehouseName(),
            sampleChild.getStatus(),
            sampleChild.getStatus(),
            "手动刷新",
            OrderStatusSnapshot.TriggerSource.MANUAL
        );

        applyDefaultAggregation(parentOrderNo, allChildren, event);

        updateOverallAggregation(parentOrderNo, allChildren, sampleChild, event);
    }

    @Scheduled(fixedRate = 300000)
    @Transactional
    public void cleanupExpiredLocks() {
        List<String> expiredKeys = new ArrayList<>();
        for (Map.Entry<String, AggregationLock> entry : aggregationLocks.entrySet()) {
            if (entry.getValue().isExpired()) {
                expiredKeys.add(entry.getKey());
            }
        }
        for (String key : expiredKeys) {
            aggregationLocks.remove(key);
            log.info("清理过期聚合锁: {}", key);
        }
    }

    public OrderAggregationRecord getAggregationRecord(String parentOrderNo) {
        return aggregationRepository.findByParentOrderNo(parentOrderNo).orElse(null);
    }

    public List<WarehouseStatusAggregation> getWarehouseAggregations(String parentOrderNo) {
        return warehouseAggregationRepository.findActiveByParentOrder(parentOrderNo);
    }

    public List<OrderStatusSnapshot> getStatusHistory(String orderNo) {
        return snapshotRepository.findByOrderNoOrderByCreatedAtDesc(orderNo);
    }

    public List<StatusLinkageRecord> getLinkageHistory(String parentOrderNo) {
        return linkageRepository.findByParentOrderNoOrderByCreatedAtDesc(parentOrderNo);
    }
}
