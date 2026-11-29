package com.paiban.scheduling.solver;

import static org.assertj.core.api.Assertions.assertThat;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.hardsoft.HardSoftScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.SolverConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paiban.scheduling.domain.ConstraintConfig;
import com.paiban.scheduling.domain.ConstraintEntry;
import com.paiban.scheduling.domain.ConstraintType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * A source-draft lock is enforced at engine level, not only by the DTO/warm start. Moving
 * a locked lesson away from its period must cost an unconditional hard point.
 */
class PaibanConstraintProviderTest {

    private static final PeriodSlot MON1 = new PeriodSlot(1L, 1, 1, true, false);
    private static final PeriodSlot MON2 = new PeriodSlot(2L, 1, 2, false, false);

    @AfterEach
    void resetSettings() {
        ConstraintSettingsHolder.reset();
    }

    @Test
    void movingALockedLessonOffItsPeriodScoresHard() {
        ConstraintSettingsHolder.set(ConstraintSettings.defaults());
        Lesson lesson = lesson(1L, MON2);
        lesson.setLocked(true);
        lesson.setLockedPeriodId(MON1.getId());

        TimetableSolution solution = solution(lesson);

        scoreManager().updateScore(solution);

        assertThat(solution.getScore().hardScore()).isEqualTo(-1);
    }

    @Test
    void keepingALockedLessonOnItsPeriodScoresZeroHard() {
        ConstraintSettingsHolder.set(ConstraintSettings.defaults());
        Lesson lesson = lesson(1L, MON1);
        lesson.setLocked(true);
        lesson.setLockedPeriodId(MON1.getId());

        TimetableSolution solution = solution(lesson);

        scoreManager().updateScore(solution);

        assertThat(solution.getScore().hardScore()).isZero();
    }

    @Test
    void anUnlockedLessonMovesFreely() {
        ConstraintSettingsHolder.set(ConstraintSettings.defaults());
        Lesson lesson = lesson(1L, MON2);

        TimetableSolution solution = solution(lesson);

        scoreManager().updateScore(solution);

        assertThat(solution.getScore().hardScore()).isZero();
    }

    @Test
    void defaultSpreadSoftScoreMatchesExcessCoursePlusDailyLoadBalance() {
        ConstraintSettingsHolder.set(ConstraintSettings.defaults().withDefaultSpread(true));
        Lesson first = new Lesson(1L, 101L, 501L, "语文", 10L, 500L, null, null, false, 40, 0);
        first.setPeriod(MON1);
        Lesson second = new Lesson(2L, 101L, 501L, "语文", 10L, 500L, null, null, false, 40, 1);
        second.setPeriod(MON2);
        Lesson otherCourse = new Lesson(3L, 102L, 502L, "数学", 11L, 500L, null, null, false, 40, 0);
        PeriodSlot mon3 = new PeriodSlot(3L, 1, 3, false, false);
        otherCourse.setPeriod(mon3);

        TimetableSolution solution = new TimetableSolution(
                List.of(first, second, otherCourse), List.of(MON1, MON2, mon3));
        scoreManager().updateScore(solution);

        assertThat(solution.getScore().hardScore()).isZero();
        // 1 excess lesson of course 501 (50) + 3 lessons in class 500 on Mon (3*2/2 = 3) = -53.
        assertThat(solution.getScore().softScore()).isEqualTo(-53);
    }

    @Test
    void scopedCourseRulesEnforceGradeAndClassPrecedenceInSolver() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        long grade9 = 90L;
        long grade7 = 70L;
        long class91 = 501L;
        long class92 = 502L;
        long class71 = 503L;
        long math = 601L;

        ConstraintConfig unavailableCfg = config(ConstraintType.COURSE_UNAVAILABLE, true, 100);
        ConstraintEntry unavailableGrade = entry(ConstraintType.COURSE_UNAVAILABLE,
                Map.of("courseId", math, "gradeId", grade9, "dayOfWeek", 1, "periodNo", 1), true, 100, mapper);

