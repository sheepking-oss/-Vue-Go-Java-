package com.fulfillment.repository;

import com.fulfillment.entity.OrderStatusSnapshot;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface OrderStatusSnapshotRepository extends JpaRepository<OrderStatusSnapshot, Long> {

    List<OrderStatusSnapshot> findByOrderNoOrderByCreatedAtDesc(String orderNo);

    List<OrderStatusSnapshot> findByParentOrderNoOrderByCreatedAtDesc(String parentOrderNo);

    @Query("SELECT s FROM OrderStatusSnapshot s WHERE s.orderNo = :orderNo AND s.snapshotType = :snapshotType ORDER BY s.createdAt DESC")
    List<OrderStatusSnapshot> findByOrderNoAndType(@Param("orderNo") String orderNo, @Param("snapshotType") String snapshotType);

    @Query("SELECT s FROM OrderStatusSnapshot s WHERE s.parentOrderNo = :parentOrderNo AND s.triggerOrderNo = :triggerOrderNo ORDER BY s.createdAt DESC")
    List<OrderStatusSnapshot> findByParentAndTrigger(
        @Param("parentOrderNo") String parentOrderNo,
        @Param("triggerOrderNo") String triggerOrderNo
    );

    @Query("SELECT s FROM OrderStatusSnapshot s WHERE s.createdAt BETWEEN :startTime AND :endTime ORDER BY s.createdAt DESC")
    List<OrderStatusSnapshot> findByTimeRange(@Param("startTime") LocalDateTime startTime, @Param("endTime") LocalDateTime endTime);

    @Query("SELECT s FROM OrderStatusSnapshot s WHERE s.triggerSource = :triggerSource AND s.createdAt >= :since ORDER BY s.createdAt DESC")
    List<OrderStatusSnapshot> findByTriggerSourceSince(@Param("triggerSource") String triggerSource, @Param("since") LocalDateTime since);

    Optional<OrderStatusSnapshot> findFirstByOrderNoAndFromStatusAndToStatusOrderByCreatedAtDesc(
        String orderNo, String fromStatus, String toStatus
    );

    List<OrderStatusSnapshot> findTop100ByOrderByCreatedAtDesc();
}
