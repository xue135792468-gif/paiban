package com.paiban.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.paiban.identity.domain.AppUserRepository;
import com.paiban.integration.dingtalk.DingTalkApiException;
import com.paiban.integration.dingtalk.FakeDingTalkClient;
import com.paiban.integration.domain.HomeSchoolDeptType;
import com.paiban.support.ApiIntegrationTest;
import com.paiban.support.TestData;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

/**
 * 票 03：家校通讯录「只读预演 → 显式确认落库」的端到端回归网。
 *
 * <p>覆盖预演严格只读、学期隔离、按学期 + dingtalkDeptId 幂等创建/更新、本地手工班级不被删除、
 * 班主任规则分组联动、缺失班主任降级、家校权限缺失友好提示与参数/权限矩阵。
 *
 * <p>本类使用独立 H2 库；每个用例前 {@code DatabaseResetExtension} 清空业务表，因此不会污染
 * 共享库。仍在本类结束时删除自己创建的账号（{@code app_user} 不在清空名单里）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:paiban_home_school_sync;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
            + "DB_CLOSE_DELAY=-1"
})
class HomeSchoolDirectorySyncIntegrationTest extends ApiIntegrationTest {

    private static final String PREVIEW = "/api/integrations/dingtalk/home-school/sync/preview";
    private static final String CONFIRM = "/api/integrations/dingtalk/home-school/sync/confirm";
    private static final String ACCOUNT_PASSWORD = "HomeSchool03-Test-Password9!";

    private static final long PERIOD = 10L;
    private static final long GRADE_ONE = 20L;
    private static final long CLASS_ONE_ONE = 201L;
    private static final long CLASS_ONE_TWO = 202L;
    private static final long GRADE_TWO = 30L;
    private static final long CLASS_TWO_ONE = 301L;

    @Autowired
    private FakeDingTalkClient fakeDingTalk;

    @Autowired
    private AppUserRepository accounts;

    @Autowired
    private JdbcTemplate jdbc;

    private final List<Long> createdAccountIds = new ArrayList<>();

    @BeforeEach
    void resetExternalDirectoryAndSettings() {
        resetIntegrationSettings();
        fakeDingTalk.resetToDefault();
        configureIntegration();
    }

    @AfterEach
    void cleanOwnedAccounts() {
        for (Long accountId : createdAccountIds) {
            accounts.findById(accountId).ifPresent(accounts::delete);
        }
        accounts.flush();
        createdAccountIds.clear();
        resetIntegrationSettings();
        fakeDingTalk.resetToDefault();
    }

    // ---------- 1. 预演：分类、人数、班主任匹配、严格只读 ----------

    @Test
    void previewClassifiesTheTreeAndWritesNothing() {
        String admin = adminToken();
        long semesterId = TestData.semester(admin);
        long teacherId = createTeacher(admin, "家校张老师", "uid-homeroom");
        buildTree();

        Map<String, Integer> before = tableCounts();
        Response preview = preview(admin, Map.of("semesterId", semesterId));

        preview.then().statusCode(200);
        assertThat(preview.jsonPath().getBoolean("success")).isTrue();
        assertThat(preview.jsonPath().getInt("gradesScanned")).isEqualTo(2);
        assertThat(preview.jsonPath().getInt("classesScanned")).isEqualTo(3);
        Map<String, Object> gradeOne = gradeView(preview, "一年级");
        assertThat(gradeOne.get("gradeAction")).isEqualTo("CREATE");
        assertThat(gradeOne.get("importable")).isEqualTo(true);
        Map<String, Object> classOne = classView(gradeOne, CLASS_ONE_ONE);
        assertThat(classOne.get("classAction")).isEqualTo("CREATE");
        assertThat(((Number) classOne.get("studentCount")).intValue()).isEqualTo(41);
        assertThat(classOne.get("headTeacherUserId")).isEqualTo("uid-homeroom");
        assertThat(classOne.get("headTeacherName")).isEqualTo("家校张老师");
        assertThat(classOne.get("warning")).isNull();
        Map<String, Object> classTwo = classView(gradeOne, CLASS_ONE_TWO);
        assertThat(((Number) classTwo.get("studentCount")).intValue()).isEqualTo(38);
        assertThat(classTwo.get("warning")).isEqualTo("HEAD_TEACHER_NOT_FOUND");
        assertThat((String) classTwo.get("warningMessage")).contains("班主任");
        assertThat(teacherId).isPositive();

        assertThat(tableCounts()).as("preview 必须严格只读").isEqualTo(before);
    }

    // ---------- 2. 学期隔离：目标学期 CREATE，另一个学期数据不受影响 ----------

    @Test
    void previewAndConfirmStayInsideTheRequestedSemester() {
        String admin = adminToken();
        long target = TestData.semester(admin);
        long other = TestData.semester(admin);
        long otherGradeId = TestData.grade(admin, other, "一年级");
        buildTree();

        Response preview = preview(admin, Map.of("semesterId", target)).then().statusCode(200).extract().response();
        assertThat(gradeView(preview, "一年级").get("gradeAction")).isEqualTo("CREATE");

        confirm(admin, Map.of("semesterId", target, "selectedClassDeptIds", List.of(CLASS_ONE_ONE)))
                .then().statusCode(200);

        assertThat(jdbc.queryForObject(
                "select count(*) from grade where semester_id = ? and name = '一年级'", Integer.class, other))
                .as("另一个学期的年级不被新建/改写").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select name from grade where id = ?", String.class, otherGradeId)).isEqualTo("一年级");
        assertThat(jdbc.queryForObject(
                "select count(*) from admin_class where semester_id = ?", Integer.class, other)).isZero();
        assertThat(jdbc.queryForObject(
                "select count(*) from grade where semester_id = ? and dingtalk_dept_id = ?",
                Integer.class, target, GRADE_ONE)).isEqualTo(1);
    }

    // ---------- 3. 确认：创建年级/行政班/教学班并联动班主任规则分组 ----------

    @Test
    void confirmCreatesGradeClassTeachingClassAndHomeroomGroups() {
        String admin = adminToken();
        long semesterId = TestData.semester(admin);
        long teacherId = createTeacher(admin, "家校李老师", "uid-homeroom");
        buildTree();

        Response confirmation = confirm(admin, Map.of(
                "semesterId", semesterId,
                "selectedClassDeptIds", List.of(CLASS_ONE_ONE, CLASS_ONE_TWO)));

        confirmation.then().statusCode(200);
        assertThat(confirmation.jsonPath().getBoolean("success")).isTrue();
        assertThat(confirmation.jsonPath().getInt("gradesCreated")).isEqualTo(1);
        assertThat(confirmation.jsonPath().getInt("classesCreated")).isEqualTo(2);
        assertThat(confirmation.jsonPath().getInt("classesUpdated")).isZero();

        Map<String, Object> gradeRow = jdbc.queryForMap(
                "select * from grade where semester_id = ? and dingtalk_dept_id = ?", semesterId, GRADE_ONE);
        assertThat(gradeRow.get("name")).isEqualTo("一年级");
        assertThat(((Number) gradeRow.get("sort_order")).intValue()).isZero();

        Map<String, Object> classRow = jdbc.queryForMap(
                "select * from admin_class where semester_id = ? and dingtalk_dept_id = ?",
                semesterId, CLASS_ONE_ONE);
        assertThat(((Number) classRow.get("student_count")).intValue()).isEqualTo(41);
        assertThat(((Number) classRow.get("head_teacher_id")).longValue()).isEqualTo(teacherId);
        assertThat(((Number) classRow.get("grade_id")).longValue())
                .isEqualTo(((Number) gradeRow.get("id")).longValue());
        assertThat(classRow.get("deleted_at")).isNull();

        assertThat(jdbc.queryForObject(
                "select count(*) from teaching_class where semester_id = ?", Integer.class, semesterId))
                .isEqualTo(2);
        assertThat(jdbc.queryForList(
                "select name from teaching_class where semester_id = ? order by name", String.class, semesterId))
                .containsExactly("一年级1班", "一年级2班");

        assertThat(ruleGroupMemberTeacherIds(admin, "班主任")).contains(teacherId);
        assertThat(ruleGroupMemberTeacherIds(admin, "一年级班主任")).contains(teacherId);
        assertThat(jdbc.queryForObject(
                "select count(*) from audit_log where action = 'DINGTALK_HOME_SCHOOL_SYNC'", Integer.class))
                .isEqualTo(1);
        assertThat(as(admin).when().get("/api/integrations/dingtalk/logs")
                        .then().statusCode(200).extract().jsonPath().getList("action", String.class))
                .as("家校同步审计必须出现在钉钉同步日志接口里")
                .contains("DINGTALK_HOME_SCHOOL_SYNC");
    }

    // ---------- 4. 本地手工班级不在家校目录中：确认后仍保留 ----------

    @Test
    void confirmNeverDeletesLocalClassesMissingFromTheDirectory() {
        String admin = adminToken();
        long semesterId = TestData.semester(admin);
        createTeacher(admin, "家校王老师", "uid-homeroom");
        long localGradeId = TestData.grade(admin, semesterId, "一年级");
        long manualClassId = TestData.adminClass(admin, semesterId, localGradeId, "手工班");
        buildTree();

        Response preview = preview(admin, Map.of("semesterId", semesterId)).then().statusCode(200).extract().response();
        assertThat(gradeView(preview, "一年级").get("gradeAction")).isEqualTo("UPDATE");
        assertThat(classView(gradeView(preview, "一年级"), CLASS_ONE_ONE).get("classAction"))
                .isEqualTo("CREATE");

        confirm(admin, Map.of("semesterId", semesterId, "selectedClassDeptIds", List.of(CLASS_ONE_ONE)))
                .then().statusCode(200);

        assertThat(jdbc.queryForObject(
                "select count(*) from admin_class where id = ? and deleted_at is null",
                Integer.class, manualClassId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select name from admin_class where id = ?", String.class, manualClassId)).isEqualTo("手工班");
        assertThat(jdbc.queryForObject(
                "select count(*) from admin_class where semester_id = ?", Integer.class, semesterId))
                .as("只导入勾选的班级，未勾选的二年级1班不落库").isEqualTo(2);
    }

    // ---------- 5. 二次确认幂等；改名后按 dingtalkDeptId 命中并更新 ----------

    @Test
    void reconfirmIsIdempotentAndRenameMatchesByDingtalkDeptId() {
        String admin = adminToken();
        long semesterId = TestData.semester(admin);
        long teacherId = createTeacher(admin, "家校赵老师", "uid-homeroom");
        buildTree();

        confirm(admin, Map.of("semesterId", semesterId,
                "selectedClassDeptIds", List.of(CLASS_ONE_ONE, CLASS_ONE_TWO))).then().statusCode(200);
        long classId = jdbc.queryForObject(
                "select id from admin_class where semester_id = ? and dingtalk_dept_id = ?",
                Long.class, semesterId, CLASS_ONE_ONE);
        long gradeId = jdbc.queryForObject(
                "select id from grade where semester_id = ? and dingtalk_dept_id = ?",
                Long.class, semesterId, GRADE_ONE);

        Response secondPreview = preview(admin, Map.of("semesterId", semesterId))
                .then().statusCode(200).extract().response();
        assertThat(gradeView(secondPreview, "一年级").get("gradeAction")).isEqualTo("UNCHANGED");
        assertThat(classView(gradeView(secondPreview, "一年级"), CLASS_ONE_ONE).get("classAction"))
                .isEqualTo("UNCHANGED");

        Response secondConfirm = confirm(admin, Map.of("semesterId", semesterId,
                "selectedClassDeptIds", List.of(CLASS_ONE_ONE, CLASS_ONE_TWO)));
        secondConfirm.then().statusCode(200);
        assertThat(secondConfirm.jsonPath().getInt("gradesCreated")).isZero();
        assertThat(secondConfirm.jsonPath().getInt("gradesUpdated")).isZero();
        assertThat(secondConfirm.jsonPath().getInt("classesCreated")).isZero();
        assertThat(secondConfirm.jsonPath().getInt("classesUpdated")).isZero();
        assertThat(jdbc.queryForObject(
                "select count(*) from admin_class where semester_id = ?", Integer.class, semesterId)).isEqualTo(2);

        fakeDingTalk
                .addHomeSchoolDepartment(GRADE_ONE, "一年级部", HomeSchoolDeptType.GRADE, PERIOD)
                .addHomeSchoolDepartment(CLASS_ONE_ONE, "一年级1班（改）", HomeSchoolDeptType.CLASS, GRADE_ONE);

        Response thirdPreview = preview(admin, Map.of("semesterId", semesterId))
                .then().statusCode(200).extract().response();
        assertThat(gradeView(thirdPreview, "一年级部").get("gradeAction")).isEqualTo("UPDATE");
        assertThat(classView(gradeView(thirdPreview, "一年级部"), CLASS_ONE_ONE).get("classAction"))
                .isEqualTo("UPDATE");

        confirm(admin, Map.of("semesterId", semesterId,
                "selectedClassDeptIds", List.of(CLASS_ONE_ONE))).then().statusCode(200);
        assertThat(jdbc.queryForObject("select name from grade where id = ?", String.class, gradeId))
                .isEqualTo("一年级部");
        assertThat(jdbc.queryForObject("select name from admin_class where id = ?", String.class, classId))
                .isEqualTo("一年级1班（改）");
        assertThat(jdbc.queryForObject(
                "select name from teaching_class where admin_class_id = ?", String.class, classId))
                .isEqualTo("一年级1班（改）");
        assertThat(jdbc.queryForObject(
                "select head_teacher_id from admin_class where id = ?", Long.class, classId))
                .isEqualTo(teacherId);
    }

    // ---------- 6. 年级改名刷新「{年级名}班主任」规则分组 ----------

    @Test
    void renamingGradeRefreshesTheGradeHomeroomRuleGroup() {
        String admin = adminToken();
        long semesterId = TestData.semester(admin);
        long teacherId = createTeacher(admin, "家校钱老师", "uid-homeroom");
        buildTree();

        confirm(admin, Map.of("semesterId", semesterId, "selectedClassDeptIds", List.of(CLASS_ONE_ONE)))
                .then().statusCode(200);
        assertThat(ruleGroupMemberTeacherIds(admin, "一年级班主任")).contains(teacherId);

        fakeDingTalk.addHomeSchoolDepartment(GRADE_ONE, "一年级部", HomeSchoolDeptType.GRADE, PERIOD);
        Response preview = preview(admin, Map.of("semesterId", semesterId))
                .then().statusCode(200).extract().response();
        assertThat(gradeView(preview, "一年级部").get("gradeAction")).isEqualTo("UPDATE");

        confirm(admin, Map.of("semesterId", semesterId, "selectedClassDeptIds", List.of(CLASS_ONE_ONE)))
                .then().statusCode(200);

        assertThat(ruleGroupMemberTeacherIds(admin, "一年级部班主任"))
                .as("年级改名后必须按新年级名重建班主任分组")
                .contains(teacherId);
    }

    // ---------- 7. 回收站里的同名年级不能被再次同步成 500 ----------

    @Test
    void syncingAnotherGradeWithTheSameNameAsARecycledOneReturns409() {
        String admin = adminToken();
        long semesterId = TestData.semester(admin);
        long recycledGradeId = TestData.grade(admin, semesterId, "一年级");
        as(admin).when().delete("/api/grades/" + recycledGradeId).then().statusCode(200);
        buildTree();

        Response confirmation = confirm(admin, Map.of(
                "semesterId", semesterId,
                "selectedClassDeptIds", List.of(CLASS_ONE_ONE)));

        confirmation.then().statusCode(409);
        assertThat(confirmation.jsonPath().getString("message")).contains("回收站");
    }

    // ---------- 8. 已有停用班级同步后保持停用，仅更新人数与班主任 ----------
    @Test
    void confirmDoesNotReactivateAnExistingDisabledClass() {
        String admin = adminToken();
        long semesterId = TestData.semester(admin);
        createTeacher(admin, "家校周老师", "uid-homeroom");
        buildTree();

        confirm(admin, Map.of("semesterId", semesterId, "selectedClassDeptIds", List.of(CLASS_ONE_ONE)))
                .then().statusCode(200);
        long classId = jdbc.queryForObject(
                "select id from admin_class where semester_id = ? and dingtalk_dept_id = ?",
                Long.class, semesterId, CLASS_ONE_ONE);
        as(admin).when().post("/api/classes/" + classId + "/disable").then().statusCode(200);
        assertThat(jdbc.queryForObject("select active from admin_class where id = ?", Boolean.class, classId))
                .isFalse();

        long newHeadTeacherId = createTeacher(admin, "家校新班主任", "uid-new-head");
        fakeDingTalk.setHomeSchoolClassRoster(CLASS_ONE_ONE, 43, List.of("uid-new-head"));

        Response preview = preview(admin, Map.of("semesterId", semesterId))
                .then().statusCode(200).extract().response();
        assertThat(classView(gradeView(preview, "一年级"), CLASS_ONE_ONE).get("classAction"))
                .isEqualTo("UPDATE");

        confirm(admin, Map.of("semesterId", semesterId, "selectedClassDeptIds", List.of(CLASS_ONE_ONE)))
                .then().statusCode(200);

        Map<String, Object> updated = jdbc.queryForMap("select * from admin_class where id = ?", classId);
        assertThat(updated.get("active")).as("已有班级的停用状态不得被同步重新启用").isEqualTo(false);
        assertThat(((Number) updated.get("student_count")).intValue()).isEqualTo(43);
        assertThat(((Number) updated.get("head_teacher_id")).longValue()).isEqualTo(newHeadTeacherId);
    }

    // ---------- 9. 已有年级的本地 sortOrder 不被同步覆盖 ----------

    @Test
    void confirmKeepsTheLocalGradeSortOrder() {
        String admin = adminToken();
        long semesterId = TestData.semester(admin);
        createTeacher(admin, "家校孙老师", "uid-homeroom");
        buildTree();
        confirm(admin, Map.of("semesterId", semesterId, "selectedClassDeptIds", List.of(CLASS_ONE_ONE)))
                .then().statusCode(200);
        long gradeId = jdbc.queryForObject(
                "select id from grade where semester_id = ? and dingtalk_dept_id = ?",
                Long.class, semesterId, GRADE_ONE);
        as(admin).body(Map.of("name", "一年级", "sortOrder", 5))
                .when().put("/api/grades/" + gradeId)
                .then().statusCode(200);

        Response preview = preview(admin, Map.of("semesterId", semesterId))
                .then().statusCode(200).extract().response();
        assertThat(gradeView(preview, "一年级").get("gradeAction"))
                .as("sortOrder 只是新建时的初始值，不参与更新判定").isEqualTo("UNCHANGED");

        confirm(admin, Map.of("semesterId", semesterId, "selectedClassDeptIds", List.of(CLASS_ONE_ONE)))
                .then().statusCode(200);
        assertThat(jdbc.queryForObject("select sort_order from grade where id = ?", Integer.class, gradeId))
                .isEqualTo(5);
    }

    // ---------- 10. 缺失班主任的班级确认后班主任为空，其余班级正常 ----------

    @Test
    void confirmLeavesMissingHeadTeacherEmptyAndKeepsOtherClassesLinked() {
        String admin = adminToken();
        long semesterId = TestData.semester(admin);
        long teacherId = createTeacher(admin, "家校陈老师", "uid-homeroom");
        buildTree();

        confirm(admin, Map.of("semesterId", semesterId,
                "selectedClassDeptIds", List.of(CLASS_ONE_ONE, CLASS_ONE_TWO))).then().statusCode(200);

        assertThat(jdbc.queryForObject(
                "select head_teacher_id from admin_class where semester_id = ? and dingtalk_dept_id = ?",
                Long.class, semesterId, CLASS_ONE_ONE)).isEqualTo(teacherId);
        assertThat(jdbc.queryForObject(
                "select head_teacher_id from admin_class where semester_id = ? and dingtalk_dept_id = ?",
                Long.class, semesterId, CLASS_ONE_TWO)).isNull();
        assertThat(jdbc.queryForObject(
                "select student_count from admin_class where semester_id = ? and dingtalk_dept_id = ?",
                Integer.class, semesterId, CLASS_ONE_TWO)).isEqualTo(38);
    }

    // ---------- 11. 家校权限不足：200 + 友好指引，不抛 500 ----------

    @Test
    void permissionDeniedDegradesToAFriendlyPreviewMessage() {
        String admin = adminToken();
        long semesterId = TestData.semester(admin);
        buildTree();
        fakeDingTalk.failHomeSchool(new DingTalkApiException("家校", 60011, 0, "no permission"));

        Response preview = preview(admin, Map.of("semesterId", semesterId));

        preview.then().statusCode(200);
        assertThat(preview.jsonPath().getBoolean("success")).isFalse();
        assertThat(preview.jsonPath().getString("message"))
                .contains(DingTalkApiException.HOME_SCHOOL_PERMISSION_GUIDANCE);

        Response confirmation = confirm(admin, Map.of("semesterId", semesterId,
                "selectedClassDeptIds", List.of(CLASS_ONE_ONE)));
        confirmation.then().statusCode(200);
        assertThat(confirmation.jsonPath().getBoolean("success")).isFalse();
        assertThat(confirmation.jsonPath().getString("message"))
                .contains(DingTalkApiException.HOME_SCHOOL_PERMISSION_GUIDANCE);
    }

    // ---------- 12. 参数与权限 ----------

    @Test
    void missingOrUnknownSemesterIsRejectedWith400() {
        String admin = adminToken();
        TestData.semester(admin);

        preview(admin, Map.of()).then().statusCode(400);
        preview(admin, Map.of("semesterId", 999_999)).then().statusCode(400);
        confirm(admin, Map.of("semesterId", 999_999, "selectedClassDeptIds", List.of(CLASS_ONE_ONE)))
                .then().statusCode(400);
    }

    @Test
    void emptySelectionIsRejectedWith400() {
        String admin = adminToken();
        long semesterId = TestData.semester(admin);
        buildTree();

        confirm(admin, Map.of("semesterId", semesterId, "selectedClassDeptIds", List.of()))
                .then().statusCode(400);
        confirm(admin, Map.of("semesterId", semesterId)).then().statusCode(400);
    }

    @Test
    void teacherCannotPreviewOrConfirm() {
        String admin = adminToken();
        long semesterId = TestData.semester(admin);
        buildTree();
        String callerName = "homeschool-teacher-" + TestData.suffix();
        long callerId = createUser(admin, callerName, ACCOUNT_PASSWORD, "teacher");
        createdAccountIds.add(callerId);
        String teacherToken = login(callerName, ACCOUNT_PASSWORD);

        preview(teacherToken, Map.of("semesterId", semesterId)).then().statusCode(403);
        confirm(teacherToken, Map.of("semesterId", semesterId,
                "selectedClassDeptIds", List.of(CLASS_ONE_ONE))).then().statusCode(403);
    }

    // ---------- helpers ----------

    private void configureIntegration() {
        as(adminToken()).body(Map.of(
                        "enabled", true,
                        "appKey", "home-school-test-key",
                        "appSecret", "home-school-test-secret",
                        "agentId", "1000"))
                .when().put("/api/integrations/dingtalk/config")
                .then().statusCode(200);
    }

    /** 学段 → 年级 → 行政班；一年级 1 班班主任命中本地，1 年 2 班班主任缺失。 */
    private void buildTree() {
        fakeDingTalk
                .addHomeSchoolDepartment(PERIOD, "小学部", HomeSchoolDeptType.PERIOD, null)
                .addHomeSchoolDepartment(GRADE_ONE, "一年级", HomeSchoolDeptType.GRADE, PERIOD)
                .addHomeSchoolDepartment(CLASS_ONE_ONE, "一年级1班", HomeSchoolDeptType.CLASS, GRADE_ONE)
                .addHomeSchoolDepartment(CLASS_ONE_TWO, "一年级2班", HomeSchoolDeptType.CLASS, GRADE_ONE)
                .addHomeSchoolDepartment(GRADE_TWO, "二年级", HomeSchoolDeptType.GRADE, PERIOD)
                .addHomeSchoolDepartment(CLASS_TWO_ONE, "二年级1班", HomeSchoolDeptType.CLASS, GRADE_TWO);
        fakeDingTalk
                .setHomeSchoolClassRoster(CLASS_ONE_ONE, 41, List.of("uid-homeroom"))
                .setHomeSchoolClassRoster(CLASS_ONE_TWO, 38, List.of("uid-missing"))
                .setHomeSchoolClassRoster(CLASS_TWO_ONE, 40, List.of());
    }

    private long createTeacher(String token, String name, String dingtalkUserId) {
        return as(token).body(Map.of("name", name, "dingtalkUserId", dingtalkUserId))
                .when().post("/api/teachers")
                .then().statusCode(200).extract().jsonPath().getLong("id");
    }

    private Response preview(String token, Map<String, Object> body) {
        return as(token).body(body).when().post(PREVIEW);
    }

    private Response confirm(String token, Map<String, Object> body) {
        return as(token).body(body).when().post(CONFIRM);
    }

    private Map<String, Integer> tableCounts() {
        Map<String, Integer> counts = new HashMap<>();
        for (String table : List.of("grade", "admin_class", "teaching_class", "audit_log")) {
            counts.put(table, jdbc.queryForObject("select count(*) from " + table, Integer.class));
        }
        return counts;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> gradeView(Response response, String gradeName) {
        Map<String, Object> body = response.jsonPath().getMap("$");
        List<Map<String, Object>> grades = (List<Map<String, Object>>) body.get("grades");
        return grades.stream()
                .filter(grade -> gradeName.equals(grade.get("gradeName")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("预览中没有年级: " + gradeName));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> classView(Map<String, Object> grade, long classDeptId) {
        List<Map<String, Object>> classes = (List<Map<String, Object>>) grade.get("classes");
        return classes.stream()
                .filter(item -> ((Number) item.get("classDeptId")).longValue() == classDeptId)
                .findFirst()
                .orElseThrow(() -> new AssertionError("预览中没有班级: " + classDeptId));
    }

    @SuppressWarnings("unchecked")
    private List<Long> ruleGroupMemberTeacherIds(String token, String groupName) {
        List<Map<String, Object>> groups = as(token).queryParam("type", "TEACHER")
                .when().get("/api/rule-groups")
                .then().statusCode(200).extract().jsonPath().getList("$");
        Map<String, Object> group = groups.stream()
                .filter(item -> groupName.equals(item.get("name")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("规则分组不存在: " + groupName));
        List<Map<String, Object>> members = (List<Map<String, Object>>) group.get("members");
        return members.stream()
                .map(member -> ((Number) member.get("objectId")).longValue())
                .toList();
    }
}
