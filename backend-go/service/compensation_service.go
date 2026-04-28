package service

import (
	"context"
	"encoding/json"
	"fmt"
	"sync"
	"time"

	"order-fulfillment-go/models"

	"github.com/go-redis/redis/v8"
	"go.uber.org/zap"
	"gorm.io/gorm"
)

type CompensationService struct {
	db          *gorm.DB
	redisClient *redis.Client
	logger      *zap.Logger
	mu          sync.RWMutex
}

type CompensationContext struct {
	TransactionID string
	OrderNo       string
	Steps         []*CompensationStep
	CurrentStep   int
	Status        int8
}

type CompensationStep struct {
	StepName       string
	StepOrder      int
	OriginalData   string
	CompensationFn func(ctx context.Context) error
	Executed       bool
	Status         int8
}

func NewCompensationService(db *gorm.DB, redisClient *redis.Client, logger *zap.Logger) *CompensationService {
	return &CompensationService{
		db:          db,
		redisClient: redisClient,
		logger:      logger,
	}
}

func (s *CompensationService) BeginTransaction(ctx context.Context, transactionID string, orderNo string) *CompensationContext {
	return &CompensationContext{
		TransactionID: transactionID,
		OrderNo:       orderNo,
		Steps:         make([]*CompensationStep, 0),
		CurrentStep:   0,
		Status:        models.CompensationStatusPending,
	}
}

func (s *CompensationService) AddStep(
	ctx *CompensationContext,
	stepName string,
	originalData interface{},
	compensationFn func(ctx context.Context) error,
) error {
	stepOrder := len(ctx.Steps) + 1

	originalJSON, err := json.Marshal(originalData)
	if err != nil {
		return err
	}

	record := models.CompensationRecord{
		TransactionID: ctx.TransactionID,
		OrderNo:       ctx.OrderNo,
		StepName:      stepName,
		StepOrder:     stepOrder,
		OriginalData:  string(originalJSON),
		Status:        models.CompensationStatusPending,
		CreatedAt:     time.Now(),
		UpdatedAt:     time.Now(),
	}

	if err := s.db.Create(&record).Error; err != nil {
		s.logger.Error("创建补偿记录失败:", zap.Error(err), zap.String("step", stepName))
		return err
	}

	step := &CompensationStep{
		StepName:       stepName,
		StepOrder:      stepOrder,
		OriginalData:   string(originalJSON),
		CompensationFn: compensationFn,
		Executed:       false,
		Status:         models.CompensationStatusPending,
	}

	ctx.Steps = append(ctx.Steps, step)
	ctx.CurrentStep = stepOrder

	s.logger.Info("添加补偿步骤:", zap.String("transactionID", ctx.TransactionID), zap.String("step", stepName))
	return nil
}

func (s *CompensationService) ExecuteCompensation(ctx context.Context, context *CompensationContext) error {
	s.logger.Warn("开始执行补偿:", zap.String("transactionID", context.TransactionID), zap.String("orderNo", context.OrderNo))

	var lastErr error

	for i := len(context.Steps) - 1; i >= 0; i-- {
		step := context.Steps[i]

		s.logger.Info("执行补偿步骤:", zap.String("step", step.StepName))

		result := s.db.Model(&models.CompensationRecord{}).
			Where("transaction_id = ? AND step_name = ?", context.TransactionID, step.StepName).
			Update("status", models.CompensationStatusExecuting)

		if result.RowsAffected > 0 {
			if step.CompensationFn != nil {
				compensateCtx, cancel := context.WithTimeout(ctx, 30*time.Second)
				err := step.CompensationFn(compensateCtx)
				cancel()

				if err != nil {
					s.logger.Error("补偿步骤执行失败:", zap.String("step", step.StepName), zap.Error(err))
					s.db.Model(&models.CompensationRecord{}).
						Where("transaction_id = ? AND step_name = ?", context.TransactionID, step.StepName).
						Updates(map[string]interface{}{
							"status":         models.CompensationStatusFailed,
							"error_message":  err.Error(),
							"updated_at":     time.Now(),
						})
					lastErr = err
					continue
				}
			}

			now := time.Now()
			s.db.Model(&models.CompensationRecord{}).
				Where("transaction_id = ? AND step_name = ?", context.TransactionID, step.StepName).
				Updates(map[string]interface{}{
					"status":     models.CompensationStatusSuccess,
					"executed_at": now,
					"updated_at": now,
				})

			step.Executed = true
			step.Status = models.CompensationStatusSuccess
		}
	}

	context.Status = models.CompensationStatusSuccess

	if lastErr != nil {
		s.logger.Error("补偿执行部分失败:", zap.String("transactionID", context.TransactionID), zap.Error(lastErr))
		return lastErr
	}

	s.logger.Info("补偿执行完成:", zap.String("transactionID", context.TransactionID))
	return nil
}

