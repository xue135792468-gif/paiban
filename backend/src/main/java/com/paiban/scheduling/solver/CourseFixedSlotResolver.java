package com.paiban.scheduling.solver;

import com.paiban.scheduling.domain.ConstraintType;
import com.paiban.scheduling.solver.ConstraintSettings.Control;
import com.paiban.scheduling.solver.ConstraintSettings.Requirement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Resolves {@code COURSE_FIXED_SLOT} requirements onto the concrete {@code (adminClassId, courseId)}
 * combinations actually offered in the semester, deduplicating overlapping requirements on the
 * same {@code (adminClassId, courseId, dayOfWeek, periodNo)} slot per ADR-0028 (hard wins, else
 * highest soft weight).
 */
public final class CourseFixedSlotResolver {

    private static final String[] DAY_NAMES = {"", "周一", "周二", "周三", "周四", "周五", "周六", "周日"};

    public record ClassCourse(long adminClassId, long courseId) {}

    public record FixedCourseSlotFact(
            long adminClassId,
            long courseId,
            int dayOfWeek,
            int periodNo,
            Control control) {}

    private record SlotKey(long adminClassId, long courseId, int dayOfWeek, int periodNo) {}

    private record ClassSlotKey(long adminClassId, int dayOfWeek, int periodNo) {}

    private CourseFixedSlotResolver() {}

    public static List<FixedCourseSlotFact> resolve(
            ConstraintSettings settings,
            Collection<ClassCourse> offeredCourses,
            Map<Long, Long> gradeByClass) {
        if (settings == null || offeredCourses == null || offeredCourses.isEmpty()) {
            return List.of();
        }
        List<Requirement> requirements = settings.requirements(ConstraintType.COURSE_FIXED_SLOT);
        if (requirements.isEmpty()) {
            return List.of();
        }
        Set<ClassCourse> distinctOffered = new LinkedHashSet<>(offeredCourses);
        Map<SlotKey, Control> merged = new LinkedHashMap<>();
        for (ClassCourse cc : distinctOffered) {
            Long gradeId = gradeByClass == null ? null : gradeByClass.get(cc.adminClassId());
            for (Requirement requirement : requirements) {
                for (Map<String, Object> entry : requirement.entries()) {
                    Integer day = ConstraintParams.dayOfWeek(entry);
                    Integer periodNo = ConstraintParams.periodNo(entry);
                    if (day == null || periodNo == null) {
                        continue;
                    }
                    if (!ConstraintEntryMatcher.courseSlot(
                            entry, cc.courseId(), cc.adminClassId(), gradeId, day, periodNo)) {
                        continue;
                    }
                    SlotKey key = new SlotKey(cc.adminClassId(), cc.courseId(), day, periodNo);
                    merged.merge(key, requirement.control(), CourseFixedSlotResolver::stronger);
                }
            }
        }
        if (merged.isEmpty()) {
            return List.of();
        }
        List<FixedCourseSlotFact> facts = new ArrayList<>(merged.size());
        merged.forEach((key, control) -> facts.add(new FixedCourseSlotFact(
                key.adminClassId(), key.courseId(), key.dayOfWeek(), key.periodNo(), control)));
        return List.copyOf(facts);
    }

    /**
     * Detects rule-level contradictions for {@code COURSE_FIXED_SLOT}:
     * (1) overlapping {@code CLASS_UNAVAILABLE} on the same {@code (classId, dayOfWeek, periodNo)}, and
     * (2) two or more distinct courses fixed on the same {@code (classId, dayOfWeek, periodNo)}.
     */
    public static List<String> overlapWarnings(
            ConstraintSettings settings,
            Collection<ClassCourse> offeredCourses,
            Map<Long, Long> gradeByClass,
            Map<Long, String> classNames,
            Map<Long, String> courseNames) {
        List<FixedCourseSlotFact> facts = resolve(settings, offeredCourses, gradeByClass);
        if (facts.isEmpty()) {
            return List.of();
        }
        List<String> warnings = new ArrayList<>();
        Map<ClassSlotKey, List<FixedCourseSlotFact>> byClassSlot = new LinkedHashMap<>();
        for (FixedCourseSlotFact fact : facts) {
            if (settings.classUnavailable(fact.adminClassId(), fact.dayOfWeek(), fact.periodNo())) {
                String className = nameOf(classNames, fact.adminClassId(), "班级");
                String courseName = nameOf(courseNames, fact.courseId(), "课程");
                warnings.add("「" + className + "」的「" + courseName + "」在 "
                        + slotLabel(fact.dayOfWeek(), fact.periodNo())
                        + " 设为课程固排，与每周不上课时段重叠");
            }
            byClassSlot.computeIfAbsent(
                    new ClassSlotKey(fact.adminClassId(), fact.dayOfWeek(), fact.periodNo()),
                    ignored -> new ArrayList<>()).add(fact);
        }
        for (Map.Entry<ClassSlotKey, List<FixedCourseSlotFact>> entry : byClassSlot.entrySet()) {
            List<FixedCourseSlotFact> group = entry.getValue();
            if (group.size() < 2) {
                continue;
            }
            ClassSlotKey key = entry.getKey();
            String className = nameOf(classNames, key.adminClassId(), "班级");
            List<String> courses = group.stream()
                    .map(fact -> "「" + nameOf(courseNames, fact.courseId(), "课程") + "」")
                    .distinct()
                    .toList();
            if (courses.size() >= 2) {
                warnings.add("「" + className + "」在 " + slotLabel(key.dayOfWeek(), key.periodNo())
                        + " 同时设置了多门课程固排（" + String.join("、", courses)
                        + "），同一课节无法同时排多门课");
            }
        }
        return warnings;
    }

    public static String slotLabel(int dayOfWeek, int periodNo) {
        String day = dayOfWeek >= 1 && dayOfWeek <= 7
                ? DAY_NAMES[dayOfWeek]
                : "周" + dayOfWeek;
        return day + "第" + periodNo + "节";
    }

    private static String nameOf(Map<Long, String> names, long id, String fallbackPrefix) {
        if (names != null && names.containsKey(id)) {
            return names.get(id);
        }
        return fallbackPrefix + "#" + id;
    }

    private static Control stronger(Control existing, Control incoming) {
        if (existing.hard()) {
            return existing;
        }
        if (incoming.hard()) {
            return incoming;
        }
        return incoming.weight() > existing.weight() ? incoming : existing;
    }
}
