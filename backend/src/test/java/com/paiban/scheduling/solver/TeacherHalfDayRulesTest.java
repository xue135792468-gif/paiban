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
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Engine-level proof for the three teacher rest/shape rules. Each test uses a small
 * timetable so the expected soft score is the deficit itself.
 */
class TeacherHalfDayRulesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final PeriodSlot MON1 = new PeriodSlot(1L, 1, 1, true, false, true);
    private static final PeriodSlot MON2 = new PeriodSlot(2L, 1, 2, false, false, true);
    private static final PeriodSlot MON3 = new PeriodSlot(3L, 1, 3, false, false, true);
    private static final PeriodSlot MON5 = new PeriodSlot(5L, 1, 5, false, false, false);
    private static final PeriodSlot MON6 = new PeriodSlot(6L, 1, 6, false, true, false);
    private static final PeriodSlot TUE5 = new PeriodSlot(9L, 2, 5, false, true, false);

    @AfterEach
    void resetSettings() {
        ConstraintSettingsHolder.reset();
    }

    @Test
    void freeHalfDaysPenalizesEveryMissingHalf() throws Exception {
        // One day has two halves; the teacher works both, so both are busy.
        ConstraintSettingsHolder.set(settings(ConstraintType.TEACHER_FREE_HALF_DAYS, false, 50,
                Map.of("teacherId", 10L, "minFreeHalfDays", 2), 1, 2));
        Lesson morning = lesson(1L, 10L, MON1);
        Lesson afternoon = lesson(2L, 10L, MON5);

        TimetableSolution solution = solution(List.of(morning, afternoon),
                List.of(MON1, MON2, MON5, MON6));

        scoreManager().updateScore(solution);

        assertThat(solution.getScore().hardScore()).isZero();
        // 0 free halves, needs 2 -> 2 * 50.
        assertThat(solution.getScore().softScore()).isEqualTo(-100);
    }

    @Test
    void aFullFreeDayRequiresTheSameDayToBeEmptyInBothHalves() throws Exception {
        // Two half-days on two different days are not one complete free day.
        ConstraintSettingsHolder.set(settings(ConstraintType.TEACHER_FREE_FULL_DAYS, false, 55,
                Map.of("teacherId", 10L, "minFreeFullDays", 1), 2, 4));
        Lesson mondayMorning = lesson(1L, 10L, MON1);
        Lesson tuesdayAfternoon = lesson(2L, 10L, TUE5);

        TimetableSolution solution = solution(List.of(mondayMorning, tuesdayAfternoon),
                List.of(MON1, MON2, MON5, TUE5));

        scoreManager().updateScore(solution);

        assertThat(solution.getScore().hardScore()).isZero();
        // Both days are busy, so 0 complete free days -> 1 * 55.
        assertThat(solution.getScore().softScore()).isEqualTo(-55);
    }

    @Test
    void aWholeDayFreeSatisfiesTheFullDayRule() throws Exception {
        ConstraintSettingsHolder.set(settings(ConstraintType.TEACHER_FREE_FULL_DAYS, false, 55,
                Map.of("teacherId", 10L, "minFreeFullDays", 1), 2, 4));
        // Only Monday morning is used; Monday afternoon is free and Tuesday is free too.
        Lesson mondayMorning = lesson(1L, 10L, MON1);

        TimetableSolution solution = solution(List.of(mondayMorning),
                List.of(MON1, MON2, MON5, TUE5));

        scoreManager().updateScore(solution);

        assertThat(solution.getScore().softScore()).isZero();
    }

    @Test
    void halfDayGapIsCountedAcrossDifferentClasses() throws Exception {
        ConstraintSettingsHolder.set(settings(ConstraintType.TEACHER_HALF_DAY_CONSECUTIVE,
                false, 50, Map.of("teacherId", 10L), 1, 1));
        // Same teacher, same morning, two different classes: period 2 is an internal gap.
        Lesson first = lesson(1L, 10L, MON1);
        Lesson third = lesson(2L, 10L, MON3);

        TimetableSolution solution = solution(List.of(first, third),
                List.of(MON1, MON2, MON3));

        scoreManager().updateScore(solution);

        assertThat(solution.getScore().hardScore()).isZero();
        assertThat(solution.getScore().softScore()).isEqualTo(-50);
    }

    @Test
    void adjacentHalfDayLessonsHaveNoGap() throws Exception {
        ConstraintSettingsHolder.set(settings(ConstraintType.TEACHER_HALF_DAY_CONSECUTIVE,
                false, 50, Map.of("teacherId", 10L), 1, 1));
        Lesson first = lesson(1L, 10L, MON1);
        Lesson second = lesson(2L, 10L, MON2);

        TimetableSolution solution = solution(List.of(first, second),
                List.of(MON1, MON2, MON3));

        scoreManager().updateScore(solution);

        assertThat(solution.getScore().softScore()).isZero();
    }

    @Test
    void hardModeBlocksTheSameFact() throws Exception {
        ConstraintSettingsHolder.set(settings(ConstraintType.TEACHER_HALF_DAY_CONSECUTIVE,
                true, 50, Map.of("teacherId", 10L), 1, 1));
        Lesson first = lesson(1L, 10L, MON1);
        Lesson third = lesson(2L, 10L, MON3);

        TimetableSolution solution = solution(List.of(first, third),
                List.of(MON1, MON2, MON3));

        scoreManager().updateScore(solution);

        assertThat(solution.getScore().hardScore()).isEqualTo(-1);
    }

    private static Lesson lesson(long id, long teacherId, PeriodSlot period) {
        Lesson lesson = new Lesson(id, 100L + id, 500L, "语文", teacherId,
                700L + id, null, null, false, 40, 0);
        lesson.setPeriod(period);
        return lesson;
    }

    private static ConstraintSettings settings(
            ConstraintType type, boolean hard, int weight, Map<String, Object> params,
            int teachingDays, int halfDays) throws Exception {
        ConstraintConfig config = new ConstraintConfig();
        config.setSemesterId(1L);
        config.setType(type.name());
        config.setEnabled(true);
        config.setHard(hard);
        config.setWeight(weight);
        config.setParamsJson("{}");

        ConstraintEntry entry = new ConstraintEntry();
        entry.setSemesterId(1L);
        entry.setType(type.name());
        entry.setEnabled(true);
        entry.setHard(hard);
        entry.setWeight(weight);
        entry.setParamsJson(MAPPER.writeValueAsString(params));

        return ConstraintSettings.from(List.of(config), List.of(entry), MAPPER)
                .withTimeGrid(teachingDays, halfDays);
    }

    private static TimetableSolution solution(List<Lesson> lessons, List<PeriodSlot> periods) {
        return new TimetableSolution(lessons, periods);
    }

    private static ScoreManager<TimetableSolution, HardSoftScore> scoreManager() {
        SolverFactory<TimetableSolution> factory = SolverFactory.create(
                new SolverConfig()
                        .withSolutionClass(TimetableSolution.class)
                        .withEntityClasses(Lesson.class)
                        .withConstraintProviderClass(PaibanConstraintProvider.class));
        return ScoreManager.create(factory);
    }
}
