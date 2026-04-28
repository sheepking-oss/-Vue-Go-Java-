<template>
  <div class="fulfillment-stats">
    <el-card class="time-filter-card">
      <el-form :inline="true" :model="filterForm">
        <el-form-item label="时间范围">
          <el-date-picker
            v-model="filterForm.dateRange"
            type="daterange"
            range-separator="至"
            start-placeholder="开始日期"
            end-placeholder="结束日期"
            value-format="YYYY-MM-DD"
          />
        </el-form-item>
        <el-form-item label="仓库">
          <el-select v-model="filterForm.warehouseId" placeholder="全部仓库" clearable>
            <el-option
              v-for="wh in warehouseList"
              :key="wh.id"
              :label="wh.name"
              :value="wh.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="handleSearch">查询</el-button>
          <el-button @click="handleReset">重置</el-button>
        </el-form-item>
      </el-form>
    </el-card>

    <el-row :gutter="20" style="margin-top: 20px">
      <el-col :span="4">
        <el-card class="stat-card">
          <div class="stat-box">
            <div class="stat-value big">{{ stats.totalOrders }}</div>
            <div class="stat-label">总订单数</div>
          </div>
        </el-card>
      </el-col>
      <el-col :span="4">
        <el-card class="stat-card">
          <div class="stat-box">
            <div class="stat-value big green">{{ stats.completedRate }}%</div>
            <div class="stat-label">完成率</div>
          </div>
        </el-card>
      </el-col>
      <el-col :span="4">
        <el-card class="stat-card">
          <div class="stat-box">
            <div class="stat-value big">{{ stats.avgFulfillTime }}h</div>
            <div class="stat-label">平均履约时长</div>
          </div>
        </el-card>
      </el-col>
      <el-col :span="4">
        <el-card class="stat-card">
          <div class="stat-box">
            <div class="stat-value big blue">{{ stats.onTimeRate }}%</div>
            <div class="stat-label">准时履约率</div>
          </div>
        </el-card>
      </el-col>
      <el-col :span="4">
        <el-card class="stat-card">
          <div class="stat-box">
            <div class="stat-value big warning">{{ stats.avgDelayTime }}h</div>
            <div class="stat-label">平均延误时长</div>
          </div>
        </el-card>
      </el-col>
      <el-col :span="4">
        <el-card class="stat-card">
          <div class="stat-box">
            <div class="stat-value big danger">{{ stats.exceptionRate }}%</div>
            <div class="stat-label">异常率</div>
          </div>
        </el-card>
      </el-col>
    </el-row>

    <el-row :gutter="20" style="margin-top: 20px">
      <el-col :span="12">
        <el-card>
          <template #header>
            <span>履约时效趋势</span>
          </template>
          <div ref="trendChartRef" class="chart-container" style="height: 350px"></div>
        </el-card>
      </el-col>

      <el-col :span="12">
        <el-card>
          <template #header>
            <span>各仓库履约对比</span>
          </template>
          <div ref="warehouseChartRef" class="chart-container" style="height: 350px"></div>
        </el-card>
      </el-col>
    </el-row>

    <el-row :gutter="20" style="margin-top: 20px">
      <el-col :span="8">
        <el-card>
          <template #header>
            <span>订单状态分布</span>
          </template>
          <div ref="statusChartRef" class="chart-container" style="height: 300px"></div>
        </el-card>
      </el-col>

      <el-col :span="16">
        <el-card>
          <template #header>
            <span>履约时效详情</span>
          </template>
          <el-table :data="fulfillmentList" border stripe size="small">
            <el-table-column prop="orderNo" label="订单号" width="180" />
            <el-table-column prop="userName" label="用户" width="100" />
            <el-table-column prop="warehouseName" label="发货仓库" width="100" />
            <el-table-column prop="createTime" label="下单时间" width="160" />
            <el-table-column prop="allocateTime" label="分配时间" width="160" />
            <el-table-column prop="shipTime" label="发货时间" width="160" />
            <el-table-column prop="fulfillTime" label="履约时长" width="100">
              <template #default="{ row }">
                <span :class="row.fulfillTime > 24 ? 'danger' : 'success'">
                  {{ row.fulfillTime }}小时
                </span>
              </template>
            </el-table-column>
            <el-table-column prop="status" label="状态" width="100">
              <template #default="{ row }">
                <el-tag :type="row.status === 'COMPLETED' ? 'success' : 'warning'" size="small">
                  {{ row.status === 'COMPLETED' ? '已完成' : '进行中' }}
                </el-tag>
              </template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted, nextTick } from 'vue'
