package com.paiban.scheduling.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.paiban.scheduling.domain.ConstraintType;
import com.paiban.scheduling.domain.ConstraintType.Param;
import com.paiban.scheduling.solver.ConstraintParams;
import com.paiban.scheduling.solver.CourseFixedSlotResolver.ClassCourse;
import com.paiban.scheduling.web.ConstraintProposalDtos.ConstraintProposalDto;
import com.paiban.scheduling.web.ConstraintProposalDtos.ObjectOptionDto;
import com.paiban.scheduling.web.ConstraintProposalDtos.ProposalActionDto;
import com.paiban.scheduling.web.ConstraintProposalDtos.ProposalActionKind;
import com.paiban.scheduling.web.ConstraintProposalDtos.ProposalCandidateDto;
import com.paiban.scheduling.web.ConstraintProposalDtos.ProposalDiagnosticCategory;
import com.paiban.scheduling.web.ConstraintProposalDtos.ProposalEntryDto;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.util.StringUtils;

/**
 * Turns the model's names-and-words answer into catalogue-shaped proposals (ticket
 * 14/08 & ticket 04 AI grounding).
 *
 * <p>The model never supplies database ids: it names a teacher/course/class/grade/group
 * and the server resolves that name against this semester's data. Unresolved/missing
 * conditions stay visible as {@code NEEDS_INPUT}, illegal slots or active-rule
 * contradictions become {@code INVALID}, out-of-scope requests become {@code UNSUPPORTED},
 * all classified into four structured {@link ProposalDiagnosticCategory} values with
 * executable inline actions.
 */
public final class ConstraintProposalNormalizer {

    public static final String READY = "READY";
    public static final String NEEDS_INPUT = "NEEDS_INPUT";
    public static final String UNSUPPORTED = "UNSUPPORTED";
    public static final String INVALID = "INVALID";

    private static final int MAX_ACTIVITY_LABEL = 30;
    private static final LocalTime NOON = LocalTime.of(12, 0);
    private static final LocalTime EVENING = LocalTime.of(18, 0);

    public record TeacherRef(long id, String name, String subject) {}

    public record CourseRef(long id, String name, String subject) {}

    public record GradeRef(long id, String name) {}

    public record ClassRef(long id, String name, Long gradeId, String gradeName) {
        public ClassRef(long id, String name) {
            this(id, name, null, null);
        }
    }

    public record PeriodRef(int dayOfWeek, int periodNo, String label,
                            LocalTime startTime, LocalTime endTime) {}

    public record SlotRef(int dayOfWeek, int periodNo) {}

    public record TeacherGroupRef(long id, String name, List<Long> teacherIds,
                                  List<String> memberNames, boolean autoFilled) {}

    public record CourseGroupRef(long id, String name, List<Long> courseIds,
                                 List<String> memberNames) {}

    public record TimeGroupRef(long id, String name, List<SlotRef> slots, boolean autoFilled) {}

    public record ExistingRuleRef(ConstraintType type, Long classId, Long gradeId,
                                  Long courseId, Long teacherId, Integer dayOfWeek,
                                  Integer periodNo, boolean hard, String activityLabel,
                                  String summary) {}

    public record Context(
            List<TeacherRef> teachers,
            List<CourseRef> courses,
            List<GradeRef> grades,
            List<ClassRef> classes,
            Map<Integer, List<PeriodRef>> periodsByDay,
            List<TeacherGroupRef> teacherGroups,
            List<CourseGroupRef> courseGroups,
            List<TimeGroupRef> timeGroups,
            Set<Long> activeCourseIds,
            Set<ClassCourse> offeredCourses,
            List<ExistingRuleRef> existingRules) {

        public Context {
            teachers = teachers == null ? List.of() : List.copyOf(teachers);
            courses = courses == null ? List.of() : List.copyOf(courses);
            grades = grades == null ? List.of() : List.copyOf(grades);
            classes = classes == null ? List.of() : List.copyOf(classes);
            periodsByDay = periodsByDay == null ? Map.of() : Map.copyOf(periodsByDay);
            teacherGroups = teacherGroups == null ? List.of() : List.copyOf(teacherGroups);
            courseGroups = courseGroups == null ? List.of() : List.copyOf(courseGroups);
            timeGroups = timeGroups == null ? List.of() : List.copyOf(timeGroups);
            activeCourseIds = activeCourseIds == null ? Set.of() : Set.copyOf(activeCourseIds);
            offeredCourses = offeredCourses == null ? Set.of() : Set.copyOf(offeredCourses);
            existingRules = existingRules == null ? List.of() : List.copyOf(existingRules);
        }

        /** Backward-compatible 4-argument constructor for unit tests. */
        public Context(
                List<TeacherRef> teachers,
                List<CourseRef> courses,
                List<ClassRef> classes,
                Map<Integer, List<Integer>> timetable) {
            this(teachers, courses, List.of(), classes, toPeriodRefs(timetable),
                    List.of(), List.of(), List.of(), Set.of(), Set.of(), List.of());
        }

        private static Map<Integer, List<PeriodRef>> toPeriodRefs(Map<Integer, List<Integer>> timetable) {
            if (timetable == null || timetable.isEmpty()) {
                return Map.of();
            }
            Map<Integer, List<PeriodRef>> map = new LinkedHashMap<>();
            timetable.forEach((day, numbers) -> {
                List<PeriodRef> refs = numbers.stream()
                        .sorted()
                        .map(no -> new PeriodRef(day, no, "第" + no + "节", null, null))
                        .toList();
                map.put(day, refs);
            });
            return map;
        }

        public Map<Integer, List<Integer>> timetable() {
            Map<Integer, List<Integer>> map = new LinkedHashMap<>();
            periodsByDay.keySet().stream().sorted().forEach(day -> map.put(day, periodNumbers(day)));
            return map;
        }

        public Set<Integer> days() {
            return periodsByDay.keySet().stream().sorted()
                    .collect(Collectors.toCollection(LinkedHashSet::new));
        }

        public List<Integer> periodNumbers(Integer day) {
            return periodsByDay.getOrDefault(day, List.of()).stream()
                    .map(PeriodRef::periodNo)
                    .toList();
        }

        public boolean hasPeriodNo(int periodNo) {
            return periodsByDay.values().stream()
                    .flatMap(List::stream)
                    .anyMatch(period -> period.periodNo() == periodNo);
        }

        public boolean hasSlot(int day, int periodNo) {
            return periodNumbers(day).contains(periodNo);
        }

        public List<String> activeCourseNames() {
            return courses.stream()
                    .filter(course -> activeCourseIds.contains(course.id()))
                    .map(CourseRef::name)
                    .distinct()
                    .toList();
        }

        public List<String> existingConstraintsSummary() {
            return existingRules.stream()
                    .map(ExistingRuleRef::summary)
                    .filter(StringUtils::hasText)
                    .distinct()
                    .toList();
        }

        /** How many weekdays this semester actually has; 0 when the timetable is empty. */
        public int teachingDayCount() {
            return periodsByDay.size();
        }

        /**
         * How many morning/afternoon halves the timetable actually has. The noon boundary
         * matches the prebuilt 上午/下午 time groups and {@code HalfDay}.
         */
        public int halfDayCount() {
            Set<String> halves = new LinkedHashSet<>();
            periodsByDay.forEach((day, rows) -> {
                for (PeriodRef period : rows) {
                    boolean morning = period.startTime() != null
                            && period.startTime().isBefore(NOON);
                    halves.add(day + ":" + morning);
                }
            });
            return halves.size();
        }

        public Integer morningCutoffOrNull() {
            if (periodsByDay.isEmpty()) {
                return null;
            }
            Integer common = null;
            for (List<PeriodRef> dayPeriods : periodsByDay.values()) {
                int maxMorning = 0;
                for (PeriodRef period : dayPeriods) {
                    if (period.startTime() != null && period.startTime().isBefore(NOON)) {
                        maxMorning = Math.max(maxMorning, period.periodNo());
                    }
                }
                if (maxMorning <= 0) {
                    return null;
                }
                if (common == null) {
                    common = maxMorning;
                } else if (!common.equals(maxMorning)) {
                    return null;
                }
            }
            return common;
        }
    }

    private ConstraintProposalNormalizer() {}

    public static List<ConstraintProposalDto> normalize(
            List<JsonNode> proposals, Context context, String groupPrefix) {
        List<ConstraintProposalDto> normalized = new ArrayList<>();
        for (int index = 0; index < proposals.size(); index++) {
            normalized.add(normalizeOne(
                    proposals.get(index), index + 1, context, groupPrefix));
        }
        return normalized;
    }

