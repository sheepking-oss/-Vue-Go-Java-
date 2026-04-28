package com.fulfillment.service;

import com.fulfillment.dto.*;
import com.fulfillment.entity.*;
import com.fulfillment.enums.OrderStatus;
import com.fulfillment.repository.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class OrderServiceV2 {

    private final OrderRepository orderRepository;
    private final OrderStatusHistoryRepository statusHistoryRepository;
    private final InventoryServiceClient inventoryServiceClient;
    private final WarehouseServiceClient warehouseServiceClient;
    private final SagaService sagaService;
    private final SagaCompensationService sagaCompensationService;
    private final ParentChildStatusControlService statusControlService;
    private final StatusTransitionRuleEngine ruleEngine;
    private final AfterSalesSyncServiceV2 afterSalesSyncService;
    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;

    @Transactional
    public OrderDTO createOrder(CreateOrderRequest request) {
        String orderNo = generateOrderNo();
        log.info("创建订单: {}", orderNo);

        Order order = new Order();
        order.setOrderNo(orderNo);
        order.setUserId(request.getUserId());
        order.setUserName(request.getUserName());
        order.setStatus(OrderStatus.PENDING.getCode());

        BigDecimal totalAmount = BigDecimal.ZERO;
        int itemCount = 0;

        for (CreateOrderRequest.OrderItemRequest itemReq : request.getItems()) {
            OrderItem item = new OrderItem();
            item.setSkuCode(itemReq.getSkuCode());
            item.setSkuName(itemReq.getSkuName());
            item.setQuantity(itemReq.getQuantity());
            item.setUnitPrice(itemReq.getUnitPrice());
            item.setTotalPrice(itemReq.getUnitPrice().multiply(BigDecimal.valueOf(itemReq.getQuantity())));
            
            order.addItem(item);
            totalAmount = totalAmount.add(item.getTotalPrice());
            itemCount++;
        }

        order.setTotalAmount(totalAmount);
        order.setPayableAmount(totalAmount);
        order.setDiscountAmount(BigDecimal.ZERO);
        order.setShippingFee(BigDecimal.ZERO);

        if (request.getAddress() != null) {
            order.setAddress(request.getAddress().getFullAddress());
            order.setReceiverName(request.getAddress().getReceiverName());
            order.setReceiverPhone(request.getAddress().getReceiverPhone());
            order.setProvince(request.getAddress().getProvince());
            order.setCity(request.getAddress().getCity());
            order.setLatitude(request.getAddress().getLatitude());
            order.setLongitude(request.getAddress().getLongitude());
        }

        addStatusHistory(order, OrderStatus.PENDING, "订单创建成功", "SYSTEM", 0L);

        Order savedOrder = orderRepository.save(order);
        log.info("订单创建成功: {}", orderNo);

        OrderCreatedEvent event = new OrderCreatedEvent();
        event.setOrderNo(orderNo);
        event.setUserId(request.getUserId());
        event.setCreateTime(LocalDateTime.now());

        try {
            rabbitTemplate.convertAndSend("order.exchange", "order.created", 
                objectMapper.writeValueAsString(event));
        } catch (JsonProcessingException e) {
            log.error("发送订单创建消息失败", e);
        }

        return toDTO(savedOrder);
    }

    @Transactional
    public OrderDTO createOrderWithSaga(CreateOrderRequest request) {
        String sagaTransactionId = generateSagaId();
        
        sagaService.beginSaga(sagaTransactionId, 
            com.fulfillment.enums.SagaType.ORDER_CREATE, 
            request.getItems().size() + 2);

        try {
            OrderDTO order = createOrder(request);

            sagaService.executeStep(sagaTransactionId, "create_order", 
                toJson(order), "order_no=" + order.getOrderNo());

            AllocationRequest allocationRequest = buildAllocationRequest(order, request);
            AllocationResult allocationResult = warehouseServiceClient.allocate(allocationRequest);
            
            sagaService.executeStep(sagaTransactionId, "allocate_warehouse",
                toJson(allocationResult), "allocated=" + !allocationResult.isNeedSplit());

            if (allocationResult.isNeedSplit()) {
                splitOrderWithStatusControl(order.getOrderNo(), allocationResult);
                sagaService.executeStep(sagaTransactionId, "split_order",
                    toJson(allocationResult.getSplitGroups()), 
                    "split_groups_count=" + allocationResult.getSplitGroups().size());
            }

            List<PreOccupyRequest> preOccupyRequests = buildPreOccupyRequests(order, allocationResult);
            inventoryServiceClient.batchPreOccupy(preOccupyRequests);
            
            sagaService.executeStep(sagaTransactionId, "pre_occupy_inventory",
                toJson(preOccupyRequests), "item_count=" + preOccupyRequests.size());

            sagaService.completeSaga(sagaTransactionId);

            updateOrderStatus(order.getOrderNo(), OrderStatus.ALLOCATED, "仓库分配完成，库存预占成功");

            return getOrderByNo(order.getOrderNo());

        } catch (Exception e) {
            log.error("订单创建Saga失败, 开始回滚: {}", sagaTransactionId, e);
            sagaService.failSaga(sagaTransactionId, e.getMessage());
            compensateOrderCreation(sagaTransactionId);
            throw new RuntimeException("订单创建失败: " + e.getMessage(), e);
        }
    }

    @Transactional
    protected void splitOrderWithStatusControl(String parentOrderNo, AllocationResult allocationResult) {
        log.info("执行拆单并初始化状态管控: 父单={}", parentOrderNo);

        Order parent = orderRepository.findByOrderNo(parentOrderNo)
            .orElseThrow(() -> new RuntimeException("父单不存在: " + parentOrderNo));

        parent.setIsSplit(true);
        parent.setSplitLevel(1);
        parent.setStatus(OrderStatus.SPLIT.getCode());
        orderRepository.save(parent);

        List<AllocationResult.Group> splitGroups = allocationResult.getSplitGroups();
        for (int i = 0; i < splitGroups.size(); i++) {
            AllocationResult.Group group = splitGroups.get(i);
            String childOrderNo = generateChildOrderNo(parentOrderNo, i + 1);

            Order child = new Order();
            child.setOrderNo(childOrderNo);
            child.setParentOrderNo(parentOrderNo);
            child.setUserId(parent.getUserId());
            child.setUserName(parent.getUserName());
            child.setStatus(OrderStatus.PENDING.getCode());
            child.setIsSplit(false);
            child.setSplitLevel(2);
            child.setTotalAmount(BigDecimal.ZERO);
            child.setPayableAmount(BigDecimal.ZERO);
            child.setDiscountAmount(parent.getDiscountAmount());
            child.setShippingFee(parent.getShippingFee());
            child.setAddress(parent.getAddress());
            child.setReceiverName(parent.getReceiverName());
            child.setReceiverPhone(parent.getReceiverPhone());
            child.setProvince(parent.getProvince());
            child.setCity(parent.getCity());
            child.setLatitude(parent.getLatitude());
            child.setLongitude(parent.getLongitude());
            child.setWarehouseId(group.getWarehouseId());
            child.setWarehouseName(group.getWarehouseName());

            BigDecimal childTotal = BigDecimal.ZERO;
            for (AllocationResult.Allocation alloc : group.getItems()) {
                OrderItem item = new OrderItem();
                item.setSkuCode(alloc.getSkuCode());
                item.setQuantity(alloc.getQuantity());
                item.setWarehouseId(alloc.getWarehouseId());
                item.setWarehouseName(alloc.getWarehouseName());
                item.setTotalPrice(BigDecimal.ZERO);
                item.setUnitPrice(BigDecimal.ZERO);
                child.addItem(item);
            }

            child.setTotalAmount(childTotal);
            child.setPayableAmount(childTotal);

            orderRepository.save(child);

            log.info("创建子单: {}, 仓库={}", childOrderNo, group.getWarehouseName());
        }

        log.info("拆单完成: 父单={}, 子单数={}", parentOrderNo, splitGroups.size());
    }

    private void compensateOrderCreation(String sagaTransactionId) {
        log.info("执行订单创建补偿: {}", sagaTransactionId);
        sagaCompensationService.initCompensationHandlers();
        sagaCompensationService.executeCompensation(sagaTransactionId);
    }

    @Transactional
    public void updateOrderStatus(String orderNo, OrderStatus newStatus, String remark) {
        log.info("更新订单状态: {}, 状态: -> {}", orderNo, newStatus.getCode());

        Order order = orderRepository.findByOrderNo(orderNo)
            .orElseThrow(() -> new RuntimeException("订单不存在: " + orderNo));

        String oldStatus = order.getStatus();
        
        if (!OrderStatus.canTransition(oldStatus, newStatus.getCode())) {
            log.warn("状态流转非法: {} -> {}", oldStatus, newStatus.getCode());
            return;
        }

        order.setStatus(newStatus.getCode());
        
        switch (newStatus) {
            case ALLOCATED -> order.setAllocateTime(LocalDateTime.now());
            case SHIPPING -> order.setShipTime(LocalDateTime.now());
            case COMPLETED -> order.setCompleteTime(LocalDateTime.now());
            case CANCELLED -> {
                order.setCancelTime(LocalDateTime.now());
                order.setCancelReason(remark);
            }
            default -> {}
        }

        addStatusHistory(order, newStatus, remark, "SYSTEM", 0L);
        orderRepository.save(order);

        log.info("订单状态更新: {} -> {}", orderNo, newStatus.getCode());

        boolean hasParent = order.getParentOrderNo() != null && !order.getParentOrderNo().isEmpty();
        boolean isParent = order.getIsSplit() != null && order.getIsSplit() 
            && (order.getParentOrderNo() == null || order.getParentOrderNo().isEmpty());

        if (hasParent) {
            ParentChildStatusControlService.StatusChangeEvent event = 
                new ParentChildStatusControlService.StatusChangeEvent(
                    orderNo,
                    order.getParentOrderNo(),
                    order.getWarehouseId(),
                    order.getWarehouseName(),
                    oldStatus,
                    newStatus.getCode(),
                    remark,
                    OrderStatusSnapshot.TriggerSource.SYSTEM
                );
            statusControlService.handleChildStatusChange(event);
        }

        if (isParent) {
            List<Order> children = orderRepository.findByParentOrderNo(orderNo);
            for (Order child : children) {
                try {
                    if (OrderStatus.canTransition(child.getStatus(), newStatus.getCode())) {
                        updateOrderStatusDirect(child.getOrderNo(), newStatus, 
                            "父单状态联动: " + remark);
                    }
                } catch (Exception e) {
                    log.warn("联动更新子单状态失败: {}", child.getOrderNo(), e);
                }
            }
        }
    }

    @Transactional
    public void updateOrderStatusDirect(String orderNo, OrderStatus newStatus, String remark) {
        Order order = orderRepository.findByOrderNo(orderNo)
            .orElseThrow(() -> new RuntimeException("订单不存在: " + orderNo));

        String oldStatus = order.getStatus();
        
        if (!OrderStatus.canTransition(oldStatus, newStatus.getCode())) {
            return;
        }

        order.setStatus(newStatus.getCode());
        
        switch (newStatus) {
            case ALLOCATED -> order.setAllocateTime(LocalDateTime.now());
            case SHIPPING -> order.setShipTime(LocalDateTime.now());
            case COMPLETED -> order.setCompleteTime(LocalDateTime.now());
            case CANCELLED -> {
                order.setCancelTime(LocalDateTime.now());
                order.setCancelReason(remark);
            }
            default -> {}
        }

        addStatusHistory(order, newStatus, remark, "SYSTEM", 0L);
        orderRepository.save(order);

        log.debug("订单状态直接更新: {} -> {}", orderNo, newStatus.getCode());
    }

    @Transactional
    public void cancelOrder(String orderNo, String reason, String remark) {
        Order order = orderRepository.findByOrderNo(orderNo)
            .orElseThrow(() -> new RuntimeException("订单不存在: " + orderNo));

        if (OrderStatus.COMPLETED.getCode().equals(order.getStatus()) ||
            OrderStatus.CANCELLED.getCode().equals(order.getStatus())) {
            throw new RuntimeException("订单无法取消: " + order.getStatus());
        }

        boolean isParent = order.getIsSplit() != null && order.getIsSplit() 
            && (order.getParentOrderNo() == null || order.getParentOrderNo().isEmpty());

        if (isParent) {
            afterSalesSyncService.handleParentOrderCancel(orderNo, reason);
        } else {
            String sagaTransactionId = generateSagaId();
            sagaService.beginSaga(sagaTransactionId, 
                com.fulfillment.enums.SagaType.ORDER_CANCEL, 3);

            try {
                order.setStatus(OrderStatus.CANCELLED.getCode());
                order.setCancelTime(LocalDateTime.now());
                order.setCancelReason(reason);
                order.setCancelRemark(remark);

                addStatusHistory(order, OrderStatus.CANCELLED, "取消原因: " + reason, "USER", order.getUserId());
                orderRepository.save(order);

                sagaService.executeStep(sagaTransactionId, "update_status", 
                    toJson(order), "order_no=" + orderNo);

                ReleaseRequest releaseRequest = new ReleaseRequest();
                releaseRequest.setOrderNo(orderNo);
                releaseRequest.setReason(reason);
                inventoryServiceClient.release(releaseRequest);

                sagaService.executeStep(sagaTransactionId, "release_inventory",
                    toJson(releaseRequest), "order_no=" + orderNo);

                sagaService.completeSaga(sagaTransactionId);

                log.info("订单取消成功: {}", orderNo);

            } catch (Exception e) {
                log.error("订单取消失败: {}", orderNo, e);
                sagaService.failSaga(sagaTransactionId, e.getMessage());
                throw new RuntimeException("订单取消失败: " + e.getMessage(), e);
            }
        }
    }

    @Transactional
    public void processChildOrderResult(String orderNo, String status, String statusMessage,
                                         Long warehouseId, String warehouseName,
                                         Map<String, Object> metadata) {
        log.info("处理子单结果: 订单={}, 状态={}", orderNo, status);

        Order order = orderRepository.findByOrderNo(orderNo)
            .orElseThrow(() -> new RuntimeException("子单不存在: " + orderNo));

        String oldStatus = order.getStatus();
        OrderStatus newStatus = OrderStatus.fromCode(status);

        if (newStatus == null) {
            throw new RuntimeException("无效的订单状态: " + status);
        }

        if (!OrderStatus.canTransition(oldStatus, newStatus.getCode())) {
            log.warn("状态流转非法: {} -> {}", oldStatus, newStatus.getCode());
            return;
        }

        order.setStatus(newStatus.getCode());
        
        switch (newStatus) {
            case SHIPPING -> order.setShipTime(LocalDateTime.now());
            case COMPLETED -> order.setCompleteTime(LocalDateTime.now());
            case CANCELLED -> {
                order.setCancelTime(LocalDateTime.now());
                order.setCancelReason(statusMessage);
            }
            default -> {}
        }

        if (warehouseId != null) {
            order.setWarehouseId(warehouseId);
        }
        if (warehouseName != null) {
            order.setWarehouseName(warehouseName);
        }

        addStatusHistory(order, newStatus, statusMessage, "WAREHOUSE", 0L);
        orderRepository.save(order);

        log.info("子单状态更新: {} -> {}", orderNo, newStatus.getCode());

        if (order.getParentOrderNo() != null && !order.getParentOrderNo().isEmpty()) {
            ParentChildStatusControlService.StatusChangeEvent event = 
                new ParentChildStatusControlService.StatusChangeEvent(
                    orderNo,
                    order.getParentOrderNo(),
                    order.getWarehouseId(),
                    order.getWarehouseName(),
                    oldStatus,
                    newStatus.getCode(),
                    statusMessage,
                    OrderStatusSnapshot.TriggerSource.WAREHOUSE
                );
            if (metadata != null) {
                event.getMetadata().putAll(metadata);
            }
            statusControlService.handleChildStatusChange(event);
        }
    }

    public OrderDTO getOrderByNo(String orderNo) {
        Order order = orderRepository.findByOrderNo(orderNo)
            .orElseThrow(() -> new RuntimeException("订单不存在: " + orderNo));
        return toDTO(order);
    }

    public Page<OrderDTO> getOrderList(int pageNum, int pageSize, String status) {
        Pageable pageable = PageRequest.of(pageNum - 1, pageSize, Sort.by("createTime").descending());
        
        Page<Order> orderPage;
        if (status != null && !status.isEmpty()) {
            orderPage = orderRepository.findByStatus(status, pageable);
        } else {
            orderPage = orderRepository.findAll(pageable);
        }
        
        return orderPage.map(this::toDTO);
    }

    public List<OrderStatusHistory> getOrderStatusHistory(String orderNo) {
        return statusHistoryRepository.findByOrderNoOrderByCreateTimeAsc(orderNo);
    }

    public OrderStatisticsDTO getStatistics() {
        OrderStatisticsDTO stats = new OrderStatisticsDTO();
        stats.setTotalOrders(orderRepository.count());
        stats.setPendingCount(orderRepository.countByStatus(OrderStatus.PENDING.getCode()));
        stats.setAllocatedCount(orderRepository.countByStatus(OrderStatus.ALLOCATED.getCode()));
        stats.setShippingCount(orderRepository.countByStatus(OrderStatus.SHIPPING.getCode()));
        stats.setCompletedCount(orderRepository.countByStatus(OrderStatus.COMPLETED.getCode()));
        stats.setExceptionCount(orderRepository.countByStatus(OrderStatus.EXCEPTION.getCode()));
        return stats;
    }

    private void addStatusHistory(Order order, OrderStatus toStatus, String remark, 
                                    String operatorType, Long operatorId) {
        OrderStatusHistory history = new OrderStatusHistory();
        history.setOrder(order);
        history.setOrderNo(order.getOrderNo());
        history.setFromStatus(order.getStatus());
        history.setToStatus(toStatus.getCode());
        history.setRemark(remark);
        history.setOperatorType(operatorType);
        history.setOperatorId(operatorId);
        
        order.addStatusHistory(history);
    }

    private String generateOrderNo() {
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
        String timestamp = LocalDateTime.now().format(formatter);
        String random = String.format("%04d", (int)(Math.random() * 10000));
        return "ORD" + timestamp + random;
    }

    private String generateChildOrderNo(String parentOrderNo, int index) {
        return parentOrderNo + "-C" + String.format("%02d", index);
    }

    private String generateSagaId() {
        return "SAGA" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            return "{}";
        }
    }

    private AllocationRequest buildAllocationRequest(OrderDTO order, CreateOrderRequest request) {
        AllocationRequest req = new AllocationRequest();
        req.setOrderNo(order.getOrderNo());
        
        List<AllocationRequest.Item> items = new ArrayList<>();
        for (CreateOrderRequest.OrderItemRequest itemReq : request.getItems()) {
            AllocationRequest.Item item = new AllocationRequest.Item();
            item.setOrderItemId(itemReq.getItemId() != null ? itemReq.getItemId() : 0L);
            item.setSkuCode(itemReq.getSkuCode());
            item.setQuantity(itemReq.getQuantity());
            items.add(item);
        }
        req.setItems(items);

        if (request.getAddress() != null) {
            AllocationRequest.Address addr = new AllocationRequest.Address();
            addr.setProvince(request.getAddress().getProvince());
            addr.setCity(request.getAddress().getCity());
            addr.setLatitude(request.getAddress().getLatitude());
            addr.setLongitude(request.getAddress().getLongitude());
            req.setAddress(addr);
        }

        return req;
    }

    private List<PreOccupyRequest> buildPreOccupyRequests(OrderDTO order, AllocationResult allocationResult) {
        List<PreOccupyRequest> requests = new ArrayList<>();
        
        if (allocationResult.isNeedSplit()) {
            for (AllocationResult.Group group : allocationResult.getSplitGroups()) {
                for (AllocationResult.Allocation alloc : group.getItems()) {
                    PreOccupyRequest req = new PreOccupyRequest();
                    req.setOrderNo(order.getOrderNo());
                    req.setOrderItemId(alloc.getOrderItemId());
                    req.setWarehouseId(alloc.getWarehouseId());
                    req.setSkuCode(alloc.getSkuCode());
                    req.setQuantity(alloc.getQuantity());
                    requests.add(req);
                }
            }
        } else {
            for (AllocationResult.Allocation alloc : allocationResult.getAllocations()) {
                PreOccupyRequest req = new PreOccupyRequest();
                req.setOrderNo(order.getOrderNo());
                req.setOrderItemId(alloc.getOrderItemId());
                req.setWarehouseId(alloc.getWarehouseId());
                req.setSkuCode(alloc.getSkuCode());
                req.setQuantity(alloc.getQuantity());
                requests.add(req);
            }
        }
        
        return requests;
    }

    public OrderDTO toDTO(Order order) {
        OrderDTO dto = new OrderDTO();
        dto.setId(order.getId());
        dto.setOrderNo(order.getOrderNo());
        dto.setUserId(order.getUserId());
        dto.setUserName(order.getUserName());
        dto.setTotalAmount(order.getTotalAmount());
        dto.setPayableAmount(order.getPayableAmount());
        dto.setDiscountAmount(order.getDiscountAmount());
        dto.setShippingFee(order.getShippingFee());
        dto.setStatus(order.getStatus());
        dto.setAddress(order.getAddress());
        dto.setReceiverName(order.getReceiverName());
        dto.setReceiverPhone(order.getReceiverPhone());
        dto.setProvince(order.getProvince());
        dto.setCity(order.getCity());
        dto.setLatitude(order.getLatitude());
        dto.setLongitude(order.getLongitude());
        dto.setWarehouseId(order.getWarehouseId());
        dto.setWarehouseName(order.getWarehouseName());
        dto.setShippingNo(order.getShippingNo());
        dto.setLogisticsCompany(order.getLogisticsCompany());
        dto.setPayTime(order.getPayTime());
        dto.setAllocateTime(order.getAllocateTime());
        dto.setShipTime(order.getShipTime());
        dto.setCompleteTime(order.getCompleteTime());
        dto.setCancelTime(order.getCancelTime());
        dto.setCancelReason(order.getCancelReason());
        dto.setParentOrderNo(order.getParentOrderNo());
        dto.setIsSplit(order.getIsSplit());
        dto.setSplitLevel(order.getSplitLevel());
        dto.setCreateTime(order.getCreateTime());
        dto.setUpdateTime(order.getUpdateTime());

        if (order.getItems() != null) {
            List<OrderItemDTO> itemDTOs = new ArrayList<>();
            for (OrderItem item : order.getItems()) {
                OrderItemDTO itemDTO = new OrderItemDTO();
                itemDTO.setId(item.getId());
                itemDTO.setSkuCode(item.getSkuCode());
                itemDTO.setSkuName(item.getSkuName());
                itemDTO.setQuantity(item.getQuantity());
                itemDTO.setUnitPrice(item.getUnitPrice());
                itemDTO.setTotalPrice(item.getTotalPrice());
                itemDTO.setWarehouseId(item.getWarehouseId());
                itemDTO.setWarehouseName(item.getWarehouseName());
                itemDTO.setOccupyNo(item.getOccupyNo());
                itemDTOs.add(itemDTO);
            }
            dto.setItems(itemDTOs);
        }

        return dto;
    }
}
