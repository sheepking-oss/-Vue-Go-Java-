package com.fulfillment.enums;

import lombok.Getter;

@Getter
public enum SagaStatus {

    STARTED("STARTED", "已开始"),
    PROCESSING("PROCESSING", "处理中"),
    COMPLETED("COMPLETED", "已完成"),
    COMPENSATING("COMPENSATING", "补偿中"),
    COMPENSATED("COMPENSATED", "已补偿"),
    FAILED("FAILED", "失败");

    private final String code;
    private final String desc;

    SagaStatus(String code, String desc) {
        this.code = code;
        this.desc = desc;
    }
}

@Getter
public enum SagaStepStatus {

    PENDING("PENDING", "待处理"),
    EXECUTING("EXECUTING", "执行中"),
    SUCCEEDED("SUCCEEDED", "执行成功"),
    FAILED("FAILED", "执行失败"),
    COMPENSATING("COMPENSATING", "补偿中"),
    COMPENSATED("COMPENSATED", "补偿成功"),
    COMPENSATION_FAILED("COMPENSATION_FAILED", "补偿失败");

    private final String code;
    private final String desc;

    SagaStepStatus(String code, String desc) {
        this.code = code;
        this.desc = desc;
    }
}

@Getter
public enum SagaType {

    ORDER_CREATE("ORDER_CREATE", "订单创建"),
    ORDER_CANCEL("ORDER_CANCEL", "订单取消"),
    ORDER_SHIP("ORDER_SHIP", "订单发货"),
    INVENTORY_TRANSFER("INVENTORY_TRANSFER", "库存调拨");

    private final String code;
    private final String desc;

    SagaType(String code, String desc) {
        this.code = code;
        this.desc = desc;
    }
}
