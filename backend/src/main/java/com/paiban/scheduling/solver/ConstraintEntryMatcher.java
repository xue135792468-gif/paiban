package com.paiban.scheduling.solver;

import java.util.Map;
import java.util.Objects;

/**
 * The one place that decides whether a configured constraint entry matches a lesson,
 * teacher, course, day or period. The checker, the solver provider and the substitution
 * planner all read the same entry maps; keeping the predicates here stops the three
 * copies from drifting apart as the catalogue grows.
 */
public final class ConstraintEntryMatcher {

    private ConstraintEntryMatcher() {}

    /**
     * The class and weekly slot named by one no-class entry.
     *
     * <p>Only an absent (or explicit JSON {@code null}) {@code classId} is the
     * whole-school scope; it covers every administrative class, including ones created
     * later. Any other value that does not parse — a blank string, text, or a number
     * that names no class — never widens to whole school: it matches nothing, so a
     * broken or stale reference cannot silently ban every class.
     */
    public static boolean classSlot(Map<String, Object> entry, Long classId, int dayOfWeek, int periodNo) {
        return classTarget(entry, classId) && slot(entry, dayOfWeek, periodNo);
    }

    private static boolean classTarget(Map<String, Object> entry, Long classId) {
        Object raw = entry.get("classId");
        if (raw == null) {
            return true;
        }
        Long configured = ConstraintSettings.longValue(raw);
        return configured != null && Objects.equals(configured, classId);
    }

    /** The entry names exactly this course (entries that require a target course). */
    public static boolean course(Map<String, Object> entry, Long courseId) {
        return Objects.equals(ConstraintParams.courseId(entry), courseId);
    }

    /** A blank course means every course; otherwise it must be this one. */
    public static boolean courseOrAll(Map<String, Object> entry, Long courseId) {
        Long configured = ConstraintParams.courseId(entry);
        return configured == null || configured.equals(courseId);
    }

    /** A blank course means “sport classes”; otherwise the configured course. */
    public static boolean courseOrSport(
            Map<String, Object> entry, Long courseId, boolean lessonIsSport) {
        Long configured = ConstraintParams.courseId(entry);
        return configured != null ? configured.equals(courseId) : lessonIsSport;
    }

    public static boolean teacher(Map<String, Object> entry, Long teacherId) {
        return Objects.equals(ConstraintParams.teacherId(entry), teacherId);
    }

    /**
     * A blank teacher means every teacher; otherwise it must be this one. This is the
     * teacher-target counterpart of {@link #courseOrAll} and is used by the teacher-wide
     * rest/consecutive rules, whose one row may cover the whole staff.
     */
    public static boolean teacherOrAll(Map<String, Object> entry, Long teacherId) {
        Object raw = entry.get(ConstraintParams.TEACHER_ID);
        if (raw == null) {
            return true;
        }
        Long configured = ConstraintSettings.longValue(raw);
        return configured != null && Objects.equals(configured, teacherId);
    }

    public static boolean day(Map<String, Object> entry, int dayOfWeek) {
        return Objects.equals(ConstraintParams.dayOfWeek(entry), dayOfWeek);
    }

    public static boolean period(Map<String, Object> entry, int periodNo) {
        return Objects.equals(ConstraintParams.periodNo(entry), periodNo);
    }

    public static boolean slot(Map<String, Object> entry, int dayOfWeek, int periodNo) {
        return day(entry, dayOfWeek) && period(entry, periodNo);
    }

    public static boolean teacherSlot(
            Map<String, Object> entry, Long teacherId, int dayOfWeek, int periodNo) {
        return teacher(entry, teacherId) && slot(entry, dayOfWeek, periodNo);
    }

    public static boolean courseSlot(
            Map<String, Object> entry, Long courseId, int dayOfWeek, int periodNo) {
        return courseSlot(entry, courseId, null, null, dayOfWeek, periodNo);
    }

    public static boolean courseSlot(
            Map<String, Object> entry, Long courseId, Long classId, Long gradeId,
            int dayOfWeek, int periodNo) {
        return courseScoped(entry, courseId, classId, gradeId) && slot(entry, dayOfWeek, periodNo);
    }

    public static boolean courseScoped(
            Map<String, Object> entry, Long courseId, Long classId, Long gradeId) {
        return course(entry, courseId) && matchesClassOrGradeScope(entry, classId, gradeId);
    }

    /**
     * Scope filter for high-frequency course rules: absent {@code classId}/{@code gradeId}
     * matches the whole school; a configured {@code classId} or {@code gradeId} narrows to
     * that target. Invalid/unparseable values or rows specifying both never widen to whole
     * school.
     */
    public static boolean matchesClassOrGradeScope(
            Map<String, Object> entry, Long classId, Long gradeId) {
        Object rawClass = entry.get(ConstraintParams.CLASS_ID);
        Object rawGrade = entry.get(ConstraintParams.GRADE_ID);
        if (rawClass != null && rawGrade != null) {
            return false;
        }
        if (rawClass != null) {
            Long configured = ConstraintSettings.longValue(rawClass);
            return configured != null && Objects.equals(configured, classId);
        }
        if (rawGrade != null) {
            Long configured = ConstraintSettings.longValue(rawGrade);
            return configured != null && Objects.equals(configured, gradeId);
        }
        return true;
    }

    public static boolean dayOff(Map<String, Object> entry, Long teacherId, int dayOfWeek) {
        return teacher(entry, teacherId) && day(entry, dayOfWeek);
    }

}
