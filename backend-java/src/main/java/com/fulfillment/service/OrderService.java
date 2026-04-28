package com.fulfillment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fulfillment.dto.*;
import com.fulfillment.entity.Order;
import com.fulfillment.entity.OrderItem;
import com.fulfillment.entity.OrderStatusHistory;
import com.fulfillment.enums.OrderStatus;
import com.fulfillment.enums.SagaStatus;
import com.fulfillment.enums.SagaStepStatus;
import com.fulfillment.enums.SagaType;
import com.fulfillment.repository.OrderRepository;
import com.fulfillment.repository.OrderStatusHistoryRepository;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService {

    private final OrderRepository orderRepository;
    private final OrderStatusHistoryRepository statusHistoryRepository;
    private final InventoryServiceClient inventoryServiceClient;
    private final WarehouseServiceClient warehouseServiceClient;
    private final SagaService sagaService;
    private final SagaCompensationService sagaCompensationService;
    private final ParentChildOrderService parentChildOrderService;
    private final OrderStatusAggregationService aggregationService;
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
        
        sagaService.beginSaga(sagaTransactionId, SagaType.ORDER_CREATE, 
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
                sagaService.executeStep(sagaTransactionId, "split_order",
                    toJson(allocationResult.getSplitGroups()), "split_groups_count=" + allocationResult.getSplitGroups().size());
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

    private void compensateOrderCreation(String sagaTransactionId) {
        log.info("执行订单创建补偿: {}", sagaTransactionId);
        sagaCompensationService.initCompensationHandlers();
        sagaCompensationService.executeCompensation(sagaTransactionId);
    }

    @Transactional
    public void updateOrderStatus(String orderNo, OrderStatus newStatus, String remark) {
        parentChildOrderService.updateOrderStatusWithLinkage(orderNo, newStatus, remark);
    }

    @Transactional
    public void updateOrderStatusDirect(String orderNo, OrderStatus newStatus, String remark) {
        Order order = orderRepository.findByOrderNo(orderNo)
            .orElseThrow(() -> new RuntimeException("订单不存在: " + orderNo));

        String fromStatus = order.getStatus();
        
        if (!OrderStatus.canTransition(fromStatus, newStatus.getCode())) {
            throw new RuntimeException("非法状态流转: " + fromStatus + " -> " + newStatus.getCode());
        }

        order.setStatus(newStatus.getCode());
        
        switch (newStatus) {
            case ALLOCATED -> order.setAllocateTime(LocalDateTime.now());
            case SHIPPING -> order.setShipTime(LocalDateTime.now());
            case COMPLETED -> order.setCompleteTime(LocalDateTime.now());
            case CANCELLED -> order.setCancelTime(LocalDateTime.now());
            default -> {}
        }

        addStatusHistory(order, newStatus, remark, "SYSTEM", 0L);
        orderRepository.save(order);

        log.info("订单状态更新: {} -> {}", orderNo, newStatus.getCode());
    }

    @Transactional
    public void cancelOrder(String orderNo, String reason, String remark) {
        Order order = orderRepository.findByOrderNo(orderNo)
            .orElseThrow(() -> new RuntimeException("订单不存在: " + orderNo));

        if (order.getStatus().equals(OrderStatus.COMPLETED.getCode()) ||
            order.getStatus().equals(OrderStatus.CANCELLED.getCode())) {
            throw new RuntimeException("订单无法取消: " + order.getStatus());
        }

        String sagaTransactionId = generateSagaId();
        sagaService.beginSaga(sagaTransactionId, SagaType.ORDER_CANCEL, 3);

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

    private OrderDTO toDTO(Order order) {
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

    public List<OrderDTO> getChildOrders(String parentOrderNo) {
        List<Order> children = parentChildOrderService.getChildOrders(parentOrderNo);
        return children.stream().map(this::toDTO).toList();
    }

    public OrderStatusAggregationService.UnifiedAggregationResult getOrderAggregation(String orderNo) {
        Order order = orderRepository.findByOrderNo(orderNo)
            .orElseThrow(() -> new RuntimeException("订单不存在: " + orderNo));

        if (order.getIsSplit() != null && order.getIsSplit() && order.getParentOrderNo() == null) {
            List<Order> children = parentChildOrderService.getChildOrders(orderNo);
            return aggregationService.unifiedAggregation(children);
        }

        List<Order> singleOrderList = new ArrayList<>();
        singleOrderList.add(order);
        return aggregationService.unifiedAggregation(singleOrderList);
    }

    public OrderDTO getParentOrder(String childOrderNo) {
        Order parent = parentChildOrderService.getParentOrder(childOrderNo);
        return parent != null ? toDTO(parent) : null;
    }

    @Transactional
    public void cancelParentOrderWithCompensation(String parentOrderNo, String reason) {
        parentChildOrderService.cancelParentWithRollback(parentOrderNo, reason);
    }

    public Map<String, Object> getSagaCompensationStatus(String transactionId) {
        return sagaCompensationService.getCompensationStatus(transactionId);
    }

    public void refreshParentOrderStatus(String parentOrderNo) {
        List<Order> children = parentChildOrderService.getChildOrders(parentOrderNo);
        OrderStatusAggregationService.AggregationResult aggregation = 
            aggregationService.aggregateChildStatuses(children);

        Optional<Order> parentOpt = orderRepository.findByOrderNo(parentOrderNo);
        if (parentOpt.isEmpty()) {
            return;
        }

        Order parent = parentOpt.get();
        OrderStatusAggregationService.UnifiedAggregationResult unifiedResult = 
            aggregationService.unifiedAggregation(children);
        
        OrderStatus targetStatus = aggregationService.determineParentStatusFromAggregation(
            unifiedResult, parent.getStatus()
        );

        if (targetStatus != null && !targetStatus.getCode().equals(parent.getStatus())) {
            updateOrderStatusDirect(parentOrderNo, targetStatus, 
                "子单状态聚合更新: " + aggregation.summary());
            log.info("刷新父单状态: {} -> {}", parentOrderNo, targetStatus.getCode());
        }
    }
}
