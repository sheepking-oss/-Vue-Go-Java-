package com.fulfillment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fulfillment.dto.ReleaseRequest;
import com.fulfillment.entity.Order;
import com.fulfillment.entity.SagaStep;
import com.fulfillment.entity.SagaTransaction;
import com.fulfillment.enums.OrderStatus;
import com.fulfillment.enums.SagaStatus;
import com.fulfillment.enums.SagaType;
import com.fulfillment.repository.OrderRepository;
import com.fulfillment.repository.SagaTransactionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class SagaCompensationService {

    private final OrderRepository orderRepository;
    private final InventoryServiceClient inventoryServiceClient;
    private final SagaTransactionRepository sagaTransactionRepository;
    private final ObjectMapper objectMapper;

    public static final String STEP_CREATE_ORDER = "create_order";
    public static final String STEP_ALLOCATE_WAREHOUSE = "allocate_warehouse";
    public static final String STEP_SPLIT_ORDER = "split_order";
    public static final String STEP_PRE_OCCUPY_INVENTORY = "pre_occupy_inventory";
    public static final String STEP_UPDATE_STATUS = "update_status";
    public static final String STEP_RELEASE_INVENTORY = "release_inventory";
    public static final String STEP_CREATE_CHILD = "create_child";
    public static final String STEP_MARK_PARENT_SPLIT = "mark_parent_split";

    private final Map<String, CompensationHandler> compensationHandlers = new HashMap<>();

    public interface CompensationHandler {
        void compensate(SagaTransaction saga, SagaStep step) throws Exception;
    }

    public void initCompensationHandlers() {
        compensationHandlers.put(STEP_CREATE_ORDER, this::compensateCreateOrder);
        compensationHandlers.put(STEP_PRE_OCCUPY_INVENTORY, this::compensatePreOccupyInventory);
        compensationHandlers.put(STEP_SPLIT_ORDER, this::compensateSplitOrder);
        compensationHandlers.put(STEP_CREATE_CHILD, this::compensateCreateChild);
        compensationHandlers.put(STEP_MARK_PARENT_SPLIT, this::compensateMarkParentSplit);
        compensationHandlers.put(STEP_UPDATE_STATUS, this::compensateUpdateStatus);
    }

    @Transactional
    public boolean executeCompensation(String transactionId) {
        Optional<SagaTransaction> sagaOpt = sagaTransactionRepository.findByTransactionId(transactionId);
        if (sagaOpt.isEmpty()) {
            log.error("Saga事务不存在: {}", transactionId);
            return false;
        }

        SagaTransaction saga = sagaOpt.get();

        if (!saga.getStatus().equals(SagaStatus.FAILED.getCode()) &&
            !saga.getStatus().equals(SagaStatus.STARTED.getCode())) {
            log.warn("Saga事务状态不允许补偿: {}, 当前状态: {}", transactionId, saga.getStatus());
            return false;
        }

        log.info("开始执行Saga补偿: {}, 类型: {}", transactionId, saga.getSagaType());

        saga.setStatus(SagaStatus.COMPENSATING.getCode());
        sagaTransactionRepository.save(saga);

        List<SagaStep> steps = new ArrayList<>(saga.getSteps());
        Collections.reverse(steps);

        boolean allSuccess = true;
        for (SagaStep step : steps) {
            String stepName = step.getStepName();
            try {
                log.info("执行补偿步骤: {} - {}", transactionId, stepName);
                boolean success = compensateStepInternal(saga, step);
                if (success) {
                    step.setStatus("COMPENSATED");
                    step.setCompensationTime(LocalDateTime.now());
                } else {
                    step.setStatus("COMPENSATION_FAILED");
                    allSuccess = false;
                }
            } catch (Exception e) {
                log.error("补偿步骤执行异常: {} - {}", transactionId, stepName, e);
                step.setStatus("COMPENSATION_FAILED");
                step.setErrorMessage(e.getMessage());
                allSuccess = false;
            }
        }

        if (allSuccess) {
            saga.setStatus(SagaStatus.COMPENSATED.getCode());
            log.info("Saga补偿全部完成: {}", transactionId);
        } else {
            saga.setStatus("COMPENSATION_PARTIAL");
            log.warn("Saga补偿部分失败: {}", transactionId);
        }

        sagaTransactionRepository.save(saga);
        return allSuccess;
    }

    private boolean compensateStepInternal(SagaTransaction saga, SagaStep step) {
        String stepName = step.getStepName();
        String baseStepName = stepName;

        if (stepName.startsWith("create_child_")) {
            baseStepName = STEP_CREATE_CHILD;
        }

        CompensationHandler handler = compensationHandlers.get(baseStepName);
        if (handler == null) {
            log.warn("未找到补偿处理器: {}", stepName);
            return true;
        }

        try {
            handler.compensate(saga, step);
            return true;
        } catch (Exception e) {
            log.error("补偿处理器执行失败: {}", stepName, e);
            return false;
        }
    }

    private void compensateCreateOrder(SagaTransaction saga, SagaStep step) throws Exception {
        String context = step.getRequestData();
        if (context == null || context.isEmpty()) {
            log.warn("创建订单补偿上下文为空");
            return;
        }

        String orderNo = extractOrderNoFromContext(context);
        if (orderNo == null) {
            log.warn("无法从上下文中提取订单号: {}", context);
            return;
        }

        Optional<Order> orderOpt = orderRepository.findByOrderNo(orderNo);
        if (orderOpt.isEmpty()) {
            log.info("订单不存在，无需补偿: {}", orderNo);
            return;
        }

        Order order = orderOpt.get();

        if (!OrderStatus.CANCELLED.getCode().equals(order.getStatus())) {
            order.setStatus(OrderStatus.CANCELLED.getCode());
            order.setCancelTime(LocalDateTime.now());
            order.setCancelReason("Saga补偿: 订单创建失败");
            orderRepository.save(order);
            log.info("补偿: 取消订单 {}", orderNo);
        }

        try {
            ReleaseRequest releaseRequest = new ReleaseRequest();
            releaseRequest.setOrderNo(orderNo);
            releaseRequest.setReason("Saga补偿");
            inventoryServiceClient.release(releaseRequest);
            log.info("补偿: 释放订单库存 {}", orderNo);
        } catch (Exception e) {
            log.warn("补偿: 释放库存失败，但继续 {}", orderNo, e);
        }
    }

    private void compensatePreOccupyInventory(SagaTransaction saga, SagaStep step) throws Exception {
        String context = step.getRequestData();
        if (context == null || context.isEmpty()) {
            log.warn("预占库存补偿上下文为空");
            return;
        }

        String orderNo = null;
        try {
            Map<String, Object> map = objectMapper.readValue(context, Map.class);
            if (map != null && map.containsKey("orderNo")) {
                orderNo = (String) map.get("orderNo");
            }
        } catch (Exception e) {
            log.warn("解析预占库存上下文失败: {}", context);
        }

        if (orderNo == null) {
            orderNo = extractOrderNoFromContext(context);
        }

        if (orderNo != null) {
            try {
                ReleaseRequest releaseRequest = new ReleaseRequest();
                releaseRequest.setOrderNo(orderNo);
                releaseRequest.setReason("Saga补偿: 预占库存失败");
                inventoryServiceClient.release(releaseRequest);
                log.info("补偿: 释放预占库存 {}", orderNo);
            } catch (Exception e) {
                log.warn("补偿: 释放预占库存失败 {}", orderNo, e);
            }
        }
    }

    private void compensateSplitOrder(SagaTransaction saga, SagaStep step) throws Exception {
        String context = step.getRequestData();
        if (context == null || context.isEmpty()) {
            return;
        }

        log.info("补偿: 标记拆单失败, 上下文: {}", context);
    }

    private void compensateCreateChild(SagaTransaction saga, SagaStep step) throws Exception {
        String context = step.getContext();
        if (context == null) {
            context = step.getRequestData();
        }

        if (context == null) {
            log.warn("创建子单补偿上下文为空");
            return;
        }

        String childOrderNo = null;
        String[] parts = context.split(",");
        for (String part : parts) {
            if (part.startsWith("childOrderNo=")) {
                childOrderNo = part.substring("childOrderNo=".length());
                break;
            }
        }

        if (childOrderNo == null) {
            childOrderNo = extractOrderNoFromContext(context);
        }

        if (childOrderNo != null) {
            Optional<Order> childOpt = orderRepository.findByOrderNo(childOrderNo);
            if (childOpt.isPresent()) {
                Order child = childOpt.get();
                if (!OrderStatus.CANCELLED.getCode().equals(child.getStatus())) {
                    child.setStatus(OrderStatus.CANCELLED.getCode());
                    child.setCancelTime(LocalDateTime.now());
                    child.setCancelReason("Saga补偿: 子单创建失败");
                    orderRepository.save(child);
                    log.info("补偿: 取消子单 {}", childOrderNo);
                }

                try {
                    ReleaseRequest releaseRequest = new ReleaseRequest();
                    releaseRequest.setOrderNo(childOrderNo);
                    releaseRequest.setReason("Saga补偿");
                    inventoryServiceClient.release(releaseRequest);
                } catch (Exception e) {
                    log.warn("补偿: 释放子单库存失败 {}", childOrderNo, e);
                }
            }
        }
    }

    private void compensateMarkParentSplit(SagaTransaction saga, SagaStep step) throws Exception {
        String context = step.getContext();
        if (context == null) {
            context = step.getRequestData();
        }

        if (context == null) {
            return;
        }

        String parentOrderNo = null;
        String[] parts = context.split(",");
        for (String part : parts) {
            if (part.startsWith("orderNo=")) {
                parentOrderNo = part.substring("orderNo=".length());
                break;
            }
        }

        if (parentOrderNo == null) {
            parentOrderNo = extractOrderNoFromContext(context);
        }

        if (parentOrderNo != null) {
            Optional<Order> parentOpt = orderRepository.findByOrderNo(parentOrderNo);
            if (parentOpt.isPresent()) {
                Order parent = parentOpt.get();
                parent.setIsSplit(false);
                parent.setStatus(OrderStatus.PENDING.getCode());
                orderRepository.save(parent);
                log.info("补偿: 恢复父单状态 {} 为待处理", parentOrderNo);
            }
        }
    }

    private void compensateUpdateStatus(SagaTransaction saga, SagaStep step) throws Exception {
        String context = step.getContext();
        if (context == null) {
            context = step.getRequestData();
        }

        if (context == null) {
            return;
        }

        String orderNo = extractOrderNoFromContext(context);
        if (orderNo != null) {
            log.info("补偿: 状态更新补偿已在其他步骤处理: {}", orderNo);
        }
    }

    private String extractOrderNoFromContext(String context) {
        if (context == null) return null;

        if (context.contains("order_no=")) {
            int idx = context.indexOf("order_no=");
            int endIdx = context.indexOf(",", idx);
            if (endIdx == -1) endIdx = context.length();
            return context.substring(idx + "order_no=".length(), endIdx).trim();
        }

        if (context.contains("orderNo=")) {
            int idx = context.indexOf("orderNo=");
            int endIdx = context.indexOf(",", idx);
            if (endIdx == -1) endIdx = context.length();
            return context.substring(idx + "orderNo=".length(), endIdx).trim();
        }

        try {
            Map<String, Object> map = objectMapper.readValue(context, Map.class);
            if (map != null) {
                if (map.containsKey("orderNo")) {
                    return (String) map.get("orderNo");
                }
                if (map.containsKey("order_no")) {
                    return (String) map.get("order_no");
                }
            }
        } catch (Exception e) {
        }

        return null;
    }

    @Transactional
    public void retryFailedCompensations() {
        List<String> failedStatuses = Arrays.asList(
            SagaStatus.FAILED.getCode(),
            "COMPENSATION_PARTIAL"
        );

        List<SagaTransaction> failedSagas = sagaTransactionRepository.findByStatusIn(failedStatuses);

        for (SagaTransaction saga : failedSagas) {
            try {
                log.info("重试失败的Saga补偿: {}", saga.getTransactionId());
                executeCompensation(saga.getTransactionId());
            } catch (Exception e) {
                log.error("重试Saga补偿失败: {}", saga.getTransactionId(), e);
            }
        }
    }

    public Map<String, Object> getCompensationStatus(String transactionId) {
        Optional<SagaTransaction> sagaOpt = sagaTransactionRepository.findByTransactionId(transactionId);
        if (sagaOpt.isEmpty()) {
            return null;
        }

        SagaTransaction saga = sagaOpt.get();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("transactionId", saga.getTransactionId());
        result.put("sagaType", saga.getSagaType());
        result.put("status", saga.getStatus());
        result.put("errorMessage", saga.getErrorMessage());

        List<Map<String, Object>> stepResults = new ArrayList<>();
        for (SagaStep step : saga.getSteps()) {
            Map<String, Object> stepInfo = new LinkedHashMap<>();
            stepInfo.put("stepName", step.getStepName());
            stepInfo.put("stepOrder", step.getStepOrder());
            stepInfo.put("status", step.getStatus());
            stepInfo.put("errorMessage", step.getErrorMessage());
            stepResults.add(stepInfo);
        }
        result.put("steps", stepResults);

        return result;
    }
}
