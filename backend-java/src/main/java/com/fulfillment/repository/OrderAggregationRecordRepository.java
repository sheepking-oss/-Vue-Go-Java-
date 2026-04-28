package com.fulfillment.repository;

import com.fulfillment.entity.OrderAggregationRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface OrderAggregationRecordRepository extends JpaRepository<OrderAggregationRecord, Long> {

    Optional<OrderAggregationRecord> findByParentOrderNo(String parentOrderNo);

    @Query("SELECT a FROM OrderAggregationRecord a WHERE a.overallStatus = :status ORDER BY a.updatedAt DESC")
    List<OrderAggregationRecord> findByStatus(@Param("status") String status);

    @Query("SELECT a FROM OrderAggregationRecord a WHERE a.exceptionCount > 0 ORDER BY a.updatedAt DESC")
    List<OrderAggregationRecord> findWithExceptions();

    @Query("SELECT a FROM OrderAggregationRecord a WHERE a.needsAttention = true ORDER BY a.updatedAt DESC")
    List<OrderAggregationRecord> findNeedingAttention();

    @Query("SELECT a FROM OrderAggregationRecord a WHERE a.updatedAt >= :since ORDER BY a.updatedAt DESC")
    List<OrderAggregationRecord> findRecentAggregations(@Param("since") LocalDateTime since);

    @Query("SELECT COUNT(a) FROM OrderAggregationRecord a WHERE a.overallStatus = :status")
    long countByStatus(@Param("status") String status);

    @Query("SELECT COUNT(a) FROM OrderAggregationRecord a WHERE a.exceptionCount > 0")
    long countWithExceptions();

    void deleteByParentOrderNo(String parentOrderNo);
}
