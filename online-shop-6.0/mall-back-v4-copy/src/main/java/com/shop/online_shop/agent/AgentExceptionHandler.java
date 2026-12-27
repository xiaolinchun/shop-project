package com.shop.online_shop.agent;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Agent 接口专用异常处理：输出 ACP 协议错误对象（带真实 HTTP 状态码）。
 * 只作用于 agent 包 —— Web 端继续走 common.GlobalExceptionHandler（R 格式），互不影响。
 */
@Slf4j
@RestControllerAdvice(basePackages = "com.shop.online_shop.agent")
public class AgentExceptionHandler {

    @ExceptionHandler(AgentApiException.class)
    public ResponseEntity<AgentErrorResponse> handleAgentApi(AgentApiException e) {
        // 记录被拒原因，便于排查平台"测试连接"失败（400 无堆栈，只能靠这条日志）
        log.warn("[agent] 拒绝请求：code={} param={} message={}",
                e.getErrorCode(), e.getParam(), e.getMessage());
        return ResponseEntity.status(e.getErrorCode().getHttpStatus())
                .body(AgentErrorResponse.of(e.getErrorCode(), e.getMessage(), e.getParam()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, BindException.class})
    public ResponseEntity<AgentErrorResponse> handleValidation(BindException e) {
        FieldError fe = e.getBindingResult().getFieldError();
        String param = fe != null ? "$." + fe.getField() : null;
        String message = fe != null ? fe.getDefaultMessage() : "参数校验失败";
        return badRequest(message, param);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<AgentErrorResponse> handleMissingParam(MissingServletRequestParameterException e) {
        return badRequest("缺少必要参数：" + e.getParameterName(), "$." + e.getParameterName());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<AgentErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return badRequest("参数格式不正确：" + e.getName(), "$." + e.getName());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<AgentErrorResponse> handleNotReadable(HttpMessageNotReadableException e) {
        return badRequest("请求体不是合法 JSON", "$.body");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<AgentErrorResponse> handleAll(Exception e) {
        log.error("Agent 接口系统异常", e);
        return ResponseEntity.status(500)
                .body(AgentErrorResponse.of(AgentErrorCode.INTERNAL_ERROR, "系统内部错误", null));
    }

    private ResponseEntity<AgentErrorResponse> badRequest(String message, String param) {
        return ResponseEntity.badRequest()
                .body(AgentErrorResponse.of(AgentErrorCode.INVALID_PARAMS, message, param));
    }
}
