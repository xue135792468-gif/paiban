package com.paiban.scheduling.service;

import com.paiban.scheduling.domain.ConstraintType;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.ClassRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.Context;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.CourseGroupRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.CourseRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.ExistingRuleRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.SlotRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.TimeGroupRef;
import com.paiban.scheduling.solver.ConstraintParams;
import com.paiban.scheduling.solver.ConstraintSettings;
import com.paiban.scheduling.solver.CourseFixedSlotResolver;
import com.paiban.scheduling.solver.CourseFixedSlotResolver.ClassCourse;
import com.paiban.scheduling.web.ConstraintProposalDtos.ProposalEntryDto;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.util.StringUtils;

/**
 * Deterministic contradiction checks between a candidate {@code READY} proposal and the
 * semester's active constraints (e.g., hard {@code COURSE_FIXED_SLOT} vs active
 * {@code CLASS_UNAVAILABLE}, conflicting {@code COURSE_FIXED_SLOT} courses on the same
 * class/slot, or hard {@code COURSE_FIXED_SLOT} vs hard {@code COURSE_UNAVAILABLE}).
 */
final class ProposalContradictionChecker {

    private ProposalContradictionChecker() {}

    static String check(
            ConstraintType type,
            boolean effectiveHard,
            List<ProposalEntryDto> entries,
            Context context) {
        if (context.existingRules().isEmpty() || entries.isEmpty()) {
            return null;
        }
        if (type == ConstraintType.COURSE_FIXED_SLOT) {
            return checkCourseFixedSlot(effectiveHard, entries, context);
        }
        if (type == ConstraintType.CLASS_UNAVAILABLE) {
            return checkClassUnavailable(entries, context);
        }
        if (type == ConstraintType.COURSE_UNAVAILABLE && effectiveHard) {
            return checkHardCourseUnavailable(entries, context);
        }
        return null;
    }

    private static String checkCourseFixedSlot(
            boolean effectiveHard, List<ProposalEntryDto> entries, Context context) {
        Map<Long, List<SlotRef>> timeGroupSlots = timeGroupMap(context);
        Map<Long, List<Long>> courseGroupMembers = courseGroupMap(context);
        Map<Long, String> courseNames = courseNameMap(context);

        for (ProposalEntryDto entry : entries) {
            Map<String, Object> params = entry.params();
            List<Long> courses = expandCourses(params, courseGroupMembers);
            List<SlotRef> slots = expandSlots(params, timeGroupSlots);
            Long scopedClassId = ConstraintParams.classId(params);
            Long scopedGradeId = ConstraintParams.gradeId(params);

            for (Long courseId : courses) {
                Set<Long> targetClasses = targetClassesForCourse(
                        courseId, scopedClassId, scopedGradeId, context);
                if (targetClasses.isEmpty()) {
                    continue;
                }
                String courseName = courseNames.getOrDefault(courseId, "课程#" + courseId);
                for (SlotRef slot : slots) {
                    for (ExistingRuleRef existing : context.existingRules()) {
                        if (!sameSlot(existing, slot)) {
                            continue;
                        }
                        if (existing.type() == ConstraintType.CLASS_UNAVAILABLE
                                && matchesAnyClass(existing.classId(), targetClasses)) {
                            String label = StringUtils.hasText(existing.activityLabel())
                                    ? "（" + existing.activityLabel() + "）" : "";
                            return "「" + courseName + "」在 "
                                    + CourseFixedSlotResolver.slotLabel(slot.dayOfWeek(), slot.periodNo())
                                    + " 的课程固排与已有「每周不上课时段」" + label + "矛盾";
                        }
                        if (effectiveHard && existing.type() == ConstraintType.COURSE_FIXED_SLOT
                                && existing.hard()
                                && existing.courseId() != null
                                && !existing.courseId().equals(courseId)
                                && scopesOverlap(targetClasses, existing.classId(), existing.gradeId(),
                                        existing.courseId(), context)) {
                            String otherCourse = courseNames.getOrDefault(
                                    existing.courseId(), "课程#" + existing.courseId());
                            return "「" + courseName + "」与已有硬性课程固排「" + otherCourse + "」在 "
                                    + CourseFixedSlotResolver.slotLabel(slot.dayOfWeek(), slot.periodNo())
                                    + " 冲突，同一班级同一课节不能同时固定两门课程";
                        }
                        if (effectiveHard && existing.type() == ConstraintType.COURSE_UNAVAILABLE
                                && existing.hard()
                                && Objects.equals(existing.courseId(), courseId)
                                && scopesOverlap(targetClasses, existing.classId(), existing.gradeId(),
                                        courseId, context)) {
                            return "「" + courseName + "」在 "
                                    + CourseFixedSlotResolver.slotLabel(slot.dayOfWeek(), slot.periodNo())
                                    + " 的硬性课程固排与已有硬性「课程禁排时段」矛盾";
                        }
                    }
                }
            }
        }
        return null;
    }

