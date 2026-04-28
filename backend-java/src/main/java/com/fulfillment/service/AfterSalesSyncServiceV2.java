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

@Slf4j
@Service
@RequiredArgsConstructor
public class AfterSalesSyncServiceV2 {

    private final OrderRepository orderRepository;
    private final OrderStatusSnapshotRepository snapshotRepository;
    private final StatusLinkageRecordRepository linkageRepository;
    private final OrderAggregationRecordRepository aggregationRepository;
    private final WarehouseStatusAggregationRepository warehouseAggregationRepository;
    private final InventoryServiceClient inventoryServiceClient;
    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;

    public enum AfterSalesType {
        REFUND,
        RETURN,
        EXCHANGE,
        CANCEL
    }

    public enum AfterSalesStatus {
        PENDING,
        APPROVED,
        REJECTED,
        CANCELLED,
        COMPLETED
    }

    public static class AfterSalesContext {
        private final String orderNo;
        private final AfterSalesType type;
        private final AfterSalesStatus status;
        private final String reason;
        private final Map<String, Object> metadata;
        private final LocalDateTime timestamp;

        public AfterSalesContext(String orderNo, AfterSalesType type, AfterSalesStatus status,
                                   String reason, Map<String, Object> metadata) {
            this.orderNo = orderNo;
            this.type = type;
            this.status = status;
            this.reason = reason;
            this.metadata = metadata != null ? metadata : new HashMap<>();
            this.timestamp = LocalDateTime.now();
        }

        public String getOrderNo() { return orderNo; }
        public AfterSalesType getType() { return type; }
        public AfterSalesStatus getStatus() { return status; }
        public String getReason() { return reason; }
        public Map<String, Object> getMetadata() { return metadata; }
        public LocalDateTime getTimestamp() { return timestamp; }
    }

    @Transactional
    public void syncAfterSalesStatus(AfterSalesContext context) {
        log.info("处理售后状态同步: 订单={}, 类型={}, 状态={}", 
            context.getOrderNo(), context.getType(), context.getStatus());

        Order order = orderRepository.findByOrderNo(context.getOrderNo())
            .orElseThrow(() -> new RuntimeException("订单不存在: " + context.getOrderNo()));

        boolean isParent = order.getIsSplit() != null && order.getIsSplit() 
            && (order.getParentOrderNo() == null || order.getParentOrderNo().isEmpty());
        boolean isChild = order.getParentOrderNo() != null && !order.getParentOrderNo().isEmpty();

        createAfterSalesSnapshot(order, context);

        switch (context.getType()) {
            case CANCEL -> handleCancelSync(order, context, isParent, isChild);
            case REFUND -> handleRefundSync(order, context, isParent, isChild);
            case RETURN -> handleReturnSync(order, context, isParent, isChild);
            case EXCHANGE -> handleExchangeSync(order, context, isParent, isChild);
        }

        publishAfterSalesEvent(order, context);
    }

    private void createAfterSalesSnapshot(Order order, AfterSalesContext context) {
        OrderStatusSnapshot snapshot = new OrderStatusSnapshot();
        snapshot.setOrderNo(order.getOrderNo());
        snapshot.setParentOrderNo(order.getParentOrderNo());
        snapshot.setSnapshotType(OrderStatusSnapshot.SnapshotType.AFTER_SALES_SYNC);
        snapshot.setFromStatus(order.getStatus());
        snapshot.setToStatus(order.getStatus());
        snapshot.setTriggerSource(OrderStatusSnapshot.TriggerSource.AFTER_SALES);
        snapshot.setWarehouseId(order.getWarehouseId() != null ? order.getWarehouseId() : 0L);
        snapshot.setWarehouseName(order.getWarehouseName());
        snapshot.setReason("售后类型: " + context.getType() + ", 状态: " + context.getStatus() + 
            (context.getReason() != null ? ", 原因: " + context.getReason() : ""));

        Map<String, Object> snapshotData = new HashMap<>();
        snapshotData.put("orderNo", order.getOrderNo());
        snapshotData.put("parentOrderNo", order.getParentOrderNo());
        snapshotData.put("afterSalesType", context.getType().name());
        snapshotData.put("afterSalesStatus", context.getStatus().name());
        snapshotData.put("reason", context.getReason());
        snapshotData.putAll(context.getMetadata());
        snapshot.setSnapshotDataMap(snapshotData);

        snapshotRepository.save(snapshot);
    }

