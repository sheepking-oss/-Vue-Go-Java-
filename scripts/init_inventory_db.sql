-- 库存数据库初始化脚本
-- 数据库: inventory_db

CREATE DATABASE IF NOT EXISTS inventory_db DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

USE inventory_db;

-- 仓库表
CREATE TABLE IF NOT EXISTS warehouses (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    code VARCHAR(50) NOT NULL UNIQUE,
    province VARCHAR(50),
    city VARCHAR(50),
    address VARCHAR(500),
    latitude DECIMAL(10, 7),
    longitude DECIMAL(10, 7),
    capacity INT NOT NULL DEFAULT 0,
    used_capacity INT NOT NULL DEFAULT 0,
    status TINYINT NOT NULL DEFAULT 1 COMMENT '1-正常, 0-停用',
    priority INT NOT NULL DEFAULT 0,
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted_at DATETIME,
    INDEX idx_code (code),
    INDEX idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 库存表
CREATE TABLE IF NOT EXISTS inventories (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    warehouse_id BIGINT NOT NULL,
    sku_code VARCHAR(50) NOT NULL,
    sku_name VARCHAR(200),
    available_stock INT NOT NULL DEFAULT 0,
    reserved_stock INT NOT NULL DEFAULT 0,
    total_stock INT NOT NULL DEFAULT 0,
    locked_stock INT NOT NULL DEFAULT 0,
    version INT NOT NULL DEFAULT 1,
    safe_stock INT NOT NULL DEFAULT 0,
    status TINYINT NOT NULL DEFAULT 1,
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted_at DATETIME,
    UNIQUE INDEX idx_warehouse_sku (warehouse_id, sku_code),
    INDEX idx_sku_code (sku_code),
    INDEX idx_warehouse_id (warehouse_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 预占库存表
CREATE TABLE IF NOT EXISTS pre_occupy_stocks (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    occupy_no VARCHAR(50) NOT NULL UNIQUE,
    order_no VARCHAR(50) NOT NULL,
    order_item_id BIGINT NOT NULL,
    warehouse_id BIGINT NOT NULL,
    sku_code VARCHAR(50) NOT NULL,
    quantity INT NOT NULL,
    status TINYINT NOT NULL DEFAULT 1 COMMENT '1-预占中, 2-已释放, 3-已扣减, 4-已过期',
    expire_at DATETIME NOT NULL,
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted_at DATETIME,
    INDEX idx_occupy_no (occupy_no),
    INDEX idx_order_no (order_no),
    INDEX idx_warehouse_sku (warehouse_id, sku_code),
    INDEX idx_expire_at (expire_at),
    INDEX idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 库存变更日志表
CREATE TABLE IF NOT EXISTS inventory_logs (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    log_no VARCHAR(50) NOT NULL UNIQUE,
    warehouse_id BIGINT NOT NULL,
    sku_code VARCHAR(50) NOT NULL,
    type VARCHAR(20) NOT NULL COMMENT 'INBOUND-入库, OUTBOUND-出库, ADJUST-调整, TRANSFER-调拨, PRE_OCCUPY-预占, RELEASE-释放',
    source VARCHAR(20) NOT NULL COMMENT 'ORDER-订单, WMS-WMS同步, MANUAL-手动调整, SYSTEM-系统自动',
    order_no VARCHAR(50),
    before_stock INT NOT NULL,
    after_stock INT NOT NULL,
    quantity INT NOT NULL,
    operator_type VARCHAR(20),
    operator_id BIGINT,
    remark VARCHAR(500),
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_log_no (log_no),
    INDEX idx_warehouse_sku (warehouse_id, sku_code),
    INDEX idx_order_no (order_no),
    INDEX idx_create_time (create_time),
    INDEX idx_type (type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 插入测试仓库数据
INSERT INTO warehouses (name, code, province, city, address, latitude, longitude, capacity, used_capacity, status, priority, create_time)
VALUES 
('北京仓', 'WH-BJ-001', '北京市', '北京市', '北京市朝阳区xxx物流园', 39.9042, 116.4074, 100000, 45000, 1, 100, NOW()),
('上海仓', 'WH-SH-001', '上海市', '上海市', '上海市浦东新区xxx物流园', 31.2304, 121.4737, 150000, 68000, 1, 95, NOW()),
('广州仓', 'WH-GZ-001', '广东省', '广州市', '广州市天河区xxx物流园', 23.1291, 113.2644, 120000, 52000, 1, 90, NOW()),
('深圳仓', 'WH-SZ-001', '广东省', '深圳市', '深圳市南山区xxx物流园', 22.5431, 114.0579, 80000, 35000, 1, 85, NOW()),
('成都仓', 'WH-CD-001', '四川省', '成都市', '成都市武侯区xxx物流园', 30.5728, 104.0668, 60000, 22000, 1, 80, NOW());

-- 插入测试库存数据
INSERT INTO inventories (warehouse_id, sku_code, sku_name, available_stock, reserved_stock, total_stock, safe_stock, version, status)
VALUES 
-- 北京仓库存
(1, 'SKU88001234', 'iPhone 15 Pro Max 256GB', 1500, 80, 1580, 100, 1, 1),
(1, 'SKU88001235', 'MacBook Pro 14寸 M3', 800, 45, 845, 50, 1, 1),
(1, 'SKU88001236', 'AirPods Pro 第二代', 5000, 200, 5200, 200, 1, 1),
(1, 'SKU88001237', 'iPad Pro 12.9寸', 600, 30, 630, 40, 1, 1),

-- 上海仓库存
(2, 'SKU88001234', 'iPhone 15 Pro Max 256GB', 2500, 120, 2620, 150, 1, 1),
(2, 'SKU88001235', 'MacBook Pro 14寸 M3', 1200, 60, 1260, 80, 1, 1),
(2, 'SKU88001236', 'AirPods Pro 第二代', 8000, 300, 8300, 300, 1, 1),
(2, 'SKU88001238', 'Apple Watch Series 9', 3500, 150, 3650, 200, 1, 1),

-- 广州仓库存
(3, 'SKU88001234', 'iPhone 15 Pro Max 256GB', 1800, 90, 1890, 120, 1, 1),
(3, 'SKU88001235', 'MacBook Pro 14寸 M3', 900, 40, 940, 60, 1, 1),
(3, 'SKU88001236', 'AirPods Pro 第二代', 6000, 250, 6250, 250, 1, 1),
(3, 'SKU88001239', 'Magic Keyboard', 4000, 100, 4100, 150, 1, 1),

-- 深圳仓库存
(4, 'SKU88001234', 'iPhone 15 Pro Max 256GB', 1200, 60, 1260, 80, 1, 1),
(4, 'SKU88001235', 'MacBook Pro 14寸 M3', 700, 35, 735, 50, 1, 1),
(4, 'SKU88001236', 'AirPods Pro 第二代', 4000, 180, 4180, 200, 1, 1),

-- 成都仓库存
(5, 'SKU88001234', 'iPhone 15 Pro Max 256GB', 900, 40, 940, 60, 1, 1),
(5, 'SKU88001235', 'MacBook Pro 14寸 M3', 500, 25, 525, 40, 1, 1),
(5, 'SKU88001236', 'AirPods Pro 第二代', 3000, 120, 3120, 150, 1, 1);
