<template>
  <div class="order-list">
    <el-card class="search-card">
      <el-form :inline="true" :model="searchForm" class="search-form">
        <el-form-item label="订单号">
          <el-input v-model="searchForm.orderNo" placeholder="请输入订单号" clearable />
        </el-form-item>
        <el-form-item label="订单状态">
          <el-select v-model="searchForm.status" placeholder="请选择状态" clearable>
            <el-option
              v-for="item in statusOptions"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="下单时间">
          <el-date-picker
            v-model="searchForm.dateRange"
            type="daterange"
            range-separator="至"
            start-placeholder="开始日期"
            end-placeholder="结束日期"
            value-format="YYYY-MM-DD"
          />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="handleSearch">搜索</el-button>
          <el-button @click="handleReset">重置</el-button>
        </el-form-item>
      </el-form>
    </el-card>

    <el-card class="stats-card">
      <el-row :gutter="20">
        <el-col :span="4">
          <div class="stat-item">
            <div class="stat-value">{{ stats.pending }}</div>
            <div class="stat-label">待处理</div>
          </div>
        </el-col>
        <el-col :span="4">
          <div class="stat-item">
            <div class="stat-value blue">{{ stats.allocated }}</div>
            <div class="stat-label">已分配仓库</div>
          </div>
        </el-col>
        <el-col :span="4">
          <div class="stat-item">
            <div class="stat-value orange">{{ stats.shipping }}</div>
            <div class="stat-label">发货中</div>
          </div>
        </el-col>
        <el-col :span="4">
          <div class="stat-item">
            <div class="stat-value green">{{ stats.completed }}</div>
            <div class="stat-label">已完成</div>
          </div>
        </el-col>
        <el-col :span="4">
          <div class="stat-item">
            <div class="stat-value red">{{ stats.exception }}</div>
            <div class="stat-label">异常单</div>
          </div>
        </el-col>
        <el-col :span="4">
          <div class="stat-item">
            <div class="stat-value">{{ stats.total }}</div>
            <div class="stat-label">今日订单</div>
          </div>
        </el-col>
      </el-row>
    </el-card>

    <el-card class="table-card">
      <template #header>
        <div class="card-header">
          <span>订单列表</span>
          <el-button type="primary" size="small" @click="handleCreateOrder">新建订单</el-button>
        </div>
      </template>

      <el-table :data="tableData" v-loading="loading" border stripe>
        <el-table-column prop="orderNo" label="订单号" width="180" fixed="left" />
        <el-table-column prop="userName" label="用户" width="100" />
        <el-table-column prop="orderAmount" label="订单金额" width="100">
          <template #default="{ row }">
            ¥{{ row.orderAmount?.toFixed(2) }}
          </template>
        </el-table-column>
        <el-table-column prop="itemCount" label="商品数量" width="100" />
        <el-table-column prop="status" label="订单状态" width="120">
          <template #default="{ row }">
            <el-tag :type="getStatusType(row.status)">
              {{ getStatusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="warehouseName" label="分配仓库" width="120" />
        <el-table-column prop="createTime" label="下单时间" width="180" />
        <el-table-column label="操作" width="250" fixed="right">
          <template #default="{ row }">
            <el-button type="primary" link @click="handleViewDetail(row)">详情</el-button>
            <el-button
              v-if="row.status === 'PENDING'"
              type="primary"
              link
              @click="handleAllocate(row)"
            >分配仓库</el-button>
            <el-button
              v-if="row.status === 'ALLOCATED'"
              type="success"
              link
              @click="handleShip(row)"
            >发货</el-button>
            <el-button
              v-if="row.status === 'PENDING' || row.status === 'ALLOCATED'"
              type="danger"
              link
              @click="handleCancel(row)"
            >取消</el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-pagination
        v-model:current-page="pagination.pageNum"
        v-model:page-size="pagination.pageSize"
        :page-sizes="[10, 20, 50, 100]"
        :total="pagination.total"
        layout="total, sizes, prev, pager, next, jumper"
        @size-change="fetchData"
        @current-change="fetchData"
        style="margin-top: 20px; justify-content: flex-end; display: flex"
      />
    </el-card>

    <el-dialog v-model="detailVisible" title="订单详情" width="800px">
      <el-descriptions :column="2" border v-if="currentOrder">
        <el-descriptions-item label="订单号">{{ currentOrder.orderNo }}</el-descriptions-item>
        <el-descriptions-item label="订单状态">
          <el-tag :type="getStatusType(currentOrder.status)">
            {{ getStatusLabel(currentOrder.status) }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="用户">{{ currentOrder.userName }}</el-descriptions-item>
        <el-descriptions-item label="收货地址">{{ currentOrder.address }}</el-descriptions-item>
        <el-descriptions-item label="订单金额">¥{{ currentOrder.orderAmount?.toFixed(2) }}</el-descriptions-item>
        <el-descriptions-item label="商品数量">{{ currentOrder.itemCount }}</el-descriptions-item>
        <el-descriptions-item label="分配仓库" :span="2">{{ currentOrder.warehouseName || '未分配' }}</el-descriptions-item>
        <el-descriptions-item label="下单时间" :span="2">{{ currentOrder.createTime }}</el-descriptions-item>
      </el-descriptions>

      <el-divider>商品明细</el-divider>
      <el-table :data="currentOrder?.items || []" border size="small">
        <el-table-column prop="skuCode" label="商品编码" width="150" />
        <el-table-column prop="skuName" label="商品名称" />
        <el-table-column prop="quantity" label="数量" width="80" />
        <el-table-column prop="unitPrice" label="单价" width="100">
          <template #default="{ row }">
            ¥{{ row.unitPrice?.toFixed(2) }}
          </template>
        </el-table-column>
        <el-table-column prop="subTotal" label="小计" width="100">
          <template #default="{ row }">
            ¥{{ row.subTotal?.toFixed(2) }}
          </template>
        </el-table-column>
        <el-table-column prop="warehouseName" label="分配仓库" width="120" />
      </el-table>

      <el-divider>状态流转</el-divider>
      <el-timeline>
        <el-timeline-item
          v-for="(item, index) in statusHistory"
          :key="index"
          :timestamp="item.createTime"
          placement="top"
        >
          <el-card>
            <h4>{{ getStatusLabel(item.status) }}</h4>
            <p>{{ item.remark || '系统自动处理' }}</p>
          </el-card>
        </el-timeline-item>
      </el-timeline>
    </el-dialog>

    <el-dialog v-model="cancelVisible" title="取消订单" width="500px">
      <el-form :model="cancelForm" label-width="80px">
        <el-form-item label="取消原因">
          <el-select v-model="cancelForm.reason" placeholder="请选择取消原因">
            <el-option label="用户主动取消" value="USER_CANCEL" />
            <el-option label="库存不足" value="INVENTORY_SHORTAGE" />
            <el-option label="商品已下架" value="PRODUCT_OFF_SHELF" />
            <el-option label="其他原因" value="OTHER" />
          </el-select>
        </el-form-item>
        <el-form-item label="备注">
          <el-input
            v-model="cancelForm.remark"
            type="textarea"
            :rows="3"
            placeholder="请输入取消备注"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="cancelVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitLoading" @click="submitCancel">确认取消</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as orderApi from '@/api/order'

const loading = ref(false)
const submitLoading = ref(false)
const detailVisible = ref(false)
const cancelVisible = ref(false)
const currentOrder = ref(null)
const statusHistory = ref([])

const searchForm = reactive({
  orderNo: '',
  status: '',
  dateRange: []
})

const pagination = reactive({
  pageNum: 1,
  pageSize: 10,
  total: 0
})

const tableData = ref([])

const stats = ref({
  pending: 0,
  allocated: 0,
  shipping: 0,
  completed: 0,
  exception: 0,
  total: 0
})

const statusOptions = [
  { label: '待处理', value: 'PENDING' },
  { label: '已拆单', value: 'SPLIT' },
  { label: '已分配仓库', value: 'ALLOCATED' },
  { label: '发货中', value: 'SHIPPING' },
  { label: '已完成', value: 'COMPLETED' },
  { label: '已取消', value: 'CANCELLED' },
  { label: '异常', value: 'EXCEPTION' }
]

const cancelForm = reactive({
  reason: '',
  remark: ''
})

const getStatusType = (status) => {
  const map = {
    PENDING: 'warning',
    SPLIT: 'info',
    ALLOCATED: 'primary',
    SHIPPING: '',
    COMPLETED: 'success',
    CANCELLED: 'danger',
    EXCEPTION: 'danger'
  }
  return map[status] || ''
}

const getStatusLabel = (status) => {
  const map = {
    PENDING: '待处理',
    SPLIT: '已拆单',
    ALLOCATED: '已分配仓库',
    SHIPPING: '发货中',
    COMPLETED: '已完成',
    CANCELLED: '已取消',
    EXCEPTION: '异常'
  }
  return map[status] || status
}

const fetchData = async () => {
  loading.value = true
  try {
    const params = {
      ...searchForm,
      pageNum: pagination.pageNum,
      pageSize: pagination.pageSize
    }
    if (searchForm.dateRange && searchForm.dateRange.length === 2) {
      params.startDate = searchForm.dateRange[0]
      params.endDate = searchForm.dateRange[1]
    }
    
    // 模拟数据
    tableData.value = generateMockOrders()
    pagination.total = 100
    
    // 模拟统计数据
    stats.value = {
      pending: 23,
      allocated: 45,
      shipping: 67,
      completed: 890,
      exception: 5,
      total: 125
    }
  } catch (error) {
    console.error(error)
  } finally {
    loading.value = false
  }
}

const generateMockOrders = () => {
  const statuses = ['PENDING', 'ALLOCATED', 'SHIPPING', 'COMPLETED', 'EXCEPTION']
  const warehouses = ['北京仓', '上海仓', '广州仓', '深圳仓', '成都仓']
  const usernames = ['张三', '李四', '王五', '赵六', '钱七']
  
  return Array.from({ length: 10 }, (_, i) => ({
    id: i + 1,
    orderNo: `ORD${Date.now()}${String(i).padStart(4, '0')}`,
    userName: usernames[i % usernames.length],
    orderAmount: Math.floor(Math.random() * 10000) / 100 + 100,
    itemCount: Math.floor(Math.random() * 5) + 1,
    status: statuses[i % statuses.length],
    warehouseName: i % 3 === 0 ? null : warehouses[i % warehouses.length],
    address: '北京市朝阳区xxx街道xxx号',
    createTime: new Date(Date.now() - Math.random() * 86400000 * 7).toISOString().slice(0, 19).replace('T', ' '),
    items: [
      {
        skuCode: `SKU${String(i * 1001).padStart(8, '0')}`,
        skuName: `商品${i + 1}`,
        quantity: Math.floor(Math.random() * 3) + 1,
        unitPrice: Math.floor(Math.random() * 500) + 50,
        subTotal: Math.floor(Math.random() * 1000) + 100,
        warehouseName: warehouses[i % warehouses.length]
      }
    ]
  }))
}

const handleSearch = () => {
  pagination.pageNum = 1
  fetchData()
}

const handleReset = () => {
  searchForm.orderNo = ''
  searchForm.status = ''
  searchForm.dateRange = []
  handleSearch()
}

const handleCreateOrder = () => {
  ElMessage.info('新建订单功能开发中...')
}

const handleViewDetail = async (row) => {
  currentOrder.value = row
  statusHistory.value = [
    { status: 'PENDING', createTime: row.createTime, remark: '订单创建成功' },
    { status: row.status, createTime: new Date().toISOString().slice(0, 19).replace('T', ' '), remark: '系统处理中' }
  ]
  detailVisible.value = true
}

const handleAllocate = (row) => {
  ElMessage.info(`开始为订单 ${row.orderNo} 分配仓库...`)
}

const handleShip = (row) => {
  ElMessage.success(`订单 ${row.orderNo} 已发货`)
}

const handleCancel = (row) => {
  currentOrder.value = row
  cancelForm.reason = ''
  cancelForm.remark = ''
  cancelVisible.value = true
}

const submitCancel = async () => {
  if (!cancelForm.reason) {
    ElMessage.warning('请选择取消原因')
    return
  }
  
  submitLoading.value = true
  try {
    ElMessage.success('订单取消成功，库存已回滚')
    cancelVisible.value = false
    fetchData()
  } catch (error) {
    console.error(error)
  } finally {
    submitLoading.value = false
  }
}

onMounted(() => {
  fetchData()
})
</script>

<style scoped>
.order-list {
  gap: 20px;
  display: flex;
  flex-direction: column;
}

.search-form {
  margin-bottom: 0;
}

.stats-card {
  padding: 0;
}

.stat-item {
  text-align: center;
  padding: 20px;
}

.stat-value {
  font-size: 28px;
  font-weight: bold;
  color: #303133;
}

.stat-value.blue { color: #409EFF; }
.stat-value.orange { color: #E6A23C; }
.stat-value.green { color: #67C23A; }
.stat-value.red { color: #F56C6C; }

.stat-label {
  font-size: 14px;
  color: #909399;
  margin-top: 8px;
}

.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
</style>
