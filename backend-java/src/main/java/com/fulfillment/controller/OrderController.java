package com.fulfillment.controller;

import com.fulfillment.dto.*;
import com.fulfillment.entity.OrderStatusHistory;
import com.fulfillment.service.AfterSalesSyncService;
import com.fulfillment.service.OrderService;
import com.fulfillment.service.OrderStatusAggregationService;
import com.fulfillment.service.UnifiedResultAggregationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@Slf4j
@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderController {

    private final OrderService orderService;
    private final AfterSalesSyncService afterSalesSyncService;
    private final UnifiedResultAggregationService resultAggregationService;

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

    @GetMapping("/{orderNo}/status-history")
    public ResponseEntity<ApiResponse<List<OrderStatusHistory>>> getStatusHistory(@PathVariable String orderNo) {
        List<OrderStatusHistory> history = orderService.getOrderStatusHistory(orderNo);
        return ResponseEntity.ok(ApiResponse.success(history));
    }

    @PostMapping("/{orderNo}/cancel")
    public ResponseEntity<ApiResponse<Void>> cancelOrder(
            @PathVariable String orderNo,
            @RequestBody CancelOrderRequest request) {
        orderService.cancelOrder(orderNo, request.getReason(), request.getRemark());
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @GetMapping("/statistics")
    public ResponseEntity<ApiResponse<OrderStatisticsDTO>> getStatistics() {
        OrderStatisticsDTO stats = orderService.getStatistics();
        return ResponseEntity.ok(ApiResponse.success(stats));
    }

    @GetMapping("/{orderNo}/children")
    public ResponseEntity<ApiResponse<List<OrderDTO>>> getChildOrders(@PathVariable String orderNo) {
        List<OrderDTO> children = orderService.getChildOrders(orderNo);
        return ResponseEntity.ok(ApiResponse.success(children));
    }

    @GetMapping("/{orderNo}/parent")
    public ResponseEntity<ApiResponse<OrderDTO>> getParentOrder(@PathVariable String orderNo) {
        OrderDTO parent = orderService.getParentOrder(orderNo);
        if (parent == null) {
            return ResponseEntity.ok(ApiResponse.success(null));
        }
        return ResponseEntity.ok(ApiResponse.success(parent));
    }

    @GetMapping("/{orderNo}/aggregation")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getOrderAggregation(@PathVariable String orderNo) {
        OrderStatusAggregationService.UnifiedAggregationResult aggregation = 
            orderService.getOrderAggregation(orderNo);
        
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orderNo", orderNo);
        
        Map<String, Object> overall = new LinkedHashMap<>();
        overall.put("totalCount", aggregation.getOverall().getTotalCount());
        overall.put("pendingCount", aggregation.getOverall().getPendingCount());
        overall.put("allocatedCount", aggregation.getOverall().getAllocatedCount());
        overall.put("shippingCount", aggregation.getOverall().getShippingCount());
        overall.put("completedCount", aggregation.getOverall().getCompletedCount());
        overall.put("cancelledCount", aggregation.getOverall().getCancelledCount());
        overall.put("exceptionCount", aggregation.getOverall().getExceptionCount());
        overall.put("completionRate", String.format("%.1f%%", aggregation.getOverall().getCompletionRate() * 100));
        overall.put("progressRate", String.format("%.1f%%", aggregation.getOverall().getProgressRate() * 100));
        overall.put("summary", aggregation.getOverall().summary());
        result.put("overall", overall);

        List<Map<String, Object>> warehouseGroups = new ArrayList<>();
        for (Map.Entry<Long, OrderStatusAggregationService.WarehouseResult> entry : 
                aggregation.getByWarehouse().entrySet()) {
            Map<String, Object> whGroup = new LinkedHashMap<>();
            whGroup.put("warehouseId", entry.getKey());
            whGroup.put("warehouseName", entry.getValue().getWarehouseName());
            whGroup.put("aggregation", buildAggregationSummary(entry.getValue().getAggregation()));
            warehouseGroups.add(whGroup);
        }
        result.put("byWarehouse", warehouseGroups);

        result.put("progressSummary", aggregation.getProgressSummary());
        result.put("hasAnyException", aggregation.hasAnyException());
        result.put("hasAnyPending", aggregation.hasAnyPending());
        result.put("isAllComplete", aggregation.isAllComplete());
        result.put("isAllCancelled", aggregation.isAllCancelled());

        return ResponseEntity.ok(ApiResponse.success(result));
    }

    private Map<String, Object> buildAggregationSummary(OrderStatusAggregationService.AggregationResult agg) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalCount", agg.getTotalCount());
        summary.put("pendingCount", agg.getPendingCount());
        summary.put("allocatedCount", agg.getAllocatedCount());
        summary.put("shippingCount", agg.getShippingCount());
        summary.put("completedCount", agg.getCompletedCount());
        summary.put("cancelledCount", agg.getCancelledCount());
        summary.put("exceptionCount", agg.getExceptionCount());
        summary.put("completionRate", String.format("%.1f%%", agg.getCompletionRate() * 100));
        summary.put("summary", agg.summary());
        return summary;
    }

    @PostMapping("/{orderNo}/cancel-parent")
    public ResponseEntity<ApiResponse<Void>> cancelParentOrder(
            @PathVariable String orderNo,
            @RequestBody CancelOrderRequest request) {
        orderService.cancelParentOrderWithCompensation(orderNo, request.getReason());
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/{orderNo}/refresh-parent-status")
    public ResponseEntity<ApiResponse<Map<String, Object>>> refreshParentStatus(@PathVariable String orderNo) {
        orderService.refreshParentOrderStatus(orderNo);
        
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orderNo", orderNo);
        result.put("refreshed", true);
        
        OrderDTO order = orderService.getOrderByNo(orderNo);
        result.put("currentStatus", order.getStatus());
        
        return ResponseEntity.ok(ApiResponse.success(result));
    }

    @GetMapping("/saga/{transactionId}/status")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getSagaStatus(@PathVariable String transactionId) {
        Map<String, Object> status = orderService.getSagaCompensationStatus(transactionId);
        if (status == null) {
            return ResponseEntity.ok(ApiResponse.success(Collections.emptyMap()));
        }
        return ResponseEntity.ok(ApiResponse.success(status));
    }

    @PostMapping("/{orderNo}/process-child-result")
    public ResponseEntity<ApiResponse<Map<String, Object>>> processChildResult(
            @PathVariable String orderNo,
            @RequestBody ChildResultRequest request) {
        
        UnifiedResultAggregationService.ChildResult childResult = 
            new UnifiedResultAggregationService.ChildResult(
                orderNo,
                request.getWarehouseId(),
                request.getWarehouseName(),
                request.getStatus(),
                request.getStatusMessage(),
                request.getMetadata()
            );

        UnifiedResultAggregationService.AggregationResult result = 
            resultAggregationService.processChildResult(childResult);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", result.isSuccess());
        response.put("message", result.getMessage());
        
        if (result.getContext() != null) {
            Map<String, Object> context = new LinkedHashMap<>();
            context.put("parentOrderNo", result.getContext().getParentOrderNo());
            context.put("totalChildren", result.getContext().getTotalChildren());
            context.put("completedChildren", result.getContext().getCompletedChildren());
            context.put("pendingCount", result.getContext().getPendingCount());
            context.put("isAllComplete", result.getContext().isAllComplete());
            context.put("overallStatus", result.getContext().getOverallStatus());
            response.put("context", context);
        }

        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/aggregation/start/{parentOrderNo}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> startAggregation(
            @PathVariable String parentOrderNo,
            @RequestBody StartAggregationRequest request) {
        
        resultAggregationService.startAggregation(parentOrderNo, request.getChildOrderNos());
        
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("parentOrderNo", parentOrderNo);
        response.put("childCount", request.getChildOrderNos().size());
        response.put("started", true);

        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/aggregation/pending")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getPendingAggregations() {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("pendingCount", resultAggregationService.getPendingAggregationCount());
        response.put("pendingParentOrderNos", resultAggregationService.getPendingParentOrderNos());

        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/{orderNo}/after-sales-sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> syncAfterSalesStatus(
            @PathVariable String orderNo,
            @RequestBody AfterSalesSyncRequest request) {
        
        AfterSalesSyncService.SyncType syncType;
        try {
            syncType = AfterSalesSyncService.SyncType.valueOf(request.getSyncType());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest()
                .body(ApiResponse.error(400, "不支持的同步类型: " + request.getSyncType()));
        }

        AfterSalesSyncService.SyncResult result = 
            afterSalesSyncService.syncAfterSalesStatus(orderNo, syncType, request.getSyncData());

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", result.isSuccess());
        response.put("message", result.getMessage());
        
        if (result.getContext() != null) {
            Map<String, Object> context = new LinkedHashMap<>();
            context.put("orderNo", result.getContext().getOrderNo());
            context.put("syncType", result.getContext().getSyncType());
            context.put("syncTime", result.getContext().getSyncTime());
            context.put("completed", result.getContext().isCompleted());
            context.put("errorMessage", result.getContext().getErrorMessage());
            response.put("context", context);
        }

        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/{parentOrderNo}/sync-parent-from-children")
    public ResponseEntity<ApiResponse<Map<String, Object>>> syncParentFromChildren(
            @PathVariable String parentOrderNo) {
        
        AfterSalesSyncService.SyncResult result = 
            afterSalesSyncService.syncParentOrderStatusFromChildren(parentOrderNo);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", result.isSuccess());
        response.put("message", result.getMessage());

        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/after-sales/pending")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getPendingAfterSalesSyncs() {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("pendingSyncCount", afterSalesSyncService.getPendingSyncCount());

        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @lombok.Data
    public static class ChildResultRequest {
        private Long warehouseId;
        private String warehouseName;
        private String status;
        private String statusMessage;
        private Map<String, Object> metadata;
    }

    @lombok.Data
    public static class StartAggregationRequest {
        private List<String> childOrderNos;
    }

    @lombok.Data
    public static class AfterSalesSyncRequest {
        private String syncType;
        private Map<String, Object> syncData;
    }
}