import * as echarts from 'echarts'
import * as fulfillmentApi from '@/api/fulfillment'

const trendChartRef = ref(null)
const warehouseChartRef = ref(null)
const statusChartRef = ref(null)

let trendChart = null
let warehouseChart = null
let statusChart = null

const filterForm = reactive({
  dateRange: [],
  warehouseId: null
})

const warehouseList = ref([
  { id: 1, name: '北京仓' },
  { id: 2, name: '上海仓' },
  { id: 3, name: '广州仓' },
  { id: 4, name: '深圳仓' },
  { id: 5, name: '成都仓' }
])

const stats = reactive({
  totalOrders: 0,
  completedRate: 0,
  avgFulfillTime: 0,
  onTimeRate: 0,
  avgDelayTime: 0,
  exceptionRate: 0
})

const fulfillmentList = ref([])

const generateMockData = () => {
  stats.totalOrders = 12568
  stats.completedRate = 95.2
  stats.avgFulfillTime = 18.5
  stats.onTimeRate = 88.6
  stats.avgDelayTime = 6.2
  stats.exceptionRate = 2.3

  const warehouses = ['北京仓', '上海仓', '广州仓', '深圳仓', '成都仓']
  const usernames = ['张三', '李四', '王五', '赵六', '钱七', '孙八', '周九', '吴十']

  fulfillmentList.value = Array.from({ length: 10 }, (_, i) => {
    const createTime = new Date(Date.now() - Math.random() * 86400000 * 7)
    const allocateTime = new Date(createTime.getTime() + Math.random() * 3600000 * 4)
    const shipTime = new Date(allocateTime.getTime() + Math.random() * 3600000 * 20)
    const fulfillTime = Math.floor((shipTime.getTime() - createTime.getTime()) / 3600000)

    return {
      id: i + 1,
      orderNo: `ORD${Date.now()}${String(i).padStart(6, '0')}`,
      userName: usernames[i % usernames.length],
      warehouseName: warehouses[i % warehouses.length],
      createTime: createTime.toISOString().slice(0, 19).replace('T', ' '),
      allocateTime: allocateTime.toISOString().slice(0, 19).replace('T', ' '),
      shipTime: shipTime.toISOString().slice(0, 19).replace('T', ' '),
      fulfillTime,
      status: i % 5 === 0 ? 'IN_PROGRESS' : 'COMPLETED'
    }
  })
}

const initTrendChart = () => {
  if (!trendChartRef.value) return

  trendChart = echarts.init(trendChartRef.value)

  const dates = []
  const avgTimeData = []
  const onTimeRateData = []

  for (let i = 6; i >= 0; i--) {
    const date = new Date(Date.now() - i * 86400000)
    dates.push(date.toLocaleDateString('zh-CN'))
    avgTimeData.push(Math.floor(Math.random() * 10) + 12)
    onTimeRateData.push(Math.floor(Math.random() * 15) + 80)
  }

  const option = {
    tooltip: {
      trigger: 'axis'
    },
    legend: {
      data: ['平均履约时长(小时)', '准时履约率(%)']
    },
    grid: {
      left: '3%',
      right: '4%',
      bottom: '3%',
      containLabel: true
    },
    xAxis: {
      type: 'category',
      data: dates
    },
    yAxis: [
      {
        type: 'value',
        name: '时长(小时)',
        position: 'left'
      },
      {
        type: 'value',
        name: '比率(%)',
        position: 'right',
        min: 0,
        max: 100
      }
    ],
    series: [
      {
        name: '平均履约时长(小时)',
        type: 'line',
        smooth: true,
        data: avgTimeData,
        itemStyle: { color: '#409EFF' },
        yAxisIndex: 0
      },
      {
        name: '准时履约率(%)',
        type: 'line',
        smooth: true,
        data: onTimeRateData,
        itemStyle: { color: '#67C23A' },
        yAxisIndex: 1
      }
    ]
  }

  trendChart.setOption(option)

  window.addEventListener('resize', () => {
    trendChart?.resize()
  })
}

