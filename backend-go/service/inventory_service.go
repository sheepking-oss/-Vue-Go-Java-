package service

import (
	"context"
	"errors"
	"fmt"
	"sync"
	"time"

	"order-fulfillment-go/models"
	"order-fulfillment-go/pkg/lock"

	"github.com/go-redis/redis/v8"
	"go.uber.org/zap"
	"gorm.io/gorm"
)

type InventoryService struct {
	db           *gorm.DB
	redisClient  *redis.Client
	distLock     *lock.DistributedLock
	logger       *zap.Logger
}

type PreOccupyRequest struct {
	OrderNo     string `json:"order_no" binding:"required"`
	OrderItemID uint   `json:"order_item_id" binding:"required"`
	WarehouseID uint   `json:"warehouse_id" binding:"required"`
	SKUCode     string `json:"sku_code" binding:"required"`
	Quantity    int    `json:"quantity" binding:"required,min=1"`
}

type DeductRequest struct {
	OrderNo string `json:"order_no" binding:"required"`
	Items   []struct {
		OrderItemID uint   `json:"order_item_id" binding:"required"`
		WarehouseID uint   `json:"warehouse_id" binding:"required"`
		SKUCode     string `json:"sku_code" binding:"required"`
		Quantity    int    `json:"quantity" binding:"required,min=1"`
	} `json:"items" binding:"required"`
}

type ReleaseRequest struct {
	OrderNo string `json:"order_no" binding:"required"`
	Reason  string `json:"reason"`
}

type TransferRequest struct {
	FromWarehouseID uint `json:"from_warehouse_id" binding:"required"`
	ToWarehouseID   uint `json:"to_warehouse_id" binding:"required"`
	SKUCode         string `json:"sku_code" binding:"required"`
	Quantity        int    `json:"quantity" binding:"required,min=1"`
}

func NewInventoryService(db *gorm.DB, redisClient *redis.Client, logger *zap.Logger) *InventoryService {
	return &InventoryService{
		db:          db,
		redisClient: redisClient,
		distLock:    lock.NewDistributedLock(redisClient),
		logger:      logger,
	}
}

func (s *InventoryService) PreOccupy(ctx context.Context, req *PreOccupyRequest) (*models.PreOccupyStock, error) {
	if req.Quantity <= 0 {
		return nil, errors.New("quantity must be positive")
	}

	lockKey := fmt.Sprintf("inventory:%d:%s", req.WarehouseID, req.SKUCode)
	lock, ok, err := s.distLock.TryLock(ctx, lockKey, 30*time.Second)
	if err != nil {
		s.logger.Error("获取分布式锁失败", zap.Error(err), zap.String("key", lockKey))
		return nil, err
	}
	if !ok {
		return nil, errors.New("系统繁忙，请稍后重试")
	}
	defer s.distLock.Unlock(ctx, lock)

	var inventory models.Inventory
	if err := s.db.Where("warehouse_id = ? AND sku_code = ?", req.WarehouseID, req.SKUCode).
		First(&inventory).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			return nil, fmt.Errorf("库存不存在: warehouse=%d, sku=%s", req.WarehouseID, req.SKUCode)
		}
		return nil, err
	}

	if inventory.AvailableStock < req.Quantity {
		return nil, fmt.Errorf("库存不足: 可用=%d, 需求=%d", inventory.AvailableStock, req.Quantity)
	}

	occupyNo := s.generateOccupyNo()
	preOccupy := &models.PreOccupyStock{
		OccupyNo:    occupyNo,
		OrderNo:     req.OrderNo,
		OrderItemID: req.OrderItemID,
		WarehouseID: req.WarehouseID,
		SKUCode:     req.SKUCode,
		Quantity:    req.Quantity,
		Status:      models.PreOccupyStatusActive,
		ExpireAt:    time.Now().Add(30 * time.Minute),
	}

	err = s.db.Transaction(func(tx *gorm.DB) error {
		result := tx.Model(&models.Inventory{}).
			Where("id = ? AND version = ?", inventory.ID, inventory.Version).
			Updates(map[string]interface{}{
				"available_stock": gorm.Expr("available_stock - ?", req.Quantity),
				"reserved_stock":  gorm.Expr("reserved_stock + ?", req.Quantity),
				"version":         gorm.Expr("version + 1"),
			})
		if result.Error != nil {
			return result.Error
		}
		if result.RowsAffected == 0 {
			return errors.New("乐观锁冲突，请重试")
		}

		if err := tx.Create(preOccupy).Error; err != nil {
			return err
		}

		log := s.buildInventoryLog(inventory, models.InventoryTypePreOccupy, models.SourceOrder,
			req.OrderNo, -req.Quantity, inventory.AvailableStock, inventory.AvailableStock-req.Quantity)
		if err := tx.Create(log).Error; err != nil {
			return err
		}

		return nil
	})

	if err != nil {
		s.logger.Error("库存预占失败", zap.Error(err), zap.String("orderNo", req.OrderNo))
		return nil, err
	}

	s.logger.Info("库存预占成功",
		zap.String("orderNo", req.OrderNo),
		zap.String("skuCode", req.SKUCode),
		zap.Int("quantity", req.Quantity))

	return preOccupy, nil
}

