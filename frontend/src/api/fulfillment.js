import request from '@/utils/request'

export function getFulfillmentList(params) {
  return request({
    url: '/api/order/fulfillments',
    method: 'get',
    params
  })
}

export function getFulfillmentStats(params) {
  return request({
    url: '/api/order/fulfillment-stats',
    method: 'get',
    params
  })
}

export function getExceptionOrders(params) {
  return request({
    url: '/api/order/exception-orders',
    method: 'get',
    params
  })
}

export function handleException(exceptionId, data) {
  return request({
    url: `/api/order/exceptions/${exceptionId}/handle`,
    method: 'post',
    data
  })
}

export function getExceptionTypes() {
  return request({
    url: '/api/order/exception-types',
    method: 'get'
  })
}

export function shipOrder(orderId, data) {
  return request({
    url: `/api/order/orders/${orderId}/ship`,
    method: 'post',
    data
  })
}

export function getShipmentTracking(shipmentId) {
  return request({
    url: `/api/order/shipments/${shipmentId}/tracking`,
    method: 'get'
  })
}
