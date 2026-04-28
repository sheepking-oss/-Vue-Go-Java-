package com.fulfillment.repository;

import com.fulfillment.entity.WarehouseStatusAggregation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface WarehouseStatusAggregationRepository extends JpaRepository<WarehouseStatusAggregation, Long> {

    List<WarehouseStatusAggregation> findByParentOrderNoOrderBySortOrderAsc(String parentOrderNo);

    Optional<WarehouseStatusAggregation> findByParentOrderNoAndWarehouseId(String parentOrderNo, Long warehouseId);

    @Query("SELECT w FROM WarehouseStatusAggregation w WHERE w.parentOrderNo = :parentOrderNo AND w.isActive = true ORDER BY w.sortOrder ASC")
    List<WarehouseStatusAggregation> findActiveByParentOrder(@Param("parentOrderNo") String parentOrderNo);

    @Query("SELECT COUNT(DISTINCT w.warehouseId) FROM WarehouseStatusAggregation w WHERE w.parentOrderNo = :parentOrderNo")
    long countWarehouseGroups(@Param("parentOrderNo") String parentOrderNo);

    @Query("SELECT w FROM WarehouseStatusAggregation w WHERE w.aggregatedStatus = :status AND w.isActive = true")
    List<WarehouseStatusAggregation> findByStatus(@Param("status") String status);

    void deleteByParentOrderNo(String parentOrderNo);
}
