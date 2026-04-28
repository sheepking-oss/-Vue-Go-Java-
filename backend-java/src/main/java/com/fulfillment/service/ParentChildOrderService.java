package com.fulfillment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fulfillment.dto.OrderDTO;
import com.fulfillment.dto.ReleaseRequest;
import com.fulfillment.entity.Order;
import com.fulfillment.entity.SagaStep;
import com.fulfillment.entity.SagaTransaction;
import com.fulfillment.enums.OrderStatus;
import com.fulfillment.enums.SagaStatus;
import com.fulfillment.enums.SagaType;
import com.fulfillment.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class ParentChildOrderService {

    private final OrderRepository orderRepository;
    private final SagaService sagaService;
    private final InventoryServiceClient inventoryServiceClient;
    private final OrderStatusAggregationService aggregationService;
    private final ObjectMapper objectMapper;

    public static final String PARENT_PREFIX = "P-";
    public static final String CHILD_PREFIX = "C-";

    public boolean isParentOrder(String orderNo) {
        return orderNo.startsWith(PARENT_PREFIX);
    }

    public boolean isChildOrder(String orderNo) {
        return orderNo.startsWith(CHILD_PREFIX);
    }

    public String generateParentOrderNo() {
        return PARENT_PREFIX + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
    }

    public String generateChildOrderNo(String parentOrderNo, int index) {
        return parentOrderNo + "-" + CHILD_PREFIX + String.format("%02d", index);
    }

    public List<Order> getChildOrders(String parentOrderNo) {
        return orderRepository.findByParentOrderNo(parentOrderNo);
    }

    public Order getParentOrder(String childOrderNo) {
        Order child = orderRepository.findByOrderNo(childOrderNo)
            .orElseThrow(() -> new RuntimeException("子单不存在: " + childOrderNo));
        if (child.getParentOrderNo() != null) {
            return orderRepository.findByOrderNo(child.getParentOrderNo()).orElse(null);
        }
        return null;
    }

    @Transactional
    public void updateOrderStatusWithLinkage(String orderNo, OrderStatus newStatus, String remark) {
        Order order = orderRepository.findByOrderNo(orderNo)
            .orElseThrow(() -> new RuntimeException("订单不存在: " + orderNo));

        String fromStatus = order.getStatus();
        if (!OrderStatus.canTransition(fromStatus, newStatus.getCode())) {
            throw new RuntimeException("非法状态流转: " + fromStatus + " -> " + newStatus.getCode());
        }

        boolean isParent = order.getIsSplit() != null && order.getIsSplit() 
            && (order.getParentOrderNo() == null || order.getParentOrderNo().isEmpty());
        boolean isChild = order.getParentOrderNo() != null && !order.getParentOrderNo().isEmpty();

        order.setStatus(newStatus.getCode());
        orderRepository.save(order);

        log.info("订单状态更新: {} -> {}", orderNo, newStatus.getCode());

        if (isParent) {
            handleParentStatusChange(order, newStatus, remark);
        } else if (isChild) {
            handleChildStatusChange(order, newStatus, remark);
        }
    }

    private void handleParentStatusChange(Order parent, OrderStatus newStatus, String remark) {
        if (newStatus == OrderStatus.CANCELLED) {
            List<Order> children = getChildOrders(parent.getOrderNo());
            for (Order child : children) {
                if (!OrderStatus.CANCELLED.getCode().equals(child.getStatus()) &&
                    !OrderStatus.COMPLETED.getCode().equals(child.getStatus())) {
                    try {
                        updateOrderStatusWithLinkage(child.getOrderNo(), OrderStatus.CANCELLED, 
                            "父单取消联动取消");
                    } catch (Exception e) {
                        log.error("取消子单失败: {}", child.getOrderNo(), e);
                    }
                }
            }
        }
    }

    private void handleChildStatusChange(Order child, OrderStatus newStatus, String remark) {
        String parentOrderNo = child.getParentOrderNo();
        if (parentOrderNo == null) return;

        List<Order> allChildren = getChildOrders(parentOrderNo);
        OrderStatusAggregationService.AggregationResult aggregation = 
            aggregationService.aggregateChildStatuses(allChildren);

        Order parent = orderRepository.findByOrderNo(parentOrderNo).orElse(null);
        if (parent == null) {
            log.warn("父单不存在: {}", parentOrderNo);
            return;
        }

        OrderStatus parentTargetStatus = determineParentStatus(parent, aggregation, newStatus);

        if (parentTargetStatus != null && !parentTargetStatus.getCode().equals(parent.getStatus())) {
            try {
                String parentRemark = "子单状态聚合: " + aggregation.summary();
                parent.setStatus(parentTargetStatus.getCode());
                orderRepository.save(parent);
                log.info("父单状态聚合更新: {} -> {}", parent.getOrderNo(), parentTargetStatus.getCode());
            } catch (Exception e) {
                log.error("更新父单状态失败: {}", parent.getOrderNo(), e);
            }
        }
    }

    private OrderStatus determineParentStatus(
        Order parent, 
        OrderStatusAggregationService.AggregationResult aggregation,
        OrderStatus childNewStatus
    ) {
        String currentParentStatus = parent.getStatus();

        if (aggregation.hasException()) {
            return OrderStatus.EXCEPTION;
        }

        if (aggregation.allCancelled()) {
            return OrderStatus.CANCELLED;
        }

        if (aggregation.allCompleted()) {
            return OrderStatus.COMPLETED;
        }

        if (aggregation.hasCompleted()) {
            if (!OrderStatus.COMPLETED.getCode().equals(currentParentStatus)) {
                if (aggregation.hasShipping()) {
                    return OrderStatus.SHIPPING;
                }
                if (aggregation.hasAllocated()) {
                    return OrderStatus.ALLOCATED;
                }
            }
        }

        if (aggregation.hasShipping()) {
            return OrderStatus.SHIPPING;
        }

        if (aggregation.hasAllocated() && !aggregation.hasPending()) {
            return OrderStatus.ALLOCATED;
        }

        return null;
    }

    @Transactional
    public void cancelParentWithRollback(String parentOrderNo, String reason) {
        String sagaTransactionId = "SAGA-CANCEL-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        
        List<Order> children = getChildOrders(parentOrderNo);
        sagaService.beginSaga(sagaTransactionId, SagaType.ORDER_CANCEL, children.size() + 1);

        try {
            Order parent = orderRepository.findByOrderNo(parentOrderNo)
                .orElseThrow(() -> new RuntimeException("父单不存在: " + parentOrderNo));

            if (OrderStatus.CANCELLED.getCode().equals(parent.getStatus())) {
                log.info("父单已取消: {}", parentOrderNo);
                return;
            }

            parent.setStatus(OrderStatus.CANCELLED.getCode());
            parent.setCancelReason(reason);
            orderRepository.save(parent);

            sagaService.executeStep(sagaTransactionId, "cancel_parent", toJson(parent), "orderNo=" + parentOrderNo);

            for (int i = 0; i < children.size(); i++) {
                Order child = children.get(i);
                if (!OrderStatus.CANCELLED.getCode().equals(child.getStatus()) &&
                    !OrderStatus.COMPLETED.getCode().equals(child.getStatus())) {
                    
                    child.setStatus(OrderStatus.CANCELLED.getCode());
                    orderRepository.save(child);

                    try {
                        ReleaseRequest releaseRequest = new ReleaseRequest();
                        releaseRequest.setOrderNo(child.getOrderNo());
                        releaseRequest.setReason("父单取消: " + reason);
                        inventoryServiceClient.release(releaseRequest);
                    } catch (Exception e) {
                        log.warn("释放子单库存失败，但继续执行: {}", child.getOrderNo(), e);
                    }

                    sagaService.executeStep(sagaTransactionId, "cancel_child_" + i, toJson(child), 
                        "childOrderNo=" + child.getOrderNo());
                }
            }

            sagaService.completeSaga(sagaTransactionId);
            log.info("父单取消Saga执行成功: {}", parentOrderNo);

        } catch (Exception e) {
            log.error("父单取消Saga执行失败: {}", parentOrderNo, e);
            sagaService.failSaga(sagaTransactionId, e.getMessage());
            sagaService.compensateSaga(sagaTransactionId);
            throw new RuntimeException("父单取消失败: " + e.getMessage(), e);
        }
    }

    @Transactional
    public void splitOrderToChildren(String parentOrderNo, List<ChildOrderCreationData> childDataList) {
        String sagaTransactionId = "SAGA-SPLIT-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        sagaService.beginSaga(sagaTransactionId, SagaType.ORDER_SPLIT, childDataList.size() + 1);

        try {
            Order parent = orderRepository.findByOrderNo(parentOrderNo)
                .orElseThrow(() -> new RuntimeException("父单不存在: " + parentOrderNo));

            parent.setIsSplit(true);
            parent.setSplitLevel(1);
            parent.setStatus(OrderStatus.SPLIT.getCode());
            orderRepository.save(parent);

            sagaService.executeStep(sagaTransactionId, "mark_parent_split", toJson(parent), "orderNo=" + parentOrderNo);

            for (int i = 0; i < childDataList.size(); i++) {
                ChildOrderCreationData childData = childDataList.get(i);
                String childOrderNo = generateChildOrderNo(parentOrderNo, i + 1);

                Order child = new Order();
                child.setOrderNo(childOrderNo);
                child.setParentOrderNo(parentOrderNo);
                child.setUserId(parent.getUserId());
                child.setUserName(parent.getUserName());
                child.setStatus(OrderStatus.PENDING.getCode());
                child.setIsSplit(false);
                child.setSplitLevel(2);
                child.setTotalAmount(childData.getTotalAmount());
                child.setPayableAmount(childData.getTotalAmount());
                child.setDiscountAmount(parent.getDiscountAmount());
                child.setShippingFee(parent.getShippingFee());
                child.setAddress(parent.getAddress());
                child.setReceiverName(parent.getReceiverName());
                child.setReceiverPhone(parent.getReceiverPhone());
                child.setProvince(parent.getProvince());
                child.setCity(parent.getCity());
                child.setLatitude(parent.getLatitude());
                child.setLongitude(parent.getLongitude());
                child.setWarehouseId(childData.getWarehouseId());
                child.setWarehouseName(childData.getWarehouseName());

                orderRepository.save(child);

                sagaService.executeStep(sagaTransactionId, "create_child_" + (i + 1), toJson(child),
                    "childOrderNo=" + childOrderNo + ",warehouseId=" + childData.getWarehouseId());
            }

            sagaService.completeSaga(sagaTransactionId);
            log.info("订单拆单Saga执行成功: {}", parentOrderNo);

        } catch (Exception e) {
            log.error("订单拆单Saga执行失败: {}", parentOrderNo, e);
            sagaService.failSaga(sagaTransactionId, e.getMessage());
            sagaService.compensateSaga(sagaTransactionId);
            throw new RuntimeException("订单拆单失败: " + e.getMessage(), e);
        }
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            return "{}";
        }
    }

    @lombok.Data
    public static class ChildOrderCreationData {
        private Long warehouseId;
        private String warehouseName;
        private java.math.BigDecimal totalAmount;
        private List<ChildItemData> items;
    }

    @lombok.Data
    public static class ChildItemData {
        private Long orderItemId;
        private String skuCode;
        private String skuName;
        private Integer quantity;
        private java.math.BigDecimal unitPrice;
    }
}
