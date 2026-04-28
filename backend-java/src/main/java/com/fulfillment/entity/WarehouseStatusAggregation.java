package com.fulfillment.entity;

import jakarta.persistence.*;
import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

@Data
@Entity
@Table(name = "warehouse_status_aggregations", indexes = {
    @Index(name = "idx_warehouse_agg_parent", columnList = "parentOrderNo"),
    @Index(name = "idx_warehouse_agg_warehouse", columnList = "warehouseId"),
    @Index(name = "idx_warehouse_agg_status", columnList = "aggregatedStatus")
})
public class WarehouseStatusAggregation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 50)
    private String parentOrderNo;

    @Column(nullable = false)
    private Long warehouseId;

    @Column(length = 100)
    private String warehouseName;

    @Column(nullable = false, length = 20)
    private String aggregatedStatus;

    @Column(nullable = false)
    private Integer totalOrders = 0;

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
    private Double completionRate = 0.0;

    @Column(nullable = false, precision = 5, scale = 2)
    private Double progressRate = 0.0;

    @Column(nullable = false, length = 20)
    private String fulfillmentPriority;

    @Column(nullable = false)
    private Integer sortOrder = 0;

    @Column(columnDefinition = "TEXT")
    private String childOrderNosJson;

    @Column(columnDefinition = "TEXT")
    private String metadataJson;

    @Column(nullable = false)
    private Boolean isActive = true;

    @CreationTimestamp
    @Column(updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    private LocalDateTime updatedAt;

    public void setChildOrderNos(java.util.List<String> orderNos) {
        try {
            if (orderNos != null) {
                this.childOrderNosJson = new com.fasterxml.jackson.databind.ObjectMapper()
                    .writeValueAsString(orderNos);
            }
        } catch (Exception e) {
            this.childOrderNosJson = "[]";
        }
    }

    @SuppressWarnings("unchecked")
    public java.util.List<String> getChildOrderNos() {
        if (this.childOrderNosJson == null || this.childOrderNosJson.isEmpty()) {
            return new java.util.ArrayList<>();
        }
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue(this.childOrderNosJson, java.util.List.class);
        } catch (Exception e) {
            return new java.util.ArrayList<>();
        }
    }

    public void setMetadata(Map<String, Object> metadata) {
        try {
            if (metadata != null) {
                this.metadataJson = new com.fasterxml.jackson.databind.ObjectMapper()
                    .writeValueAsString(metadata);
            }
        } catch (Exception e) {
            this.metadataJson = "{}";
        }
    }

    public Map<String, Object> getMetadata() {
        if (this.metadataJson == null || this.metadataJson.isEmpty()) {
            return new HashMap<>();
        }
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue(this.metadataJson, java.util.Map.class);
        } catch (Exception e) {
            return new HashMap<>();
        }
    }

    public void recalculateRates() {
        if (this.totalOrders > 0) {
            this.completionRate = (double) this.completedCount / this.totalOrders * 100;
            int progressed = this.allocatedCount + this.shippingCount + this.completedCount;
            this.progressRate = (double) progressed / this.totalOrders * 100;
        } else {
            this.completionRate = 0.0;
            this.progressRate = 0.0;
        }
    }

    public static final class FulfillmentPriority {
        public static final String HIGH = "HIGH";
        public static final String MEDIUM = "MEDIUM";
        public static final String LOW = "LOW";
    }
}
