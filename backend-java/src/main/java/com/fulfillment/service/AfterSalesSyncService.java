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
public class AfterSalesSyncService {

    private final OrderRepository orderRepository;
    private final ParentChildOrderService parentChildOrderService;
    private final OrderStatusAggregationService aggregationService;
    private final UnifiedResultAggregationService resultAggregationService;
    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;

    private final Map<String, SyncContext> syncContexts = new ConcurrentHashMap<>();

    public static class SyncContext {
        private final String orderNo;
        private final LocalDateTime syncTime;
        private final String syncType;
        private final Map<String, Object> syncData;
        private boolean completed;
        private String errorMessage;

        public SyncContext(String orderNo, String syncType, Map<String, Object> syncData) {
            this.orderNo = orderNo;
            this.syncTime = LocalDateTime.now();
            this.syncType = syncType;
            this.syncData = syncData != null ? syncData : new HashMap<>();
            this.completed = false;
        }

        public String getOrderNo() { return orderNo; }
        public LocalDateTime getSyncTime() { return syncTime; }
        public String getSyncType() { return syncType; }
        public Map<String, Object> getSyncData() { return syncData; }
        public boolean isCompleted() { return completed; }
        public void setCompleted(boolean completed) { this.completed = completed; }
        public String getErrorMessage() { return errorMessage; }
        public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    }

    public enum AfterSalesStatus {
        PENDING("PENDING", "待处理"),
        APPROVED("APPROVED", "已同意"),
        REJECTED("REJECTED", "已拒绝"),
        CANCELLED("CANCELLED", "已取消"),
        COMPLETED("COMPLETED", "已完成");

        private final String code;
        private final String desc;

        AfterSalesStatus(String code, String desc) {
            this.code = code;
            this.desc = desc;
        }

        public String getCode() { return code; }
        public String getDesc() { return desc; }
    }

    public enum SyncType {
        REFUND_REQUEST("REFUND_REQUEST", "退款申请"),
        REFUND_APPROVE("REFUND_APPROVE", "退款同意"),
        REFUND_REJECT("REFUND_REJECT", "退款拒绝"),
        REFUND_COMPLETE("REFUND_COMPLETE", "退款完成"),
        RETURN_REQUEST("RETURN_REQUEST", "退货申请"),
        RETURN_APPROVE("RETURN_APPROVE", "退货同意"),
        RETURN_REJECT("RETURN_REJECT", "退货拒绝"),
        RETURN_COMPLETE("RETURN_COMPLETE", "退货完成"),
        EXCHANGE_REQUEST("EXCHANGE_REQUEST", "换货申请"),
        EXCHANGE_APPROVE("EXCHANGE_APPROVE", "换货同意"),
        EXCHANGE_REJECT("EXCHANGE_REJECT", "换货拒绝"),
        EXCHANGE_COMPLETE("EXCHANGE_COMPLETE", "换货完成"),
        CANCEL_REQUEST("CANCEL_REQUEST", "取消申请"),
        CANCEL_APPROVE("CANCEL_APPROVE", "取消同意");

        private final String code;
        private final String desc;

        SyncType(String code, String desc) {
            this.code = code;
            this.desc = desc;
        }

        public String getCode() { return code; }
    }

    @Transactional
    public SyncResult syncAfterSalesStatus(String orderNo, SyncType syncType, Map<String, Object> syncData) {
        SyncContext context = new SyncContext(orderNo, syncType.getCode(), syncData);
        syncContexts.put(orderNo + ":" + syncType.getCode(), context);

        log.info("开始同步售后状态: 订单={}, 类型={}", orderNo, syncType.getCode());

        try {
            Optional<Order> orderOpt = orderRepository.findByOrderNo(orderNo);
            if (orderOpt.isEmpty()) {
                context.setErrorMessage("订单不存在");
                return new SyncResult(false, "订单不存在", context);
            }

            Order order = orderOpt.get();
            boolean isParent = order.getIsSplit() != null && order.getIsSplit() 
                && order.getParentOrderNo() == null;
            boolean isChild = order.getParentOrderNo() != null && !order.getParentOrderNo().isEmpty();

            switch (syncType) {
                case CANCEL_REQUEST -> handleCancelRequest(order, syncData);
                case CANCEL_APPROVE -> handleCancelApprove(order, syncData, isParent, isChild);
                case REFUND_REQUEST -> handleRefundRequest(order, syncData);
                case REFUND_APPROVE -> handleRefundApprove(order, syncData, isParent, isChild);
                case REFUND_COMPLETE -> handleRefundComplete(order, syncData, isParent, isChild);
                case RETURN_REQUEST -> handleReturnRequest(order, syncData);
                case RETURN_APPROVE -> handleReturnApprove(order, syncData);
                case RETURN_COMPLETE -> handleReturnComplete(order, syncData, isParent, isChild);
                case EXCHANGE_REQUEST -> handleExchangeRequest(order, syncData);
                case EXCHANGE_APPROVE -> handleExchangeApprove(order, syncData);
                case EXCHANGE_COMPLETE -> handleExchangeComplete(order, syncData);
                default -> {
                    context.setErrorMessage("不支持的同步类型");
                    return new SyncResult(false, "不支持的同步类型", context);
                }
            }

            context.setCompleted(true);
            publishSyncEvent(orderNo, syncType, syncData);

            log.info("售后状态同步完成: 订单={}, 类型={}", orderNo, syncType.getCode());
            return new SyncResult(true, "同步完成", context);

        } catch (Exception e) {
            log.error("售后状态同步失败: 订单={}, 类型={}", orderNo, syncType.getCode(), e);
            context.setErrorMessage(e.getMessage());
            return new SyncResult(false, e.getMessage(), context);
        }
    }

