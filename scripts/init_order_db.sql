-- 订单数据库初始化脚本
-- 数据库: order_db

CREATE DATABASE IF NOT EXISTS order_db DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

USE order_db;

-- 订单主表
CREATE TABLE IF NOT EXISTS orders (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    order_no VARCHAR(50) NOT NULL UNIQUE,
    user_id BIGINT NOT NULL,
    user_name VARCHAR(50),
    total_amount DECIMAL(12, 2) NOT NULL,
    discount_amount DECIMAL(12, 2) DEFAULT 0.00,
    shipping_fee DECIMAL(12, 2) DEFAULT 0.00,
    payable_amount DECIMAL(12, 2) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    address VARCHAR(500),
    receiver_name VARCHAR(50),
    receiver_phone VARCHAR(20),
    province VARCHAR(50),
    city VARCHAR(50),
    latitude DECIMAL(10, 7),
    longitude DECIMAL(10, 7),
    warehouse_name VARCHAR(100),
    warehouse_id BIGINT,
    shipping_no VARCHAR(50),
    logistics_company VARCHAR(50),
    pay_time DATETIME,
    allocate_time DATETIME,
    ship_time DATETIME,
    complete_time DATETIME,
    cancel_time DATETIME,
    cancel_reason VARCHAR(100),
    cancel_remark VARCHAR(500),
    parent_order_no VARCHAR(50),
    is_split TINYINT DEFAULT 0,
    split_level INT DEFAULT 0,
    version BIGINT DEFAULT 1,
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_order_no (order_no),
    INDEX idx_user_id (user_id),
    INDEX idx_status (status),
    INDEX idx_create_time (create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 订单商品明细表
CREATE TABLE IF NOT EXISTS order_items (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT NOT NULL,
    sku_code VARCHAR(50) NOT NULL,
    sku_name VARCHAR(200) NOT NULL,
    quantity INT NOT NULL,
    unit_price DECIMAL(12, 2) NOT NULL,
    total_price DECIMAL(12, 2) NOT NULL,
    warehouse_id BIGINT,
    warehouse_name VARCHAR(100),
    occupy_no VARCHAR(50),
    version BIGINT DEFAULT 1,
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_order_id (order_id),
    INDEX idx_sku_code (sku_code),
    FOREIGN KEY (order_id) REFERENCES orders(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 订单状态流转历史表
CREATE TABLE IF NOT EXISTS order_status_history (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT NOT NULL,
    order_no VARCHAR(50) NOT NULL,
    from_status VARCHAR(20) NOT NULL,
    to_status VARCHAR(20) NOT NULL,
    remark VARCHAR(500),
    operator_type VARCHAR(50),
    operator_id BIGINT,
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_order_id (order_id),
    INDEX idx_order_no (order_no),
    INDEX idx_status (to_status),
    INDEX idx_create_time (create_time),
    FOREIGN KEY (order_id) REFERENCES orders(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 订单异常表
CREATE TABLE IF NOT EXISTS order_exceptions (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    exception_no VARCHAR(50) NOT NULL UNIQUE,
    order_no VARCHAR(50) NOT NULL,
    type VARCHAR(50) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    severity VARCHAR(20),
    description VARCHAR(500) NOT NULL,
    detail TEXT,
    handler_id BIGINT,
    handler VARCHAR(50),
    handle_remark VARCHAR(500),
    handle_time DATETIME,
    version BIGINT DEFAULT 1,
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_order_no (order_no),
    INDEX idx_status (status),
    INDEX idx_type (type),
    INDEX idx_create_time (create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Saga事务表
CREATE TABLE IF NOT EXISTS saga_transactions (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    transaction_id VARCHAR(50) NOT NULL UNIQUE,
    saga_type VARCHAR(50) NOT NULL,
    status VARCHAR(20) NOT NULL,
    order_no VARCHAR(50),
    current_step INT NOT NULL DEFAULT 0,
    total_steps INT NOT NULL,
    context TEXT,
    expire_time DATETIME,
    error_message VARCHAR(500),
    version BIGINT DEFAULT 1,
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_transaction_id (transaction_id),
    INDEX idx_status (status),
    INDEX idx_create_time (create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Saga步骤表
CREATE TABLE IF NOT EXISTS saga_steps (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    saga_transaction_id BIGINT NOT NULL,
    step_order INT NOT NULL,
    step_name VARCHAR(100) NOT NULL,
    status VARCHAR(20) NOT NULL,
    request_data TEXT,
    response_data TEXT,
    compensation_data TEXT,
    error_message VARCHAR(500),
    retry_count INT DEFAULT 0,
    execute_time DATETIME,
    compensation_time DATETIME,
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_saga_transaction_id (saga_transaction_id),
    INDEX idx_status (status),
    FOREIGN KEY (saga_transaction_id) REFERENCES saga_transactions(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 插入测试数据
INSERT INTO orders (order_no, user_id, user_name, total_amount, payable_amount, status, 
    address, receiver_name, receiver_phone, province, city, create_time)
VALUES 
('ORD2024010100000001', 1001, '张三', 5999.00, 5999.00, 'PENDING', 
    '北京市朝阳区xxx街道xxx号', '张三', '13800138001', '北京市', '北京市', NOW()),
('ORD2024010100000002', 1002, '李四', 2999.00, 2999.00, 'ALLOCATED', 
    '上海市浦东新区xxx街道xxx号', '李四', '13800138002', '上海市', '上海市', NOW()),
('ORD2024010100000003', 1003, '王五', 1299.00, 1299.00, 'COMPLETED', 
    '广州市天河区xxx街道xxx号', '王五', '13800138003', '广东省', '广州市', NOW());