    private static ConstraintProposalDto normalizeOne(
            JsonNode node, int index, Context context, String groupPrefix) {
        String proposalId = "p" + index;
        String sourceText = text(node, "sourceText");
        String typeCode = text(node, "type").toUpperCase(Locale.ROOT);
        String explanation = text(node, "explanation");
        String modelStatus = text(node, "status").toUpperCase(Locale.ROOT);
        String modelReason = text(node, "reason");
        String modelEquivNote = text(node, "equivalenceNote");

        ConstraintType type = null;
        try {
            type = !StringUtils.hasText(typeCode) ? null : ConstraintType.valueOf(typeCode);
        } catch (IllegalArgumentException ignored) {
            // handled below as OUT_OF_CAPABILITY
        }
        if (type == null || type.isRetired() || !type.supportsNaturalLanguage()) {
            String reason = !StringUtils.hasText(modelReason)
                    ? "现有约束目录不能精确表达这条要求" : modelReason;
            return diagnosticProposal(proposalId, sourceText, typeCode,
                    type == null ? typeCode : type.getDisplayName(),
                    "INHERIT", type == null || type.isDefaultHard(),
                    type == null || type.isDefaultHard() ? null : type.getDefaultWeight(),
                    UNSUPPORTED, explanation, reason,
                    ProposalDiagnosticCategory.OUT_OF_CAPABILITY,
                    reason, suggestAlternativeForUnsupported(sourceText, typeCode),
                    null, List.of(), List.of());
        }

        if (UNSUPPORTED.equals(modelStatus)) {
            String reason = !StringUtils.hasText(modelReason)
                    ? "现有约束目录不能精确表达这条要求" : modelReason;
            return diagnosticProposal(proposalId, sourceText, type.name(), type.getDisplayName(),
                    "INHERIT", type.isDefaultHard(),
                    type.isDefaultHard() ? null : type.getDefaultWeight(),
                    UNSUPPORTED, explanation, reason,
                    ProposalDiagnosticCategory.OUT_OF_CAPABILITY,
                    reason, suggestAlternativeForUnsupported(sourceText, type.name()),
                    null, List.of(), List.of());
        }

        String strength = normalizeStrength(node, type);
        boolean effectiveHard = type.isHardOnly() || "HARD".equals(strength)
                || ("INHERIT".equals(strength) && type.isDefaultHard());
        Integer effectiveWeight = effectiveHard ? null : type.getDefaultWeight();

        if (INVALID.equals(modelStatus)) {
            String reason = !StringUtils.hasText(modelReason)
                    ? "这条要求与当前学期作息或约束参数不兼容" : modelReason;
            return diagnosticProposal(proposalId, sourceText, type.name(), type.getDisplayName(),
                    strength, effectiveHard, effectiveWeight,
                    INVALID, explanation, reason,
                    ProposalDiagnosticCategory.CONFLICT_WITH_SCHEDULE_OR_RULES,
                    reason, "请核对当前学期作息或约束参数范围并修改后重验。",
                    null, List.of(), buildMissingFieldActions(type, node, context, List.of("days", "periods")));
        }

        // Scope guard before building entries
        String scopeRejection = checkUnsupportedScope(type, node);
        if (scopeRejection != null) {
            return diagnosticProposal(proposalId, sourceText, type.name(), type.getDisplayName(),
                    strength, effectiveHard, effectiveWeight,
                    UNSUPPORTED, explanation, scopeRejection,
                    ProposalDiagnosticCategory.OUT_OF_CAPABILITY,
                    scopeRejection,
                    "请手动调整适用对象，或改用支持年级/行政班收窄的高频课程规则。",
                    null, List.of(), List.of());
        }

        Attempt attempt = new Attempt();
        if (StringUtils.hasText(modelEquivNote)) {
            attempt.equivNotes.add(modelEquivNote);
        }
        String groupKey = type.isSlotGrouped() ? groupPrefix + "-" + proposalId : null;

        buildEntries(type, node, context, attempt, groupKey);

        if (NEEDS_INPUT.equals(modelStatus) && READY.equals(attempt.status)) {
            // Respect explicit model NEEDS_INPUT (e.g., vague "少排一点课") when no
            // automated field check caught it yet.
            String reason = !StringUtils.hasText(modelReason)
                    ? "这条要求还需要补充具体排课条件" : modelReason;
            attempt.missingData(reason, List.of());
        }

        if (READY.equals(attempt.status) && attempt.entries.isEmpty()) {
            attempt.missingData("没有解析出可保存的条件", List.of("days", "periods"));
        }

        if (READY.equals(attempt.status)) {
            String contradiction = ProposalContradictionChecker.check(
                    type, effectiveHard, attempt.entries, context);
            if (contradiction != null) {
                attempt.invalid(contradiction,
                        "请调整时间槽位避开冲突规则，或先在规则页暂停/调整对应的已生效规则。",
                        List.of("days", "periods"));
            }
        }

        if (!READY.equals(attempt.status)) {
            if (attempt.actions.isEmpty()) {
                attempt.actions.addAll(fallbackActions(type, node, context, attempt));
            }
            String category = attempt.diagnosticCategory != null
                    ? attempt.diagnosticCategory.name()
                    : ProposalDiagnosticCategory.MISSING_DATA.name();
            String blocker = StringUtils.hasText(attempt.blockerDetail)
                    ? attempt.blockerDetail : attempt.reason;
            return diagnosticProposal(proposalId, sourceText, type.name(), type.getDisplayName(),
                    strength, effectiveHard, effectiveWeight,
                    attempt.status, explanation, attempt.reason,
                    ProposalDiagnosticCategory.valueOf(category),
                    blocker, attempt.alternativeSuggestion,
                    joinEquiv(attempt.equivNotes),
                    List.copyOf(attempt.candidates),
                    List.copyOf(attempt.actions));
        }

        Map<String, Object> displayParams = attempt.entries.isEmpty()
                ? Map.of() : attempt.entries.get(0).params();
        return new ConstraintProposalDto(
                proposalId, sourceText, type.name(), type.getDisplayName(),
                strength, effectiveHard, effectiveWeight, READY, explanation, "",
                displayParams, List.copyOf(attempt.entries), List.of(),
                null, null, null, joinEquiv(attempt.equivNotes), List.of());
    }

    // ------------------------------------------------------------------ entries

    private static void buildEntries(
            ConstraintType type, JsonNode node, Context context, Attempt attempt,
            String groupKey) {
        switch (type) {
            case CLASS_UNAVAILABLE -> buildClassUnavailable(node, context, attempt, groupKey);
            case COURSE_FIXED_SLOT -> buildCourseFixedSlot(node, context, attempt, groupKey);
            case TEACHER_UNAVAILABLE, TEACHER_PREFERRED_SLOT -> {
                List<TeacherTarget> targets = resolveTeacherTargets(node, context, attempt, true);
                SlotResolution slots = resolveSlots(node, context, attempt);
                emitTeacherSlots(targets, slots, attempt, groupKey);
            }
            case COURSE_UNAVAILABLE -> {
                List<CourseTarget> targets = resolveCourseTargets(node, context, attempt, true);
                ScopeTarget scope = resolveCourseScope(type, node, context, attempt);
                SlotResolution slots = resolveSlots(node, context, attempt);
                emitCourseSlots(targets, scope, slots, attempt, groupKey);
            }
            case TEACHER_DAY_OFF -> {
                List<TeacherTarget> targets = resolveTeacherTargets(node, context, attempt, true);
                List<Integer> days = days(node, context, attempt);
                if (days.isEmpty() && READY.equals(attempt.status)) {
                    attempt.missingData("缺少星期", List.of("days"));
                }
                boolean multi = targets.size() > 1;
                for (TeacherTarget target : targets) {
                    String key = multi && target.groupId() == null
                            ? groupKey + "-t" + target.teacherId() : groupKey;
                    for (Integer day : days) {
                        if (!context.periodsByDay().containsKey(day)) {
                            attempt.invalid("本学期没有周" + day + "的课节", null, List.of("days"));
                            continue;
                        }
                        Map<String, Object> params = new LinkedHashMap<>();
                        target.writeTo(params);
                        params.put("dayOfWeek", day);
                        attempt.entries.add(entry(params, key));
                    }
                }
            }
            case TEACHER_FREE_HALF_DAYS -> buildTeacherFreeTime(
                    type, node, context, attempt, "minFreeHalfDays",
                    "至少无课半天数", context.halfDayCount(), "半天");
            case TEACHER_FREE_FULL_DAYS -> buildTeacherFreeTime(
                    type, node, context, attempt, "minFreeFullDays",
                    "至少完整无课天数", context.teachingDayCount(), "天");
            case TEACHER_HALF_DAY_CONSECUTIVE -> {
                List<TeacherTarget> targets = resolveTeacherTargets(node, context, attempt, false);
                emitTeacherTargets(node, targets, attempt, Map.of());
            }
            case TEACHER_NO_FIRST_PERIOD -> {
                List<TeacherTarget> targets = resolveTeacherTargets(node, context, attempt, true);
                for (TeacherTarget target : targets) {
                    Map<String, Object> params = new LinkedHashMap<>();
                    target.writeTo(params);
                    attempt.entries.add(entry(params, null));
                }
            }
            case SAME_COURSE_ONCE_PER_DAY, PE_LAST_PERIOD_AVOID, COURSE_SPREAD -> {
                List<CourseTarget> targets = resolveCourseTargets(node, context, attempt, false);
                if (targets.isEmpty() && READY.equals(attempt.status)) {
                    attempt.entries.add(entry(new LinkedHashMap<>(), null));
                } else {
                    for (CourseTarget target : targets) {
                        Map<String, Object> params = new LinkedHashMap<>();
                        target.writeTo(params);
                        attempt.entries.add(entry(params, null));
                    }
                }
            }
            case CONSECUTIVE_LESSONS -> {
                List<CourseTarget> targets = resolveCourseTargets(node, context, attempt, true);
                Integer min = number(node, "minConsecutive");
                if (min == null) {
                    attempt.missingData("缺少连排节数", List.of("minConsecutive"));
                } else {
                    validateRange(type, "minConsecutive", min, attempt);
                }
                for (CourseTarget target : targets) {
                    Map<String, Object> params = new LinkedHashMap<>();
                    target.writeTo(params);
                    params.put("minConsecutive", min);
                    attempt.entries.add(entry(params, null));
                }
            }
            case MAIN_SUBJECT_MORNING -> {
                List<CourseTarget> targets = resolveCourseTargets(node, context, attempt, true);
                ScopeTarget scope = resolveCourseScope(type, node, context, attempt);
                Integer before = number(node, "beforePeriodNo");
                if (before == null) {
                    Integer inferred = context.morningCutoffOrNull();
                    if (inferred != null && inferred >= 2 && inferred <= 8) {
                        before = inferred;
                        attempt.equivNotes.add("已按本学期作息上午第1–" + inferred + "节自动换算截止节次为第 " + inferred + " 节");
                    } else {
                        attempt.missingData("请补充「上午截止节次」", List.of("beforePeriodNo"));
                    }
                } else {
                    validateRange(type, "beforePeriodNo", before, attempt);
                }
                if (before != null && !context.hasPeriodNo(before)) {
                    attempt.invalid("上午截止第" + before + "节不在本学期作息内", null, List.of("beforePeriodNo"));
                }
                for (CourseTarget target : targets) {
                    Map<String, Object> params = new LinkedHashMap<>();
                    target.writeTo(params);
                    scope.writeTo(params);
                    params.put("beforePeriodNo", before);
                    attempt.entries.add(entry(params, null));
                }
            }
            default -> {
                if (type.isScopedThreshold()) {
                    buildThreshold(type, node, context, attempt);
                } else {
                    attempt.entries.add(entry(new LinkedHashMap<>(), null));
                }
            }
        }
    }

