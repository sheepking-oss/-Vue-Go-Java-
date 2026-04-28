package com.fulfillment.controller;

import com.fulfillment.dto.ApiResponse;
import com.fulfillment.dto.HandleExceptionRequest;
import com.fulfillment.dto.PageResponse;
import com.fulfillment.entity.OrderException;
import com.fulfillment.service.ExceptionService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class ExceptionController {

    private final ExceptionService exceptionService;

    @GetMapping("/exception-orders")
    public ResponseEntity<ApiResponse<PageResponse<OrderException>>> getExceptionOrders(
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "10") int pageSize,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String type) {
        Page<OrderException> exceptionPage = exceptionService.getExceptionList(pageNum, pageSize, status, type);
        
        PageResponse<OrderException> response = new PageResponse<>();
        response.setList(exceptionPage.getContent());
        response.setTotal(exceptionPage.getTotalElements());
        response.setPageNum(pageNum);
        response.setPageSize(pageSize);
        
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/exceptions/{id}")
    public ResponseEntity<ApiResponse<OrderException>> getException(@PathVariable Long id) {
        OrderException exception = exceptionService.getExceptionById(id);
        if (exception == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(ApiResponse.success(exception));
    }

    @GetMapping("/exceptions/order/{orderNo}")
    public ResponseEntity<ApiResponse<List<OrderException>>> getExceptionsByOrderNo(@PathVariable String orderNo) {
        List<OrderException> exceptions = exceptionService.getExceptionsByOrderNo(orderNo);
        return ResponseEntity.ok(ApiResponse.success(exceptions));
    }

    @PostMapping("/exceptions/{id}/handle")
    public ResponseEntity<ApiResponse<Void>> handleException(
            @PathVariable Long id,
            @RequestBody HandleExceptionRequest request) {
        exceptionService.handleException(id, "SYSTEM", request.getRemark());
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/exceptions/{id}/escalate")
    public ResponseEntity<ApiResponse<Void>> escalateException(@PathVariable Long id) {
        exceptionService.escalateException(id);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @GetMapping("/exception-stats")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getExceptionStats() {
        Map<String, Object> stats = new HashMap<>();
        stats.put("pendingCount", exceptionService.countPendingExceptions());
        stats.put("todayCount", exceptionService.countTodayExceptions());
        return ResponseEntity.ok(ApiResponse.success(stats));
    }

    @GetMapping("/exception-types")
    public ResponseEntity<ApiResponse<List<Map<String, String>>>> getExceptionTypes() {
        List<Map<String, String>> types = List.of(
                Map.of("code", "INVENTORY_SHORTAGE", "name", "库存不足"),
                Map.of("code", "WAREHOUSE_EXCEPTION", "name", "仓库异常"),
                Map.of("code", "SPLIT_FAILED", "name", "拆单失败"),
                Map.of("code", "SHIP_FAILED", "name", "发货失败"),
                Map.of("code", "CANCEL_ROLLBACK_FAILED", "name", "取消回滚失败")
        );
        return ResponseEntity.ok(ApiResponse.success(types));
    }
}
