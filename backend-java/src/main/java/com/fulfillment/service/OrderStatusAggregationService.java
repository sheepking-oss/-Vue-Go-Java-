package com.fulfillment.service;

import com.fulfillment.entity.Order;
import com.fulfillment.enums.OrderStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;

@Slf4j
@Service
public class OrderStatusAggregationService {

    public static class AggregationResult {
        private final Map<String, List<Order>> statusGroups = new LinkedHashMap<>();
        private final List<Order> allChildren;
        
        private int totalCount;
        private int pendingCount;
        private int splitCount;
        private int allocatedCount;
        private int shippingCount;
        private int completedCount;
        private int cancelledCount;
        private int exceptionCount;

        public AggregationResult(List<Order> children) {
            this.allChildren = children;
            this.totalCount = children.size();
            countStatuses();
        }

        private void countStatuses() {
            for (Order child : allChildren) {
                String status = child.getStatus();
                
                if (!statusGroups.containsKey(status)) {
                    statusGroups.put(status, new ArrayList<>());
                }
                statusGroups.get(status).add(child);

                if (OrderStatus.PENDING.getCode().equals(status)) {
                    pendingCount++;
                } else if (OrderStatus.SPLIT.getCode().equals(status)) {
                    splitCount++;
                } else if (OrderStatus.ALLOCATED.getCode().equals(status)) {
                    allocatedCount++;
                } else if (OrderStatus.SHIPPING.getCode().equals(status)) {
                    shippingCount++;
                } else if (OrderStatus.COMPLETED.getCode().equals(status)) {
                    completedCount++;
                } else if (OrderStatus.CANCELLED.getCode().equals(status)) {
                    cancelledCount++;
                } else if (OrderStatus.EXCEPTION.getCode().equals(status)) {
                    exceptionCount++;
                }
            }
        }

        public int getTotalCount() { return totalCount; }
        public int getPendingCount() { return pendingCount; }
        public int getSplitCount() { return splitCount; }
        public int getAllocatedCount() { return allocatedCount; }
        public int getShippingCount() { return shippingCount; }
        public int getCompletedCount() { return completedCount; }
        public int getCancelledCount() { return cancelledCount; }
        public int getExceptionCount() { return exceptionCount; }

        public boolean hasPending() { return pendingCount > 0; }
        public boolean hasSplit() { return splitCount > 0; }
        public boolean hasAllocated() { return allocatedCount > 0; }
        public boolean hasShipping() { return shippingCount > 0; }
        public boolean hasCompleted() { return completedCount > 0; }
        public boolean hasCancelled() { return cancelledCount > 0; }
        public boolean hasException() { return exceptionCount > 0; }

        public boolean allPending() { return totalCount == pendingCount; }
        public boolean allSplit() { return totalCount == splitCount; }
        public boolean allAllocated() { return totalCount == allocatedCount; }
        public boolean allShipping() { return totalCount == shippingCount; }
        public boolean allCompleted() { return totalCount == completedCount; }
        public boolean allCancelled() { return totalCount == cancelledCount; }
        public boolean allException() { return totalCount == exceptionCount; }

        public double getCompletionRate() {
            if (totalCount == 0) return 0;
            return (double) completedCount / totalCount;
        }

        public double getProgressRate() {
            if (totalCount == 0) return 0;
            int progressed = allocatedCount + shippingCount + completedCount;
            return (double) progressed / totalCount;
        }

        public Map<String, List<Order>> getStatusGroups() {
            return statusGroups;
        }

        public List<Order> getOrdersByStatus(String status) {
            return statusGroups.getOrDefault(status, Collections.emptyList());
        }

        public List<Order> getPendingOrders() {
            return getOrdersByStatus(OrderStatus.PENDING.getCode());
        }

        public List<Order> getShippingOrders() {
            return getOrdersByStatus(OrderStatus.SHIPPING.getCode());
        }

        public List<Order> getExceptionOrders() {
            return getOrdersByStatus(OrderStatus.EXCEPTION.getCode());
        }

        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append("总数:").append(totalCount);
            if (pendingCount > 0) sb.append(",待处理:").append(pendingCount);
            if (allocatedCount > 0) sb.append(",已分配:").append(allocatedCount);
            if (shippingCount > 0) sb.append(",发货中:").append(shippingCount);
            if (completedCount > 0) sb.append(",已完成:").append(completedCount);
            if (cancelledCount > 0) sb.append(",已取消:").append(cancelledCount);
            if (exceptionCount > 0) sb.append(",异常:").append(exceptionCount);
            return sb.toString();
        }

