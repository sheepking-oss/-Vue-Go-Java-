package service

import (
	"context"
	"errors"
	"fmt"
	"math"
	"sort"
	"time"

	"order-fulfillment-go/models"

	"github.com/go-redis/redis/v8"
	"go.uber.org/zap"
	"gorm.io/gorm"
)

type WarehouseService struct {
	db          *gorm.DB
	redisClient *redis.Client
	logger      *zap.Logger
}

type AllocationRequest struct {
	OrderNo string `json:"order_no" binding:"required"`
	Items   []struct {
		OrderItemID uint   `json:"order_item_id" binding:"required"`
		SKUCode     string `json:"sku_code" binding:"required"`
		Quantity    int    `json:"quantity" binding:"required,min=1"`
	} `json:"items" binding:"required"`
	Address struct {
		Province  string  `json:"province"`
		City      string  `json:"city"`
		Latitude  float64 `json:"latitude"`
		Longitude float64 `json:"longitude"`
	} `json:"address"`
}

type AllocationResult struct {
	OrderNo     string               `json:"order_no"`
	Allocations []*ItemAllocation    `json:"allocations"`
	NeedSplit   bool                 `json:"need_split"`
	SplitGroups []*AllocationGroup   `json:"split_groups,omitempty"`
}

type ItemAllocation struct {
	OrderItemID uint   `json:"order_item_id"`
	SKUCode     string `json:"sku_code"`
	WarehouseID uint   `json:"warehouse_id"`
	WarehouseName string `json:"warehouse_name"`
	Quantity    int    `json:"quantity"`
	Score       int    `json:"score"`
}

type AllocationGroup struct {
	WarehouseID uint              `json:"warehouse_id"`
	WarehouseName string            `json:"warehouse_name"`
	Items       []*ItemAllocation `json:"items"`
}

type WarehouseScore struct {
	Warehouse   *models.Warehouse
	Inventory   *models.Inventory
	Distance    float64
	Score       int
}

func NewWarehouseService(db *gorm.DB, redisClient *redis.Client, logger *zap.Logger) *WarehouseService {
	return &WarehouseService{
		db:          db,
		redisClient: redisClient,
		logger:      logger,
	}
}

func (s *WarehouseService) AllocateWarehouse(ctx context.Context, req *AllocationRequest) (*AllocationResult, error) {
	result := &AllocationResult{
		OrderNo:   req.OrderNo,
		NeedSplit: false,
	}

	warehouseInventoryMap, err := s.getAvailableWarehouseInventories(ctx, req.Items)
	if err != nil {
		return nil, err
	}

	var allAllocations []*ItemAllocation
	singleWarehouse := true
	var firstWarehouseID uint

	for _, item := range req.Items {
		skus, exists := warehouseInventoryMap[item.SKUCode]
		if !exists || len(skus) == 0 {
			return nil, fmt.Errorf("SKU %s 在所有仓库均无库存", item.SKUCode)
		}

		scores := s.scoreWarehouses(skus, req.Address)
		if len(scores) == 0 {
			return nil, fmt.Errorf("SKU %s 没有可用的仓库", item.SKUCode)
		}

		bestScore := scores[0]
		allocation := &ItemAllocation{
			OrderItemID:   item.OrderItemID,
			SKUCode:       item.SKUCode,
			WarehouseID:   bestScore.Warehouse.ID,
			WarehouseName: bestScore.Warehouse.Name,
			Quantity:      item.Quantity,
			Score:         bestScore.Score,
		}

		allAllocations = append(allAllocations, allocation)

		if firstWarehouseID == 0 {
			firstWarehouseID = bestScore.Warehouse.ID
		} else if firstWarehouseID != bestScore.Warehouse.ID {
			singleWarehouse = false
		}
	}

	if singleWarehouse {
		result.Allocations = allAllocations
		result.NeedSplit = false
	} else {
		result.NeedSplit = true
		result.SplitGroups = s.groupAllocationsByWarehouse(allAllocations)
	}

	return result, nil
}

