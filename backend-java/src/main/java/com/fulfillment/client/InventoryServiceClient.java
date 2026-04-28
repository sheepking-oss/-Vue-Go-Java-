package com.fulfillment.client;

import com.fulfillment.dto.*;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@FeignClient(name = "inventory-service", url = "${inventory.service.url:http://localhost:8082}")
public interface InventoryServiceClient {

    @PostMapping("/api/inventory/pre-occupy")
    ApiResponse<Void> preOccupy(@RequestBody PreOccupyRequest request);

    @PostMapping("/api/inventory/batch-pre-occupy")
    ApiResponse<Void> batchPreOccupy(@RequestBody List<PreOccupyRequest> requests);

    @PostMapping("/api/inventory/deduct")
    ApiResponse<Void> deduct(@RequestBody DeductRequest request);

    @PostMapping("/api/inventory/release")
    ApiResponse<Void> release(@RequestBody ReleaseRequest request);

    @PostMapping("/api/inventory/transfer")
    ApiResponse<Void> transfer(@RequestBody TransferRequest request);

    @GetMapping("/api/inventory/inventories")
    ApiResponse<PageResponse<InventoryDTO>> getInventories(
            @RequestParam("pageNum") int pageNum,
            @RequestParam("pageSize") int pageSize,
            @RequestParam(value = "warehouseId", required = false) Long warehouseId);

    @GetMapping("/api/inventory/summary")
    ApiResponse<InventorySummaryDTO> getSummary();
}
