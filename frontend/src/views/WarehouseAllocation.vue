<template>
  <div class="warehouse-allocation">
    <el-row :gutter="20">
      <el-col :span="16">
        <el-card class="order-card">
          <template #header>
            <div class="card-header">
              <span>待分配订单</span>
              <el-button type="primary" size="small" @click="autoAllocate">
                <el-icon><MagicStick /></el-icon>
                智能分配
              </el-button>
            </div>
          </template>

          <el-table :data="pendingOrders" v-loading="loading" border stripe @selection-change="handleSelectionChange">
            <el-table-column type="selection" width="50" />
            <el-table-column prop="orderNo" label="订单号" width="180" />
            <el-table-column prop="userName" label="用户" width="100" />
            <el-table-column prop="address" label="收货地址" show-overflow-tooltip />
            <el-table-column prop="itemCount" label="商品数" width="80" />
            <el-table-column prop="orderAmount" label="金额" width="100">
              <template #default="{ row }">
                ¥{{ row.orderAmount?.toFixed(2) }}
              </template>
            </el-table-column>
            <el-table-column prop="createTime" label="下单时间" width="160" />
            <el-table-column label="操作" width="150">
              <template #default="{ row }">
                <el-button type="primary" link @click="handleManualAllocate(row)">
                  手动分配
                </el-button>
                <el-button type="warning" link @click="handleViewItems(row)">
                  查看商品
                </el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-col>

      <el-col :span="8">
        <el-card class="stats-card">
          <template #header>
            <span>仓库库存概览</span>
          </template>
          <div class="warehouse-list">
            <div
              v-for="warehouse in warehouses"
              :key="warehouse.id"
              class="warehouse-item"
              :class="{ selected: selectedWarehouse?.id === warehouse.id }"
              @click="selectWarehouse(warehouse)"
            >
              <div class="warehouse-header">
                <span class="warehouse-name">{{ warehouse.name }}</span>
                <el-tag :type="warehouse.status === 'ACTIVE' ? 'success' : 'danger'" size="small">
                  {{ warehouse.status === 'ACTIVE' ? '正常' : '停用' }}
                </el-tag>
              </div>
              <div class="warehouse-stats">
                <div class="stat">
                  <span class="label">可用库存</span>
                  <span class="value">{{ warehouse.availableStock }}</span>
                </div>
                <div class="stat">
                  <span class="label">预占库存</span>
                  <span class="value warning">{{ warehouse.reservedStock }}</span>
                </div>
                <div class="stat">
                  <span class="label">今日发货</span>
                  <span class="value success">{{ warehouse.todayShipped }}</span>
                </div>
              </div>
              <el-progress
                :percentage="Math.min((warehouse.reservedStock / (warehouse.availableStock + warehouse.reservedStock)) * 100, 100)"
                :color="getProgressColor(warehouse)"
                :stroke-width="8"
              />
            </div>
          </div>
        </el-card>
      </el-col>
    </el-row>

    <el-dialog v-model="itemsVisible" title="订单商品详情" width="700px">
      <el-table :data="currentOrderItems" border>
        <el-table-column prop="skuCode" label="商品编码" width="150" />
        <el-table-column prop="skuName" label="商品名称" />
        <el-table-column prop="quantity" label="数量" width="80" />
        <el-table-column label="可用仓库" min-width="200">
          <template #default="{ row }">
            <div class="warehouse-availability">
              <el-tag
                v-for="wh in row.availableWarehouses"
                :key="wh.warehouseId"
                size="small"
                :type="wh.available >= row.quantity ? 'success' : 'warning'"
              >
                {{ wh.warehouseName }} ({{ wh.available }})
              </el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="recommendWarehouse" label="推荐仓库" width="120">
          <template #default="{ row }">
            <el-tag v-if="row.recommendWarehouse" type="primary" size="small">
              {{ row.recommendWarehouse }}
            </el-tag>
            <span v-else class="text-danger">无货</span>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>

    <el-dialog v-model="allocateVisible" title="手动分配仓库" width="600px">
      <el-descriptions :column="1" border v-if="currentOrder">
        <el-descriptions-item label="订单号">{{ currentOrder.orderNo }}</el-descriptions-item>
        <el-descriptions-item label="收货地址">{{ currentOrder.address }}</el-descriptions-item>
        <el-descriptions-item label="商品数量">{{ currentOrder.itemCount }}</el-descriptions-item>
      </el-descriptions>

      <el-divider>选择仓库</el-divider>

      <el-table :data="availableWarehouses" border @selection-change="handleWarehouseSelection">
        <el-table-column type="selection" width="50" />
        <el-table-column prop="name" label="仓库名称" />
        <el-table-column prop="distance" label="距离(km)" width="100" />
        <el-table-column prop="availableStock" label="可用库存" width="100" />
        <el-table-column prop="score" label="综合评分" width="100">
          <template #default="{ row }">
            <el-rate :model-value="row.score / 20" disabled />
          </template>
        </el-table-column>
      </el-table>

      <template #footer>
        <el-button @click="allocateVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitLoading" @click="submitAllocate">
          确认分配
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import * as warehouseApi from '@/api/warehouse'

const loading = ref(false)
const submitLoading = ref(false)
const itemsVisible = ref(false)
const allocateVisible = ref(false)
const selectedOrders = ref([])
const selectedWarehouse = ref(null)
const currentOrder = ref(null)
const currentOrderItems = ref([])
const selectedWarehouses = ref([])

