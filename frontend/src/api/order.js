import request from '@/utils/request'

export function getOrderList(params) {
  return request({
    url: '/api/order/orders',
    method: 'get',
    params
  })
}

export function getOrderDetail(orderId) {
  return request({
    url: `/api/order/orders/${orderId}`,
    method: 'get'
  })
}

export function createOrder(data) {
  return request({
    url: '/api/order/orders',
    method: 'post',
    data
  })
}

export function cancelOrder(orderId, data) {
  return request({
    url: `/api/order/orders/${orderId}/cancel`,
    method: 'post',
    data
  })
}

export function getOrderStatusHistory(orderId) {
  return request({
    url: `/api/order/orders/${orderId}/status-history`,
    method: 'get'
  })
}

export function splitOrder(orderId, data) {
  return request({
    url: `/api/order/orders/${orderId}/split`,
    method: 'post',
    data
  })
}
