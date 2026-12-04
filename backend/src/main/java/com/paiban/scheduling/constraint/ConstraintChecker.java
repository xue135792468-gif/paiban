package com.paiban.scheduling.constraint;

import com.paiban.scheduling.constraint.ConstraintContext.ClassView;
import com.paiban.scheduling.constraint.ConstraintContext.CourseView;
import com.paiban.scheduling.constraint.ConstraintContext.PeriodView;
import com.paiban.scheduling.constraint.ConstraintContext.TeacherView;
import com.paiban.scheduling.domain.ConstraintType;
import com.paiban.scheduling.solver.ConstraintEntryMatcher;
import com.paiban.scheduling.solver.ConstraintParams;
import com.paiban.scheduling.solver.ConstraintSettings;
import com.paiban.scheduling.solver.ConstraintSettings.Control;
import com.paiban.scheduling.solver.ConstraintSettings.Requirement;
import com.paiban.scheduling.solver.CourseFixedSlotResolver;
import com.paiban.scheduling.solver.CourseFixedSlotResolver.ClassCourse;
import com.paiban.scheduling.solver.CourseFixedSlotResolver.FixedCourseSlotFact;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The single implementation of the 22 active preset rules. The draft validator and
 * the published-timetable verifier both call this class; neither owns a copy of the
 * rule definitions.
 *
 * <p>Since the ticket-14 revision every rule asks the settings snapshot for the
 * <em>effective control</em> of the fact it found. A hard control makes the fact a
 * blocker; a soft control only costs its weight in {@link #softPenalty}. Overlapping
 * requirements for the same fact are resolved once (hard wins, otherwise the highest
 * weight), so a duplicated or overlapping configuration can never count twice.
 */
public final class ConstraintChecker {

    private static final String[] DAY_NAMES = {"", "周一", "周二", "周三", "周四", "周五", "周六", "周日"};

    private ConstraintChecker() {}

    /**
     * Draft semantics: every rule whose effective requirement is hard is reported.
     * Soft requirements are scored by {@link #softPenalty} instead of blocking, which
     * is what makes "必须/尽量" mean the same thing in the editor, the solver and
     * publishing. A null affected set means the whole timetable; an empty set means
     * nothing changed and therefore nothing to report.
     */
    public static List<ConstraintViolation> check(
            ConstraintContext ctx, List<LessonView> lessons, Set<Long> affectedLessonIds) {
        if (affectedLessonIds != null && affectedLessonIds.isEmpty()) {
            return List.of();
        }
        return checkInternal(ctx, lessons, affectedLessonIds, false);
    }

    /** Published semantics: the whole timetable, hard requirements only. */
    public static List<ConstraintViolation> checkHard(ConstraintContext ctx, List<LessonView> lessons) {
        return checkInternal(ctx, lessons, null, false);
    }

    /**
     * Same verdict as {@link #checkHard} but with a bucketed pair scan, so a
     * whole-semester snapshot (thousands of lessons) stays linear-ish. Used by
     * the plan verifier and the planner's final-state check.
     */
    public static List<ConstraintViolation> checkHardFast(ConstraintContext ctx, List<LessonView> lessons) {
        return checkInternal(ctx, lessons, null, true);
    }

    /**
     * Weekly rules only, for callers that hold a one-day context: the lesson list must
     * cover a whole week, while {@code ctx} may carry the full reference data. The
     * substitution planner calls this once per affected week and keeps its per-day pass
     * free of weekly counts.
     */
    public static List<ConstraintViolation> checkWeeklyHard(
            ConstraintContext ctx, List<LessonView> weekLessons) {
        List<ConstraintViolation> out = new ArrayList<>();
        checkTeacherFreeTime(ctx, ctx.settings(), weekLessons, null, out);
        return out;
    }

    /** Weekly free-time soft cost; the counterpart of {@link #checkWeeklyHard}. */
    public static int weeklySoftPenalty(ConstraintContext ctx, List<LessonView> weekLessons) {
        return teacherFreeTimeSoft(ctx, ctx.settings(), weekLessons);
    }

    private static List<ConstraintViolation> checkInternal(
            ConstraintContext ctx,
            List<LessonView> lessons,
            Set<Long> affectedLessonIds,
            boolean bucketedPairs) {
        boolean whole = affectedLessonIds == null;
        List<ConstraintViolation> out = new ArrayList<>();
        for (LessonView lesson : lessons) {
            if (whole || affectedLessonIds.contains(lesson.id())) {
                checkLesson(ctx, lesson, out);
            }
        }
        if (bucketedPairs) {
            bucketedPairs(ctx, lessons, out);
        } else {
            for (int i = 0; i < lessons.size(); i++) {
                LessonView a = lessons.get(i);
                if (!whole && !affectedLessonIds.contains(a.id())) {
                    continue;
                }
                for (int j = i + 1; j < lessons.size(); j++) {
                    checkPair(ctx, a, lessons.get(j), out);
                }
                if (!whole) {
                    for (int j = 0; j < i; j++) {
                        LessonView b = lessons.get(j);
                        if (!affectedLessonIds.contains(b.id())) {
                            checkPair(ctx, a, b, out);
                        }
                    }
                }
            }
        }
        checkAggregates(ctx, lessons, whole ? null : touched(lessons, ctx, affectedLessonIds), out);
        return out;
    }

    /** One lesson-scoped conflict, added only when the matched requirement is hard. */
    private static void addIfHard(
            List<ConstraintViolation> out, String code, String message, Long lessonId, Control control) {
        if (control != null && control.hard()) {
            out.add(new ConstraintViolation(code, message, lessonId, true));
        }
    }

    // ------------------------------------------------------------------ per lesson

    private static void checkLesson(
            ConstraintContext ctx, LessonView lesson, List<ConstraintViolation> out) {
        if (lesson.periodId() == null) {
            return;
        }
        PeriodView period = ctx.periods().get(lesson.periodId());
        if (period == null) {
            out.add(new ConstraintViolation("PERIOD", "所选课节不存在", lesson.id(), true));
            return;
        }
        if (ctx.settings().classUnavailable(lesson.classId(), period.dayOfWeek(), period.periodNo())) {
            out.add(new ConstraintViolation(ConstraintType.CLASS_UNAVAILABLE.name(),
                    className(ctx, lesson.classId()) + " 的 " + periodLabel(period) + " 是不上课时段",
                    lesson.id(), true));
        }
        CourseView course = lesson.courseId() == null ? null : ctx.courses().get(lesson.courseId());
        String courseName = course == null ? "课程" : course.name();
        ConstraintSettings settings = ctx.settings();

        Control unavailable = settings.match(ConstraintType.TEACHER_UNAVAILABLE,
                entry -> ConstraintEntryMatcher.teacherSlot(
                        entry, lesson.teacherId(), period.dayOfWeek(), period.periodNo()));
        addIfHard(out, "TEACHER_UNAVAILABLE",
                teacherName(ctx, lesson.teacherId()) + " 在 " + periodLabel(period) + " 不排课",
                lesson.id(), unavailable);

        Control courseUnavailable = settings.match(ConstraintType.COURSE_UNAVAILABLE,
                entry -> ConstraintEntryMatcher.courseSlot(
                        entry, lesson.courseId(), lesson.classId(), gradeIdOf(ctx, lesson.classId()),
                        period.dayOfWeek(), period.periodNo()));
        addIfHard(out, "COURSE_UNAVAILABLE",
                courseName + " 在 " + periodLabel(period) + " 不排课", lesson.id(), courseUnavailable);
    }

    // ------------------------------------------------------------------ pairs

    private static void checkPair(
            ConstraintContext ctx, LessonView a, LessonView b, List<ConstraintViolation> out) {
        if (a.periodId() == null || b.periodId() == null) {
            return;
        }
        PeriodView periodA = ctx.periods().get(a.periodId());
        PeriodView periodB = ctx.periods().get(b.periodId());
        if (periodA == null || periodB == null || !a.periodId().equals(b.periodId())) {
            return;
        }
        ConstraintSettings settings = ctx.settings();
        Control teacherConflict = settings.control(ConstraintType.TEACHER_CONFLICT);
        if (teacherConflict != null && teacherConflict.hard()
                && Objects.equals(a.teacherId(), b.teacherId())) {
            out.add(new ConstraintViolation("TEACHER_CONFLICT",
                    teacherName(ctx, a.teacherId()) + " 此时在 " + className(ctx, b.classId())
                            + " 有 " + courseName(ctx, b.courseId()) + "课（" + periodLabel(periodA) + "）",
                    a.id(), true, ConstraintViolation.pairKey("TEACHER_CONFLICT", a.id(), b.id())));
        }
        Control classConflict = settings.control(ConstraintType.CLASS_CONFLICT);
        if (classConflict != null && classConflict.hard()
                && Objects.equals(a.classId(), b.classId())) {
            out.add(new ConstraintViolation("CLASS_CONFLICT",
                    className(ctx, a.classId()) + " 在 " + periodLabel(periodA)
                            + " 已排 " + courseName(ctx, b.courseId()),
                    a.id(), true, ConstraintViolation.pairKey("CLASS_CONFLICT", a.id(), b.id())));
        }
    }

    private static void bucketedPairs(
            ConstraintContext ctx, List<LessonView> lessons, List<ConstraintViolation> out) {
        Map<Long, List<LessonView>> byPeriod = new HashMap<>();
        for (LessonView lesson : lessons) {
            if (lesson.periodId() == null || !ctx.periods().containsKey(lesson.periodId())) {
                continue;
            }
            byPeriod.computeIfAbsent(lesson.periodId(), key -> new ArrayList<>()).add(lesson);
        }
        for (List<LessonView> bucket : byPeriod.values()) {
            for (int i = 0; i < bucket.size(); i++) {
                for (int j = i + 1; j < bucket.size(); j++) {
                    checkPair(ctx, bucket.get(i), bucket.get(j), out);
                }
            }
        }
    }

    // ------------------------------------------------------------------ aggregates

    /**
     * The facts a local change touches. A rule that counts per day, per course or per
     * teacher must answer only for the buckets the change is part of; otherwise a move
     * in one class would report a conflict that already existed elsewhere.
     */
    private record Touched(Set<Long> lessons, Set<String> teacherDay, Set<String> classDay,
                           Set<String> classCourseDay, Set<String> teacherPeriods,
                           Set<Long> teachers, Set<String> teacherHalfDay) {

        boolean any() {
            return !lessons.isEmpty();
        }
    }

    private static Touched touched(
            List<LessonView> lessons, ConstraintContext ctx, Set<Long> affectedLessonIds) {
        Set<String> teacherDay = new HashSet<>();
        Set<String> classDay = new HashSet<>();
        Set<String> classCourseDay = new HashSet<>();
        Set<String> teacherPeriods = new HashSet<>();
        Set<Long> teachers = new HashSet<>();
        Set<String> teacherHalfDay = new HashSet<>();
        for (LessonView lesson : lessons) {
            if (!affectedLessonIds.contains(lesson.id())) {
                continue;
            }
            PeriodView period = periodOf(ctx, lesson);
            if (period == null) {
                continue;
            }
            teacherDay.add(lessonKey(lesson.teacherId(), period.dayOfWeek()));
            classDay.add(lessonKey(lesson.classId(), period.dayOfWeek()));
            classCourseDay.add(lessonKey(lesson.classId(), lesson.courseId(), period.dayOfWeek()));
            teacherPeriods.add(lessonKey(lesson.teacherId(), period.dayOfWeek()));
            if (lesson.teacherId() != null) {
                teachers.add(lesson.teacherId());
            }
            teacherHalfDay.add(teacherHalfDayKey(lesson.teacherId(), period));
        }
        return new Touched(new HashSet<>(affectedLessonIds), teacherDay, classDay,
                classCourseDay, teacherPeriods, teachers, teacherHalfDay);
    }

    private static void checkAggregates(
            ConstraintContext ctx, List<LessonView> lessons, Touched touched,
            List<ConstraintViolation> out) {
        ConstraintSettings s = ctx.settings();

        Map<String, List<LessonView>> teacherDay = new HashMap<>();
        Map<String, List<LessonView>> classDay = new HashMap<>();
        Map<String, List<LessonView>> classCourseDay = new HashMap<>();
        Map<String, List<LessonView>> teacherPeriods = new HashMap<>();
        for (LessonView lesson : lessons) {
            PeriodView period = periodOf(ctx, lesson);
            if (period == null) {
                continue;
            }
            teacherDay.computeIfAbsent(
                    lessonKey(lesson.teacherId(), period.dayOfWeek()), key -> new ArrayList<>())
                    .add(lesson);
            classDay.computeIfAbsent(
                    lessonKey(lesson.classId(), period.dayOfWeek()), key -> new ArrayList<>())
                    .add(lesson);
            classCourseDay.computeIfAbsent(
                    lessonKey(lesson.classId(), lesson.courseId(), period.dayOfWeek()),
                    key -> new ArrayList<>()).add(lesson);
            teacherPeriods.computeIfAbsent(
                    lessonKey(lesson.teacherId(), period.dayOfWeek()), key -> new ArrayList<>())
                    .add(lesson);
        }

        checkThreshold(ctx, s, ConstraintType.TEACHER_MAX_PER_DAY, teacherDay, touched,
                (key, count) -> {
                    Long teacherId = objectIdOf(key);
                    Integer limit = s.limitOrNull(ConstraintType.TEACHER_MAX_PER_DAY, teacherId);
                    return limit != null && count > limit
                            ? new ThresholdMessage("TEACHER_MAX_PER_DAY",
                            teacherName(ctx, teacherId) + " 单日排了 " + count + " 节，超过上限 " + limit)
                            : null;
                }, out);
        checkThreshold(ctx, s, ConstraintType.CLASS_MAX_PER_DAY, classDay, touched,
                (key, count) -> {
                    Long classId = objectIdOf(key);
                    Integer limit = s.limitOrNull(ConstraintType.CLASS_MAX_PER_DAY, classId);
                    return limit != null && count > limit
                            ? new ThresholdMessage("CLASS_MAX_PER_DAY",
                            className(ctx, classId) + " 单日排了 " + count + " 节，超过上限 " + limit)
                            : null;
                }, out);
        checkThreshold(ctx, s, ConstraintType.COURSE_MAX_PER_DAY, classCourseDay, touched,
                (key, count) -> {
                    Long classId = objectIdOf(key);
                    Long courseId = courseIdOf(key);
                    Integer limit = s.courseLimitOrNull(courseId, classId, gradeIdOf(ctx, classId));
                    return limit != null && count > limit
                            ? new ThresholdMessage("COURSE_MAX_PER_DAY",
                            className(ctx, classId) + " 的 " + courseName(ctx, courseId)
                                    + " 单日排了 " + count + " 节，超过上限 " + limit)
                            : null;
                }, out);

        for (LessonView lesson : lessons) {
            PeriodView period = periodOf(ctx, lesson);
            if (period == null) {
                continue;
            }
            boolean relevant = touched == null || touched.lessons().contains(lesson.id());
            CourseView course = lesson.courseId() == null ? null : ctx.courses().get(lesson.courseId());

            if (relevant && isLastOfDay(period, ctx)) {
                addIfHard(out, "PE_LAST_PERIOD_AVOID",
                        "体育被排在当天最后一节", lesson.id(),
                        sportMatch(s, ConstraintType.PE_LAST_PERIOD_AVOID, lesson, course));
            }
            if (relevant && lesson.courseId() != null) {
                addIfHard(out, "MAIN_SUBJECT_MORNING",
                        courseName(ctx, lesson.courseId()) + " 没有排在上午", lesson.id(),
                        morningMissMatch(s, ctx, lesson, period));
            }
            if (relevant) {
                addIfHard(out, "TEACHER_PREFERRED_SLOT",
                        teacherName(ctx, lesson.teacherId()) + " 的课不在偏好时段", lesson.id(),
                        preferredMiss(s, lesson.teacherId(), period));
                addIfHard(out, "TEACHER_NO_FIRST_PERIOD",
                        teacherName(ctx, lesson.teacherId()) + " 被排在第一节", lesson.id(),
                        isFirstOfDay(period, ctx)
                                ? teacherMatch(s, ConstraintType.TEACHER_NO_FIRST_PERIOD, lesson.teacherId())
                                : null);
                addIfHard(out, "TEACHER_DAY_OFF",
                        teacherName(ctx, lesson.teacherId()) + " 的无课日被排了课", lesson.id(),
                        teacherDayMatch(s, lesson.teacherId(), period.dayOfWeek()));
            }
        }

        // Same course once per day: one violation per (class, course, day) fact, not one
        // per pair, so a third lesson at the same day cannot count the same fact twice.
        for (Map.Entry<String, List<LessonView>> entry : classCourseDay.entrySet()) {
            if (touched != null && !touched.classCourseDay().contains(entry.getKey())) {
                continue;
            }
            String key = entry.getKey();
            List<LessonView> rows = entry.getValue();
            Long courseId = courseIdOf(key);
            if (rows.size() < 2) {
                continue;
            }
            Control control = courseLooseMatch(s, ConstraintType.SAME_COURSE_ONCE_PER_DAY, courseId);
            if (control == null || !control.hard()) {
                continue;
            }
            List<String> labels = rows.stream()
                    .map(lesson -> periodLabel(ctx.periods().get(lesson.periodId())))
                    .distinct()
                    .toList();
            out.add(new ConstraintViolation("SAME_COURSE_PER_DAY",
                    className(ctx, objectIdOf(key)) + " 的 " + courseName(ctx, courseId)
                            + " 一天最多排一节（" + String.join(" / ", labels) + "）",
                    null, true, "SAME_COURSE_PER_DAY|" + key, rows.size()));
        }

        for (Map.Entry<String, List<LessonView>> entry : classCourseDay.entrySet()) {
            if (touched != null && !touched.classCourseDay().contains(entry.getKey())) {
                continue;
            }
            Long courseId = courseIdOf(entry.getKey());
            Control control = courseLooseMatch(s, ConstraintType.COURSE_SPREAD, courseId);
            if (control != null && control.hard() && entry.getValue().size() > 1) {
                out.add(new ConstraintViolation("COURSE_SPREAD",
                        "同一课程没有分散到不同天（当天 " + entry.getValue().size() + " 节）",
                        null, true, "COURSE_SPREAD|" + entry.getKey(), entry.getValue().size()));
            }
        }

        checkConsecutive(ctx, s, classCourseDay, touched, out);
        checkClassGap(ctx, s, classDay, touched, out);
        checkTeacherMaxConsecutive(ctx, s, teacherPeriods, touched, out);
        if (ctx.singleDayOfWeek() == null) {
            // These are weekly counts; a one-day substitution context would count the
            // whole week's available halves against one day of lessons.
            checkTeacherFreeTime(ctx, s, lessons, touched, out);
        }
        checkTeacherHalfDayConsecutive(ctx, s, lessons, touched, out);
        checkCourseFixedSlots(ctx, lessons, touched, out);
    }

    private record ThresholdMessage(String code, String message) {}

    private interface ThresholdFact {
        ThresholdMessage message(String key, int count);
    }

    /**
     * One threshold rule over one bucket map. The limit and the control both come from
     * the single selected scope (exception replaces global), so an object exception
     * never inherits the global's hardness on top of its own value.
     */
    private static void checkThreshold(
            ConstraintContext ctx, ConstraintSettings s, ConstraintType type,
            Map<String, List<LessonView>> buckets, Touched touched, ThresholdFact fact,
            List<ConstraintViolation> out) {
        Set<String> relevant = switch (type) {
            case TEACHER_MAX_PER_DAY, TEACHER_MAX_CONSECUTIVE -> touched == null ? null : touched.teacherDay();
            case CLASS_MAX_PER_DAY -> touched == null ? null : touched.classDay();
            case COURSE_MAX_PER_DAY -> touched == null ? null : touched.classCourseDay();
            default -> null;
        };
        for (Map.Entry<String, List<LessonView>> entry : buckets.entrySet()) {
            if (relevant != null && !relevant.contains(entry.getKey())) {
                continue;
            }
            int count = entry.getValue().size();
            Control control = thresholdControl(ctx, s, type, objectIdOf(entry.getKey()), entry.getKey());
            if (control == null || !control.hard()) {
                continue;
            }
            ThresholdMessage message = fact.message(entry.getKey(), count);
            if (message != null) {
                out.add(new ConstraintViolation(
                        message.code(), message.message(), null, true,
                        type.name() + "|" + entry.getKey(), count));
            }
        }
    }

    /** The control of the threshold selected for this counting bucket's object. */
    private static Control thresholdControl(
            ConstraintContext ctx, ConstraintSettings s, ConstraintType type, Long objectId, String key) {
        if (type == ConstraintType.COURSE_MAX_PER_DAY) {
            return s.courseThresholdControl(courseIdOf(key), objectId, gradeIdOf(ctx, objectId));
        }
        return s.thresholdControl(type, objectId);
    }

    private static void checkConsecutive(
            ConstraintContext ctx, ConstraintSettings s, Map<String, List<LessonView>> classCourseDay,
            Touched touched, List<ConstraintViolation> out) {
        for (Map.Entry<String, List<LessonView>> entry : classCourseDay.entrySet()) {
            if (touched != null && !touched.classCourseDay().contains(entry.getKey())) {
                continue;
            }
            Long courseId = courseIdOf(entry.getKey());
            Integer min = s.courseScalar(ConstraintType.CONSECUTIVE_LESSONS, courseId, "minConsecutive");
            if (min == null) {
                continue;
            }
            Control control = courseStrictMatch(s, ConstraintType.CONSECUTIVE_LESSONS, courseId);
            if (control == null || !control.hard()) {
                continue;
            }
            List<Integer> periodNos = entry.getValue().stream()
                    .map(lesson -> ctx.periods().get(lesson.periodId()).periodNo())
                    .sorted()
                    .toList();
            for (int i = 1; i < periodNos.size(); i++) {
                if (periodNos.get(i) - periodNos.get(i - 1) > 1) {
                    out.add(new ConstraintViolation("CONSECUTIVE_LESSONS",
                            "连堂课没有安排在相邻节次", null, true,
                            "CONSECUTIVE_LESSONS|" + entry.getKey()));
                }
            }
        }
    }

    private static void checkClassGap(
            ConstraintContext ctx, ConstraintSettings s, Map<String, List<LessonView>> classDay,
            Touched touched, List<ConstraintViolation> out) {
        Control control = s.control(ConstraintType.CLASS_GAP_MINIMIZED);
        if (control == null || !control.hard()) {
            return;
        }
        for (Map.Entry<String, List<LessonView>> entry : classDay.entrySet()) {
            if (touched != null && !touched.classDay().contains(entry.getKey())) {
                continue;
            }
            int gaps = internalGapCount(ctx, entry.getValue());
            if (gaps > 0) {
                out.add(new ConstraintViolation("CLASS_GAP_MINIMIZED",
                        className(ctx, objectIdOf(entry.getKey())) + " 的课表存在空堂", null, true,
                        "CLASS_GAP_MINIMIZED|" + entry.getKey(), gaps));
            }
        }
    }

    /**
     * 票03：某班某天真实存在、且未被课程占用的内部空位数。只数首末课程之间真实
     * 存在的 {@link PeriodView}，因此节次编号跨度不会凭空造出不存在的作息，当天
     * 边缘（首末之外）的空位也不计入。求解器、硬校验与软扣分共用这一含义。
     */
    private static int internalGapCount(ConstraintContext ctx, List<LessonView> classDayRows) {
        Set<Integer> used = new LinkedHashSet<>();
        int dayOfWeek = -1;
        for (LessonView lesson : classDayRows) {
            PeriodView period = periodOf(ctx, lesson);
            if (period == null) {
                continue;
            }
            dayOfWeek = period.dayOfWeek();
            used.add(period.periodNo());
        }
        if (used.isEmpty()) {
            return 0;
        }
        int first = used.stream().mapToInt(Integer::intValue).min().orElse(0);
        int last = used.stream().mapToInt(Integer::intValue).max().orElse(0);
        int gaps = 0;
        for (PeriodView period : ctx.periods().values()) {
            if (period.dayOfWeek() == dayOfWeek
                    && period.periodNo() > first && period.periodNo() < last
                    && !used.contains(period.periodNo())
                    && !ctx.settings().classUnavailable(classDayRows.get(0).classId(),
                            period.dayOfWeek(), period.periodNo())) {
                gaps++;
            }
        }
        return gaps;
    }

    private static void checkTeacherMaxConsecutive(
            ConstraintContext ctx, ConstraintSettings s, Map<String, List<LessonView>> teacherPeriods,
            Touched touched, List<ConstraintViolation> out) {
        for (Map.Entry<String, List<LessonView>> entry : teacherPeriods.entrySet()) {
            if (touched != null && !touched.teacherPeriods().contains(entry.getKey())) {
                continue;
            }
            Long teacherId = objectIdOf(entry.getKey());
            Integer max = s.limitOrNull(ConstraintType.TEACHER_MAX_CONSECUTIVE, teacherId);
            Control control = s.thresholdControl(ConstraintType.TEACHER_MAX_CONSECUTIVE, teacherId);
            if (max == null || control == null || !control.hard()) {
                continue;
            }
            List<Integer> periodNos = entry.getValue().stream()
                    .map(lesson -> ctx.periods().get(lesson.periodId()).periodNo())
                    .distinct()
                    .sorted()
                    .toList();
            int run = 1;
            for (int i = 1; i <= periodNos.size(); i++) {
                if (i < periodNos.size() && periodNos.get(i) - periodNos.get(i - 1) == 1) {
                    run++;
                } else {
                    if (run > max) {
                        out.add(new ConstraintViolation("TEACHER_MAX_CONSECUTIVE",
                                "教师连续上课 " + run + " 节，超过上限 " + max, null, true,
                                "TEACHER_MAX_CONSECUTIVE|" + entry.getKey(), run));
                    }
                    run = 1;
                }
            }
        }
    }

    /**
     * At least N free half-days (or N whole days) per teacher. A unit counts as free only
     * when no lesson occupies it, and only units that exist in this semester's timetable
     * are counted. {@code touched} narrows the report to teachers whose lessons changed;
     * their whole week is still recomputed, because moving one lesson changes the count.
     */
    private static void checkTeacherFreeTime(
            ConstraintContext ctx, ConstraintSettings s, List<LessonView> lessons,
            Touched touched, List<ConstraintViolation> out) {
        if (s.requirements(ConstraintType.TEACHER_FREE_HALF_DAYS).isEmpty()
                && s.requirements(ConstraintType.TEACHER_FREE_FULL_DAYS).isEmpty()) {
            return;
        }
        Map<Long, Set<String>> busyHalves = new HashMap<>();
        Map<Long, Set<Integer>> busyDays = new HashMap<>();
        for (LessonView lesson : lessons) {
            PeriodView period = periodOf(ctx, lesson);
            if (period == null || lesson.teacherId() == null) {
                continue;
            }
            busyHalves.computeIfAbsent(lesson.teacherId(), key -> new HashSet<>())
                    .add(halfDayKey(period));
            busyDays.computeIfAbsent(lesson.teacherId(), key -> new HashSet<>())
                    .add(period.dayOfWeek());
        }
        int totalHalfDays = (int) ctx.periods().values().stream()
                .map(ConstraintChecker::halfDayKey).distinct().count();
        int totalDays = (int) ctx.periods().values().stream()
                .mapToInt(PeriodView::dayOfWeek).distinct().count();
        if (totalHalfDays <= 0 || totalDays <= 0) {
            return;
        }
        Set<Long> teacherIds = new LinkedHashSet<>(busyHalves.keySet());
        if (touched == null) {
            // A teacher with no lesson still has every half free; include the reference
            // list so an impossible minimum after a timetable change is still reported.
            teacherIds.addAll(ctx.teachers().keySet());
        }
        for (Long teacherId : teacherIds) {
            if (touched != null && !touched.teachers().contains(teacherId)) {
                continue;
            }
            addFreeTimeViolation(s, teacherId, ConstraintType.TEACHER_FREE_HALF_DAYS,
                    "minFreeHalfDays", totalHalfDays - busyHalves.getOrDefault(teacherId, Set.of()).size(),
                    totalHalfDays, "个半天无课", ctx, out);
            addFreeTimeViolation(s, teacherId, ConstraintType.TEACHER_FREE_FULL_DAYS,
                    "minFreeFullDays", totalDays - busyDays.getOrDefault(teacherId, Set.of()).size(),
                    totalDays, "天完整无课", ctx, out);
        }
    }

    private static void addFreeTimeViolation(
            ConstraintSettings s, Long teacherId, ConstraintType type, String valueField,
            int freeUnits, int totalUnits, String unitLabel,
            ConstraintContext ctx, List<ConstraintViolation> out) {
        ConstraintSettings.Minimum min = s.minimumFor(type, teacherId, valueField);
        if (min == null || !min.control().hard() || min.value() <= 0) {
            return;
        }
        if (freeUnits >= min.value()) {
            return;
        }
        out.add(new ConstraintViolation(type.name(),
                teacherName(ctx, teacherId) + " 每周只有 " + Math.max(0, freeUnits) + " " + unitLabel
                        + "，少于要求的 " + min.value() + "（本学期共 " + totalUnits + "）",
                null, true, type.name() + "|" + teacherId, min.value() - Math.max(0, freeUnits)));
    }

    /**
     * Every existing period between a teacher's first and last lesson in one half-day is
     * a gap. Lessons of different classes are treated the same: the rule is about the
     * teacher's own half-day shape, not about one class's timetable.
     */
    private static void checkTeacherHalfDayConsecutive(
            ConstraintContext ctx, ConstraintSettings s, List<LessonView> lessons,
            Touched touched, List<ConstraintViolation> out) {
        Map<String, List<LessonView>> buckets = new HashMap<>();
        for (LessonView lesson : lessons) {
            PeriodView period = periodOf(ctx, lesson);
            if (period == null || lesson.teacherId() == null) {
                continue;
            }
            buckets.computeIfAbsent(teacherHalfDayKey(lesson.teacherId(), period),
                    key -> new ArrayList<>()).add(lesson);
        }
        for (Map.Entry<String, List<LessonView>> entry : buckets.entrySet()) {
            if (touched != null && !touched.teacherHalfDay().contains(entry.getKey())) {
                continue;
            }
            Long teacherId = objectIdOf(entry.getKey());
            Control control = s.match(ConstraintType.TEACHER_HALF_DAY_CONSECUTIVE,
                    candidate -> ConstraintEntryMatcher.teacherOrAll(candidate, teacherId));
            if (control == null || !control.hard()) {
                continue;
            }
            int gaps = teacherHalfDayGaps(ctx, entry.getValue());
            if (gaps <= 0) {
                continue;
            }
            PeriodView period = periodOf(ctx, entry.getValue().get(0));
            out.add(new ConstraintViolation("TEACHER_HALF_DAY_CONSECUTIVE",
                    teacherName(ctx, teacherId) + " 的 " + halfDayLabel(period)
                            + "有 " + gaps + " 个空节，没有连堂",
                    null, true, "TEACHER_HALF_DAY_CONSECUTIVE|" + entry.getKey(), gaps));
        }
    }

    private static int teacherHalfDayGaps(ConstraintContext ctx, List<LessonView> rows) {
        PeriodView first = periodOf(ctx, rows.get(0));
        if (first == null) {
            return 0;
        }
        Set<Integer> used = new LinkedHashSet<>();
        for (LessonView lesson : rows) {
            PeriodView period = periodOf(ctx, lesson);
            if (period != null) {
                used.add(period.periodNo());
            }
        }
        List<Integer> existing = ctx.periods().values().stream()
                .filter(period -> period.dayOfWeek() == first.dayOfWeek()
                        && period.morning() == first.morning())
                .map(PeriodView::periodNo)
                .toList();
        return internalGapCount(used, existing);
    }

    private static int internalGapCount(Set<Integer> used, List<Integer> existing) {
        if (used.isEmpty()) {
            return 0;
        }
        int first = used.stream().mapToInt(Integer::intValue).min().orElse(0);
        int last = used.stream().mapToInt(Integer::intValue).max().orElse(0);
        int gaps = 0;
        for (Integer periodNo : existing) {
            if (periodNo > first && periodNo < last && !used.contains(periodNo)) {
                gaps++;
            }
        }
        return gaps;
    }

    private static String halfDayKey(PeriodView period) {
        return lessonKey(period.dayOfWeek(), period.morning() ? "AM" : "PM");
    }

    private static String teacherHalfDayKey(Long teacherId, PeriodView period) {
        return lessonKey(teacherId, period.dayOfWeek(), period.morning() ? "AM" : "PM");
    }

    // ---------------------------------------------------------------- soft score
    /**
     * Independent soft-constraint score. Every enabled soft requirement contributes its
     * own weight per violation fact; overlapping requirements for one fact are resolved
     * to the highest weight once (ticket-14 spec: 全软取最高重要程度).
     */
    public static int softPenalty(ConstraintContext ctx, List<LessonView> lessons) {
        ConstraintSettings settings = ctx.settings();
        int total = 0;

        Map<String, List<LessonView>> teacherDay = new HashMap<>();
        Map<String, List<LessonView>> classDay = new HashMap<>();
        Map<String, List<LessonView>> classCourseDay = new HashMap<>();
        for (LessonView lesson : lessons) {
            PeriodView period = periodOf(ctx, lesson);
            if (period == null) {
                continue;
            }
            teacherDay.computeIfAbsent(
                    lessonKey(lesson.teacherId(), period.dayOfWeek()), key -> new ArrayList<>())
                    .add(lesson);
            classDay.computeIfAbsent(
                    lessonKey(lesson.classId(), period.dayOfWeek()), key -> new ArrayList<>())
                    .add(lesson);
            classCourseDay.computeIfAbsent(
                    lessonKey(lesson.classId(), lesson.courseId(), period.dayOfWeek()),
                    key -> new ArrayList<>()).add(lesson);
        }

        total += softThreshold(settings, ConstraintType.TEACHER_MAX_PER_DAY, teacherDay, ConstraintChecker::objectIdOf);
        total += softThreshold(settings, ConstraintType.CLASS_MAX_PER_DAY, classDay, ConstraintChecker::objectIdOf);
        total += softCourseThreshold(ctx, settings, classCourseDay);
        total += softConflicts(ctx, lessons, settings);

        for (LessonView lesson : lessons) {
            PeriodView period = periodOf(ctx, lesson);
            if (period == null) {
                continue;
            }
            CourseView course = lesson.courseId() == null ? null : ctx.courses().get(lesson.courseId());
            total += softHit(settings.match(ConstraintType.TEACHER_UNAVAILABLE,
                            entry -> ConstraintEntryMatcher.teacherSlot(
                                    entry, lesson.teacherId(),
                                    period.dayOfWeek(), period.periodNo())),
                    true);
            total += softHit(settings.match(ConstraintType.COURSE_UNAVAILABLE,
                            entry -> ConstraintEntryMatcher.courseSlot(
                                    entry, lesson.courseId(), lesson.classId(),
                                    gradeIdOf(ctx, lesson.classId()),
                                    period.dayOfWeek(), period.periodNo())),
                    true);
            total += softHit(sportMatch(settings, ConstraintType.PE_LAST_PERIOD_AVOID, lesson, course),
                    isLastOfDay(period, ctx));
            if (lesson.courseId() != null) {
                total += softHit(morningMissMatch(settings, ctx, lesson, period), true);
            }
            total += softHit(preferredMiss(settings, lesson.teacherId(), period), true);
            total += softHit(teacherMatch(
                            settings, ConstraintType.TEACHER_NO_FIRST_PERIOD, lesson.teacherId()),
                    isFirstOfDay(period, ctx));
            total += softHit(teacherDayMatch(settings, lesson.teacherId(), period.dayOfWeek()), true);
        }

        for (Map.Entry<String, List<LessonView>> entry : classCourseDay.entrySet()) {
            Long courseId = courseIdOf(entry.getKey());
            List<LessonView> rows = entry.getValue();
            Control spread = courseLooseMatch(settings, ConstraintType.COURSE_SPREAD, courseId);
            if (spread != null && !spread.hard() && rows.size() > 1) {
                total += spread.weight() * (rows.size() - 1);
            }
            Control once = courseLooseMatch(settings, ConstraintType.SAME_COURSE_ONCE_PER_DAY, courseId);
            if (once != null && !once.hard() && rows.size() > 1) {
                total += once.weight() * (rows.size() - 1);
            }
            Integer min = settings.courseScalar(
                    ConstraintType.CONSECUTIVE_LESSONS, courseId, "minConsecutive");
            if (settings.defaultSpread()
                    && courseId != null
                    && spread == null
                    && once == null
                    && min == null
                    && rows.size() > 1) {
                total += ConstraintType.COURSE_SPREAD.getDefaultWeight() * (rows.size() - 1);
            }
            Control consecutive = courseStrictMatch(
                    settings, ConstraintType.CONSECUTIVE_LESSONS, courseId);
            if (min != null && consecutive != null && !consecutive.hard()) {
                List<Integer> periodNos = rows.stream()
                        .map(lesson -> ctx.periods().get(lesson.periodId()).periodNo())
                        .sorted()
                        .toList();
                for (int i = 1; i < periodNos.size(); i++) {
                    if (periodNos.get(i) - periodNos.get(i - 1) > 1) {
                        total += consecutive.weight();
                    }
                }
            }
        }

        Control gap = settings.control(ConstraintType.CLASS_GAP_MINIMIZED);
        if (gap != null && !gap.hard()) {
            for (List<LessonView> rows : classDay.values()) {
                total += gap.weight() * internalGapCount(ctx, rows);
            }
        }

        if (ctx.singleDayOfWeek() == null) {
            total += teacherFreeTimeSoft(ctx, settings, lessons);
        }
        Map<String, List<LessonView>> teacherHalfDay = new HashMap<>();
        for (LessonView lesson : lessons) {
            PeriodView period = periodOf(ctx, lesson);
            if (period == null || lesson.teacherId() == null) {
                continue;
            }
            teacherHalfDay.computeIfAbsent(teacherHalfDayKey(lesson.teacherId(), period),
                    key -> new ArrayList<>()).add(lesson);
        }
        for (Map.Entry<String, List<LessonView>> entry : teacherHalfDay.entrySet()) {
            Long teacherId = objectIdOf(entry.getKey());
            Control control = settings.match(ConstraintType.TEACHER_HALF_DAY_CONSECUTIVE,
                    candidate -> ConstraintEntryMatcher.teacherOrAll(candidate, teacherId));
            if (control != null && !control.hard()) {
                total += control.weight() * teacherHalfDayGaps(ctx, entry.getValue());
            }
        }
        if (settings.defaultSpread()) {
            for (List<LessonView> rows : classDay.values()) {
                int count = rows.size();
                if (count > 1) {
                    total += count * (count - 1) / 2;
                }
            }
        }

        Map<String, List<Integer>> teacherPeriods = new HashMap<>();
        for (LessonView lesson : lessons) {
            PeriodView period = periodOf(ctx, lesson);
            if (period != null) {
                teacherPeriods.computeIfAbsent(
                        lessonKey(lesson.teacherId(), period.dayOfWeek()),
                        key -> new ArrayList<>()).add(period.periodNo());
            }
        }
        for (Map.Entry<String, List<Integer>> entry : teacherPeriods.entrySet()) {
            Long teacherId = objectIdOf(entry.getKey());
            Integer max = settings.limitOrNull(ConstraintType.TEACHER_MAX_CONSECUTIVE, teacherId);
            Control control = settings.thresholdControl(
                    ConstraintType.TEACHER_MAX_CONSECUTIVE, teacherId);
            if (max == null || control == null || control.hard()) {
                continue;
            }
            List<Integer> periodNos = entry.getValue().stream().sorted().toList();
            int run = 1;
            for (int i = 1; i <= periodNos.size(); i++) {
                if (i < periodNos.size() && periodNos.get(i) - periodNos.get(i - 1) == 1) {
                    run++;
                } else {
                    total += control.weight() * Math.max(0, run - max);
                    run = 1;
                }
            }
        }
        total += softCourseFixedSlots(ctx, lessons);
        return total;
    }

    private static int softHit(Control control, boolean fact) {
        return fact && control != null && !control.hard() ? control.weight() : 0;
    }

    /** Soft cost of a lower bound that is not met; zero when the teacher has enough free units. */
    private static int softFreeTime(
            ConstraintSettings settings, Long teacherId, ConstraintType type,
            String valueField, int freeUnits) {
        ConstraintSettings.Minimum min = settings.minimumFor(type, teacherId, valueField);
        if (min == null || min.control().hard()) {
            return 0;
        }
        int free = Math.max(0, freeUnits);
        return min.control().weight() * Math.max(0, min.value() - free);
    }

    /**
     * Weekly free-time soft cost for one lesson set. Kept separate from
     * {@link #softPenalty} so the substitution planner can evaluate a whole week while
     * its day-level pass skips these weekly counts.
     */
    private static int teacherFreeTimeSoft(
            ConstraintContext ctx, ConstraintSettings settings, List<LessonView> lessons) {
        if (settings.requirements(ConstraintType.TEACHER_FREE_HALF_DAYS).isEmpty()
                && settings.requirements(ConstraintType.TEACHER_FREE_FULL_DAYS).isEmpty()) {
            return 0;
        }
        Map<Long, Set<String>> busyHalves = new HashMap<>();
        Map<Long, Set<Integer>> busyDays = new HashMap<>();
        for (LessonView lesson : lessons) {
            PeriodView period = periodOf(ctx, lesson);
            if (period == null || lesson.teacherId() == null) {
                continue;
            }
            busyHalves.computeIfAbsent(lesson.teacherId(), key -> new HashSet<>())
                    .add(halfDayKey(period));
            busyDays.computeIfAbsent(lesson.teacherId(), key -> new HashSet<>())
                    .add(period.dayOfWeek());
        }
        int totalHalfDays = (int) ctx.periods().values().stream()
                .map(ConstraintChecker::halfDayKey).distinct().count();
        int totalDays = (int) ctx.periods().values().stream()
                .mapToInt(PeriodView::dayOfWeek).distinct().count();
        if (totalHalfDays <= 0 || totalDays <= 0) {
            return 0;
        }
        int total = 0;
        Set<Long> teacherIds = new LinkedHashSet<>(busyHalves.keySet());
        teacherIds.addAll(ctx.teachers().keySet());
        for (Long teacherId : teacherIds) {
            total += softFreeTime(settings, teacherId, ConstraintType.TEACHER_FREE_HALF_DAYS,
                    "minFreeHalfDays",
                    totalHalfDays - busyHalves.getOrDefault(teacherId, Set.of()).size());
            total += softFreeTime(settings, teacherId, ConstraintType.TEACHER_FREE_FULL_DAYS,
                    "minFreeFullDays",
                    totalDays - busyDays.getOrDefault(teacherId, Set.of()).size());
        }
        return total;
    }

    /**
     * Soft side of the two structural conflicts. The solver already scores them via
     * the same type-level control; without this, a school that marks one of them soft
     * would get a zero penalty from the independent checker while the solver still
     * avoided it, and the two verdicts would disagree.
     */
    private static int softConflicts(
            ConstraintContext ctx, List<LessonView> lessons, ConstraintSettings settings) {
        Control teacher = settings.control(ConstraintType.TEACHER_CONFLICT);
        Control adminClass = settings.control(ConstraintType.CLASS_CONFLICT);
        boolean teacherSoft = teacher != null && !teacher.hard();
        boolean classSoft = adminClass != null && !adminClass.hard();
        if (!teacherSoft && !classSoft) {
            return 0;
        }
        Map<Long, List<LessonView>> byPeriod = new HashMap<>();
        for (LessonView lesson : lessons) {
            if (lesson.periodId() != null && ctx.periods().containsKey(lesson.periodId())) {
                byPeriod.computeIfAbsent(lesson.periodId(), key -> new ArrayList<>()).add(lesson);
            }
        }
        int total = 0;
        for (List<LessonView> bucket : byPeriod.values()) {
            for (int i = 0; i < bucket.size(); i++) {
                for (int j = i + 1; j < bucket.size(); j++) {
                    LessonView a = bucket.get(i);
                    LessonView b = bucket.get(j);
                    if (teacherSoft && Objects.equals(a.teacherId(), b.teacherId())) {
                        total += teacher.weight();
                    }
                    if (classSoft && Objects.equals(a.classId(), b.classId())) {
                        total += adminClass.weight();
                    }
                }
            }
        }
        return total;
    }

    private static int softThreshold(
            ConstraintSettings settings, ConstraintType type,
            Map<String, List<LessonView>> buckets,
            java.util.function.Function<String, Long> objectOfKey) {
        int total = 0;
        for (Map.Entry<String, List<LessonView>> entry : buckets.entrySet()) {
            Long objectId = objectOfKey.apply(entry.getKey());
            Integer limit = settings.limitOrNull(type, objectId);
            Control control = settings.thresholdControl(type, objectId);
            if (limit == null || control == null || control.hard()) {
                continue;
            }
            total += control.weight() * Math.max(0, entry.getValue().size() - limit);
        }
        return total;
    }

    private static int softCourseThreshold(
            ConstraintContext ctx, ConstraintSettings settings, Map<String, List<LessonView>> buckets) {
        int total = 0;
        for (Map.Entry<String, List<LessonView>> entry : buckets.entrySet()) {
            Long classId = objectIdOf(entry.getKey());
            Long courseId = courseIdOf(entry.getKey());
            Long gradeId = gradeIdOf(ctx, classId);
            Integer limit = settings.courseLimitOrNull(courseId, classId, gradeId);
            Control control = settings.courseThresholdControl(courseId, classId, gradeId);
            if (limit == null || control == null || control.hard()) {
                continue;
            }
            total += control.weight() * Math.max(0, entry.getValue().size() - limit);
        }
        return total;
    }

    // ------------------------------------------------------------------ matching

    private static Long gradeIdOf(ConstraintContext ctx, Long classId) {
        ClassView adminClass = classId == null ? null : ctx.classes().get(classId);
        return adminClass == null ? null : adminClass.gradeId();
    }

    private static Control morningMissMatch(
            ConstraintSettings settings, ConstraintContext ctx, LessonView lesson, PeriodView period) {
        Long gradeId = gradeIdOf(ctx, lesson.classId());
        return settings.match(ConstraintType.MAIN_SUBJECT_MORNING, entry -> {
            Integer before = ConstraintSettings.intValue(entry.get("beforePeriodNo"));
            return before != null
                    && period.periodNo() > before
                    && ConstraintEntryMatcher.courseScoped(
                            entry, lesson.courseId(), lesson.classId(), gradeId);
        });
    }

    /** The control of an entry-backed type whose target course is required (no "all"). */
    private static Control courseStrictMatch(
            ConstraintSettings settings, ConstraintType type, Long courseId) {
        return settings.match(type, entry -> ConstraintEntryMatcher.course(entry, courseId));
    }

    /** The control of an entry-backed type whose blank course means "every course". */
    private static Control courseLooseMatch(
            ConstraintSettings settings, ConstraintType type, Long courseId) {
        return settings.match(type, entry -> ConstraintEntryMatcher.courseOrAll(entry, courseId));
    }

    private static Control teacherMatch(
            ConstraintSettings settings, ConstraintType type, Long teacherId) {
        if (teacherId == null) {
            return null;
        }
        return settings.match(type, entry -> ConstraintEntryMatcher.teacher(entry, teacherId));
    }

    private static Control teacherDayMatch(
            ConstraintSettings settings, Long teacherId, int dayOfWeek) {
        if (teacherId == null) {
            return null;
        }
        return settings.match(ConstraintType.TEACHER_DAY_OFF,
                entry -> ConstraintEntryMatcher.dayOff(entry, teacherId, dayOfWeek));
    }

    private static Control sportMatch(
            ConstraintSettings settings, ConstraintType type, LessonView lesson, CourseView course) {
        return settings.match(type, entry -> ConstraintEntryMatcher.courseOrSport(
                entry, lesson.courseId(), isSportClass(course)));
    }

    /**
     * The preferred-slot rule is an optional set per teacher: every active slot of that
     * teacher is an alternative, so a hit on any one satisfies the whole set. Only when
     * none matches does the fact cost something — hard if any of that teacher's
     * requirements is hard, otherwise the highest soft weight. Returns null when the
     * teacher has no active preference at all (not judged) and when the slot matches.
     */
    private static Control preferredMiss(
            ConstraintSettings settings, Long teacherId, PeriodView period) {
        if (teacherId == null) {
            return null;
        }
        boolean has = false;
        boolean hard = false;
        boolean satisfied = false;
        int weight = -1;
        for (Requirement requirement : settings.requirements(ConstraintType.TEACHER_PREFERRED_SLOT)) {
            boolean owned = false;
            for (Map<String, Object> entry : requirement.entries()) {
                if (!Objects.equals(
                        ConstraintParams.teacherId(entry), teacherId)) {
                    continue;
                }
                owned = true;
                if (Objects.equals(ConstraintParams.dayOfWeek(entry), period.dayOfWeek())
                        && Objects.equals(
                        ConstraintParams.periodNo(entry), period.periodNo())) {
                    satisfied = true;
                }
            }
            if (!owned) {
                continue;
            }
            has = true;
            if (requirement.hard()) {
                hard = true;
            } else {
                weight = Math.max(weight, requirement.weight());
            }
        }
        if (!has || satisfied) {
            return null;
        }
        return hard ? new Control(true, 0) : new Control(false, weight);
    }

    private static PeriodView periodOf(ConstraintContext ctx, LessonView lesson) {
        return lesson.periodId() == null ? null : ctx.periods().get(lesson.periodId());
    }

    private static Long objectIdOf(String key) {
        int dash = key.indexOf('-');
        if (dash < 0) {
            return null;
        }
        try {
            return Long.parseLong(key.substring(0, dash));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Long courseIdOf(String key) {
        String[] parts = key.split("-");
        if (parts.length < 2) {
            return null;
        }
        try {
            return Long.parseLong(parts[1]);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static boolean isSportClass(CourseView course) {
        return course != null && course.name() != null && course.name().contains("体育");
    }

    private static boolean isLastOfDay(PeriodView period, ConstraintContext ctx) {
        return ctx.periods().values().stream()
                .filter(other -> other.dayOfWeek() == period.dayOfWeek())
                .mapToInt(PeriodView::periodNo)
                .max()
                .orElse(-1) == period.periodNo();
    }

    private static boolean isFirstOfDay(PeriodView period, ConstraintContext ctx) {
        return ctx.periods().values().stream()
                .filter(other -> other.dayOfWeek() == period.dayOfWeek())
                .mapToInt(PeriodView::periodNo)
                .min()
                .orElse(-1) == period.periodNo();
    }

    private static String lessonKey(Object... parts) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                builder.append('-');
            }
            builder.append(parts[i] == null ? "null" : parts[i]);
        }
        return builder.toString();
    }

    // ------------------------------------------------------------------ labels

    private static String teacherName(ConstraintContext ctx, Long id) {
        TeacherView teacher = id == null ? null : ctx.teachers().get(id);
        return teacher == null ? "该教师" : teacher.name();
    }

    private static String className(ConstraintContext ctx, Long id) {
        ClassView adminClass = id == null ? null : ctx.classes().get(id);
        return adminClass == null ? "该班级" : adminClass.name();
    }

    private static String courseName(ConstraintContext ctx, Long id) {
        CourseView course = id == null ? null : ctx.courses().get(id);
        return course == null ? "该课程" : course.name();
    }

    private static String periodLabel(PeriodView period) {
        String day = period.dayOfWeek() >= 1 && period.dayOfWeek() <= 7
                ? DAY_NAMES[period.dayOfWeek()]
                : "周" + period.dayOfWeek();
        return day + "第" + period.periodNo() + "节";
    }

    private static String halfDayLabel(PeriodView period) {
        String day = period.dayOfWeek() >= 1 && period.dayOfWeek() <= 7
                ? DAY_NAMES[period.dayOfWeek()]
                : "周" + period.dayOfWeek();
        return day + (period.morning() ? "上午" : "下午");
    }

    /** Evaluates all {@code COURSE_FIXED_SLOT} rules across the given context and lessons. */
    public static List<ConstraintViolation> checkCourseFixedSlots(
            ConstraintContext ctx, List<LessonView> lessons) {
        List<ConstraintViolation> out = new ArrayList<>();
        checkCourseFixedSlots(ctx, lessons, null, out);
        return out;
    }

    private static void checkCourseFixedSlots(
            ConstraintContext ctx,
            List<LessonView> lessons,
            Touched touched,
            List<ConstraintViolation> out) {
        List<FixedCourseSlotFact> facts = fixedCourseSlotFacts(ctx, lessons);
        if (facts.isEmpty()) {
            return;
        }
        Set<String> present = presentCourseSlots(ctx, lessons);
        Set<String> touchedClassSlots = null;
        if (touched != null) {
            touchedClassSlots = new HashSet<>();
            for (LessonView lesson : lessons) {
                if (!touched.lessons().contains(lesson.id())) {
                    continue;
                }
                PeriodView period = periodOf(ctx, lesson);
                if (period != null && lesson.classId() != null) {
                    touchedClassSlots.add(
                            lesson.classId() + "-" + period.dayOfWeek() + "-" + period.periodNo());
                }
            }
        }
        for (FixedCourseSlotFact fact : facts) {
            if (!fact.control().hard()) {
                continue;
            }
            if (touchedClassSlots != null && !touchedClassSlots.contains(
                    fact.adminClassId() + "-" + fact.dayOfWeek() + "-" + fact.periodNo())) {
                continue;
            }
            String slotKey = fact.adminClassId() + "-" + fact.courseId()
                    + "-" + fact.dayOfWeek() + "-" + fact.periodNo();
            if (!present.contains(slotKey)) {
                out.add(new ConstraintViolation(
                        ConstraintType.COURSE_FIXED_SLOT.name(),
                        className(ctx, fact.adminClassId()) + " 的 "
                                + courseName(ctx, fact.courseId()) + " 必须在 "
                                + CourseFixedSlotResolver.slotLabel(fact.dayOfWeek(), fact.periodNo())
                                + " 排课（课程固排）",
                        null, true, "COURSE_FIXED_SLOT|" + slotKey));
            }
        }
    }

    private static int softCourseFixedSlots(ConstraintContext ctx, List<LessonView> lessons) {
        List<FixedCourseSlotFact> facts = fixedCourseSlotFacts(ctx, lessons);
        if (facts.isEmpty()) {
            return 0;
        }
        Set<String> present = presentCourseSlots(ctx, lessons);
        int total = 0;
        for (FixedCourseSlotFact fact : facts) {
            if (fact.control().hard()) {
                continue;
            }
            String slotKey = fact.adminClassId() + "-" + fact.courseId()
                    + "-" + fact.dayOfWeek() + "-" + fact.periodNo();
            if (!present.contains(slotKey)) {
                total += fact.control().weight();
            }
        }
        return total;
    }

    private static List<FixedCourseSlotFact> fixedCourseSlotFacts(
            ConstraintContext ctx, List<LessonView> lessons) {
        if (ctx.settings().requirements(ConstraintType.COURSE_FIXED_SLOT).isEmpty()) {
            return List.of();
        }
        Set<ClassCourse> offered = ctx.offeredCourses();
        if (offered == null) {
            Set<ClassCourse> derived = new LinkedHashSet<>();
            for (LessonView lesson : lessons) {
                if (lesson.classId() != null && lesson.courseId() != null) {
                    derived.add(new ClassCourse(lesson.classId(), lesson.courseId()));
                }
            }
            offered = derived;
        }
        if (offered.isEmpty()) {
            return List.of();
        }
        Map<Long, Long> gradeByClass = new HashMap<>();
        ctx.classes().forEach((id, view) -> {
            if (view.gradeId() != null) {
                gradeByClass.put(id, view.gradeId());
            }
        });
        List<FixedCourseSlotFact> facts =
                CourseFixedSlotResolver.resolve(ctx.settings(), offered, gradeByClass);
        if (ctx.singleDayOfWeek() == null) {
            return facts;
        }
        int day = ctx.singleDayOfWeek();
        return facts.stream().filter(fact -> fact.dayOfWeek() == day).toList();
    }

    private static Set<String> presentCourseSlots(
            ConstraintContext ctx, List<LessonView> lessons) {
        Set<String> present = new HashSet<>();
        for (LessonView lesson : lessons) {
            PeriodView period = periodOf(ctx, lesson);
            if (period != null && lesson.classId() != null && lesson.courseId() != null) {
                present.add(lesson.classId() + "-" + lesson.courseId()
                        + "-" + period.dayOfWeek() + "-" + period.periodNo());
            }
        }
        return present;
    }
}
