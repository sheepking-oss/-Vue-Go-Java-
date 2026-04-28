# 多仓库订单履约与库存同步平台 - 系统设计说明

## 一、系统架构

### 1.1 整体架构
```
┌─────────────────────────────────────────────────────────────────────────────┐
│                              前端层 (Vue 3)                                    │
│  ┌──────────┐ ┌──────────────┐ ┌──────────────┐ ┌──────────────┐          │
│  │ 订单列表  │ │ 仓库分配页面  │ │ 异常单处理   │ │ 库存看板     │          │
│  └──────────┘ └──────────────┘ └──────────────┘ └──────────────┘          │
└─────────────────────────────────────────────────────────────────────────────┘
                                      │
                                      ▼
┌─────────────────────────────────────────────────────────────────────────────┐
│                           API 网关 / 负载均衡                                  │
└─────────────────────────────────────────────────────────────────────────────┘
                                      │
                    ┌─────────────────┼─────────────────┐
                    ▼                 ▼                 ▼
┌───────────────────────┐ ┌───────────────────────┐ ┌───────────────────────┐
│   Java 订单服务        │ │   Go 库存服务         │ │   Go 仓库服务         │
│   (Port: 8081)         │ │   (Port: 8082)       │ │   (Port: 8082)       │
│  - 订单创建/拆单        │ │  - 库存预占/扣减      │ │  - 仓库分配/路由      │
│  - 状态流转            │ │  - 库存释放/调拨      │ │  - 仓库评分/距离计算  │
│  - 售后/对账           │ │  - 高并发锁机制       │ │  - 履约任务分发        │
│  - Saga 事务编排       │ │  - 分布式锁          │ │                        │
└───────────────────────┘ └───────────────────────┘ └───────────────────────┘
                    │                 │                 │
                    └─────────────────┼─────────────────┘
                                      ▼
┌─────────────────────────────────────────────────────────────────────────────┐
│                              基础设施层                                        │
│  ┌──────────┐ ┌──────────────┐ ┌──────────────┐ ┌──────────────┐          │
│  │ MySQL    │ │   Redis      │ │  RabbitMQ    │ │   Consul     │          │
│  │ (订单库)  │ │ (缓存/分布式锁)│ │ (消息队列)   │ │ (服务注册)   │          │
│  └──────────┘ └──────────────┘ └──────────────┘ └──────────────┘          │
│  ┌──────────┐                                                                │
│  │ MySQL    │                                                                │
│  │ (库存库)  │                                                                │
│  └──────────┘                                                                │
└─────────────────────────────────────────────────────────────────────────────┘
```

### 1.2 技术选型
| 层级 | 技术栈 | 用途 |
|------|--------|------|
| 前端 | Vue 3 + Vite + Element Plus + ECharts | 用户交互界面 |
| Java后端 | Spring Boot 3 + Spring Cloud + JPA | 订单管理、业务编排 |
| Go后端 | Gin + GORM + Go-Redis | 高并发库存操作、仓库路由 |
| 数据库 | MySQL 8.0 | 持久化存储 |
| 缓存/分布式锁 | Redis | 缓存、分布式锁、Session |
| 消息队列 | RabbitMQ | 异步解耦、事件驱动 |
| 服务注册 | Consul | 服务发现与注册 |

---

## 二、订单状态流转设计

### 2.1 状态定义
```
┌──────────┐    ┌──────────┐    ┌───────────┐    ┌──────────┐    ┌───────────┐
│ PENDING  │───▶│  SPLIT   │───▶│ ALLOCATED │───▶│ SHIPPING │───▶│ COMPLETED │
│  待处理   │    │  已拆单   │    │ 已分配仓库  │    │  发货中   │    │  已完成    │
└──────────┘    └──────────┘    └───────────┘    └──────────┘    └───────────┘
     │                │                │                 │
     │                │                │                 │
     ▼                ▼                ▼                 ▼
┌──────────┐    ┌──────────┐    ┌───────────┐    ┌───────────┐
│CANCELLED │    │CANCELLED │    │ CANCELLED │    │CANCELLED  │
│  已取消   │    │  已取消   │    │  已取消    │    │  已取消   │
└──────────┘    └──────────┘    └───────────┘    └───────────┘
     │                │                │                 │
     └────────────────┼────────────────┼─────────────────┘
                      ▼
               ┌───────────┐
               │ EXCEPTION │
               │   异常    │
               └───────────┘
```

### 2.2 状态流转规则
| 当前状态 | 允许流转到 | 说明 |
|---------|-----------|------|
| PENDING | SPLIT, ALLOCATED, CANCELLED, EXCEPTION | 待处理订单可拆单、分配或取消 |
| SPLIT | ALLOCATED, CANCELLED, EXCEPTION | 已拆单可分配或取消 |
| ALLOCATED | SHIPPING, CANCELLED, EXCEPTION | 已分配可发货或取消 |
| SHIPPING | COMPLETED, EXCEPTION | 发货中可完成或异常 |
| COMPLETED | 无 | 终态 |
| CANCELLED | 无 | 终态 |
| EXCEPTION | PENDING, ALLOCATED, CANCELLED | 异常可恢复或取消 |