    @Transactional
    public void handleCancelSync(Order order, AfterSalesContext context, 
                                   boolean isParent, boolean isChild) {
        log.info("处理取消售后同步: 订单={}, 状态={}", order.getOrderNo(), context.getStatus());

        switch (context.getStatus()) {
            case APPROVED -> {
                if (isParent) {
                    handleParentOrderCancel(order.getOrderNo(), context.getReason());
                } else {
                    cancelOrderWithRollback(order, context.getReason());
                }
            }
            case REJECTED -> {
                log.info("取消申请被拒绝，不影响订单状态: {}", order.getOrderNo());
            }
            default -> log.info("取消状态: {}, 暂不处理", context.getStatus());
        }
    }

    @Transactional
    public void handleParentOrderCancel(String parentOrderNo, String reason) {
        log.info("处理父单取消: 父单={}, 原因={}", parentOrderNo, reason);

        Order parent = orderRepository.findByOrderNo(parentOrderNo)
            .orElseThrow(() -> new RuntimeException("父单不存在: " + parentOrderNo));

        List<Order> children = orderRepository.findByParentOrderNo(parentOrderNo);

        for (Order child : children) {
            try {
                if (!OrderStatus.CANCELLED.getCode().equals(child.getStatus()) &&
                    !OrderStatus.COMPLETED.getCode().equals(child.getStatus())) {
                    
                    cancelOrderWithRollback(child, reason);

                    createLinkageRecord(parent, child, 
                        StatusLinkageRecord.LinkageType.PARENT_TO_CHILD,
                        "父单取消联动", "PARENT_CANCEL");
                }
            } catch (Exception e) {
                log.error("取消子单失败: {}", child.getOrderNo(), e);
            }
        }

        if (!OrderStatus.CANCELLED.getCode().equals(parent.getStatus())) {
            parent.setStatus(OrderStatus.CANCELLED.getCode());
            parent.setCancelTime(LocalDateTime.now());
            parent.setCancelReason(reason != null ? reason : "父单售后取消");
            orderRepository.save(parent);

            createStatusSnapshot(parent, "售后取消确认", 
                OrderStatusSnapshot.TriggerSource.AFTER_SALES);
        }

        log.info("父单取消完成: {}", parentOrderNo);
    }

    @Transactional
    protected void cancelOrderWithRollback(Order order, String reason) {
        log.info("取消订单并回滚: 订单={}", order.getOrderNo());

        if (OrderStatus.CANCELLED.getCode().equals(order.getStatus())) {
            log.info("订单已取消: {}", order.getOrderNo());
            return;
        }

        String oldStatus = order.getStatus();

        order.setStatus(OrderStatus.CANCELLED.getCode());
        order.setCancelTime(LocalDateTime.now());
        order.setCancelReason(reason != null ? reason : "售后取消");
        orderRepository.save(order);

        createStatusSnapshot(order, "售后取消", 
            OrderStatusSnapshot.TriggerSource.AFTER_SALES);

        try {
            ReleaseRequest releaseRequest = new ReleaseRequest();
            releaseRequest.setOrderNo(order.getOrderNo());
            releaseRequest.setReason(reason != null ? reason : "售后取消");
            inventoryServiceClient.release(releaseRequest);
            log.info("释放订单库存成功: {}", order.getOrderNo());
        } catch (Exception e) {
            log.warn("释放订单库存失败: {}", order.getOrderNo(), e);
        }
    }

    @Transactional
    public void handleRefundSync(Order order, AfterSalesContext context,
                                  boolean isParent, boolean isChild) {
        log.info("处理退款售后同步: 订单={}, 状态={}", order.getOrderNo(), context.getStatus());

        switch (context.getStatus()) {
            case APPROVED -> {
                markOrderAsException(order, "退款申请已同意，等待处理");
                
                if (isChild) {
                    syncParentFromChild(order.getParentOrderNo());
                }
            }
            case COMPLETED -> {
                markOrderAsCancelled(order, "退款完成");
                
                if (isParent) {
                    List<Order> children = orderRepository.findByParentOrderNo(order.getOrderNo());
                    for (Order child : children) {
                        if (!OrderStatus.CANCELLED.getCode().equals(child.getStatus())) {
                            markOrderAsCancelled(child, "父单退款完成");
                        }
                    }
                } else if (isChild) {
                    syncParentFromChild(order.getParentOrderNo());
                }
            }
            case REJECTED -> {
                log.info("退款申请被拒绝: {}", order.getOrderNo());
            }
            default -> log.info("退款状态: {}, 暂不处理", context.getStatus());
        }
    }

    @Transactional
    public void handleReturnSync(Order order, AfterSalesContext context,
                                  boolean isParent, boolean isChild) {
        log.info("处理退货售后同步: 订单={}, 状态={}", order.getOrderNo(), context.getStatus());

        switch (context.getStatus()) {
            case APPROVED -> {
                markOrderAsException(order, "退货申请已同意，等待处理");
                
                if (isChild) {
                    syncParentFromChild(order.getParentOrderNo());
                }
            }
            case COMPLETED -> {
                markOrderAsCancelled(order, "退货完成");
                
                if (isChild) {
                    syncParentFromChild(order.getParentOrderNo());
                }
            }
            case REJECTED -> {
                log.info("退货申请被拒绝: {}", order.getOrderNo());
            }
            default -> log.info("退货状态: {}, 暂不处理", context.getStatus());
        }
    }

