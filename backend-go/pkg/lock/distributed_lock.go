package lock

import (
	"context"
	"fmt"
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
}

func NewDistributedLock(redisClient *redis.Client) *DistributedLock {
	return &DistributedLock{
		redisClient: redisClient,
	}
}

func (d *DistributedLock) TryLock(ctx context.Context, key string, expiration time.Duration) (*Lock, bool, error) {
	value := uuid.New().String()
	
	ok, err := d.redisClient.SetNX(ctx, d.buildKey(key), value, expiration).Result()
	if err != nil {
		return nil, false, err
	}

	if !ok {
		return nil, false, nil
	}

	return &Lock{
		key:        key,
		value:      value,
		expiration: expiration,
	}, true, nil
}

func (d *DistributedLock) Lock(ctx context.Context, key string, expiration time.Duration, maxWait time.Duration) (*Lock, error) {
	startTime := time.Now()

	for {
		lock, ok, err := d.TryLock(ctx, key, expiration)
		if err != nil {
			return nil, err
		}
		if ok {
			return lock, nil
		}

		if time.Since(startTime) >= maxWait {
			return nil, fmt.Errorf("timeout waiting for lock: %s", key)
		}

		time.Sleep(100 * time.Millisecond)
	}
}

func (d *DistributedLock) Unlock(ctx context.Context, lock *Lock) error {
	script := `
		if redis.call("GET", KEYS[1]) == ARGV[1] then
			return redis.call("DEL", KEYS[1])
		else
			return 0
		end
	`

	result, err := d.redisClient.Eval(ctx, script, []string{d.buildKey(lock.key)}, lock.value).Result()
	if err != nil {
		return err
	}

	if result == int64(0) {
		return fmt.Errorf("lock not held or already released: %s", lock.key)
	}

	return nil
}

func (d *DistributedLock) Refresh(ctx context.Context, lock *Lock, newExpiration time.Duration) error {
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
		return err
	}

	if result == int64(0) {
		return fmt.Errorf("lock not held: %s", lock.key)
	}

	lock.expiration = newExpiration
	return nil
}

func (d *DistributedLock) buildKey(key string) string {
	return fmt.Sprintf("lock:inventory:%s", key)
}

type MultiLock struct {
	locks []*Lock
	d     *DistributedLock
}

func (d *DistributedLock) MultiLock(ctx context.Context, keys []string, expiration time.Duration, maxWait time.Duration) (*MultiLock, error) {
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

	for _, key := range keys {
		remainingWait := maxWait - time.Since(startTime)
		if remainingWait <= 0 {
			return nil, fmt.Errorf("timeout waiting for multi-lock")
		}

		lock, err := d.Lock(ctx, key, expiration, remainingWait)
		if err != nil {
			return nil, err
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
	var lastErr error
	for _, l := range m.locks {
		if err := m.d.Unlock(ctx, l); err != nil {
			lastErr = err
		}
	}
	return lastErr
}
