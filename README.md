# 多仓库订单履约与库存同步平台

这是一个面向多仓发货场景的订单履约平台，采用 **Vue 3 + Go + Java** 微服务架构，重点实现高并发库存扣减、订单状态流转和多服务数据一致性设计。

## 系统架构

```
┌─────────────────────────────────────────────────────────────────────────┐
│                           前端层 (Vue 3 + Element Plus)                   │
│  ┌──────────┐ ┌──────────────┐ ┌──────────────┐ ┌──────────────┐      │
│  │ 订单列表  │ │ 仓库分配页面  │ │ 异常单处理   │ │ 库存看板     │      │
│  └──────────┘ └──────────────┘ └──────────────┘ └──────────────┘      │
└─────────────────────────────────────────────────────────────────────────┘
                                    │
                    ┌───────────────┼───────────────┐
                    ▼               ▼               ▼
┌───────────────────────┐ ┌───────────────────────┐ ┌───────────────────────┐
│   Java 订单服务        │ │   Go 库存服务         │ │   Go 仓库服务         │
│   (Port: 8081)         │ │   (Port: 8082)       │ │   (Port: 8082)       │
│  - 订单创建/拆单        │ │  - 库存预占/扣减      │ │  - 仓库分配/路由      │
│  - 状态流转/校验        │ │  - 库存释放/调拨      │ │  - 仓库评分/距离计算  │
│  - 售后/对账           │ │  - 分布式锁           │ │  - 履约任务分发        │
│  - Saga 事务编排       │ │  - 乐观锁             │ │                        │
└───────────────────────┘ └───────────────────────┘ └───────────────────────┘
                    │               │               │
                    └───────────────┼───────────────┘
                                    ▼
┌─────────────────────────────────────────────────────────────────────────┐
│                            基础设施层                                     │
│  ┌──────────┐ ┌──────────────┐ ┌──────────────┐ ┌──────────────┐      │
│  │ MySQL    │ │   Redis      │ │  RabbitMQ    │ │   Consul     │      │
│  │ (订单库)  │ │ (缓存/分布式锁)│ │ (消息队列)   │ │ (服务注册)   │      │
│  └──────────┘ └──────────────┘ └──────────────┘ └──────────────┘      │
└─────────────────────────────────────────────────────────────────────────┘
```

## 核心功能

### 1. 订单管理
- 订单创建与拆单（跨仓库商品自动拆单）
- 订单状态流转（状态机校验）
- 订单取消与回滚
- 订单状态历史追踪

### 2. 仓库管理
- 智能仓库分配（距离、库存、负载综合评分）
- 仓库容量管理
- 仓库列表查询与维护

### 3. 库存管理
- **高并发库存扣减**：Redis分布式锁 + MySQL乐观锁双重保障
- 库存预占与释放
- 库存调拨
- 库存同步看板
- 过期预占自动清理

### 4. 异常处理
- 异常单创建与分类
- 异常单处理与升级
- 异常统计与监控

### 5. 履约统计
- 订单状态分布
- 履约时效趋势
- 各仓库履约对比
- 准时履约率统计

## 技术亮点

### 高并发库存扣减设计
```go
// 1. 获取 Redis 分布式锁
lockKey := fmt.Sprintf("inventory:%d:%s", warehouseID, skuCode)
lock, ok, err := s.distLock.TryLock(ctx, lockKey, 30*time.Second)

// 2. 乐观锁更新
result := tx.Model(&models.Inventory{}).
    Where("id = ? AND version = ?", inventory.ID, inventory.Version).
    Updates(map[string]interface{}{
        "available_stock": gorm.Expr("available_stock - ?", quantity),
        "reserved_stock":  gorm.Expr("reserved_stock + ?", quantity),
        "version":         gorm.Expr("version + 1"),
    })

// 3. 检查 RowsAffected 处理冲突
if result.RowsAffected == 0 {
    return errors.New("乐观锁冲突，请重试")
}
```

### Saga 分布式事务
```java
// 订单创建 Saga 流程
// Step 1: create_order      - 创建订单
// Step 2: allocate_warehouse - 分配仓库
// Step 3: split_order       - 拆单（可选）
// Step 4: pre_occupy        - 预占库存

// 每个步骤都有对应的 Compensation 补偿操作
// 失败时按逆序执行补偿，保证数据最终一致性
```

### 订单状态机
```java
// 状态流转规则校验
public static boolean canTransition(String from, String to) {
    return switch (fromStatus) {
        case PENDING -> toStatus == SPLIT || toStatus == ALLOCATED || toStatus == CANCELLED;
        case ALLOCATED -> toStatus == SHIPPING || toStatus == CANCELLED;
        case SHIPPING -> toStatus == COMPLETED;
        default -> false; // 终态不可流转
    };
}
```

## 项目结构