const initWarehouseChart = () => {
  if (!warehouseChartRef.value) return

  warehouseChart = echarts.init(warehouseChartRef.value)

  const warehouseData = warehouseList.value.map(wh => ({
    name: wh.name,
    avgTime: Math.floor(Math.random() * 10) + 15,
    orderCount: Math.floor(Math.random() * 5000) + 1000,
    onTimeRate: Math.floor(Math.random() * 15) + 82
  }))

  const option = {
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' }
    },
    legend: {
      data: ['平均履约时长(小时)', '订单数']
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
    yAxis: [
      {
        type: 'value',
        name: '时长(小时)',
        position: 'left'
      },
      {
        type: 'value',
        name: '订单数',
        position: 'right'
      }
    ],
    series: [
      {
        name: '平均履约时长(小时)',
        type: 'bar',
        data: warehouseData.map(d => d.avgTime),
        itemStyle: { color: '#409EFF' },
        yAxisIndex: 0
      },
      {
        name: '订单数',
        type: 'line',
        data: warehouseData.map(d => d.orderCount),
        itemStyle: { color: '#E6A23C' },
        yAxisIndex: 1
      }
    ]
  }

  warehouseChart.setOption(option)

  window.addEventListener('resize', () => {
    warehouseChart?.resize()
  })
}

const initStatusChart = () => {
  if (!statusChartRef.value) return

  statusChart = echarts.init(statusChartRef.value)

  const option = {
    tooltip: {
      trigger: 'item',
      formatter: '{a} <br/>{b}: {c} ({d}%)'
    },
    legend: {
      orient: 'horizontal',
      bottom: '0%'
    },
    series: [
      {
        name: '订单状态',
        type: 'pie',
        radius: ['40%', '70%'],
        avoidLabelOverlap: false,
        itemStyle: {
          borderRadius: 10,
          borderColor: '#fff',
          borderWidth: 2
        },
        label: {
          show: true,
          position: 'center'
        },
        emphasis: {
          label: {
            show: true,
            fontSize: '16',
            fontWeight: 'bold'
          }
        },
        data: [
          { value: 234, name: '待处理', itemStyle: { color: '#E6A23C' } },
          { value: 567, name: '仓库分配', itemStyle: { color: '#409EFF' } },
          { value: 890, name: '发货中', itemStyle: { color: '#909399' } },
          { value: 10890, name: '已完成', itemStyle: { color: '#67C23A' } },
          { value: 87, name: '异常', itemStyle: { color: '#F56C6C' } }
        ]
      }
    ]
  }

  statusChart.setOption(option)

  window.addEventListener('resize', () => {
    statusChart?.resize()
  })
}

const handleSearch = () => {
  generateMockData()
}

const handleReset = () => {
  filterForm.dateRange = []
  filterForm.warehouseId = null
  generateMockData()
}

onMounted(() => {
  generateMockData()
  nextTick(() => {
    initTrendChart()
    initWarehouseChart()
    initStatusChart()
  })
})
</script>

<style scoped>
.fulfillment-stats {
  gap: 20px;
  display: flex;
  flex-direction: column;
}

.time-filter-card {
  margin-bottom: 0;
}

.stat-card {
  padding: 0;
}

.stat-box {
  text-align: center;
  padding: 10px;
}

.stat-value {
  font-size: 24px;
  font-weight: bold;
  color: #303133;
}

.stat-value.big {
  font-size: 32px;
}

.stat-value.green { color: #67C23A; }
.stat-value.blue { color: #409EFF; }
.stat-value.warning { color: #E6A23C; }
.stat-value.danger { color: #F56C6C; }

.stat-label {
  font-size: 14px;
  color: #909399;
  margin-top: 8px;
}

.chart-container {
  width: 100%;
}

.success {
  color: #67C23A;
  font-weight: bold;
}

.danger {
  color: #F56C6C;
  font-weight: bold;
}
</style>
