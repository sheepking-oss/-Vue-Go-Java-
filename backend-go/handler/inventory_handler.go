package handler

import (
	"net/http"
	"strconv"

	"order-fulfillment-go/service"

	"github.com/gin-gonic/gin"
	"go.uber.org/zap"
)

type InventoryHandler struct {
	inventoryService *service.InventoryService
	logger           *zap.Logger
}

func NewInventoryHandler(inventoryService *service.InventoryService, logger *zap.Logger) *InventoryHandler {
	return &InventoryHandler{
		inventoryService: inventoryService,
		logger:           logger,
	}
}

func (h *InventoryHandler) PreOccupy(c *gin.Context) {
	var req service.PreOccupyRequest
	if err := c.ShouldBindJSON(&req); err != nil {
		c.JSON(http.StatusBadRequest, gin.H{
			"code":    400,
			"message": "参数错误: " + err.Error(),
		})
		return
	}

	preOccupy, err := h.inventoryService.PreOccupy(c, &req)
	if err != nil {
		h.logger.Error("库存预占失败", zap.Error(err), zap.String("orderNo", req.OrderNo))
		c.JSON(http.StatusInternalServerError, gin.H{
			"code":    500,
			"message": err.Error(),
		})
		return
	}

	c.JSON(http.StatusOK, gin.H{
		"code":    200,
		"message": "success",
		"data":    preOccupy,
	})
}

func (h *InventoryHandler) BatchPreOccupy(c *gin.Context) {
	var reqs []*service.PreOccupyRequest
	if err := c.ShouldBindJSON(&reqs); err != nil {
		c.JSON(http.StatusBadRequest, gin.H{
			"code":    400,
			"message": "参数错误: " + err.Error(),
		})
		return
	}

	if len(reqs) == 0 {
		c.JSON(http.StatusBadRequest, gin.H{
			"code":    400,
			"message": "请求不能为空",
		})
		return
	}

	err := h.inventoryService.BatchPreOccupy(c, reqs)
	if err != nil {
		h.logger.Error("批量预占失败", zap.Error(err))
		c.JSON(http.StatusInternalServerError, gin.H{
			"code":    500,
			"message": err.Error(),
		})
		return
	}

	c.JSON(http.StatusOK, gin.H{
		"code":    200,
		"message": "批量预占成功",
	})
}

func (h *InventoryHandler) Deduct(c *gin.Context) {
	var req service.DeductRequest
	if err := c.ShouldBindJSON(&req); err != nil {
		c.JSON(http.StatusBadRequest, gin.H{
			"code":    400,
			"message": "参数错误: " + err.Error(),
		})
		return
	}

	err := h.inventoryService.Deduct(c, &req)
	if err != nil {
		h.logger.Error("库存扣减失败", zap.Error(err), zap.String("orderNo", req.OrderNo))
		c.JSON(http.StatusInternalServerError, gin.H{
			"code":    500,
			"message": err.Error(),
		})
		return
	}

	c.JSON(http.StatusOK, gin.H{
		"code":    200,
		"message": "库存扣减成功",
	})
}

func (h *InventoryHandler) Release(c *gin.Context) {
	var req service.ReleaseRequest
	if err := c.ShouldBindJSON(&req); err != nil {
		c.JSON(http.StatusBadRequest, gin.H{
			"code":    400,
			"message": "参数错误: " + err.Error(),
		})
		return
	}

	err := h.inventoryService.Release(c, &req)
	if err != nil {
		h.logger.Error("库存释放失败", zap.Error(err), zap.String("orderNo", req.OrderNo))
		c.JSON(http.StatusInternalServerError, gin.H{
			"code":    500,
			"message": err.Error(),
		})
		return
	}

	c.JSON(http.StatusOK, gin.H{
		"code":    200,
		"message": "库存释放成功",
	})
}

func (h *InventoryHandler) Transfer(c *gin.Context) {
	var req service.TransferRequest
	if err := c.ShouldBindJSON(&req); err != nil {
		c.JSON(http.StatusBadRequest, gin.H{
			"code":    400,
			"message": "参数错误: " + err.Error(),
		})
		return
	}

	err := h.inventoryService.Transfer(c, &req)
	if err != nil {
		h.logger.Error("库存调拨失败", zap.Error(err))
		c.JSON(http.StatusInternalServerError, gin.H{
			"code":    500,
			"message": err.Error(),
		})
		return
	}

	c.JSON(http.StatusOK, gin.H{
		"code":    200,
		"message": "库存调拨成功",
	})
}

func (h *InventoryHandler) GetInventories(c *gin.Context) {
	page, _ := strconv.Atoi(c.DefaultQuery("pageNum", "1"))
	pageSize, _ := strconv.Atoi(c.DefaultQuery("pageSize", "10"))
	warehouseIDStr := c.Query("warehouseId")

	var warehouseID *uint
	if warehouseIDStr != "" {
		id, err := strconv.ParseUint(warehouseIDStr, 10, 64)
		if err == nil {
			uid := uint(id)
			warehouseID = &uid
		}
	}

	inventories, total, err := h.inventoryService.ListInventories(c, warehouseID, page, pageSize)
	if err != nil {
		c.JSON(http.StatusInternalServerError, gin.H{
			"code":    500,
			"message": err.Error(),
		})
		return
	}

	c.JSON(http.StatusOK, gin.H{
		"code": 200,
		"data": gin.H{
			"list":     inventories,
			"total":    total,
			"pageNum":  page,
			"pageSize": pageSize,
		},
	})
}

func (h *InventoryHandler) GetInventoryBySKU(c *gin.Context) {
	warehouseIDStr := c.Param("warehouseId")
	skuCode := c.Param("skuCode")

	warehouseID, err := strconv.ParseUint(warehouseIDStr, 10, 64)
	if err != nil {
		c.JSON(http.StatusBadRequest, gin.H{
			"code":    400,
			"message": "无效的仓库ID",
		})
		return
	}

	inventory, err := h.inventoryService.GetInventoryBySKU(c, uint(warehouseID), skuCode)
	if err != nil {
		c.JSON(http.StatusNotFound, gin.H{
			"code":    404,
			"message": "库存不存在",
		})
		return
	}

	c.JSON(http.StatusOK, gin.H{
		"code": 200,
		"data": inventory,
	})
}

func (h *InventoryHandler) GetSummary(c *gin.Context) {
	summary, err := h.inventoryService.GetInventorySummary(c)
	if err != nil {
		c.JSON(http.StatusInternalServerError, gin.H{
			"code":    500,
			"message": err.Error(),
		})
		return
	}

	c.JSON(http.StatusOK, gin.H{
		"code": 200,
		"data": summary,
	})
}
