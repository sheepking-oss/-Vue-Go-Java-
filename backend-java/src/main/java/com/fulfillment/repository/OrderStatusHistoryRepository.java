package com.fulfillment.repository;

import com.fulfillment.entity.OrderStatusHistory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface OrderStatusHistoryRepository extends JpaRepository<OrderStatusHistory, Long> {

    List<OrderStatusHistory> findByOrderIdOrderByCreateTimeAsc(Long orderId);

    List<OrderStatusHistory> findByOrderNoOrderByCreateTimeAsc(String orderNo);

    @Query("SELECT h FROM OrderStatusHistory h WHERE h.orderNo = :orderNo ORDER BY h.createTime DESC")
    List<OrderStatusHistory> findByOrderNoOrderByCreateTimeDesc(@Param("orderNo") String orderNo);
}
