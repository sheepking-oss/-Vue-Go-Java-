package service

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"sync"
	"time"

	"order-fulfillment-go/models"

	"github.com/go-redis/redis/v8"
	"go.uber.org/zap"
	"gorm.io/gorm"
)

type IdempotentService struct {
	db          *gorm.DB
	redisClient *redis.Client
	logger      *zap.Logger
	mu          sync.RWMutex
}

type IdempotentResult struct {
	Success    bool
	Completed  bool
	Data       string
	Error      string
	StatusCode int8
}

func NewIdempotentService(db *gorm.DB, redisClient *redis.Client, logger *zap.Logger) *IdempotentService {
	return &IdempotentService{
		db:          db,
		redisClient: redisClient,
		logger:      logger,
	}
}

func (s *IdempotentService) CheckAndStart(ctx context.Context, key string, orderNo string, operation models.OperationType, requestData interface{}) (*IdempotentResult, bool, error) {
	idempotentKey := string(operation) + ":" + key

	cachedResult, err := s.redisClient.Get(ctx, s.buildRedisKey(idempotentKey)).Result()
	if err == nil && cachedResult != "" {
		var result IdempotentResult
		if json.Unmarshal([]byte(cachedResult), &result) == nil {
			s.logger.Info("幂等校验通过(缓存):", zap.String("key", idempotentKey))
			return &result, true, nil
		}
	}

	var record models.IdempotentRecord
	err = s.db.Where("`key` = ?", idempotentKey).First(&record).Error
	if err == nil {
		result := &IdempotentResult{
			Success:    record.Status == models.IdempotentStatusSuccess,
			Completed:  record.Status == models.IdempotentStatusSuccess || record.Status == models.IdempotentStatusFailed || record.Status == models.IdempotentStatusRollback,
			Data:       record.ResultData,
			Error:      record.ErrorMessage,
			StatusCode: record.Status,
		}

		if record.Status == models.IdempotentStatusSuccess {
			s.logger.Info("幂等校验通过(数据库):", zap.String("key", idempotentKey))
			return result, true, nil
		}

		if record.Status == models.IdempotentStatusPending {
			s.logger.Warn("操作正在处理中:", zap.String("key", idempotentKey))
			return result, false, errors.New("操作正在处理中，请稍后重试")
		}
	}

	requestJSON, _ := json.Marshal(requestData)

	record = models.IdempotentRecord{
		Key:         idempotentKey,
		OrderNo:     orderNo,
		Operation:   string(operation),
		Status:      models.IdempotentStatusPending,
		RequestData: string(requestJSON),
		CreatedAt:   time.Now(),
		UpdatedAt:   time.Now(),
	}

	err = s.db.Create(&record).Error
	if err != nil {
		if s.isDuplicateKeyError(err) {
			var existingRecord models.IdempotentRecord
			s.db.Where("`key` = ?", idempotentKey).First(&existingRecord)
			result := &IdempotentResult{
				Success:    existingRecord.Status == models.IdempotentStatusSuccess,
				Completed:  existingRecord.Status != models.IdempotentStatusPending,
				Data:       existingRecord.ResultData,
				Error:      existingRecord.ErrorMessage,
				StatusCode: existingRecord.Status,
			}
			return result, existingRecord.Status == models.IdempotentStatusSuccess, nil
		}
		s.logger.Error("创建幂等记录失败:", zap.Error(err))
		return nil, false, err
	}

	s.logger.Info("幂等检查通过，开始处理:", zap.String("key", idempotentKey))
	return nil, false, nil
}

func (s *IdempotentService) MarkSuccess(ctx context.Context, key string, operation models.OperationType, resultData interface{}) error {
	idempotentKey := string(operation) + ":" + key

	resultJSON, _ := json.Marshal(resultData)

	result := s.db.Model(&models.IdempotentRecord{}).
		Where("`key` = ? AND status = ?", idempotentKey, models.IdempotentStatusPending).
		Updates(map[string]interface{}{
			"status":      models.IdempotentStatusSuccess,
			"result_data": string(resultJSON),
			"updated_at":  time.Now(),
		})

	if result.RowsAffected == 0 {
		s.logger.Warn("幂等记录未找到或状态已改变:", zap.String("key", idempotentKey))
		return errors.New("幂等记录状态异常")
	}

	cachedResult := IdempotentResult{
		Success:    true,
		Completed:  true,
		Data:       string(resultJSON),
		StatusCode: models.IdempotentStatusSuccess,
	}
	cachedJSON, _ := json.Marshal(cachedResult)
	s.redisClient.Set(ctx, s.buildRedisKey(idempotentKey), string(cachedJSON), 24*time.Hour)

	s.logger.Info("操作标记为成功:", zap.String("key", idempotentKey))
	return nil
}

