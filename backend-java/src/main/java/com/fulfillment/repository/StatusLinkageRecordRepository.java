package com.fulfillment.repository;

import com.fulfillment.entity.StatusLinkageRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface StatusLinkageRecordRepository extends JpaRepository<StatusLinkageRecord, Long> {

    List<StatusLinkageRecord> findByParentOrderNoOrderByCreatedAtDesc(String parentOrderNo);

    List<StatusLinkageRecord> findBySourceOrderNoOrderByCreatedAtDesc(String sourceOrderNo);

    List<StatusLinkageRecord> findByTargetOrderNoOrderByCreatedAtDesc(String targetOrderNo);

    @Query("SELECT l FROM StatusLinkageRecord l WHERE l.parentOrderNo = :parentOrderNo AND l.linkageType = :linkageType ORDER BY l.createdAt DESC")
    List<StatusLinkageRecord> findByParentAndType(
        @Param("parentOrderNo") String parentOrderNo,
        @Param("linkageType") String linkageType
    );

    @Query("SELECT l FROM StatusLinkageRecord l WHERE l.executed = false ORDER BY l.createdAt ASC")
    List<StatusLinkageRecord> findPendingExecutions();

    @Query("SELECT l FROM StatusLinkageRecord l WHERE l.executed = true AND l.success = false ORDER BY l.createdAt DESC")
    List<StatusLinkageRecord> findFailedExecutions();

    @Query("SELECT l FROM StatusLinkageRecord l WHERE l.createdAt >= :since ORDER BY l.createdAt DESC")
    List<StatusLinkageRecord> findRecentRecords(@Param("since") LocalDateTime since);

    @Query("SELECT COUNT(l) FROM StatusLinkageRecord l WHERE l.parentOrderNo = :parentOrderNo AND l.success = true")
    long countSuccessByParent(@Param("parentOrderNo") String parentOrderNo);

    @Query("SELECT COUNT(l) FROM StatusLinkageRecord l WHERE l.parentOrderNo = :parentOrderNo AND l.success = false")
    long countFailedByParent(@Param("parentOrderNo") String parentOrderNo);
}
