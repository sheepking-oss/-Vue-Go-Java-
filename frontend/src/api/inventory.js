import request from '@/utils/request'

export function getInventoryList(params) {
  return request({
    url: '/api/inventory/inventories',
    method: 'get',
    params
  })
}

export function getWarehouseInventory(warehouseId, params) {
  return request({
    url: `/api/inventory/warehouses/${warehouseId}/inventories`,
    method: 'get',
    params
  })
}

export function getInventoryLog(params) {
  return request({
    url: '/api/inventory/logs',
    method: 'get',
    params
  })
}

export function getInventorySummary() {
  return request({
    url: '/api/inventory/summary',
    method: 'get'
  })
}

export function getInventoryBySku(skuCode) {
  return request({
    url: `/api/inventory/skus/${skuCode}`,
    method: 'get'
  })
}

export function preOccupyInventory(data) {
  return request({
    url: '/api/inventory/pre-occupy',
    method: 'post',
    data
  })
}

export function releaseInventory(data) {
  return request({
    url: '/api/inventory/release',
    method: 'post',
    data
  })
}

export function deductInventory(data) {
  return request({
    url: '/api/inventory/deduct',
    method: 'post',
    data
  })
}
