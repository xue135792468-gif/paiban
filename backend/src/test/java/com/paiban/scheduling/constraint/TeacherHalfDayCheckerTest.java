package com.paiban.scheduling.constraint;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paiban.scheduling.domain.ConstraintConfig;
import com.paiban.scheduling.domain.ConstraintEntry;
import com.paiban.scheduling.domain.ConstraintType;
import com.paiban.scheduling.solver.ConstraintSettings;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Checker parity for the three teacher rest/shape rules. */
class TeacherHalfDayCheckerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long TEACHER = 10L;
    private static final long CLASS_A = 20L;
    private static final long CLASS_B = 21L;
    private static final long COURSE = 30L;

    /** Monday 1–3 (morning), 5 (afternoon); Tuesday 1 (morning), 5 (afternoon). */
    private static final Map<Long, ConstraintContext.PeriodView> PERIODS = Map.of(
            1L, new ConstraintContext.PeriodView(1L, 1, 1, true),
            2L, new ConstraintContext.PeriodView(2L, 1, 2, true),
            3L, new ConstraintContext.PeriodView(3L, 1, 3, true),
            5L, new ConstraintContext.PeriodView(5L, 1, 5, false),
            6L, new ConstraintContext.PeriodView(6L, 2, 1, true),
            7L, new ConstraintContext.PeriodView(7L, 2, 5, false));

    @Test
    void weeklyRulesAreSkippedInADayContextAndCheckedByTheWeeklyEntryPoint() {
        ConstraintSettings settings = settings(
                ConstraintType.TEACHER_FREE_HALF_DAYS,
                Map.of("teacherId", TEACHER, "minFreeHalfDays", 3), 2, 4);
        ConstraintContext dayContext = new ConstraintContext(
                PERIODS, Map.of(), Map.of(), Map.of(), settings, null, 1);
        List<LessonView> monday = List.of(
                lesson(1L, CLASS_A, 1L),
                lesson(2L, CLASS_B, 5L));

        // Monday alone has two busy halves; a day-level checker must not compare that
        // against the whole week's required free halves.
        assertThat(ConstraintChecker.checkHard(dayContext, monday))
                .extracting(ConstraintViolation::code)
                .doesNotContain("TEACHER_FREE_HALF_DAYS");

        ConstraintContext weekContext = context(settings);
        List<LessonView> week = List.of(
                lesson(1L, CLASS_A, 1L),
                lesson(2L, CLASS_B, 5L));
        // Monday has two busy halves, so the week has two free halves — below the
        // required three, even though the day-level pass deliberately stays silent.
        assertThat(ConstraintChecker.checkWeeklyHard(weekContext, week))
                .extracting(ConstraintViolation::code)
                .contains("TEACHER_FREE_HALF_DAYS");
        assertThat(ConstraintChecker.weeklySoftPenalty(weekContext, week))
                .isEqualTo(0);
    }

    @Test
    void freeHalfDaysReportsTheDeficit() {
        // Three busy halves out of four; one free half is below the required two.
        ConstraintContext context = context(settings(
                ConstraintType.TEACHER_FREE_HALF_DAYS, Map.of(
                        "teacherId", TEACHER, "minFreeHalfDays", 2), 2, 4));
        List<LessonView> lessons = List.of(
                lesson(1L, CLASS_A, 1L),
                lesson(2L, CLASS_B, 5L),
                lesson(3L, CLASS_A, 6L));

        List<ConstraintViolation> violations = ConstraintChecker.checkHard(context, lessons);

        assertThat(violations).extracting(ConstraintViolation::code)
                .contains("TEACHER_FREE_HALF_DAYS");
    }

    @Test
    void freeHalfDaysPassesWhenEnoughHalvesAreEmpty() {
        ConstraintContext context = context(settings(
                ConstraintType.TEACHER_FREE_HALF_DAYS, Map.of(
                        "teacherId", TEACHER, "minFreeHalfDays", 2), 2, 4));
        List<LessonView> lessons = List.of(
                lesson(1L, CLASS_A, 1L),
                lesson(2L, CLASS_B, 5L));

        assertThat(ConstraintChecker.checkHard(context, lessons))
                .extracting(ConstraintViolation::code)
                .doesNotContain("TEACHER_FREE_HALF_DAYS");
    }

    @Test
    void fullFreeDayRequiresTheSameDayToBeEmptyInBothHalves() {
        ConstraintContext context = context(settings(
                ConstraintType.TEACHER_FREE_FULL_DAYS, Map.of(
                        "teacherId", TEACHER, "minFreeFullDays", 1), 2, 4));
        // Monday morning + Tuesday afternoon: two busy days, no complete free day.
        List<LessonView> lessons = List.of(
                lesson(1L, CLASS_A, 1L),
                lesson(2L, CLASS_B, 7L));

        assertThat(ConstraintChecker.checkHard(context, lessons))
                .extracting(ConstraintViolation::code)
                .contains("TEACHER_FREE_FULL_DAYS");
    }

    @Test
    void oneEmptyDaySatisfiesTheFullDayRule() {
        ConstraintContext context = context(settings(
                ConstraintType.TEACHER_FREE_FULL_DAYS, Map.of(
                        "teacherId", TEACHER, "minFreeFullDays", 1), 2, 4));
        // Both lessons are on Monday, so Tuesday is a complete free day.
        List<LessonView> lessons = List.of(
                lesson(1L, CLASS_A, 1L),
                lesson(2L, CLASS_B, 5L));

        assertThat(ConstraintChecker.checkHard(context, lessons))
                .extracting(ConstraintViolation::code)
                .doesNotContain("TEACHER_FREE_FULL_DAYS");
    }

    @Test
    void halfDayGapIsReportedAcrossClassesAndScoredSoftly() {
        ConstraintSettings settings = softSettings(
                ConstraintType.TEACHER_HALF_DAY_CONSECUTIVE,
                Map.of("teacherId", TEACHER), 1, 4);
        ConstraintContext context = context(settings);
        List<LessonView> lessons = List.of(
                lesson(1L, CLASS_A, 1L),
                lesson(2L, CLASS_B, 3L));

        assertThat(ConstraintChecker.checkHard(context, lessons))
                .extracting(ConstraintViolation::code)
                .doesNotContain("TEACHER_HALF_DAY_CONSECUTIVE");
        assertThat(ConstraintChecker.softPenalty(context, lessons)).isEqualTo(50);
    }

    @Test
    void adjacentHalfDayLessonsCostNothing() {
        ConstraintSettings settings = softSettings(
                ConstraintType.TEACHER_HALF_DAY_CONSECUTIVE,
                Map.of("teacherId", TEACHER), 1, 4);
        ConstraintContext context = context(settings);
        List<LessonView> lessons = List.of(
                lesson(1L, CLASS_A, 1L),
                lesson(2L, CLASS_B, 2L));

        assertThat(ConstraintChecker.softPenalty(context, lessons)).isZero();
    }

    @Test
    void hardHalfDayGapIsReported() {
        ConstraintSettings settings = settings(
                ConstraintType.TEACHER_HALF_DAY_CONSECUTIVE,
                Map.of("teacherId", TEACHER), 1, 4);
        ConstraintContext context = context(settings);

        assertThat(ConstraintChecker.checkHard(context, List.of(
                lesson(1L, CLASS_A, 1L),
                lesson(2L, CLASS_B, 3L))))
                .extracting(ConstraintViolation::code)
                .contains("TEACHER_HALF_DAY_CONSECUTIVE");
    }

    private static ConstraintContext context(ConstraintSettings settings) {
        return new ConstraintContext(PERIODS, Map.of(), Map.of(), Map.of(), settings);
    }

    private static LessonView lesson(long id, long classId, long periodId) {
        return new LessonView(id, classId, COURSE, TEACHER, periodId, 40);
    }

    /** A hard requirement, so {@link ConstraintChecker#checkHard} can report it. */
    private static ConstraintSettings settings(
            ConstraintType type, Map<String, Object> params, int teachingDays, int halfDays) {
        return settings(type, params, teachingDays, halfDays, true);
    }

    /** A soft requirement, scored by {@link ConstraintChecker#softPenalty}. */
    private static ConstraintSettings softSettings(
            ConstraintType type, Map<String, Object> params, int teachingDays, int halfDays) {
        return settings(type, params, teachingDays, halfDays, false);
    }

    private static ConstraintSettings settings(
            ConstraintType type, Map<String, Object> params, int teachingDays, int halfDays,
            boolean hard) {
        ConstraintConfig config = new ConstraintConfig();
        config.setType(type.name());
        config.setEnabled(true);
        config.setHard(hard);
        config.setWeight(50);
        config.setParamsJson("{}");
        ConstraintEntry entry = new ConstraintEntry();
        entry.setType(type.name());
        entry.setCreatedAt(Instant.EPOCH);
        entry.setEnabled(true);
        entry.setHard(hard);
        entry.setWeight(50);
        try {
            entry.setParamsJson(MAPPER.writeValueAsString(params));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
        return ConstraintSettings.from(List.of(config), List.of(entry), MAPPER)
                .withTimeGrid(teachingDays, halfDays);
    }
}
