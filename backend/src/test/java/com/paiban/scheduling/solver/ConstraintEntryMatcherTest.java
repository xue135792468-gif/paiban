package com.paiban.scheduling.solver;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class ConstraintEntryMatcherTest {

    @Test
    void courseMatchingDistinguishesStrictAllAndSport() {
        Map<String, Object> course = Map.of("courseId", 7L, "dayOfWeek", 3, "periodNo", 1,
                "subject", "语文");

        assertThat(ConstraintEntryMatcher.course(course, 7L)).isTrue();
        assertThat(ConstraintEntryMatcher.course(course, 8L)).isFalse();
        assertThat(ConstraintEntryMatcher.courseOrAll(Map.of(), 7L)).isTrue();
        assertThat(ConstraintEntryMatcher.courseOrAll(course, 8L)).isFalse();
        assertThat(ConstraintEntryMatcher.courseOrSport(Map.of(), 7L, true)).isTrue();
        assertThat(ConstraintEntryMatcher.courseOrSport(Map.of(), 7L, false)).isFalse();
        assertThat(ConstraintEntryMatcher.courseOrSport(course, 7L, false)).isTrue();
    }

    @Test
    void teacherSlotAndDayOffShareTheSameSlotPredicate() {
        Map<String, Object> entry = Map.of("teacherId", 11L, "dayOfWeek", 3, "periodNo", 5);

        assertThat(ConstraintEntryMatcher.teacherSlot(entry, 11L, 3, 5)).isTrue();
        assertThat(ConstraintEntryMatcher.teacherSlot(entry, 12L, 3, 5)).isFalse();
        assertThat(ConstraintEntryMatcher.teacherSlot(entry, 11L, 3, 6)).isFalse();
        assertThat(ConstraintEntryMatcher.courseSlot(
                Map.of("courseId", 7L, "dayOfWeek", 3, "periodNo", 5), 7L, 3, 5)).isTrue();
        assertThat(ConstraintEntryMatcher.dayOff(entry, 11L, 3)).isTrue();
        assertThat(ConstraintEntryMatcher.dayOff(entry, 11L, 4)).isFalse();
    }

    @Test
    void courseScopeSupportsWholeSchoolGradeAndClassWithoutWideningInvalidValues() {
        Map<String, Object> school = Map.of("courseId", 7L, "dayOfWeek", 3, "periodNo", 5);
        Map<String, Object> grade = Map.of("courseId", 7L, "gradeId", 10L, "dayOfWeek", 3, "periodNo", 5);
        Map<String, Object> adminClass = Map.of("courseId", 7L, "classId", 101L, "dayOfWeek", 3, "periodNo", 5);
        Map<String, Object> both = Map.of("courseId", 7L, "gradeId", 10L, "classId", 101L, "dayOfWeek", 3, "periodNo", 5);
        Map<String, Object> corruptGrade = Map.of("courseId", 7L, "gradeId", "abc", "dayOfWeek", 3, "periodNo", 5);

        assertThat(ConstraintEntryMatcher.courseSlot(school, 7L, 101L, 10L, 3, 5)).isTrue();
        assertThat(ConstraintEntryMatcher.courseSlot(grade, 7L, 101L, 10L, 3, 5)).isTrue();
        assertThat(ConstraintEntryMatcher.courseSlot(grade, 7L, 201L, 20L, 3, 5)).isFalse();
        assertThat(ConstraintEntryMatcher.courseSlot(grade, 7L, 101L, null, 3, 5)).isFalse();

        assertThat(ConstraintEntryMatcher.courseSlot(adminClass, 7L, 101L, 10L, 3, 5)).isTrue();
        assertThat(ConstraintEntryMatcher.courseSlot(adminClass, 7L, 102L, 10L, 3, 5)).isFalse();

        // Corrupt or contradictory rows must never widen to whole school.
        assertThat(ConstraintEntryMatcher.courseSlot(both, 7L, 101L, 10L, 3, 5)).isFalse();
        assertThat(ConstraintEntryMatcher.courseSlot(corruptGrade, 7L, 101L, 10L, 3, 5)).isFalse();

        assertThat(ConstraintEntryMatcher.courseScoped(grade, 7L, 101L, 10L)).isTrue();
        assertThat(ConstraintEntryMatcher.courseScoped(grade, 7L, 201L, 20L)).isFalse();
    }

}
