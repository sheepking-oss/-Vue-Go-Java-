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
@Table(name = "status_transition_rules", indexes = {
    @Index(name = "idx_rule_from_status", columnList = "fromStatus"),
    @Index(name = "idx_rule_to_status", columnList = "toStatus"),
    @Index(name = "idx_rule_priority", columnList = "priority"),
    @Index(name = "idx_rule_active", columnList = "isActive")
})
public class StatusTransitionRule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String ruleName;

    @Column(nullable = false, length = 50)
    private String ruleType;

    @Column(length = 20)
    private String fromStatus;

    @Column(length = 20)
    private String toStatus;

    @Column(nullable = false)
    private Integer priority = 50;

    @Column(nullable = false, length = 20)
    private String ruleCondition;

    @Column(columnDefinition = "TEXT")
    private String conditionExpression;

    @Column(nullable = false, length = 50)
    private String actionType;

    @Column(columnDefinition = "TEXT")
    private String actionParamsJson;

    @Column(nullable = false)
    private Boolean isActive = true;

    @Column(columnDefinition = "TEXT")
    private String description;

    @CreationTimestamp
    @Column(updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    private LocalDateTime updatedAt;

    public void setActionParams(Map<String, Object> params) {
        try {
            if (params != null) {
                this.actionParamsJson = new com.fasterxml.jackson.databind.ObjectMapper()
                    .writeValueAsString(params);
            }
        } catch (Exception e) {
            this.actionParamsJson = "{}";
        }
    }

    public Map<String, Object> getActionParams() {
        if (this.actionParamsJson == null || this.actionParamsJson.isEmpty()) {
            return new HashMap<>();
        }
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue(this.actionParamsJson, java.util.Map.class);
        } catch (Exception e) {
            return new HashMap<>();
        }
    }

    public static final class RuleType {
        public static final String CHILD_TO_PARENT = "CHILD_TO_PARENT";
        public static final String PARENT_TO_CHILD = "PARENT_TO_CHILD";
        public static final String SIBLING_TO_SIBLING = "SIBLING_TO_SIBLING";
        public static final String AFTER_SALES_LINKAGE = "AFTER_SALES_LINKAGE";
        public static final String AGGREGATION_LOGIC = "AGGREGATION_LOGIC";
    }

    public static final class RuleCondition {
        public static final String ALL_CHILDREN_COMPLETED = "ALL_CHILDREN_COMPLETED";
        public static final String ALL_CHILDREN_CANCELLED = "ALL_CHILDREN_CANCELLED";
        public static final String ANY_CHILD_EXCEPTION = "ANY_CHILD_EXCEPTION";
        public static final String ANY_CHILD_SHIPPING = "ANY_CHILD_SHIPPING";
        public static final String ANY_CHILD_COMPLETED = "ANY_CHILD_COMPLETED";
        public static final String MIXED_STATUS = "MIXED_STATUS";
        public static final String PERCENTAGE_THRESHOLD = "PERCENTAGE_THRESHOLD";
        public static final String WAREHOUSE_BASED = "WAREHOUSE_BASED";
        public static final String CUSTOM_EXPRESSION = "CUSTOM_EXPRESSION";
    }

    public static final class ActionType {
        public static final String UPDATE_PARENT_STATUS = "UPDATE_PARENT_STATUS";
        public static final String UPDATE_ALL_CHILDREN = "UPDATE_ALL_CHILDREN";
        public static final String UPDATE_SPECIFIC_CHILDREN = "UPDATE_SPECIFIC_CHILDREN";
        public static final String TRIGGER_AGGREGATION = "TRIGGER_AGGREGATION";
        public static final String SEND_NOTIFICATION = "SEND_NOTIFICATION";
        public static final String CREATE_EXCEPTION = "CREATE_EXCEPTION";
        public static final String TRIGGER_AFTER_SALES = "TRIGGER_AFTER_SALES";
        public static final String CUSTOM_ACTION = "CUSTOM_ACTION";
    }
}
