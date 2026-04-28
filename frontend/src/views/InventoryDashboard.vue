<template>
  <div class="inventory-dashboard">
    <el-row :gutter="20">
      <el-col :span="6">
        <el-card class="overview-card">
          <div class="card-content">
            <div class="icon-box blue">
              <el-icon size="28"><Box /></el-icon>
            </div>
            <div class="info">
              <div class="value">{{ overview.totalSKU }}</div>
              <div class="label">SKU总数</div>
            </div>
          </div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card class="overview-card">
          <div class="card-content">
            <div class="icon-box green">
              <el-icon size="28"><Checked /></el-icon>
            </div>
            <div class="info">
              <div class="value success">{{ overview.availableStock }}</div>
              <div class="label">可用库存</div>
            </div>
          </div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card class="overview-card">
          <div class="card-content">
            <div class="icon-box orange">
              <el-icon size="28"><Clock /></el-icon>
            </div>
            <div class="info">
              <div class="value warning">{{ overview.reservedStock }}</div>
              <div class="label">预占库存</div>
            </div>
          </div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card class="overview-card">
          <div class="card-content">
            <div class="icon-box red">
              <el-icon size="28"><Warning /></el-icon>
            </div>
            <div class="info">
              <div class="value danger">{{ overview.lowStockSKU }}</div>
              <div class="label">低库存SKU</div>
            </div>
          </div>
        </el-card>
      </el-col>
    </el-row>

    <el-row :gutter="20" style="margin-top: 20px">
      <el-col :span="12">
        <el-card>
          <template #header>
            <div class="card-header">
              <span>库存分布</span>
              <el-radio-group v-model="chartType" size="small">
                <el-radio-button label="bar">柱状图</el-radio-button>
                <el-radio-button label="pie">饼图</el-radio-button>
              </el-radio-group>
            </div>
          </template>
          <div ref="inventoryChartRef" class="chart-container" style="height: 350px"></div>
        </el-card>
      </el-col>

      <el-col :span="12">
        <el-card>
          <template #header>
            <span>库存变动趋势（近7天）</span>
          </template>
          <div ref="trendChartRef" class="chart-container" style="height: 350px"></div>
        </el-card>
      </el-col>
    </el-row>

    <el-row :gutter="20" style="margin-top: 20px">
      <el-col :span="8">
        <el-card>
          <template #header>
            <div class="card-header">
              <span>低库存预警</span>
              <el-button type="danger" text size="small" @click="refreshAlarms">
                <el-icon><Refresh /></el-icon>
                刷新
              </el-button>
            </div>
          </template>
          <div class="alarm-list">
            <div v-for="alarm in lowStockAlarms" :key="alarm.id" class="alarm-item">
              <div class="alarm-header">
                <span class="sku-code">{{ alarm.skuCode }}</span>
                <el-tag v-if="alarm.level === 'CRITICAL'" type="danger" effect="dark" size="small">
                  紧急
                </el-tag>
                <el-tag v-else type="warning" size="small">预警</el-tag>
              </div>
              <div class="alarm-body">
                <p>{{ alarm.skuName }}</p>
                <p class="stock-info">
                  当前库存: <span class="danger">{{ alarm.currentStock }}</span> / 安全库存: {{ alarm.safeStock }}
                </p>
                <p class="warehouse-info">
                  影响仓库: {{ alarm.affectedWarehouses }}个
                </p>
              </div>
            </div>
            <el-empty v-if="lowStockAlarms.length === 0" description="暂无低库存预警" />
          </div>
        </el-card>
      </el-col>

      <el-col :span="16">
        <el-card>
          <template #header>
            <div class="card-header">
              <span>库存同步日志</span>
              <el-button type="primary" text size="small" @click="handleSyncNow">
                <el-icon><Promotion /></el-icon>
                立即同步
              </el-button>
            </div>
          </template>
          <el-table :data="syncLogs" border size="small">
            <el-table-column prop="syncNo" label="同步单号" width="180" />
            <el-table-column prop="type" label="同步类型" width="100">
              <template #default="{ row }">
                <el-tag :type="row.type === 'INBOUND' ? 'success' : row.type === 'OUTBOUND' ? 'warning' : 'info'" size="small">
                  {{ getSyncTypeLabel(row.type) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="warehouseName" label="仓库" width="100" />
            <el-table-column prop="skuCode" label="SKU" width="120" />
            <el-table-column prop="quantity" label="变动数量" width="100">
              <template #default="{ row }">
                <span :class="row.type === 'OUTBOUND' ? 'danger' : 'success'">
                  {{ row.type === 'OUTBOUND' ? '-' : '+' }}{{ Math.abs(row.quantity) }}
                </span>
              </template>
            </el-table-column>
            <el-table-column prop="beforeStock" label="变更前" width="80" />
            <el-table-column prop="afterStock" label="变更后" width="80" />
            <el-table-column prop="source" label="来源" width="100">
              <template #default="{ row }">
                {{ getSourceLabel(row.source) }}
              </template>
            </el-table-column>
            <el-table-column prop="status" label="状态" width="80">
              <template #default="{ row }">
                <el-tag :type="row.status === 'SUCCESS' ? 'success' : 'danger'" size="small">
                  {{ row.status === 'SUCCESS' ? '成功' : '失败' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="createTime" label="同步时间" width="160" />
          </el-table>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted, nextTick, watch } from 'vue'
import { ElMessage } from 'element-plus'
import * as echarts from 'echarts'
import * as inventoryApi from '@/api/inventory'

const inventoryChartRef = ref(null)
const trendChartRef = ref(null)
const chartType = ref('bar')

const overview = reactive({
  totalSKU: 0,
  availableStock: 0,
  reservedStock: 0,
  lowStockSKU: 0
})

const lowStockAlarms = ref([])
const syncLogs = ref([])

let inventoryChart = null
let trendChart = null

const warehouses = ['北京仓', '上海仓', '广州仓', '深圳仓', '成都仓', '武汉仓']

const getSyncTypeLabel = (type) => {
  const map = {
    INBOUND: '入库',
    OUTBOUND: '出库',
    ADJUST: '调整',
    TRANSFER: '调拨'
  }
  return map[type] || type
}

const getSourceLabel = (source) => {
  const map = {
    ORDER: '订单扣减',
    WMS: 'WMS同步',
    MANUAL: '手动调整',
    SYSTEM: '系统自动'
  }
  return map[source] || source
}

const generateMockData = () => {
  overview.totalSKU = 2586
  overview.availableStock = 156890
  overview.reservedStock = 12560
  overview.lowStockSKU = 23

  lowStockAlarms.value = [
    {
      id: 1,
      skuCode: 'SKU88001234',
      skuName: 'iPhone 15 Pro Max 256GB 深空黑',
      currentStock: 5,
      safeStock: 50,
      level: 'CRITICAL',
      affectedWarehouses: 3
    },
    {
      id: 2,
      skuCode: 'SKU88001235',
      skuName: 'MacBook Pro 14寸 M3芯片',
      currentStock: 12,
      safeStock: 100,
      level: 'WARNING',
      affectedWarehouses: 2
    },
    {
      id: 3,
      skuCode: 'SKU88001236',
      skuName: 'AirPods Pro 第二代',
      currentStock: 8,
      safeStock: 200,
      level: 'WARNING',
      affectedWarehouses: 5
    }
  ]

  const types = ['INBOUND', 'OUTBOUND', 'ADJUST', 'TRANSFER']
  const sources = ['ORDER', 'WMS', 'MANUAL', 'SYSTEM']
  const statuses = ['SUCCESS', 'SUCCESS', 'SUCCESS', 'FAILED']

  syncLogs.value = Array.from({ length: 8 }, (_, i) => {
    const type = types[i % types.length]
    const quantity = Math.floor(Math.random() * 100) + 1
    const beforeStock = Math.floor(Math.random() * 1000) + 100
    return {
      id: i + 1,
      syncNo: `SYNC${Date.now()}${String(i).padStart(6, '0')}`,
      type,
      warehouseName: warehouses[i % warehouses.length],
      skuCode: `SKU${String(88000000 + i).padStart(8, '0')}`,
      quantity: type === 'OUTBOUND' ? -quantity : quantity,
      beforeStock,
      afterStock: type === 'OUTBOUND' ? beforeStock - quantity : beforeStock + quantity,
      source: sources[i % sources.length],
      status: statuses[i % statuses.length],
      createTime: new Date(Date.now() - Math.random() * 86400000).toISOString().slice(0, 19).replace('T', ' ')
    }
  })
}

const initInventoryChart = () => {
  if (!inventoryChartRef.value) return

  inventoryChart = echarts.init(inventoryChartRef.value)

  const warehouseData = warehouses.map(wh => ({
    name: wh,
    available: Math.floor(Math.random() * 50000) + 10000,
    reserved: Math.floor(Math.random() * 5000) + 500
  }))

  const barOption = {
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' }
    },
    legend: {
      data: ['可用库存', '预占库存']
    },
    grid: {
      left: '3%',
      right: '4%',
      bottom: '3%',
      containLabel: true
    },
    xAxis: {
      type: 'category',
      data: warehouseData.map(d => d.name)
    },
    yAxis: {
      type: 'value'
    },
    series: [
      {
        name: '可用库存',
        type: 'bar',
        data: warehouseData.map(d => d.available),
        itemStyle: { color: '#67C23A' }
      },
      {
        name: '预占库存',
        type: 'bar',
        data: warehouseData.map(d => d.reserved),
        itemStyle: { color: '#E6A23C' }
      }
    ]
  }

  const pieOption = {
    tooltip: {
      trigger: 'item',
      formatter: '{a} <br/>{b}: {c} ({d}%)'
    },
    legend: {
      orient: 'vertical',
      right: '5%',
      top: 'center'
    },
    series: [
      {
        name: '库存分布',
        type: 'pie',
        radius: ['40%', '70%'],
        avoidLabelOverlap: false,
        itemStyle: {
          borderRadius: 10,
          borderColor: '#fff',
          borderWidth: 2
        },
        label: {
          show: false
        },
        data: warehouseData.map(d => ({
          name: d.name,
          value: d.available + d.reserved
        }))
      }
    ]
  }

  inventoryChart.setOption(chartType.value === 'bar' ? barOption : pieOption)

  window.addEventListener('resize', () => {
    inventoryChart?.resize()
  })
}

const initTrendChart = () => {
  if (!trendChartRef.value) return

  trendChart = echarts.init(trendChartRef.value)

  const dates = []
  const inboundData = []
  const outboundData = []

  for (let i = 6; i >= 0; i--) {
    const date = new Date(Date.now() - i * 86400000)
    dates.push(date.toLocaleDateString('zh-CN'))
    inboundData.push(Math.floor(Math.random() * 5000) + 1000)
    outboundData.push(Math.floor(Math.random() * 4000) + 800)
  }

  const option = {
    tooltip: {
      trigger: 'axis'
    },
    legend: {
      data: ['入库量', '出库量']
    },
    grid: {
      left: '3%',
      right: '4%',
      bottom: '3%',
      containLabel: true
    },
    xAxis: {
      type: 'category',
      boundaryGap: false,
      data: dates
    },
    yAxis: {
      type: 'value'
    },
    series: [
      {
        name: '入库量',
        type: 'line',
        smooth: true,
        data: inboundData,
        itemStyle: { color: '#67C23A' },
        areaStyle: {
          color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color: 'rgba(103, 194, 58, 0.3)' },
            { offset: 1, color: 'rgba(103, 194, 58, 0.05)' }
          ])
        }
      },
      {
        name: '出库量',
        type: 'line',
        smooth: true,
        data: outboundData,
        itemStyle: { color: '#E6A23C' },
        areaStyle: {
          color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color: 'rgba(230, 162, 60, 0.3)' },
            { offset: 1, color: 'rgba(230, 162, 60, 0.05)' }
          ])
        }
      }
    ]
  }

  trendChart.setOption(option)

  window.addEventListener('resize', () => {
    trendChart?.resize()
  })
}