```
-Vue-Go-Java-/
├── frontend/                    # Vue 3 前端
│   ├── src/
│   │   ├── api/                # API 接口
│   │   │   ├── order.js        # 订单接口
│   │   │   ├── inventory.js    # 库存接口
│   │   │   ├── warehouse.js    # 仓库接口
│   │   │   └── fulfillment.js  # 履约接口
│   │   ├── views/              # 页面组件
│   │   │   ├── OrderList.vue        # 订单列表
│   │   │   ├── WarehouseAllocation.vue # 仓库分配
│   │   │   ├── ExceptionOrders.vue   # 异常单处理
│   │   │   ├── InventoryDashboard.vue # 库存看板
│   │   │   └── FulfillmentStats.vue  # 履约统计
│   │   ├── router/             # 路由配置
│   │   ├── utils/              # 工具类
│   │   ├── App.vue
│   │   └── main.js
│   ├── package.json
│   ├── vite.config.js
│   └── index.html
├── backend-go/                  # Go 后端服务
│   ├── cmd/
│   │   └── main.go              # 主入口
│   ├── config/
│   │   ├── config.go            # 配置加载
│   │   └── config.yaml          # 配置文件
│   ├── handler/
│   │   ├── inventory_handler.go # 库存处理器
│   │   └── warehouse_handler.go # 仓库处理器
│   ├── models/
│   │   └── models.go            # 数据模型
│   ├── pkg/
│   │   └── lock/
│   │       └── distributed_lock.go # 分布式锁
│   ├── router/
│   │   └── router.go            # 路由配置
│   ├── service/
│   │   ├── inventory_service.go # 库存服务
│   │   └── warehouse_service.go # 仓库服务
│   └── go.mod
├── backend-java/                # Java 后端服务
│   ├── src/main/
│   │   ├── java/com/fulfillment/
│   │   │   ├── client/          # Feign 客户端
│   │   │   ├── config/          # 配置类
│   │   │   ├── controller/      # 控制器
│   │   │   ├── dto/             # 数据传输对象
│   │   │   ├── entity/          # 实体类
│   │   │   ├── enums/           # 枚举类
│   │   │   ├── repository/      # 数据访问层
│   │   │   └── service/         # 业务逻辑层
│   │   └── resources/
│   │       └── application.yml  # 配置文件
│   └── pom.xml
├── scripts/                     # 数据库脚本
│   ├── init_order_db.sql        # 订单库初始化
│   └── init_inventory_db.sql    # 库存库初始化
├── docs/
│   └── SYSTEM_DESIGN.md         # 系统设计文档
├── docker-compose.yml           # Docker 编排
└── README.md
```

## 快速启动

### 环境要求
- Node.js >= 18
- Go >= 1.21
- Java >= 17
- MySQL >= 8.0
- Redis >= 7
- RabbitMQ >= 3.12

### 步骤 1: 启动基础设施
```bash
# 使用 Docker Compose 启动 MySQL、Redis、RabbitMQ、Consul
docker-compose up -d
```

### 步骤 2: 初始化数据库
```bash
# 执行订单库初始化脚本
mysql -u root -p < scripts/init_order_db.sql

# 执行库存库初始化脚本
mysql -u root -p < scripts/init_inventory_db.sql
```

### 步骤 3: 启动 Go 后端服务
```bash
cd backend-go

# 下载依赖
go mod download

# 运行服务
go run cmd/main.go

# 服务地址: http://localhost:8082
```

### 步骤 4: 启动 Java 后端服务
```bash
cd backend-java

# 使用 Maven 构建
mvn clean package

# 运行服务
java -jar target/order-service-1.0.0.jar

# 服务地址: http://localhost:8081
```

### 步骤 5: 启动 Vue 前端
```bash
cd frontend

# 安装依赖
npm install

# 启动开发服务器
npm run dev

# 访问地址: http://localhost:3000
```

## API 文档

### Java 订单服务 (Port: 8081)

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | /api/orders | 创建订单 |
| GET | /api/orders | 订单列表 |
| GET | /api/orders/{orderNo} | 订单详情 |
| POST | /api/orders/{orderNo}/cancel | 取消订单 |
| GET | /api/orders/exception-orders | 异常单列表 |

### Go 库存服务 (Port: 8082)

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | /api/inventory/pre-occupy | 库存预占 |
| POST | /api/inventory/deduct | 库存扣减 |
| POST | /api/inventory/release | 库存释放 |
| POST | /api/warehouse/allocate | 仓库分配 |
| GET | /api/inventory/summary | 库存汇总 |

## 核心设计模式

| 模式 | 应用场景 |
|------|----------|
| **Saga 编排模式** | 分布式事务（订单创建、取消） |
| **分布式锁** | 高并发库存扣减 |
| **乐观锁** | 库存更新防冲突 |
| **状态机** | 订单状态流转校验 |
| **消息队列** | 异步解耦、事件驱动 |
| **本地消息表** | 可靠消息投递 |

## 扩展建议

### 高可用
- 数据库主从复制 + 读写分离
- Redis 集群模式
- RabbitMQ 镜像队列
- 服务多实例部署

### 性能优化
- 库存热点数据 Redis 缓存
- 异步批量扣减
- 分库分表
- 连接池优化

### 监控告警
- 订单状态监控
- 库存水位监控
- Saga 事务失败告警
- 服务健康检查

## License

MIT