---

## 三、数据一致性设计

### 3.1 高并发库存扣减机制

#### 方案：分布式锁 + 乐观锁（双重保障）

```
┌─────────────────────────────────────────────────────────────────┐
│                      库存扣减流程                                  │
├─────────────────────────────────────────────────────────────────┤
│                                                                 │
│  1. 获取分布式锁 (Redis SetNX)                                  │
│       └─► 锁粒度: warehouse_id + sku_code                       │
│       └─► 锁超时: 30秒 (防止死锁)                               │
│                                                                 │
│  2. 读取库存信息 + version                                       │
│       └─► 检查 available_stock >= 需求数量                      │
│                                                                 │
│  3. 执行扣减 (乐观锁校验)                                       │
│       UPDATE inventories                                       │
│       SET available_stock = available_stock - ?                │
│           reserved_stock = reserved_stock + ?                  │
│           version = version + 1                                │
│       WHERE id = ? AND version = ?                             │
│                                                                 │
│  4. 检查 RowsAffected                                           │
│       └─► 0: 乐观锁冲突，重试或返回失败                         │
│       └─► 1: 扣减成功                                          │
│                                                                 │
│  5. 释放分布式锁 (Lua脚本校验value一致性)                       │
│                                                                 │
└─────────────────────────────────────────────────────────────────┘
```

#### 核心代码实现 (Go)
```go
// 1. 获取分布式锁
lockKey := fmt.Sprintf("inventory:%d:%s", warehouseID, skuCode)
lock, ok, err := s.distLock.TryLock(ctx, lockKey, 30*time.Second)
if !ok {
    return errors.New("系统繁忙，请稍后重试")
}
defer s.distLock.Unlock(ctx, lock)

// 2. 乐观锁更新
result := tx.Model(&models.Inventory{}).
    Where("id = ? AND version = ?", inventory.ID, inventory.Version).
    Updates(map[string]interface{}{
        "available_stock": gorm.Expr("available_stock - ?", quantity),
        "reserved_stock":  gorm.Expr("reserved_stock + ?", quantity),
        "version":         gorm.Expr("version + 1"),
    })

if result.RowsAffected == 0 {
    return errors.New("乐观锁冲突，请重试")
}
```

### 3.2 Saga 分布式事务模式

#### 订单创建 Saga 流程
```
┌─────────────────────────────────────────────────────────────────────────────┐
│                        Saga 事务: ORDER_CREATE                                │
├─────────────────────────────────────────────────────────────────────────────┤
│                                                                              │
│   Step 1: create_order                                                      │
│   ├─ Action: 创建订单记录 (order_db)                                         │
│   └─ Compensation: 删除订单记录                                              │
│                                                                              │
│   Step 2: allocate_warehouse                                                │
│   ├─ Action: 调用 Go 服务分配仓库                                           │
│   └─ Compensation: 无 (仓库分配无持久化状态)                                 │
│                                                                              │
│   Step 3: split_order (可选)                                                │
│   ├─ Action: 拆单 (跨仓库商品)                                               │
│   └─ Compensation: 删除子订单                                                │
│                                                                              │
│   Step 4: pre_occupy_inventory                                              │
│   ├─ Action: 调用 Go 服务预占库存 (Redis + MySQL)                            │
│   └─ Compensation: 释放库存预占                                              │
│                                                                              │
└─────────────────────────────────────────────────────────────────────────────┘
```

#### 订单取消 Saga 流程
```
┌─────────────────────────────────────────────────────────────────────────────┐
│                        Saga 事务: ORDER_CANCEL                                │
├─────────────────────────────────────────────────────────────────────────────┤
│                                                                              │
│   Step 1: update_order_status                                               │
│   ├─ Action: 更新订单状态为 CANCELLED                                        │
│   └─ Compensation: 恢复原状态 (仅必要时)                                     │
│                                                                              │
│   Step 2: release_inventory                                                 │
│   ├─ Action: 调用 Go 服务释放库存                                            │
│   └─ Compensation: 重新预占库存                                              │
│                                                                              │
└─────────────────────────────────────────────────────────────────────────────┘
```

#### Saga 状态定义
| 状态 | 说明 |
|------|------|
| STARTED | 事务已开始 |
| PROCESSING | 执行中 |
| COMPLETED | 已完成 |
| COMPENSATING | 补偿中 |
| COMPENSATED | 已补偿 |
| FAILED | 失败 |

### 3.3 本地消息表 + 消息队列

#### 事件发布流程
```
┌─────────────┐     ┌─────────────┐     ┌─────────────┐     ┌─────────────┐
│  业务操作    │────▶│  写入本地消息 │────▶│  发送MQ消息  │────▶│  消费者处理  │
│  (订单创建)  │     │   (事务内)   │     │  (事务后)    │     │  (异步)     │
└─────────────┘     └─────────────┘     └─────────────┘     └─────────────┘
                                                         │
                                              ┌──────────┴──────────┐
                                              ▼                     ▼
                                       ┌─────────────┐       ┌─────────────┐
                                       │  处理成功    │       │  处理失败    │
                                       │  确认消息    │       │  重试/死信   │
                                       └─────────────┘       └─────────────┘
```