const refreshAlarms = () => {
  ElMessage.success('刷新成功')
  generateMockData()
}

const handleSyncNow = () => {
  ElMessage.info('正在同步库存数据...')
  setTimeout(() => {
    ElMessage.success('库存同步完成')
    generateMockData()
  }, 1500)
}

watch(chartType, () => {
  nextTick(() => {
    inventoryChart?.dispose()
    initInventoryChart()
  })
})

onMounted(() => {
  generateMockData()
  nextTick(() => {
    initInventoryChart()
    initTrendChart()
  })
})
</script>

<style scoped>
.inventory-dashboard {
  gap: 20px;
  display: flex;
  flex-direction: column;
}

.overview-card {
  padding: 0;
}

.card-content {
  display: flex;
  align-items: center;
  gap: 15px;
  padding: 10px;
}

.icon-box {
  width: 60px;
  height: 60px;
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #fff;
}

.icon-box.blue { background: linear-gradient(135deg, #409EFF, #66b1ff); }
.icon-box.green { background: linear-gradient(135deg, #67C23A, #85ce61); }
.icon-box.orange { background: linear-gradient(135deg, #E6A23C, #ebb563); }
.icon-box.red { background: linear-gradient(135deg, #F56C6C, #f78989); }

.info .value {
  font-size: 28px;
  font-weight: bold;
  color: #303133;
}

.info .value.success { color: #67C23A; }
.info .value.warning { color: #E6A23C; }
.info .value.danger { color: #F56C6C; }

.info .label {
  font-size: 14px;
  color: #909399;
  margin-top: 5px;
}

.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.chart-container {
  width: 100%;
}

.alarm-list {
  max-height: 400px;
  overflow-y: auto;
}

.alarm-item {
  border: 1px solid #ebeef5;
  border-radius: 8px;
  padding: 15px;
  margin-bottom: 10px;
}

.alarm-header {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}

.sku-code {
  font-weight: bold;
  color: #303133;
  font-family: monospace;
}

.alarm-body p {
  margin: 5px 0;
  color: #606266;
  font-size: 13px;
}

.stock-info .danger {
  color: #F56C6C;
  font-weight: bold;
}

.warehouse-info {
  color: #909399 !important;
}

.danger {
  color: #F56C6C;
  font-weight: bold;
}

.success {
  color: #67C23A;
  font-weight: bold;
}
</style>
