import { createRouter, createWebHistory } from 'vue-router'
import OrderList from '@/views/OrderList.vue'
import WarehouseAllocation from '@/views/WarehouseAllocation.vue'
import ExceptionOrders from '@/views/ExceptionOrders.vue'
import InventoryDashboard from '@/views/InventoryDashboard.vue'
import FulfillmentStats from '@/views/FulfillmentStats.vue'

const routes = [
  {
    path: '/',
    redirect: '/orders'
  },
  {
    path: '/orders',
    name: 'OrderList',
    component: OrderList,
    meta: { title: '订单列表' }
  },
  {
    path: '/warehouse-allocation',
    name: 'WarehouseAllocation',
    component: WarehouseAllocation,
    meta: { title: '仓库分配' }
  },
  {
    path: '/exception-orders',
    name: 'ExceptionOrders',
    component: ExceptionOrders,
    meta: { title: '异常单处理' }
  },
  {
    path: '/inventory-dashboard',
    name: 'InventoryDashboard',
    component: InventoryDashboard,
    meta: { title: '库存看板' }
  },
  {
    path: '/fulfillment-stats',
    name: 'FulfillmentStats',
    component: FulfillmentStats,
    meta: { title: '履约时效统计' }
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

export default router
