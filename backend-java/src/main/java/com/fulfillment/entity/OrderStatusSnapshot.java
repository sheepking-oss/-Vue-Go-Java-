package com.fulfillment.entity;

import jakarta.persistence.*;
import lombok.Data;
import lombok.Builder;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

@Data
@Entity
@Table(name = "order_status_snapshots", indexes = {
    @Index(name = "idx_snapshot_order_no", columnList = "orderNo"),
    @Index(name = "idx_snapshot_parent_no", columnList = "parentOrderNo"),
    @Index(name = "idx_snapshot_created", columnList = "createdAt")
})
public class OrderStatusSnapshot {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 50)
    private String orderNo;

    @Column(length = 50)
    private String parentOrderNo;

    @Column(nullable = false, length = 50)
    private String snapshotType;

    @Column(nullable = false, length = 20)
    private String fromStatus;

    @Column(nullable = false, length = 20)
    private String toStatus;

    @Column(nullable = false, length = 20)
    private String triggerSource;

    @Column(nullable = false)
    private Long warehouseId = 0L;

    @Column(length = 100)
    private String warehouseName;

    @Column(length = 50)
    private String triggerOrderNo;

    @Column(length = 20)
    private String triggerEventType;

    @Column(length = 500)
    private String reason;

    @Column(length = 100)
    private String operator;

    @Column(length = 20)
    private String operatorType;

    @Column(columnDefinition = "TEXT")
    private String snapshotData;

    @Column(columnDefinition = "TEXT")
    private String metadataJson;

    @CreationTimestamp
    @Column(updatable = false)
    private LocalDateTime createdAt;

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

    public void setSnapshotDataMap(Map<String, Object> data) {
        try {
            if (data != null) {
                this.snapshotData = new com.fasterxml.jackson.databind.ObjectMapper()
                    .writeValueAsString(data);
            }
        } catch (Exception e) {
            this.snapshotData = "{}";
        }
    }

    public Map<String, Object> getSnapshotDataMap() {
        if (this.snapshotData == null || this.snapshotData.isEmpty()) {
            return new HashMap<>();
        }
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue(this.snapshotData, java.util.Map.class);
        } catch (Exception e) {
            return new HashMap<>();
        }
    }

    public static final class SnapshotType {
        public static final String CHILD_STATUS_CHANGE = "CHILD_STATUS_CHANGE";
        public static final String PARENT_STATUS_CHANGE = "PARENT_STATUS_CHANGE";
        public static final String AGGREGATION_TRIGGER = "AGGREGATION_TRIGGER";
        public static final String LINKAGE_TRIGGER = "LINKAGE_TRIGGER";
        public static final String AFTER_SALES_SYNC = "AFTER_SALES_SYNC";
        public static final String MANUAL_CORRECTION = "MANUAL_CORRECTION";
    }

    public static final class TriggerSource {
        public static final String SYSTEM = "SYSTEM";
        public static final String USER = "USER";
        public static final String WAREHOUSE = "WAREHOUSE";
        public static final String AFTER_SALES = "AFTER_SALES";
        public static final String AGGREGATION = "AGGREGATION";
        public static final String LINKAGE = "LINKAGE";
        public static final String MANUAL = "MANUAL";
    }
}