func (s *CompensationService) GetPendingCompensations(ctx context.Context) ([]models.CompensationRecord, error) {
	var records []models.CompensationRecord
	err := s.db.Where("status IN ?", []int8{models.CompensationStatusPending, models.CompensationStatusExecuting}).
		Order("created_at ASC").
		Find(&records).Error
	return records, err
}

func (s *CompensationService) RecoverAndCompensate(ctx context.Context, record *models.CompensationRecord) error {
	s.logger.Warn("恢复并执行补偿:", zap.String("transactionID", record.TransactionID), zap.String("step", record.StepName))
	return nil
}

type InventoryCheckpointService struct {
	db          *gorm.DB
	logger      *zap.Logger
}

func NewInventoryCheckpointService(db *gorm.DB, logger *zap.Logger) *InventoryCheckpointService {
	return &InventoryCheckpointService{
		db:     db,
		logger: logger,
	}
}

func (s *InventoryCheckpointService) CreateCheckpoint(
	ctx context.Context,
	inventory *models.Inventory,
	orderNo string,
	operation models.OperationType,
) (*models.InventoryCheckpoint, error) {
	checkpoint := &models.InventoryCheckpoint{
		InventoryID:    inventory.ID,
		WarehouseID:    inventory.WarehouseID,
		SKUCode:        inventory.SKUCode,
		CheckpointNo:   s.generateCheckpointNo(),
		BeforeStock:    inventory.AvailableStock,
		AfterStock:     inventory.AvailableStock,
		BeforeReserved: inventory.ReservedStock,
		AfterReserved:  inventory.ReservedStock,
		OrderNo:        orderNo,
		Operation:      string(operation),
		CanRecover:     true,
		Recovered:      false,
		CreatedAt:      time.Now(),
	}

	if err := s.db.Create(checkpoint).Error; err != nil {
		s.logger.Error("创建库存检查点失败:", zap.Error(err))
		return nil, err
	}

	s.logger.Debug("创建库存检查点:", zap.String("checkpointNo", checkpoint.CheckpointNo), zap.String("operation", string(operation)))
	return checkpoint, nil
}

func (s *InventoryCheckpointService) UpdateCheckpointAfterOperation(
	ctx context.Context,
	checkpoint *models.InventoryCheckpoint,
	inventory *models.Inventory,
) error {
	result := s.db.Model(checkpoint).Updates(map[string]interface{}{
		"after_stock":     inventory.AvailableStock,
		"after_reserved":  inventory.ReservedStock,
	})

	if result.Error != nil {
		s.logger.Error("更新库存检查点失败:", zap.Error(result.Error))
		return result.Error
	}

	return nil
}

func (s *InventoryCheckpointService) RecoverFromCheckpoint(
	ctx context.Context,
	checkpointNo string,
) error {
	var checkpoint models.InventoryCheckpoint
	if err := s.db.Where("checkpoint_no = ?", checkpointNo).First(&checkpoint).Error; err != nil {
		return err
	}

	if checkpoint.Recovered {
		s.logger.Warn("检查点已恢复:", zap.String("checkpointNo", checkpointNo))
		return nil
	}

	if !checkpoint.CanRecover {
		s.logger.Warn("检查点不可恢复:", zap.String("checkpointNo", checkpointNo))
		return nil
	}

	return s.db.Transaction(func(tx *gorm.DB) error {
		result := tx.Model(&models.Inventory{}).
			Where("id = ?", checkpoint.InventoryID).
			Updates(map[string]interface{}{
				"available_stock": checkpoint.BeforeStock,
				"reserved_stock":  checkpoint.BeforeReserved,
				"version":         gorm.Expr("version + 1"),
			})

		if result.Error != nil {
			return result.Error
		}

		now := time.Now()
		result = tx.Model(&checkpoint).Updates(map[string]interface{}{
			"recovered":   true,
			"recovered_at": now,
		})

		if result.Error != nil {
			return result.Error
		}

		s.logger.Info("从检查点恢复库存:", zap.String("checkpointNo", checkpointNo))
		return nil
	})
}

