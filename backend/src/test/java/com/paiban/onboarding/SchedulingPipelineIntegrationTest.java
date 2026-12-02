package com.paiban.onboarding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;

import com.paiban.common.settings.SettingsService;
import com.paiban.foundation.domain.TeachingClassRepository;
import com.paiban.scheduling.domain.Assignment;
import com.paiban.scheduling.domain.AssignmentRepository;
import com.paiban.scheduling.domain.DraftLesson;
import com.paiban.scheduling.domain.DraftLessonRepository;
import com.paiban.scheduling.domain.SchedulingJob;
import com.paiban.scheduling.domain.SchedulingJobRepository;
import com.paiban.scheduling.domain.TimetableDraft;
import com.paiban.scheduling.domain.TimetableDraftRepository;
import com.paiban.support.ApiIntegrationTest;
import com.paiban.support.TestData;
import io.restassured.response.Response;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class SchedulingPipelineIntegrationTest extends ApiIntegrationTest {

    @Autowired
    private TeachingClassRepository teachingClasses;

    @Autowired
    private AssignmentRepository assignments;

    @Autowired
    private SchedulingJobRepository schedulingJobs;

    @Autowired
    private TimetableDraftRepository drafts;

    @Autowired
    private DraftLessonRepository draftLessons;

    @Test
    void teacherGets403AndUnauthenticatedGets401() {
        io.restassured.RestAssured.given()
                .when().get("/api/onboarding/pipeline")
                .then().statusCode(401);

        String username = "pipet_" + TestData.suffix();
        createUser(adminToken(), username, "teacher123", "teacher");
        String teacherToken = login(username, "teacher123");

        as(teacherToken).when().get("/api/onboarding/pipeline")
                .then().statusCode(403);
    }

    @Test
    void emptyDatabaseReportsSemesterMissingAndBlocksScheduling() {
        String token = adminToken();
        Response response = as(token).when().get("/api/onboarding/pipeline")
                .then().statusCode(200)
                .body("overallStatus", equalTo("ERROR"))
                .body("stages.key", contains("foundation", "rules", "scheduling", "publish"))
                .body("stages[0].status", equalTo("ERROR"))
                .body("stages[0].subNodes.key", contains("semester-schedule", "org-teachers", "courses-matrix"))
                .body("stages[2].status", equalTo("BLOCKED"))
                .body("stages[2].primaryAction.disabled", equalTo(true))
                .body("stages[3].status", equalTo("PENDING"))
                .extract().response();

        assertThat(response.jsonPath().getList("semesters")).isEmpty();
        assertThat((Object) response.jsonPath().get("semesterId")).isNull();
        List<Map<String, Object>> diagnostics = response.jsonPath().getList("stages[0].diagnostics");
        assertThat(diagnostics)
                .anySatisfy(diag -> {
                    assertThat(diag.get("code")).isEqualTo("SEMESTER_MISSING");
                    assertThat(diag.get("severity")).isEqualTo("ERROR");
                    assertThat(diag.get("actionRoute")).isEqualTo("/data/semesters");
                });
        assertThat(response.jsonPath().getString("stages[2].primaryAction.disabledReason"))
                .isNotBlank();
    }

    @Test
    void noSemesterOffersDingtalkShortcutOnTeacherNodeOnlyWhenTeachersMissing() {
        String token = adminToken();
        settingsService.put(SettingsService.DINGTALK_ENABLED, "true");
        try {
            Response noTeachers = as(token).when().get("/api/onboarding/pipeline")
                    .then().statusCode(200).extract().response();
            assertThat(subNode(noTeachers, "org-teachers").get("dingtalkSyncRoute"))
                    .isEqualTo("/settings/general#dingtalk-integration");
            assertThat(diagnosticMetadata(noTeachers, "TEACHERS_MISSING"))
                    .containsEntry("dingtalkSyncRoute", "/settings/general#dingtalk-integration");

            TestData.teacher(token, "无学期老师" + TestData.suffix());
            Response withTeachers = as(token).when().get("/api/onboarding/pipeline")
                    .then().statusCode(200).extract().response();
            assertThat(subNode(withTeachers, "org-teachers").get("dingtalkSyncRoute"))
                    .as("教师齐全时不应把家校同步入口挂到「组织与教师」节点")
                    .isNull();
        } finally {
            settingsService.put(SettingsService.DINGTALK_ENABLED, "false");
        }
    }

    @Test
    void emptySemesterReportsMissingFoundationItemsAndBlocksScheduling() {
        String token = adminToken();
        long semesterId = TestData.semester(token);

        Response response = as(token).when().get("/api/onboarding/pipeline")
                .then().statusCode(200)
                .body("semesterId", equalTo((int) semesterId))
                .body("overallStatus", equalTo("ERROR"))
                .body("stages[0].status", equalTo("ERROR"))
                .body("stages[2].status", equalTo("BLOCKED"))
                .extract().response();

        List<Map<String, Object>> diagnostics = response.jsonPath().getList("stages[0].diagnostics");
        assertThat(diagnostics)
                .extracting(diag -> String.valueOf(diag.get("code")))
                .contains(
                        "PERIODS_MISSING",
                        "GRADES_MISSING",
                        "CLASSES_MISSING",
                        "TEACHERS_MISSING",
                        "COURSES_MISSING",
                        "ASSIGNMENTS_MISSING");
        assertThat(diagnostics)
                .filteredOn(diag -> "PERIODS_MISSING".equals(diag.get("code")))
                .singleElement()
                .satisfies(diag -> assertThat(diag.get("actionRoute"))
                        .isEqualTo("/data/semesters/" + semesterId + "/schedule"));
    }

    @Test
    void emptySemesterExposesDingtalkSyncShortcutOnlyWhenDingtalkEnabled() {
        String token = adminToken();
        TestData.semester(token);

        settingsService.put(SettingsService.DINGTALK_ENABLED, "false");
        Response disabled = as(token).when().get("/api/onboarding/pipeline")
                .then().statusCode(200).extract().response();
        assertThat(subNode(disabled, "org-teachers").get("dingtalkSyncRoute")).isNull();
        assertThat(diagnosticMetadata(disabled, "GRADES_MISSING"))
                .doesNotContainKey("dingtalkSyncRoute");

        settingsService.put(SettingsService.DINGTALK_ENABLED, "true");
        try {
            Response enabled = as(token).when().get("/api/onboarding/pipeline")
                    .then().statusCode(200).extract().response();
            assertThat(subNode(enabled, "org-teachers").get("dingtalkSyncRoute"))
                    .isEqualTo("/settings/general#dingtalk-integration");
            assertThat(diagnosticMetadata(enabled, "GRADES_MISSING"))
                    .containsEntry("dingtalkSyncRoute", "/settings/general#dingtalk-integration");
            assertThat(diagnosticMetadata(enabled, "CLASSES_MISSING"))
                    .containsEntry("dingtalkSyncRoute", "/settings/general#dingtalk-integration");
            assertThat(diagnosticMetadata(enabled, "TEACHERS_MISSING"))
                    .containsEntry("dingtalkSyncRoute", "/settings/general#dingtalk-integration");
        } finally {
            settingsService.put(SettingsService.DINGTALK_ENABLED, "false");
        }
    }

    @Test
    void capacityExceededDeductsDistinctEffectiveClassUnavailableSlots() {
        String token = adminToken();
        long semesterId = semesterWithPeriods(token, 5, 6); // 30 total slots
        long gradeId = TestData.grade(token, semesterId, "七年级" + TestData.suffix());
        long classA = TestData.adminClass(token, semesterId, gradeId, "七1班" + TestData.suffix());
        long classB = TestData.adminClass(token, semesterId, gradeId, "七2班" + TestData.suffix());
        long math = TestData.course(token, "数学" + TestData.suffix());
        long chinese = TestData.course(token, "语文" + TestData.suffix());
        long tMath = TestData.teacher(token, "张老师" + TestData.suffix());
        long tChinese = TestData.teacher(token, "李老师" + TestData.suffix());

        // Whole-school unavailable: Mon P1, Mon P2 (2 slots)
        // ClassA-specific unavailable: Mon P2 (overlaps whole-school!) + Tue P1 (1 additional slot) -> 3 distinct deducted -> 27 net
        // ClassB-specific unavailable: none -> 2 distinct deducted -> 28 net
        saveConstraints(token, semesterId, List.of(config("CLASS_UNAVAILABLE", true, 100, List.of(
                entry(Map.of("dayOfWeek", 1, "periodNo", 1), true, null, "ws:0"),
                entry(Map.of("dayOfWeek", 1, "periodNo", 2), true, null, "ws:1"),
                entry(Map.of("classId", classA, "dayOfWeek", 1, "periodNo", 2), true, null, "ca:0"),
                entry(Map.of("classId", classA, "dayOfWeek", 2, "periodNo", 1), true, null, "ca:1")))));

        // classA: 14 + 14 = 28 > 27 (short by 1); classB: 14 + 13 = 27 <= 28 (fits!)
        assign(semesterId, classA, math, tMath, 14);
        assign(semesterId, classA, chinese, tChinese, 14);
        assign(semesterId, classB, math, tMath, 14);
        assign(semesterId, classB, chinese, tChinese, 13);

        Response response = as(token).when().get("/api/onboarding/pipeline")
                .then().statusCode(200)
                .body("overallStatus", equalTo("ERROR"))
                .body("stages[0].status", equalTo("ERROR"))
                .body("stages[2].status", equalTo("BLOCKED"))
                .body("stages[2].primaryAction.disabled", equalTo(true))
                .extract().response();

        List<Map<String, Object>> capacityErrors = response.jsonPath().getList("stages[0].diagnostics")
                .stream()
                .map(obj -> (Map<String, Object>) obj)
                .filter(diag -> "CLASS_CAPACITY_EXCEEDED".equals(diag.get("code")))
                .toList();
        assertThat(capacityErrors).hasSize(1);
        assertThat(capacityErrors.get(0).get("severity")).isEqualTo("ERROR");
        assertThat(String.valueOf(capacityErrors.get(0).get("actionRoute")))
                .isEqualTo("/data/teaching-matrix?semesterId=" + semesterId
                        + "&gradeId=" + gradeId + "&classId=" + classA);
        assertThat(String.valueOf(capacityErrors.get(0).get("message")))
                .contains("28")
                .contains("27");
    }

    @Test
    void placeholderTeacherAndClassWithoutAssignmentsEmitWarningsWithoutBlockingScheduling() {
        String token = adminToken();
        long semesterId = semesterWithPeriods(token, 5, 6);
        long gradeId = TestData.grade(token, semesterId, "八年级" + TestData.suffix());
        long classA = TestData.adminClass(token, semesterId, gradeId, "八1班" + TestData.suffix());
        long classB = TestData.adminClass(token, semesterId, gradeId, "八2班" + TestData.suffix());
        long infoCourse = TestData.course(token, "信息科技" + TestData.suffix());
        long mathCourse = TestData.course(token, "数学" + TestData.suffix());
        long placeholderTeacher = createTeacher(token, "信息技术" + TestData.suffix(), true);
        long realTeacher = createTeacher(token, "王老师" + TestData.suffix(), false);

        assign(semesterId, classA, infoCourse, placeholderTeacher, 2);
        assign(semesterId, classA, mathCourse, realTeacher, 3);
        // classB intentionally has 0 assignments

        Response response = as(token).when().get("/api/onboarding/pipeline")
                .then().statusCode(200)
                .body("overallStatus", equalTo("WARNING"))
                .body("stages[0].status", equalTo("WARNING"))
                .body("stages[1].status", equalTo("READY"))
                .body("stages[2].status", equalTo("READY"))
                .body("stages[2].primaryAction.disabled", equalTo(false))
                .body("stages[2].primaryAction.route", equalTo("/workbench"))
                .extract().response();

        List<Map<String, Object>> diagnostics = response.jsonPath().getList("stages[0].diagnostics");
        assertThat(diagnostics)
                .filteredOn(diag -> "PLACEHOLDER_TEACHER_ASSIGNED".equals(diag.get("code")))
                .singleElement()
                .satisfies(diag -> {
                    assertThat(diag.get("severity")).isEqualTo("WARNING");
                    assertThat(String.valueOf(diag.get("message"))).contains("1 个班级");
                    assertThat(diag.get("actionRoute")).isEqualTo(
                            "/data/teaching-matrix?semesterId=" + semesterId
                                    + "&gradeId=" + gradeId
                                    + "&highlightTeacherId=" + placeholderTeacher);
                });
        assertThat(diagnostics)
                .filteredOn(diag -> "CLASS_WITHOUT_ASSIGNMENTS".equals(diag.get("code")))
                .singleElement()
                .satisfies(diag -> {
                    assertThat(diag.get("severity")).isEqualTo("WARNING");
                    assertThat(diag.get("actionRoute")).isEqualTo(
                            "/data/teaching-matrix?semesterId=" + semesterId
                                    + "&gradeId=" + gradeId
                                    + "&classId=" + classB);
                });
        assertThat(response.jsonPath().getList("stages[1].diagnostics"))
                .anySatisfy(diag -> assertThat(((Map<?, ?>) diag).get("severity")).isEqualTo("OK"));
    }

    @Test
    void hardFixedSlotConflictsBlockSchedulingWhileSoftFixedSlotsDoNot() {
        String token = adminToken();
        long semesterId = semesterWithPeriods(token, 5, 6);
        long gradeId = TestData.grade(token, semesterId, "九年级" + TestData.suffix());
        long classA = TestData.adminClass(token, semesterId, gradeId, "九1班" + TestData.suffix());
        long math = TestData.course(token, "数学" + TestData.suffix());
        long chinese = TestData.course(token, "语文" + TestData.suffix());
        long tMath = TestData.teacher(token, "赵老师" + TestData.suffix());
        long tChinese = TestData.teacher(token, "钱老师" + TestData.suffix());

        assign(semesterId, classA, math, tMath, 3);
        assign(semesterId, classA, chinese, tChinese, 3);

        // Save soft overlapping fixed slots first -> must NOT produce Stage 2 ERROR
        saveConstraints(token, semesterId, List.of(
                config("CLASS_UNAVAILABLE", true, 100, List.of(
                        entry(Map.of("classId", classA, "dayOfWeek", 1, "periodNo", 1), true, null, "ban:0"))),
                config("COURSE_FIXED_SLOT", false, 50, List.of(
                        entry(Map.of("courseId", math, "classId", classA, "dayOfWeek", 3, "periodNo", 1),
                                false, 50, "soft-m:0"),
                        entry(Map.of("courseId", chinese, "classId", classA, "dayOfWeek", 3, "periodNo", 1),
                                false, 50, "soft-c:0")))));

        as(token).when().get("/api/onboarding/pipeline")
                .then().statusCode(200)
                .body("stages[1].status", equalTo("DONE"))
                .body("stages[2].status", equalTo("READY"));

        // Now add hard fixed slot overlapping CLASS_UNAVAILABLE on (1,1) AND two hard fixed slots on (2,1)
        saveConstraints(token, semesterId, List.of(
                config("CLASS_UNAVAILABLE", true, 100, List.of(
                        entry(Map.of("classId", classA, "dayOfWeek", 1, "periodNo", 1), true, null, "ban:0"))),
                config("COURSE_FIXED_SLOT", true, 100, List.of(
                        entry(Map.of("courseId", math, "classId", classA, "dayOfWeek", 1, "periodNo", 1),
                                true, null, "hard-unavail:0"),
                        entry(Map.of("courseId", math, "classId", classA, "dayOfWeek", 2, "periodNo", 1),
                                true, null, "hard-m:0"),
                        entry(Map.of("courseId", chinese, "classId", classA, "dayOfWeek", 2, "periodNo", 1),
                                true, null, "hard-c:0")))));

        Response conflictResponse = as(token).when().get("/api/onboarding/pipeline")
                .then().statusCode(200)
                .body("overallStatus", equalTo("ERROR"))
                .body("stages[1].status", equalTo("ERROR"))
                .body("stages[2].status", equalTo("BLOCKED"))
                .body("stages[2].primaryAction.disabled", equalTo(true))
                .extract().response();

        List<Map<String, Object>> ruleDiags = conflictResponse.jsonPath().getList("stages[1].diagnostics");
        assertThat(ruleDiags)
                .extracting(diag -> String.valueOf(diag.get("code")))
                .contains("RULE_FIXED_SLOT_UNAVAILABLE_CONFLICT", "RULE_FIXED_SLOT_CONFLICT");
        assertThat(ruleDiags).allSatisfy(diag -> {
            assertThat(diag.get("severity")).isEqualTo("ERROR");
            assertThat(diag.get("actionRoute")).isEqualTo("/rules");
        });
    }

    @Test
    void runningJobNonPublishableDraftPublishableDraftAndPublishedBaseline() {
        String token = adminToken();
        long semesterId = semesterWithPeriods(token, 5, 4);
        long gradeId = TestData.grade(token, semesterId, "高一" + TestData.suffix());
        long classA = TestData.adminClass(token, semesterId, gradeId, "高一1班" + TestData.suffix());
        long math = TestData.course(token, "数学" + TestData.suffix());
        long tMath = TestData.teacher(token, "孙老师" + TestData.suffix());
        assign(semesterId, classA, math, tMath, 1);

        // Add one custom rule so Stage 2 is DONE
        saveConstraints(token, semesterId, List.of(
                config("CLASS_GAP_MINIMIZED", false, 30, List.of())));

        // 1. RUNNING job -> Stage 3 RUNNING
        SchedulingJob runningJob = new SchedulingJob();
        runningJob.setSemesterId(semesterId);
        runningJob.setStatus(SchedulingJob.RUNNING);
        runningJob.setProgress(45);
        runningJob = schedulingJobs.save(runningJob);

        as(token).when().get("/api/onboarding/pipeline")
                .then().statusCode(200)
                .body("overallStatus", equalTo("RUNNING"))
                .body("stages[1].status", equalTo("DONE"))
                .body("stages[2].status", equalTo("RUNNING"));

        // Mark job completed and create a draft with 1 unscheduled lesson (hardConflicts == 0, publishable == false!)
        runningJob.setStatus(SchedulingJob.COMPLETED);
        runningJob.setProgress(100);
        schedulingJobs.save(runningJob);

        TimetableDraft draft = new TimetableDraft();
        draft.setSemesterId(semesterId);
        draft.setName("草稿A");
        draft.setStatus("DRAFT");
        draft.setScoreHard(0);
        draft.setScoreSoft(0);
        draft.setCreatedBy("admin");
        draft.setCreatedAt(Instant.now());
        draft = drafts.save(draft);

        DraftLesson lesson = new DraftLesson();
        lesson.setDraftId(draft.getId());
        lesson.setAssignmentId(0L);
        lesson.setLessonIndex(0);
        lesson.setCourseId(math);
        lesson.setTeacherId(tMath);
        lesson.setAdminClassId(classA);
        lesson.setStudentCount(45);
        lesson.setPeriodId(null); // unscheduled -> publishable must be false!
        lesson = draftLessons.save(lesson);

        // 2. Non-publishable draft -> Stage 3 WARNING (NOT DONE), Stage 4 READY -> /workbench/drafts/{draftId}
        as(token).when().get("/api/onboarding/pipeline")
                .then().statusCode(200)
                .body("overallStatus", equalTo("WARNING"))
                .body("stages[2].status", equalTo("WARNING"))
                .body("stages[2].primaryAction.route", equalTo("/workbench/drafts/" + draft.getId()))
                .body("stages[3].status", equalTo("READY"))
                .body("stages[3].primaryAction.route", equalTo("/workbench/drafts/" + draft.getId()));

        // 3. Assign valid period -> publishable == true -> Stage 3 DONE, Stage 4 READY
        List<Map<String, Object>> periodRows = as(token).when()
                .get("/api/semesters/" + semesterId + "/periods")
                .then().statusCode(200).extract().jsonPath().getList("$");
        long periodId = ((Number) periodRows.get(0).get("id")).longValue();
        lesson.setPeriodId(periodId);
        draftLessons.save(lesson);

        as(token).when().get("/api/onboarding/pipeline")
                .then().statusCode(200)
                .body("overallStatus", equalTo("READY"))
                .body("stages[2].status", equalTo("DONE"))
                .body("stages[3].status", equalTo("READY"))
                .body("stages[3].primaryAction.route", equalTo("/workbench/drafts/" + draft.getId()));

        // 4. Publish draft -> Stage 3 DONE, Stage 4 DONE with publishedAt and /workbench/timetable
        as(token).when().post("/api/timetable-drafts/" + draft.getId() + "/publish")
                .then().statusCode(200);

        Response publishedResponse = as(token).when().get("/api/onboarding/pipeline")
                .then().statusCode(200)
                .body("overallStatus", equalTo("DONE"))
                .body("stages[2].status", equalTo("DONE"))
                .body("stages[3].status", equalTo("DONE"))
                .body("stages[3].primaryAction.route", equalTo("/workbench/timetable"))
                .extract().response();
        assertThat((Object) publishedResponse.jsonPath().get("stages[3].metrics.publishedAt")).isNotNull();

        // 5. Explicit semesterId query still inspects first semester even after creating a second current semester
        long otherSemesterId = TestData.semester(token);
        as(token).queryParam("semesterId", semesterId)
                .when().get("/api/onboarding/pipeline")
                .then().statusCode(200)
                .body("semesterId", equalTo((int) semesterId))
                .body("overallStatus", equalTo("DONE"))
                .body("semesters.size()", equalTo(2));

        as(token).when().get("/api/onboarding/pipeline")
                .then().statusCode(200)
                .body("semesterId", equalTo((int) otherSemesterId))
                .body("overallStatus", equalTo("ERROR"));
    }

    // ------------------------------------------------------------------ helpers

    private long createTeacher(String token, String name, boolean placeholder) {
        return as(token)
                .body(Map.of(
                        "name", name,
                        "employeeNo", "T" + TestData.suffix(),
                        "placeholder", placeholder))
                .when().post("/api/teachers")
                .then().statusCode(200)
                .extract().jsonPath().getLong("id");
    }

    private long semesterWithPeriods(String token, int dayCount, int periodCount) {
        long semesterId = TestData.semester(token);
        List<Integer> days = java.util.stream.IntStream.rangeClosed(1, dayCount).boxed().toList();
        as(token).body(Map.of("periodCount", periodCount, "days", days))
                .when().post("/api/semesters/" + semesterId + "/periods/default")
                .then().statusCode(200);
        return semesterId;
    }

    private void assign(long semesterId, long classId, long courseId, long teacherId, int weeklyLessons) {
        long teachingClassId = teachingClasses.findByAdminClassId(classId).orElseThrow().getId();
        Assignment assignment = new Assignment();
        assignment.setSemesterId(semesterId);
        assignment.setAdminClassId(classId);
        assignment.setTeachingClassId(teachingClassId);
        assignment.setCourseId(courseId);
        assignment.setTeacherId(teacherId);
        assignment.setWeeklyLessons(weeklyLessons);
        assignments.save(assignment);
    }

    private void saveConstraints(String token, long semesterId, List<Map<String, Object>> configs) {
        long version = as(token).queryParam("semesterId", semesterId)
                .when().get("/api/constraints/state")
                .then().statusCode(200).extract().jsonPath().getLong("version");
        as(token).queryParam("semesterId", semesterId)
                .queryParam("baseVersion", version)
                .body(Map.of("configs", configs))
                .when().put("/api/constraints")
                .then().statusCode(200);
    }

    private Map<String, Object> config(
            String type, boolean hard, int weight, List<Map<String, Object>> entries) {
        return Map.of(
                "type", type,
                "weight", weight,
                "hard", hard,
                "enabled", true,
                "entries", entries);
    }

    private Map<String, Object> entry(
            Map<String, Object> params, Boolean hard, Integer weight, String groupKey) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("params", params);
        row.put("enabled", true);
        if (hard != null) {
            row.put("hard", hard);
        }
        if (weight != null) {
            row.put("weight", weight);
        }
        row.put("groupKey", groupKey);
        return row;
    }

    private Map<String, Object> subNode(Response response, String key) {
        return response.jsonPath().<Map<String, Object>>getList("stages[0].subNodes").stream()
                .filter(node -> key.equals(node.get("key")))
                .findFirst()
                .orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> diagnosticMetadata(Response response, String code) {
        Map<String, Object> diagnostic = response.jsonPath().<Map<String, Object>>getList(
                        "stages[0].diagnostics").stream()
                .filter(item -> code.equals(item.get("code")))
                .findFirst()
                .orElseThrow();
        Object metadata = diagnostic.get("metadata");
        return metadata == null ? Map.of() : (Map<String, Object>) metadata;
    }
}
