package com.fulfillment.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Data
public class ApiResponse<T> {
    private int code;
    private String message;
    private T data;

    public static <T> ApiResponse<T> success(T data) {
        ApiResponse<T> response = new ApiResponse<>();
        response.setCode(200);
        response.setMessage("success");
        response.setData(data);
        return response;
    }

    public static <T> ApiResponse<T> error(int code, String message) {
        ApiResponse<T> response = new ApiResponse<>();
        response.setCode(code);
        response.setMessage(message);
        return response;
    }
}

@Data
public class PageResponse<T> {
    private List<T> list;
    private long total;
    private int pageNum;
    private int pageSize;
}

@Data
public class CreateOrderRequest {
    private Long userId;
    private String userName;
    private List<OrderItemRequest> items;
    private AddressRequest address;

    @Data
    public static class OrderItemRequest {
        private Long itemId;
        private String skuCode;
        private String skuName;
        private Integer quantity;
        private BigDecimal unitPrice;
    }

    @Data
    public static class AddressRequest {
        private String province;
        private String city;
        private String fullAddress;
        private String receiverName;
        private String receiverPhone;
        private BigDecimal latitude;
        private BigDecimal longitude;
    }
}

@Data
public class OrderDTO {
    private Long id;
    private String orderNo;
    private Long userId;
    private String userName;
    private BigDecimal totalAmount;
    private BigDecimal payableAmount;
    private BigDecimal discountAmount;
    private BigDecimal shippingFee;
    private String status;
    private String address;
    private String receiverName;
    private String receiverPhone;
    private String province;
    private String city;
    private BigDecimal latitude;
    private BigDecimal longitude;
    private Long warehouseId;
    private String warehouseName;
    private String shippingNo;
    private String logisticsCompany;
    private LocalDateTime payTime;
    private LocalDateTime allocateTime;
    private LocalDateTime shipTime;
    private LocalDateTime completeTime;
    private LocalDateTime cancelTime;
    private String cancelReason;
    private String parentOrderNo;
    private Boolean isSplit;
    private Integer splitLevel;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    private List<OrderItemDTO> items;
}

@Data
public class OrderItemDTO {
    private Long id;
    private String skuCode;
    private String skuName;
    private Integer quantity;
    private BigDecimal unitPrice;
    private BigDecimal totalPrice;
    private Long warehouseId;
    private String warehouseName;
    private String occupyNo;
}

@Data
public class AllocationRequest {
    private String orderNo;
    private List<Item> items;
    private Address address;

    @Data
    public static class Item {
        private Long orderItemId;
        private String skuCode;
        private Integer quantity;
    }

    @Data
    public static class Address {
        private String province;
        private String city;
        private BigDecimal latitude;
        private BigDecimal longitude;
    }
}

@Data
public class AllocationResult {
    private String orderNo;
    private List<Allocation> allocations;
    private boolean needSplit;
    private List<Group> splitGroups;

    @Data
    public static class Allocation {
        private Long orderItemId;
        private String skuCode;
        private Long warehouseId;
        private String warehouseName;
        private Integer quantity;
        private Integer score;
    }

    @Data
    public static class Group {
        private Long warehouseId;
        private String warehouseName;
        private List<Allocation> items;
    }
}

@Data
public class PreOccupyRequest {
    private String orderNo;
    private Long orderItemId;
    private Long warehouseId;
    private String skuCode;
    private Integer quantity;
}

@Data
public class DeductRequest {
    private String orderNo;
    private List<Item> items;

    @Data
    public static class Item {
        private Long orderItemId;
        private Long warehouseId;
        private String skuCode;
        private Integer quantity;
    }
}

@Data
public class ReleaseRequest {
    private String orderNo;
    private String reason;
}

@Data
public class TransferRequest {
    private Long fromWarehouseId;
    private Long toWarehouseId;
    private String skuCode;
    private Integer quantity;
}

@Data
public class InventoryDTO {
    private Long id;
    private Long warehouseId;
    private String skuCode;
    private String skuName;
    private Integer availableStock;
    private Integer reservedStock;
    private Integer totalStock;
    private Integer lockedStock;
    private Integer safeStock;
}

@Data
public class InventorySummaryDTO {
    private Long totalSku;
    private Long totalStock;
    private Long reservedStock;
    private Long lowStockCount;
}

@Data
public class WarehouseDTO {
    private Long id;
    private String name;
    private String code;
    private String province;
    private String city;
    private String address;
    private BigDecimal latitude;
    private BigDecimal longitude;
    private Integer capacity;
    private Integer usedCapacity;
    private Integer status;
    private Integer priority;
}

@Data
public class WarehouseCapacityDTO {
    private Long warehouseId;
    private String warehouseName;
    private Integer totalCapacity;
    private Integer usedCapacity;
    private String capacityRatio;
    private Long totalSku;
    private Long totalStock;
    private Long reservedStock;
}

@Data
public class OrderStatisticsDTO {
    private long totalOrders;
    private long pendingCount;
    private long allocatedCount;
    private long shippingCount;
    private long completedCount;
    private long exceptionCount;
}

@Data
public class OrderCreatedEvent {
    private String orderNo;
    private Long userId;
    private LocalDateTime createTime;
}

@Data
public class CancelOrderRequest {
    private String reason;
    private String remark;
}

@Data
public class HandleExceptionRequest {
    private String action;
    private String remark;
}