    @Transactional
    public void handleExchangeSync(Order order, AfterSalesContext context,
                                    boolean isParent, boolean isChild) {
        log.info("处理换货售后同步: 订单={}, 状态={}", order.getOrderNo(), context.getStatus());

        switch (context.getStatus()) {
            case APPROVED -> {
                markOrderAsException(order, "换货申请已同意，等待处理");
                
                if (isChild) {
                    syncParentFromChild(order.getParentOrderNo());
                }
            }
            case COMPLETED -> {
                markOrderAsCompleted(order, "换货完成");
                
                if (isChild) {
                    syncParentFromChild(order.getParentOrderNo());
                }
            }
            case REJECTED -> {
                log.info("换货申请被拒绝: {}", order.getOrderNo());
            }
            default -> log.info("换货状态: {}, 暂不处理", context.getStatus());
        }
    }

    private void markOrderAsException(Order order, String reason) {
        if (!OrderStatus.EXCEPTION.getCode().equals(order.getStatus())) {
            order.setStatus(OrderStatus.EXCEPTION.getCode());
            orderRepository.save(order);
            createStatusSnapshot(order, reason, OrderStatusSnapshot.TriggerSource.AFTER_SALES);
            log.info("标记订单为异常: {}, 原因: {}", order.getOrderNo(), reason);
        }
    }

    private void markOrderAsCancelled(Order order, String reason) {
        if (!OrderStatus.CANCELLED.getCode().equals(order.getStatus())) {
            order.setStatus(OrderStatus.CANCELLED.getCode());
            order.setCancelTime(LocalDateTime.now());
            order.setCancelReason(reason);
            orderRepository.save(order);
            createStatusSnapshot(order, reason, OrderStatusSnapshot.TriggerSource.AFTER_SALES);
            log.info("标记订单为已取消: {}, 原因: {}", order.getOrderNo(), reason);
        }
    }

    private void markOrderAsCompleted(Order order, String reason) {
        if (!OrderStatus.COMPLETED.getCode().equals(order.getStatus())) {
            order.setStatus(OrderStatus.COMPLETED.getCode());
            order.setCompleteTime(LocalDateTime.now());
            orderRepository.save(order);
            createStatusSnapshot(order, reason, OrderStatusSnapshot.TriggerSource.AFTER_SALES);
            log.info("标记订单为已完成: {}, 原因: {}", order.getOrderNo(), reason);
        }
    }

    private void createStatusSnapshot(Order order, String reason, String triggerSource) {
        OrderStatusSnapshot snapshot = new OrderStatusSnapshot();
        snapshot.setOrderNo(order.getOrderNo());
        snapshot.setParentOrderNo(order.getParentOrderNo());
        snapshot.setSnapshotType(OrderStatusSnapshot.SnapshotType.AFTER_SALES_SYNC);
        snapshot.setFromStatus(order.getStatus());
        snapshot.setToStatus(order.getStatus());
        snapshot.setTriggerSource(triggerSource);
        snapshot.setWarehouseId(order.getWarehouseId() != null ? order.getWarehouseId() : 0L);
        snapshot.setWarehouseName(order.getWarehouseName());
        snapshot.setReason(reason);
        snapshotRepository.save(snapshot);
    }

    private void createLinkageRecord(Order parent, Order child, String linkageType,
                                       String reason, String triggerRule) {
        StatusLinkageRecord linkage = new StatusLinkageRecord();
        linkage.setParentOrderNo(parent.getOrderNo());
        linkage.setSourceOrderNo(parent.getOrderNo());
        linkage.setSourceFromStatus(parent.getStatus());
        linkage.setSourceToStatus(parent.getStatus());
        linkage.setTargetOrderNo(child.getOrderNo());
        linkage.setTargetFromStatus(child.getStatus());
        linkage.setTargetToStatus(OrderStatus.CANCELLED.getCode());
        linkage.setLinkageType(linkageType);
        linkage.setTriggerRule(triggerRule);
        linkage.setWarehouseId(child.getWarehouseId() != null ? child.getWarehouseId() : 0L);
        linkage.setWarehouseName(child.getWarehouseName());
        linkage.setReason(reason);
        linkage.setExecuted(true);
        linkage.setSuccess(true);
        linkage.setExecutedAt(LocalDateTime.now());
        linkageRepository.save(linkage);
    }