    private static String checkClassUnavailable(
            List<ProposalEntryDto> entries, Context context) {
        Map<Long, List<SlotRef>> timeGroupSlots = timeGroupMap(context);
        Map<Long, String> courseNames = courseNameMap(context);

        for (ProposalEntryDto entry : entries) {
            Map<String, Object> params = entry.params();
            Long blockedClassId = ConstraintParams.classId(params);
            Set<Long> blockedClasses = new LinkedHashSet<>();
            if (blockedClassId != null) {
                blockedClasses.add(blockedClassId);
            } else {
                context.classes().forEach(c -> blockedClasses.add(c.id()));
            }
            for (SlotRef slot : expandSlots(params, timeGroupSlots)) {
                for (ExistingRuleRef existing : context.existingRules()) {
                    if (existing.type() != ConstraintType.COURSE_FIXED_SLOT
                            || !existing.hard()
                            || !sameSlot(existing, slot)
                            || existing.courseId() == null) {
                        continue;
                    }
                    Set<Long> fixedClasses = targetClassesForCourse(
                            existing.courseId(), existing.classId(), existing.gradeId(), context);
                    boolean overlaps = blockedClassId == null
                            ? !fixedClasses.isEmpty()
                            : fixedClasses.contains(blockedClassId)
                                    || (fixedClasses.isEmpty() && existing.classId() == null
                                            && existing.gradeId() == null);
                    if (overlaps) {
                        String courseName = courseNames.getOrDefault(
                                existing.courseId(), "课程#" + existing.courseId());
                        return "「每周不上课时段」在 "
                                + CourseFixedSlotResolver.slotLabel(slot.dayOfWeek(), slot.periodNo())
                                + " 与已生效的硬性课程固排「" + courseName + "」矛盾";
                    }
                }
            }
        }
        return null;
    }

    private static String checkHardCourseUnavailable(
            List<ProposalEntryDto> entries, Context context) {
        Map<Long, List<SlotRef>> timeGroupSlots = timeGroupMap(context);
        Map<Long, List<Long>> courseGroupMembers = courseGroupMap(context);
        Map<Long, String> courseNames = courseNameMap(context);

        for (ProposalEntryDto entry : entries) {
            Map<String, Object> params = entry.params();
            Long scopedClassId = ConstraintParams.classId(params);
            Long scopedGradeId = ConstraintParams.gradeId(params);
            for (Long courseId : expandCourses(params, courseGroupMembers)) {
                Set<Long> bannedClasses = targetClassesForCourse(
                        courseId, scopedClassId, scopedGradeId, context);
                String courseName = courseNames.getOrDefault(courseId, "课程#" + courseId);
                for (SlotRef slot : expandSlots(params, timeGroupSlots)) {
                    for (ExistingRuleRef existing : context.existingRules()) {
                        if (existing.type() == ConstraintType.COURSE_FIXED_SLOT
                                && existing.hard()
                                && Objects.equals(existing.courseId(), courseId)
                                && sameSlot(existing, slot)
                                && scopesOverlap(bannedClasses, existing.classId(),
                                        existing.gradeId(), courseId, context)) {
                            return "「" + courseName + "」在 "
                                    + CourseFixedSlotResolver.slotLabel(slot.dayOfWeek(), slot.periodNo())
                                    + " 的硬性课程禁排与已有硬性「课程固排」矛盾";
                        }
                    }
                }
            }
        }
        return null;
    }

