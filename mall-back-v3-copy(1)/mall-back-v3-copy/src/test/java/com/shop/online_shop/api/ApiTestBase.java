package com.shop.online_shop.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 接口测试基类：加载完整 Spring 上下文 + 内存 H2 数据库 + MockMvc。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
abstract class ApiTestBase {

    protected static final String BUYER_TOKEN = "buyer-token";
    protected static final String BUYER2_TOKEN = "buyer2-token";
    protected static final String SELLER_TOKEN = "seller-token";
    protected static final String SELLER2_TOKEN = "seller2-token";

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected ObjectMapper objectMapper;

    @Autowired
    protected JdbcTemplate jdbc;

    @BeforeEach
    void resetDatabase() {
        TestData.reset(jdbc);
    }

    // ===================== 请求构造 =====================

    protected MockHttpServletRequestBuilder getAs(String url, String token) {
        MockHttpServletRequestBuilder builder = get(url);
        return withToken(builder, token);
    }

    protected MockHttpServletRequestBuilder postAs(String url, Object body, String token) throws Exception {
        MockHttpServletRequestBuilder builder = post(url)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body));
        return withToken(builder, token);
    }

    protected MockHttpServletRequestBuilder postEmptyAs(String url, String token) {
        return withToken(post(url), token);
    }

    protected MockHttpServletRequestBuilder putAs(String url, String token) {
        return withToken(put(url), token);
    }

    protected MockHttpServletRequestBuilder deleteAs(String url, String token) {
        return withToken(delete(url), token);
    }

    private MockHttpServletRequestBuilder withToken(MockHttpServletRequestBuilder builder, String token) {
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return builder;
    }

    // ===================== 响应断言 =====================

    /** 执行请求并解析响应体为 JSON 树 */
    protected JsonNode call(MockHttpServletRequestBuilder builder) throws Exception {
        MvcResult result = mockMvc.perform(builder).andExpect(status().isOk()).andReturn();
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(body);
    }

    /** 断言成功（code=200）并返回 data 节点 */
    protected JsonNode expectSuccess(MockHttpServletRequestBuilder builder) throws Exception {
        JsonNode body = call(builder);
        assertEquals(200, body.path("code").asInt(), "响应应成功，实际响应：" + body);
        return body.path("data");
    }

    /** 断言业务失败（code=500）且提示信息一致 */
    protected void expectFail(MockHttpServletRequestBuilder builder, String expectedMsg) throws Exception {
        JsonNode body = call(builder);
        assertEquals(500, body.path("code").asInt(), "响应应失败，实际响应：" + body);
        assertEquals(expectedMsg, body.path("msg").asText());
    }

    /** 断言响应中不出现敏感字段 */
    protected JsonNode expectSuccessWithoutFields(MockHttpServletRequestBuilder builder, String... fieldNames)
            throws Exception {
        JsonNode data = expectSuccess(builder);
        String raw = data.toString();
        for (String field : fieldNames) {
            assertEquals(false, raw.contains("\"" + field + "\""), "响应不应包含敏感字段 " + field + "，实际：" + raw);
        }
        return data;
    }
}
