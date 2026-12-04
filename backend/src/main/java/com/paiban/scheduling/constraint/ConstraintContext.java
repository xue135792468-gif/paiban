package com.paiban.scheduling.constraint;

import com.paiban.scheduling.solver.ConstraintSettings;
import com.paiban.scheduling.solver.CourseFixedSlotResolver.ClassCourse;
import java.util.Map;
import java.util.Set;

/**
 * Immutable reference data for one validation run: periods, courses, teachers,
 * classes and the constraint rules. Both the draft validator and the published-
 * timetable verifier build one of these, so the rule definitions live in exactly
 * one place.
 */
public record ConstraintContext(Map<Long, PeriodView> periods,
                                Map<Long, CourseView> courses,
                                Map<Long, TeacherView> teachers,
                                Map<Long, ClassView> classes,
                                ConstraintSettings settings,
                                Set<ClassCourse> offeredCourses,
                                Integer singleDayOfWeek) {

    public ConstraintContext(Map<Long, PeriodView> periods,
                             Map<Long, CourseView> courses,
                             Map<Long, TeacherView> teachers,
                             Map<Long, ClassView> classes,
                             ConstraintSettings settings) {
        this(periods, courses, teachers, classes, settings, null, null);
    }

    public record PeriodView(long id, int dayOfWeek, int periodNo, boolean morning) {

        /** Legacy/test constructor: a period with no clock information is treated as morning. */
        public PeriodView(long id, int dayOfWeek, int periodNo) {
            this(id, dayOfWeek, periodNo, true);
        }
    }

    public record CourseView(long id, String name) {}

    public record TeacherView(long id, String name, String subject) {}

    public record ClassView(long id, String name, int studentCount, Long headTeacherId, Long gradeId) {

        public ClassView(long id, String name, int studentCount, Long headTeacherId) {
            this(id, name, studentCount, headTeacherId, null);
        }
    }
}