func (s *WarehouseService) getAvailableWarehouseInventories(ctx context.Context, items []struct {
	OrderItemID uint
	SKUCode     string
	Quantity    int
}) (map[string][]*WarehouseScore, error) {
	skuCodes := make([]string, 0, len(items))
	for _, item := range items {
		skuCodes = append(skuCodes, item.SKUCode)
	}

	var inventories []models.Inventory
	if err := s.db.Where("sku_code IN ? AND available_stock > 0", skuCodes).
		Find(&inventories).Error; err != nil {
		return nil, err
	}

	warehouseIDs := make([]uint, 0)
	warehouseIDMap := make(map[uint]bool)
	for _, inv := range inventories {
		if !warehouseIDMap[inv.WarehouseID] {
			warehouseIDs = append(warehouseIDs, inv.WarehouseID)
			warehouseIDMap[inv.WarehouseID] = true
		}
	}

	var warehouses []models.Warehouse
	if err := s.db.Where("id IN ? AND status = ?", warehouseIDs, models.WarehouseStatusActive).
		Find(&warehouses).Error; err != nil {
		return nil, err
	}

	warehouseMap := make(map[uint]*models.Warehouse)
	for i := range warehouses {
		warehouseMap[warehouses[i].ID] = &warehouses[i]
	}

	result := make(map[string][]*WarehouseScore)
	for _, inv := range inventories {
		warehouse, exists := warehouseMap[inv.WarehouseID]
		if !exists {
			continue
		}

		invCopy := inv
		result[inv.SKUCode] = append(result[inv.SKUCode], &WarehouseScore{
			Warehouse: warehouse,
			Inventory: &invCopy,
		})
	}

	return result, nil
}

func (s *WarehouseService) scoreWarehouses(scores []*WarehouseScore, address struct {
	Province  string
	City      string
	Latitude  float64
	Longitude float64
}) []*WarehouseScore {
	for i := range scores {
		score := 0

		if address.Latitude != 0 && address.Longitude != 0 {
			distance := s.calculateDistance(
				address.Latitude, address.Longitude,
				scores[i].Warehouse.Latitude, scores[i].Warehouse.Longitude,
			)
			scores[i].Distance = distance

			if distance < 100 {
				score += 50
			} else if distance < 500 {
				score += 30
			} else if distance < 1000 {
				score += 10
			}
		}

		score += scores[i].Warehouse.Priority * 10

		if scores[i].Inventory.AvailableStock > 1000 {
			score += 20
		} else if scores[i].Inventory.AvailableStock > 100 {
			score += 10
		}

		capacityRatio := float64(scores[i].Warehouse.UsedCapacity) / float64(scores[i].Warehouse.Capacity)
		if scores[i].Warehouse.Capacity > 0 {
			if capacityRatio < 0.5 {
				score += 15
			} else if capacityRatio < 0.8 {
				score += 5
			}
		}

		scores[i].Score = score
	}

	sort.Slice(scores, func(i, j int) bool {
		return scores[i].Score > scores[j].Score
	})

	return scores
}

func (s *WarehouseService) calculateDistance(lat1, lng1, lat2, lng2 float64) float64 {
	const earthRadius = 6371.0

	lat1Rad := lat1 * math.Pi / 180.0
	lng1Rad := lng1 * math.Pi / 180.0
	lat2Rad := lat2 * math.Pi / 180.0
	lng2Rad := lng2 * math.Pi / 180.0

	dlat := lat2Rad - lat1Rad
	dlng := lng2Rad - lng1Rad

	a := math.Sin(dlat/2)*math.Sin(dlat/2) +
		math.Cos(lat1Rad)*math.Cos(lat2Rad)*
			math.Sin(dlng/2)*math.Sin(dlng/2)
	c := 2 * math.Atan2(math.Sqrt(a), math.Sqrt(1-a))

	return earthRadius * c
}

