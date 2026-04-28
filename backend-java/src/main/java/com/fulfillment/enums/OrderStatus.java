package com.fulfillment.enums;

import lombok.Getter;

@Getter
public enum OrderStatus {

    PENDING("PENDING", "待处理"),
    SPLIT("SPLIT", "已拆单"),
    ALLOCATED("ALLOCATED", "已分配仓库"),
    SHIPPING("SHIPPING", "发货中"),
    COMPLETED("COMPLETED", "已完成"),
    CANCELLED("CANCELLED", "已取消"),
    EXCEPTION("EXCEPTION", "异常");

    private final String code;
    private final String desc;

    OrderStatus(String code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    public static OrderStatus fromCode(String code) {
        for (OrderStatus status : values()) {
            if (status.getCode().equals(code)) {
                return status;
            }
        }
        return null;
    }

    public static boolean canTransition(String from, String to) {
        OrderStatus fromStatus = fromCode(from);
        OrderStatus toStatus = fromCode(to);
        
        if (fromStatus == null || toStatus == null) {
            return false;
        }

        return switch (fromStatus) {
            case PENDING -> toStatus == SPLIT || toStatus == ALLOCATED || toStatus == CANCELLED || toStatus == EXCEPTION;
            case SPLIT -> toStatus == ALLOCATED || toStatus == CANCELLED || toStatus == EXCEPTION;
            case ALLOCATED -> toStatus == SHIPPING || toStatus == CANCELLED || toStatus == EXCEPTION;
            case SHIPPING -> toStatus == COMPLETED || toStatus == EXCEPTION;
            case COMPLETED -> false;
            case CANCELLED -> false;
            case EXCEPTION -> toStatus == PENDING || toStatus == ALLOCATED || toStatus == CANCELLED;
        };
    }
}
