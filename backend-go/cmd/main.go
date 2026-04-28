package main

import (
	"context"
	"fmt"
	"log"
	"os"
	"os/signal"
	"syscall"
	"time"

	"order-fulfillment-go/config"
	"order-fulfillment-go/models"
	"order-fulfillment-go/router"
	"order-fulfillment-go/service"

	"github.com/gin-gonic/gin"
	"github.com/go-redis/redis/v8"
	"github.com/streadway/amqp"
	"go.uber.org/zap"
	"go.uber.org/zap/zapcore"
	"gopkg.in/natefinch/lumberjack.v2"
	"gorm.io/driver/mysql"
	"gorm.io/gorm"
	"gorm.io/gorm/logger"
)

func main() {
	config.Init()

	logger := initLogger()
	defer logger.Sync()

	db := initDB(logger)
	if db == nil {
		log.Fatal("数据库初始化失败")
	}

	err := db.AutoMigrate(
		&models.Warehouse{},
		&models.Inventory{},
		&models.PreOccupyStock{},
		&models.InventoryLog{},
		&models.IdempotentRecord{},
		&models.CompensationRecord{},
		&models.InventoryCheckpoint{},
	)
	if err != nil {
		logger.Fatal("数据库迁移失败", zap.Error(err))
	}

	redisClient := initRedis(logger)
	if redisClient == nil {
		log.Fatal("Redis初始化失败")
	}

	rabbitMQConn := initRabbitMQ(logger)
	if rabbitMQConn != nil {
		defer rabbitMQConn.Close()
	}

	if config.AppConfig.Server.Mode == "release" {
		gin.SetMode(gin.ReleaseMode)
	}

	r := gin.Default()

	r.Use(CORSMiddleware())

	router.SetupRoutes(r, db, redisClient, logger)

	startInventoryCleaner(db, redisClient, logger)

	serverAddr := fmt.Sprintf(":%d", config.AppConfig.Server.Port)
	logger.Info("服务启动", zap.String("address", serverAddr))

	go func() {
		if err := r.Run(serverAddr); err != nil {
			logger.Fatal("服务启动失败", zap.Error(err))
		}
	}()

	quit := make(chan os.Signal, 1)
	signal.Notify(quit, syscall.SIGINT, syscall.SIGTERM)
	<-quit

	logger.Info("服务正在关闭...")
}

func initLogger() *zap.Logger {
	cfg := config.AppConfig.Log

	writeSyncer := zapcore.AddSync(&lumberjack.Logger{
		Filename:   cfg.Filename,
		MaxSize:    cfg.MaxSize,
		MaxBackups: cfg.MaxBackups,
		MaxAge:     cfg.MaxAge,
		Compress:   true,
	})

	consoleSyncer := zapcore.AddSync(os.Stdout)

	encoderConfig := zap.NewProductionEncoderConfig()
	encoderConfig.EncodeTime = zapcore.ISO8601TimeEncoder
	encoderConfig.EncodeLevel = zapcore.CapitalLevelEncoder

	level := zap.InfoLevel
	switch cfg.Level {
	case "debug":
		level = zap.DebugLevel
	case "info":
		level = zap.InfoLevel
	case "warn":
		level = zap.WarnLevel
	case "error":
		level = zap.ErrorLevel
	}

	core := zapcore.NewTee(
		zapcore.NewCore(zapcore.NewJSONEncoder(encoderConfig), writeSyncer, level),
		zapcore.NewCore(zapcore.NewConsoleEncoder(encoderConfig), consoleSyncer, level),
	)

	return zap.New(core, zap.AddCaller(), zap.AddStacktrace(zap.ErrorLevel))
}

func initDB(logger *zap.Logger) *gorm.DB {
	cfg := config.AppConfig.MySQL

	db, err := gorm.Open(mysql.Open(cfg.DSN()), &gorm.Config{
		Logger: logger.Default.LogMode(logger.Info),
	})
	if err != nil {
		logger.Error("数据库连接失败", zap.Error(err))
		return nil
	}

	sqlDB, err := db.DB()
	if err != nil {
		logger.Error("获取数据库实例失败", zap.Error(err))
		return nil
	}

	sqlDB.SetMaxIdleConns(cfg.MaxIdleConns)
	sqlDB.SetMaxOpenConns(cfg.MaxOpenConns)
	sqlDB.SetConnMaxLifetime(time.Duration(cfg.ConnMaxLifetime) * time.Second)

	logger.Info("数据库连接成功")
	return db
}

func initRedis(logger *zap.Logger) *redis.Client {
	cfg := config.AppConfig.Redis

	client := redis.NewClient(&redis.Options{
		Addr:         cfg.Addr(),
		Password:     cfg.Password,
		DB:           cfg.DB,
		PoolSize:     cfg.PoolSize,
		MinIdleConns: cfg.MinIdleConns,
	})

	_, err := client.Ping(context.Background()).Result()
	if err != nil {
		logger.Error("Redis连接失败", zap.Error(err))
		return nil
	}

	logger.Info("Redis连接成功")
	return client
}

func initRabbitMQ(logger *zap.Logger) *amqp.Connection {
	cfg := config.AppConfig.RabbitMQ

	conn, err := amqp.Dial(cfg.URL())
	if err != nil {
		logger.Warn("RabbitMQ连接失败", zap.Error(err))
		return nil
	}

	logger.Info("RabbitMQ连接成功")
	return conn
}

func CORSMiddleware() gin.HandlerFunc {
	return func(c *gin.Context) {
		c.Writer.Header().Set("Access-Control-Allow-Origin", "*")
		c.Writer.Header().Set("Access-Control-Allow-Credentials", "true")
		c.Writer.Header().Set("Access-Control-Allow-Headers", "Content-Type, Content-Length, Accept-Encoding, X-CSRF-Token, Authorization, accept, origin, Cache-Control, X-Requested-With")
		c.Writer.Header().Set("Access-Control-Allow-Methods", "POST, OPTIONS, GET, PUT, DELETE")

		if c.Request.Method == "OPTIONS" {
			c.AbortWithStatus(204)
			return
		}

		c.Next()
	}
}

func startInventoryCleaner(db *gorm.DB, redisClient *redis.Client, logger *zap.Logger) {
	ticker := time.NewTicker(5 * time.Minute)

	go func() {
		for range ticker.C {
			logger.Info("开始清理过期预占库存")
			inventoryService := service.NewInventoryService(db, redisClient, logger)
			if err := inventoryService.CleanExpiredPreOccupy(context.Background()); err != nil {
				logger.Error("清理过期预占库存失败", zap.Error(err))
			}
		}
	}()
}
