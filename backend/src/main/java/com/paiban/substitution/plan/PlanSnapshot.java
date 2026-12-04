package com.paiban.substitution.plan;

import com.paiban.scheduling.constraint.ConstraintContext;
import com.paiban.scheduling.constraint.ConstraintContext.ClassView;
import com.paiban.scheduling.constraint.ConstraintContext.CourseView;
import com.paiban.scheduling.constraint.ConstraintContext.PeriodView;
import com.paiban.scheduling.constraint.ConstraintContext.TeacherView;
import com.paiban.scheduling.solver.ConstraintSettings;
import com.paiban.scheduling.solver.CourseFixedSlotResolver.ClassCourse;
import com.paiban.timetable.overlay.TimetableOverlay;
import com.paiban.timetable.overlay.TimetableOverlay.BaselineSlot;
import com.paiban.timetable.overlay.TimetableOverlay.OverlayRow;
import com.paiban.timetable.overlay.TimetableOverlay.PeriodCoord;
import com.paiban.timetable.overlay.TimetableOverlay.ResolvedSlot;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Read-only, database-free view of a published timetable plus every effective
 * substitution in the semester. This is the only input the planner and verifier
 * see, which is what lets the CLI reuse both without Spring or a database.
 */
public record PlanSnapshot(long semesterId,
                           LocalDate semesterStart,
                           LocalDate semesterEnd,
                           Map<Long, PeriodView> periods,
                           Map<Long, CourseView> courses,
                           Map<Long, TeacherView> teachers,
                           Map<Long, ClassView> classes,
                           List<BaselineLesson> baseline,
                           List<AppliedSubstitution> substitutions,
                           ConstraintSettings settings) {

    public PlanSnapshot {
        baseline = List.copyOf(baseline);
        substitutions = List.copyOf(substitutions);
    }

    /** One published {@code timetable_entry}; the weekly baseline never changes. */
    public record BaselineLesson(long entryId,
                                 long classId,
                                 long courseId,
                                 long teacherId,
                                 long periodId,
                                 int dayOfWeek,
                                 int periodNo) {}

    /**
     * One effective overlay row. For SWAP the substitute teacher is the original.
     * {@code lessonDate} 非空 = 新格式日期实例（只影响该授课日期；SWAP 的落点在
     * {@code targetLessonDate}，不可变的原始授课实例日期记在 {@code originalLessonDate}）；
     * 为 null = 旧格式历史行，按「effectiveDate 起持续覆盖」读取。
     */
    public record AppliedSubstitution(long id,
                                      long entryId,
                                      LocalDate effectiveDate,
                                      LocalDate originalLessonDate,
                                      LocalDate lessonDate,
                                      LocalDate targetLessonDate,
                                      Instant createdAt,
                                      Long newPeriodId,
                                      Integer newDayOfWeek,
                                      Integer newPeriodNo,
                                      Long substituteTeacherId,
                                      String type) {}

    /** A lesson after the overlay has been applied, placed on one concrete date. */
    public record ScheduledLesson(long entryId,
                                  long classId,
                                  long courseId,
                                  long teacherId,
                                  long periodId,
                                  int dayOfWeek,
                                  int periodNo,
                                  int studentCount) {}

    public record DaySchedule(LocalDate date, List<ScheduledLesson> lessons) {

        public ScheduledLesson lessonAt(long classId, long periodId) {
            return lessons.stream()
                    .filter(lesson -> lesson.classId() == classId && lesson.periodId() == periodId)
                    .findFirst()
                    .orElse(null);
        }

        public List<ScheduledLesson> ofClass(long classId) {
            return lessons.stream().filter(lesson -> lesson.classId() == classId).toList();
        }

        public boolean teacherBusy(long teacherId, long periodId, long excludingEntryId) {
            return lessons.stream().anyMatch(lesson -> lesson.teacherId() == teacherId
                    && lesson.periodId() == periodId
                    && lesson.entryId() != excludingEntryId);
        }
    }

    public ConstraintContext context() {
        return new ConstraintContext(
                periods, courses, teachers, classes, settings, offeredCourses(), null);
    }

    public ConstraintContext contextForDay(int dayOfWeek) {
        return new ConstraintContext(
                periods, courses, teachers, classes, settings, offeredCourses(), dayOfWeek);
    }

    public Set<ClassCourse> offeredCourses() {
        Set<ClassCourse> offered = new LinkedHashSet<>();
        for (BaselineLesson lesson : baseline) {
            offered.add(new ClassCourse(lesson.classId(), lesson.courseId()));
        }
        return Set.copyOf(offered);
    }

    public boolean offersCourse(long classId, long courseId) {
        for (BaselineLesson lesson : baseline) {
            if (lesson.classId() == classId && lesson.courseId() == courseId) {
                return true;
            }
        }
        return false;
    }

    public int studentCount(long classId) {
        ClassView adminClass = classes.get(classId);
        return adminClass == null ? 0 : adminClass.studentCount();
    }

    /**
     * The timetable as it appears on one date, delegated to {@link TimetableOverlay}
     * so the planner, verifier, CLI and timetable views share one overlay implementation.
     */
    public DaySchedule scheduleOn(LocalDate date) {
        List<BaselineSlot> slots = baseline.stream()
                .map(lesson -> new BaselineSlot(
                        lesson.entryId(), lesson.classId(), lesson.courseId(), lesson.teacherId(),
                        lesson.periodId(), lesson.dayOfWeek(), lesson.periodNo()))
                .toList();
        List<OverlayRow> overlayRows = substitutions.stream()
                .map(item -> new OverlayRow(
                        item.id(), item.entryId(), item.effectiveDate(),
                        item.originalLessonDate(), item.lessonDate(), item.targetLessonDate(),
                        item.createdAt(), item.newPeriodId(), item.newDayOfWeek(),
                        item.newPeriodNo(), item.substituteTeacherId(), item.type()))
                .toList();
        Map<Long, PeriodCoord> periodCoords = new HashMap<>(periods.size());
        periods.forEach((id, period) -> periodCoords.put(
                id, new PeriodCoord(period.id(), period.dayOfWeek(), period.periodNo())));

        List<ScheduledLesson> lessons = TimetableOverlay
                .resolveDay(date, semesterStart, slots, overlayRows, periodCoords)
                .stream()
                .map(resolved -> new ScheduledLesson(
                        resolved.baseline().entryId(),
                        resolved.baseline().classId(),
                        resolved.baseline().courseId(),
                        resolved.teacherId(),
                        resolved.periodId(),
                        resolved.dayOfWeek(),
                        resolved.periodNo(),
                        studentCount(resolved.baseline().classId())))
                .sorted(Comparator.comparingLong(ScheduledLesson::periodId))
                .toList();
        return new DaySchedule(date, lessons);
    }

    public PeriodView period(long periodId) {
        return periods.get(periodId);
    }

    /**
     * The whole week containing {@code date}, with the planned moves applied on their
     * own dates. Substitution checks need this for weekly rules such as
     * {@code TEACHER_FREE_HALF_DAYS}: a single-day lesson list would count a whole
     * week's available halves against one day of lessons.
     */
    public List<ScheduledLesson> weekLessons(LocalDate date, List<PlanMove> moves) {
        LocalDate monday = date.with(DayOfWeek.MONDAY);
        List<ScheduledLesson> result = new ArrayList<>();
        for (int offset = 0; offset < 7; offset++) {
            LocalDate day = monday.plusDays(offset);
            for (ScheduledLesson lesson : scheduleOn(day).lessons()) {
                boolean movedOut = moves.stream().anyMatch(move ->
                        move.entryId() == lesson.entryId() && move.fromDate().equals(day));
                if (!movedOut) {
                    result.add(lesson);
                }
            }
            for (PlanMove move : moves) {
                if (!move.toDate().equals(day)) {
                    continue;
                }
                result.add(new ScheduledLesson(
                        move.entryId(),
                        move.classId(),
                        move.courseId(),
                        move.teacherId(),
                        move.toPeriodId(),
                        move.toDayOfWeek(),
                        move.toPeriodNo(),
                        studentCount(move.classId())));
            }
        }
        return result;
    }

    public CourseView course(long courseId) {
        return courses.get(courseId);
    }

    public TeacherView teacher(long teacherId) {
        return teachers.get(teacherId);
    }

    /**
     * Deterministic hash of the whole semester timetable snapshot. Any published
     * change or newly effective substitution changes the hash, which is what makes
     * approving a stale plan a conflict instead of a partial write.
     */
    public String snapshotHash() {
        List<String> lines = new ArrayList<>();
        baseline.stream()
                .sorted(Comparator.comparingLong(BaselineLesson::entryId))
                .forEach(lesson -> lines.add("B|" + lesson.entryId() + "|" + lesson.classId() + "|"
                        + lesson.courseId() + "|" + lesson.teacherId() + "|"
                        + lesson.periodId() + "|" + lesson.dayOfWeek() + "|" + lesson.periodNo()));
        substitutions.stream()
                .sorted(Comparator.comparingLong(AppliedSubstitution::id))
                .forEach(item -> lines.add("S|" + item.id() + "|" + item.entryId() + "|"
                        + item.effectiveDate() + "|" + item.newPeriodId() + "|" + item.newDayOfWeek()
                        + "|" + item.newPeriodNo() + "|"
                        + item.substituteTeacherId() + "|" + item.type() + "|"
                        // 实例日期（含不可变的原始实例日）属于读模型输入，变更后旧凭证必须失效
                        + item.originalLessonDate() + "|"
                        + item.lessonDate() + "|" + item.targetLessonDate()));
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                    digest.digest(String.join("\n", lines).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required but unavailable", ex);
        }
    }

    /** Copies the reference data and lessons with a different baseline list. */
    public PlanSnapshot withBaseline(List<BaselineLesson> newBaseline) {
        return new PlanSnapshot(semesterId, semesterStart, semesterEnd, periods, courses,
                teachers, classes, newBaseline, substitutions, settings);
    }

    /** Applies planned moves to the weekly baseline; used by the verifier and CLI. */
    public PlanSnapshot applyMoves(List<PlanMove> moves) {
        Map<Long, PlanMove> byEntry = new HashMap<>();
        for (PlanMove move : moves) {
            byEntry.put(move.entryId(), move);
        }
        List<BaselineLesson> updated = new ArrayList<>(baseline.size());
        for (BaselineLesson lesson : baseline) {
            PlanMove move = byEntry.get(lesson.entryId());
            if (move == null) {
                updated.add(lesson);
                continue;
            }
            PeriodView target = periods.get(move.toPeriodId());
            updated.add(new BaselineLesson(
                    lesson.entryId(),
                    lesson.classId(),
                    lesson.courseId(),
                    move.teacherId(),
                    move.toPeriodId(),
                    target == null ? move.toDayOfWeek() : target.dayOfWeek(),
                    target == null ? move.toPeriodNo() : target.periodNo()));
        }
        return withBaseline(updated);
    }
}
