package com.shop.online_shop.agent.cart.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;

import java.io.IOException;

/**
 * 严格整数反序列化器（D 修复）：
 * 只接受 JSON 整数（或纯数字字符串），拒绝 1.5、true、对象等。
 *
 * Jackson 默认开启 ACCEPT_FLOAT_AS_INT，会把 quantity=1.5 静默截断成 1；
 * 数量是交易口径字段，必须显式报错（400 INVALID_PARAMS），不得篡改用户意图。
 */
public class StrictIntegerDeserializer extends JsonDeserializer<Integer> {

    @Override
    public Integer deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
        if (p.hasToken(JsonToken.VALUE_NUMBER_INT)) {
            return p.getIntValue();
        }
        if (p.hasToken(JsonToken.VALUE_STRING)) {
            String text = p.getText().trim();
            if (!text.isEmpty()) {
                try {
                    return Integer.valueOf(text);
                } catch (NumberFormatException ignored) {
                    // 落到统一错误分支
                }
            }
        }
        return (Integer) ctxt.handleUnexpectedToken(Integer.class, p);
    }
}