func (s *IdempotentService) MarkFailed(ctx context.Context, key string, operation models.OperationType, errMsg string) error {
	idempotentKey := string(operation) + ":" + key

	result := s.db.Model(&models.IdempotentRecord{}).
		Where("`key` = ? AND status = ?", idempotentKey, models.IdempotentStatusPending).
		Updates(map[string]interface{}{
			"status":        models.IdempotentStatusFailed,
			"error_message": errMsg,
			"updated_at":    time.Now(),
		})

	if result.RowsAffected == 0 {
		s.logger.Warn("幂等记录未找到或状态已改变:", zap.String("key", idempotentKey))
		return errors.New("幂等记录状态异常")
	}

	cachedResult := IdempotentResult{
		Success:    false,
		Completed:  true,
		Error:      errMsg,
		StatusCode: models.IdempotentStatusFailed,
	}
	cachedJSON, _ := json.Marshal(cachedResult)
	s.redisClient.Set(ctx, s.buildRedisKey(idempotentKey), string(cachedJSON), 1*time.Hour)

	s.logger.Info("操作标记为失败:", zap.String("key", idempotentKey), zap.String("error", errMsg))
	return nil
}

func (s *IdempotentService) MarkRollback(ctx context.Context, key string, operation models.OperationType) error {
	idempotentKey := string(operation) + ":" + key

	result := s.db.Model(&models.IdempotentRecord{}).
		Where("`key` = ?", idempotentKey).
		Updates(map[string]interface{}{
			"status":     models.IdempotentStatusRollback,
			"updated_at": time.Now(),
		})

	if result.RowsAffected == 0 {
		s.logger.Warn("幂等记录未找到:", zap.String("key", idempotentKey))
		return errors.New("幂等记录未找到")
	}

	s.redisClient.Del(ctx, s.buildRedisKey(idempotentKey))

	s.logger.Info("操作标记为已回滚:", zap.String("key", idempotentKey))
	return nil
}

func (s *IdempotentService) CheckStatus(ctx context.Context, key string, operation models.OperationType) (*models.IdempotentRecord, error) {
	idempotentKey := string(operation) + ":" + key

	var record models.IdempotentRecord
	err := s.db.Where("`key` = ?", idempotentKey).First(&record).Error
	if err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			return nil, nil
		}
		return nil, err
	}

	return &record, nil
}

func (s *IdempotentService) ClearCache(ctx context.Context, key string, operation models.OperationType) error {
	idempotentKey := string(operation) + ":" + key
	return s.redisClient.Del(ctx, s.buildRedisKey(idempotentKey)).Err()
}

func (s *IdempotentService) ExecuteWithIdempotency(
	ctx context.Context,
	key string,
	orderNo string,
	operation models.OperationType,
	requestData interface{},
	executor func() (interface{}, error),
) (interface{}, error) {
	result, completed, err := s.CheckAndStart(ctx, key, orderNo, operation, requestData)
	if err != nil {
		return nil, err
	}

	if completed {
		if result.Success {
			return result.Data, nil
		}
		return nil, errors.New(result.Error)
	}

	execResult, execErr := executor()

	if execErr != nil {
		s.MarkFailed(ctx, key, operation, execErr.Error())
		return nil, execErr
	}

	s.MarkSuccess(ctx, key, operation, execResult)
	return execResult, nil
}

func (s *IdempotentService) buildRedisKey(key string) string {
	return fmt.Sprintf("idempotent:%s", key)
}

func (s *IdempotentService) isDuplicateKeyError(err error) bool {
	if err == nil {
		return false
	}
	errMsg := err.Error()
	return contains(errMsg, "Duplicate entry") || contains(errMsg, "1062") || contains(errMsg, "UNIQUE constraint")
}

func contains(s, substr string) bool {
	return len(s) >= len(substr) && indexOf(s, substr) >= 0
}

func indexOf(s, substr string) int {
	for i := 0; i <= len(s)-len(substr); i++ {
		if s[i:i+len(substr)] == substr {
			return i
		}
	}
	return -1
}