    @Transactional
    public void syncParentFromChild(String parentOrderNo) {
        if (parentOrderNo == null || parentOrderNo.isEmpty()) {
            return;
        }

        log.info("从子单同步父单状态: 父单={}", parentOrderNo);

        List<Order> children = orderRepository.findByParentOrderNo(parentOrderNo);
        if (children.isEmpty()) {
            log.warn("没有找到子单: {}", parentOrderNo);
            return;
        }

        Order parent = orderRepository.findByOrderNo(parentOrderNo)
            .orElseThrow(() -> new RuntimeException("父单不存在: " + parentOrderNo));

        String newStatus = calculateParentStatus(children);
        String oldStatus = parent.getStatus();

        if (newStatus.equals(oldStatus)) {
            log.info("父单状态未变化: {}", oldStatus);
            return;
        }

        if (!OrderStatus.canTransition(oldStatus, newStatus)) {
            log.warn("状态流转非法: {} -> {}", oldStatus, newStatus);
            
            if (OrderStatus.EXCEPTION.getCode().equals(newStatus)) {
                log.info("异常状态强制更新");
            } else {
                return;
            }
        }

        parent.setStatus(newStatus);
        
        switch (OrderStatus.fromCode(newStatus)) {
            case COMPLETED:
                if (parent.getCompleteTime() == null) {
                    parent.setCompleteTime(LocalDateTime.now());
                }
                break;
            case CANCELLED:
                if (parent.getCancelTime() == null) {
                    parent.setCancelTime(LocalDateTime.now());
                    parent.setCancelReason("子单售后联动");
                }
                break;
            default:
                break;
        }

        orderRepository.save(parent);

        createStatusSnapshot(parent, "子单售后状态联动同步", 
            OrderStatusSnapshot.TriggerSource.LINKAGE);

        updateAggregationRecords(parentOrderNo, children);

        log.info("父单状态同步完成: {} -> {}", oldStatus, newStatus);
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

    private void updateAggregationRecords(String parentOrderNo, List<Order> children) {
        OrderAggregationRecord record = aggregationRepository.findByParentOrderNo(parentOrderNo)
            .orElse(new OrderAggregationRecord());

        record.setParentOrderNo(parentOrderNo);
        record.setTotalChildren(children.size());

        long pending = children.stream()
            .filter(o -> OrderStatus.PENDING.getCode().equals(o.getStatus())).count();
        long allocated = children.stream()
            .filter(o -> OrderStatus.ALLOCATED.getCode().equals(o.getStatus())).count();
        long shipping = children.stream()
            .filter(o -> OrderStatus.SHIPPING.getCode().equals(o.getStatus())).count();
        long completed = children.stream()
            .filter(o -> OrderStatus.COMPLETED.getCode().equals(o.getStatus())).count();
        long cancelled = children.stream()
            .filter(o -> OrderStatus.CANCELLED.getCode().equals(o.getStatus())).count();
        long exception = children.stream()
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
            record.setOverallStatus(calculateParentStatus(children));
        }

        record.recalculateRates();
        record.buildStatusSummary();
        record.setNeedsAttention(exception > 0);
        if (exception > 0) {
            record.setAttentionReason("存在" + exception + "个异常子单");
        }
        record.setVersion(record.getVersion() + 1);
        record.setLastAggregatedAt(LocalDateTime.now());

        aggregationRepository.save(record);
    }

    private void publishAfterSalesEvent(Order order, AfterSalesContext context) {
        try {
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("eventType", "AFTER_SALES_SYNC");
            event.put("orderNo", order.getOrderNo());
            event.put("parentOrderNo", order.getParentOrderNo());
            event.put("afterSalesType", context.getType().name());
            event.put("afterSalesStatus", context.getStatus().name());
            event.put("reason", context.getReason());
            event.put("timestamp", LocalDateTime.now().toString());

            rabbitTemplate.convertAndSend("order.exchange", "order.aftersales",
                objectMapper.writeValueAsString(event));

            log.debug("发布售后事件: 订单={}", order.getOrderNo());
        } catch (Exception e) {
            log.warn("发布售后事件失败: 订单={}", order.getOrderNo(), e);
        }
    }

    @Scheduled(fixedRate = 1800000)
    @Transactional
    public void syncAllParentOrders() {
        log.info("定时同步所有父单状态...");

        List<Order> parentOrders = orderRepository.findAll().stream()
            .filter(o -> o.getIsSplit() != null && o.getIsSplit() 
                && (o.getParentOrderNo() == null || o.getParentOrderNo().isEmpty()))
            .toList();

        int count = 0;
        for (Order parent : parentOrders) {
            try {
                syncParentFromChild(parent.getOrderNo());
                count++;
            } catch (Exception e) {
                log.error("同步父单状态失败: {}", parent.getOrderNo(), e);
            }
        }

        log.info("定时同步完成，共处理 {} 个父单", count);
    }
}
