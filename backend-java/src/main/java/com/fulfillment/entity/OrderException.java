package com.fulfillment.entity;

import jakarta.persistence.*;
import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "order_exceptions", indexes = {
    @Index(name = "idx_order_no", columnList = "orderNo"),
    @Index(name = "idx_status", columnList = "status"),
    @Index(name = "idx_type", columnList = "type"),
    @Index(name = "idx_create_time", columnList = "createTime")
})
public class OrderException {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 50)
    private String exceptionNo;

    @Column(nullable = false, length = 50)
    private String orderNo;

    @Column(nullable = false, length = 50)
    private String type;

    @Column(nullable = false, length = 20)
    private String status;

    @Column(length = 20)
    private String severity;

    @Column(nullable = false, length = 500)
    private String description;

    @Column(length = 1000)
    private String detail;

    private Long handlerId;

    @Column(length = 50)
    private String handler;

    @Column(length = 500)
    private String handleRemark;

    private LocalDateTime handleTime;

    @Version
    private Long version;

    @CreationTimestamp
    @Column(updatable = false)
    private LocalDateTime createTime;

    @UpdateTimestamp
    private LocalDateTime updateTime;
}
