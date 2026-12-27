package com.shop.online_shop.agent;

/**
 * ACP 协议规定的错误 type（仅三种，见 A-交付/02-ACP字段对照表.md 第 7 节）。
 */
public enum AgentErrorType {

    INVALID_REQUEST("invalid_request"),
    REQUEST_NOT_IDEMPOTENT("request_not_idempotent"),
    PROCESSING_ERROR("processing_error");

    private final String wire;

    AgentErrorType(String wire) {
        this.wire = wire;
    }

    /** 协议线上传输值，如 "invalid_request" */
    public String getWire() {
        return wire;
    }
}