func (s *WarehouseService) groupAllocationsByWarehouse(allocations []*ItemAllocation) []*AllocationGroup {
	groupMap := make(map[uint]*AllocationGroup)

	for _, alloc := range allocations {
		group, exists := groupMap[alloc.WarehouseID]
		if !exists {
			group = &AllocationGroup{
				WarehouseID:   alloc.WarehouseID,
				WarehouseName: alloc.WarehouseName,
				Items:         make([]*ItemAllocation, 0),
			}
			groupMap[alloc.WarehouseID] = group
		}
		group.Items = append(group.Items, alloc)
	}

	groups := make([]*AllocationGroup, 0, len(groupMap))
	for _, group := range groupMap {
		groups = append(groups, group)
	}

	return groups
}

func (s *WarehouseService) GetWarehouseList(ctx context.Context, page, pageSize int) ([]models.Warehouse, int64, error) {
	var warehouses []models.Warehouse
	var total int64

	if err := s.db.Model(&models.Warehouse{}).Count(&total).Error; err != nil {
		return nil, 0, err
	}

	offset := (page - 1) * pageSize
	if err := s.db.Offset(offset).Limit(pageSize).Find(&warehouses).Error; err != nil {
		return nil, 0, err
	}

	return warehouses, total, nil
}

func (s *WarehouseService) GetWarehouseByID(ctx context.Context, id uint) (*models.Warehouse, error) {
	var warehouse models.Warehouse
	if err := s.db.First(&warehouse, id).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			return nil, errors.New("仓库不存在")
		}
		return nil, err
	}
	return &warehouse, nil
}

func (s *WarehouseService) GetWarehouseCapacity(ctx context.Context, warehouseID uint) (map[string]interface{}, error) {
	var warehouse models.Warehouse
	if err := s.db.First(&warehouse, warehouseID).Error; err != nil {
		return nil, err
	}

	var totalSKU int64
	var totalStock, reservedStock int64

	s.db.Model(&models.Inventory{}).Where("warehouse_id = ?", warehouseID).Count(&totalSKU)
	s.db.Model(&models.Inventory{}).Where("warehouse_id = ?", warehouseID).
		Select("COALESCE(SUM(total_stock), 0)").Scan(&totalStock)
	s.db.Model(&models.Inventory{}).Where("warehouse_id = ?", warehouseID).
		Select("COALESCE(SUM(reserved_stock), 0)").Scan(&reservedStock)

	capacityRatio := 0.0
	if warehouse.Capacity > 0 {
		capacityRatio = float64(warehouse.UsedCapacity) / float64(warehouse.Capacity) * 100
	}

	return map[string]interface{}{
		"warehouse_id":    warehouse.ID,
		"warehouse_name":  warehouse.Name,
		"total_capacity":  warehouse.Capacity,
		"used_capacity":   warehouse.UsedCapacity,
		"capacity_ratio":  fmt.Sprintf("%.2f%%", capacityRatio),
		"total_sku":       totalSKU,
		"total_stock":     totalStock,
		"reserved_stock":  reservedStock,
	}, nil
}

func (s *WarehouseService) GetWaitingAllocationOrders(ctx context.Context) ([]map[string]interface{}, error) {
	return []map[string]interface{}{}, nil
}

func (s *WarehouseService) CreateWarehouse(ctx context.Context, warehouse *models.Warehouse) error {
	warehouse.Status = models.WarehouseStatusActive
	warehouse.CreatedAt = time.Now()
	warehouse.UpdatedAt = time.Now()

	return s.db.Create(warehouse).Error
}

func (s *WarehouseService) UpdateWarehouse(ctx context.Context, warehouse *models.Warehouse) error {
	warehouse.UpdatedAt = time.Now()
	return s.db.Save(warehouse).Error
}

func (s *WarehouseService) DeleteWarehouse(ctx context.Context, id uint) error {
	return s.db.Transaction(func(tx *gorm.DB) error {
		var count int64
		if err := tx.Model(&models.Inventory{}).Where("warehouse_id = ?", id).Count(&count).Error; err != nil {
			return err
		}
		if count > 0 {
			return errors.New("该仓库下还有库存，无法删除")
		}

		return tx.Delete(&models.Warehouse{}, id).Error
	})
}
