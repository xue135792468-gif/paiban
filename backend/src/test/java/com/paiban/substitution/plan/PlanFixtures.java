package com.paiban.substitution.plan;

import com.paiban.scheduling.constraint.ConstraintContext.ClassView;
import com.paiban.scheduling.constraint.ConstraintContext.CourseView;
import com.paiban.scheduling.constraint.ConstraintContext.PeriodView;
import com.paiban.scheduling.constraint.ConstraintContext.TeacherView;
import com.paiban.scheduling.solver.ConstraintSettings;
import com.paiban.substitution.plan.PlanSnapshot.AppliedSubstitution;
import com.paiban.substitution.plan.PlanSnapshot.BaselineLesson;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * In-memory timetable builder shared by the pure planner and verifier tests.
 * No Spring, no database: the whole point of the seam.
 */
public final class PlanFixtures {

    /** A Monday; tests count weekdays from here. */
    public static final LocalDate MONDAY = LocalDate.of(2025, 9, 1);

    public static final long CLASS_1 = 1L;
    public static final long CLASS_2 = 2L;

    public static long periodId(int dayOfWeek, int periodNo) {
        return dayOfWeek * 100L + periodNo;
    }

    public static LocalDate date(int dayOfWeek) {
        return MONDAY.plusDays(dayOfWeek - 1L);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private final Map<Long, PeriodView> periods = new HashMap<>();
        private final Map<Long, CourseView> courses = new HashMap<>();
        private final Map<Long, TeacherView> teachers = new HashMap<>();
        private final Map<Long, ClassView> classes = new HashMap<>();
        private final List<BaselineLesson> baseline = new ArrayList<>();
        private final List<AppliedSubstitution> substitutions = new ArrayList<>();
        private ConstraintSettings settings = ConstraintSettings.defaults();
        private int days = 5;
        private int periodsPerDay = 8;
        private int semesterDays = 120;
        private long nextEntryId = 1000L;

        public Builder days(int days) {
            this.days = days;
            return this;
        }

        /** 覆盖默认学期长度（120 天），用于学期边界测试。 */
        public Builder semesterEndsAfter(int days) {
            this.semesterDays = days;
            return this;
        }

        public Builder periodsPerDay(int periodsPerDay) {
            this.periodsPerDay = periodsPerDay;
            return this;
        }

        public Builder settings(ConstraintSettings settings) {
            this.settings = settings;
            return this;
        }

        public Builder adminClass(long id, String name, int studentCount, Long headTeacherId) {
            return adminClass(id, name, studentCount, headTeacherId, null);
        }

        public Builder adminClass(long id, String name, int studentCount, Long headTeacherId, Long gradeId) {
            classes.put(id, new ClassView(id, name, studentCount, headTeacherId, gradeId));
            return this;
        }

        public Builder teacher(long id, String name, String subject) {
            teachers.put(id, new TeacherView(id, name, subject));
            return this;
        }

        public Builder course(long id, String name, String requiredRoomType) {
            courses.put(id, new CourseView(id, name));
            return this;
        }

        /** Rooms are retired from the product; kept as a no-op so fixture call sites stay stable. */
        public Builder room(long id, String name, String type, int capacity) {
            return this;
        }

        /** Adds a lesson for fluent setup. */
        public Builder lesson(long classId, long courseId, long teacherId, Long ignoredRoomId,
                              int dayOfWeek, int periodNo) {
            addLesson(classId, courseId, teacherId, dayOfWeek, periodNo);
            return this;
        }

        /** Adds a lesson and returns its auto-generated entry id. */
        public long addLesson(long classId, long courseId, long teacherId,
                              int dayOfWeek, int periodNo) {
            long entryId = nextEntryId++;
            baseline.add(new BaselineLesson(entryId, classId, courseId, teacherId,
                    periodId(dayOfWeek, periodNo), dayOfWeek, periodNo));
            return entryId;
        }

        /**
         * Copies another snapshot's baseline lessons verbatim (same entry ids), so a
         * test can judge one timetable under a second rule set. Settings are not
         * copied: that is the point.
         */
        public Builder replay(PlanSnapshot snapshot) {
            baseline.addAll(snapshot.baseline());
            return this;
        }

        /** 旧格式生效行：lessonDate 为空，按「effectiveDate 起持续覆盖」读取。 */
        public Builder substitution(long entryId, LocalDate effectiveDate, Long newPeriodId,
                                    int newDayOfWeek, int newPeriodNo, Long ignoredRoomId,
                                    Long substituteTeacherId, String type) {
            substitutions.add(new AppliedSubstitution(
                    nextEntryId++, entryId, effectiveDate, null, null, null,
                    Instant.EPOCH.plusSeconds(nextEntryId),
                    newPeriodId, newDayOfWeek, newPeriodNo, substituteTeacherId, type));
            return this;
        }

        /** 新格式日期实例：只作用于 lessonDate；SWAP 的落点实例日期由 targetLessonDate 表达。 */
        public Builder datedSubstitution(long entryId, LocalDate lessonDate, LocalDate targetLessonDate,
                                         Long newPeriodId, int newDayOfWeek, int newPeriodNo,
                                         Long ignoredRoomId, Long substituteTeacherId, String type) {
            return datedSubstitutionWithOrigin(entryId, lessonDate, lessonDate, targetLessonDate,
                    newPeriodId, newDayOfWeek, newPeriodNo, substituteTeacherId, type);
        }

        /** 新格式日期实例（显式指定不可变的原始授课实例日期 originalLessonDate）。 */
        public Builder datedSubstitutionWithOrigin(long entryId, LocalDate originalLessonDate,
                                                   LocalDate lessonDate, LocalDate targetLessonDate,
                                                   Long newPeriodId, int newDayOfWeek, int newPeriodNo,
                                                   Long substituteTeacherId, String type) {
            substitutions.add(new AppliedSubstitution(
                    nextEntryId++, entryId, lessonDate, originalLessonDate, lessonDate, targetLessonDate,
                    Instant.EPOCH.plusSeconds(nextEntryId),
                    newPeriodId, newDayOfWeek, newPeriodNo, substituteTeacherId, type));
            return this;
        }

        public PlanSnapshot build() {
            for (int day = 1; day <= days; day++) {
                for (int no = 1; no <= periodsPerDay; no++) {
                    long id = periodId(day, no);
                    periods.put(id, new PeriodView(id, day, no, no <= 4));
                }
            }
            return new PlanSnapshot(
                    1L, MONDAY, MONDAY.plusDays(semesterDays - 1L), periods, courses,
                    teachers, classes, baseline, substitutions, settings);
        }

    }

    private PlanFixtures() {}
}