    private void handleCancelRequest(Order order, Map<String, Object> syncData) {
        log.info("处理取消申请: 订单={}", order.getOrderNo());
    }

    @Transactional
    public void handleCancelApprove(Order order, Map<String, Object> syncData, boolean isParent, boolean isChild) {
        String reason = syncData != null && syncData.containsKey("reason") 
            ? (String) syncData.get("reason") : "售后取消";

        if (isParent) {
            parentChildOrderService.cancelParentWithRollback(order.getOrderNo(), reason);
        } else if (isChild) {
            order.setStatus(OrderStatus.CANCELLED.getCode());
            order.setCancelTime(LocalDateTime.now());
            order.setCancelReason(reason);
            orderRepository.save(order);

            refreshParentStatus(order.getParentOrderNo());
        } else {
            order.setStatus(OrderStatus.CANCELLED.getCode());
            order.setCancelTime(LocalDateTime.now());
            order.setCancelReason(reason);
            orderRepository.save(order);
        }

        log.info("处理取消同意: 订单={}, 父单={}, 子单={}", order.getOrderNo(), isParent, isChild);
    }

    private void handleRefundRequest(Order order, Map<String, Object> syncData) {
        log.info("处理退款申请: 订单={}", order.getOrderNo());
    }

    @Transactional
    public void handleRefundApprove(Order order, Map<String, Object> syncData, boolean isParent, boolean isChild) {
        order.setStatus(OrderStatus.EXCEPTION.getCode());
        orderRepository.save(order);

        if (isChild) {
            refreshParentStatus(order.getParentOrderNo());
        }

        log.info("处理退款同意: 订单={}", order.getOrderNo());
    }

    @Transactional
    public void handleRefundComplete(Order order, Map<String, Object> syncData, boolean isParent, boolean isChild) {
        order.setStatus(OrderStatus.CANCELLED.getCode());
        order.setCancelTime(LocalDateTime.now());
        order.setCancelReason("退款完成");
        orderRepository.save(order);

        if (isChild) {
            refreshParentStatus(order.getParentOrderNo());
        } else if (isParent) {
            List<Order> children = parentChildOrderService.getChildOrders(order.getOrderNo());
            for (Order child : children) {
                if (!OrderStatus.CANCELLED.getCode().equals(child.getStatus())) {
                    child.setStatus(OrderStatus.CANCELLED.getCode());
                    child.setCancelTime(LocalDateTime.now());
                    child.setCancelReason("父单退款完成");
                    orderRepository.save(child);
                }
            }
        }

        log.info("处理退款完成: 订单={}", order.getOrderNo());
    }

    private void handleReturnRequest(Order order, Map<String, Object> syncData) {
        log.info("处理退货申请: 订单={}", order.getOrderNo());
    }

    @Transactional
    public void handleReturnApprove(Order order, Map<String, Object> syncData) {
        order.setStatus(OrderStatus.EXCEPTION.getCode());
        orderRepository.save(order);
        log.info("处理退货同意: 订单={}", order.getOrderNo());
    }

    @Transactional
    public void handleReturnComplete(Order order, Map<String, Object> syncData, boolean isParent, boolean isChild) {
        order.setStatus(OrderStatus.CANCELLED.getCode());
        order.setCancelTime(LocalDateTime.now());
        order.setCancelReason("退货完成");
        orderRepository.save(order);

        if (isChild) {
            refreshParentStatus(order.getParentOrderNo());
        }

        log.info("处理退货完成: 订单={}", order.getOrderNo());
    }

    private void handleExchangeRequest(Order order, Map<String, Object> syncData) {
        log.info("处理换货申请: 订单={}", order.getOrderNo());
    }

    @Transactional
    public void handleExchangeApprove(Order order, Map<String, Object> syncData) {
        order.setStatus(OrderStatus.EXCEPTION.getCode());
        orderRepository.save(order);
        log.info("处理换货同意: 订单={}", order.getOrderNo());
    }

