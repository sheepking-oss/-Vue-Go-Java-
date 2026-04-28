package com.fulfillment.controller;

import com.fulfillment.dto.*;
import com.fulfillment.entity.*;
import com.fulfillment.service.*;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@RestController
@RequestMapping("/api/v2/orders")
@RequiredArgsConstructor
public class OrderControllerV2 {

    private final OrderServiceV2 orderService;
    private final ParentChildStatusControlService statusControlService;
    private final StatusTransitionRuleEngine ruleEngine;
    private final AfterSalesSyncServiceV2 afterSalesSyncService;

    @PostMapping
    public ResponseEntity<ApiResponse<OrderDTO>> createOrder(@Valid @RequestBody CreateOrderRequest request) {
        OrderDTO order = orderService.createOrderWithSaga(request);
        return ResponseEntity.ok(ApiResponse.success(order));
    }

    @GetMapping("/{orderNo}")
    public ResponseEntity<ApiResponse<OrderDTO>> getOrder(@PathVariable String orderNo) {
        OrderDTO order = orderService.getOrderByNo(orderNo);
        return ResponseEntity.ok(ApiResponse.success(order));
    }

    @GetMapping
    public ResponseEntity<ApiResponse<PageResponse<OrderDTO>>> getOrderList(
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "10") int pageSize,
            @RequestParam(required = false) String status) {
        Page<OrderDTO> orderPage = orderService.getOrderList(pageNum, pageSize, status);
        
        PageResponse<OrderDTO> response = new PageResponse<>();
        response.setList(orderPage.getContent());
        response.setTotal(orderPage.getTotalElements());
        response.setPageNum(pageNum);
        response.setPageSize(pageSize);
        
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/statistics")
    public ResponseEntity<ApiResponse<OrderStatisticsDTO>> getStatistics() {
        OrderStatisticsDTO stats = orderService.getStatistics();
        return ResponseEntity.ok(ApiResponse.success(stats));
    }

    @GetMapping("/{orderNo}/children")
    public ResponseEntity<ApiResponse<List<OrderDTO>>> getChildOrders(@PathVariable String orderNo) {
        OrderDTO parent = orderService.getOrderByNo(orderNo);
        List<OrderDTO> children = orderService.getOrderList(1, 1000, null).getContent().stream()
            .filter(o -> orderNo.equals(o.getParentOrderNo()))
            .collect(Collectors.toList());
        return ResponseEntity.ok(ApiResponse.success(children));
    }

    @GetMapping("/{orderNo}/aggregation")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getOrderAggregation(@PathVariable String orderNo) {
        Map<String, Object> result = new LinkedHashMap<>();
        
        OrderAggregationRecord record = statusControlService.getAggregationRecord(orderNo);
        List<WarehouseStatusAggregation> warehouseAggregations = 
            statusControlService.getWarehouseAggregations(orderNo);

        if (record != null) {
            result.put("aggregationRecord", buildAggregationRecordDTO(record));
        }

        if (warehouseAggregations != null && !warehouseAggregations.isEmpty()) {
            result.put("warehouseGroups", warehouseAggregations.stream()
                .map(this::buildWarehouseAggregationDTO)
                .collect(Collectors.toList()));
        }

        OrderDTO order = orderService.getOrderByNo(orderNo);
        result.put("order", order);

        List<OrderStatusSnapshot> snapshots = statusControlService.getStatusHistory(orderNo);
        result.put("statusHistory", snapshots.stream()
            .map(this::buildSnapshotDTO)
            .collect(Collectors.toList()));

        List<StatusLinkageRecord> linkages = statusControlService.getLinkageHistory(orderNo);
        result.put("linkageHistory", linkages.stream()
            .map(this::buildLinkageDTO)
            .collect(Collectors.toList()));

        return ResponseEntity.ok(ApiResponse.success(result));
    }

    @GetMapping("/{orderNo}/frontend-display")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getFrontendDisplay(@PathVariable String orderNo) {
        Map<String, Object> result = new LinkedHashMap<>();
        
        OrderDTO order = orderService.getOrderByNo(orderNo);
        result.put("order", order);

        OrderAggregationRecord record = statusControlService.getAggregationRecord(orderNo);
        if (record != null && record.getFrontendDisplay() != null) {
            result.put("displayData", record.getFrontendDisplay());
        } else {
            result.put("displayData", buildDefaultFrontendDisplay(order));
        }

        List<WarehouseStatusAggregation> warehouseAggregations = 
            statusControlService.getWarehouseAggregations(orderNo);
        
        if (warehouseAggregations != null && !warehouseAggregations.isEmpty()) {
            result.put("warehouseStatuses", warehouseAggregations.stream()
                .map(this::buildWarehouseStatusDTO)
                .collect(Collectors.toList()));
        }

        return ResponseEntity.ok(ApiResponse.success(result));
    }

    @PostMapping("/{orderNo}/update-status")
    public ResponseEntity<ApiResponse<Void>> updateOrderStatus(
            @PathVariable String orderNo,
            @RequestBody UpdateStatusRequest request) {
        
        com.fulfillment.enums.OrderStatus status = 
            com.fulfillment.enums.OrderStatus.fromCode(request.getStatus());
        
        if (status == null) {
            return ResponseEntity.badRequest()
                .body(ApiResponse.error(400, "无效的订单状态: " + request.getStatus()));
        }

        orderService.updateOrderStatus(orderNo, status, request.getRemark());
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/{orderNo}/process-child-result")
    public ResponseEntity<ApiResponse<Map<String, Object>>> processChildResult(
            @PathVariable String orderNo,
            @RequestBody ProcessChildResultRequest request) {
        
        orderService.processChildOrderResult(
            orderNo,
            request.getStatus(),
            request.getStatusMessage(),
            request.getWarehouseId(),
            request.getWarehouseName(),
            request.getMetadata()
        );

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("orderNo", orderNo);
        result.put("processedAt", LocalDateTime.now().toString());

        return ResponseEntity.ok(ApiResponse.success(result));
    }

    @PostMapping("/{parentOrderNo}/refresh-aggregation")
    public ResponseEntity<ApiResponse<Map<String, Object>>> refreshAggregation(
            @PathVariable String parentOrderNo) {
        
        statusControlService.refreshParentStatus(parentOrderNo);

        OrderAggregationRecord record = statusControlService.getAggregationRecord(parentOrderNo);
        
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("parentOrderNo", parentOrderNo);
        result.put("refreshedAt", LocalDateTime.now().toString());
        
        if (record != null) {
            result.put("aggregation", buildAggregationRecordDTO(record));
        }

        return ResponseEntity.ok(ApiResponse.success(result));
    }

    @PostMapping("/{orderNo}/after-sales-sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> syncAfterSalesStatus(
            @PathVariable String orderNo,
            @RequestBody AfterSalesSyncRequest request) {
        
        AfterSalesSyncServiceV2.AfterSalesType type;
        try {
            type = AfterSalesSyncServiceV2.AfterSalesType.valueOf(request.getAfterSalesType());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest()
                .body(ApiResponse.error(400, "无效的售后类型: " + request.getAfterSalesType()));
        }

        AfterSalesSyncServiceV2.AfterSalesStatus status;
        try {
            status = AfterSalesSyncServiceV2.AfterSalesStatus.valueOf(request.getAfterSalesStatus());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest()
                .body(ApiResponse.error(400, "无效的售后状态: " + request.getAfterSalesStatus()));
        }

        AfterSalesSyncServiceV2.AfterSalesContext context = 
            new AfterSalesSyncServiceV2.AfterSalesContext(
                orderNo, type, status, request.getReason(), request.getMetadata()
            );

        afterSalesSyncService.syncAfterSalesStatus(context);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("orderNo", orderNo);
        result.put("afterSalesType", type.name());
        result.put("afterSalesStatus", status.name());
        result.put("processedAt", LocalDateTime.now().toString());

        return ResponseEntity.ok(ApiResponse.success(result));
    }

    @GetMapping("/rules")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getAllRules() {
        List<StatusTransitionRule> rules = ruleEngine.getAllActiveRules();
        
        List<Map<String, Object>> result = rules.stream()
            .map(this::buildRuleDTO)
            .collect(Collectors.toList());

        return ResponseEntity.ok(ApiResponse.success(result));
    }

    @PostMapping("/rules")
    public ResponseEntity<ApiResponse<Map<String, Object>>> createRule(
            @RequestBody CreateRuleRequest request) {
        
        StatusTransitionRule rule = new StatusTransitionRule();
        rule.setRuleName(request.getRuleName());
        rule.setRuleType(request.getRuleType());
        rule.setRuleCondition(request.getRuleCondition());
        rule.setActionType(request.getActionType());
        rule.setPriority(request.getPriority() != null ? request.getPriority() : 50);
        rule.setDescription(request.getDescription());
        rule.setIsActive(true);
        
        if (request.getActionParams() != null) {
            rule.setActionParams(request.getActionParams());
        }

        StatusTransitionRule saved = ruleEngine.createRule(rule);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", saved.getId());
        result.put("ruleName", saved.getRuleName());
        result.put("created", true);

        return ResponseEntity.ok(ApiResponse.success(result));
    }

    @PostMapping("/rules/{ruleId}/deactivate")
    public ResponseEntity<ApiResponse<Void>> deactivateRule(@PathVariable Long ruleId) {
        ruleEngine.deactivateRule(ruleId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    private Map<String, Object> buildAggregationRecordDTO(OrderAggregationRecord record) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", record.getId());
        dto.put("parentOrderNo", record.getParentOrderNo());
        dto.put("overallStatus", record.getOverallStatus());
        dto.put("totalChildren", record.getTotalChildren());
        dto.put("pendingCount", record.getPendingCount());
        dto.put("allocatedCount", record.getAllocatedCount());
        dto.put("shippingCount", record.getShippingCount());
        dto.put("completedCount", record.getCompletedCount());
        dto.put("cancelledCount", record.getCancelledCount());
        dto.put("exceptionCount", record.getExceptionCount());
        dto.put("overallCompletionRate", record.getOverallCompletionRate());
        dto.put("overallProgressRate", record.getOverallProgressRate());
        dto.put("statusSummary", record.getStatusSummary());
        dto.put("warehouseGroups", record.getWarehouseGroups());
        dto.put("needsAttention", record.getNeedsAttention());
        dto.put("attentionReason", record.getAttentionReason());
        dto.put("version", record.getVersion());
        dto.put("lastAggregatedAt", record.getLastAggregatedAt());
        dto.put("createdAt", record.getCreatedAt());
        dto.put("updatedAt", record.getUpdatedAt());
        return dto;
    }

    private Map<String, Object> buildWarehouseAggregationDTO(WarehouseStatusAggregation wa) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", wa.getId());
        dto.put("warehouseId", wa.getWarehouseId());
        dto.put("warehouseName", wa.getWarehouseName());
        dto.put("aggregatedStatus", wa.getAggregatedStatus());
        dto.put("totalOrders", wa.getTotalOrders());
        dto.put("pendingCount", wa.getPendingCount());
        dto.put("allocatedCount", wa.getAllocatedCount());
        dto.put("shippingCount", wa.getShippingCount());
        dto.put("completedCount", wa.getCompletedCount());
        dto.put("cancelledCount", wa.getCancelledCount());
        dto.put("exceptionCount", wa.getExceptionCount());
        dto.put("completionRate", wa.getCompletionRate());
        dto.put("progressRate", wa.getProgressRate());
        dto.put("childOrderNos", wa.getChildOrderNos());
        dto.put("sortOrder", wa.getSortOrder());
        return dto;
    }

    private Map<String, Object> buildSnapshotDTO(OrderStatusSnapshot snapshot) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", snapshot.getId());
        dto.put("orderNo", snapshot.getOrderNo());
        dto.put("parentOrderNo", snapshot.getParentOrderNo());
        dto.put("snapshotType", snapshot.getSnapshotType());
        dto.put("fromStatus", snapshot.getFromStatus());
        dto.put("toStatus", snapshot.getToStatus());
        dto.put("triggerSource", snapshot.getTriggerSource());
        dto.put("warehouseId", snapshot.getWarehouseId());
        dto.put("warehouseName", snapshot.getWarehouseName());
        dto.put("triggerOrderNo", snapshot.getTriggerOrderNo());
        dto.put("triggerEventType", snapshot.getTriggerEventType());
        dto.put("reason", snapshot.getReason());
        dto.put("snapshotData", snapshot.getSnapshotDataMap());
        dto.put("metadata", snapshot.getMetadata());
        dto.put("createdAt", snapshot.getCreatedAt());
        return dto;
    }

    private Map<String, Object> buildLinkageDTO(StatusLinkageRecord linkage) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", linkage.getId());
        dto.put("parentOrderNo", linkage.getParentOrderNo());
        dto.put("sourceOrderNo", linkage.getSourceOrderNo());
        dto.put("sourceFromStatus", linkage.getSourceFromStatus());
        dto.put("sourceToStatus", linkage.getSourceToStatus());
        dto.put("targetOrderNo", linkage.getTargetOrderNo());
        dto.put("targetFromStatus", linkage.getTargetFromStatus());
        dto.put("targetToStatus", linkage.getTargetToStatus());
        dto.put("linkageType", linkage.getLinkageType());
        dto.put("triggerRule", linkage.getTriggerRule());
        dto.put("warehouseId", linkage.getWarehouseId());
        dto.put("warehouseName", linkage.getWarehouseName());
        dto.put("reason", linkage.getReason());
        dto.put("executed", linkage.getExecuted());
        dto.put("success", linkage.getSuccess());
        dto.put("errorMessage", linkage.getErrorMessage());
        dto.put("executedAt", linkage.getExecutedAt());
        dto.put("createdAt", linkage.getCreatedAt());
        return dto;
    }

    private Map<String, Object> buildRuleDTO(StatusTransitionRule rule) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", rule.getId());
        dto.put("ruleName", rule.getRuleName());
        dto.put("ruleType", rule.getRuleType());
        dto.put("ruleCondition", rule.getRuleCondition());
        dto.put("actionType", rule.getActionType());
        dto.put("priority", rule.getPriority());
        dto.put("description", rule.getDescription());
        dto.put("isActive", rule.getIsActive());
        dto.put("actionParams", rule.getActionParams());
        dto.put("createdAt", rule.getCreatedAt());
        dto.put("updatedAt", rule.getUpdatedAt());
        return dto;
    }

    private Map<String, Object> buildWarehouseStatusDTO(WarehouseStatusAggregation wa) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("warehouseId", wa.getWarehouseId());
        dto.put("warehouseName", wa.getWarehouseName());
        dto.put("aggregatedStatus", wa.getAggregatedStatus());
        dto.put("totalOrders", wa.getTotalOrders());
        dto.put("completedCount", wa.getCompletedCount());
        dto.put("completionRate", wa.getCompletionRate());
        dto.put("exceptionCount", wa.getExceptionCount());
        return dto;
    }

    private Map<String, Object> buildDefaultFrontendDisplay(OrderDTO order) {
        Map<String, Object> display = new LinkedHashMap<>();
        display.put("parentOrderNo", order.getOrderNo());
        display.put("overallStatus", order.getStatus());
        display.put("totalChildren", 0);
        display.put("completionRate", "0.0%");
        display.put("progressRate", "0.0%");
        display.put("needsAttention", false);
        return display;
    }

    @lombok.Data
    public static class UpdateStatusRequest {
        private String status;
        private String remark;
    }

    @lombok.Data
    public static class ProcessChildResultRequest {
        private String status;
        private String statusMessage;
        private Long warehouseId;
        private String warehouseName;
        private Map<String, Object> metadata;
    }

    @lombok.Data
    public static class AfterSalesSyncRequest {
        private String afterSalesType;
        private String afterSalesStatus;
        private String reason;
        private Map<String, Object> metadata;
    }

    @lombok.Data
    public static class CreateRuleRequest {
        private String ruleName;
        private String ruleType;
        private String ruleCondition;
        private String actionType;
        private Integer priority;
        private String description;
        private Map<String, Object> actionParams;
    }
}
