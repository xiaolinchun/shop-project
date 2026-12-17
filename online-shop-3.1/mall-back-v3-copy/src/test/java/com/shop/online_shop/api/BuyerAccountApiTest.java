package com.shop.online_shop.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

@DisplayName("买家端-账号接口（2.5-2.6）")
class BuyerAccountApiTest extends ApiTestBase {

    private Map<String, Object> registerBody(String username, String password, String phone) {
        Map<String, Object> body = new HashMap<>();
        body.put("username", username);
        body.put("password", password);
        body.put("phone", phone);
        return body;
    }

    @Test
    @DisplayName("2.5 注册成功：返回48位登录令牌并落库")
    void register_success() throws Exception {
        JsonNode data = expectSuccess(postAs("/api/buyer/register",
                registerBody("newbuyer", "12345678", "13711112222"), null));

        assertEquals(48, data.asText().length());
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM buyer_account WHERE username = 'newbuyer'", Integer.class);
        assertEquals(1, count);
        String hash = jdbc.queryForObject(
                "SELECT password_hash FROM buyer_account WHERE username = 'newbuyer'", String.class);
        assertNotEquals("12345678", hash, "密码必须以 BCrypt 密文存储");
    }

    @Test
    @DisplayName("2.5 注册成功：用户名首尾空格会被去除")
    void register_trimsUsername() throws Exception {
        expectSuccess(postAs("/api/buyer/register",
                registerBody("  trimuser  ", "12345678", "13711112222"), null));

        Map<String, Object> login = new HashMap<>();
        login.put("username", "trimuser");
        login.put("password", "12345678");
        expectSuccess(postAs("/api/buyer/login", login, null));
    }

    @Test
    @DisplayName("2.5 注册失败：用户名重复")
    void register_duplicateUsername() throws Exception {
        expectFail(postAs("/api/buyer/register",
                registerBody("buyer01", "12345678", "13711112222"), null), "用户名已存在");
    }

    @Test
    @DisplayName("2.5 注册失败：用户名为空")
    void register_blankUsername() throws Exception {
        expectFail(postAs("/api/buyer/register",
                registerBody("   ", "12345678", "13711112222"), null), "用户名不能为空");
    }

    @Test
    @DisplayName("2.5 注册失败：密码少于8位")
    void register_shortPassword() throws Exception {
        expectFail(postAs("/api/buyer/register",
                registerBody("newbuyer", "1234567", "13711112222"), null), "密码长度不能少于8位");
    }

    @Test
    @DisplayName("2.5 注册失败：手机号为空")
    void register_missingPhone() throws Exception {
        Map<String, Object> body = registerBody("newbuyer", "12345678", null);
        expectFail(postAs("/api/buyer/register", body, null), "手机号不能为空");
    }

    @Test
    @DisplayName("2.6 登录成功：返回新的登录令牌")
    void login_success() throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("username", "buyer01");
        body.put("password", "buyer12345");

        JsonNode data = expectSuccess(postAs("/api/buyer/login", body, null));

        assertEquals(48, data.asText().length());
        assertNotEquals(BUYER_TOKEN, data.asText(), "登录后应刷新令牌");
        String stored = jdbc.queryForObject(
                "SELECT token FROM buyer_account WHERE username = 'buyer01'", String.class);
        assertEquals(data.asText(), stored);
    }

    @Test
    @DisplayName("2.6 登录失败：密码错误")
    void login_wrongPassword() throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("username", "buyer01");
        body.put("password", "wrong-password");
        expectFail(postAs("/api/buyer/login", body, null), "用户名或密码错误");
    }

    @Test
    @DisplayName("2.6 登录失败：用户名不存在")
    void login_unknownUser() throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("username", "nobody");
        body.put("password", "buyer12345");
        expectFail(postAs("/api/buyer/login", body, null), "用户名或密码错误");
    }

    @Test
    @DisplayName("2.6 登录失败：密码为空")
    void login_blankPassword() throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("username", "buyer01");
        body.put("password", "");
        expectFail(postAs("/api/buyer/login", body, null), "密码不能为空");
    }

    @Test
    @DisplayName("2.5/2.6 注册后可用新账号登录")
    void registerThenLogin() throws Exception {
        expectSuccess(postAs("/api/buyer/register",
                registerBody("flowbuyer", "password123", "13600001111"), null));

        Map<String, Object> login = new HashMap<>();
        login.put("username", "flowbuyer");
        login.put("password", "password123");
        JsonNode token = expectSuccess(postAs("/api/buyer/login", login, null));
        assertEquals(48, token.asText().length());
    }
}
