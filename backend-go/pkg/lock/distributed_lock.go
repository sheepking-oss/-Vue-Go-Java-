package lock

import (
	"context"
	"fmt"
	"math"
	"sync"
	"time"

	"github.com/go-redis/redis/v8"
	"github.com/google/uuid"
)

type DistributedLock struct {
	redisClient *redis.Client
}

type Lock struct {
	key        string
	value      string
	expiration time.Duration
	startTime  time.Time
}

type LockOptions struct {
	MaxRetry      int
	RetryInterval time.Duration
	WatchDog      bool
	WatchDogInterval time.Duration
}

var DefaultLockOptions = LockOptions{
	MaxRetry:         3,
	RetryInterval:    100 * time.Millisecond,
	WatchDog:         true,
	WatchDogInterval: 10 * time.Second,
}

func NewDistributedLock(redisClient *redis.Client) *DistributedLock {
	return &DistributedLock{
		redisClient: redisClient,
	}
}

func (d *DistributedLock) TryLock(ctx context.Context, key string, expiration time.Duration) (*Lock, bool, error) {
	return d.TryLockWithOptions(ctx, key, expiration, DefaultLockOptions)
}

func (d *DistributedLock) TryLockWithOptions(ctx context.Context, key string, expiration time.Duration, opts LockOptions) (*Lock, bool, error) {
	value := uuid.New().String()
	lockKey := d.buildKey(key)

	for i := 0; i <= opts.MaxRetry; i++ {
		select {
		case <-ctx.Done():
			return nil, false, ctx.Err()
		default:
		}

		ok, err := d.redisClient.SetNX(ctx, lockKey, value, expiration).Result()
		if err != nil {
			return nil, false, fmt.Errorf("setnx failed: %w", err)
		}

		if ok {
			lock := &Lock{
				key:        key,
				value:      value,
				expiration: expiration,
				startTime:  time.Now(),
			}

			if opts.WatchDog {
				d.startWatchDog(ctx, lock, opts.WatchDogInterval)
			}

			return lock, true, nil
		}

		if i < opts.MaxRetry {
			waitTime := d.calculateBackoff(i, opts.RetryInterval)
			select {
			case <-time.After(waitTime):
			case <-ctx.Done():
				return nil, false, ctx.Err()
			}
		}
	}

	return nil, false, nil
}

func (d *DistributedLock) Lock(ctx context.Context, key string, expiration time.Duration, maxWait time.Duration) (*Lock, error) {
	startTime := time.Now()
	opts := LockOptions{
		MaxRetry:         math.MaxInt32,
		RetryInterval:    50 * time.Millisecond,
		WatchDog:         true,
		WatchDogInterval: 10 * time.Second,
	}

	for {
		elapsed := time.Since(startTime)
		if elapsed >= maxWait {
			return nil, fmt.Errorf("timeout waiting for lock: %s, waited %v", key, elapsed)
		}

		remaining := maxWait - elapsed
		tryCtx, cancel := context.WithTimeout(ctx, remaining)
		defer cancel()

		lock, ok, err := d.TryLockWithOptions(tryCtx, key, expiration, opts)
		if err != nil && err != context.DeadlineExceeded && err != context.Canceled {
			return nil, err
		}

		if ok {
			return lock, nil
		}

		select {
		case <-ctx.Done():
			return nil, ctx.Err()
		case <-time.After(100 * time.Millisecond):
		}
	}
}

func (d *DistributedLock) Unlock(ctx context.Context, lock *Lock) error {
	if lock == nil {
		return nil
	}

	script := `
		if redis.call("GET", KEYS[1]) == ARGV[1] then
			return redis.call("DEL", KEYS[1])
		else
			return 0
		end
	`

	result, err := d.redisClient.Eval(ctx, script, []string{d.buildKey(lock.key)}, lock.value).Result()
	if err != nil {
		return fmt.Errorf("unlock failed: %w", err)
	}

	if result == int64(0) {
		return fmt.Errorf("lock not held or already released: %s", lock.key)
	}

	return nil
}

func (d *DistributedLock) Refresh(ctx context.Context, lock *Lock, newExpiration time.Duration) error {
	if lock == nil {
		return fmt.Errorf("lock is nil")
	}

	script := `
		if redis.call("GET", KEYS[1]) == ARGV[1] then
			return redis.call("PEXPIRE", KEYS[1], ARGV[2])
		else
			return 0
		end
	`

	result, err := d.redisClient.Eval(ctx, script,
		[]string{d.buildKey(lock.key)},
		lock.value,
		newExpiration.Milliseconds()).Result()

	if err != nil {
		return fmt.Errorf("refresh lock failed: %w", err)
	}

	if result == int64(0) {
		return fmt.Errorf("lock not held: %s", lock.key)
	}

	lock.expiration = newExpiration
	return nil
}

