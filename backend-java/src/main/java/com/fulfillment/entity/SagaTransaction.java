package com.fulfillment.entity;

import jakarta.persistence.*;
import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Data
@Entity
@Table(name = "saga_transactions", indexes = {
    @Index(name = "idx_transaction_id", columnList = "transactionId", unique = true),
    @Index(name = "idx_status", columnList = "status"),
    @Index(name = "idx_create_time", columnList = "createTime")
})
public class SagaTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 50)
    private String transactionId;

    @Column(nullable = false, length = 50)
    private String sagaType;

    @Column(nullable = false, length = 20)
    private String status;

    @Column(length = 50)
    private String orderNo;

    @Column(nullable = false)
    private Integer currentStep;

    @Column(nullable = false)
    private Integer totalSteps;

    @Column(columnDefinition = "TEXT")
    private String context;

    private LocalDateTime expireTime;

    @Column(length = 500)
    private String errorMessage;

    @Version
    private Long version;

    @CreationTimestamp
    @Column(updatable = false)
    private LocalDateTime createTime;

    @UpdateTimestamp
    private LocalDateTime updateTime;

    @OneToMany(mappedBy = "sagaTransaction", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<SagaStep> steps = new ArrayList<>();

    public void addStep(SagaStep step) {
        steps.add(step);
        step.setSagaTransaction(this);
    }
}
