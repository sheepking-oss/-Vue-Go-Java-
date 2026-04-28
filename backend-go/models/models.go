package models

import (
	"time"

	"gorm.io/gorm"
)

type Inventory struct {
	ID              uint           `json:"id" gorm:"primaryKey"`
	WarehouseID     uint           `json:"warehouse_id" gorm:"index:idx_warehouse_sku,unique;not null"`
	SKUCode         string         `json:"sku_code" gorm:"index:idx_warehouse_sku,unique;type:varchar(50);not null"`
	SKUName         string         `json:"sku_name" gorm:"type:varchar(200)"`
	AvailableStock  int            `json:"available_stock" gorm:"not null;default:0"`
	ReservedStock   int            `json:"reserved_stock" gorm:"not null;default:0"`
	TotalStock      int            `json:"total_stock" gorm:"not null;default:0"`
	LockedStock     int            `json:"locked_stock" gorm:"not null;default:0"`
	Version         int            `json:"version" gorm:"not null;default:1"`
	SafeStock       int            `json:"safe_stock" gorm:"not null;default:0"`
	Status          int8           `json:"status" gorm:"not null;default:1"`
	CreatedAt       time.Time      `json:"created_at"`
	UpdatedAt       time.Time      `json:"updated_at"`
	DeletedAt       gorm.DeletedAt `json:"deleted_at,omitempty" gorm:"index"`
}

func (Inventory) TableName() string {
	return "inventories"
}

type PreOccupyStock struct {
	ID              uint           `json:"id" gorm:"primaryKey"`
	OccupyNo        string         `json:"occupy_no" gorm:"uniqueIndex;type:varchar(50);not null"`
	OrderNo         string         `json:"order_no" gorm:"index;type:varchar(50);not null"`
	OrderItemID     uint           `json:"order_item_id" gorm:"not null"`
	WarehouseID     uint           `json:"warehouse_id" gorm:"index;not null"`
	SKUCode         string         `json:"sku_code" gorm:"index;type:varchar(50);not null"`
	Quantity        int            `json:"quantity" gorm:"not null"`
	Status          int8           `json:"status" gorm:"not null;default:1"`
	ExpireAt        time.Time      `json:"expire_at" gorm:"index"`
	CreatedAt       time.Time      `json:"created_at"`
	UpdatedAt       time.Time      `json:"updated_at"`
	DeletedAt       gorm.DeletedAt `json:"deleted_at,omitempty" gorm:"index"`
}

func (PreOccupyStock) TableName() string {
	return "pre_occupy_stocks"
}

const (
	PreOccupyStatusActive   = 1
	PreOccupyStatusReleased = 2
	PreOccupyStatusDeducted = 3
	PreOccupyStatusExpired  = 4
)

type InventoryLog struct {
	ID            uint      `json:"id" gorm:"primaryKey"`
	LogNo         string    `json:"log_no" gorm:"uniqueIndex;type:varchar(50);not null"`
	WarehouseID   uint      `json:"warehouse_id" gorm:"index;not null"`
	SKUCode       string    `json:"sku_code" gorm:"index;type:varchar(50);not null"`
	Type          string    `json:"type" gorm:"type:varchar(20);not null"`
	Source        string    `json:"source" gorm:"type:varchar(20);not null"`
	OrderNo       string    `json:"order_no" gorm:"index;type:varchar(50)"`
	BeforeStock   int       `json:"before_stock" gorm:"not null"`
	AfterStock    int       `json:"after_stock" gorm:"not null"`
	Quantity      int       `json:"quantity" gorm:"not null"`
	OperatorType  string    `json:"operator_type" gorm:"type:varchar(20)"`
	OperatorID    uint      `json:"operator_id"`
	Remark        string    `json:"remark" gorm:"type:varchar(500)"`
	CreatedAt     time.Time `json:"created_at"`
}

func (InventoryLog) TableName() string {
	return "inventory_logs"
}

const (
	InventoryTypeInbound    = "INBOUND"
	InventoryTypeOutbound   = "OUTBOUND"
	InventoryTypeAdjust     = "ADJUST"
	InventoryTypeTransfer   = "TRANSFER"
	InventoryTypePreOccupy  = "PRE_OCCUPY"
	InventoryTypeRelease    = "RELEASE"
)

const (
	SourceOrder   = "ORDER"
	SourceWMS     = "WMS"
	SourceManual  = "MANUAL"
	SourceSystem  = "SYSTEM"
)

type Warehouse struct {
	ID           uint           `json:"id" gorm:"primaryKey"`
	Name         string         `json:"name" gorm:"type:varchar(100);not null"`
	Code         string         `json:"code" gorm:"uniqueIndex;type:varchar(50);not null"`
	Province     string         `json:"province" gorm:"type:varchar(50)"`
	City         string         `json:"city" gorm:"type:varchar(50)"`
	Address      string         `json:"address" gorm:"type:varchar(500)"`
	Latitude     float64        `json:"latitude"`
	Longitude    float64        `json:"longitude"`
	Capacity     int            `json:"capacity" gorm:"not null;default:0"`
	UsedCapacity int            `json:"used_capacity" gorm:"not null;default:0"`
	Status       int8           `json:"status" gorm:"not null;default:1"`
	Priority     int            `json:"priority" gorm:"not null;default:0"`
	CreatedAt    time.Time      `json:"created_at"`
	UpdatedAt    time.Time      `json:"updated_at"`
	DeletedAt    gorm.DeletedAt `json:"deleted_at,omitempty" gorm:"index"`
}

func (Warehouse) TableName() string {
	return "warehouses"
}

const (
	WarehouseStatusActive   = 1
	WarehouseStatusInactive = 0
)