func (d *DistributedLock) IsLocked(ctx context.Context, key string) (bool, error) {
	result, err := d.redisClient.Exists(ctx, d.buildKey(key)).Result()
	if err != nil {
		return false, err
	}
	return result > 0, nil
}

func (d *DistributedLock) GetLockTTL(ctx context.Context, key string) (time.Duration, error) {
	ttl, err := d.redisClient.TTL(ctx, d.buildKey(key)).Result()
	if err != nil {
		return 0, err
	}
	return ttl, nil
}

func (d *DistributedLock) ForceUnlock(ctx context.Context, key string) error {
	return d.redisClient.Del(ctx, d.buildKey(key)).Err()
}

type MultiLock struct {
	locks []*Lock
	d     *DistributedLock
	mu    sync.Mutex
}

func (d *DistributedLock) MultiLock(ctx context.Context, keys []string, expiration time.Duration, maxWait time.Duration) (*MultiLock, error) {
	if len(keys) == 0 {
		return nil, fmt.Errorf("no keys provided")
	}

	sortedKeys := d.sortKeys(keys)

	var acquiredLocks []*Lock
	success := false

	defer func() {
		if !success {
			for _, l := range acquiredLocks {
				d.Unlock(ctx, l)
			}
		}
	}()

	startTime := time.Now()

	for _, key := range sortedKeys {
		remainingWait := maxWait - time.Since(startTime)
		if remainingWait <= 0 {
			return nil, fmt.Errorf("timeout waiting for multi-lock")
		}

		lock, err := d.Lock(ctx, key, expiration, remainingWait)
		if err != nil {
			return nil, fmt.Errorf("failed to acquire lock for key %s: %w", key, err)
		}

		acquiredLocks = append(acquiredLocks, lock)
	}

	success = true
	return &MultiLock{
		locks: acquiredLocks,
		d:     d,
	}, nil
}

func (m *MultiLock) Unlock(ctx context.Context) error {
	m.mu.Lock()
	defer m.mu.Unlock()

	var lastErr error
	for i := len(m.locks) - 1; i >= 0; i-- {
		if err := m.d.Unlock(ctx, m.locks[i]); err != nil {
			lastErr = err
		}
	}

	m.locks = nil
	return lastErr
}

func (m *MultiLock) Locks() []*Lock {
	return m.locks
}

func (d *DistributedLock) startWatchDog(ctx context.Context, lock *Lock, interval time.Duration) {
	go func() {
		ticker := time.NewTicker(interval)
		defer ticker.Stop()

		for {
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
				elapsed := time.Since(lock.startTime)
				if elapsed >= lock.expiration/2 {
					refreshCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
					err := d.Refresh(refreshCtx, lock, lock.expiration)
					cancel()

					if err != nil {
						return
					}
					lock.startTime = time.Now()
				}
			}
		}
	}()
}

func (d *DistributedLock) sortKeys(keys []string) []string {
	result := make([]string, len(keys))
	copy(result, keys)

	for i := 0; i < len(result)-1; i++ {
		for j := i + 1; j < len(result); j++ {
			if result[i] > result[j] {
				result[i], result[j] = result[j], result[i]
			}
		}
	}

	return result
}

func (d *DistributedLock) calculateBackoff(retryCount int, baseInterval time.Duration) time.Duration {
	exponential := time.Duration(math.Pow(2, float64(retryCount))) * baseInterval
	maxBackoff := 2 * time.Second

	if exponential > maxBackoff {
		exponential = maxBackoff
	}

	jitter := time.Duration(float64(exponential) * (0.5 + 0.5*float64(time.Now().UnixNano()%1000)/1000))
	return jitter
}

func (d *DistributedLock) buildKey(key string) string {
	return fmt.Sprintf("lock:inventory:%s", key)
}

func (l *Lock) Key() string {
	return l.key
}

func (l *Lock) Value() string {
	return l.value
}

func (l *Lock) Expiration() time.Duration {
	return l.expiration
}

func (l *Lock) Elapsed() time.Duration {
	return time.Since(l.startTime)
}