func (s *InventoryService) BatchPreOccupy(ctx context.Context, requests []*PreOccupyRequest) error {
	if len(requests) == 0 {
		return nil
	}

	var lockKeys []string
	lockKeyMap := make(map[string]bool)
	for _, req := range requests {
		key := fmt.Sprintf("inventory:%d:%s", req.WarehouseID, req.SKUCode)
		if !lockKeyMap[key] {
			lockKeys = append(lockKeys, key)
			lockKeyMap[key] = true
		}
	}

	multiLock, err := s.distLock.MultiLock(ctx, lockKeys, 60*time.Second, 10*time.Second)
	if err != nil {
		return err
	}
	defer multiLock.Unlock(ctx)

	return s.db.Transaction(func(tx *gorm.DB) error {
		for _, req := range requests {
			var inventory models.Inventory
			if err := tx.Where("warehouse_id = ? AND sku_code = ?", req.WarehouseID, req.SKUCode).
				First(&inventory).Error; err != nil {
				return err
			}

			if inventory.AvailableStock < req.Quantity {
				return fmt.Errorf("库存不足: warehouse=%d, sku=%s, available=%d, need=%d",
					req.WarehouseID, req.SKUCode, inventory.AvailableStock, req.Quantity)
			}

			occupyNo := s.generateOccupyNo()
			preOccupy := &models.PreOccupyStock{
				OccupyNo:    occupyNo,
				OrderNo:     req.OrderNo,
				OrderItemID: req.OrderItemID,
				WarehouseID: req.WarehouseID,
				SKUCode:     req.SKUCode,
				Quantity:    req.Quantity,
				Status:      models.PreOccupyStatusActive,
				ExpireAt:    time.Now().Add(30 * time.Minute),
			}

			result := tx.Model(&models.Inventory{}).
				Where("id = ? AND version = ?", inventory.ID, inventory.Version).
				Updates(map[string]interface{}{
					"available_stock": gorm.Expr("available_stock - ?", req.Quantity),
					"reserved_stock":  gorm.Expr("reserved_stock + ?", req.Quantity),
					"version":         gorm.Expr("version + 1"),
				})
			if result.Error != nil {
				return result.Error
			}
			if result.RowsAffected == 0 {
				return errors.New("乐观锁冲突")
			}

			if err := tx.Create(preOccupy).Error; err != nil {
				return err
			}
		}
		return nil
	})
}

