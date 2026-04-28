package com.fulfillment.enums;

import lombok.Getter;

@Getter
public enum ExceptionType {

    INVENTORY_SHORTAGE("INVENTORY_SHORTAGE", "库存不足", "HIGH"),
    WAREHOUSE_EXCEPTION("WAREHOUSE_EXCEPTION", "仓库异常", "MEDIUM"),
    SPLIT_FAILED("SPLIT_FAILED", "拆单失败", "HIGH"),
    SHIP_FAILED("SHIP_FAILED", "发货失败", "MEDIUM"),
    CANCEL_ROLLBACK_FAILED("CANCEL_ROLLBACK_FAILED", "取消回滚失败", "HIGH"),
    ALLOCATE_FAILED("ALLOCATE_FAILED", "仓库分配失败", "MEDIUM"),
    PRE_OCCUPY_FAILED("PRE_OCCUPY_FAILED", "库存预占失败", "HIGH"),
    DEDUCT_FAILED("DEDUCT_FAILED", "库存扣减失败", "HIGH"),
    TIMEOUT("TIMEOUT", "处理超时", "MEDIUM");

    private final String code;
    private final String desc;
    private final String defaultSeverity;

    ExceptionType(String code, String desc, String defaultSeverity) {
        this.code = code;
        this.desc = desc;
        this.defaultSeverity = defaultSeverity;
    }

    public static ExceptionType fromCode(String code) {
        for (ExceptionType type : values()) {
            if (type.getCode().equals(code)) {
                return type;
            }
        }
        return null;
    }
}
