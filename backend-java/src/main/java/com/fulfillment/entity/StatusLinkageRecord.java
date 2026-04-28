package com.fulfillment.entity;

import jakarta.persistence.*;
import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

@Data
@Entity
@Table(name = "status_linkage_records", indexes = {
    @Index(name = "idx_linkage_parent", columnList = "parentOrderNo"),
    @Index(name = "idx_linkage_source", columnList = "sourceOrderNo"),
    @Index(name = "idx_linkage_target", columnList = "targetOrderNo"),
    @Index(name = "idx_linkage_created", columnList = "createdAt")
})
public class StatusLinkageRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 50)
    private String parentOrderNo;

    @Column(nullable = false, length = 50)
    private String sourceOrderNo;

    @Column(nullable = false, length = 20)
    private String sourceFromStatus;

    @Column(nullable = false, length = 20)
    private String sourceToStatus;

    @Column(nullable = false, length = 50)
    private String targetOrderNo;

    @Column(length = 20)
    private String targetFromStatus;

    @Column(length = 20)
    private String targetToStatus;

    @Column(nullable = false, length = 50)
    private String linkageType;

    @Column(nullable = false, length = 100)
    private String triggerRule;

    @Column(nullable = false)
    private Long warehouseId = 0L;

    @Column(length = 100)
    private String warehouseName;

    @Column(length = 500)
    private String reason;

    @Column(columnDefinition = "TEXT")
    private String contextJson;

    @Column(nullable = false)
    private Boolean executed = false;

    @Column(nullable = false)
    private Boolean success = false;

    @Column(length = 500)
    private String errorMessage;

    @Column
    private LocalDateTime executedAt;

    @CreationTimestamp
    @Column(updatable = false)
    private LocalDateTime createdAt;

    public void setContext(Map<String, Object> context) {
        try {
            if (context != null) {
                this.contextJson = new com.fasterxml.jackson.databind.ObjectMapper()
                    .writeValueAsString(context);
            }
        } catch (Exception e) {
            this.contextJson = "{}";
        }
    }

    public Map<String, Object> getContext() {
        if (this.contextJson == null || this.contextJson.isEmpty()) {
            return new HashMap<>();
        }
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue(this.contextJson, java.util.Map.class);
        } catch (Exception e) {
            return new HashMap<>();
        }
    }

    public static final class LinkageType {
        public static final String CHILD_TO_PARENT = "CHILD_TO_PARENT";
        public static final String PARENT_TO_CHILD = "PARENT_TO_CHILD";
        public static final String SIBLING_TO_SIBLING = "SIBLING_TO_SIBLING";
        public static final String WAREHOUSE_GROUP = "WAREHOUSE_GROUP";
        public static final String AFTER_SALES_LINKAGE = "AFTER_SALES_LINKAGE";
        public static final String AGGREGATION_RESULT = "AGGREGATION_RESULT";
    }
}
