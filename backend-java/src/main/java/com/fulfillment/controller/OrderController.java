package com.fulfillment.controller;

import com.fulfillment.dto.*;
import com.fulfillment.entity.OrderStatusHistory;
import com.fulfillment.service.OrderService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderController {

    private final OrderService orderService;

    @PostMapping
    public ResponseEntity<ApiResponse<OrderDTO>> createOrder(@Valid @RequestBody CreateOrderRequest request) {
        OrderDTO order = orderService.createOrderWithSaga(request);
        return ResponseEntity.ok(ApiResponse.success(order));
    }

    @GetMapping("/{orderNo}")
    public ResponseEntity<ApiResponse<OrderDTO>> getOrder(@PathVariable String orderNo) {
        OrderDTO order = orderService.getOrderByNo(orderNo);
        return ResponseEntity.ok(ApiResponse.success(order));
    }

    @GetMapping
    public ResponseEntity<ApiResponse<PageResponse<OrderDTO>>> getOrderList(
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "10") int pageSize,
            @RequestParam(required = false) String status) {
        Page<OrderDTO> orderPage = orderService.getOrderList(pageNum, pageSize, status);
        
        PageResponse<OrderDTO> response = new PageResponse<>();
        response.setList(orderPage.getContent());
        response.setTotal(orderPage.getTotalElements());
        response.setPageNum(pageNum);
        response.setPageSize(pageSize);
        
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/{orderNo}/status-history")
    public ResponseEntity<ApiResponse<List<OrderStatusHistory>>> getStatusHistory(@PathVariable String orderNo) {
        List<OrderStatusHistory> history = orderService.getOrderStatusHistory(orderNo);
        return ResponseEntity.ok(ApiResponse.success(history));
    }

    @PostMapping("/{orderNo}/cancel")
    public ResponseEntity<ApiResponse<Void>> cancelOrder(
            @PathVariable String orderNo,
            @RequestBody CancelOrderRequest request) {
        orderService.cancelOrder(orderNo, request.getReason(), request.getRemark());
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @GetMapping("/statistics")
    public ResponseEntity<ApiResponse<OrderStatisticsDTO>> getStatistics() {
        OrderStatisticsDTO stats = orderService.getStatistics();
        return ResponseEntity.ok(ApiResponse.success(stats));
    }
}