    @Transactional
    public void handleExchangeComplete(Order order, Map<String, Object> syncData) {
        order.setStatus(OrderStatus.COMPLETED.getCode());
        order.setCompleteTime(LocalDateTime.now());
        orderRepository.save(order);

        if (order.getParentOrderNo() != null) {
            refreshParentStatus(order.getParentOrderNo());
        }

        log.info("处理换货完成: 订单={}", order.getOrderNo());
    }

    private void refreshParentStatus(String parentOrderNo) {
        if (parentOrderNo == null) return;

        List<Order> children = parentChildOrderService.getChildOrders(parentOrderNo);
        Optional<Order> parentOpt = orderRepository.findByOrderNo(parentOrderNo);
        
        if (parentOpt.isEmpty()) return;

        Order parent = parentOpt.get();
        OrderStatusAggregationService.UnifiedAggregationResult unifiedResult = 
            aggregationService.unifiedAggregation(children);
        
        OrderStatus targetStatus = aggregationService.determineParentStatusFromAggregation(
            unifiedResult, parent.getStatus()
        );

        if (targetStatus != null && !targetStatus.getCode().equals(parent.getStatus())) {
            parent.setStatus(targetStatus.getCode());
            if (OrderStatus.COMPLETED.getCode().equals(targetStatus.getCode())) {
                parent.setCompleteTime(LocalDateTime.now());
            }
            orderRepository.save(parent);
            log.info("刷新父单状态: {} -> {}", parentOrderNo, targetStatus.getCode());
        }
    }

    private void publishSyncEvent(String orderNo, SyncType syncType, Map<String, Object> syncData) {
        try {
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("eventType", "AFTER_SALES_SYNC");
            event.put("orderNo", orderNo);
            event.put("syncType", syncType.getCode());
            event.put("syncData", syncData);
            event.put("timestamp", LocalDateTime.now().toString());

            rabbitTemplate.convertAndSend("order.exchange", "order.aftersales", 
                objectMapper.writeValueAsString(event));
            
            log.debug("发布售后同步事件: 订单={}, 类型={}", orderNo, syncType.getCode());
        } catch (Exception e) {
            log.warn("发布售后同步事件失败: {}", orderNo, e);
        }
    }

    public SyncContext getSyncContext(String orderNo, SyncType syncType) {
        return syncContexts.get(orderNo + ":" + syncType.getCode());
    }

    public int getPendingSyncCount() {
        return (int) syncContexts.values().stream().filter(c -> !c.isCompleted()).count();
    }

    @Scheduled(fixedRate = 300000)
    public void cleanupStaleSyncs() {
        LocalDateTime cutoff = LocalDateTime.now().minusHours(24);
        List<String> staleKeys = new ArrayList<>();

        for (Map.Entry<String, SyncContext> entry : syncContexts.entrySet()) {
            if (entry.getValue().getSyncTime().isBefore(cutoff)) {
                staleKeys.add(entry.getKey());
            }
        }

        for (String key : staleKeys) {
            syncContexts.remove(key);
        }

        if (!staleKeys.isEmpty()) {
            log.info("清理过期售后同步上下文: {} 条", staleKeys.size());
        }
    }

    @Transactional
    public SyncResult syncParentOrderStatusFromChildren(String parentOrderNo) {
        Optional<Order> parentOpt = orderRepository.findByOrderNo(parentOrderNo);
        if (parentOpt.isEmpty()) {
            return new SyncResult(false, "父单不存在", null);
        }

        Order parent = parentOpt.get();
        List<Order> children = parentChildOrderService.getChildOrders(parentOrderNo);

        OrderStatusAggregationService.UnifiedAggregationResult unifiedResult = 
            aggregationService.unifiedAggregation(children);
        
        OrderStatus targetStatus = aggregationService.determineParentStatusFromAggregation(
            unifiedResult, parent.getStatus()
        );

        if (targetStatus != null && !targetStatus.getCode().equals(parent.getStatus())) {
            parent.setStatus(targetStatus.getCode());
            if (OrderStatus.COMPLETED.getCode().equals(targetStatus.getCode())) {
                parent.setCompleteTime(LocalDateTime.now());
            }
            orderRepository.save(parent);
            log.info("从子单同步父单状态: {} -> {}", parentOrderNo, targetStatus.getCode());

            publishSyncEvent(parentOrderNo, SyncType.REFUND_COMPLETE, 
                Collections.singletonMap("aggregatedFromChildren", true));

            return new SyncResult(true, "状态已同步: " + targetStatus.getCode(), null);
        }

        return new SyncResult(true, "状态无需变更", null);
    }

    public static class SyncResult {
        private final boolean success;
        private final String message;
        private final SyncContext context;

        public SyncResult(boolean success, String message, SyncContext context) {
            this.success = success;
            this.message = message;
            this.context = context;
        }

        public boolean isSuccess() { return success; }
        public String getMessage() { return message; }
        public SyncContext getContext() { return context; }
    }
}
