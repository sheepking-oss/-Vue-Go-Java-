package service

import (
	"context"
	"encoding/json"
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

type InventoryServiceV2 struct {
	db                 *gorm.DB
	redisClient        *redis.Client
	distLock           *lock.DistributedLock
	logger             *zap.Logger
	idempotentService  *IdempotentService
	compensationService *CompensationService
	checkpointService  *InventoryCheckpointService
	consistencyService *InventoryConsistencyService
}

func NewInventoryServiceV2(
	db *gorm.DB,
	redisClient *redis.Client,
	logger *zap.Logger,
) *InventoryServiceV2 {
	return &InventoryServiceV2{
		db:                  db,
		redisClient:         redisClient,
		distLock:            lock.NewDistributedLock(redisClient),
		logger:              logger,
		idempotentService:   NewIdempotentService(db, redisClient, logger),
		compensationService: NewCompensationService(db, redisClient, logger),
		checkpointService:   NewInventoryCheckpointService(db, logger),
		consistencyService:  NewInventoryConsistencyService(db, logger),
	}
}

type PreOccupyRequestV2 struct {
	OrderNo     string `json:"order_no" binding:"required"`
	OrderItemID uint   `json:"order_item_id" binding:"required"`
	WarehouseID uint   `json:"warehouse_id" binding:"required"`
	SKUCode     string `json:"sku_code" binding:"required"`
	Quantity    int    `json:"quantity" binding:"required,min=1"`
	RequestID   string `json:"request_id"`
}

type PreOccupyResult struct {
	OccupyNo   string `json:"occupy_no"`
	OrderNo    string `json:"order_no"`
	SKUCode    string `json:"sku_code"`
	Quantity   int    `json:"quantity"`
	IsIdempotent bool `json:"is_idempotent"`
}

func (s *InventoryServiceV2) PreOccupyWithIdempotency(
	ctx context.Context,
	req *PreOccupyRequestV2,
) (*PreOccupyResult, error) {
	if req.Quantity <= 0 {
		return nil, errors.New("quantity must be positive")
	}

	idempotentKey := s.buildIdempotentKey(req.OrderNo, req.OrderItemID, models.OperationPreOccupy)

	result, completed, err := s.idempotentService.CheckAndStart(
		ctx,
		idempotentKey,
		req.OrderNo,
		models.OperationPreOccupy,
		req,
	)

	if err != nil {
		s.logger.Error("幂等检查失败:", zap.Error(err), zap.String("orderNo", req.OrderNo))
		return nil, err
	}

	if completed {
		s.logger.Info("幂等请求，直接返回结果:", zap.String("orderNo", req.OrderNo))
		if !result.Success {
			return nil, errors.New(result.Error)
		}

		var cachedResult PreOccupyResult
		json.Unmarshal([]byte(result.Data), &cachedResult)
		cachedResult.IsIdempotent = true
		return &cachedResult, nil
	}

	lockKey := fmt.Sprintf("inventory:%d:%s", req.WarehouseID, req.SKUCode)
	lock, ok, err := s.distLock.TryLock(ctx, lockKey, 30*time.Second)
	if err != nil {
		s.logger.Error("获取分布式锁失败:", zap.Error(err), zap.String("key", lockKey))
		s.idempotentService.MarkFailed(ctx, idempotentKey, models.OperationPreOccupy, err.Error())
		return nil, err
	}
	if !ok {
		s.idempotentService.MarkFailed(ctx, idempotentKey, models.OperationPreOccupy, "系统繁忙，请稍后重试")
		return nil, errors.New("系统繁忙，请稍后重试")
	}
	defer s.distLock.Unlock(ctx, lock)

	var inventory models.Inventory
	if err := s.db.Where("warehouse_id = ? AND sku_code = ?", req.WarehouseID, req.SKUCode).
		First(&inventory).Error; err != nil {
		errMsg := ""
		if errors.Is(err, gorm.ErrRecordNotFound) {
			errMsg = fmt.Sprintf("库存不存在: warehouse=%d, sku=%s", req.WarehouseID, req.SKUCode)
		} else {
			errMsg = err.Error()
		}
		s.idempotentService.MarkFailed(ctx, idempotentKey, models.OperationPreOccupy, errMsg)
		return nil, errors.New(errMsg)
	}

	consistencyResult := s.consistencyService.CheckConsistency(ctx, &inventory)
	if !consistencyResult.IsConsistent {
		s.logger.Warn("库存一致性问题，自动修复:", zap.String("skuCode", inventory.SKUCode))
		s.consistencyService.FixConsistency(ctx, &inventory)
		s.db.First(&inventory, inventory.ID)
	}

	if inventory.AvailableStock < req.Quantity {
		errMsg := fmt.Sprintf("库存不足: 可用=%d, 需求=%d", inventory.AvailableStock, req.Quantity)
		s.logger.Warn(errMsg, zap.String("orderNo", req.OrderNo), zap.String("skuCode", req.SKUCode))
		s.idempotentService.MarkFailed(ctx, idempotentKey, models.OperationPreOccupy, errMsg)
		return nil, errors.New(errMsg)
	}

	checkpoint, err := s.checkpointService.CreateCheckpoint(ctx, &inventory, req.OrderNo, models.OperationPreOccupy)
	if err != nil {
		s.logger.Warn("创建检查点失败:", zap.Error(err))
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

	var executeErr error
	err = s.db.Transaction(func(tx *gorm.DB) error {
		result := tx.Model(&models.Inventory{}).
			Where("id = ? AND version = ?", inventory.ID, inventory.Version).
			Updates(map[string]interface{}{
				"available_stock": gorm.Expr("available_stock - ?", req.Quantity),
				"reserved_stock":  gorm.Expr("reserved_stock + ?", req.Quantity),
				"version":         gorm.Expr("version + 1"),
			})
		if result.Error != nil {
			executeErr = result.Error
			return result.Error
		}
		if result.RowsAffected == 0 {
			executeErr = errors.New("乐观锁冲突，请重试")
			return executeErr
		}

		if err := tx.Create(preOccupy).Error; err != nil {
			executeErr = err
			return err
		}

		log := s.buildInventoryLog(inventory, models.InventoryTypePreOccupy, models.SourceOrder,
			req.OrderNo, -req.Quantity, inventory.AvailableStock, inventory.AvailableStock-req.Quantity)
		if err := tx.Create(log).Error; err != nil {
			executeErr = err
			return err
		}

		return nil
	})

	if err != nil {
		s.logger.Error("库存预占失败", zap.Error(err), zap.String("orderNo", req.OrderNo))

		if checkpoint != nil {
			s.logger.Info("尝试从检查点恢复:", zap.String("checkpointNo", checkpoint.CheckpointNo))
			recoverErr := s.checkpointService.RecoverFromCheckpoint(ctx, checkpoint.CheckpointNo)
			if recoverErr != nil {
				s.logger.Error("从检查点恢复失败:", zap.Error(recoverErr))
			}
		}

		s.idempotentService.MarkFailed(ctx, idempotentKey, models.OperationPreOccupy, executeErr.Error())
		return nil, err
	}

	if checkpoint != nil {
		var updatedInventory models.Inventory
		s.db.First(&updatedInventory, inventory.ID)
		s.checkpointService.UpdateCheckpointAfterOperation(ctx, checkpoint, &updatedInventory)
	}

	resultData := &PreOccupyResult{
		OccupyNo:   occupyNo,
		OrderNo:    req.OrderNo,
		SKUCode:    req.SKUCode,
		Quantity:   req.Quantity,
		IsIdempotent: false,
	}

	s.idempotentService.MarkSuccess(ctx, idempotentKey, models.OperationPreOccupy, resultData)

	s.logger.Info("库存预占成功",
		zap.String("orderNo", req.OrderNo),
		zap.String("skuCode", req.SKUCode),
		zap.Int("quantity", req.Quantity),
		zap.String("occupyNo", occupyNo))

	return resultData, nil
}

func (s *InventoryServiceV2) ReleaseWithIdempotency(
	ctx context.Context,
	orderNo string,
	reason string,
) error {
	idempotentKey := s.buildIdempotentKeyForOrder(orderNo, models.OperationRelease)

	result, completed, err := s.idempotentService.CheckAndStart(
		ctx,
		idempotentKey,
		orderNo,
		models.OperationRelease,
		map[string]interface{}{"orderNo": orderNo, "reason": reason},
	)

	if err != nil {
		return err
	}

	if completed {
		if result.Success {
			s.logger.Info("幂等请求，释放已完成:", zap.String("orderNo", orderNo))
			return nil
		}
		return errors.New(result.Error)
	}

	var preOccupies []models.PreOccupyStock
	if err := s.db.Where("order_no = ? AND status = ?", orderNo, models.PreOccupyStatusActive).
		Find(&preOccupies).Error; err != nil {
		s.idempotentService.MarkFailed(ctx, idempotentKey, models.OperationRelease, err.Error())
		return err
	}

	if len(preOccupies) == 0 {
		s.logger.Info("没有需要释放的预占库存:", zap.String("orderNo", orderNo))
		s.idempotentService.MarkSuccess(ctx, idempotentKey, models.OperationRelease, map[string]interface{}{
			"released": false,
			"reason":   "no_pre_occupy",
		})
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
		s.idempotentService.MarkFailed(ctx, idempotentKey, models.OperationRelease, err.Error())
		return err
	}
	defer multiLock.Unlock(ctx)

	err = s.db.Transaction(func(tx *gorm.DB) error {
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
			Where("order_no = ?", orderNo).
			Update("status", models.PreOccupyStatusReleased).Error; err != nil {
			return err
		}

		return nil
	})

	if err != nil {
		s.logger.Error("库存释放失败:", zap.Error(err), zap.String("orderNo", orderNo))
		s.idempotentService.MarkFailed(ctx, idempotentKey, models.OperationRelease, err.Error())
		return err
	}

	s.idempotentService.MarkSuccess(ctx, idempotentKey, models.OperationRelease, map[string]interface{}{
		"released":      true,
		"items_released": len(preOccupies),
		"orderNo":       orderNo,
	})

	s.logger.Info("库存释放成功:", zap.String("orderNo", orderNo), zap.Int("items", len(preOccupies)))
	return nil
}

func (s *InventoryServiceV2) DeductWithIdempotency(
	ctx context.Context,
	orderNo string,
	items []struct {
		OrderItemID uint
		WarehouseID uint
		SKUCode     string
		Quantity    int
	},
) error {
	idempotentKey := s.buildIdempotentKeyForOrder(orderNo, models.OperationDeduct)

	result, completed, err := s.idempotentService.CheckAndStart(
		ctx,
		idempotentKey,
		orderNo,
		models.OperationDeduct,
		map[string]interface{}{"orderNo": orderNo, "itemsCount": len(items)},
	)

	if err != nil {
		return err
	}

	if completed {
		if result.Success {
			s.logger.Info("幂等请求，扣减已完成:", zap.String("orderNo", orderNo))
			return nil
		}
		return errors.New(result.Error)
	}

	if len(items) == 0 {
		s.idempotentService.MarkSuccess(ctx, idempotentKey, models.OperationDeduct, map[string]interface{}{
			"deducted": false,
			"reason":   "no_items",
		})
		return nil
	}

	var lockKeys []string
	lockKeyMap := make(map[string]bool)
	for _, item := range items {
		key := fmt.Sprintf("inventory:%d:%s", item.WarehouseID, item.SKUCode)
		if !lockKeyMap[key] {
			lockKeys = append(lockKeys, key)
			lockKeyMap[key] = true
		}
	}

	multiLock, err := s.distLock.MultiLock(ctx, lockKeys, 60*time.Second, 10*time.Second)
	if err != nil {
		s.idempotentService.MarkFailed(ctx, idempotentKey, models.OperationDeduct, err.Error())
		return err
	}
	defer multiLock.Unlock(ctx)

	err = s.db.Transaction(func(tx *gorm.DB) error {
		for _, item := range items {
			var preOccupy models.PreOccupyStock
			if err := tx.Where("order_no = ? AND order_item_id = ? AND status = ?",
				orderNo, item.OrderItemID, models.PreOccupyStatusActive).
				First(&preOccupy).Error; err != nil {
				if errors.Is(err, gorm.ErrRecordNotFound) {
					s.logger.Warn("预占记录不存在，跳过:", zap.String("orderNo", orderNo), zap.Uint("itemID", item.OrderItemID))
					continue
				}
				return err
			}

			result := tx.Model(&models.Inventory{}).
				Where("warehouse_id = ? AND sku_code = ?", preOccupy.WarehouseID, preOccupy.SKUCode).
				Updates(map[string]interface{}{
					"reserved_stock": gorm.Expr("reserved_stock - ?", preOccupy.Quantity),
					"total_stock":    gorm.Expr("total_stock - ?", preOccupy.Quantity),
					"version":        gorm.Expr("version + 1"),
				})
			if result.Error != nil {
				return result.Error
			}

			if err := tx.Model(&preOccupy).Update("status", models.PreOccupyStatusDeducted).Error; err != nil {
				return err
			}
		}

		return nil
	})

	if err != nil {
		s.logger.Error("库存扣减失败:", zap.Error(err), zap.String("orderNo", orderNo))
		s.idempotentService.MarkFailed(ctx, idempotentKey, models.OperationDeduct, err.Error())
		return err
	}

	s.idempotentService.MarkSuccess(ctx, idempotentKey, models.OperationDeduct, map[string]interface{}{
		"deducted":    true,
		"items_count": len(items),
		"orderNo":     orderNo,
	})

	s.logger.Info("库存扣减成功:", zap.String("orderNo", orderNo), zap.Int("items", len(items)))
	return nil
}

func (s *InventoryServiceV2) BatchPreOccupyWithIdempotency(
	ctx context.Context,
	requests []*PreOccupyRequestV2,
) error {
	if len(requests) == 0 {
		return nil
	}

	var wg sync.WaitGroup
	errChan := make(chan error, len(requests))

	for _, req := range requests {
		wg.Add(1)
		go func(r *PreOccupyRequestV2) {
			defer wg.Done()
			_, err := s.PreOccupyWithIdempotency(ctx, r)
			if err != nil {
				errChan <- fmt.Errorf("orderNo=%s, sku=%s: %w", r.OrderNo, r.SKUCode, err)
			}
		}(req)
	}

	wg.Wait()
	close(errChan)

	var errs []error
	for err := range errChan {
		errs = append(errs, err)
	}

	if len(errs) > 0 {
		return fmt.Errorf("部分预占失败: %v", errs)
	}

	return nil
}

func (s *InventoryServiceV2) CheckAndRepairConsistency(ctx context.Context, warehouseID *uint) (int, int) {
	results, err := s.consistencyService.BatchCheckConsistency(ctx, warehouseID)
	if err != nil {
		s.logger.Error("批量一致性检查失败:", zap.Error(err))
		return 0, 0
	}

	inconsistentCount := 0
	fixedCount := 0

	for _, result := range results {
		if !result.IsConsistent {
			inconsistentCount++
			var inventory models.Inventory
			if s.db.First(&inventory, result.InventoryID).Error == nil {
				if err := s.consistencyService.FixConsistency(ctx, &inventory); err == nil {
					fixedCount++
				}
			}
		}
	}

	if inconsistentCount > 0 {
		s.logger.Info("库存一致性检查完成:",
			zap.Int("inconsistent", inconsistentCount),
			zap.Int("fixed", fixedCount))
	}

	return inconsistentCount, fixedCount
}

func (s *InventoryServiceV2) buildIdempotentKey(orderNo string, orderItemID uint, operation models.OperationType) string {
	return fmt.Sprintf("%s:%d", orderNo, orderItemID)
}

func (s *InventoryServiceV2) buildIdempotentKeyForOrder(orderNo string, operation models.OperationType) string {
	return orderNo
}

func (s *InventoryServiceV2) generateOccupyNo() string {
	return fmt.Sprintf("OCC%s%d", time.Now().Format("20060102150405"), time.Now().Nanosecond()/1000)
}

func (s *InventoryServiceV2) buildInventoryLog(inventory models.Inventory, logType, source, orderNo string,
	quantity, beforeStock, afterStock int) *models.InventoryLog {
	return &models.InventoryLog{
		LogNo:       fmt.Sprintf("LOG%s%d", time.Now().Format("20060102150405"), time.Now().Nanosecond()/1000),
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

func (s *InventoryServiceV2) GetIdempotentService() *IdempotentService {
	return s.idempotentService
}

func (s *InventoryServiceV2) GetCompensationService() *CompensationService {
	return s.compensationService
}

func (s *InventoryServiceV2) GetCheckpointService() *InventoryCheckpointService {
	return s.checkpointService
}

func (s *InventoryServiceV2) GetConsistencyService() *InventoryConsistencyService {
	return s.consistencyService
}
