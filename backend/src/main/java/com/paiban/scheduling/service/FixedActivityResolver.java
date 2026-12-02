package com.paiban.scheduling.service;

import com.paiban.foundation.domain.AdminClass;
import com.paiban.foundation.domain.AdminClassRepository;
import com.paiban.foundation.domain.Period;
import com.paiban.foundation.domain.PeriodRepository;
import com.paiban.scheduling.domain.ConstraintType;
import com.paiban.scheduling.solver.ConstraintEntryMatcher;
import com.paiban.scheduling.solver.ConstraintParams;
import com.paiban.scheduling.solver.ConstraintSettings;
import com.paiban.scheduling.solver.ConstraintSettings.Requirement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Single source of truth for resolving active fixed-activity blocks
 * ({@link ConstraintType#CLASS_UNAVAILABLE} entries carrying a non-blank
 * {@code activityLabel}).
 *
 * <p>Whole-school requirements (an omitted/{@code null} {@code classId}, or a
 * requirement group expanded from whole-school-minus-exceptions covering multiple
 * classes) apply to the active classes they target and also appear on teacher
 * timetables. Class-scoped requirements apply only to their named class(es) and
 * never pollute teacher timetables. Multiple distinct labels on the same slot are
 * joined with {@code "、"} in deterministic order.
 */
@Service
public class FixedActivityResolver {

    public record ClassActivityBlock(
            Long classId, Long periodId, int dayOfWeek, int periodNo, String activityLabel) {}

    public record TeacherActivityBlock(
            Long periodId, int dayOfWeek, int periodNo, String activityLabel) {}

    public record ResolvedActivityBlocks(
            List<ClassActivityBlock> classBlocks,
            List<TeacherActivityBlock> teacherBlocks) {}

    private final ConstraintConfigService constraints;
    private final AdminClassRepository adminClasses;
    private final PeriodRepository periods;

    public FixedActivityResolver(
            ConstraintConfigService constraints,
            AdminClassRepository adminClasses,
            PeriodRepository periods) {
        this.constraints = constraints;
        this.adminClasses = adminClasses;
        this.periods = periods;
    }

    @Transactional(readOnly = true)
    public ResolvedActivityBlocks resolveForSemester(Long semesterId) {
        ConstraintSettings settings = constraints.settings(semesterId);
        List<Long> classIds = adminClasses
                .findBySemesterIdAndDeletedAtIsNullOrderByGradeIdAscNameAsc(semesterId).stream()
                .map(AdminClass::getId)
                .toList();
        List<Period> semesterPeriods =
                periods.findBySemesterIdOrderByDayOfWeekAscPeriodNoAsc(semesterId);
        return resolve(settings, classIds, semesterPeriods);
    }

    /** Resolves the merged activity label for one class/slot in draft & validation views. */
    public static String activityLabelForClassSlot(
            ConstraintSettings settings, Long classId, int dayOfWeek, int periodNo) {
        if (settings == null || classId == null) {
            return null;
        }
        Set<String> labels = new LinkedHashSet<>();
        for (Map<String, Object> entry : settings.entries(ConstraintType.CLASS_UNAVAILABLE)) {
            if (!ConstraintEntryMatcher.classSlot(entry, classId, dayOfWeek, periodNo)) {
                continue;
            }
            String label = ConstraintParams.activityLabel(entry);
            if (StringUtils.hasText(label)) {
                labels.add(label);
            }
        }
        return labels.isEmpty() ? null : String.join("、", labels);
    }

    /** Pure resolution against an already-built {@link ConstraintSettings} snapshot. */
    public static ResolvedActivityBlocks resolve(
            ConstraintSettings settings, List<Long> activeClassIds, List<Period> semesterPeriods) {
        if (settings == null || semesterPeriods == null || semesterPeriods.isEmpty()) {
            return new ResolvedActivityBlocks(List.of(), List.of());
        }
        List<Requirement> requirements = settings.requirements(ConstraintType.CLASS_UNAVAILABLE);
        if (requirements.isEmpty()) {
            return new ResolvedActivityBlocks(List.of(), List.of());
        }

        List<Period> sortedPeriods = semesterPeriods.stream()
                .sorted(Comparator.comparingInt(Period::getDayOfWeek)
                        .thenComparingInt(Period::getPeriodNo))
                .toList();
        Set<Long> activeSet = new LinkedHashSet<>(activeClassIds == null ? List.of() : activeClassIds);
        List<Long> sortedClasses = activeSet.stream().sorted().toList();

        List<ClassActivityBlock> classBlocks = new ArrayList<>();
        List<TeacherActivityBlock> teacherBlocks = new ArrayList<>();

        for (Period period : sortedPeriods) {
            int day = period.getDayOfWeek();
            int periodNo = period.getPeriodNo();
            Map<Long, Set<String>> classLabels = new LinkedHashMap<>();
            Set<String> teacherLabels = new LinkedHashSet<>();

            for (Requirement requirement : requirements) {
                SlotLabels resolved = resolveRequirementAtSlot(requirement, day, periodNo, activeSet);
                if (resolved.labels().isEmpty()) {
                    continue;
                }
                if (resolved.wholeSchool()) {
                    teacherLabels.addAll(resolved.labels());
                }
                if (resolved.allClasses()) {
                    for (Long classId : sortedClasses) {
                        classLabels.computeIfAbsent(classId, ignored -> new LinkedHashSet<>())
                                .addAll(resolved.labels());
                    }
                } else {
                    for (Long classId : resolved.targetClassIds()) {
                        if (activeSet.contains(classId)) {
                            classLabels.computeIfAbsent(classId, ignored -> new LinkedHashSet<>())
                                    .addAll(resolved.labels());
                        }
                    }
                }
            }

            if (!teacherLabels.isEmpty()) {
                teacherBlocks.add(new TeacherActivityBlock(
                        period.getId(), day, periodNo, String.join("、", teacherLabels)));
            }
            for (Long classId : sortedClasses) {
                Set<String> labels = classLabels.get(classId);
                if (labels != null && !labels.isEmpty()) {
                    classBlocks.add(new ClassActivityBlock(
                            classId, period.getId(), day, periodNo, String.join("、", labels)));
                }
            }
        }
        return new ResolvedActivityBlocks(List.copyOf(classBlocks), List.copyOf(teacherBlocks));
    }

    private record SlotLabels(
            boolean wholeSchool, boolean allClasses, Set<Long> targetClassIds, Set<String> labels) {}

    private static SlotLabels resolveRequirementAtSlot(
            Requirement requirement, int dayOfWeek, int periodNo, Set<Long> activeSet) {
        boolean allClasses = false;
        Set<Long> targetClassIds = new LinkedHashSet<>();
        Set<String> labels = new LinkedHashSet<>();
        for (Map<String, Object> entry : requirement.entries()) {
            if (!ConstraintEntryMatcher.slot(entry, dayOfWeek, periodNo)) {
                continue;
            }
            String label = ConstraintParams.activityLabel(entry);
            if (!StringUtils.hasText(label)) {
                continue;
            }
            Object rawClassId = entry.get("classId");
            if (rawClassId == null) {
                allClasses = true;
                labels.add(label);
                continue;
            }
            Long classId = ConstraintSettings.longValue(rawClassId);
            if (classId != null) {
                targetClassIds.add(classId);
                labels.add(label);
            }
        }
        int activeTargetCount = 0;
        for (Long classId : targetClassIds) {
            if (activeSet.contains(classId)) {
                activeTargetCount++;
            }
        }
        // Whole-school without exceptions (allClasses) or whole-school-minus-exceptions
        // (multiple active classes sharing one requirement group) also apply to teacher timetables.
        boolean wholeSchool = allClasses || (activeSet.size() >= 2 && activeTargetCount >= 2);
        return new SlotLabels(wholeSchool, allClasses, targetClassIds, labels);
    }
}