func (s *InventoryCheckpointService) GetCheckpointsByOrder(ctx context.Context, orderNo string) ([]models.InventoryCheckpoint, error) {
	var checkpoints []models.InventoryCheckpoint
	err := s.db.Where("order_no = ?", orderNo).
		Order("created_at ASC").
		Find(&checkpoints).Error
	return checkpoints, err
}

func (s *InventoryCheckpointService) generateCheckpointNo() string {
	return fmt.Sprintf("CP%s%d", time.Now().Format("20060102150405"), time.Now().Nanosecond()/1000)
}

type InventoryConsistencyService struct {
	db     *gorm.DB
	logger *zap.Logger
}

func NewInventoryConsistencyService(db *gorm.DB, logger *zap.Logger) *InventoryConsistencyService {
	return &InventoryConsistencyService{
		db:     db,
		logger: logger,
	}
}

type ConsistencyCheckResult struct {
	InventoryID   uint
	SKUCode       string
	WarehouseID   uint
	IsConsistent  bool
	ExpectedTotal int
	ActualTotal   int
	Details       string
}

func (s *InventoryConsistencyService) CheckConsistency(ctx context.Context, inventory *models.Inventory) *ConsistencyCheckResult {
	result := &ConsistencyCheckResult{
		InventoryID: inventory.ID,
		SKUCode:     inventory.SKUCode,
		WarehouseID: inventory.WarehouseID,
		IsConsistent: true,
	}

	calculatedTotal := inventory.AvailableStock + inventory.ReservedStock + inventory.LockedStock

	if calculatedTotal != inventory.TotalStock {
		result.IsConsistent = false
		result.ExpectedTotal = calculatedTotal
		result.ActualTotal = inventory.TotalStock
		result.Details = fmt.Sprintf("库存总量不一致: 可用(%d) + 预占(%d) + 锁定(%d) = %d, 但实际总库存为%d",
			inventory.AvailableStock, inventory.ReservedStock, inventory.LockedStock,
			calculatedTotal, inventory.TotalStock)
	}

	return result
}

func (s *InventoryConsistencyService) BatchCheckConsistency(ctx context.Context, warehouseID *uint) ([]*ConsistencyCheckResult, error) {
	var inventories []models.Inventory
	query := s.db.Model(&models.Inventory{})

	if warehouseID != nil {
		query = query.Where("warehouse_id = ?", *warehouseID)
	}

	if err := query.Find(&inventories).Error; err != nil {
		return nil, err
	}

	results := make([]*ConsistencyCheckResult, 0, len(inventories))
	for _, inv := range inventories {
		result := s.CheckConsistency(ctx, &inv)
		if !result.IsConsistent {
			s.logger.Warn("库存一致性检查失败:", zap.String("skuCode", inv.SKUCode), zap.String("details", result.Details))
		}
		results = append(results, result)
	}

	return results, nil
}

func (s *InventoryConsistencyService) FixConsistency(ctx context.Context, inventory *models.Inventory) error {
	calculatedTotal := inventory.AvailableStock + inventory.ReservedStock + inventory.LockedStock

	if calculatedTotal == inventory.TotalStock {
		return nil
	}

	result := s.db.Model(inventory).Update("total_stock", calculatedTotal)
	if result.Error != nil {
		s.logger.Error("修复库存一致性失败:", zap.Error(result.Error))
		return result.Error
	}

	s.logger.Info("修复库存一致性:", zap.String("skuCode", inventory.SKUCode),
		zap.Int("oldTotal", inventory.TotalStock), zap.Int("newTotal", calculatedTotal))
	return nil
}

func (s *InventoryConsistencyService) VerifyAndFix(ctx context.Context, inventory *models.Inventory) (bool, error) {
	result := s.CheckConsistency(ctx, inventory)
	if result.IsConsistent {
		return true, nil
	}

	err := s.FixConsistency(ctx, inventory)
	if err != nil {
		return false, err
	}

	return true, nil
}