    /**
     * Emits one entry per teacher target. With no teacher named at all the rule applies
     * to every teacher, which is stored as a single entry without a teacherId. When a
     * teacher/group was named but could not be resolved, no entry is emitted: the
     * diagnostic already asks the user to choose, and an empty entry would silently
     * widen the rule to the whole staff.
     */
    private static void emitTeacherTargets(
            JsonNode node, List<TeacherTarget> targets, Attempt attempt,
            Map<String, Object> extra) {
        if (targets.isEmpty() && !hasTeacherTarget(node)) {
            attempt.entries.add(entry(new LinkedHashMap<>(extra), null));
            return;
        }
        for (TeacherTarget target : targets) {
            Map<String, Object> params = new LinkedHashMap<>(extra);
            target.writeTo(params);
            attempt.entries.add(entry(params, null));
        }
    }

    private static boolean hasTeacherTarget(JsonNode node) {
        return node.hasNonNull("teacherId")
                || node.hasNonNull("teacherGroupId")
                || StringUtils.hasText(text(node, "teacherName"))
                || StringUtils.hasText(text(node, "teacherGroupName"))
                || !strings(node, "teacherNames").isEmpty();
    }

    /**
     * "At least N free half-days" and "at least N whole free days" share this builder.
     * The number is mandatory; the target may be one teacher, one group, or nobody
     * (every teacher).
     */
    private static void buildTeacherFreeTime(
            ConstraintType type, JsonNode node, Context context, Attempt attempt,
            String field, String label, int totalUnits, String unitLabel) {
        List<TeacherTarget> targets = resolveTeacherTargets(node, context, attempt, false);
        Integer amount = number(node, field);
        if (amount == null) {
            attempt.missingData("缺少" + label, List.of(field));
            return;
        }
        validateRange(type, field, amount, attempt);
        if (totalUnits > 0 && amount > totalUnits) {
            attempt.invalid("本学期只有 " + totalUnits + " 个" + unitLabel
                            + "，不能要求 " + amount + " 个" + unitLabel + "无课",
                    "请把数量调整到 1–" + totalUnits + "。", List.of(field));
        }
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put(field, amount);
        emitTeacherTargets(node, targets, attempt, extra);
    }

    private static void buildClassUnavailable(
            JsonNode node, Context context, Attempt attempt, String groupKey) {
        String activityLabel = text(node, "activityLabel");
        if (StringUtils.hasText(activityLabel) && activityLabel.length() > MAX_ACTIVITY_LABEL) {
            attempt.invalid("活动名称不能超过 " + MAX_ACTIVITY_LABEL + " 个字符",
                    "请缩短活动名称至 30 字以内", List.of("activityLabel"));
        }

        NoClassTargets targets = resolveNoClassTargets(node, context, attempt);
        SlotResolution slots = resolveSlots(node, context, attempt);

        if (StringUtils.hasText(activityLabel) && attempt.equivNotes.isEmpty()
                && READY.equals(attempt.status)) {
            attempt.equivNotes.add("固定活动占位（活动名称：「" + activityLabel
                    + "」），将在对应课表与导出文件中印出");
        }
        if (targets.classIds().isEmpty()) {
            // Whole school (empty list sentinel means whole school; rejection already flagged if invalid)
            emitNoClassEntries(Collections.singletonList(null), slots, activityLabel, attempt, groupKey, false);
        } else {
            emitNoClassEntries(targets.classIds(), slots, activityLabel, attempt, groupKey, targets.perClassGroup());
        }
    }

    private record NoClassTargets(List<Long> classIds, boolean perClassGroup) {}

    private static void emitNoClassEntries(
            List<Long> classIds,
            SlotResolution slots,
            String activityLabel,
            Attempt attempt,
            String groupKey,
            boolean perClassGroup) {
        for (Long classId : classIds) {
            String key = perClassGroup && classId != null ? groupKey + "-c" + classId : groupKey;
            if (slots.timeGroupId() != null) {
                Map<String, Object> params = new LinkedHashMap<>();
                if (classId != null) {
                    params.put("classId", classId);
                }
                params.put("timeGroupId", slots.timeGroupId());
                if (StringUtils.hasText(activityLabel)) {
                    params.put("activityLabel", activityLabel);
                }
                attempt.entries.add(entry(params, key));
            } else {
                for (int[] slot : slots.slots()) {
                    Map<String, Object> params = new LinkedHashMap<>();
                    if (classId != null) {
                        params.put("classId", classId);
                    }
                    params.put("dayOfWeek", slot[0]);
                    params.put("periodNo", slot[1]);
                    if (StringUtils.hasText(activityLabel)) {
                        params.put("activityLabel", activityLabel);
                    }
                    attempt.entries.add(entry(params, key));
                }
            }
        }
    }

    private static NoClassTargets resolveNoClassTargets(
            JsonNode node, Context context, Attempt attempt) {
        boolean hasClass = node.has("classId") && !node.get("classId").isNull()
                || StringUtils.hasText(text(node, "className"))
                || !strings(node, "classNames").isEmpty();
        boolean hasGrade = node.has("gradeId") && !node.get("gradeId").isNull()
                || StringUtils.hasText(text(node, "gradeName"));
        boolean hasExcept = !integers(node, "exceptClassIds").isEmpty()
                || !strings(node, "exceptClassNames").isEmpty();

        if ((hasClass && hasGrade) || (hasClass && hasExcept) || (hasGrade && hasExcept)) {
            attempt.invalid("不能同时指定行政班、年级或排除班级", null, List.of("classId"));
            return new NoClassTargets(List.of(), false);
        }
        if (hasExcept) {
            Set<Long> excluded = new LinkedHashSet<>();
            for (Integer id : integers(node, "exceptClassIds")) {
                if (context.classes().stream().anyMatch(c -> c.id() == id.longValue())) {
                    excluded.add(id.longValue());
                } else {
                    attempt.missingDefinition("找不到排除的行政班 #" + id, List.of("exceptClassIds"));
                }
            }
            for (String name : strings(node, "exceptClassNames")) {
                Long id = resolveClassName(name, context, attempt);
                if (id != null) {
                    excluded.add(id);
                }
            }
            List<Long> remaining = context.classes().stream()
                    .map(ClassRef::id)
                    .filter(id -> !excluded.contains(id))
                    .toList();
            if (remaining.isEmpty() && READY.equals(attempt.status)) {
                attempt.invalid("排除所有行政班后没有剩余生效班级", null, List.of("exceptClassIds"));
            } else if (!excluded.isEmpty() && !remaining.isEmpty()) {
                String excludedLabel = context.classes().stream()
                        .filter(c -> excluded.contains(c.id()))
                        .map(ClassRef::name)
                        .collect(Collectors.joining("、"));
                attempt.equivNotes.add("全校范围排除「" + excludedLabel + "」，共作用于其余 " + remaining.size() + " 个行政班");
            }
            // Whole-school-minus-exceptions shares ONE groupKey so FixedActivityResolver
            // and compiler.ts preserve the "全校除了..." semantics.
            return new NoClassTargets(
                    remaining.size() == context.classes().size() ? List.of() : remaining, false);
        }
        if (hasGrade) {
            Long gradeId = resolveGradeId(node, context, attempt);
            if (gradeId == null) {
                return new NoClassTargets(List.of(), false);
            }
            List<Long> gradeClasses = context.classes().stream()
                    .filter(c -> Objects.equals(c.gradeId(), gradeId))
                    .map(ClassRef::id)
                    .toList();
            if (gradeClasses.isEmpty()) {
                attempt.missingData("所选年级下暂无行政班", List.of("classId"));
                return new NoClassTargets(List.of(), false);
            }
            String gradeName = context.grades().stream()
                    .filter(g -> g.id() == gradeId).map(GradeRef::name).findFirst().orElse("");
            attempt.equivNotes.add("按年级「" + gradeName + "」展开为下属 " + gradeClasses.size() + " 个行政班");
            return new NoClassTargets(gradeClasses, true);
        }
        if (hasClass) {
            List<Long> classIds = new ArrayList<>();
            Long explicitId = longVal(node, "classId");
            if (explicitId != null) {
                if (context.classes().stream().anyMatch(c -> c.id() == explicitId)) {
                    classIds.add(explicitId);
                } else {
                    attempt.missingDefinition("找不到行政班 #" + explicitId, List.of("classId"));
                }
            }
            for (String name : strings(node, "classNames")) {
                Long id = resolveClassName(name, context, attempt);
                if (id != null && !classIds.contains(id)) {
                    classIds.add(id);
                }
            }
            String className = text(node, "className");
            if (explicitId == null && StringUtils.hasText(className)) {
                Long id = resolveClassName(className, context, attempt);
                if (id != null && !classIds.contains(id)) {
                    classIds.add(id);
                }
            }
            return new NoClassTargets(classIds, true);
        }
        return new NoClassTargets(List.of(), false);
    }

