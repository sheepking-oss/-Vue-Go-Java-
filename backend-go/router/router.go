package router

import (
	"order-fulfillment-go/handler"
	"order-fulfillment-go/service"

	"github.com/gin-gonic/gin"
	"github.com/go-redis/redis/v8"
	"go.uber.org/zap"
	"gorm.io/gorm"
)

func SetupRoutes(r *gin.Engine, db *gorm.DB, redisClient *redis.Client, logger *zap.Logger) {
	inventoryService := service.NewInventoryService(db, redisClient, logger)
	warehouseService := service.NewWarehouseService(db, redisClient, logger)

	inventoryHandler := handler.NewInventoryHandler(inventoryService, logger)
	warehouseHandler := handler.NewWarehouseHandler(warehouseService, logger)

	api := r.Group("/api")
	{
		api.GET("/health", func(c *gin.Context) {
			c.JSON(200, gin.H{
				"code":    200,
				"message": "ok",
			})
		})

		inventory := api.Group("/inventory")
		{
			inventory.POST("/pre-occupy", inventoryHandler.PreOccupy)
			inventory.POST("/batch-pre-occupy", inventoryHandler.BatchPreOccupy)
			inventory.POST("/deduct", inventoryHandler.Deduct)
			inventory.POST("/release", inventoryHandler.Release)
			inventory.POST("/transfer", inventoryHandler.Transfer)

			inventory.GET("/inventories", inventoryHandler.GetInventories)
			inventory.GET("/inventories/:warehouseId/sku/:skuCode", inventoryHandler.GetInventoryBySKU)
			inventory.GET("/summary", inventoryHandler.GetSummary)
		}

		warehouse := api.Group("/warehouse")
		{
			warehouse.POST("/allocate", warehouseHandler.Allocate)
			warehouse.GET("/warehouses", warehouseHandler.GetWarehouses)
			warehouse.GET("/warehouses/:id", warehouseHandler.GetWarehouseByID)
			warehouse.GET("/warehouses/:id/capacity", warehouseHandler.GetCapacity)
			warehouse.POST("/warehouses", warehouseHandler.CreateWarehouse)
			warehouse.PUT("/warehouses/:id", warehouseHandler.UpdateWarehouse)
			warehouse.DELETE("/warehouses/:id", warehouseHandler.DeleteWarehouse)
		}
	}
}
