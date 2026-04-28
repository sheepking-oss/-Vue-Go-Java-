import request from '@/utils/request'

export function getWarehouseList(params) {
  return request({
    url: '/api/warehouse/warehouses',
    method: 'get',
    params
  })
}

export function getWarehouseDetail(warehouseId) {
  return request({
    url: `/api/warehouse/warehouses/${warehouseId}`,
    method: 'get'
  })
}

export function allocateWarehouse(data) {
  return request({
    url: '/api/warehouse/allocate',
    method: 'post',
    data
  })
}

export function getWaitingAllocationOrders(params) {
  return request({
    url: '/api/warehouse/waiting-orders',
    method: 'get',
    params
  })
}

export function getWarehouseCapacity(warehouseId) {
  return request({
    url: `/api/warehouse/warehouses/${warehouseId}/capacity`,
    method: 'get'
  })
}

export function routeOrder(data) {
  return request({
    url: '/api/warehouse/route',
    method: 'post',
    data
  })
}