        ConstraintConfig morningCfg = config(ConstraintType.MAIN_SUBJECT_MORNING, false, 55);
        ConstraintEntry morningGrade9 = entry(ConstraintType.MAIN_SUBJECT_MORNING,
                Map.of("courseId", math, "gradeId", grade9, "beforePeriodNo", 1), true, 100, mapper);
        ConstraintEntry morningGrade7 = entry(ConstraintType.MAIN_SUBJECT_MORNING,
                Map.of("courseId", math, "gradeId", grade7, "beforePeriodNo", 4), false, 35, mapper);

        ConstraintConfig maxCfg = config(ConstraintType.COURSE_MAX_PER_DAY, false, 50);
        ConstraintEntry maxGlobal = entry(ConstraintType.COURSE_MAX_PER_DAY,
                Map.of("maxPerDay", 2), true, 100, mapper);
        ConstraintEntry maxGrade9 = entry(ConstraintType.COURSE_MAX_PER_DAY,
                Map.of("courseId", math, "gradeId", grade9, "maxPerDay", 1), false, 25, mapper);
        ConstraintEntry maxClass91 = entry(ConstraintType.COURSE_MAX_PER_DAY,
                Map.of("courseId", math, "classId", class91, "maxPerDay", 2), true, 100, mapper);

        ConstraintSettings settings = ConstraintSettings.from(
                List.of(unavailableCfg, morningCfg, maxCfg),
                List.of(unavailableGrade, morningGrade9, morningGrade7, maxGlobal, maxGrade9, maxClass91),
                mapper);
        ConstraintSettingsHolder.set(settings);

        PeriodSlot mon2 = MON2;
        PeriodSlot mon3 = new PeriodSlot(3L, 1, 3, false, true);

        // Class 9-1 (Grade 9): Math at Mon P1 (hits grade9 COURSE_UNAVAILABLE -> 1 hard)
        // and Mon P2 (hits grade9 MAIN_SUBJECT_MORNING beforePeriodNo=1 -> 1 hard).
        // Two Math lessons in Class 9-1 respect maxClass91=2 (overrides maxGrade9=1 -> 0 soft).
        Lesson l1 = scopedLesson(1L, math, 10L, class91, grade9, MON1);
        Lesson l2 = scopedLesson(2L, math, 10L, class91, grade9, mon2);
        // Class 9-2 (Grade 9): Two Math lessons at Mon P2 & P3: hits maxGrade9=1 (soft 25)
        // and both hit morningGrade9 (2 hard).
        Lesson l3 = scopedLesson(3L, math, 11L, class92, grade9, mon2);
        Lesson l4 = scopedLesson(4L, math, 11L, class92, grade9, mon3);
        // Class 7-1 (Grade 7): Math at Mon P1 & P2: not blocked by grade9 unavailable,
        // satisfies grade7 morning (before=4), and satisfies global max=2 (0 hard, 0 soft).
        Lesson l5 = scopedLesson(5L, math, 12L, class71, grade7, MON1);
        Lesson l6 = scopedLesson(6L, math, 12L, class71, grade7, mon2);

        TimetableSolution solution = new TimetableSolution(
                List.of(l1, l2, l3, l4, l5, l6), List.of(MON1, mon2, mon3));
        scoreManager().updateScore(solution);

