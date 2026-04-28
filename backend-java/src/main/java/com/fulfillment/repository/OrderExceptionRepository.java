package com.fulfillment.repository;

import com.fulfillment.entity.OrderException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface OrderExceptionRepository extends JpaRepository<OrderException, Long>, JpaSpecificationExecutor<OrderException> {

    Optional<OrderException> findByExceptionNo(String exceptionNo);

    List<OrderException> findByOrderNo(String orderNo);

    Page<OrderException> findByStatus(String status, Pageable pageable);

    Page<OrderException> findByType(String type, Pageable pageable);

    @Query("SELECT COUNT(e) FROM OrderException e WHERE e.status = :status")
    long countByStatus(@Param("status") String status);

    @Query("SELECT COUNT(e) FROM OrderException e WHERE e.createTime BETWEEN :startTime AND :endTime")
    long countByCreateTimeBetween(@Param("startTime") LocalDateTime startTime, @Param("endTime") LocalDateTime endTime);

    @Query("SELECT e FROM OrderException e WHERE e.status IN :statuses")
    List<OrderException> findByStatusIn(@Param("statuses") List<String> statuses);
}
