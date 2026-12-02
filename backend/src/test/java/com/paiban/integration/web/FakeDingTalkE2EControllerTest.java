package com.paiban.integration.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.paiban.integration.dingtalk.FakeDingTalkClient;
import com.paiban.integration.domain.DingHomeSchoolDept;
import com.paiban.integration.domain.DingUser;
import com.paiban.integration.domain.HomeSchoolDeptType;
import com.paiban.support.ApiIntegrationTest;
import io.restassured.response.Response;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

/**
 * 票 05：E2E 种子端点的契约测试。
 *
 * <p>只验证 fake 模式下三个端点能改变 {@link FakeDingTalkClient} 状态，以及
 * fake=false 时控制器不会被注册；这些端点绝不能出现在生产配置里。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@TestPropertySource(properties = {
    "paiban.integration.dingtalk.fake=true",
    "paiban.integration.dingtalk.e2e-seed=true"
})
class FakeDingTalkE2EControllerTest extends ApiIntegrationTest {

    @Autowired
    private FakeDingTalkClient fakeDingTalk;

    @BeforeEach
    void resetFakeDirectory() {
        resetIntegrationSettings();
        fakeDingTalk.resetToDefault();
    }

    @Test
    void resetRestoresTheDefaultStaffDirectoryAndClearsHomeSchool() {
        String admin = adminToken();
        seedUser(admin, Map.of("userId", "dd-e2e-reset", "name", "重置前老师"));
        seedHomeSchool(admin, Map.of(
                "departments", List.of(Map.of(
                        "deptId", 7001L, "name", "重置前小学部", "deptType", "PERIOD")),
                "rosters", List.of()));

        as(admin).when().post("/api/e2e/dingtalk/reset").then()
                .statusCode(200)
                .body("status", equalTo("ok"));

        List<DingUser> users = fakeDingTalk.listUsers(1L, 0, 100).users();
        assertThat(users).extracting(DingUser::userId).containsExactly("dd-001", "dd-002");
        assertThat(fakeDingTalk.listHomeSchoolDepartments(null)).isEmpty();
    }

    @Test
    void clearUsersRemovesStaffWithoutTouchingTheRootDepartment() {
        String admin = adminToken();
        seedUser(admin, Map.of("userId", "dd-e2e-clear", "name", "待清空老师"));

        as(admin).when().post("/api/e2e/dingtalk/clear-users").then()
                .statusCode(200)
                .body("status", equalTo("ok"));

        assertThat(fakeDingTalk.listUsers(1L, 0, 100).users()).isEmpty();
        assertThat(fakeDingTalk.listSubDepartments(1L)).isEmpty();
    }

    @Test
    void usersEndpointAddsToTheRootDepartmentByDefaultAndToExplicitDepartments() {
        String admin = adminToken();

        seedUser(admin, Map.of(
                "userId", "dd-e2e-default",
                "name", "默认部门老师",
                "mobile", "13900000001",
                "jobNumber", "E2E-001"));
        seedUser(admin, Map.of(
                "departmentId", 2L,
                "userId", "dd-e2e-dept-two",
                "name", "二部老师",
                "jobNumber", "E2E-002"));

        DingUser rootUser = fakeDingTalk.listUsers(1L, 0, 100).users().stream()
                .filter(user -> "dd-e2e-default".equals(user.userId()))
                .findFirst()
                .orElseThrow();
        assertThat(rootUser.name()).isEqualTo("默认部门老师");
        assertThat(rootUser.mobile()).isEqualTo("13900000001");
        assertThat(rootUser.jobNumber()).isEqualTo("E2E-001");

        assertThat(fakeDingTalk.listUsers(2L, 0, 100).users())
                .extracting(DingUser::userId)
                .containsExactly("dd-e2e-dept-two");
    }

    @Test
    void homeSchoolSeedReplacesOnlyTheHomeSchoolTreeAndKeepsStaff() {
        String admin = adminToken();
        seedUser(admin, Map.of("userId", "dd-e2e-kept", "name", "保留老师"));

        seedHomeSchool(admin, Map.of(
                "departments", List.of(
                        Map.of("deptId", 7001L, "name", "E2E小学部", "deptType", "PERIOD"),
                        Map.of("deptId", 7101L, "name", "E2E一年级", "deptType", "GRADE",
                                "parentDeptId", 7001L),
                        Map.of("deptId", 7111L, "name", "E2E一年级1班", "deptType", "CLASS",
                                "parentDeptId", 7101L)),
                "rosters", List.of(Map.of(
                        "classDeptId", 7111L,
                        "studentCount", 41,
                        "headTeacherUserIds", List.of("dd-homeroom")))));

        assertThat(fakeDingTalk.listHomeSchoolDepartments(null))
                .containsExactly(new DingHomeSchoolDept(
                        7001L, "E2E小学部", HomeSchoolDeptType.PERIOD, null));
        assertThat(fakeDingTalk.listHomeSchoolDepartments(7101L))
                .extracting(DingHomeSchoolDept::deptId)
                .containsExactly(7111L);
        assertThat(fakeDingTalk.getHomeSchoolClassRoster(7111L).studentCount()).isEqualTo(41);
        assertThat(fakeDingTalk.getHomeSchoolClassRoster(7111L).headTeacherUserIds())
                .containsExactly("dd-homeroom");

        // A second seed replaces the home-school tree but must not touch the staff directory.
        seedHomeSchool(admin, Map.of(
                "departments", List.of(Map.of(
                        "deptId", 8001L, "name", "E2E中学部", "deptType", "PERIOD")),
                "rosters", List.of()));

        assertThat(fakeDingTalk.listHomeSchoolDepartments(null))
                .extracting(DingHomeSchoolDept::deptId)
                .containsExactly(8001L);
        assertThat(fakeDingTalk.listUsers(1L, 0, 100).users())
                .extracting(DingUser::userId)
                .contains("dd-e2e-kept");
    }

    @Test
    void controllerIsNotRegisteredUnlessFakeModeAndE2eSeedAreBothOn() {
        new ApplicationContextRunner()
                .withPropertyValues("paiban.integration.dingtalk.fake=false")
                .withBean(FakeDingTalkClient.class)
                .withUserConfiguration(FakeDingTalkE2EController.class)
                .run(context -> assertThat(context).doesNotHaveBean(FakeDingTalkE2EController.class));

        // fake=true 但未开 e2e-seed（普通 test profile）时也不能注册：
        // 该 profile 可能用 Mockito 替换 DingTalkClient，按具体类型注入会失败。
        new ApplicationContextRunner()
                .withPropertyValues("paiban.integration.dingtalk.fake=true")
                .withBean(FakeDingTalkClient.class)
                .withUserConfiguration(FakeDingTalkE2EController.class)
                .run(context -> assertThat(context).doesNotHaveBean(FakeDingTalkE2EController.class));

        new ApplicationContextRunner()
                .withPropertyValues(
                        "paiban.integration.dingtalk.fake=true",
                        "paiban.integration.dingtalk.e2e-seed=true")
                .withBean(FakeDingTalkClient.class)
                .withUserConfiguration(FakeDingTalkE2EController.class)
                .run(context -> assertThat(context).hasSingleBean(FakeDingTalkE2EController.class));
    }

    private void seedUser(String token, Map<String, Object> body) {
        as(token).body(body).when().post("/api/e2e/dingtalk/users").then()
                .statusCode(200)
                .body("status", equalTo("ok"));
    }

    private void seedHomeSchool(String token, Map<String, Object> body) {
        Response response = as(token).body(body).when().post("/api/e2e/dingtalk/home-school");
        response.then().statusCode(200).body("status", equalTo("ok"));
    }
}