func (s *InventoryService) Deduct(ctx context.Context, req *DeductRequest) error {
	if len(req.Items) == 0 {
		return nil
	}

	var lockKeys []string
	lockKeyMap := make(map[string]bool)
	for _, item := range req.Items {
		key := fmt.Sprintf("inventory:%d:%s", item.WarehouseID, item.SKUCode)
		if !lockKeyMap[key] {
			lockKeys = append(lockKeys, key)
			lockKeyMap[key] = true
		}
	}

	multiLock, err := s.distLock.MultiLock(ctx, lockKeys, 60*time.Second, 10*time.Second)
	if err != nil {
		return err
	}
	defer multiLock.Unlock(ctx)

	return s.db.Transaction(func(tx *gorm.DB) error {
		for _, item := range req.Items {
			var preOccupy models.PreOccupyStock
			if err := tx.Where("order_no = ? AND order_item_id = ? AND status = ?",
				req.OrderNo, item.OrderItemID, models.PreOccupyStatusActive).
				First(&preOccupy).Error; err != nil {
				if errors.Is(err, gorm.ErrRecordNotFound) {
					return fmt.Errorf("未找到有效的预占记录: order=%s, item=%d", req.OrderNo, item.OrderItemID)
				}
				return err
			}

			var inventory models.Inventory
			if err := tx.Where("id = ?", preOccupy.WarehouseID).First(&inventory).Error; err != nil {
				return err
			}

			result := tx.Model(&models.Inventory{}).
				Where("id = ? AND version = ?", inventory.ID, inventory.Version).
				Updates(map[string]interface{}{
					"reserved_stock": gorm.Expr("reserved_stock - ?", preOccupy.Quantity),
					"total_stock":    gorm.Expr("total_stock - ?", preOccupy.Quantity),
					"version":        gorm.Expr("version + 1"),
				})
			if result.Error != nil {
				return result.Error
			}
			if result.RowsAffected == 0 {
				return errors.New("乐观锁冲突")
			}

			if err := tx.Model(&preOccupy).Update("status", models.PreOccupyStatusDeducted).Error; err != nil {
				return err
			}

			log := s.buildInventoryLog(inventory, models.InventoryTypeOutbound, models.SourceOrder,
				req.OrderNo, -preOccupy.Quantity, inventory.TotalStock, inventory.TotalStock-preOccupy.Quantity)
			if err := tx.Create(log).Error; err != nil {
				return err
			}
		}
		return nil
	})
}

func (s *InventoryService) Release(ctx context.Context, req *ReleaseRequest) error {
	var preOccupies []models.PreOccupyStock
	if err := s.db.Where("order_no = ? AND status = ?", req.OrderNo, models.PreOccupyStatusActive).
		Find(&preOccupies).Error; err != nil {
		return err
	}

	if len(preOccupies) == 0 {
		return nil
	}

	var lockKeys []string
	lockKeyMap := make(map[string]bool)
	for _, po := range preOccupies {
		key := fmt.Sprintf("inventory:%d:%s", po.WarehouseID, po.SKUCode)
		if !lockKeyMap[key] {
			lockKeys = append(lockKeys, key)
			lockKeyMap[key] = true
		}
	}

	multiLock, err := s.distLock.MultiLock(ctx, lockKeys, 60*time.Second, 10*time.Second)
	if err != nil {
		return err
	}
	defer multiLock.Unlock(ctx)

	return s.db.Transaction(func(tx *gorm.DB) error {
		for _, po := range preOccupies {
			result := tx.Model(&models.Inventory{}).
				Where("warehouse_id = ? AND sku_code = ?", po.WarehouseID, po.SKUCode).
				Updates(map[string]interface{}{
					"available_stock": gorm.Expr("available_stock + ?", po.Quantity),
					"reserved_stock":  gorm.Expr("reserved_stock - ?", po.Quantity),
					"version":         gorm.Expr("version + 1"),
				})
			if result.Error != nil {
				return result.Error
			}
		}

		if err := tx.Model(&models.PreOccupyStock{}).
			Where("order_no = ?", req.OrderNo).
			Update("status", models.PreOccupyStatusReleased).Error; err != nil {
			return err
		}

		return nil
	})
}

