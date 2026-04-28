<template>
  <div class="exception-orders">
    <el-card class="stats-card">
      <el-row :gutter="20">
        <el-col :span="6">
          <div class="stat-item">
            <el-icon size="40" class="icon warning"><Warning /></el-icon>
            <div class="info">
              <div class="value">{{ stats.pending }}</div>
              <div class="label">待处理异常</div>
            </div>
          </div>
        </el-col>
        <el-col :span="6">
          <div class="stat-item">
            <el-icon size="40" class="icon info"><CirclePlus /></el-icon>
            <div class="info">
              <div class="value info">{{ stats.todayNew }}</div>
              <div class="label">今日新增</div>
            </div>
          </div>
        </el-col>
        <el-col :span="6">
          <div class="stat-item">
            <el-icon size="40" class="icon success"><CircleCheck /></el-icon>
            <div class="info">
              <div class="value success">{{ stats.resolved }}</div>
              <div class="label">已处理</div>
            </div>
          </div>
        </el-col>
        <el-col :span="6">
          <div class="stat-item">
            <el-icon size="40" class="icon danger"><Close /></el-icon>
            <div class="info">
              <div class="value danger">{{ stats.escalated }}</div>
              <div class="label">已升级</div>
            </div>
          </div>
        </el-col>
      </el-row>
    </el-card>

    <el-card class="search-card">
      <el-form :inline="true" :model="searchForm">
        <el-form-item label="异常类型">
          <el-select v-model="searchForm.type" placeholder="全部类型" clearable>
            <el-option label="库存不足" value="INVENTORY_SHORTAGE" />
            <el-option label="仓库异常" value="WAREHOUSE_EXCEPTION" />
            <el-option label="拆单失败" value="SPLIT_FAILED" />
            <el-option label="发货失败" value="SHIP_FAILED" />
            <el-option label="取消回滚失败" value="CANCEL_ROLLBACK_FAILED" />
          </el-select>
        </el-form-item>
        <el-form-item label="处理状态">
          <el-select v-model="searchForm.status" placeholder="全部状态" clearable>
            <el-option label="待处理" value="PENDING" />
            <el-option label="处理中" value="PROCESSING" />
            <el-option label="已处理" value="RESOLVED" />
            <el-option label="已升级" value="ESCALATED" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="fetchData">搜索</el-button>
          <el-button @click="handleReset">重置</el-button>
        </el-form-item>
      </el-form>
    </el-card>

    <el-card>
      <el-table :data="exceptionList" v-loading="loading" border stripe>
        <el-table-column prop="exceptionNo" label="异常单号" width="200" fixed="left" />
        <el-table-column prop="orderNo" label="关联订单" width="180" />
        <el-table-column prop="type" label="异常类型" width="150">
          <template #default="{ row }">
            <el-tag :type="getExceptionTypeTag(row.type)">
              {{ getExceptionTypeLabel(row.type) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="status" label="处理状态" width="120">
          <template #default="{ row }">
            <el-tag :type="getStatusTag(row.status)">
              {{ getStatusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="severity" label="优先级" width="100">
          <template #default="{ row }">
            <el-tag
              v-if="row.severity === 'HIGH'"
              type="danger"
              effect="dark"
            >高</el-tag>
            <el-tag
              v-else-if="row.severity === 'MEDIUM'"
              type="warning"
            >中</el-tag>
            <el-tag v-else type="info">低</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="description" label="异常描述" show-overflow-tooltip />
        <el-table-column prop="createTime" label="发生时间" width="180" />
        <el-table-column prop="handler" label="处理人" width="100" />
        <el-table-column label="操作" width="250" fixed="right">
          <template #default="{ row }">
            <el-button type="primary" link @click="handleViewDetail(row)">详情</el-button>
            <el-button
              v-if="row.status === 'PENDING' || row.status === 'PROCESSING'"
              type="success"
              link
              @click="handleProcess(row)"
            >处理</el-button>
            <el-button
              v-if="row.status === 'PENDING'"
              type="warning"
              link
              @click="handleEscalate(row)"
            >升级</el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-pagination
        v-model:current-page="pagination.pageNum"
        v-model:page-size="pagination.pageSize"
        :page-sizes="[10, 20, 50]"
        :total="pagination.total"
        layout="total, sizes, prev, pager, next"
        @size-change="fetchData"
        @current-change="fetchData"
        style="margin-top: 20px; justify-content: flex-end; display: flex"
      />
    </el-card>

    <el-dialog v-model="detailVisible" title="异常详情" width="800px">
      <el-descriptions :column="2" border v-if="currentException">
        <el-descriptions-item label="异常单号">{{ currentException.exceptionNo }}</el-descriptions-item>
        <el-descriptions-item label="关联订单">{{ currentException.orderNo }}</el-descriptions-item>
        <el-descriptions-item label="异常类型">
          <el-tag :type="getExceptionTypeTag(currentException.type)">
            {{ getExceptionTypeLabel(currentException.type) }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="处理状态">
          <el-tag :type="getStatusTag(currentException.status)">
            {{ getStatusLabel(currentException.status) }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="优先级">
          <el-tag
            v-if="currentException.severity === 'HIGH'"
            type="danger"
            effect="dark"
          >高</el-tag>
          <el-tag
            v-else-if="currentException.severity === 'MEDIUM'"
            type="warning"
          >中</el-tag>
          <el-tag v-else type="info">低</el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="发生时间">{{ currentException.createTime }}</el-descriptions-item>
        <el-descriptions-item label="异常描述" :span="2">{{ currentException.description }}</el-descriptions-item>
        <el-descriptions-item label="处理人" :span="2">{{ currentException.handler || '未分配' }}</el-descriptions-item>
      </el-descriptions>

      <el-divider>处理记录</el-divider>
      <el-timeline>
        <el-timeline-item
          v-for="(item, index) in processHistory"
          :key="index"
          :timestamp="item.createTime"
          placement="top"
        >
          <el-card>
            <h4>{{ item.action }}</h4>
            <p>{{ item.remark }}</p>
            <p class="handler">处理人: {{ item.handler }}</p>
          </el-card>
        </el-timeline-item>
      </el-timeline>
    </el-dialog>

    <el-dialog v-model="processVisible" title="处理异常" width="500px">
      <el-form :model="processForm" label-width="80px">
        <el-form-item label="处理动作">
          <el-select v-model="processForm.action" placeholder="请选择处理动作">
            <el-option label="手动补库存" value="MANUAL_INVENTORY" />
            <el-option label="更换仓库" value="CHANGE_WAREHOUSE" />
            <el-option label="重新拆单" value="RE_SPLIT" />
            <el-option label="取消订单" value="CANCEL_ORDER" />
            <el-option label="标记已处理" value="MARK_RESOLVED" />
          </el-select>
        </el-form-item>
        <el-form-item label="处理备注">
          <el-input
            v-model="processForm.remark"
            type="textarea"
            :rows="4"
            placeholder="请输入处理备注"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="processVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitLoading" @click="submitProcess">
          确认处理
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as fulfillmentApi from '@/api/fulfillment'

const loading = ref(false)
const submitLoading = ref(false)
const detailVisible = ref(false)
const processVisible = ref(false)
const currentException = ref(null)
const processHistory = ref([])

const searchForm = reactive({
  type: '',
  status: ''
})

const pagination = reactive({
  pageNum: 1,
  pageSize: 10,
  total: 0
})

const stats = ref({
  pending: 0,
  todayNew: 0,
  resolved: 0,
  escalated: 0
})

const exceptionList = ref([])

const processForm = reactive({
  action: '',
  remark: ''
})

const getExceptionTypeLabel = (type) => {
  const map = {
    INVENTORY_SHORTAGE: '库存不足',
    WAREHOUSE_EXCEPTION: '仓库异常',
    SPLIT_FAILED: '拆单失败',
    SHIP_FAILED: '发货失败',
    CANCEL_ROLLBACK_FAILED: '取消回滚失败'
  }
  return map[type] || type
}

const getExceptionTypeTag = (type) => {
  const map = {
    INVENTORY_SHORTAGE: 'danger',
    WAREHOUSE_EXCEPTION: 'warning',
    SPLIT_FAILED: 'danger',
    SHIP_FAILED: 'danger',
    CANCEL_ROLLBACK_FAILED: 'danger'
  }
  return map[type] || ''
}

const getStatusLabel = (status) => {
  const map = {
    PENDING: '待处理',
    PROCESSING: '处理中',
    RESOLVED: '已处理',
    ESCALATED: '已升级'
  }
  return map[status] || status
}

const getStatusTag = (status) => {
  const map = {
    PENDING: 'warning',
    PROCESSING: 'primary',
    RESOLVED: 'success',
    ESCALATED: 'danger'
  }
  return map[status] || ''
}

const generateMockData = () => {
  const types = ['INVENTORY_SHORTAGE', 'WAREHOUSE_EXCEPTION', 'SPLIT_FAILED', 'SHIP_FAILED']
  const statuses = ['PENDING', 'PROCESSING', 'RESOLVED', 'ESCALATED']
  const severities = ['HIGH', 'MEDIUM', 'LOW']
  const descriptions = [
    '北京仓SKU123456库存不足，无法满足订单需求',
    '上海仓系统异常，无法接收发货指令',
    '订单拆单失败，商品分布在多个仓库但跨仓发货规则不允许',
    '发货接口调用失败，物流系统响应超时'
  ]

  exceptionList.value = Array.from({ length: 10 }, (_, i) => ({
    id: i + 1,
    exceptionNo: `EXP${Date.now()}${String(i).padStart(4, '0')}`,
    orderNo: `ORD${Date.now()}${String(i * 100).padStart(8, '0')}`,
    type: types[i % types.length],
    status: statuses[i % statuses.length],
    severity: severities[i % severities.length],
    description: descriptions[i % descriptions.length],
    createTime: new Date(Date.now() - Math.random() * 86400000 * 3).toISOString().slice(0, 19).replace('T', ' '),
    handler: i % 3 === 0 ? null : `处理员${(i % 5) + 1}`
  }))

  stats.value = {
    pending: 12,
    todayNew: 5,
    resolved: 8,
    escalated: 2
  }

  pagination.total = 25
}

const fetchData = () => {
  loading.value = true
  setTimeout(() => {
    generateMockData()
    loading.value = false
  }, 500)
}

const handleReset = () => {
  searchForm.type = ''
  searchForm.status = ''
  fetchData()
}

const handleViewDetail = (row) => {
  currentException.value = row
  processHistory.value = [
    {
      action: '异常创建',
      remark: row.description,
      createTime: row.createTime,
      handler: '系统'
    }
  ]
  detailVisible.value = true
}

const handleProcess = (row) => {
  currentException.value = row
  processForm.action = ''
  processForm.remark = ''
  processVisible.value = true
}

const handleEscalate = (row) => {
  ElMessageBox.confirm('确定要将此异常升级吗？升级后将通知主管处理。', '提示', {
    confirmButtonText: '确定',
    cancelButtonText: '取消',
    type: 'warning'
  }).then(() => {
    ElMessage.success('已升级成功，主管已收到通知')
    fetchData()
  }).catch(() => {})
}

const submitProcess = () => {
  if (!processForm.action) {
    ElMessage.warning('请选择处理动作')
    return
  }

  submitLoading.value = true
  setTimeout(() => {
    submitLoading.value = false
    ElMessage.success('处理成功，已更新异常状态')
    processVisible.value = false
    fetchData()
  }, 1000)
}

onMounted(() => {
  fetchData()
})
</script>

<style scoped>
.exception-orders {
  gap: 20px;
  display: flex;
  flex-direction: column;
}

.stats-card {
  padding: 0;
}

.stat-item {
  display: flex;
  align-items: center;
  padding: 20px;
  gap: 15px;
}

.icon {
  color: #909399;
}

.icon.warning { color: #E6A23C; }
.icon.info { color: #409EFF; }
.icon.success { color: #67C23A; }
.icon.danger { color: #F56C6C; }

.info .value {
  font-size: 28px;
  font-weight: bold;
  color: #303133;
}

.info .value.info { color: #409EFF; }
.info .value.success { color: #67C23A; }
.info .value.danger { color: #F56C6C; }

.info .label {
  font-size: 14px;
  color: #909399;
  margin-top: 5px;
}

.handler {
  font-size: 12px;
  color: #909399;
  margin-top: 8px;
}
</style>
