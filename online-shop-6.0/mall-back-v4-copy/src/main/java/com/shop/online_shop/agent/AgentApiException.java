package com.shop.online_shop.agent;

import lombok.Getter;

/**
 * Agent 接口业务异常 —— 由 {@link AgentExceptionHandler} 转为协议错误对象。
 * 仅允许 agent 包内的 Controller / Service 抛出；Web 端继续使用 BusinessException。
 */
@Getter
public class AgentApiException extends RuntimeException {

    private final AgentErrorCode errorCode;
    /** JSONPath 风格出错参数定位，如 "$.size"、"@header.Authorization"；可为 null */
    private final String param;

    public AgentApiException(AgentErrorCode errorCode, String message, String param) {
        super(message);
        this.errorCode = errorCode;
        this.param = param;
    }

    public static AgentApiException invalidParams(String message, String param) {
        return new AgentApiException(AgentErrorCode.INVALID_PARAMS, message, param);
    }
}