    private static void buildCourseFixedSlot(
            JsonNode node, Context context, Attempt attempt, String groupKey) {
        ScopeTarget scope = resolveCourseScope(ConstraintType.COURSE_FIXED_SLOT, node, context, attempt);
        SlotResolution slots = resolveSlots(node, context, attempt);

        // If slots themselves are INVALID (e.g. period 99 or retired section), that error takes priority.
        if (INVALID.equals(attempt.status)) {
            return;
        }

        String rawCourseName = text(node, "courseName");
        Long explicitCourseId = longVal(node, "courseId");
        Long explicitGroupId = longVal(node, "courseGroupId");
        String courseGroupName = text(node, "courseGroupName");

        // Handle group or concrete course active-assignment existence (dual-path routing)
        if (explicitGroupId != null || StringUtils.hasText(courseGroupName)) {
            List<CourseTarget> targets = resolveCourseTargets(node, context, attempt, true);
            if (!READY.equals(attempt.status)) {
                return;
            }
            CourseGroupRef group = targets.isEmpty() || targets.get(0).groupId() == null ? null
                    : context.courseGroups().stream()
                    .filter(g -> g.id() == targets.get(0).groupId()).findFirst().orElse(null);
            boolean anyActive = group != null && group.courseIds().stream()
                    .anyMatch(context.activeCourseIds()::contains);
            if (!anyActive) {
                emitDualPathFixedActivity(
                        StringUtils.hasText(courseGroupName) ? courseGroupName : group.name(),
                        scope, slots, attempt);
                return;
            }
            emitCourseSlots(targets, scope, slots, attempt, groupKey);
            return;
        }

        if (explicitCourseId == null && !StringUtils.hasText(rawCourseName)
                && strings(node, "courseNames").isEmpty()) {
            attempt.missingData("缺少课程", List.of("courseId"));
            return;
        }

        // Single concrete course check: check ambiguity first, then activeCourseIds!
        if (explicitCourseId == null && StringUtils.hasText(rawCourseName)
                && strings(node, "courseNames").isEmpty()) {
            // If rawCourseName matches a CourseGroup, route via CourseGroup
            CourseGroupRef matchedGroup = findCourseGroup(rawCourseName, context);
            if (matchedGroup != null) {
                boolean anyActive = matchedGroup.courseIds().stream()
                        .anyMatch(context.activeCourseIds()::contains);
                if (!anyActive) {
                    emitDualPathFixedActivity(matchedGroup.name(), scope, slots, attempt);
                    return;
                }
                emitCourseSlots(List.of(CourseTarget.ofGroup(matchedGroup.id())),
                        scope, slots, attempt, groupKey);
                return;
            }
            List<Named> exactCourses = context.courses().stream()
                    .filter(c -> c.name().equals(rawCourseName.trim()))
                    .map(c -> new Named(c.id(), c.name()))
                    .toList();
            if (exactCourses.size() > 1) {
                attempt.candidates.add(new ProposalCandidateDto("courseId", "课程",
                        exactCourses.stream().map(c -> new ObjectOptionDto(c.id(), c.name())).toList()));
                attempt.missingDefinition("课程「" + rawCourseName + "」有多个同名对象，请选择", List.of("courseId"));
                return;
            }
            if (exactCourses.isEmpty() || !context.activeCourseIds().contains(exactCourses.get(0).id())) {
                emitDualPathFixedActivity(rawCourseName.trim(), scope, slots, attempt);
                return;
            }
            if (!READY.equals(attempt.status)) {
                return;
            }
            long courseId = exactCourses.get(0).id();
            attempt.equivNotes.add("任课表已开设「" + rawCourseName.trim() + "」，采用槽位锚定语义（未开设该课程的行政班不受强加）");
            emitCourseSlots(List.of(CourseTarget.ofCourse(courseId)), scope, slots, attempt, groupKey);
            return;
        }

        List<CourseTarget> targets = resolveCourseTargets(node, context, attempt, true);
        if (!READY.equals(attempt.status)) {
            return;
        }
        List<CourseTarget> inactive = targets.stream()
                .filter(t -> t.courseId() != null && !context.activeCourseIds().contains(t.courseId()))
                .toList();
        if (!inactive.isEmpty()) {
            String missingName = context.courses().stream()
                    .filter(c -> Objects.equals(c.id(), inactive.get(0).courseId()))
                    .map(CourseRef::name)
                    .findFirst()
                    .orElse(rawCourseName);
            emitDualPathFixedActivity(missingName, scope, slots, attempt);
            return;
        }
        emitCourseSlots(targets, scope, slots, attempt, groupKey);
    }

    private static void emitDualPathFixedActivity(
            String courseName,
            ScopeTarget scope,
            SlotResolution slots,
            Attempt attempt) {
        String label = courseName.length() > MAX_ACTIVITY_LABEL
                ? courseName.substring(0, MAX_ACTIVITY_LABEL) : courseName;
        String reason = "当前学期任课表中还没有「" + courseName + "」课程的授课任务，无法生成课程固排";
        attempt.status = NEEDS_INPUT;
        attempt.diagnosticCategory = ProposalDiagnosticCategory.MISSING_DATA;
        attempt.reason = reason;
        attempt.blockerDetail = reason;
        attempt.alternativeSuggestion = "若该活动不占教师任课课时（仅作为课表占位印出），建议一键转为「固定活动占位」；"
                + "若需排入教师授课课时，请先去任课表建课。";

        Map<String, Object> convertPayload = new LinkedHashMap<>();
        convertPayload.put("targetType", ConstraintType.CLASS_UNAVAILABLE.name());
        convertPayload.put("activityLabel", label);
        if (slots.timeGroupId() != null) {
            convertPayload.put("timeGroupId", slots.timeGroupId());
        } else if (!slots.slots().isEmpty()) {
            List<Integer> days = slots.slots().stream().map(s -> s[0]).distinct().toList();
            List<Integer> periods = slots.slots().stream().map(s -> s[1]).distinct().toList();
            convertPayload.put("days", days);
            convertPayload.put("periods", periods);
        }
        if (scope.gradeId() != null) {
            convertPayload.put("gradeId", scope.gradeId());
        }
        if (scope.classId() != null) {
            convertPayload.put("classId", scope.classId());
        }

        attempt.actions.clear();
        attempt.actions.add(new ProposalActionDto(
                ProposalActionKind.CONVERT_TO_FIXED_ACTIVITY.name(),
                "转为「固定活动占位」（课表/PDF 直接印出「" + label + "」）",
                null, null, List.of(), convertPayload));
        attempt.actions.add(new ProposalActionDto(
                ProposalActionKind.KEEP_GUIDANCE.name(),
                "保留提示，稍后去任课表先建课",
                null, null, List.of(), Map.of("courseName", courseName)));
    }

    private static void buildThreshold(
            ConstraintType type, JsonNode node, Context context, Attempt attempt) {
        ConstraintType.ThresholdScope threshold = type.thresholdScope();
        String objectField = threshold.objectField();
        List<Map<String, Object>> targets = new ArrayList<>();

        if ("teacherId".equals(objectField)) {
            for (TeacherTarget t : resolveTeacherTargets(node, context, attempt, false)) {
                Map<String, Object> m = new LinkedHashMap<>();
                t.writeTo(m);
                targets.add(m);
            }
        } else if ("classId".equals(objectField)) {
            Long classId = optionalClass(node, context, attempt);
            if (classId != null) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("classId", classId);
                targets.add(m);
            }
        } else if ("courseId".equals(objectField)) {
            for (CourseTarget c : resolveCourseTargets(node, context, attempt, false)) {
                Map<String, Object> m = new LinkedHashMap<>();
                c.writeTo(m);
                targets.add(m);
            }
        }

        ScopeTarget courseScope = type == ConstraintType.COURSE_MAX_PER_DAY
                ? resolveCourseScope(type, node, context, attempt)
                : ScopeTarget.empty();

