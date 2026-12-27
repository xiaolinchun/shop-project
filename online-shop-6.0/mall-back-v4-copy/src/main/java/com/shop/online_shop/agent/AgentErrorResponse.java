package com.shop.online_shop.agent;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * ACP 统一错误对象：{ "type", "code", "message", "param" }。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({"type", "code", "message", "param"})
public class AgentErrorResponse {

    private String type;
    private String code;
    private String message;
    private String param;

    public static AgentErrorResponse of(AgentErrorCode errorCode, String message, String param) {
        return new AgentErrorResponse(
                errorCode.getType().getWire(),
                errorCode.name(),
                message,
                param);
    }
}
