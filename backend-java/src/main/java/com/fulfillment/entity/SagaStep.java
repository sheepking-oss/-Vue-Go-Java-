package com.fulfillment.entity;

import jakarta.persistence.*;
import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "saga_steps", indexes = {
    @Index(name = "idx_saga_transaction_id", columnList = "saga_transaction_id"),
    @Index(name = "idx_status", columnList = "status")
})
public class SagaStep {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "saga_transaction_id", nullable = false)
    private SagaTransaction sagaTransaction;

    @Column(nullable = false)
    private Integer stepOrder;

    @Column(nullable = false, length = 100)
    private String stepName;

    @Column(nullable = false, length = 20)
    private String status;

    @Column(columnDefinition = "TEXT")
    private String requestData;

    @Column(columnDefinition = "TEXT")
    private String responseData;

    @Column(columnDefinition = "TEXT")
    private String compensationData;

    @Column(length = 500)
    private String errorMessage;

    private Integer retryCount = 0;

    private LocalDateTime executeTime;

    private LocalDateTime compensationTime;

    @CreationTimestamp
    @Column(updatable = false)
    private LocalDateTime createTime;

    @UpdateTimestamp
    private LocalDateTime updateTime;
}
