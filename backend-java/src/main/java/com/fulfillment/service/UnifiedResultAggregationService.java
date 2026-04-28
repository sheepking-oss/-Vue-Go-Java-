package com.fulfillment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fulfillment.entity.Order;
import com.fulfillment.enums.OrderStatus;
import com.fulfillment.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
@RequiredArgsConstructor
public class UnifiedResultAggregationService {

    private final OrderRepository orderRepository;
    private final OrderStatusAggregationService aggregationService;
    private final ParentChildOrderService parentChildOrderService;
    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;

    private final Map<String, AggregationContext> pendingAggregations = new ConcurrentHashMap<>();

    public static class AggregationContext {
        private final String parentOrderNo;
        private final Set<String> pendingChildOrderNos = ConcurrentHashMap.newKeySet();
        private final Map<String, WarehouseResult> warehouseResults = new ConcurrentHashMap<>();
        private final LocalDateTime startTime = LocalDateTime.now();
        private String overallStatus;
        private int totalChildren;
        private int completedChildren;

        public AggregationContext(String parentOrderNo, Collection<String> childOrderNos) {
            this.parentOrderNo = parentOrderNo;
            this.pendingChildOrderNos.addAll(childOrderNos);
            this.totalChildren = childOrderNos.size();
            this.completedChildren = 0;
        }

        public String getParentOrderNo() { return parentOrderNo; }
        public int getTotalChildren() { return totalChildren; }
        public int getCompletedChildren() { return completedChildren; }
        public int getPendingCount() { return pendingChildOrderNos.size(); }
        public boolean isAllComplete() { return pendingChildOrderNos.isEmpty(); }
        public String getOverallStatus() { return overallStatus; }
        public void setOverallStatus(String overallStatus) { this.overallStatus = overallStatus; }
    }

    public static class WarehouseResult {
        private final Long warehouseId;
        private final String warehouseName;
        private final List<ChildResult> childResults = new ArrayList<>();
        private String aggregatedStatus;
        private int successCount;
        private int failCount;
        private int pendingCount;

        public WarehouseResult(Long warehouseId, String warehouseName) {
            this.warehouseId = warehouseId;
            this.warehouseName = warehouseName;
            this.aggregatedStatus = OrderStatus.PENDING.getCode();
        }

        public void addChildResult(ChildResult result) {
            childResults.add(result);
            if (OrderStatus.COMPLETED.getCode().equals(result.getStatus())) {
                successCount++;
            } else if (OrderStatus.CANCELLED.getCode().equals(result.getStatus())) {
                failCount++;
            } else {
                pendingCount++;
            }
            recalculateStatus();
        }

        private void recalculateStatus() {
            if (successCount == childResults.size()) {
                this.aggregatedStatus = OrderStatus.COMPLETED.getCode();
            } else if (successCount > 0) {
                this.aggregatedStatus = OrderStatus.SHIPPING.getCode();
            } else if (failCount == childResults.size()) {
                this.aggregatedStatus = OrderStatus.CANCELLED.getCode();
            } else {
                this.aggregatedStatus = OrderStatus.PENDING.getCode();
            }
        }

        public Long getWarehouseId() { return warehouseId; }
        public String getWarehouseName() { return warehouseName; }
        public String getAggregatedStatus() { return aggregatedStatus; }
        public int getSuccessCount() { return successCount; }
        public int getFailCount() { return failCount; }
        public int getPendingCount() { return pendingCount; }
        public List<ChildResult> getChildResults() { return childResults; }
    }

    public static class ChildResult {
        private final String childOrderNo;
        private final Long warehouseId;
        private final String warehouseName;
        private final String status;
        private final String statusMessage;
        private final LocalDateTime processedAt;
        private final Map<String, Object> metadata;

        public ChildResult(String childOrderNo, Long warehouseId, String warehouseName,
                           String status, String statusMessage, Map<String, Object> metadata) {
            this.childOrderNo = childOrderNo;
            this.warehouseId = warehouseId;
            this.warehouseName = warehouseName;
            this.status = status;
            this.statusMessage = statusMessage;
            this.processedAt = LocalDateTime.now();
            this.metadata = metadata != null ? metadata : new HashMap<>();
        }

        public String getChildOrderNo() { return childOrderNo; }
        public Long getWarehouseId() { return warehouseId; }
        public String getWarehouseName() { return warehouseName; }
        public String getStatus() { return status; }
        public String getStatusMessage() { return statusMessage; }
        public LocalDateTime getProcessedAt() { return processedAt; }
        public Map<String, Object> getMetadata() { return metadata; }
    }

