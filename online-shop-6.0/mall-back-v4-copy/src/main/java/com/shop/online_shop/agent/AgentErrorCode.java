package com.shop.online_shop.agent;

/**
 * ACP 协议错误码（大写枚举，禁止把中文提示塞进 code）。
 * 每个 code 固定绑定 HTTP 状态与 type，见 A-交付/02-ACP字段对照表.md 第 7 节。
 */
public enum AgentErrorCode {

    UNAUTHORIZED(401, AgentErrorType.INVALID_REQUEST),
    INVALID_PARAMS(400, AgentErrorType.INVALID_REQUEST),
    PRODUCT_NOT_FOUND(404, AgentErrorType.INVALID_REQUEST),
    CART_NOT_FOUND(404, AgentErrorType.INVALID_REQUEST),
    SESSION_NOT_FOUND(404, AgentErrorType.INVALID_REQUEST),
    MESSAGE_NOT_FOUND(404, AgentErrorType.INVALID_REQUEST),
    SESSION_NOT_CANCELABLE(405, AgentErrorType.INVALID_REQUEST),
    STOCK_NOT_ENOUGH(409, AgentErrorType.INVALID_REQUEST),
    ORDER_ALREADY_EXISTS(409, AgentErrorType.REQUEST_NOT_IDEMPOTENT),
    INTERNAL_ERROR(500, AgentErrorType.PROCESSING_ERROR);

    private final int httpStatus;
    private final AgentErrorType type;

    AgentErrorCode(int httpStatus, AgentErrorType type) {
        this.httpStatus = httpStatus;
        this.type = type;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public AgentErrorType getType() {
        return type;
    }
}