    private static Set<Long> targetClassesForCourse(
            Long courseId, Long scopedClassId, Long scopedGradeId, Context context) {
        Set<Long> scopeClasses = new LinkedHashSet<>();
        for (ClassRef c : context.classes()) {
            if (scopedClassId != null && scopedClassId.equals(c.id())) {
                scopeClasses.add(c.id());
            } else if (scopedGradeId != null && scopedGradeId.equals(c.gradeId())) {
                scopeClasses.add(c.id());
            } else if (scopedClassId == null && scopedGradeId == null) {
                scopeClasses.add(c.id());
            }
        }
        if (scopedClassId != null && scopeClasses.isEmpty()) {
            scopeClasses.add(scopedClassId);
        }
        if (context.offeredCourses().isEmpty()) {
            return scopeClasses;
        }
        Set<Long> offered = new LinkedHashSet<>();
        for (ClassCourse cc : context.offeredCourses()) {
            if (Objects.equals(cc.courseId(), courseId) && scopeClasses.contains(cc.adminClassId())) {
                offered.add(cc.adminClassId());
            }
        }
        return offered;
    }

    private static boolean scopesOverlap(
            Set<Long> candidateClasses,
            Long existingClassId,
            Long existingGradeId,
            Long existingCourseId,
            Context context) {
        Set<Long> existingClasses = targetClassesForCourse(
                existingCourseId, existingClassId, existingGradeId, context);
        for (Long id : candidateClasses) {
            if (existingClasses.contains(id)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesAnyClass(Long existingClassId, Set<Long> targetClasses) {
        return existingClassId == null || targetClasses.contains(existingClassId);
    }

    private static boolean sameSlot(ExistingRuleRef existing, SlotRef slot) {
        return Objects.equals(existing.dayOfWeek(), slot.dayOfWeek())
                && Objects.equals(existing.periodNo(), slot.periodNo());
    }

    private static List<Long> expandCourses(
            Map<String, Object> params, Map<Long, List<Long>> courseGroups) {
        Long groupId = ConstraintSettings.longValue(params.get("courseGroupId"));
        if (groupId != null) {
            return courseGroups.getOrDefault(groupId, List.of());
        }
        Long courseId = ConstraintParams.courseId(params);
        return courseId == null ? List.of() : List.of(courseId);
    }

    private static List<SlotRef> expandSlots(
            Map<String, Object> params, Map<Long, List<SlotRef>> timeGroups) {
        Long tgId = ConstraintSettings.longValue(params.get("timeGroupId"));
        if (tgId != null) {
            return timeGroups.getOrDefault(tgId, List.of());
        }
        Integer day = ConstraintParams.dayOfWeek(params);
        Integer period = ConstraintParams.periodNo(params);
        if (day == null || period == null) {
            return List.of();
        }
        return List.of(new SlotRef(day, period));
    }

    private static Map<Long, List<SlotRef>> timeGroupMap(Context context) {
        Map<Long, List<SlotRef>> map = new LinkedHashMap<>();
        for (TimeGroupRef group : context.timeGroups()) {
            map.put(group.id(), group.slots());
        }
        return map;
    }

    private static Map<Long, List<Long>> courseGroupMap(Context context) {
        Map<Long, List<Long>> map = new LinkedHashMap<>();
        for (CourseGroupRef group : context.courseGroups()) {
            map.put(group.id(), group.courseIds());
        }
        return map;
    }

    private static Map<Long, String> courseNameMap(Context context) {
        Map<Long, String> map = new LinkedHashMap<>();
        for (CourseRef course : context.courses()) {
            map.put(course.id(), course.name());
        }
        return map;
    }
}