        // Hard: l1 (COURSE_UNAVAILABLE) + l2,l3,l4 (MAIN_SUBJECT_MORNING) = -4 hard
        assertThat(solution.getScore().hardScore()).isEqualTo(-4);
        // Soft: Class 9-2 maxGrade9=1 violated once = -25 soft
        assertThat(solution.getScore().softScore()).isEqualTo(-25);
    }

    @Test
    void courseFixedSlotFactRequiresAtLeastOneLessonAndDeduplicatesOverlaps() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        long grade9 = 90L;
        long class91 = 501L;
        long class92 = 502L;
        long math = 601L;
        long chinese = 602L;

        ConstraintConfig cfg = config(ConstraintType.COURSE_FIXED_SLOT, true, 100);
        ConstraintEntry softLow = entry(ConstraintType.COURSE_FIXED_SLOT,
                Map.of("courseId", math, "dayOfWeek", 1, "periodNo", 1), false, 30, mapper);
        ConstraintEntry softHigh = entry(ConstraintType.COURSE_FIXED_SLOT,
                Map.of("courseId", math, "gradeId", grade9, "dayOfWeek", 1, "periodNo", 1),
                false, 75, mapper);
        ConstraintEntry hardClass = entry(ConstraintType.COURSE_FIXED_SLOT,
                Map.of("courseId", math, "classId", class92, "dayOfWeek", 1, "periodNo", 2),
                true, 100, mapper);

        ConstraintSettings settings = ConstraintSettings.from(
                List.of(cfg), List.of(softLow, softHigh, hardClass), mapper);
        ConstraintSettingsHolder.set(settings);

        List<CourseFixedSlotResolver.ClassCourse> offered = List.of(
                new CourseFixedSlotResolver.ClassCourse(class91, math),
                new CourseFixedSlotResolver.ClassCourse(class92, math),
                new CourseFixedSlotResolver.ClassCourse(class92, chinese));
        Map<Long, Long> gradeByClass = Map.of(class91, grade9, class92, grade9);
        List<CourseFixedSlotResolver.FixedCourseSlotFact> facts =
                CourseFixedSlotResolver.resolve(settings, offered, gradeByClass);

        // class91 has math at Mon P2 (misses merged softHigh=75 at Mon P1 -> -75 soft, NOT -105)
        // class91 also has math at Tue P1 (extra lesson schedules freely without penalty)
        PeriodSlot tue1 = new PeriodSlot(3L, 2, 1, true, false);
        Lesson l91a = scopedLesson(1L, math, 10L, class91, grade9, MON2);
        Lesson l91b = scopedLesson(2L, math, 10L, class91, grade9, tue1);
        // class92 has math at Mon P1 (satisfies soft at Mon P1) but misses hard at Mon P2 -> -1 hard
        Lesson l92 = scopedLesson(3L, math, 11L, class92, grade9, MON1);
        // class92 also has Chinese at Mon P2 (not Math)
        Lesson l92c = new Lesson(4L, 104L, chinese, "语文", 12L, class92, null, "语文", false, 40, 0, grade9);
        l92c.setPeriod(MON2);

        TimetableSolution solution = new TimetableSolution(
                List.of(l91a, l91b, l92, l92c), List.of(MON1, MON2, tue1), facts);
        scoreManager().updateScore(solution);

        assertThat(solution.getScore().hardScore()).isEqualTo(-1);
        assertThat(solution.getScore().softScore()).isEqualTo(-75);
    }

    private static Lesson scopedLesson(
            long id, long courseId, long teacherId, long classId, long gradeId, PeriodSlot period) {
        Lesson lesson = new Lesson(id, 100L + id, courseId, "数学", teacherId, classId,
                null, "数学", false, 40, 0, gradeId);
        lesson.setPeriod(period);
        return lesson;
    }

    private static ConstraintConfig config(ConstraintType type, boolean hard, int weight) {
        ConstraintConfig c = new ConstraintConfig();
        c.setType(type.name());
        c.setEnabled(true);
        c.setHard(hard);
        c.setWeight(weight);
        c.setParamsJson("{}");
        return c;
    }

    private static ConstraintEntry entry(
            ConstraintType type, Map<String, Object> params, boolean hard, int weight,
            ObjectMapper mapper) throws Exception {
        ConstraintEntry e = new ConstraintEntry();
        e.setType(type.name());
        e.setEnabled(true);
        e.setHard(hard);
        e.setWeight(weight);
        e.setParamsJson(mapper.writeValueAsString(new LinkedHashMap<>(params)));
        return e;
    }

    private static ScoreManager<TimetableSolution, HardSoftScore> scoreManager() {
        SolverConfig config = new SolverConfig()
                .withSolutionClass(TimetableSolution.class)
                .withEntityClasses(Lesson.class)
                .withConstraintProviderClass(PaibanConstraintProvider.class);
        return ScoreManager.create(SolverFactory.create(config));
    }

    private static TimetableSolution solution(Lesson lesson) {
        return new TimetableSolution(List.of(lesson), List.of(MON1, MON2));
    }

    private static Lesson lesson(long id, PeriodSlot period) {
        Lesson lesson = new Lesson(id, 100L + id, 1000L + id, "课程", 10L, 500L,
                null, null, false, 40, 0);
        lesson.setPeriod(period);
        return lesson;
    }
}