        Integer value = number(node, threshold.valueField());
        if (value == null) {
            String label = type.getParams().stream()
                    .filter(param -> param.name().equals(threshold.valueField()))
                    .map(Param::label).findFirst().orElse(threshold.valueField());
            attempt.missingData("缺少「" + label + "」", List.of(threshold.valueField()));
        } else {
            validateRange(type, threshold.valueField(), value, attempt);
        }

        if (targets.isEmpty()) {
            Map<String, Object> params = new LinkedHashMap<>();
            courseScope.writeTo(params);
            params.put(threshold.valueField(), value);
            attempt.entries.add(entry(params, null));
        } else {
            for (Map<String, Object> target : targets) {
                Map<String, Object> params = new LinkedHashMap<>(target);
                courseScope.writeTo(params);
                params.put(threshold.valueField(), value);
                attempt.entries.add(entry(params, null));
            }
        }
    }

    private static void emitTeacherSlots(
            List<TeacherTarget> targets,
            SlotResolution slots,
            Attempt attempt,
            String groupKey) {
        boolean multi = targets.size() > 1;
        for (TeacherTarget target : targets) {
            String key = multi && target.groupId() == null
                    ? groupKey + "-t" + target.teacherId() : groupKey;
            if (slots.timeGroupId() != null) {
                Map<String, Object> params = new LinkedHashMap<>();
                target.writeTo(params);
                params.put("timeGroupId", slots.timeGroupId());
                attempt.entries.add(entry(params, key));
            } else {
                for (int[] slot : slots.slots()) {
                    Map<String, Object> params = new LinkedHashMap<>();
                    target.writeTo(params);
                    params.put("dayOfWeek", slot[0]);
                    params.put("periodNo", slot[1]);
                    attempt.entries.add(entry(params, key));
                }
            }
        }
    }

    private static void emitCourseSlots(
            List<CourseTarget> targets,
            ScopeTarget scope,
            SlotResolution slots,
            Attempt attempt,
            String groupKey) {
        boolean multi = targets.size() > 1;
        for (CourseTarget target : targets) {
            String key = multi && target.groupId() == null
                    ? groupKey + "-c" + target.courseId() : groupKey;
            if (slots.timeGroupId() != null) {
                Map<String, Object> params = new LinkedHashMap<>();
                target.writeTo(params);
                scope.writeTo(params);
                params.put("timeGroupId", slots.timeGroupId());
                attempt.entries.add(entry(params, key));
            } else {
                for (int[] slot : slots.slots()) {
                    Map<String, Object> params = new LinkedHashMap<>();
                    target.writeTo(params);
                    scope.writeTo(params);
                    params.put("dayOfWeek", slot[0]);
                    params.put("periodNo", slot[1]);
                    attempt.entries.add(entry(params, key));
                }
            }
        }
    }

    // ------------------------------------------------------------------ slots

    private record SlotResolution(Long timeGroupId, List<int[]> slots) {
        static SlotResolution ofGroup(long tgId) {
            return new SlotResolution(tgId, List.of());
        }

        static SlotResolution ofSlots(List<int[]> slots) {
            return new SlotResolution(null, slots);
        }
    }

    private static SlotResolution resolveSlots(
            JsonNode node, Context context, Attempt attempt) {
        if (StringUtils.hasText(text(node, "section"))
                || !integers(node, "sectionOrdinals").isEmpty()) {
            attempt.invalid("不支持按上午/下午/晚自习描述课节，请直接给出节次",
                    "请直接填写具体星期与课节序号。", List.of("days", "periods"));
            return SlotResolution.ofSlots(List.of());
        }

        List<Integer> explicitPeriods = integers(node, "periods");
        Integer singlePeriod = integer(node, "periodNo");
        boolean hasExplicitPeriods = !explicitPeriods.isEmpty() || singlePeriod != null;

        Long explicitTimeGroupId = longVal(node, "timeGroupId");
        String timeGroupName = text(node, "timeGroupName");
        String halfDay = text(node, "halfDay");
        if (!StringUtils.hasText(halfDay)) {
            halfDay = text(node, "timeWindow");
        }
        String groupOrWindow = StringUtils.hasText(timeGroupName) ? timeGroupName : halfDay;

        if (!hasExplicitPeriods && (explicitTimeGroupId != null || StringUtils.hasText(groupOrWindow))) {
            return resolveTimeGroupOrHalfDay(
                    explicitTimeGroupId, groupOrWindow, node, context, attempt);
        }

        Set<Integer> days = allDays(node) ? context.days()
                : new LinkedHashSet<>(days(node, context, attempt));
        if (days.isEmpty() && READY.equals(attempt.status)) {
            attempt.missingData("缺少星期", List.of("days"));
        }
        if (!hasExplicitPeriods && READY.equals(attempt.status)) {
            attempt.missingData("缺少课节", List.of("periods"));
        }

        Set<String> seen = new LinkedHashSet<>();
        List<int[]> slots = new ArrayList<>();
        for (Integer day : days) {
            if (!context.periodsByDay().containsKey(day)) {
                attempt.invalid("本学期没有周" + day + "的课节", null, List.of("days"));
                continue;
            }
            List<Integer> periodNos = new ArrayList<>();
            if (!explicitPeriods.isEmpty()) {
                periodNos.addAll(explicitPeriods);
            } else if (singlePeriod != null) {
                periodNos.add(singlePeriod);
            }
            for (Integer periodNo : new LinkedHashSet<>(periodNos)) {
                if (periodNo == null) {
                    continue;
                }
                if (!context.hasSlot(day, periodNo)) {
                    attempt.invalid("周" + day + "第" + periodNo + "节不在本学期作息内",
                            "请核对当前学期作息表并修改为有效课节。", List.of("periods"));
                    continue;
                }
                if (seen.add(day + "-" + periodNo)) {
                    slots.add(new int[]{day, periodNo});
                }
            }
        }
        return SlotResolution.ofSlots(slots);
    }

    private static SlotResolution resolveTimeGroupOrHalfDay(
            Long explicitId, String label, JsonNode node, Context context, Attempt attempt) {
        boolean explicitDaysSet = !allDays(node)
                && (!integers(node, "days").isEmpty() || integer(node, "dayOfWeek") != null);
        List<Integer> requestedDays = explicitDaysSet ? days(node, context, attempt) : List.of();

        TimeGroupRef group = null;
        if (explicitId != null) {
            group = context.timeGroups().stream()
                    .filter(g -> g.id() == explicitId).findFirst().orElse(null);
            if (group == null) {
                attempt.missingDefinition("时间分组不存在: #" + explicitId, List.of("days", "periods"));
                return SlotResolution.ofSlots(List.of());
            }
        } else if (StringUtils.hasText(label)) {
            String normalized = normalizeHalfDayName(label);
            group = context.timeGroups().stream()
                    .filter(g -> g.name().equals(label) || g.name().equals(normalized))
                    .findFirst().orElse(null);
        }

        if (group != null) {
            if (group.slots().isEmpty()) {
                attempt.missingData("时间分组「" + group.name() + "」当前没有成员课节", List.of("days", "periods"));
                return SlotResolution.ofSlots(List.of());
            }
            if (!explicitDaysSet) {
                attempt.equivNotes.add("已关联时间分组「" + group.name() + "」（共 " + group.slots().size() + " 个课节）");
                return SlotResolution.ofGroup(group.id());
            }
            Set<Integer> daySet = new LinkedHashSet<>(requestedDays);
            List<int[]> filtered = new ArrayList<>();
            for (SlotRef slot : group.slots()) {
                if (daySet.contains(slot.dayOfWeek())
                        && context.hasSlot(slot.dayOfWeek(), slot.periodNo())) {
                    filtered.add(new int[]{slot.dayOfWeek(), slot.periodNo()});
                }
            }
            if (filtered.isEmpty()) {
                for (Integer d : requestedDays) {
                    if (!context.periodsByDay().containsKey(d)) {
                        attempt.invalid("本学期没有周" + d + "的课节", null, List.of("days"));
                        return SlotResolution.ofSlots(List.of());
                    }
                }
                attempt.invalid("时间分组「" + group.name() + "」在指定星期内没有课节", null, List.of("days", "periods"));
                return SlotResolution.ofSlots(List.of());
            }
            attempt.equivNotes.add("已按时间分组「" + group.name() + "」展开指定星期为 "
                    + filtered.size() + " 个具体课节");
            return SlotResolution.ofSlots(filtered);
        }

        // Fallback to startTime/endTime for standard half-day words when TimeGroup isn't present
        String halfDayKey = normalizeHalfDayKey(label);
        if (halfDayKey == null) {
            attempt.missingDefinition("未找到名为「" + label + "」的时间分组", List.of("days", "periods"));
            return SlotResolution.ofSlots(List.of());
        }
        Set<Integer> targetDays = explicitDaysSet
                ? new LinkedHashSet<>(requestedDays) : context.days();
        if (targetDays.isEmpty()) {
            attempt.missingData("缺少星期", List.of("days"));
            return SlotResolution.ofSlots(List.of());
        }
        List<int[]> slots = new ArrayList<>();
        for (Integer day : targetDays) {
            if (!context.periodsByDay().containsKey(day)) {
                attempt.invalid("本学期没有周" + day + "的课节", null, List.of("days"));
                continue;
            }
            for (PeriodRef period : context.periodsByDay().getOrDefault(day, List.of())) {
                if (matchesHalfDay(period, halfDayKey)) {
                    slots.add(new int[]{day, period.periodNo()});
                }
            }
        }
        if (slots.isEmpty() && READY.equals(attempt.status)) {
            attempt.invalid("当前学期作息中没有匹配「" + label + "」的课节", null, List.of("days", "periods"));
            return SlotResolution.ofSlots(List.of());
        }
        attempt.equivNotes.add("已按作息起止时间将「" + label + "」换算为 " + slots.size() + " 个具体课节");
        return SlotResolution.ofSlots(slots);
    }

    private static String normalizeHalfDayName(String label) {
        if (!StringUtils.hasText(label)) {
            return "";
        }
        return switch (label.trim().toUpperCase(Locale.ROOT)) {
            case "MORNING", "AM", "上午" -> "上午";
            case "AFTERNOON", "PM", "下午" -> "下午";
            case "EVENING", "晚自习", "晚上" -> "晚自习";
            default -> label.trim();
        };
    }

    private static String normalizeHalfDayKey(String label) {
        if (!StringUtils.hasText(label)) {
            return null;
        }
        return switch (label.trim().toUpperCase(Locale.ROOT)) {
            case "MORNING", "AM", "上午" -> "MORNING";
            case "AFTERNOON", "PM", "下午" -> "AFTERNOON";
            case "EVENING", "晚自习", "晚上" -> "EVENING";
            default -> null;
        };
    }

    private static boolean matchesHalfDay(PeriodRef period, String halfDayKey) {
        if (period.startTime() == null) {
            return false;
        }
        return switch (halfDayKey) {
            case "MORNING" -> period.startTime().isBefore(NOON);
            case "AFTERNOON" -> !period.startTime().isBefore(NOON) && period.startTime().isBefore(EVENING);
            case "EVENING" -> !period.startTime().isBefore(EVENING);
            default -> false;
        };
    }

    private static boolean allDays(JsonNode node) {
        return node.path("allDays").asBoolean(false);
    }

    private static List<Integer> days(JsonNode node, Context context, Attempt attempt) {
        List<Integer> days = integers(node, "days");
        Integer single = integer(node, "dayOfWeek");
        if (single != null && !days.contains(single)) {
            days.add(single);
        }
        for (Integer day : days) {
            if (day == null || day < 1 || day > 7) {
                attempt.invalid("星期必须是 1-7: " + day, null, List.of("days"));
            }
        }
        return days.stream().filter(Objects::nonNull).distinct().toList();
    }

    // ------------------------------------------------------------------ scopes & targets

    private static String checkUnsupportedScope(ConstraintType type, JsonNode node) {
        boolean hasClass = (node.has("classId") && !node.get("classId").isNull())
                || StringUtils.hasText(text(node, "className"))
                || !strings(node, "classNames").isEmpty();
        boolean hasGrade = (node.has("gradeId") && !node.get("gradeId").isNull())
                || StringUtils.hasText(text(node, "gradeName"));
        boolean hasExcept = !integers(node, "exceptClassIds").isEmpty()
                || !strings(node, "exceptClassNames").isEmpty();

        if (type == ConstraintType.CLASS_UNAVAILABLE) {
            return null;
        }
        if (type == ConstraintType.CLASS_MAX_PER_DAY) {
            if (hasGrade || hasExcept) {
                return "「" + type.getDisplayName() + "」暂不支持按年级或排除班级设置，请指定具体行政班或留空作为全局默认";
            }
            return null;
        }
        if (type.supportsCourseScopeNarrowing()) {
            if (hasExcept) {
                return "「" + type.getDisplayName() + "」不支持排除个别班级，请改为全校、指定年级或指定行政班";
            }
            return null;
        }
        if (hasClass || hasGrade || hasExcept) {
            String targetName = StringUtils.hasText(text(node, "className"))
                    ? text(node, "className") : text(node, "gradeName");
            return "「" + type.getDisplayName() + "」不支持按行政班或年级限定范围"
                    + (StringUtils.hasText(targetName) ? "，未把「" + targetName + "」的要求扩大为全校范围" : "")
                    + "；请手动设置或改用支持范围收窄的规则";
        }
        return null;
    }

    private record ScopeTarget(Long gradeId, Long classId) {
        static ScopeTarget empty() {
            return new ScopeTarget(null, null);
        }

        void writeTo(Map<String, Object> params) {
            if (gradeId != null) {
                params.put("gradeId", gradeId);
            }
            if (classId != null) {
                params.put("classId", classId);
            }
        }
    }

    private static ScopeTarget resolveCourseScope(
            ConstraintType type, JsonNode node, Context context, Attempt attempt) {
        if (!type.supportsCourseScopeNarrowing()) {
            return ScopeTarget.empty();
        }
        Long explicitGradeId = longVal(node, "gradeId");
        Long explicitClassId = longVal(node, "classId");
        String gradeName = text(node, "gradeName");
        String className = text(node, "className");

        boolean hasGrade = explicitGradeId != null || StringUtils.hasText(gradeName);
        boolean hasClass = explicitClassId != null || StringUtils.hasText(className);
        if (hasGrade && hasClass) {
            attempt.invalid("年级与行政班范围不能同时指定，请只保留其中一个或均留空表示全校",
                    null, List.of("gradeId", "classId"));
            return ScopeTarget.empty();
        }
        if (hasGrade) {
            Long gradeId = explicitGradeId != null
                    ? validateGradeId(explicitGradeId, context, attempt)
                    : resolveGradeName(gradeName, context, attempt);
            return new ScopeTarget(gradeId, null);
        }
        if (hasClass) {
            Long classId = explicitClassId != null
                    ? validateClassId(explicitClassId, context, attempt)
                    : resolveClassName(className, context, attempt);
            return new ScopeTarget(null, classId);
        }
        return ScopeTarget.empty();
    }

    private record TeacherTarget(Long teacherId, Long groupId) {
        static TeacherTarget ofTeacher(long id) {
            return new TeacherTarget(id, null);
        }

        static TeacherTarget ofGroup(long id) {
            return new TeacherTarget(null, id);
        }

        void writeTo(Map<String, Object> params) {
            if (groupId != null) {
                params.put("teacherGroupId", groupId);
            } else if (teacherId != null) {
                params.put("teacherId", teacherId);
            }
        }
    }

    private record CourseTarget(Long courseId, Long groupId) {
        static CourseTarget ofCourse(long id) {
            return new CourseTarget(id, null);
        }

        static CourseTarget ofGroup(long id) {
            return new CourseTarget(null, id);
        }

        void writeTo(Map<String, Object> params) {
            if (groupId != null) {
                params.put("courseGroupId", groupId);
            } else if (courseId != null) {
                params.put("courseId", courseId);
            }
        }
    }

    private static List<TeacherTarget> resolveTeacherTargets(
            JsonNode node, Context context, Attempt attempt, boolean required) {
        Long groupId = longVal(node, "teacherGroupId");
        String groupName = text(node, "teacherGroupName");
        Long teacherId = longVal(node, "teacherId");
        List<String> teacherNames = strings(node, "teacherNames");
        String teacherName = text(node, "teacherName");

        if (groupId != null) {
            TeacherGroupRef ref = context.teacherGroups().stream()
                    .filter(g -> g.id() == groupId).findFirst().orElse(null);
            if (ref == null) {
                attempt.missingDefinition("找不到教师分组 #" + groupId, List.of("teacherGroupId"));
                return List.of();
            }
            if (ref.teacherIds().isEmpty()) {
                attempt.missingData("教师分组「" + ref.name() + "」下暂无成员教师", List.of("teacherGroupId"));
                return List.of();
            }
            attempt.equivNotes.add("已关联教师分组「" + ref.name() + "」（"
                    + String.join("、", ref.memberNames()) + "）");
            return List.of(TeacherTarget.ofGroup(ref.id()));
        }
        if (StringUtils.hasText(groupName)) {
            TeacherGroupRef ref = findTeacherGroup(groupName, context);
            if (ref == null) {
                attempt.missingRuleGroup("未找到名为「" + groupName + "」的教师规则分组；系统不会从姓名中猜人",
                        "TEACHER", groupName);
                return List.of();
            }
            if (ref.teacherIds().isEmpty()) {
                attempt.missingData("教师分组「" + ref.name() + "」下暂无成员教师", List.of("teacherGroupId"));
                return List.of();
            }
            attempt.equivNotes.add("已关联教师分组「" + ref.name() + "」（"
                    + String.join("、", ref.memberNames()) + "）");
            return List.of(TeacherTarget.ofGroup(ref.id()));
        }
        if (teacherId != null) {
            if (context.teachers().stream().noneMatch(t -> t.id() == teacherId)) {
                attempt.missingDefinition("找不到教师 #" + teacherId, List.of("teacherId"));
                return List.of();
            }
            return List.of(TeacherTarget.ofTeacher(teacherId));
        }
        if (!teacherNames.isEmpty()) {
            List<TeacherTarget> resolved = new ArrayList<>();
            List<Named> options = context.teachers().stream()
                    .map(t -> new Named(t.id(), t.name())).toList();
            for (String name : teacherNames) {
                Long id = resolveNamed("teacherId", "教师", name, options, attempt, true);
                if (id != null) {
                    resolved.add(TeacherTarget.ofTeacher(id));
                }
            }
            return resolved;
        }
        if (StringUtils.hasText(teacherName)) {
            List<Named> options = context.teachers().stream()
                    .map(t -> new Named(t.id(), t.name())).toList();
            // Check exact/prefix teacher match first; if zero matches and matches a TeacherGroup, bind the group!
            TeacherGroupRef groupFallback = findTeacherGroup(teacherName, context);
            if (groupFallback != null && !hasTeacherCandidate(teacherName, options)) {
                if (groupFallback.teacherIds().isEmpty()) {
                    attempt.missingData("教师分组「" + groupFallback.name() + "」下暂无成员教师",
                            List.of("teacherGroupId"));
                    return List.of();
                }
                attempt.equivNotes.add("已匹配教师分组「" + groupFallback.name() + "」（"
                        + String.join("、", groupFallback.memberNames()) + "）");
                return List.of(TeacherTarget.ofGroup(groupFallback.id()));
            }
            Long id = resolveNamed("teacherId", "教师", teacherName, options, attempt, true);
            return id == null ? List.of() : List.of(TeacherTarget.ofTeacher(id));
        }
        if (required) {
            attempt.missingData("缺少教师", List.of("teacherId"));
        }
        return List.of();
    }

    private static List<CourseTarget> resolveCourseTargets(
            JsonNode node, Context context, Attempt attempt, boolean required) {
        Long groupId = longVal(node, "courseGroupId");
        String groupName = text(node, "courseGroupName");
        Long courseId = longVal(node, "courseId");
        List<String> courseNames = strings(node, "courseNames");
        String courseName = text(node, "courseName");

        if (groupId != null) {
            CourseGroupRef ref = context.courseGroups().stream()
                    .filter(g -> g.id() == groupId).findFirst().orElse(null);
            if (ref == null) {
                attempt.missingDefinition("找不到课程分组 #" + groupId, List.of("courseGroupId"));
                return List.of();
            }
            if (ref.courseIds().isEmpty()) {
                attempt.missingData("课程分组「" + ref.name() + "」下暂无成员课程", List.of("courseGroupId"));
                return List.of();
            }
            attempt.equivNotes.add("已关联课程分组「" + ref.name() + "」（"
                    + String.join("、", ref.memberNames()) + "）");
            return List.of(CourseTarget.ofGroup(ref.id()));
        }
        if (StringUtils.hasText(groupName)) {
            CourseGroupRef ref = findCourseGroup(groupName, context);
            if (ref == null) {
                attempt.missingRuleGroup("未找到名为「" + groupName + "」的课程规则分组",
                        "COURSE", groupName);
                return List.of();
            }
            if (ref.courseIds().isEmpty()) {
                attempt.missingData("课程分组「" + ref.name() + "」下暂无成员课程", List.of("courseGroupId"));
                return List.of();
            }
            attempt.equivNotes.add("已关联课程分组「" + ref.name() + "」（"
                    + String.join("、", ref.memberNames()) + "）");
            return List.of(CourseTarget.ofGroup(ref.id()));
        }
        if (courseId != null) {
            if (context.courses().stream().noneMatch(c -> c.id() == courseId)) {
                attempt.missingDefinition("找不到课程 #" + courseId, List.of("courseId"));
                return List.of();
            }
            return List.of(CourseTarget.ofCourse(courseId));
        }
        if (!courseNames.isEmpty()) {
            List<CourseTarget> resolved = new ArrayList<>();
            List<Named> options = context.courses().stream()
                    .map(c -> new Named(c.id(), c.name())).toList();
            for (String name : courseNames) {
                Long id = resolveNamed("courseId", "课程", name, options, attempt, false);
                if (id != null) {
                    resolved.add(CourseTarget.ofCourse(id));
                }
            }
            return resolved;
        }
        if (StringUtils.hasText(courseName)) {
            List<Named> options = context.courses().stream()
                    .map(c -> new Named(c.id(), c.name())).toList();
            CourseGroupRef groupFallback = findCourseGroup(courseName, context);
            if (groupFallback != null && options.stream().noneMatch(o -> o.name().equals(courseName.trim()))) {
                if (groupFallback.courseIds().isEmpty()) {
                    attempt.missingData("课程分组「" + groupFallback.name() + "」下暂无成员课程",
                            List.of("courseGroupId"));
                    return List.of();
                }
                attempt.equivNotes.add("已匹配课程分组「" + groupFallback.name() + "」（"
                        + String.join("、", groupFallback.memberNames()) + "）");
                return List.of(CourseTarget.ofGroup(groupFallback.id()));
            }
            Long id = resolveNamed("courseId", "课程", courseName, options, attempt, false);
            return id == null ? List.of() : List.of(CourseTarget.ofCourse(id));
        }
        if (required) {
            attempt.missingData("缺少课程", List.of("courseId"));
        }
        return List.of();
    }

    private static TeacherGroupRef findTeacherGroup(String name, Context context) {
        String trimmed = name.trim();
        return context.teacherGroups().stream()
                .filter(g -> g.name().equals(trimmed))
                .findFirst().orElse(null);
    }

    private static CourseGroupRef findCourseGroup(String name, Context context) {
        String trimmed = name.trim();
        return context.courseGroups().stream()
                .filter(g -> g.name().equals(trimmed))
                .findFirst().orElse(null);
    }

    private static boolean hasTeacherCandidate(String spoken, List<Named> options) {
        String name = spoken.trim();
        if (options.stream().anyMatch(o -> o.name().equals(name))) {
            return true;
        }
        if (name.endsWith("老师") && name.length() > 2) {
            String prefix = name.substring(0, name.length() - 2);
            return options.stream().anyMatch(o -> o.name().startsWith(prefix));
        }
        return false;
    }

    private static Long optionalClass(JsonNode node, Context context, Attempt attempt) {
        Long explicit = longVal(node, "classId");
        if (explicit != null) {
            return validateClassId(explicit, context, attempt);
        }
        String name = text(node, "className");
        return !StringUtils.hasText(name) ? null : resolveClassName(name, context, attempt);
    }

    private static Long resolveClassName(String name, Context context, Attempt attempt) {
        return resolveNamed("classId", "行政班", name,
                context.classes().stream().map(c -> new Named(c.id(), c.name())).toList(),
                attempt, false);
    }

    private static Long resolveGradeId(JsonNode node, Context context, Attempt attempt) {
        Long explicit = longVal(node, "gradeId");
        if (explicit != null) {
            return validateGradeId(explicit, context, attempt);
        }
        String gradeName = text(node, "gradeName");
        return !StringUtils.hasText(gradeName) ? null : resolveGradeName(gradeName, context, attempt);
    }

    private static Long resolveGradeName(String name, Context context, Attempt attempt) {
        return resolveNamed("gradeId", "年级", name,
                context.grades().stream().map(g -> new Named(g.id(), g.name())).toList(),
                attempt, false);
    }

    private static Long validateClassId(long classId, Context context, Attempt attempt) {
        if (context.classes().stream().noneMatch(c -> c.id() == classId)) {
            attempt.missingDefinition("找不到行政班 #" + classId, List.of("classId"));
            return null;
        }
        return classId;
    }

    private static Long validateGradeId(long gradeId, Context context, Attempt attempt) {
        if (context.grades().stream().noneMatch(g -> g.id() == gradeId)) {
            attempt.missingDefinition("找不到年级 #" + gradeId, List.of("gradeId"));
            return null;
        }
        return gradeId;
    }

    private record Named(long id, String name) {}

    private static Long resolveNamed(
            String field, String label, String spoken, List<Named> objects,
            Attempt attempt, boolean allowTeacherSuffix) {
        String name = spoken.trim();
        List<Named> exact = objects.stream()
                .filter(object -> object.name().equals(name))
                .toList();
        if (exact.size() == 1) {
            return exact.get(0).id();
        }
        if (exact.size() > 1) {
            List<ObjectOptionDto> opts = exact.stream()
                    .map(object -> new ObjectOptionDto(object.id(), object.name())).toList();
            attempt.candidates.add(new ProposalCandidateDto(field, label, opts));
            attempt.missingCandidate(label + "「" + name + "」有多个同名对象，请选择", field, label, opts);
            return null;
        }
        if (allowTeacherSuffix && name.endsWith("老师") && name.length() > 2) {
            String prefix = name.substring(0, name.length() - 2);
            List<Named> matches = objects.stream()
                    .filter(object -> object.name().startsWith(prefix))
                    .toList();
            if (matches.size() == 1) {
                return matches.get(0).id();
            }
            if (matches.size() > 1) {
                List<ObjectOptionDto> opts = matches.stream()
                        .map(object -> new ObjectOptionDto(object.id(), object.name())).toList();
                attempt.candidates.add(new ProposalCandidateDto(field, label, opts));
                attempt.missingCandidate(label + "「" + name + "」对应多位教师，请选择", field, label, opts);
                return null;
            }
        }
        attempt.missingDefinition("找不到" + label + "「" + name + "」", List.of(field));
        return null;
    }

    // ------------------------------------------------------------------ values & diagnostics

    private static void validateRange(
            ConstraintType type, String field, Integer value, Attempt attempt) {
        Param param = type.getParams().stream()
                .filter(candidate -> candidate.name().equals(field))
                .findFirst().orElse(null);
        if (param == null) {
            return;
        }
        if (param.min() != null && value < param.min()) {
            attempt.invalid(param.label() + "不能小于 " + param.min(),
                    "请填写 " + param.min() + "–" + param.max() + " 之间的整数。", List.of(field));
        }
        if (param.max() != null && value > param.max()) {
            attempt.invalid(param.label() + "不能大于 " + param.max(),
                    "请填写 " + param.min() + "–" + param.max() + " 之间的整数。", List.of(field));
        }
    }

    private static List<ProposalActionDto> fallbackActions(
            ConstraintType type, JsonNode node, Context context, Attempt attempt) {
        if (!attempt.missingFields.isEmpty()) {
            return buildMissingFieldActions(type, node, context, attempt.missingFields);
        }
        return List.of();
    }

    private static List<ProposalActionDto> buildMissingFieldActions(
            ConstraintType type, JsonNode node, Context context, List<String> missingFields) {
        if (missingFields == null || missingFields.isEmpty()) {
            return List.of();
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        List<Integer> days = integers(node, "days");
        if (!days.isEmpty()) {
            payload.put("days", days);
        }
        payload.put("availableDays", List.copyOf(context.days()));
        if (!days.isEmpty() && context.periodsByDay().containsKey(days.get(0))) {
            payload.put("availablePeriods", context.periodNumbers(days.get(0)));
        } else {
            payload.put("availablePeriods", context.periodsByDay().values().stream()
                    .flatMap(List::stream).map(PeriodRef::periodNo).distinct().sorted().toList());
        }
        return List.of(new ProposalActionDto(
                ProposalActionKind.FILL_MISSING_FIELDS.name(),
                "原地补齐缺失条件并重验",
                null, null, missingFields, payload));
    }

    private static String suggestAlternativeForUnsupported(String sourceText, String typeCode) {
        if (StringUtils.hasText(sourceText)
                && (sourceText.contains("操场") || sourceText.contains("实验室")
                        || sourceText.contains("教室") || sourceText.contains("场地"))) {
            return "系统当前不维护教室/操场实体及并发容量上限；可通过「课程禁排时段」或「课程一天最多 N 节」错开相关课程节次。";
        }
        if ("COURSE_REQUIRED_ROOM_TYPE".equals(typeCode) || "ROOM_CONFLICT".equals(typeCode)) {
            return "系统当前已下线教室与场地并发限制；可通过「课程禁排时段」或「课程一天最多 N 节」错开班级上课时间。";
        }
        return "系统当前约束目录暂不支持该表达；请尝试拆分为教师/课程/行政班禁排、课程固排或每日上限规则。";
    }

    // ------------------------------------------------------------------ json helpers

    private static ConstraintProposalDto diagnosticProposal(
            String proposalId, String sourceText, String type, String typeName,
            String strength, boolean effectiveHard, Integer effectiveWeight,
            String status, String explanation, String reason,
            ProposalDiagnosticCategory category, String blockerDetail,
            String alternativeSuggestion, String equivalenceNote,
            List<ProposalCandidateDto> candidates, List<ProposalActionDto> actions) {
        return new ConstraintProposalDto(
                proposalId, sourceText, type, typeName, strength, effectiveHard,
                effectiveWeight, status, explanation, reason == null ? "" : reason,
                Map.of(), List.of(), candidates,
                category == null ? null : category.name(),
                blockerDetail, alternativeSuggestion, equivalenceNote, actions);
    }

    private static ProposalEntryDto entry(Map<String, Object> params, String groupKey) {
        return new ProposalEntryDto(params, groupKey, true, null, null);
    }

    private static String normalizeStrength(JsonNode node, ConstraintType type) {
        String raw = text(node, "strength").toUpperCase(Locale.ROOT);
        if (type.isHardOnly() && "SOFT".equals(raw)) {
            return "HARD";
        }
        if ("HARD".equals(raw) || "SOFT".equals(raw)) {
            return raw;
        }
        return "INHERIT";
    }

    private static String joinEquiv(List<String> notes) {
        if (notes == null || notes.isEmpty()) {
            return null;
        }
        List<String> distinct = notes.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .distinct()
                .toList();
        return distinct.isEmpty() ? null : String.join("；", distinct);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? "" : value.asText("").trim();
    }

    private static Long longVal(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        if (value.isNumber()) {
            return value.asLong();
        }
        try {
            String raw = value.asText().trim();
            return StringUtils.hasText(raw) ? Long.parseLong(raw) : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Integer integer(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        if (value.isNumber()) {
            return value.asInt();
        }
        try {
            String raw = value.asText().trim();
            return StringUtils.hasText(raw) ? Integer.parseInt(raw) : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Integer number(JsonNode node, String field) {
        Integer direct = integer(node, field);
        if (direct != null) {
            return direct;
        }
        return integer(node.path("values"), field);
    }

    private static List<Integer> integers(JsonNode node, String field) {
        List<Integer> values = new ArrayList<>();
        JsonNode array = node.path(field);
        if (array.isArray()) {
            array.forEach(item -> {
                if (item.isNumber()) {
                    values.add(item.asInt());
                } else {
                    try {
                        String raw = item.asText().trim();
                        if (StringUtils.hasText(raw)) {
                            values.add(Integer.parseInt(raw));
                        }
                    } catch (NumberFormatException ignored) {
                        // caller reports missing/invalid condition
                    }
                }
            });
        }
        return values;
    }

    private static List<String> strings(JsonNode node, String field) {
        List<String> values = new ArrayList<>();
        JsonNode array = node.path(field);
        if (array.isArray()) {
            array.forEach(item -> {
                String text = item.asText("").trim();
                if (StringUtils.hasText(text)) {
                    values.add(text);
                }
            });
        }
        return values;
    }

    private static final class Attempt {
        String status = READY;
        String reason = "";
        ProposalDiagnosticCategory diagnosticCategory;
        String blockerDetail;
        String alternativeSuggestion;
        final List<String> equivNotes = new ArrayList<>();
        final List<String> missingFields = new ArrayList<>();
        final List<ProposalEntryDto> entries = new ArrayList<>();
        final List<ProposalCandidateDto> candidates = new ArrayList<>();
        final List<ProposalActionDto> actions = new ArrayList<>();

        void missingData(String message, List<String> fields) {
            if (!INVALID.equals(status)) {
                status = NEEDS_INPUT;
                reason = message;
                if (diagnosticCategory == null) {
                    diagnosticCategory = ProposalDiagnosticCategory.MISSING_DATA;
                    blockerDetail = message;
                    alternativeSuggestion = "请在卡片内补齐缺失信息后重验（不重复调用模型）。";
                }
                if (fields != null) {
                    fields.stream().filter(f -> !missingFields.contains(f)).forEach(missingFields::add);
                }
            }
        }

        void missingDefinition(String message, List<String> fields) {
            if (!INVALID.equals(status)) {
                status = NEEDS_INPUT;
                reason = message;
                diagnosticCategory = ProposalDiagnosticCategory.MISSING_DEFINITION_OR_AMBIGUOUS;
                blockerDetail = message;
                alternativeSuggestion = "请确认对象名称或在卡片内重新指定具体对象/分组。";
                if (fields != null) {
                    fields.stream().filter(f -> !missingFields.contains(f)).forEach(missingFields::add);
                }
            }
        }

        void missingCandidate(String message, String field, String label, List<ObjectOptionDto> options) {
            if (!INVALID.equals(status)) {
                status = NEEDS_INPUT;
                reason = message;
                diagnosticCategory = ProposalDiagnosticCategory.MISSING_DEFINITION_OR_AMBIGUOUS;
                blockerDetail = message;
                alternativeSuggestion = "请在下方候选列表中直接选择目标" + label + "。";
                actions.add(new ProposalActionDto(
                        ProposalActionKind.PICK_CANDIDATE.name(),
                        "选择目标" + label + "并重验",
                        null, null, List.of(field),
                        Map.of("field", field, "options", options)));
            }
        }

        void missingRuleGroup(String message, String groupType, String suggestedName) {
            if (!INVALID.equals(status)) {
                status = NEEDS_INPUT;
                reason = message;
                diagnosticCategory = ProposalDiagnosticCategory.MISSING_DEFINITION_OR_AMBIGUOUS;
                blockerDetail = message;
                alternativeSuggestion = "可在卡片内直接勾选成员创建「" + suggestedName + "」分组，创建后立即重验。";
                actions.add(new ProposalActionDto(
                        ProposalActionKind.CREATE_RULE_GROUP.name(),
                        "创建「" + suggestedName + "」" + ("TEACHER".equals(groupType) ? "教师" : "课程") + "分组并重验",
                        groupType, suggestedName, List.of(),
                        Map.of("groupType", groupType, "suggestedName", suggestedName)));
            }
        }

        void invalid(String message, String alternative, List<String> fields) {
            status = INVALID;
            reason = message;
            diagnosticCategory = ProposalDiagnosticCategory.CONFLICT_WITH_SCHEDULE_OR_RULES;
            blockerDetail = message;
            alternativeSuggestion = StringUtils.hasText(alternative)
                    ? alternative : "请核对当前学期作息及已生效规则后修正参数并重验。";
            if (fields != null) {
                fields.stream().filter(f -> !missingFields.contains(f)).forEach(missingFields::add);
            }
        }
    }
}