const pendingOrders = ref([])
const warehouses = ref([])
const availableWarehouses = ref([])

const generateMockData = () => {
  const warehousesData = [
    { id: 1, name: '北京仓', status: 'ACTIVE', availableStock: 5000, reservedStock: 800, todayShipped: 234 },
    { id: 2, name: '上海仓', status: 'ACTIVE', availableStock: 8000, reservedStock: 1200, todayShipped: 456 },
    { id: 3, name: '广州仓', status: 'ACTIVE', availableStock: 6000, reservedStock: 900, todayShipped: 321 },
    { id: 4, name: '深圳仓', status: 'ACTIVE', availableStock: 4000, reservedStock: 600, todayShipped: 189 },
    { id: 5, name: '成都仓', status: 'ACTIVE', availableStock: 3000, reservedStock: 400, todayShipped: 123 }
  ]

  const ordersData = Array.from({ length: 8 }, (_, i) => ({
    id: i + 1,
    orderNo: `ORD${Date.now()}${String(i).padStart(4, '0')}`,
    userName: `用户${i + 1}`,
    address: ['北京市朝阳区', '上海市浦东新区', '广州市天河区', '深圳市南山区'][i % 4] + 'xxx街道xxx号',
    itemCount: Math.floor(Math.random() * 3) + 1,
    orderAmount: Math.floor(Math.random() * 5000) / 100 + 200,
    createTime: new Date(Date.now() - Math.random() * 3600000 * 24).toISOString().slice(0, 19).replace('T', ' '),
    items: [
      {
        skuCode: `SKU${String(i * 1001).padStart(8, '0')}`,
        skuName: `商品${i + 1}`,
        quantity: Math.floor(Math.random() * 2) + 1,
        availableWarehouses: [
          { warehouseId: 1, warehouseName: '北京仓', available: 100 },
          { warehouseId: 2, warehouseName: '上海仓', available: 150 }
        ],
        recommendWarehouse: warehousesData[i % warehousesData.length].name
      }
    ]
  }))

  warehouses.value = warehousesData
  pendingOrders.value = ordersData
}

const getProgressColor = (warehouse) => {
  const ratio = warehouse.reservedStock / (warehouse.availableStock + warehouse.reservedStock)
  if (ratio > 0.8) return '#F56C6C'
  if (ratio > 0.5) return '#E6A23C'
  return '#67C23A'
}

const handleSelectionChange = (selection) => {
  selectedOrders.value = selection
}

const handleWarehouseSelection = (selection) => {
  selectedWarehouses.value = selection
}

const selectWarehouse = (warehouse) => {
  selectedWarehouse.value = warehouse
}

const handleViewItems = (row) => {
  currentOrderItems.value = row.items || []
  itemsVisible.value = true
}

const handleManualAllocate = (row) => {
  currentOrder.value = row
  availableWarehouses.value = warehouses.value.map(wh => ({
    ...wh,
    distance: (Math.random() * 2000).toFixed(1),
    score: Math.floor(Math.random() * 100)
  })).sort((a, b) => b.score - a.score)
  allocateVisible.value = true
}

const autoAllocate = () => {
  if (selectedOrders.value.length === 0) {
    ElMessage.warning('请先选择要分配的订单')
    return
  }

  ElMessage.success(`已智能分配 ${selectedOrders.value.length} 个订单到最优仓库`)
  fetchData()
}

const submitAllocate = () => {
  if (selectedWarehouses.value.length === 0) {
    ElMessage.warning('请选择仓库')
    return
  }

  submitLoading.value = true
  setTimeout(() => {
    submitLoading.value = false
    ElMessage.success('分配成功，已生成库存预占请求')
    allocateVisible.value = false
    fetchData()
  }, 1000)
}

const fetchData = () => {
  loading.value = true
  setTimeout(() => {
    generateMockData()
    loading.value = false
  }, 500)
}

onMounted(() => {
  fetchData()
})
</script>

<style scoped>
.warehouse-allocation {
  gap: 20px;
  display: flex;
  flex-direction: column;
}

.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.warehouse-list {
  display: flex;
  flex-direction: column;
  gap: 15px;
}

.warehouse-item {
  border: 2px solid #ebeef5;
  border-radius: 8px;
  padding: 15px;
  cursor: pointer;
  transition: all 0.3s;
}

.warehouse-item:hover {
  border-color: #409EFF;
  box-shadow: 0 2px 12px rgba(0, 0, 0, 0.1);
}

.warehouse-item.selected {
  border-color: #409EFF;
  background-color: #ecf5ff;
}

.warehouse-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;
}

.warehouse-name {
  font-size: 16px;
  font-weight: bold;
  color: #303133;
}

.warehouse-stats {
  display: flex;
  justify-content: space-between;
  margin-bottom: 12px;
}

.stat {
  text-align: center;
}

.stat .label {
  font-size: 12px;
  color: #909399;
  display: block;
}

.stat .value {
  font-size: 16px;
  font-weight: bold;
  color: #303133;
}

.stat .value.warning { color: #E6A23C; }
.stat .value.success { color: #67C23A; }

.warehouse-availability {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.text-danger {
  color: #F56C6C;
}
</style>