        @Override
        public String toString() {
            return summary();
        }
    }

    public AggregationResult aggregateChildStatuses(List<Order> childOrders) {
        return new AggregationResult(childOrders);
    }

    public static class WarehouseResult {
        private final Long warehouseId;
        private final String warehouseName;
        private final AggregationResult aggregation;

        public WarehouseResult(Long warehouseId, String warehouseName, List<Order> orders) {
            this.warehouseId = warehouseId;
            this.warehouseName = warehouseName;
            this.aggregation = new AggregationResult(orders);
        }

        public Long getWarehouseId() { return warehouseId; }
        public String getWarehouseName() { return warehouseName; }
        public AggregationResult getAggregation() { return aggregation; }
    }

    public Map<Long, WarehouseResult> aggregateByWarehouse(List<Order> childOrders) {
        Map<Long, List<Order>> warehouseGroups = new LinkedHashMap<>();
        Map<Long, String> warehouseNames = new HashMap<>();

        for (Order child : childOrders) {
            Long warehouseId = child.getWarehouseId();
            if (warehouseId == null) {
                warehouseId = -1L;
            }

            warehouseGroups.computeIfAbsent(warehouseId, k -> new ArrayList<>()).add(child);

            if (child.getWarehouseName() != null) {
                warehouseNames.put(warehouseId, child.getWarehouseName());
            }
        }

        Map<Long, WarehouseResult> results = new LinkedHashMap<>();
        for (Map.Entry<Long, List<Order>> entry : warehouseGroups.entrySet()) {
            Long warehouseId = entry.getKey();
            String warehouseName = warehouseNames.getOrDefault(warehouseId, 
                warehouseId == -1L ? "未分配仓库" : "仓库" + warehouseId);
            results.put(warehouseId, new WarehouseResult(warehouseId, warehouseName, entry.getValue()));
        }

        return results;
    }

    public static class UnifiedAggregationResult {
        private final AggregationResult overall;
        private final Map<Long, WarehouseResult> byWarehouse;
        private final List<Order> exceptionOrders;
        private final List<Order> pendingOrders;

        public UnifiedAggregationResult(
            AggregationResult overall,
            Map<Long, WarehouseResult> byWarehouse
        ) {
            this.overall = overall;
            this.byWarehouse = byWarehouse;
            this.exceptionOrders = new ArrayList<>();
            this.pendingOrders = new ArrayList<>();

            for (WarehouseResult wr : byWarehouse.values()) {
                this.exceptionOrders.addAll(wr.getAggregation().getExceptionOrders());
                this.pendingOrders.addAll(wr.getAggregation().getPendingOrders());
            }
        }

        public AggregationResult getOverall() { return overall; }
        public Map<Long, WarehouseResult> getByWarehouse() { return byWarehouse; }
        public List<Order> getExceptionOrders() { return exceptionOrders; }
        public List<Order> getPendingOrders() { return pendingOrders; }

        public boolean hasAnyException() { return !exceptionOrders.isEmpty(); }
        public boolean hasAnyPending() { return !pendingOrders.isEmpty(); }
        public boolean isAllComplete() { return overall.allCompleted(); }
        public boolean isAllCancelled() { return overall.allCancelled(); }

        public String getProgressSummary() {
            StringBuilder sb = new StringBuilder();
            sb.append(String.format("完成率: %.1f%%", overall.getCompletionRate() * 100));
            
            if (!byWarehouse.isEmpty()) {
                sb.append(" | 各仓库: ");
                List<String> warehouseSummaries = new ArrayList<>();
                for (WarehouseResult wr : byWarehouse.values()) {
                    String name = wr.getWarehouseName() != null ? wr.getWarehouseName() : 
                        "仓库" + wr.getWarehouseId();
                    warehouseSummaries.add(String.format("%s(%d/%d)", 
                        name, 
                        wr.getAggregation().getCompletedCount(),
                        wr.getAggregation().getTotalCount()));
                }
                sb.append(String.join(", ", warehouseSummaries));
            }

            return sb.toString();
        }
    }

    public UnifiedAggregationResult unifiedAggregation(List<Order> childOrders) {
        AggregationResult overall = aggregateChildStatuses(childOrders);
        Map<Long, WarehouseResult> byWarehouse = aggregateByWarehouse(childOrders);
        return new UnifiedAggregationResult(overall, byWarehouse);
    }

    public OrderStatus determineParentStatusFromAggregation(
        UnifiedAggregationResult aggregation,
        String currentParentStatus
    ) {
        AggregationResult overall = aggregation.getOverall();

        if (overall.hasException()) {
            return OrderStatus.EXCEPTION;
        }

        if (overall.allCompleted()) {
            return OrderStatus.COMPLETED;
        }

        if (overall.allCancelled()) {
            return OrderStatus.CANCELLED;
        }

        if (overall.hasShipping()) {
            return OrderStatus.SHIPPING;
        }

        if (overall.hasCompleted() && (overall.hasAllocated() || overall.hasPending())) {
            return OrderStatus.SHIPPING;
        }

        if (overall.hasAllocated() && !overall.hasPending()) {
            return OrderStatus.ALLOCATED;
        }

        if (overall.hasSplit() && !overall.hasPending()) {
            return OrderStatus.SPLIT;
        }

        return null;
    }
}