    public void startAggregation(String parentOrderNo, Collection<String> childOrderNos) {
        if (childOrderNos == null || childOrderNos.isEmpty()) {
            log.warn("子单列表为空，无需聚合: {}", parentOrderNo);
            return;
        }

        AggregationContext context = new AggregationContext(parentOrderNo, childOrderNos);
        pendingAggregations.put(parentOrderNo, context);
        log.info("开始子单结果聚合: {}, 子单数: {}", parentOrderNo, childOrderNos.size());
    }

    @Transactional
    public AggregationResult processChildResult(ChildResult childResult) {
        String childOrderNo = childResult.getChildOrderNo();
        
        Optional<Order> childOpt = orderRepository.findByOrderNo(childOrderNo);
        if (childOpt.isEmpty()) {
            log.warn("子单不存在: {}", childOrderNo);
            return new AggregationResult(false, "子单不存在", null);
        }

        Order child = childOpt.get();
        String parentOrderNo = child.getParentOrderNo();

        if (parentOrderNo == null || parentOrderNo.isEmpty()) {
            log.info("无子单关系，直接处理: {}", childOrderNo);
            updateChildStatus(child, childResult.getStatus(), childResult.getStatusMessage());
            return new AggregationResult(true, "处理完成", null);
        }

        updateChildStatus(child, childResult.getStatus(), childResult.getStatusMessage());

        AggregationContext context = pendingAggregations.get(parentOrderNo);
        if (context == null) {
            List<Order> children = parentChildOrderService.getChildOrders(parentOrderNo);
            List<String> childNos = children.stream().map(Order::getOrderNo).toList();
            context = new AggregationContext(parentOrderNo, childNos);
            pendingAggregations.put(parentOrderNo, context);
        }

        context.pendingChildOrderNos.remove(childOrderNo);
        context.completedChildren++;

        Long warehouseId = childResult.getWarehouseId();
        if (warehouseId == null) {
            warehouseId = child.getWarehouseId();
        }
        if (warehouseId == null) {
            warehouseId = -1L;
        }

        String warehouseName = childResult.getWarehouseName();
        if (warehouseName == null) {
            warehouseName = child.getWarehouseName();
        }
        if (warehouseName == null) {
            warehouseName = "仓库" + warehouseId;
        }

        WarehouseResult warehouseResult = context.warehouseResults.computeIfAbsent(
            warehouseId,
            k -> new WarehouseResult(warehouseId, warehouseName)
        );
        warehouseResult.addChildResult(childResult);

        log.info("处理子单结果: {}, 状态: {}, 剩余待处理: {}", 
            childOrderNo, childResult.getStatus(), context.getPendingCount());

        if (context.isAllComplete()) {
            return completeAggregation(parentOrderNo, context);
        }

        return updateParentStatusIncrementally(parentOrderNo, context);
    }

    @Transactional
    public AggregationResult completeAggregation(String parentOrderNo, AggregationContext context) {
        log.info("完成所有子单聚合: {}", parentOrderNo);

        OrderStatusAggregationService.UnifiedAggregationResult unifiedResult = 
            buildUnifiedResult(context);

        OrderStatus targetStatus = aggregationService.determineParentStatusFromAggregation(
            unifiedResult, null
        );

        Optional<Order> parentOpt = orderRepository.findByOrderNo(parentOrderNo);
        if (parentOpt.isPresent()) {
            Order parent = parentOpt.get();
            if (targetStatus != null && !targetStatus.getCode().equals(parent.getStatus())) {
                parent.setStatus(targetStatus.getCode());
                if (OrderStatus.COMPLETED.getCode().equals(targetStatus.getCode())) {
                    parent.setCompleteTime(LocalDateTime.now());
                }
                orderRepository.save(parent);
                log.info("更新父单状态: {} -> {}", parentOrderNo, targetStatus.getCode());
            }
            context.setOverallStatus(parent.getStatus());
        }

        pendingAggregations.remove(parentOrderNo);
        publishAggregationCompleteEvent(parentOrderNo, context);

        return new AggregationResult(true, "聚合完成", context);
    }

    @Transactional
    public AggregationResult updateParentStatusIncrementally(String parentOrderNo, AggregationContext context) {
        Optional<Order> parentOpt = orderRepository.findByOrderNo(parentOrderNo);
        if (parentOpt.isEmpty()) {
            return new AggregationResult(true, "父单不存在", context);
        }

        Order parent = parentOpt.get();

        OrderStatusAggregationService.UnifiedAggregationResult unifiedResult = 
            buildUnifiedResult(context);

        OrderStatus targetStatus = aggregationService.determineParentStatusFromAggregation(
            unifiedResult, parent.getStatus()
        );

        if (targetStatus != null && !targetStatus.getCode().equals(parent.getStatus())) {
            parent.setStatus(targetStatus.getCode());
            orderRepository.save(parent);
            log.info("增量更新父单状态: {} -> {}", parentOrderNo, targetStatus.getCode());
        }

        context.setOverallStatus(parent.getStatus());

        return new AggregationResult(true, "增量更新完成", context);
    }

