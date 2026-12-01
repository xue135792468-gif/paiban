package com.paiban.scheduling.solver;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paiban.scheduling.domain.ConstraintConfig;
import com.paiban.scheduling.domain.ConstraintEntry;
import com.paiban.scheduling.domain.ConstraintType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Hark review P1-2: once a group is expanded, several threshold rows can target the
 * same object (a teacher's own cap plus a group cap, or two overlapping groups). The
 * winner must not depend on entry ids: a single-object rule beats a group rule, and
 * within one level the smallest upper bound wins. The value and its control always
 * come from the same row.
 */
class ConstraintSettingsThresholdPrecedenceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long TEACHER = 7L;

    @Test
    void singleObjectRuleBeatsAGroupRuleEvenWhenTheGroupIsTighter() {
        ConstraintSettings settings = settings(
                row(1, params(TEACHER, 5), false, 40),
                row(2, params(TEACHER, 4, true), true, 100));

        assertThat(settings.limitOrNull(ConstraintType.TEACHER_MAX_PER_DAY, TEACHER))
                .isEqualTo(5);
        // The number and the control must both come from the single-object row.
        assertThat(settings.thresholdControl(ConstraintType.TEACHER_MAX_PER_DAY, TEACHER))
                .isEqualTo(new ConstraintSettings.Control(false, 40));
    }

    @Test
    void twoGroupRulesTakeTheStricterUpperBound() {
        ConstraintSettings settings = settings(
                row(1, params(TEACHER, 5, true), true, 100),
                row(2, params(TEACHER, 4, true), false, 30));

        assertThat(settings.limitOrNull(ConstraintType.TEACHER_MAX_PER_DAY, TEACHER))
                .isEqualTo(4);
        assertThat(settings.thresholdControl(ConstraintType.TEACHER_MAX_PER_DAY, TEACHER))
                .isEqualTo(new ConstraintSettings.Control(false, 30));
    }

    @Test
    void aHardSingleObjectRuleBeatsASofterAndSmallerGroupRule() {
        ConstraintSettings settings = settings(
                row(1, params(TEACHER, 5), true, 100),
                row(2, params(TEACHER, 4, true), false, 30));

        assertThat(settings.limitOrNull(ConstraintType.TEACHER_MAX_PER_DAY, TEACHER))
                .isEqualTo(5);
        assertThat(settings.thresholdControl(ConstraintType.TEACHER_MAX_PER_DAY, TEACHER))
                .isEqualTo(new ConstraintSettings.Control(true, 0));
    }

    @Test
    void equalValuesPreferTheHardRuleWithinOneLevel() {
        ConstraintSettings settings = settings(
                row(1, params(TEACHER, 4, true), false, 30),
                row(2, params(TEACHER, 4, true), true, 100));

        assertThat(settings.limitOrNull(ConstraintType.TEACHER_MAX_PER_DAY, TEACHER))
                .isEqualTo(4);
        assertThat(settings.thresholdControl(ConstraintType.TEACHER_MAX_PER_DAY, TEACHER))
                .isEqualTo(new ConstraintSettings.Control(true, 0));
    }

    @Test
    void withoutAnObjectRuleTheGlobalDefaultTakesTheStricterUpperBound() {
        ConstraintSettings settings = settings(
                row(1, params(null, 6), true, 100),
                row(2, params(null, 4), false, 20));

        long other = 99L;
        assertThat(settings.limitOrNull(ConstraintType.TEACHER_MAX_PER_DAY, other))
                .isEqualTo(4);
        assertThat(settings.thresholdControl(ConstraintType.TEACHER_MAX_PER_DAY, other))
                .isEqualTo(new ConstraintSettings.Control(false, 20));
    }

    @Test
    void courseMaxPerDayRespectsFiveTierScopePrecedence() {
        long math = 9L;
        long grade9 = 100L;
        long grade7 = 200L;
        long class91 = 1001L;
        long class92 = 1002L;
        long class71 = 2001L;

        // Deliberately store global and coarse tiers before fine tiers to prove precedence
        // never depends on row order, and make lower tiers tighter to prove priority wins.
        ConstraintSettings settings = courseSettings(
                courseRow(1, Map.of("maxPerDay", 1), true, 100),
                courseRow(2, courseGroupParams(math, null, null, 1), true, 100),
                courseRow(3, courseGroupParams(math, grade9, null, 1), false, 20),
                courseRow(4, courseGroupParams(math, null, class91, 1), false, 30),
                courseRow(5, Map.of("courseId", math, "maxPerDay", 4), false, 40),
                courseRow(6, Map.of("courseId", math, "gradeId", grade9, "maxPerDay", 3), false, 50),
                courseRow(7, Map.of("courseId", math, "classId", class91, "maxPerDay", 2), true, 100));

        // Tier 1: concrete (course + class) beats concrete (course + grade), concrete school, group, global
        assertThat(settings.courseLimitOrNull(math, class91, grade9)).isEqualTo(2);
        assertThat(settings.courseThresholdControl(math, class91, grade9))
                .isEqualTo(new ConstraintSettings.Control(true, 0));

        // Tier 2: concrete (course + grade) beats concrete school, group, global
        assertThat(settings.courseLimitOrNull(math, class92, grade9)).isEqualTo(3);
        assertThat(settings.courseThresholdControl(math, class92, grade9))
                .isEqualTo(new ConstraintSettings.Control(false, 50));

        // Tier 3: concrete course (school) beats group & global
        assertThat(settings.courseLimitOrNull(math, class71, grade7)).isEqualTo(4);
        assertThat(settings.courseThresholdControl(math, class71, grade7))
                .isEqualTo(new ConstraintSettings.Control(false, 40));

        // Tier 5: another course not in concrete/group falls back to global
        assertThat(settings.courseLimitOrNull(88L, class71, grade7)).isEqualTo(1);
        assertThat(settings.courseThresholdControl(88L, class71, grade7))
                .isEqualTo(new ConstraintSettings.Control(true, 0));
    }

    @Test
    void courseMaxPerDayGroupTierOrdersByScopeDepthBeforeGlobal() {
        long art = 12L;
        long grade9 = 100L;
        long grade7 = 200L;
        long class91 = 1001L;
        long class92 = 1002L;
        long class71 = 2001L;

        ConstraintSettings settings = courseSettings(
                courseRow(1, Map.of("maxPerDay", 1), true, 100),
                courseRow(2, courseGroupParams(art, null, null, 4), false, 20),
                courseRow(3, courseGroupParams(art, grade9, null, 3), false, 30),
                courseRow(4, courseGroupParams(art, null, class91, 2), true, 100));

        assertThat(settings.courseLimitOrNull(art, class91, grade9)).isEqualTo(2);
        assertThat(settings.courseThresholdControl(art, class91, grade9))
                .isEqualTo(new ConstraintSettings.Control(true, 0));
        assertThat(settings.courseLimitOrNull(art, class92, grade9)).isEqualTo(3);
        assertThat(settings.courseLimitOrNull(art, class71, grade7)).isEqualTo(4);
        assertThat(settings.courseLimitOrNull(99L, class71, grade7)).isEqualTo(1);
    }

    @Test
    void courseMaxPerDaySameTierTieBreaksByStrictestValueThenHardFirst() {
        long math = 9L;
        long grade9 = 100L;
        long class91 = 1001L;

        ConstraintSettings settings = courseSettings(
                courseRow(1, courseGroupParams(math, grade9, null, 3), true, 100),
                courseRow(2, courseGroupParams(math, grade9, null, 2), false, 40),
                courseRow(3, courseGroupParams(math, grade9, null, 2), true, 100));

        assertThat(settings.courseLimitOrNull(math, class91, grade9)).isEqualTo(2);
        assertThat(settings.courseThresholdControl(math, class91, grade9))
                .isEqualTo(new ConstraintSettings.Control(true, 0));
    }

    // ------------------------------------------------------------------ helpers

    private ConstraintSettings settings(ConstraintEntry... entries) {
        ConstraintConfig config = new ConstraintConfig();
        config.setType(ConstraintType.TEACHER_MAX_PER_DAY.name());
        config.setEnabled(true);
        config.setHard(true);
        config.setWeight(100);
        config.setParamsJson("{}");
        return ConstraintSettings.from(List.of(config), List.of(entries), MAPPER);
    }

    private Map<String, Object> params(Long teacherId, int maxPerDay) {
        return params(teacherId, maxPerDay, false);
    }

    private Map<String, Object> params(Long teacherId, int maxPerDay, boolean groupExpanded) {
        Map<String, Object> params = new LinkedHashMap<>();
        if (teacherId != null) {
            params.put("teacherId", teacherId);
        }
        params.put("maxPerDay", maxPerDay);
        if (groupExpanded) {
            params.put(ConstraintSettings.GROUP_EXPANDED, true);
        }
        return params;
    }

    private ConstraintEntry row(
            long id, Map<String, Object> params, boolean hard, int weight) {
        return rowOf(ConstraintType.TEACHER_MAX_PER_DAY, id, params, hard, weight);
    }

    private ConstraintSettings courseSettings(ConstraintEntry... entries) {
        ConstraintConfig config = new ConstraintConfig();
        config.setType(ConstraintType.COURSE_MAX_PER_DAY.name());
        config.setEnabled(true);
        config.setHard(true);
        config.setWeight(100);
        config.setParamsJson("{}");
        return ConstraintSettings.from(List.of(config), List.of(entries), MAPPER);
    }

    private ConstraintEntry courseRow(
            long id, Map<String, Object> params, boolean hard, int weight) {
        return rowOf(ConstraintType.COURSE_MAX_PER_DAY, id, params, hard, weight);
    }

    private Map<String, Object> courseGroupParams(
            long courseId, Long gradeId, Long classId, int maxPerDay) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("courseId", courseId);
        if (gradeId != null) {
            params.put("gradeId", gradeId);
        }
        if (classId != null) {
            params.put("classId", classId);
        }
        params.put("maxPerDay", maxPerDay);
        params.put(ConstraintSettings.GROUP_EXPANDED, true);
        return params;
    }

    private ConstraintEntry rowOf(
            ConstraintType type, long id, Map<String, Object> params, boolean hard, int weight) {
        ConstraintEntry entry = new ConstraintEntry();
        entry.setId(id);
        entry.setType(type.name());
        entry.setEnabled(true);
        entry.setHard(hard);
        entry.setWeight(weight);
        entry.setParamsJson(json(params));
        return entry;
    }

    private static String json(Map<String, Object> params) {
        try {
            return MAPPER.writeValueAsString(params);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