func (s *InventoryService) Transfer(ctx context.Context, req *TransferRequest) error {
	if req.FromWarehouseID == req.ToWarehouseID {
		return errors.New("不能调拨到同一个仓库")
	}

	fromKey := fmt.Sprintf("inventory:%d:%s", req.FromWarehouseID, req.SKUCode)
	toKey := fmt.Sprintf("inventory:%d:%s", req.ToWarehouseID, req.SKUCode)

	lockKeys := []string{fromKey, toKey}
	if fromKey > toKey {
		lockKeys = []string{toKey, fromKey}
	}

	multiLock, err := s.distLock.MultiLock(ctx, lockKeys, 60*time.Second, 10*time.Second)
	if err != nil {
		return err
	}
	defer multiLock.Unlock(ctx)

	return s.db.Transaction(func(tx *gorm.DB) error {
		var fromInventory models.Inventory
		if err := tx.Where("warehouse_id = ? AND sku_code = ?", req.FromWarehouseID, req.SKUCode).
			First(&fromInventory).Error; err != nil {
			return fmt.Errorf("调出仓库库存不存在")
		}

		if fromInventory.AvailableStock < req.Quantity {
			return fmt.Errorf("调出仓库库存不足: 可用=%d, 需求=%d", fromInventory.AvailableStock, req.Quantity)
		}

		result := tx.Model(&models.Inventory{}).
			Where("id = ? AND version = ?", fromInventory.ID, fromInventory.Version).
			Updates(map[string]interface{}{
				"available_stock": gorm.Expr("available_stock - ?", req.Quantity),
				"total_stock":     gorm.Expr("total_stock - ?", req.Quantity),
				"version":         gorm.Expr("version + 1"),
			})
		if result.Error != nil {
			return result.Error
		}
		if result.RowsAffected == 0 {
			return errors.New("乐观锁冲突")
		}

		var toInventory models.Inventory
		err := tx.Where("warehouse_id = ? AND sku_code = ?", req.ToWarehouseID, req.SKUCode).
			First(&toInventory).Error

		if errors.Is(err, gorm.ErrRecordNotFound) {
			toInventory = models.Inventory{
				WarehouseID:    req.ToWarehouseID,
				SKUCode:        req.SKUCode,
				SKUName:        fromInventory.SKUName,
				AvailableStock: req.Quantity,
				ReservedStock:  0,
				TotalStock:     req.Quantity,
				LockedStock:    0,
				Version:        1,
				SafeStock:      0,
				Status:         1,
			}
			if err := tx.Create(&toInventory).Error; err != nil {
				return err
			}
		} else {
			result := tx.Model(&models.Inventory{}).
				Where("id = ? AND version = ?", toInventory.ID, toInventory.Version).
				Updates(map[string]interface{}{
					"available_stock": gorm.Expr("available_stock + ?", req.Quantity),
					"total_stock":     gorm.Expr("total_stock + ?", req.Quantity),
					"version":         gorm.Expr("version + 1"),
				})
			if result.Error != nil {
				return result.Error
			}
			if result.RowsAffected == 0 {
				return errors.New("乐观锁冲突")
			}
		}

		return nil
	})
}

func (s *InventoryService) GetInventoryBySKU(ctx context.Context, warehouseID uint, skuCode string) (*models.Inventory, error) {
	var inventory models.Inventory
	if err := s.db.Where("warehouse_id = ? AND sku_code = ?", warehouseID, skuCode).
		First(&inventory).Error; err != nil {
		return nil, err
	}
	return &inventory, nil
}