    private void updateChildStatus(Order child, String status, String message) {
        if (status != null && !status.equals(child.getStatus())) {
            child.setStatus(status);
            if (OrderStatus.COMPLETED.getCode().equals(status)) {
                child.setCompleteTime(LocalDateTime.now());
            } else if (OrderStatus.CANCELLED.getCode().equals(status)) {
                child.setCancelTime(LocalDateTime.now());
                child.setCancelReason(message);
            }
            orderRepository.save(child);
            log.debug("更新子单状态: {} -> {}", child.getOrderNo(), status);
        }
    }

    private OrderStatusAggregationService.UnifiedAggregationResult buildUnifiedResult(
        AggregationContext context
    ) {
        List<Order> simulatedOrders = new ArrayList<>();
        for (Map.Entry<String, WarehouseResult> entry : context.warehouseResults.entrySet()) {
            WarehouseResult wr = entry.getValue();
            for (ChildResult cr : wr.getChildResults()) {
                Order simulated = new Order();
                simulated.setOrderNo(cr.getChildOrderNo());
                simulated.setStatus(cr.getStatus());
                simulated.setWarehouseId(wr.getWarehouseId());
                simulated.setWarehouseName(wr.getWarehouseName());
                simulatedOrders.add(simulated);
            }
        }
        return aggregationService.unifiedAggregation(simulatedOrders);
    }

    private void publishAggregationCompleteEvent(String parentOrderNo, AggregationContext context) {
        try {
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("eventType", "AGGREGATION_COMPLETE");
            event.put("parentOrderNo", parentOrderNo);
            event.put("overallStatus", context.getOverallStatus());
            event.put("totalChildren", context.getTotalChildren());
            event.put("completedChildren", context.getCompletedChildren());
            event.put("timestamp", LocalDateTime.now().toString());

            List<Map<String, Object>> warehouseSummaries = new ArrayList<>();
            for (WarehouseResult wr : context.warehouseResults.values()) {
                Map<String, Object> summary = new LinkedHashMap<>();
                summary.put("warehouseId", wr.getWarehouseId());
                summary.put("warehouseName", wr.getWarehouseName());
                summary.put("aggregatedStatus", wr.getAggregatedStatus());
                summary.put("successCount", wr.getSuccessCount());
                summary.put("failCount", wr.getFailCount());
                summary.put("pendingCount", wr.getPendingCount());
                warehouseSummaries.add(summary);
            }
            event.put("warehouseSummaries", warehouseSummaries);

            rabbitTemplate.convertAndSend("order.exchange", "order.aggregated", 
                objectMapper.writeValueAsString(event));
            
            log.info("发布聚合完成事件: {}", parentOrderNo);
        } catch (Exception e) {
            log.warn("发布聚合完成事件失败: {}", parentOrderNo, e);
        }
    }

    public AggregationContext getAggregationContext(String parentOrderNo) {
        return pendingAggregations.get(parentOrderNo);
    }

    public int getPendingAggregationCount() {
        return pendingAggregations.size();
    }

    public Set<String> getPendingParentOrderNos() {
        return pendingAggregations.keySet();
    }

    @Scheduled(fixedRate = 60000)
    public void cleanupStaleAggregations() {
        LocalDateTime cutoff = LocalDateTime.now().minusHours(24);
        List<String> staleKeys = new ArrayList<>();

        for (Map.Entry<String, AggregationContext> entry : pendingAggregations.entrySet()) {
            if (entry.getValue().startTime.isBefore(cutoff)) {
                staleKeys.add(entry.getKey());
            }
        }

        for (String key : staleKeys) {
            log.warn("清理超时聚合: {}, 开始时间: {}", key, pendingAggregations.get(key).startTime);
            pendingAggregations.remove(key);
        }
    }

    public static class AggregationResult {
        private final boolean success;
        private final String message;
        private final AggregationContext context;

        public AggregationResult(boolean success, String message, AggregationContext context) {
            this.success = success;
            this.message = message;
            this.context = context;
        }

        public boolean isSuccess() { return success; }
        public String getMessage() { return message; }
        public AggregationContext getContext() { return context; }
    }
}