#### 消息事件定义
| 事件 | Exchange | Routing Key | 消费者 | 说明 |
|------|----------|-------------|--------|------|
| OrderCreated | order.exchange | order.created | 库存服务、仓库服务 | 订单创建事件 |
| InventoryDeduct | inventory.exchange | inventory.deduct | 库存服务 | 库存扣减事件 |
| InventoryRelease | inventory.exchange | inventory.release | 库存服务 | 库存释放事件 |
| ExceptionCreated | exception.exchange | exception.created | 异常处理服务 | 异常创建事件 |

### 3.4 数据一致性保障总结

| 场景 | 方案 | 特点 |
|------|------|------|
| 单点库存扣减 | Redis分布式锁 + MySQL乐观锁 | 高性能、高可用、防并发 |
| 批量库存扣减 | Redis MultiLock 批量锁 | 避免死锁、保证原子性 |
| 跨服务事务 | Saga 编排模式 | 最终一致性、可补偿 |
| 异步解耦 | RabbitMQ + 死信队列 | 异步处理、失败重试 |
| 状态流转 | 状态机校验 + 乐观锁 | 防止非法状态变更 |

---

## 四、核心 API 设计

### 4.1 Java 订单服务 API (Port: 8081)

#### 订单管理
| 方法 | 路径 | 说明 |
|------|------|------|
| POST | /api/orders | 创建订单 (Saga事务) |
| GET | /api/orders | 查询订单列表 |
| GET | /api/orders/{orderNo} | 查询订单详情 |
| GET | /api/orders/{orderNo}/status-history | 查询订单状态历史 |
| POST | /api/orders/{orderNo}/cancel | 取消订单 (Saga事务) |
| GET | /api/orders/statistics | 获取订单统计 |

#### 异常管理
| 方法 | 路径 | 说明 |
|------|------|------|
| GET | /api/orders/exception-orders | 查询异常单列表 |
| GET | /api/orders/exceptions/{id} | 查询异常详情 |
| POST | /api/orders/exceptions/{id}/handle | 处理异常 |
| POST | /api/orders/exceptions/{id}/escalate | 升级异常 |

### 4.2 Go 库存服务 API (Port: 8082)

#### 库存操作
| 方法 | 路径 | 说明 |
|------|------|------|
| POST | /api/inventory/pre-occupy | 库存预占 |
| POST | /api/inventory/batch-pre-occupy | 批量预占 |
| POST | /api/inventory/deduct | 库存扣减 |
| POST | /api/inventory/release | 库存释放 |
| POST | /api/inventory/transfer | 库存调拨 |

#### 库存查询
| 方法 | 路径 | 说明 |
|------|------|------|
| GET | /api/inventory/inventories | 查询库存列表 |
| GET | /api/inventory/inventories/{warehouseId}/sku/{skuCode} | 查询指定SKU库存 |
| GET | /api/inventory/summary | 获取库存汇总 |

#### 仓库服务
| 方法 | 路径 | 说明 |
|------|------|------|
| POST | /api/warehouse/allocate | 仓库分配 |
| GET | /api/warehouse/warehouses | 查询仓库列表 |
| GET | /api/warehouse/warehouses/{id} | 查询仓库详情 |
| GET | /api/warehouse/warehouses/{id}/capacity | 查询仓库容量 |

---

## 五、部署架构

### 5.1 Docker Compose 编排
```yaml
services:
  # 数据库
  mysql-order: ...    # 订单库 Port: 3306
  mysql-inventory: ... # 库存库 Port: 3307
  
  # 缓存/分布式锁
  redis: ...          # Port: 6379
  
  # 消息队列
  rabbitmq: ...       # Port: 5672, 15672
  
  # 服务注册
  consul: ...         # Port: 8500
```

### 5.2 启动顺序
1. 启动基础设施 (MySQL, Redis, RabbitMQ, Consul)
2. 执行数据库初始化脚本
3. 启动 Go 库存服务 (Port: 8082)
4. 启动 Java 订单服务 (Port: 8081)
5. 启动 Vue 前端 (Port: 3000)

---

## 六、扩展与优化

### 6.1 高可用扩展
- 数据库主从复制 + 读写分离
- Redis 集群模式
- RabbitMQ 镜像队列
- 服务多实例部署 + 负载均衡

### 6.2 性能优化
- 库存热点数据 Redis 缓存
- 异步批量扣减 (削峰填谷)
- 分库分表 (按订单号/仓库ID)
- 预占库存定时清理 (定时任务)

### 6.3 监控与告警
- 订单状态监控
- 库存水位监控
- 异常单告警
- Saga 事务失败告警
- 服务健康检查
