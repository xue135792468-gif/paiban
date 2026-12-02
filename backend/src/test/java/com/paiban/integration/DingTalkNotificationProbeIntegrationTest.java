package com.paiban.integration;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;

import com.paiban.common.settings.SettingsService;
import com.paiban.identity.domain.AppUserRepository;
import com.paiban.integration.dingtalk.FakeDingTalkClient;
import com.paiban.support.ApiIntegrationTest;
import io.restassured.response.ValidatableResponse;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * 票 01：工作通知探针只验证「AgentId + 应用工作通知权限」这一条真实链路，
 * 不写业务表；所有不满足前置条件的账号都得到可操作的中文提示。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class DingTalkNotificationProbeIntegrationTest extends ApiIntegrationTest {

    private static final String PASSWORD = "probe-admin-pass";

    @Autowired
    private FakeDingTalkClient fakeDingTalk;

    @Autowired
    private AppUserRepository users;

    private final List<String> createdAccounts = new ArrayList<>();

    @BeforeEach
    void resetFakeAndAgentId() {
        fakeDingTalk.resetToDefault();
        resetIntegrationSettings();
        settingsService.put(SettingsService.DINGTALK_AGENT_ID, "");
    }

    @AfterEach
    void cleanUpCreatedAccountsAndSettings() {
        for (String username : createdAccounts) {
            users.findByUsername(username).ifPresent(users::delete);
        }
        createdAccounts.clear();
        users.flush();
        settingsService.put(SettingsService.DINGTALK_ENABLED, "false");
        settingsService.put(SettingsService.DINGTALK_AGENT_ID, "");
    }

    @Test
    void rejectsTheProbeWhenDingtalkIsDisabled() {
        probe(adminToken())
                .statusCode(400)
                .body("message", containsString("请先启用钉钉集成"));
    }

    @Test
    void rejectsTheProbeWhenAgentIdIsMissing() {
        configure(true, "");

        probe(adminToken())
                .statusCode(400)
                .body("message", containsString("请先填写 AgentId"));
    }

    @Test
    void rejectsAnAdminAccountWithoutALinkedTeacherProfile() {
        configure(true, "1000");
        String token = login(createSuperAdmin("probe_admin_unbound", null), PASSWORD);

        probe(token)
                .statusCode(400)
                .body("message", containsString("当前管理员账号尚未绑定钉钉教师档案"));
    }

    @Test
    void rejectsAnAdminWhoseTeacherHasNoDingtalkUserId() {
        configure(true, "1000");
        long teacherId = createTeacher("未绑定通知管理员", null);
        String token = login(createSuperAdmin("probe_admin_no_uid", teacherId), PASSWORD);

        probe(token)
                .statusCode(400)
                .body("message", containsString("当前管理员账号尚未绑定钉钉教师档案"));
    }

    @Test
    void sendsTheTestWorkNotificationToTheBoundTeacher() {
        configure(true, "1000");
        long teacherId = createTeacher("通知管理员", "dd-probe-admin");
        String token = login(createSuperAdmin("probe_admin_bound", teacherId), PASSWORD);

        probe(token)
                .statusCode(200)
                .body("success", equalTo(true))
                .body("message", containsString("通知管理员"))
                .body("message", containsString("测试工作通知已发送"));
    }

    private ValidatableResponse probe(String token) {
        return as(token).when().post("/api/integrations/dingtalk/test-notification").then();
    }

    private void configure(boolean enabled, String agentId) {
        as(adminToken()).body(Map.of(
                        "enabled", enabled,
                        "appKey", "probe-key",
                        "appSecret", "probe-secret",
                        "agentId", agentId,
                        "corpId", "",
                        "syncStrategy", "dingtalk"))
                .when().put("/api/integrations/dingtalk/config")
                .then().statusCode(200);
    }

    private long createTeacher(String name, String dingtalkUserId) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        if (dingtalkUserId != null) {
            body.put("dingtalkUserId", dingtalkUserId);
        }
        return as(adminToken()).body(body)
                .when().post("/api/teachers")
                .then().statusCode(200).extract().jsonPath().getLong("id");
    }

    /** 独立的超管账号：避免改动种子 admin 的教师关联，测试之间互不污染。 */
    private String createSuperAdmin(String username, Long teacherId) {
        Map<String, Object> body = new HashMap<>();
        body.put("username", username);
        body.put("password", PASSWORD);
        body.put("displayName", username);
        body.put("roleCodes", List.of("super_admin"));
        if (teacherId != null) {
            body.put("teacherId", teacherId);
        }
        as(adminToken()).body(body)
                .when().post("/api/users")
                .then().statusCode(200);
        createdAccounts.add(username);
        return username;
    }
}