func (s *InventoryService) ListInventories(ctx context.Context, warehouseID *uint, page, pageSize int) ([]models.Inventory, int64, error) {
	var inventories []models.Inventory
	var total int64

	query := s.db.Model(&models.Inventory{})
	if warehouseID != nil {
		query = query.Where("warehouse_id = ?", *warehouseID)
	}

	if err := query.Count(&total).Error; err != nil {
		return nil, 0, err
	}

	offset := (page - 1) * pageSize
	if err := query.Offset(offset).Limit(pageSize).Find(&inventories).Error; err != nil {
		return nil, 0, err
	}

	return inventories, total, nil
}

func (s *InventoryService) GetInventorySummary(ctx context.Context) (map[string]interface{}, error) {
	var totalSKU, totalStock, reservedStock int64
	var lowStockCount int64

	s.db.Model(&models.Inventory{}).Count(&totalSKU)
	s.db.Model(&models.Inventory{}).Select("COALESCE(SUM(total_stock), 0)").Scan(&totalStock)
	s.db.Model(&models.Inventory{}).Select("COALESCE(SUM(reserved_stock), 0)").Scan(&reservedStock)
	s.db.Model(&models.Inventory{}).Where("available_stock < safe_stock").Count(&lowStockCount)

	return map[string]interface{}{
		"total_sku":       totalSKU,
		"total_stock":     totalStock,
		"reserved_stock":  reservedStock,
		"low_stock_count": lowStockCount,
	}, nil
}

func (s *InventoryService) buildInventoryLog(inventory models.Inventory, logType, source, orderNo string,
	quantity, beforeStock, afterStock int) *models.InventoryLog {
	return &models.InventoryLog{
		LogNo:       s.generateLogNo(),
		WarehouseID: inventory.WarehouseID,
		SKUCode:     inventory.SKUCode,
		Type:        logType,
		Source:      source,
		OrderNo:     orderNo,
		BeforeStock: beforeStock,
		AfterStock:  afterStock,
		Quantity:    quantity,
		CreatedAt:   time.Now(),
	}
}

func (s *InventoryService) generateOccupyNo() string {
	return fmt.Sprintf("OCC%s%d", time.Now().Format("20060102150405"), time.Now().Nanosecond()/1000)
}

func (s *InventoryService) generateLogNo() string {
	return fmt.Sprintf("LOG%s%d", time.Now().Format("20060102150405"), time.Now().Nanosecond()/1000)
}

func (s *InventoryService) CleanExpiredPreOccupy(ctx context.Context) error {
	var expiredItems []models.PreOccupyStock
	if err := s.db.Where("status = ? AND expire_at < ?", models.PreOccupyStatusActive, time.Now()).
		Find(&expiredItems).Error; err != nil {
		return err
	}

	if len(expiredItems) == 0 {
		return nil
	}

	var wg sync.WaitGroup
	errChan := make(chan error, len(expiredItems))

	for _, item := range expiredItems {
		wg.Add(1)
		go func(po models.PreOccupyStock) {
			defer wg.Done()

			lockKey := fmt.Sprintf("inventory:%d:%s", po.WarehouseID, po.SKUCode)
			lock, ok, err := s.distLock.TryLock(ctx, lockKey, 30*time.Second)
			if err != nil || !ok {
				errChan <- fmt.Errorf("获取锁失败: %s", lockKey)
				return
			}
			defer s.distLock.Unlock(ctx, lock)

			err = s.db.Transaction(func(tx *gorm.DB) error {
				result := tx.Model(&models.Inventory{}).
					Where("warehouse_id = ? AND sku_code = ?", po.WarehouseID, po.SKUCode).
					Updates(map[string]interface{}{
						"available_stock": gorm.Expr("available_stock + ?", po.Quantity),
						"reserved_stock":  gorm.Expr("reserved_stock - ?", po.Quantity),
					})
				if result.Error != nil {
					return result.Error
				}

				return tx.Model(&po).Update("status", models.PreOccupyStatusExpired).Error
			})

			if err != nil {
				errChan <- err
			}
		}(item)
	}

	wg.Wait()
	close(errChan)

	for err := range errChan {
		s.logger.Error("清理过期预占失败", zap.Error(err))
	}

	return nil
}
