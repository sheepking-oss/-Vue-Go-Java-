package com.fulfillment.repository;

import com.fulfillment.entity.SagaTransaction;
import com.fulfillment.enums.SagaStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface SagaTransactionRepository extends JpaRepository<SagaTransaction, Long> {

    Optional<SagaTransaction> findByTransactionId(String transactionId);

    List<SagaTransaction> findByStatus(String status);

    @Query("SELECT s FROM SagaTransaction s WHERE s.status IN :statuses AND s.expireTime < :now")
    List<SagaTransaction> findExpiredTransactions(@Param("statuses") List<String> statuses, @Param("now") LocalDateTime now);

    @Query("SELECT s FROM SagaTransaction s WHERE s.status = :status AND s.createTime < :before")
    List<SagaTransaction> findByStatusAndCreateTimeBefore(@Param("status") String status, @Param("before") LocalDateTime before);

    List<SagaTransaction> findByOrderNo(String orderNo);

    boolean existsByTransactionId(String transactionId);
}
