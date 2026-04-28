<template>
  <el-container class="app-container">
    <el-aside width="200px" class="aside">
      <div class="logo">
        <el-icon size="28"><Goods /></el-icon>
        <span>订单履约平台</span>
      </div>
      <el-menu
        :default-active="activeMenu"
        router
        class="menu"
        background-color="#304156"
        text-color="#bfcbd9"
        active-text-color="#409EFF"
      >
        <el-menu-item index="/orders">
          <el-icon><Document /></el-icon>
          <span>订单列表</span>
        </el-menu-item>
        <el-menu-item index="/warehouse-allocation">
          <el-icon><OfficeBuilding /></el-icon>
          <span>仓库分配</span>
        </el-menu-item>
        <el-menu-item index="/exception-orders">
          <el-icon><Warning /></el-icon>
          <span>异常单处理</span>
        </el-menu-item>
        <el-menu-item index="/inventory-dashboard">
          <el-icon><DataBoard /></el-icon>
          <span>库存看板</span>
        </el-menu-item>
        <el-menu-item index="/fulfillment-stats">
          <el-icon><TrendCharts /></el-icon>
          <span>履约时效统计</span>
        </el-menu-item>
      </el-menu>
    </el-aside>
    <el-container>
      <el-header class="header">
        <div class="breadcrumb">
          <el-breadcrumb separator="/">
            <el-breadcrumb-item v-for="item in breadcrumbs" :key="item.path">
              {{ item.name }}
            </el-breadcrumb-item>
          </el-breadcrumb>
        </div>
        <div class="user-info">
          <el-avatar :size="32" icon="User" />
          <span>管理员</span>
        </div>
      </el-header>
      <el-main class="main">
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup>
import { computed } from 'vue'
import { useRoute } from 'vue-router'

const route = useRoute()

const activeMenu = computed(() => route.path)

const breadcrumbs = computed(() => {
  const map = {
    '/orders': { name: '订单列表', path: '/orders' },
    '/warehouse-allocation': { name: '仓库分配', path: '/warehouse-allocation' },
    '/exception-orders': { name: '异常单处理', path: '/exception-orders' },
    '/inventory-dashboard': { name: '库存看板', path: '/inventory-dashboard' },
    '/fulfillment-stats': { name: '履约时效统计', path: '/fulfillment-stats' }
  }
  return [
    { name: '首页', path: '/' },
    map[route.path] || { name: route.name, path: route.path }
  ]
})
</script>

<style>
* {
  margin: 0;
  padding: 0;
  box-sizing: border-box;
}

html, body, #app {
  height: 100%;
}

.app-container {
  height: 100%;
}

.aside {
  background-color: #304156;
  display: flex;
  flex-direction: column;
}

.logo {
  height: 60px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  color: #fff;
  font-size: 18px;
  font-weight: bold;
  border-bottom: 1px solid #3a4a5b;
}

.menu {
  border-right: none;
}

.header {
  background: #fff;
  border-bottom: 1px solid #e4e7ed;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 20px;
}

.user-info {
  display: flex;
  align-items: center;
  gap: 10px;
}

.main {
  background: #f0f2f5;
  padding: 20px;
}
</style>
