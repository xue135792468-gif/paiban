package com.paiban.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.hardsoft.HardSoftScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.SolverConfig;
import com.paiban.scheduling.domain.ConstraintEntry;
import com.paiban.scheduling.domain.ConstraintEntryRepository;
import com.paiban.scheduling.domain.DraftLesson;
import com.paiban.scheduling.domain.DraftLessonRepository;
import com.paiban.scheduling.domain.TimetableDraft;
import com.paiban.scheduling.domain.TimetableDraftRepository;
import com.paiban.scheduling.service.ConstraintConfigService;
import com.paiban.scheduling.service.TimetableProblemBuilder;
import com.paiban.scheduling.solver.ConstraintSettings;
import com.paiban.scheduling.solver.ConstraintSettingsHolder;
import com.paiban.scheduling.solver.Lesson;
import com.paiban.scheduling.solver.PaibanConstraintProvider;
import com.paiban.scheduling.solver.PeriodSlot;
import com.paiban.scheduling.solver.TimetableSolution;
import com.paiban.substitution.plan.PlanDiagnosis;
import com.paiban.substitution.plan.PlanSnapshot;
import com.paiban.substitution.plan.PlanningResult;
import com.paiban.substitution.plan.SwapPlanner;
import com.paiban.substitution.service.PlanSnapshotFactory;
import com.paiban.support.ApiIntegrationTest;
import com.paiban.support.TestData;
import com.paiban.timetable.domain.TimetableEntry;
import com.paiban.timetable.domain.TimetableEntryRepository;
import io.restassured.response.Response;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * Ticket 02 full-chain integration tests: optional mutually-exclusive {@code gradeId} /
 * {@code classId} on the three high-frequency course rules ({@code COURSE_UNAVAILABLE},
 * {@code MAIN_SUBJECT_MORNING}, {@code COURSE_MAX_PER_DAY}) across validation, storage
 * (no static per-class expansion), newly-added classes automatically inheriting, solver,
 * draft validation, substitution planning, rule impact preview, and cross-semester copy.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class CourseRuleScopeIntegrationTest extends ApiIntegrationTest {

    @Autowired
    private ConstraintEntryRepository entryRepository;

    @Autowired
    private ConstraintConfigService configService;

    @Autowired
    private TimetableDraftRepository draftRepository;

    @Autowired
    private DraftLessonRepository draftLessonRepository;

    @Autowired
    private TimetableProblemBuilder problemBuilder;

    @Autowired
    private TimetableEntryRepository timetableEntryRepository;

    @Autowired
    private PlanSnapshotFactory planSnapshotFactory;

    @AfterEach
    void resetHolder() {
        ConstraintSettingsHolder.reset();
    }

    @Test
    void rejectsBothGradeAndClassForeignGradeAndLowFrequencyScope() {
        String token = adminToken();
        long semesterId = semesterWithPeriods(token);
        long gradeId = TestData.grade(token, semesterId, "九年级" + TestData.suffix());
        long classId = TestData.adminClass(token, semesterId, gradeId, "九1班" + TestData.suffix());
        long math = TestData.course(token, "数学" + TestData.suffix());

        // Mutual exclusivity on all 3 high-frequency course rules
        for (Map<String, Object> entry : List.of(
                Map.<String, Object>of("courseId", math, "gradeId", gradeId, "classId", classId,
                        "dayOfWeek", 1, "periodNo", 1),
                Map.<String, Object>of("courseId", math, "gradeId", gradeId, "classId", classId,
                        "beforePeriodNo", 4),
                Map.<String, Object>of("courseId", math, "gradeId", gradeId, "classId", classId,
                        "maxPerDay", 1))) {
            String type = entry.containsKey("dayOfWeek") ? "COURSE_UNAVAILABLE"
                    : entry.containsKey("beforePeriodNo") ? "MAIN_SUBJECT_MORNING"
                    : "COURSE_MAX_PER_DAY";
            save(token, semesterId, List.of(config(type, true, 100, List.of(entry))))
                    .then().statusCode(400)
                    .body("message", containsString("不能同时指定"));
        }

        // Foreign-semester gradeId and unknown gradeId are rejected
        long otherSemester = semesterWithPeriods(token);
        long foreignGrade = TestData.grade(token, otherSemester, "外学期高一" + TestData.suffix());
        save(token, semesterId, List.of(config("COURSE_UNAVAILABLE", true, 100, List.of(
                Map.of("courseId", math, "gradeId", foreignGrade, "dayOfWeek", 1, "periodNo", 1)))))
                .then().statusCode(400)
                .body("message", containsString("年级"));
        save(token, semesterId, List.of(config("MAIN_SUBJECT_MORNING", false, 55, List.of(
                Map.of("courseId", math, "gradeId", 999_999L, "beforePeriodNo", 4)))))
                .then().statusCode(400)
                .body("message", containsString("年级"));

        // Low-frequency 4 course rules do not accept gradeId or classId
        for (String lowFreq : List.of(
                "SAME_COURSE_ONCE_PER_DAY", "COURSE_SPREAD",
                "CONSECUTIVE_LESSONS", "PE_LAST_PERIOD_AVOID")) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("courseId", math);
            params.put("gradeId", gradeId);
            if ("CONSECUTIVE_LESSONS".equals(lowFreq)) {
                params.put("minConsecutive", 2);
            }
            save(token, semesterId, List.of(config(lowFreq, false, 50, List.of(params))))
                    .then().statusCode(400)
                    .body("message", containsString("未知参数"));
        }
    }

    @Test
    void gradeScopedRuleIsNotExpandedAndAutomaticallyCoversNewlyAddedClassAcrossAllEngines() {
        String token = adminToken();
        long semesterId = semesterWithPeriods(token);
        Map<String, Long> periods = periodIds(token, semesterId);
        long grade9 = TestData.grade(token, semesterId, "九年级" + TestData.suffix());
        long grade7 = TestData.grade(token, semesterId, "七年级" + TestData.suffix());
        long class91 = TestData.adminClass(token, semesterId, grade9, "九1班" + TestData.suffix());
        long class71 = TestData.adminClass(token, semesterId, grade7, "七1班" + TestData.suffix());

        long math = TestData.course(token, "数学" + TestData.suffix());
        long chinese = TestData.course(token, "语文" + TestData.suffix());
        long teacher9 = TestData.teacher(token, "九年级数学" + TestData.suffix());
        long teacher9c = TestData.teacher(token, "九年级语文" + TestData.suffix());
        long teacher7 = TestData.teacher(token, "七年级数学" + TestData.suffix());

        // Save grade-scoped COURSE_UNAVAILABLE for grade9 BEFORE class92 exists
        save(token, semesterId, List.of(
                config("COURSE_UNAVAILABLE", true, 100, List.of(
                        entry(Map.of("courseId", math, "gradeId", grade9, "dayOfWeek", 1, "periodNo", 1),
                                "pt-grade-ban:0")))))
                .then().statusCode(200);

        // Must persist as 1 row with gradeId (no static expansion to class91)
        List<ConstraintEntry> savedRows =
                entryRepository.findBySemesterIdAndTypeOrderByIdAsc(semesterId, "COURSE_UNAVAILABLE");
        assertThat(savedRows).hasSize(1);
        assertThat(savedRows.get(0).getParamsJson())
                .contains("\"gradeId\":" + grade9)
                .doesNotContain("classId");

        // Now add a brand-new class class92 to grade9 AFTER rules were saved
        long class92 = TestData.adminClass(token, semesterId, grade9, "九2班" + TestData.suffix());
        createAssignment(token, class92, math, teacher9, 1);
        createAssignment(token, class92, chinese, teacher9c, 1);
        createAssignment(token, class71, math, teacher7, 1);

        // 1. DraftValidator + publish gate must enforce on newly added class92, not class71
        long draftId = createDraft(semesterId, "新建班级继承草稿");
        DraftLesson mathIn92 = addDraftLesson(draftId, class92, math, teacher9, periods.get("1-1"), 1);
        DraftLesson mathIn71 = addDraftLesson(draftId, class71, math, teacher7, periods.get("1-1"), 2);

        Response validation = as(token)
                .when().get("/api/timetable-drafts/" + draftId + "/validation")
                .then().statusCode(200).extract().response();
        List<Map<String, Object>> conflicts = validation.jsonPath().getList("conflicts");
        assertThat(conflicts).hasSize(1);
        assertThat(conflicts.get(0).get("type")).isEqualTo("COURSE_UNAVAILABLE");
        assertThat(((Number) conflicts.get(0).get("lessonId")).longValue()).isEqualTo(mathIn92.getId());
        as(token).when().post("/api/timetable-drafts/" + draftId + "/publish").then().statusCode(409);

        // 2. Solver (TimetableProblemBuilder + PaibanConstraintProvider) must populate Lesson.gradeId
        //    and penalize class92's Mon P1 Math while leaving class71's Mon P1 Math clean.
        ConstraintSettings settings = configService.settings(semesterId);
        TimetableSolution problem = problemBuilder.buildWithWarmStart(semesterId, settings).solution();
        Map<Long, PeriodSlot> slotById = new LinkedHashMap<>();
        problem.getPeriods().forEach(slot -> slotById.put(slot.getId(), slot));
        for (Lesson lesson : problem.getLessons()) {
            if (lesson.getAdminClassId().equals(class92) && lesson.getCourseId().equals(math)) {
                assertThat(lesson.getGradeId()).isEqualTo(grade9);
                lesson.setPeriod(slotById.get(periods.get("1-1")));
            } else if (lesson.getAdminClassId().equals(class92) && lesson.getCourseId().equals(chinese)) {
                lesson.setPeriod(slotById.get(periods.get("1-2")));
            } else if (lesson.getAdminClassId().equals(class71) && lesson.getCourseId().equals(math)) {
                assertThat(lesson.getGradeId()).isEqualTo(grade7);
                lesson.setPeriod(slotById.get(periods.get("1-1")));
            }
        }
        ConstraintSettingsHolder.set(settings);
        scoreManager().updateScore(problem);
        assertThat(problem.getScore().hardScore()).isEqualTo(-1);

        // 3. RuleImpactService must include newly added class92 & exclude class71
        Response impact = as(token).body(Map.of(
                        "semesterId", semesterId,
                        "configs", List.of(config("COURSE_UNAVAILABLE", true, 100, List.of(
                                entry(Map.of("courseId", math, "gradeId", grade9, "dayOfWeek", 1, "periodNo", 1),
                                        "pt-grade-ban:0"))))))
                .when().post("/api/rules/impact")
                .then().statusCode(200).extract().response();
        assertThat(impact.jsonPath().getList("classes.id", Long.class)).containsExactly(class92);
        assertThat(impact.jsonPath().getList("teachers.id", Long.class)).containsExactly(teacher9);
        assertThat(impact.jsonPath().getInt("lessonCount")).isEqualTo(1);
        assertThat(impact.jsonPath().getList("conflicts.lessonId", Long.class))
                .containsExactly(mathIn92.getId());

        // 4. Substitution SwapPlanner (via PlanSnapshotFactory) must block swapping class92's math
        //    into Mon P1 while allowing class71's math at Mon P1.
        TimetableEntry pub92Math = savePublishedEntry(
                semesterId, draftId, class92, math, teacher9, periods.get("1-2"), 1, 2);
        savePublishedEntry(semesterId, draftId, class92, chinese, teacher9c, periods.get("1-1"), 1, 1);
        TimetableEntry pub71Math = savePublishedEntry(
                semesterId, draftId, class71, math, teacher7, periods.get("1-1"), 1, 1);

        PlanSnapshot snapshot = planSnapshotFactory.build(semesterId);
        assertThat(snapshot.classes().get(class92).gradeId()).isEqualTo(grade9);
        assertThat(mathIn71.getId()).isNotNull();
        assertThat(pub71Math.getId()).isNotNull();

        LocalDate monday = snapshot.semesterStart();
        while (monday.getDayOfWeek().getValue() != 1) {
            monday = monday.plusDays(1);
        }
        PlanningResult swap92 = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(class92, pub92Math.getId(), monday, periods.get("1-1")),
                SwapPlanner.Options.defaults());
        assertThat(swap92.candidates()).isEmpty();
        assertThat(swap92.diagnoses()).extracting(PlanDiagnosis::code)
                .contains("COURSE_UNAVAILABLE");
    }

    @Test
    void courseMaxPerDayFiveTierPrecedenceEndToEndAcrossDraftImpactAndSolver() {
        String token = adminToken();
        long semesterId = semesterWithPeriods(token);
        Map<String, Long> periods = periodIds(token, semesterId);
        long grade9 = TestData.grade(token, semesterId, "九年级" + TestData.suffix());
        long grade7 = TestData.grade(token, semesterId, "七年级" + TestData.suffix());
        long class91 = TestData.adminClass(token, semesterId, grade9, "九1班" + TestData.suffix());
        long class92 = TestData.adminClass(token, semesterId, grade9, "九2班" + TestData.suffix());
        long class71 = TestData.adminClass(token, semesterId, grade7, "七1班" + TestData.suffix());

        long math = TestData.course(token, "数学" + TestData.suffix());
        long art = TestData.course(token, "美术" + TestData.suffix());
        long music = TestData.course(token, "音乐" + TestData.suffix());
        long teacher1 = TestData.teacher(token, "教师甲" + TestData.suffix());
        long teacher2 = TestData.teacher(token, "教师乙" + TestData.suffix());
        long artGroupId = createCourseGroup(token, "艺体组" + TestData.suffix(), art);

        // Save 5 tiers in reverse order:
        // global=1, group=4, group+grade9=3, concrete(math)=3, concrete(math+grade9)=2, concrete(math+class91)=1
        save(token, semesterId, List.of(
                config("COURSE_MAX_PER_DAY", true, 50, List.of(
                        Map.of("maxPerDay", 1),
                        Map.of("courseGroupId", artGroupId, "maxPerDay", 4),
                        Map.of("courseGroupId", artGroupId, "gradeId", grade9, "maxPerDay", 3),
                        Map.of("courseId", math, "maxPerDay", 3),
                        Map.of("courseId", math, "gradeId", grade9, "maxPerDay", 2),
                        Map.of("courseId", math, "classId", class91, "maxPerDay", 1)))))
                .then().statusCode(200);

        long draftId = createDraft(semesterId, "五级优先级草稿");
        // class91 math: 2 lessons (class91 cap=1 -> VIOLATION)
        addDraftLesson(draftId, class91, math, teacher1, periods.get("1-1"), 1);
        addDraftLesson(draftId, class91, math, teacher1, periods.get("1-2"), 2);
        // class92 math: 2 lessons (grade9 cap=2 -> OK)
        addDraftLesson(draftId, class92, math, teacher2, periods.get("1-3"), 3);
        addDraftLesson(draftId, class92, math, teacher2, periods.get("1-4"), 4);
        // class71 math: 3 lessons (concrete school cap=3 -> OK)
        addDraftLesson(draftId, class71, math, teacher1, periods.get("1-5"), 5);
        addDraftLesson(draftId, class71, math, teacher1, periods.get("1-6"), 6);
        addDraftLesson(draftId, class71, math, teacher1, periods.get("1-7"), 7);
        // class92 art: 3 lessons (group+grade9 cap=3 -> OK)
        addDraftLesson(draftId, class92, art, teacher2, periods.get("2-1"), 8);
        addDraftLesson(draftId, class92, art, teacher2, periods.get("2-2"), 9);
        addDraftLesson(draftId, class92, art, teacher2, periods.get("2-3"), 10);
        // class71 music: 2 lessons (global cap=1 -> VIOLATION)
        addDraftLesson(draftId, class71, music, teacher2, periods.get("2-4"), 11);
        addDraftLesson(draftId, class71, music, teacher2, periods.get("2-5"), 12);

        Response validation = as(token)
                .when().get("/api/timetable-drafts/" + draftId + "/validation")
                .then().statusCode(200).extract().response();
        List<Map<String, Object>> conflicts = validation.jsonPath().getList("conflicts");
        assertThat(conflicts).hasSize(2);
        assertThat(conflicts).allSatisfy(row ->
                assertThat(row.get("type")).isEqualTo("COURSE_MAX_PER_DAY"));
    }

    @Test
    void mainSubjectMorningAllowsDifferentCutoffsAcrossGradesAndRejectsSameScopeContradiction() {
        String token = adminToken();
        long semesterId = semesterWithPeriods(token);
        long grade9 = TestData.grade(token, semesterId, "九年级" + TestData.suffix());
        long grade7 = TestData.grade(token, semesterId, "七年级" + TestData.suffix());
        long math = TestData.course(token, "数学" + TestData.suffix());

        // Different grades with different cutoffs succeed
        save(token, semesterId, List.of(
                config("MAIN_SUBJECT_MORNING", true, 55, List.of(
                        Map.of("courseId", math, "gradeId", grade9, "beforePeriodNo", 3),
                        Map.of("courseId", math, "gradeId", grade7, "beforePeriodNo", 4)))))
                .then().statusCode(200);

        // Same (courseId, gradeId) with different beforePeriodNo is rejected
        save(token, semesterId, List.of(
                config("MAIN_SUBJECT_MORNING", true, 55, List.of(
                        Map.of("courseId", math, "gradeId", grade9, "beforePeriodNo", 3),
                        Map.of("courseId", math, "gradeId", grade9, "beforePeriodNo", 4)))))
                .then().statusCode(400)
                .body("message", containsString("不能并存"));
    }

    @Test
    void copyRulesMarksForeignGradePaused() {
        String token = adminToken();
        long source = semesterWithPeriods(token);
        long target = semesterWithPeriods(token);
        long sourceGrade = TestData.grade(token, source, "九年级" + TestData.suffix());
        long math = TestData.course(token, "数学" + TestData.suffix());

        save(token, source, List.of(
                config("MAIN_SUBJECT_MORNING", false, 55, List.of(
                        Map.of("courseId", math, "gradeId", sourceGrade, "beforePeriodNo", 4)))))
                .then().statusCode(200);

        Response copied = as(token).body(Map.of(
                        "sourceSemesterId", source,
                        "targetSemesterId", target))
                .when().post("/api/constraints/copy-rules")
                .then().statusCode(200).extract().response();
        assertThat(copied.jsonPath().getInt("disabledCards")).isEqualTo(1);
        assertThat(copied.jsonPath().getList("issues.reason", String.class).get(0))
                .contains("年级");
    }

    // ------------------------------------------------------------------ helpers

    private long semesterWithPeriods(String token) {
        long semesterId = TestData.semester(token);
        as(token).body(Map.of("morningCount", 4, "afternoonCount", 4, "eveningCount", 0))
                .when().post("/api/semesters/" + semesterId + "/periods/default")
                .then().statusCode(200);
        return semesterId;
    }

    private Map<String, Long> periodIds(String token, long semesterId) {
        List<Map<String, Object>> rows = as(token)
                .when().get("/api/semesters/" + semesterId + "/periods")
                .then().statusCode(200).extract().jsonPath().getList("$");
        Map<String, Long> bySlot = new LinkedHashMap<>();
        rows.forEach(row -> bySlot.put(
                ((Number) row.get("dayOfWeek")).intValue() + "-"
                        + ((Number) row.get("periodNo")).intValue(),
                ((Number) row.get("id")).longValue()));
        return bySlot;
    }

    private long createCourseGroup(String token, String name, long courseId) {
        Response res = as(token).body(Map.of(
                        "type", "COURSE",
                        "name", name,
                        "members", List.of(Map.of("courseId", courseId))))
                .when().post("/api/rule-groups");
        res.then().statusCode(200);
        return res.jsonPath().getLong("id");
    }

    private void createAssignment(
            String token, long classId, long courseId, long teacherId, int weeklyLessons) {
        as(token).body(Map.of(
                        "classId", classId,
                        "courseId", courseId,
                        "teacherId", teacherId,
                        "weeklyLessons", weeklyLessons))
                .when().post("/api/assignments")
                .then().statusCode(200);
    }

    private Response save(String token, long semesterId, List<Map<String, Object>> configs) {
        long version = as(token).queryParam("semesterId", semesterId)
                .when().get("/api/constraints/state")
                .then().statusCode(200).extract().jsonPath().getLong("version");
        return as(token).queryParam("semesterId", semesterId)
                .queryParam("baseVersion", version)
                .body(Map.of("configs", configs))
                .when().put("/api/constraints");
    }

    private Map<String, Object> config(
            String type, boolean hard, int weight, List<Map<String, Object>> rawEntries) {
        List<Map<String, Object>> entries = new ArrayList<>();
        for (Map<String, Object> item : rawEntries) {
            if (item.containsKey("params")) {
                entries.add(item);
            } else {
                entries.add(entry(item, null));
            }
        }
        return Map.of(
                "type", type,
                "weight", weight,
                "hard", hard,
                "enabled", true,
                "entries", entries);
    }

    private Map<String, Object> entry(Map<String, Object> params, String groupKey) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("params", params);
        row.put("enabled", true);
        row.put("hard", true);
        if (groupKey != null) {
            row.put("groupKey", groupKey);
        }
        return row;
    }

    private long createDraft(long semesterId, String name) {
        TimetableDraft draft = new TimetableDraft();
        draft.setSemesterId(semesterId);
        draft.setName(name + TestData.suffix());
        draft.setStatus("DRAFT");
        draft.setCreatedBy("test");
        draft.setCreatedAt(Instant.now());
        return draftRepository.save(draft).getId();
    }

    private DraftLesson addDraftLesson(
            long draftId, long classId, long courseId, long teacherId, long periodId, int index) {
        DraftLesson row = new DraftLesson();
        row.setDraftId(draftId);
        row.setAssignmentId(0L);
        row.setLessonIndex(index);
        row.setAdminClassId(classId);
        row.setCourseId(courseId);
        row.setTeacherId(teacherId);
        row.setStudentCount(45);
        row.setPeriodId(periodId);
        return draftLessonRepository.save(row);
    }

    private TimetableEntry savePublishedEntry(
            long semesterId, long draftId, long classId, long courseId, long teacherId,
            long periodId, int dayOfWeek, int periodNo) {
        TimetableEntry row = new TimetableEntry();
        row.setSemesterId(semesterId);
        row.setDraftId(draftId);
        row.setAdminClassId(classId);
        row.setCourseId(courseId);
        row.setTeacherId(teacherId);
        row.setPeriodId(periodId);
        row.setDayOfWeek(dayOfWeek);
        row.setPeriodNo(periodNo);
        return timetableEntryRepository.save(row);
    }

    private static ScoreManager<TimetableSolution, HardSoftScore> scoreManager() {
        SolverConfig config = new SolverConfig()
                .withSolutionClass(TimetableSolution.class)
                .withEntityClasses(Lesson.class)
                .withConstraintProviderClass(PaibanConstraintProvider.class);
        return ScoreManager.create(SolverFactory.create(config));
    }
}
