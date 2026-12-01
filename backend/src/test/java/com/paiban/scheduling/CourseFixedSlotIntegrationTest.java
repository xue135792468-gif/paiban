package com.paiban.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.hardsoft.HardSoftScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.SolverConfig;
import com.paiban.foundation.domain.TeachingClassRepository;
import com.paiban.scheduling.domain.Assignment;
import com.paiban.scheduling.domain.AssignmentRepository;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * Ticket 03 integration tests for {@code COURSE_FIXED_SLOT}:
 * catalogue metadata, validation & overlap warnings, solver slot-anchored semantics,
 * draft validation/move-targets/swap-candidates/cycle-plan, substitution planning/verification,
 * and rule impact preview.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class CourseFixedSlotIntegrationTest extends ApiIntegrationTest {

    @Autowired
    private TeachingClassRepository teachingClasses;

    @Autowired
    private AssignmentRepository assignments;

    @Autowired
    private ConstraintConfigService configService;

    @Autowired
    private TimetableProblemBuilder problemBuilder;

    @Autowired
    private TimetableDraftRepository drafts;

    @Autowired
    private DraftLessonRepository draftLessons;

    @Autowired
    private TimetableEntryRepository timetableEntries;

    @Autowired
    private PlanSnapshotFactory planSnapshotFactory;

    @AfterEach
    void resetHolder() {
        ConstraintSettingsHolder.reset();
    }

    @Test
    void catalogueExposesCourseFixedSlotAndSaveRejectsGradePlusClassWhilePreviewWarnsOverlaps() {
        String token = adminToken();
        long semesterId = semesterWithPeriods(token);
        long grade = TestData.grade(token, semesterId, "九年级" + TestData.suffix());
        long classA = TestData.adminClass(token, semesterId, grade, "九1班" + TestData.suffix());
        long classB = TestData.adminClass(token, semesterId, grade, "九2班" + TestData.suffix());
        long math = TestData.course(token, "数学" + TestData.suffix());
        long chinese = TestData.course(token, "语文" + TestData.suffix());
        long tMath = TestData.teacher(token, "数学老师" + TestData.suffix());
        long tChinese = TestData.teacher(token, "语文老师" + TestData.suffix());

        // classA offers both Math and Chinese; classB offers only Chinese.
        assign(semesterId, classA, math, tMath, 3);
        assign(semesterId, classA, chinese, tChinese, 2);
        assign(semesterId, classB, chinese, tChinese, 2);

        // 1. Catalogue entry
        Response catalogue = as(token).when().get("/api/constraint-types").then().statusCode(200).extract().response();
        Map<String, Object> def = catalogue.jsonPath().getMap("find { it.code == 'COURSE_FIXED_SLOT' }");
        assertThat(def).isNotNull();
        assertThat(def.get("name")).isEqualTo("课程固排");
        assertThat(def.get("entryBacked")).isEqualTo(true);
        assertThat(def.get("slotGrouped")).isEqualTo(true);
        assertThat(def.get("defaultHard")).isEqualTo(true);
        assertThat(def.get("hardOnly")).isEqualTo(false);

        // 2. Rejects mutually-exclusive gradeId + classId
        save(token, semesterId, List.of(config("COURSE_FIXED_SLOT", true, 100, List.of(
                entry(Map.of("courseId", math, "gradeId", grade, "classId", classA,
                        "dayOfWeek", 1, "periodNo", 1), true, null, "g-bad:0")))))
                .then().statusCode(400)
                .body("message", containsString("不能同时指定"));

        // 3. Preview warns when COURSE_FIXED_SLOT overlaps CLASS_UNAVAILABLE on same class+slot,
        //    and when two different courses are fixed on the same class+slot.
        Response overlapPreview = as(token).body(Map.of("configs", List.of(
                        config("CLASS_UNAVAILABLE", true, 100, List.of(
                                entry(Map.of("classId", classA, "dayOfWeek", 1, "periodNo", 1),
                                        true, null, "ban:0"))),
                        config("COURSE_FIXED_SLOT", true, 100, List.of(
                                entry(Map.of("courseId", math, "classId", classA, "dayOfWeek", 1, "periodNo", 1),
                                        true, null, "fix-math:0"),
                                entry(Map.of("courseId", chinese, "classId", classA, "dayOfWeek", 1, "periodNo", 1),
                                        true, null, "fix-chi:0"))))))
                .queryParam("semesterId", semesterId)
                .when().post("/api/constraints/preview")
                .then().statusCode(200).extract().response();
        List<String> warnings = overlapPreview.jsonPath().getList("warnings", String.class);
        assertThat(warnings).anyMatch(msg -> msg.contains("每周不上课时段") && msg.contains("周一第1节"));
        assertThat(warnings).anyMatch(msg -> msg.contains("多门课程固排") && msg.contains("周一第1节"));

        // 4. Class without Math must NOT trigger overlap warning for whole-school Math fixed slot
        //    when CLASS_UNAVAILABLE is only on classB (which does not offer Math).
        Response nonOfferedOverlap = as(token).body(Map.of("configs", List.of(
                        config("CLASS_UNAVAILABLE", true, 100, List.of(
                                entry(Map.of("classId", classB, "dayOfWeek", 2, "periodNo", 3),
                                        true, null, "ban-b:0"))),
                        config("COURSE_FIXED_SLOT", true, 100, List.of(
                                entry(Map.of("courseId", math, "dayOfWeek", 2, "periodNo", 3),
                                        true, null, "fix-math-all:0"))))))
                .queryParam("semesterId", semesterId)
                .when().post("/api/constraints/preview")
                .then().statusCode(200).extract().response();
        assertThat(nonOfferedOverlap.jsonPath().getList("warnings", String.class)).isEmpty();
    }

    @Test
    void solverBuildsFixedCourseSlotFactsForOfferedClassesOnlyWithSoftAndDedupSupport() {
        String token = adminToken();
        long semesterId = semesterWithPeriods(token);
        long grade9 = TestData.grade(token, semesterId, "九年级" + TestData.suffix());
        long grade7 = TestData.grade(token, semesterId, "七年级" + TestData.suffix());
        long class91 = TestData.adminClass(token, semesterId, grade9, "九1班" + TestData.suffix());
        long class71 = TestData.adminClass(token, semesterId, grade7, "七1班" + TestData.suffix());

        long math = TestData.course(token, "数学" + TestData.suffix());
        long chinese = TestData.course(token, "语文" + TestData.suffix());
        long tMath = TestData.teacher(token, "数学老师" + TestData.suffix());
        long tChinese = TestData.teacher(token, "语文老师" + TestData.suffix());

        // Save grade9 COURSE_FIXED_SLOT BEFORE class92 is added; class71 offers ONLY Chinese (no Math).
        save(token, semesterId, List.of(config("COURSE_FIXED_SLOT", true, 100, List.of(
                entry(Map.of("courseId", math, "gradeId", grade9, "dayOfWeek", 1, "periodNo", 1),
                        false, 40, "soft-grade:0"),
                entry(Map.of("courseId", math, "dayOfWeek", 1, "periodNo", 1),
                        true, null, "hard-school:0")))))
                .then().statusCode(200);

        long class92 = TestData.adminClass(token, semesterId, grade9, "九2班" + TestData.suffix());
        assign(semesterId, class91, math, tMath, 3);
        assign(semesterId, class92, math, tMath, 2);
        assign(semesterId, class71, chinese, tChinese, 2);

        ConstraintSettings settings = configService.settings(semesterId);
        TimetableSolution problem = problemBuilder.buildWithWarmStart(semesterId, settings).solution();

        // Only class91 and class92 offer Math -> 2 facts (hard wins over soft 40), class71 has NO fact!
        assertThat(problem.getFixedCourseSlots()).hasSize(2);
        assertThat(problem.getFixedCourseSlots()).allMatch(fact -> fact.control().hard());

        // Verify no lesson uses @PlanningPin
        Map<String, PeriodSlot> slotByCoord = new LinkedHashMap<>();
        problem.getPeriods().forEach(slot ->
                slotByCoord.put(slot.getDayOfWeek() + "-" + slot.getPeriodNo(), slot));

        // Place class91's 3 Math lessons: 1 at Mon P1, 2 freely elsewhere (Tue P2, Wed P3) -> 0 hard!
        int idx91 = 0;
        int idx92 = 0;
        int idx71 = 0;
        for (Lesson lesson : problem.getLessons()) {
            assertThat(lesson.isLocked()).isFalse();
            if (lesson.getAdminClassId().equals(class91)) {
                PeriodSlot[] slots91 = {slotByCoord.get("1-1"), slotByCoord.get("2-2"), slotByCoord.get("3-3")};
                lesson.setPeriod(slots91[idx91++]);
            } else if (lesson.getAdminClassId().equals(class92)) {
                // Deliberately miss Mon P1 for class92 -> -1 hard (not -2, deduplicated!)
                PeriodSlot[] slots92 = {slotByCoord.get("1-2"), slotByCoord.get("2-3")};
                lesson.setPeriod(slots92[idx92++]);
            } else if (lesson.getAdminClassId().equals(class71)) {
                PeriodSlot[] slots71 = {slotByCoord.get("1-1"), slotByCoord.get("1-2")};
                lesson.setPeriod(slots71[idx71++]);
            }
        }
        ConstraintSettingsHolder.set(settings);
        scoreManager().updateScore(problem);
        assertThat(problem.getScore().hardScore()).isEqualTo(-1);
        assertThat(problem.getScore().softScore()).isZero();
    }

    @Test
    void draftValidationMoveTargetsSwapCandidatesAndCyclePlansEnforceCourseFixedSlot() {
        String token = adminToken();
        long semesterId = semesterWithPeriods(token);
        Map<String, Long> periods = periodIds(token, semesterId);
        long grade = TestData.grade(token, semesterId, "高一" + TestData.suffix());
        long classA = TestData.adminClass(token, semesterId, grade, "高一1班" + TestData.suffix());
        long classB = TestData.adminClass(token, semesterId, grade, "高一2班" + TestData.suffix());
        long math = TestData.course(token, "数学" + TestData.suffix());
        long english = TestData.course(token, "英语" + TestData.suffix());
        long chinese = TestData.course(token, "语文" + TestData.suffix());
        long tMath = TestData.teacher(token, "张数学" + TestData.suffix());
        long tEng = TestData.teacher(token, "李英语" + TestData.suffix());
        long tChi = TestData.teacher(token, "王语文" + TestData.suffix());

        // classA offers Math (2 lessons) + English; classB offers ONLY Chinese (exempt from Math fixed slot).
        save(token, semesterId, List.of(config("COURSE_FIXED_SLOT", true, 100, List.of(
                entry(Map.of("courseId", math, "dayOfWeek", 1, "periodNo", 1), true, null, "fix-all:0")))))
                .then().statusCode(200);

        long draftId = createDraft(semesterId, "固排校验草稿");
        DraftLesson aMath1 = addDraftLesson(draftId, classA, math, tMath, periods.get("1-1"), 1);
        DraftLesson aMath2 = addDraftLesson(draftId, classA, math, tMath, periods.get("2-1"), 2);
        DraftLesson aEng = addDraftLesson(draftId, classA, english, tEng, periods.get("1-2"), 3);
        addDraftLesson(draftId, classB, chinese, tChi, periods.get("1-1"), 4);

        // 1. Draft currently satisfies Mon P1 Math (and classB has no Math -> exempt): valid & publishable check
        Response validRes = as(token).when().get("/api/timetable-drafts/" + draftId + "/validation")
                .then().statusCode(200).extract().response();
        assertThat(validRes.jsonPath().getBoolean("valid")).isTrue();

        // 2. moveTargets for aMath1 (the Math lesson at Mon P1): moving to Mon P3 or Mon P2 reports COURSE_FIXED_SLOT
        Response math1Targets = as(token)
                .when().get("/api/timetable-drafts/" + draftId + "/lessons/" + aMath1.getId() + "/move-targets")
                .then().statusCode(200).extract().response();
        Map<String, Object> mon3Target = math1Targets.jsonPath()
                .getMap("targets.find { it.dayOfWeek == 1 && it.periodNo == 3 }");
        assertThat(mon3Target.get("available")).isEqualTo(false);
        assertThat((List<Map<String, Object>>) mon3Target.get("conflicts"))
                .extracting(c -> String.valueOf(c.get("type")))
                .contains("COURSE_FIXED_SLOT");

        // 3. moveTargets for aMath2 (second Math at Tue P1): aMath1 remains at Mon P1, so Mon P3 is available!
        Response math2Targets = as(token)
                .when().get("/api/timetable-drafts/" + draftId + "/lessons/" + aMath2.getId() + "/move-targets")
                .then().statusCode(200).extract().response();
        Map<String, Object> mon3ForMath2 = math2Targets.jsonPath()
                .getMap("targets.find { it.dayOfWeek == 1 && it.periodNo == 3 }");
        assertThat(mon3ForMath2.get("available")).isEqualTo(true);

        // 4. moveTargets for aEng (English at Mon P2): Mon P1 is reserved for Math -> COURSE_FIXED_SLOT
        Response engTargets = as(token)
                .when().get("/api/timetable-drafts/" + draftId + "/lessons/" + aEng.getId() + "/move-targets")
                .then().statusCode(200).extract().response();
        Map<String, Object> mon1ForEng = engTargets.jsonPath()
                .getMap("targets.find { it.dayOfWeek == 1 && it.periodNo == 1 }");
        assertThat(mon1ForEng.get("available")).isEqualTo(false);
        assertThat((List<Map<String, Object>>) mon1ForEng.get("conflicts"))
                .extracting(c -> String.valueOf(c.get("type")))
                .contains("COURSE_FIXED_SLOT");

        // 5. swapCandidates for aMath1: swapping with aEng (Mon P2) is unavailable (COURSE_FIXED_SLOT);
        //    swapping with aMath2 (Tue P1) is available!
        Response swaps = as(token)
                .queryParam("includeUnavailable", true)
                .when().get("/api/timetable-drafts/" + draftId + "/lessons/" + aMath1.getId() + "/swap-candidates")
                .then().statusCode(200).extract().response();
        Map<String, Object> engSwap = swaps.jsonPath()
                .getMap("intraClass.find { it.lessonId == " + aEng.getId() + " }");
        assertThat(engSwap.get("available")).isEqualTo(false);
        assertThat((List<Map<String, Object>>) engSwap.get("conflicts"))
                .extracting(c -> String.valueOf(c.get("type")))
                .contains("COURSE_FIXED_SLOT");
        Map<String, Object> math2Swap = swaps.jsonPath()
                .getMap("intraClass.find { it.lessonId == " + aMath2.getId() + " }");
        assertThat(math2Swap.get("available")).isEqualTo(true);

        // 6. Direct move of aMath1 out of Mon P1 makes validation fail and publish return 409
        aMath1.setPeriodId(periods.get("1-3"));
        draftLessons.save(aMath1);
        Response invalidRes = as(token).when().get("/api/timetable-drafts/" + draftId + "/validation")
                .then().statusCode(200).extract().response();
        assertThat(invalidRes.jsonPath().getBoolean("valid")).isFalse();
        assertThat(invalidRes.jsonPath().getList("conflicts.type", String.class))
                .contains("COURSE_FIXED_SLOT");
        as(token).when().post("/api/timetable-drafts/" + draftId + "/publish").then().statusCode(409);
    }

    @Test
    void ruleImpactAndSubstitutionPlannerHandleCourseFixedSlotConsistently() {
        String token = adminToken();
        long semesterId = semesterWithPeriods(token);
        Map<String, Long> periods = periodIds(token, semesterId);
        long grade9 = TestData.grade(token, semesterId, "九年级" + TestData.suffix());
        long grade7 = TestData.grade(token, semesterId, "七年级" + TestData.suffix());
        long class91 = TestData.adminClass(token, semesterId, grade9, "九1班" + TestData.suffix());
        long class92 = TestData.adminClass(token, semesterId, grade9, "九2班" + TestData.suffix());
        long class71 = TestData.adminClass(token, semesterId, grade7, "七1班" + TestData.suffix());

        long math = TestData.course(token, "数学" + TestData.suffix());
        long chinese = TestData.course(token, "语文" + TestData.suffix());
        long tMath9 = TestData.teacher(token, "九数" + TestData.suffix());
        long tMath7 = TestData.teacher(token, "七数" + TestData.suffix());
        long tChi9 = TestData.teacher(token, "九语" + TestData.suffix());

        // class91 offers Math + Chinese; class92 offers ONLY Chinese (no Math); class71 offers Math (different grade)
        assign(semesterId, class91, math, tMath9, 2);
        assign(semesterId, class91, chinese, tChi9, 1);
        assign(semesterId, class92, chinese, tChi9, 1);
        assign(semesterId, class71, math, tMath7, 1);

        // Save CLASS_UNAVAILABLE on class91 Mon P2 to test overlap warning in impact preview
        save(token, semesterId, List.of(config("CLASS_UNAVAILABLE", true, 100, List.of(
                entry(Map.of("classId", class91, "dayOfWeek", 1, "periodNo", 2), true, null, "ban:0")))))
                .then().statusCode(200);

        // Draft has class91 Math at Tue P1 (Mon P1 is EMPTY!) -> impact must still report COURSE_FIXED_SLOT conflict
        long draftId = createDraft(semesterId, "影响与调代草稿");
        addDraftLesson(draftId, class91, math, tMath9, periods.get("2-1"), 1);
        addDraftLesson(draftId, class91, chinese, tChi9, periods.get("1-3"), 2);

        Response impact = as(token).body(Map.of(
                        "semesterId", semesterId,
                        "configs", List.of(config("COURSE_FIXED_SLOT", true, 100, List.of(
                                entry(Map.of("courseId", math, "gradeId", grade9, "dayOfWeek", 1, "periodNo", 1),
                                        true, null, "fix9:0"),
                                entry(Map.of("courseId", math, "classId", class91, "dayOfWeek", 1, "periodNo", 2),
                                        true, null, "fix91-overlap:0"))))))
                .when().post("/api/rules/impact")
                .then().statusCode(200).extract().response();

        // Only class91 (in grade9 & offers Math) is impacted; class92 (no Math) and class71 (grade7) are excluded
        assertThat(impact.jsonPath().getList("classes.id", Long.class)).containsExactly(class91);
        assertThat(impact.jsonPath().getList("teachers.id", Long.class)).containsExactly(tMath9);
        assertThat(impact.jsonPath().getList("warnings", String.class))
                .anyMatch(msg -> msg.contains("每周不上课时段") && msg.contains("周一第2节"));
        assertThat(impact.jsonPath().getList("conflicts.type", String.class))
                .contains("COURSE_FIXED_SLOT");

        // Save single hard COURSE_FIXED_SLOT(grade9, Math, Mon P1) and test SwapPlanner on published entries
        save(token, semesterId, List.of(config("COURSE_FIXED_SLOT", true, 100, List.of(
                entry(Map.of("courseId", math, "gradeId", grade9, "dayOfWeek", 1, "periodNo", 1),
                        true, null, "fix9:0")))))
                .then().statusCode(200);

        TimetableEntry pub91MathMon = savePublishedEntry(
                semesterId, draftId, class91, math, tMath9, periods.get("1-1"), 1, 1);
        savePublishedEntry(semesterId, draftId, class91, chinese, tChi9, periods.get("1-3"), 1, 3);

        PlanSnapshot snapshot = planSnapshotFactory.build(semesterId);
        LocalDate monday = snapshot.semesterStart();
        while (monday.getDayOfWeek().getValue() != 1) {
            monday = monday.plusDays(1);
        }
        PlanningResult blockedSwap = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(class91, pub91MathMon.getId(), monday, periods.get("1-3")),
                SwapPlanner.Options.defaults());
        assertThat(blockedSwap.candidates()).isEmpty();
        assertThat(blockedSwap.diagnoses()).extracting(PlanDiagnosis::code)
                .contains("COURSE_FIXED_SLOT");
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
        return timetableEntries.save(row);
    }

    private static ScoreManager<TimetableSolution, HardSoftScore> scoreManager() {
        SolverConfig config = new SolverConfig()
                .withSolutionClass(TimetableSolution.class)
                .withEntityClasses(Lesson.class)
                .withConstraintProviderClass(PaibanConstraintProvider.class);
        return ScoreManager.create(SolverFactory.create(config));
    }

    // ------------------------------------------------------------------ helpers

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

    private long semesterWithPeriods(String token) {
        long semesterId = TestData.semester(token);
        as(token).body(Map.of("morningCount", 4, "afternoonCount", 4, "eveningCount", 0))
                .when().post("/api/semesters/" + semesterId + "/periods/default")
                .then().statusCode(200);
        return semesterId;
    }

    private long createDraft(long semesterId, String name) {
        TimetableDraft draft = new TimetableDraft();
        draft.setSemesterId(semesterId);
        draft.setName(name);
        draft.setStatus("DRAFT");
        draft.setCreatedBy("test");
        draft.setCreatedAt(Instant.now());
        return drafts.save(draft).getId();
    }

    private DraftLesson addDraftLesson(
            long draftId, long classId, long courseId, long teacherId, Long periodId, int index) {
        DraftLesson row = new DraftLesson();
        row.setDraftId(draftId);
        row.setAssignmentId(0L);
        row.setLessonIndex(index);
        row.setCourseId(courseId);
        row.setTeacherId(teacherId);
        row.setAdminClassId(classId);
        row.setStudentCount(45);
        row.setPeriodId(periodId);
        return draftLessons.save(row);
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
}
