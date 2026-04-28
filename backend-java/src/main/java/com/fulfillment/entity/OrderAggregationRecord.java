package com.fulfillment.entity;

import jakarta.persistence.*;
import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Data
@Entity
@Table(name = "order_aggregation_records", indexes = {
    @Index(name = "idx_aggregation_parent", columnList = "parentOrderNo", unique = true),
    @Index(name = "idx_aggregation_status", columnList = "overallStatus"),
    @Index(name = "idx_aggregation_created", columnList = "createdAt")
})
public class OrderAggregationRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 50, unique = true)
    private String parentOrderNo;

    @Column(nullable = false, length = 20)
    private String overallStatus;

    @Column(nullable = false)
    private Integer totalChildren = 0;

    @Column(nullable = false)
    private Integer pendingCount = 0;

    @Column(nullable = false)
    private Integer allocatedCount = 0;

    @Column(nullable = false)
    private Integer shippingCount = 0;

    @Column(nullable = false)
    private Integer completedCount = 0;

    @Column(nullable = false)
    private Integer cancelledCount = 0;

    @Column(nullable = false)
    private Integer exceptionCount = 0;

    @Column(nullable = false, precision = 5, scale = 2)
    private Double overallCompletionRate = 0.0;

    @Column(nullable = false, precision = 5, scale = 2)
    private Double overallProgressRate = 0.0;

    @Column(nullable = false, length = 20)
    private String aggregationType;

    @Column(nullable = false, length = 100)
    private String aggregationRule;

    @Column(nullable = false)
    private Integer warehouseGroups = 0;

    @Column(length = 500)
    private String statusSummary;

    @Column(length = 20)
    private String primaryWarehouseStatus;

    @Column(columnDefinition = "TEXT")
    private String detailJson;

    @Column(columnDefinition = "TEXT")
    private String frontendDisplayJson;

    @Column(nullable = false)
    private Long lastTriggerChildId = 0L;

    @Column(length = 50)
    private String lastTriggerChildNo;

    @Column(length = 20)
    private String lastTriggerEvent;

    @Column(nullable = false)
    private Boolean needsAttention = false;

    @Column(length = 500)
    private String attentionReason;

    @Column(nullable = false)
    private Integer version = 0;

    @CreationTimestamp
    @Column(updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    private LocalDateTime updatedAt;

    @Column
    private LocalDateTime lastAggregatedAt;

    public void recalculateRates() {
        if (this.totalChildren > 0) {
            this.overallCompletionRate = (double) this.completedCount / this.totalChildren * 100;
            int progressed = this.allocatedCount + this.shippingCount + this.completedCount;
            this.overallProgressRate = (double) progressed / this.totalChildren * 100;
        } else {
            this.overallCompletionRate = 0.0;
            this.overallProgressRate = 0.0;
        }
    }

    public void buildStatusSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append("共").append(this.totalChildren).append("个子单: ");
        
        List<String> parts = new ArrayList<>();
        if (this.pendingCount > 0) parts.add("待处理" + this.pendingCount);
        if (this.allocatedCount > 0) parts.add("已分配" + this.allocatedCount);
        if (this.shippingCount > 0) parts.add("发货中" + this.shippingCount);
        if (this.completedCount > 0) parts.add("已完成" + this.completedCount);
        if (this.cancelledCount > 0) parts.add("已取消" + this.cancelledCount);
        if (this.exceptionCount > 0) parts.add("异常" + this.exceptionCount);
        
        sb.append(String.join("，", parts));
        this.statusSummary = sb.toString();
    }

    public void setDetail(Map<String, Object> detail) {
        try {
            if (detail != null) {
                this.detailJson = new com.fasterxml.jackson.databind.ObjectMapper()
                    .writeValueAsString(detail);
            }
        } catch (Exception e) {
            this.detailJson = "{}";
        }
    }

    public Map<String, Object> getDetail() {
        if (this.detailJson == null || this.detailJson.isEmpty()) {
            return new HashMap<>();
        }
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue(this.detailJson, java.util.Map.class);
        } catch (Exception e) {
            return new HashMap<>();
        }
    }

    public void setFrontendDisplay(Map<String, Object> display) {
        try {
            if (display != null) {
                this.frontendDisplayJson = new com.fasterxml.jackson.databind.ObjectMapper()
                    .writeValueAsString(display);
            }
        } catch (Exception e) {
            this.frontendDisplayJson = "{}";
        }
    }

    public Map<String, Object> getFrontendDisplay() {
        if (this.frontendDisplayJson == null || this.frontendDisplayJson.isEmpty()) {
            return new HashMap<>();
        }
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue(this.frontendDisplayJson, java.util.Map.class);
        } catch (Exception e) {
            return new HashMap<>();
        }
    }

    public static final class AggregationType {
        public static final String AUTO = "AUTO";
        public static final String WAREHOUSE_FIRST = "WAREHOUSE_FIRST";
        public static final String STATUS_FIRST = "STATUS_FIRST";
        public static final String PRIORITY_FIRST = "PRIORITY_FIRST";
        public static final String CUSTOM = "CUSTOM";
    }

    public static final class AggregationRule {
        public static final String STRICT_ALL = "STRICT_ALL";
        public static final String MAJORITY = "MAJORITY";
        public static final String ANY_PROGRESS = "ANY_PROGRESS";
        public static final String EXCEPTION_FIRST = "EXCEPTION_FIRST";
        public static final String COMPLETION_FIRST = "COMPLETION_FIRST";
        public static final String WAREHOUSE_PRIORITY = "WAREHOUSE_PRIORITY";
    }
}
