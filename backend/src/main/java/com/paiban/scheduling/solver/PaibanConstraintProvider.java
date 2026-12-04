package com.paiban.scheduling.solver;

import ai.timefold.solver.core.api.score.buildin.hardsoft.HardSoftScore;
import ai.timefold.solver.core.api.score.stream.Constraint;
import ai.timefold.solver.core.api.score.stream.ConstraintCollectors;
import ai.timefold.solver.core.api.score.stream.ConstraintFactory;
import ai.timefold.solver.core.api.score.stream.ConstraintProvider;
import ai.timefold.solver.core.api.score.stream.Joiners;
import com.paiban.scheduling.domain.ConstraintType;
import com.paiban.scheduling.solver.ConstraintSettings.Control;
import com.paiban.scheduling.solver.ConstraintSettings.Requirement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Implements the whole preset constraint catalogue with Constraint Streams.
 *
 * <p>A rule is registered once per <em>distinct effective control</em> (hard, or a soft
 * weight). Each fact belongs to exactly one of those buckets because the control is
 * resolved through {@link ConstraintSettings#match}, so overlapping requirements score
 * the same fact once — hard when any overlapping requirement is hard, otherwise at the
 * highest soft weight. That is the solver-side twin of the checker and keeps the two
 * verdicts from drifting.
 */
public class PaibanConstraintProvider implements ConstraintProvider {

    @Override
    public Constraint[] defineConstraints(ConstraintFactory factory) {
        ConstraintSettings s = ConstraintSettingsHolder.get();
        List<Constraint> constraints = new ArrayList<>();

        // Structural constraints that are always on: every lesson must be placed and a
        // locked lesson keeps its period.
        constraints.add(unassignedLesson(factory));
        constraints.add(lockedLessonPeriod(factory));
        constraints.add(classUnavailable(factory, s));

        addSwitch(constraints, s, ConstraintType.TEACHER_CONFLICT, teacherConflict(factory, s));
        addSwitch(constraints, s, ConstraintType.CLASS_CONFLICT, classConflict(factory, s));

        addProhibition(factory, constraints, s, ConstraintType.TEACHER_UNAVAILABLE,
                lesson -> true,
                lesson -> s.match(ConstraintType.TEACHER_UNAVAILABLE,
                        entry -> ConstraintEntryMatcher.teacherSlot(
                                entry, lesson.getTeacherId(),
                                lesson.getPeriod().getDayOfWeek(),
                                lesson.getPeriod().getPeriodNo())));
        addProhibition(factory, constraints, s, ConstraintType.COURSE_UNAVAILABLE,
                lesson -> true,
                lesson -> s.match(ConstraintType.COURSE_UNAVAILABLE,
                        entry -> ConstraintEntryMatcher.courseSlot(
                                entry, lesson.getCourseId(), lesson.getAdminClassId(),
                                lesson.getGradeId(),
                                lesson.getPeriod().getDayOfWeek(),
                                lesson.getPeriod().getPeriodNo())));
        addCourseFixedSlots(factory, constraints, s);

        addOncePerDay(factory, constraints, s);
        addThreshold(factory, constraints, s, ConstraintType.TEACHER_MAX_PER_DAY, Lesson::getTeacherId);
        addThreshold(factory, constraints, s, ConstraintType.CLASS_MAX_PER_DAY, Lesson::getAdminClassId);
        addCourseThreshold(factory, constraints, s);
        addConsecutive(factory, constraints, s);
        addSpread(factory, constraints, s);
        addDefaultSpread(factory, constraints, s);
        addProhibition(factory, constraints, s, ConstraintType.MAIN_SUBJECT_MORNING,
                lesson -> true,
                lesson -> morningMissControl(s, lesson));
        addPreferredSlots(factory, constraints, s);
        addMaxConsecutive(factory, constraints, s);
        addTeacherFreeTime(factory, constraints, s, ConstraintType.TEACHER_FREE_HALF_DAYS,
                "minFreeHalfDays", s.halfDayCount(), PaibanConstraintProvider::halfDayKey);
        addTeacherFreeTime(factory, constraints, s, ConstraintType.TEACHER_FREE_FULL_DAYS,
                "minFreeFullDays", s.teachingDays(), PeriodSlot::getDayOfWeek);
        addTeacherHalfDayConsecutive(factory, constraints, s);
        addProhibition(factory, constraints, s, ConstraintType.TEACHER_NO_FIRST_PERIOD,
                lesson -> lesson.getPeriod().isFirstOfDay(),
                lesson -> teacherControl(s, ConstraintType.TEACHER_NO_FIRST_PERIOD, lesson.getTeacherId()));
        addProhibition(factory, constraints, s, ConstraintType.TEACHER_DAY_OFF,
                lesson -> true,
                lesson -> s.match(ConstraintType.TEACHER_DAY_OFF,
                        entry -> ConstraintEntryMatcher.dayOff(
                                entry, lesson.getTeacherId(),
                                lesson.getPeriod().getDayOfWeek())));
        addSwitch(constraints, s, ConstraintType.CLASS_GAP_MINIMIZED,
                classGapMinimized(factory, s));
        addProhibition(factory, constraints, s, ConstraintType.PE_LAST_PERIOD_AVOID,
                lesson -> lesson.getPeriod().isLastOfDay(),
                lesson -> sportControl(s, ConstraintType.PE_LAST_PERIOD_AVOID, lesson));

        try {
            for (com.paiban.scheduling.solver.plugin.CustomConstraint plugin
                    : com.paiban.scheduling.solver.plugin.PluginConstraintLoader.load()) {
                constraints.addAll(plugin.define(factory, s));
            }
        } catch (RuntimeException ex) {
            // A broken plugin must never prevent the core solve.
            org.slf4j.LoggerFactory.getLogger(PaibanConstraintProvider.class)
                    .warn("忽略加载失败的约束插件: {}", ex.getMessage());
        }
        return constraints.toArray(new Constraint[0]);
    }

    // ------------------------------------------------------------- registration

    private void addSwitch(
            List<Constraint> out, ConstraintSettings s,
            ConstraintType type, Constraint constraint) {
        if (s.control(type) != null) {
            out.add(constraint);
        }
    }

    /**
     * Registers one stream per distinct control. {@code fact} says whether the rule
     * applies at all; {@code controlOf} resolves the single effective control for that
     * lesson, and only the stream whose control equals it matches — so a fact that
     * several requirements cover is scored exactly once.
     */
    private void addProhibition(
            ConstraintFactory factory, List<Constraint> out, ConstraintSettings s,
            ConstraintType type, Predicate<Lesson> fact, Function<Lesson, Control> controlOf) {
        for (Control control : controlsOf(s, type)) {
            out.add(factory.forEach(Lesson.class)
                    .filter(lesson -> lesson.getPeriod() != null
                            && fact.test(lesson)
                            && control.equals(controlOf.apply(lesson)))
                    .penalize(score(control))
                    .asConstraint(constraintName(type, control)));
        }
    }

    private List<Control> controlsOf(ConstraintSettings settings, ConstraintType type) {
        LinkedHashSet<Control> controls = new LinkedHashSet<>();
        for (Requirement requirement : settings.requirements(type)) {
            controls.add(requirement.control());
        }
        if (!type.isEntryBacked()) {
            Control control = settings.control(type);
            if (control != null) {
                controls.add(control);
            }
        }
        return List.copyOf(controls);
    }

    private HardSoftScore score(Control control) {
        return control.hard()
                ? HardSoftScore.ONE_HARD
                : HardSoftScore.ofSoft(Math.max(1, control.weight()));
    }

    private String constraintName(ConstraintType type, Control control) {
        return control.hard()
                ? type.getDisplayName()
                : type.getDisplayName() + "（软 " + control.weight() + "）";
    }

    // ---------- hard constraints ----------

    /**
     * A hole must cost more than a single conflict. Timefold's {@code forEach} family
     * silently skips an entity while any planning variable is null, so a hole otherwise
     * hides from the teacher/class penalties it would cause and becomes exactly as
     * cheap as one conflict — the solver then parks the last few lessons in "unassigned"
     * and keeps them there. Ten hard points make a complete schedule (even one with a
     * handful of conflicts to fix by hand) strictly preferable to leaving lessons out.
     */
    private Constraint unassignedLesson(ConstraintFactory f) {
        return f.forEachIncludingUnassigned(Lesson.class)
                .filter(lesson -> lesson.getPeriod() == null)
                .penalize(HardSoftScore.ofHard(10))
                .asConstraint("课节未排");
    }

    private Constraint teacherConflict(ConstraintFactory f, ConstraintSettings s) {
        return f.forEachUniquePair(
                        Lesson.class,
                        Joiners.equal(Lesson::getTeacherId),
                        Joiners.equal(Lesson::getPeriod))
                .filter((a, b) -> a.getPeriod() != null)
                .penalize(penalty(s, ConstraintType.TEACHER_CONFLICT))
                .asConstraint(ConstraintType.TEACHER_CONFLICT.getDisplayName());
    }

    private Constraint classConflict(ConstraintFactory f, ConstraintSettings s) {
        return f.forEachUniquePair(
                        Lesson.class,
                        Joiners.equal(Lesson::getAdminClassId),
                        Joiners.equal(Lesson::getPeriod))
                .filter((a, b) -> a.getPeriod() != null)
                .penalize(penalty(s, ConstraintType.CLASS_CONFLICT))
                .asConstraint(ConstraintType.CLASS_CONFLICT.getDisplayName());
    }

    /**
     * A lesson locked in the source draft keeps exactly that period. This is a hard
     * constraint rather than a warm-start hint: ADR-0034 makes locks a persistent
     * protection that every write path and continuation must enforce. If the locked slot
     * conflicts with a current rule the solver keeps the lock anyway and the draft is
     * reported as not publishable; it never silently moves a locked lesson.
     */
    private Constraint lockedLessonPeriod(ConstraintFactory f) {
        return f.forEachIncludingUnassigned(Lesson.class)
                .filter(lesson -> lesson.getLockedPeriodId() != null)
                .filter(lesson -> lesson.getPeriod() == null
                        || !lesson.getLockedPeriodId().equals(lesson.getPeriod().getId()))
                .penalize(HardSoftScore.ONE_HARD)
                .asConstraint("锁定课节必须保持时间");
    }

    // ---------- entry-backed prohibitions ----------

    private void addOncePerDay(ConstraintFactory f, List<Constraint> out, ConstraintSettings s) {
        addDailyOverflow(f, out, s, ConstraintType.SAME_COURSE_ONCE_PER_DAY);
    }

    private void addSpread(ConstraintFactory f, List<Constraint> out, ConstraintSettings s) {
        addDailyOverflow(f, out, s, ConstraintType.COURSE_SPREAD);
    }

    /** Both rules count one (class, course, day) bucket and penalise counts above one. */
    private void addDailyOverflow(
            ConstraintFactory f, List<Constraint> out, ConstraintSettings s,
            ConstraintType type) {
        for (Control control : controlsOf(s, type)) {
            out.add(f.forEach(Lesson.class)
                    .filter(lesson -> lesson.getPeriod() != null
                            && control.equals(courseLooseControl(s, type, lesson.getCourseId())))
                    .groupBy(
                            Lesson::getAdminClassId,
                            Lesson::getCourseId,
                            lesson -> lesson.getPeriod().getDayOfWeek(),
                            ConstraintCollectors.count())
                    .filter((classId, courseId, day, count) -> count > 1)
                    .penalize(score(control), (classId, courseId, day, count) ->
                            control.hard() ? 1 : (count - 1))
                    .asConstraint(constraintName(type, control)));
        }
    }

    /**
     * Baseline soft spread active only when {@link ConstraintSettings#defaultSpread()} is
     * enabled: penalizes multiple lessons of the same course on one day (for courses without
     * explicit daily/consecutive rules) and balances total class lessons across days so new
     * semesters do not pack every lesson into Monday through Wednesday.
     */
    private void addDefaultSpread(ConstraintFactory f, List<Constraint> out, ConstraintSettings s) {
        if (!s.defaultSpread()) {
            return;
        }
        int spreadWeight = ConstraintType.COURSE_SPREAD.getDefaultWeight();
        out.add(f.forEach(Lesson.class)
                .filter(lesson -> lesson.getPeriod() != null
                        && lesson.getCourseId() != null
                        && hasNoExplicitDailySpreadRule(s, lesson.getCourseId()))
                .groupBy(
                        Lesson::getAdminClassId,
                        Lesson::getCourseId,
                        lesson -> lesson.getPeriod().getDayOfWeek(),
                        ConstraintCollectors.count())
                .filter((classId, courseId, day, count) -> count > 1)
                .penalize(HardSoftScore.ofSoft(spreadWeight), (classId, courseId, day, count) -> count - 1)
                .asConstraint("默认课程分散"));

        out.add(f.forEach(Lesson.class)
                .filter(lesson -> lesson.getPeriod() != null)
                .groupBy(
                        Lesson::getAdminClassId,
                        lesson -> lesson.getPeriod().getDayOfWeek(),
                        ConstraintCollectors.count())
                .filter((classId, day, count) -> count > 1)
                .penalize(HardSoftScore.ONE_SOFT, (classId, day, count) -> count * (count - 1) / 2)
                .asConstraint("默认班级每日课时均衡"));
    }

    private boolean hasNoExplicitDailySpreadRule(ConstraintSettings s, Long courseId) {
        return courseLooseControl(s, ConstraintType.COURSE_SPREAD, courseId) == null
                && courseLooseControl(s, ConstraintType.SAME_COURSE_ONCE_PER_DAY, courseId) == null
                && s.courseScalar(ConstraintType.CONSECUTIVE_LESSONS, courseId, "minConsecutive") == null;
    }

    private void addConsecutive(ConstraintFactory f, List<Constraint> out, ConstraintSettings s) {
        ConstraintType type = ConstraintType.CONSECUTIVE_LESSONS;
        for (Control control : controlsOf(s, type)) {
            out.add(f.forEach(Lesson.class)
                    .filter(lesson -> lesson.getPeriod() != null
                            && lesson.isAllowConsecutive()
                            && control.equals(courseStrictControl(s, type, lesson.getCourseId())))
                    .groupBy(
                            Lesson::getAdminClassId,
                            lesson -> lesson.getPeriod().getDayOfWeek(),
                            Lesson::getCourseId,
                            ConstraintCollectors.toList())
                    .filter((classId, day, courseId, lessons) -> {
                        Integer min = s.courseScalar(type, courseId, "minConsecutive");
                        return min != null && longestRun(lessons) < min;
                    })
                    .penalize(score(control))
                    .asConstraint(constraintName(type, control)));
        }
    }

    // ---------- thresholds ----------

    private void addThreshold(
            ConstraintFactory f, List<Constraint> out, ConstraintSettings s,
            ConstraintType type, Function<Lesson, Long> objectOf) {
        addThreshold(f, out, s, type, objectOf, lesson -> true);
    }

    private void addThreshold(
            ConstraintFactory f, List<Constraint> out, ConstraintSettings s,
            ConstraintType type, Function<Lesson, Long> objectOf, Predicate<Lesson> counts) {
        for (Control control : controlsOf(s, type)) {
            out.add(f.forEach(Lesson.class)
                    .filter(lesson -> lesson.getPeriod() != null && counts.test(lesson))
                    .groupBy(
                            objectOf,
                            lesson -> lesson.getPeriod().getDayOfWeek(),
                            ConstraintCollectors.count())
                    .filter((objectId, day, count) -> control.equals(s.thresholdControl(type, objectId))
                            && !s.withinLimit(type, objectId, count))
                    .penalize(score(control))
                    .asConstraint(constraintName(type, control)));
        }
    }

    private record CourseDayKey(Long classId, Long gradeId, Long courseId, int dayOfWeek) {}

    private void addCourseThreshold(ConstraintFactory f, List<Constraint> out, ConstraintSettings s) {
        ConstraintType type = ConstraintType.COURSE_MAX_PER_DAY;
        for (Control control : controlsOf(s, type)) {
            out.add(f.forEach(Lesson.class)
                    .filter(lesson -> lesson.getPeriod() != null)
                    .groupBy(
                            lesson -> new CourseDayKey(
                                    lesson.getAdminClassId(),
                                    lesson.getGradeId(),
                                    lesson.getCourseId(),
                                    lesson.getPeriod().getDayOfWeek()),
                            ConstraintCollectors.count())
                    .filter((key, count) ->
                            control.equals(s.courseThresholdControl(
                                    key.courseId(), key.classId(), key.gradeId()))
                                    && !s.withinCourseLimit(
                                            key.courseId(), key.classId(), key.gradeId(), count))
                    .penalize(score(control))
                    .asConstraint(constraintName(type, control)));
        }
    }

    private void addMaxConsecutive(ConstraintFactory f, List<Constraint> out, ConstraintSettings s) {
        ConstraintType type = ConstraintType.TEACHER_MAX_CONSECUTIVE;
        for (Control control : controlsOf(s, type)) {
            out.add(f.forEach(Lesson.class)
                    .filter(lesson -> lesson.getPeriod() != null)
                    .groupBy(
                            Lesson::getTeacherId,
                            lesson -> lesson.getPeriod().getDayOfWeek(),
                            ConstraintCollectors.toList())
                    .filter((teacherId, day, lessons) ->
                            control.equals(s.thresholdControl(type, teacherId))
                                    && !s.withinLimit(type, teacherId, maxConsecutive(lessons)))
                    .penalize(score(control))
                    .asConstraint(constraintName(type, control)));
        }
    }

    // ---------- teacher free time and half-day shape ----------

    /**
     * A teacher must keep at least N units free. For {@code TEACHER_FREE_HALF_DAYS} a unit
     * is one morning/afternoon; for {@code TEACHER_FREE_FULL_DAYS} it is one whole day.
     * Only units that actually exist in the timetable are counted, so a school that does
     * not use Friday afternoon does not get a free half-day for it.
     */
    private void addTeacherFreeTime(
            ConstraintFactory f, List<Constraint> out, ConstraintSettings s,
            ConstraintType type, String valueField, int totalUnits,
            Function<PeriodSlot, Integer> unitOf) {
        if (totalUnits <= 0) {
            return;
        }
        for (Control control : controlsOf(s, type)) {
            out.add(f.forEach(Lesson.class)
                    .filter(lesson -> lesson.getPeriod() != null)
                    .groupBy(
                            Lesson::getTeacherId,
                            ConstraintCollectors.countDistinct(
                                    lesson -> unitOf.apply(lesson.getPeriod())))
                    .filter((teacherId, busy) -> {
                        ConstraintSettings.Minimum min = s.minimumFor(type, teacherId, valueField);
                        return min != null
                                && control.equals(min.control())
                                && busy > Math.max(0, totalUnits - min.value());
                    })
                    .penalize(score(control), (teacherId, busy) -> {
                        ConstraintSettings.Minimum min = s.minimumFor(type, teacherId, valueField);
                        return Math.max(1, busy - Math.max(0, totalUnits - min.value()));
                    })
                    .asConstraint(constraintName(type, control)));
        }
    }

    /**
     * Within one teacher's morning (or afternoon), lessons should form one contiguous
     * run. Every existing period between the first and last lesson is a gap and costs
     * one weight; lessons of different classes participate the same way. The slot join
     * keeps a non-existent period number from being counted.
     */
    private void addTeacherHalfDayConsecutive(
            ConstraintFactory f, List<Constraint> out, ConstraintSettings s) {
        ConstraintType type = ConstraintType.TEACHER_HALF_DAY_CONSECUTIVE;
        if (s.halfDayCount() <= 0) {
            return;
        }
        for (Control control : controlsOf(s, type)) {
            out.add(f.forEach(Lesson.class)
                    .filter(lesson -> lesson.getPeriod() != null)
                    .groupBy(
                            Lesson::getTeacherId,
                            lesson -> halfDayKey(lesson.getPeriod()),
                            ConstraintCollectors.toList(
                                    lesson -> lesson.getPeriod().getPeriodNo()))
                    .join(PeriodSlot.class,
                            Joiners.equal(
                                    (teacherId, key, periodNos) -> key,
                                    PaibanConstraintProvider::halfDayKey))
                    .filter((teacherId, key, periodNos, slot) ->
                            control.equals(s.match(type, entry ->
                                    ConstraintEntryMatcher.teacherOrAll(entry, teacherId)))
                                    && isInternalGap(periodNos, slot))
                    .penalize(score(control))
                    .asConstraint(constraintName(type, control)));
        }
    }

    private static Integer halfDayKey(PeriodSlot period) {
        return period.getDayOfWeek() * 2 + (period.isMorning() ? 0 : 1);
    }

    // ---------- preferred slots ----------

    /**
     * A teacher's active preference rows form one optional set: a lesson in any of them
     * satisfies the whole set. With a hard requirement anywhere in that set the miss is
     * hard; an all-soft set rewards each hit at its highest weight (the checker scores
     * the misses, which is the same ordering).
     */
    private void addPreferredSlots(ConstraintFactory f, List<Constraint> out, ConstraintSettings s) {
        ConstraintType type = ConstraintType.TEACHER_PREFERRED_SLOT;
        Map<Long, Control> controlByTeacher = new HashMap<>();
        Map<Long, LinkedHashSet<String>> slotsByTeacher = new HashMap<>();
        for (Requirement requirement : s.requirements(type)) {
            for (Map<String, Object> entry : requirement.entries()) {
                Long teacherId = ConstraintParams.teacherId(entry);
                if (teacherId == null) {
                    continue;
                }
                Control current = controlByTeacher.get(teacherId);
                if (requirement.hard()) {
                    controlByTeacher.put(teacherId, new Control(true, 0));
                } else if (current == null || (!current.hard() && requirement.weight() > current.weight())) {
                    controlByTeacher.put(teacherId, new Control(false, requirement.weight()));
                }
                Integer day = ConstraintParams.dayOfWeek(entry);
                Integer periodNo = ConstraintParams.periodNo(entry);
                slotsByTeacher.computeIfAbsent(teacherId, ignored -> new LinkedHashSet<>())
                        .add(day + "-" + periodNo);
            }
        }
        for (Control control : new LinkedHashSet<>(controlByTeacher.values())) {
            if (control.hard()) {
                out.add(f.forEach(Lesson.class)
                        .filter(lesson -> lesson.getPeriod() != null
                                && control.equals(controlByTeacher.get(lesson.getTeacherId()))
                                && !preferredSlot(slotsByTeacher, lesson))
                        .penalize(HardSoftScore.ONE_HARD)
                        .asConstraint(constraintName(type, control)));
            } else {
                out.add(f.forEach(Lesson.class)
                        .filter(lesson -> lesson.getPeriod() != null
                                && control.equals(controlByTeacher.get(lesson.getTeacherId()))
                                && preferredSlot(slotsByTeacher, lesson))
                        .reward(HardSoftScore.ofSoft(Math.max(1, control.weight())))
                        .asConstraint(constraintName(type, control)));
            }
        }
    }

    private boolean preferredSlot(Map<Long, LinkedHashSet<String>> slotsByTeacher, Lesson lesson) {
        LinkedHashSet<String> slots = slotsByTeacher.get(lesson.getTeacherId());
        if (slots == null) {
            return false;
        }
        return slots.contains(lesson.getPeriod().getDayOfWeek() + "-" + lesson.getPeriod().getPeriodNo());
    }

    // ---------- remaining switches ----------

    private Constraint classUnavailable(ConstraintFactory factory, ConstraintSettings settings) {
        return factory.forEachIncludingUnassigned(Lesson.class)
                .filter(lesson -> lesson.getPeriod() != null && settings.classUnavailable(
                        lesson.getAdminClassId(), lesson.getPeriod().getDayOfWeek(),
                        lesson.getPeriod().getPeriodNo()))
                .penalize(HardSoftScore.ONE_HARD)
                .asConstraint(ConstraintType.CLASS_UNAVAILABLE.getDisplayName());
    }

    private Constraint classGapMinimized(ConstraintFactory f, ConstraintSettings s) {
        ConstraintType type = ConstraintType.CLASS_GAP_MINIMIZED;
        return f.forEach(Lesson.class)
                .filter(lesson -> lesson.getPeriod() != null)
                .groupBy(
                        Lesson::getAdminClassId,
                        lesson -> lesson.getPeriod().getDayOfWeek(),
                        ConstraintCollectors.toList(lesson -> lesson.getPeriod().getPeriodNo()))
                .join(PeriodSlot.class,
                        Joiners.equal((classId, day, periodNos) -> day, PeriodSlot::getDayOfWeek))
                .filter((classId, day, periodNos, slot) -> isInternalGap(periodNos, slot)
                        && !s.classUnavailable(classId, day, slot.getPeriodNo()))
                .penalize(penalty(s, type))
                .asConstraint(type.getDisplayName());
    }

    /**
     * 票03：某班某天首末课程之间、真实存在且未被占用的课节。判断只与求解输入的
     * {@link PeriodSlot} 事实 join，所以学校不使用的节次编号不会被编造成空堂；每格
     * 单独计一次分，软权重自然累加（1 格扣 1 份权重，3 格扣 3 份）。当天首末之外
     * 的空位（边缘无课）不在区间内，因此不计。
     */
    private boolean isInternalGap(List<Integer> usedPeriodNos, PeriodSlot slot) {
        if (usedPeriodNos.isEmpty()) {
            return false;
        }
        int first = usedPeriodNos.stream().mapToInt(Integer::intValue).min().orElse(0);
        int last = usedPeriodNos.stream().mapToInt(Integer::intValue).max().orElse(0);
        int periodNo = slot.getPeriodNo();
        return periodNo > first && periodNo < last && !usedPeriodNos.contains(periodNo);
    }

    // ---------- helpers ----------

    private HardSoftScore penalty(ConstraintSettings settings, ConstraintType type) {
        Control control = settings.control(type);
        return control == null ? HardSoftScore.ZERO : score(control);
    }

    private Control courseLooseControl(
            ConstraintSettings settings, ConstraintType type, Long courseId) {
        return settings.match(type, entry -> ConstraintEntryMatcher.courseOrAll(entry, courseId));
    }

    private Control morningMissControl(ConstraintSettings settings, Lesson lesson) {
        if (lesson.getPeriod() == null) {
            return null;
        }
        int periodNo = lesson.getPeriod().getPeriodNo();
        return settings.match(ConstraintType.MAIN_SUBJECT_MORNING, entry -> {
            Integer before = ConstraintSettings.intValue(entry.get("beforePeriodNo"));
            return before != null
                    && periodNo > before
                    && ConstraintEntryMatcher.courseScoped(
                            entry, lesson.getCourseId(), lesson.getAdminClassId(), lesson.getGradeId());
        });
    }

    private Control courseStrictControl(
            ConstraintSettings settings, ConstraintType type, Long courseId) {
        return settings.match(type, entry -> ConstraintEntryMatcher.course(entry, courseId));
    }

    private Control teacherControl(
            ConstraintSettings settings, ConstraintType type, Long teacherId) {
        if (teacherId == null) {
            return null;
        }
        return settings.match(type, entry -> ConstraintEntryMatcher.teacher(entry, teacherId));
    }

    private Control sportControl(
            ConstraintSettings settings, ConstraintType type, Lesson lesson) {
        return settings.match(type, entry -> ConstraintEntryMatcher.courseOrSport(
                entry, lesson.getCourseId(),
                lesson.getCourseName() != null && lesson.getCourseName().contains("体育")));
    }

    private int maxConsecutive(List<Lesson> lessons) {
        List<Integer> periodNos = lessons.stream()
                .map(lesson -> lesson.getPeriod().getPeriodNo())
                .sorted()
                .distinct()
                .toList();
        int best = 0;
        int run = 1;
        for (int i = 0; i < periodNos.size(); i++) {
            if (i > 0 && periodNos.get(i) == periodNos.get(i - 1) + 1) {
                run++;
            } else {
                run = 1;
            }
            best = Math.max(best, run);
        }
        return best;
    }

    private int longestRun(List<Lesson> lessons) {
        List<Integer> periodNos = lessons.stream()
                .map(lesson -> lesson.getPeriod().getPeriodNo())
                .sorted()
                .distinct()
                .toList();
        int best = 0;
        int run = 1;
        for (int i = 0; i < periodNos.size(); i++) {
            if (i > 0 && periodNos.get(i) == periodNos.get(i - 1) + 1) {
                run++;
            } else {
                run = 1;
            }
            best = Math.max(best, run);
        }
        return best;
    }

    private void addCourseFixedSlots(
            ConstraintFactory f, List<Constraint> out, ConstraintSettings s) {
        ConstraintType type = ConstraintType.COURSE_FIXED_SLOT;
        for (Control control : controlsOf(s, type)) {
            out.add(f.forEach(CourseFixedSlotResolver.FixedCourseSlotFact.class)
                    .filter(fact -> control.equals(fact.control()))
                    .ifNotExists(Lesson.class,
                            Joiners.equal(
                                    CourseFixedSlotResolver.FixedCourseSlotFact::adminClassId,
                                    Lesson::getAdminClassId),
                            Joiners.equal(
                                    CourseFixedSlotResolver.FixedCourseSlotFact::courseId,
                                    Lesson::getCourseId),
                            Joiners.equal(
                                    CourseFixedSlotResolver.FixedCourseSlotFact::dayOfWeek,
                                    lesson -> lesson.getPeriod() == null
                                            ? -1 : lesson.getPeriod().getDayOfWeek()),
                            Joiners.equal(
                                    CourseFixedSlotResolver.FixedCourseSlotFact::periodNo,
                                    lesson -> lesson.getPeriod() == null
                                            ? -1 : lesson.getPeriod().getPeriodNo()))
                    .penalize(score(control))
                    .asConstraint(constraintName(type, control)));
        }
    }
}
