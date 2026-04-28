package com.fulfillment.client;

import com.fulfillment.dto.*;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@FeignClient(name = "warehouse-service", url = "${warehouse.service.url:http://localhost:8082}")
public interface WarehouseServiceClient {

    @PostMapping("/api/warehouse/allocate")
    ApiResponse<AllocationResult> allocate(@RequestBody AllocationRequest request);

    @GetMapping("/api/warehouse/warehouses")
    ApiResponse<PageResponse<WarehouseDTO>> getWarehouses(
            @RequestParam("pageNum") int pageNum,
            @RequestParam("pageSize") int pageSize);

    @GetMapping("/api/warehouse/warehouses/{id}")
    ApiResponse<WarehouseDTO> getWarehouseById(@PathVariable("id") Long id);

    @GetMapping("/api/warehouse/warehouses/{id}/capacity")
    ApiResponse<WarehouseCapacityDTO> getWarehouseCapacity(@PathVariable("id") Long id);
}
