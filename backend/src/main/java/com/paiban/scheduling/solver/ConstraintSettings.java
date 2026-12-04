package com.paiban.scheduling.solver;
import org.springframework.util.StringUtils;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paiban.scheduling.domain.ConstraintConfig;
import com.paiban.scheduling.domain.ConstraintEntry;
import com.paiban.scheduling.domain.ConstraintType;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Immutable snapshot of the enabled constraints for one solve or validation.
 *
 * <p>Since the ticket-14 revision of ADR-0028 the type row keeps the switch and the
 * <em>defaults</em> (hard/soft, soft weight), while every requirement may pause itself
 * and override either default. A requirement is one user-managed rule: for the
 * slot-grouped types it spans several rows (one per expanded slot) joined by
 * {@code groupKey}; for every other type a row is its own requirement.
 *
 * <p>Every reader asks this class the same questions, so the solver, draft check,
 * publication readiness, substitution planner/verifier and the read-only CLI cannot
 * disagree about which rule is in force:
 *
 * <ul>
 *   <li>{@link #match} — the strongest control among the requirements that match one
 *       violation fact (hard wins, otherwise the highest soft weight). One fact scored
 *       through this method is counted once, never once per overlapping requirement.</li>
 *   <li>{@link #limitOrNull} and {@link #thresholdControl} — the exception that replaces
 *       the global default for one object, together with its own hard/soft choice.</li>
 * </ul>
 */
public final class ConstraintSettings {

    /**
     * Marks a snapshot row that {@code RuleGroupExpander} produced from a group
     * reference. It never reaches the database (the snapshot is in-memory only); it
     * exists so threshold resolution can tell a group rule from a single-object rule
     * and honour "single object > group > global" instead of whichever row happened to
     * be stored first (ticket 08 review, Hark P1-2).
     */
    public static final String GROUP_EXPANDED = "__groupExpanded";

    /**
     * One active row: its requirement key (null for a stand-alone row), the effective
     * controls after resolving the entry override against the type default, and its
     * parameters.
     */
    public record EntryRule(String group, boolean hard, int weight, Map<String, Object> params) {}

    /** One user-managed requirement: rows that share a group key, with one control. */
    public record Requirement(boolean hard, int weight, List<Map<String, Object>> entries) {

        public Requirement {
            entries = List.copyOf(entries);
        }

        public Control control() {
            return hard ? new Control(true, 0) : new Control(false, weight);
        }
    }

    /** What one matched fact must do: block hard or cost {@code weight} soft points. */
    public record Control(boolean hard, int weight) {}

    /** One enabled type: its defaults plus the requirements currently in force. */
    public record Rule(boolean hard, int weight, List<Requirement> requirements) {

        public Rule {
            requirements = List.copyOf(requirements);
        }
    }

    private final Map<ConstraintType, Rule> rules;
    private final boolean defaultSpread;
    /** Distinct weekdays that actually have periods; 0 when the caller supplied no timetable. */
    private final int teachingDays;
    /** Distinct (weekday, morning/afternoon) pairs that actually have periods. */
    private final int halfDayCount;

    private ConstraintSettings(Map<ConstraintType, Rule> rules, boolean defaultSpread) {
        this(rules, defaultSpread, 0, 0);
    }

    private ConstraintSettings(
            Map<ConstraintType, Rule> rules, boolean defaultSpread,
            int teachingDays, int halfDayCount) {
        this.rules = rules;
        this.defaultSpread = defaultSpread;
        this.teachingDays = teachingDays;
        this.halfDayCount = halfDayCount;
    }

    public static ConstraintSettings defaults() {
        Map<ConstraintType, Rule> rules = new EnumMap<>(ConstraintType.class);
        for (ConstraintType type : List.of(
                ConstraintType.TEACHER_CONFLICT,
                ConstraintType.CLASS_CONFLICT)) {
            rules.put(type, new Rule(true, 100, List.of()));
        }
        return new ConstraintSettings(rules, false);
    }

    /** Legacy shape: one parameter map per type, no entry rows. */
    public static ConstraintSettings from(List<ConstraintConfig> configs, ObjectMapper mapper) {
        return from(configs, List.of(), mapper);
    }

    /**
     * Builds the snapshot from the type-level rows plus their entry rows.
     *
     * <p>An entry-backed type has no legacy fallback: "no active rows" means "not
     * configured" and never "every target". A paused row is simply absent from the
     * snapshot, which is what makes pausing preserve the content without evaluating it.
     */
    public static ConstraintSettings from(
            List<ConstraintConfig> configs, List<ConstraintEntry> entries, ObjectMapper mapper) {
        Map<String, List<ConstraintEntry>> entriesByType = groupEntries(entries);
        Map<ConstraintType, Rule> rules = new EnumMap<>(ConstraintType.class);
        for (ConstraintConfig config : configs) {
            if (!config.isEnabled() || config.getDeletedAt() != null) {
                continue;
            }
            ConstraintType type;
            try {
                type = ConstraintType.valueOf(config.getType());
            } catch (IllegalArgumentException ex) {
                // A code the catalogue no longer knows is kept in the database but must
                // never influence evaluation or the fingerprint (ticket 09, Q6).
                continue;
            }
            List<EntryRule> active = activeEntries(type, config, entriesByType, mapper);
            if (type.isHardOnly() && (!config.isHard() || active.stream().anyMatch(entry -> !entry.hard()))) {
                throw new IllegalArgumentException(type.getDisplayName() + "必须是硬约束，不能改为尽量");
            }
            if (active.isEmpty() && !type.isEntryBacked()) {
                Map<String, Object> legacy = readParams(config.getParamsJson(), mapper);
                if (!legacy.isEmpty()) {
                    active = List.of(new EntryRule(
                            null, config.isHard(), config.getWeight(), legacy));
                }
            }
            rules.put(type, new Rule(config.isHard(), config.getWeight(), requirementsOf(active)));
        }
        // The two system invariants are always on and always hard. A missing, paused or
        // soft-deleted row must not silently disable conflict detection (ticket 03:
        // 系统自带，不能关); this is also why every snapshot's fingerprint carries them.
        for (ConstraintType type : List.of(
                ConstraintType.TEACHER_CONFLICT,
                ConstraintType.CLASS_CONFLICT)) {
            rules.put(type, new Rule(true, 100, List.of()));
        }
        return new ConstraintSettings(rules, false);
    }

    /** Whether solver-only baseline spread and daily load balance soft penalties are active. */
    public boolean defaultSpread() {
        return defaultSpread;
    }

    /** Distinct weekdays that actually have periods; 0 when no timetable was supplied. */
    public int teachingDays() {
        return teachingDays;
    }

    /** Distinct morning/afternoon halves that actually have periods. */
    public int halfDayCount() {
        return halfDayCount;
    }

    /** Attaches the timetable's real size so "free half-days / full days" rules can count. */
    public ConstraintSettings withTimeGrid(int teachingDays, int halfDayCount) {
        int days = Math.max(0, teachingDays);
        int halves = Math.max(0, halfDayCount);
        if (this.teachingDays == days && this.halfDayCount == halves) {
            return this;
        }
        return new ConstraintSettings(rules, defaultSpread, days, halves);
    }

    /** Returns a snapshot sharing these rules with {@code defaultSpread} toggled. */
    public ConstraintSettings withDefaultSpread(boolean enabled) {
        return this.defaultSpread == enabled
                ? this
                : new ConstraintSettings(rules, enabled, teachingDays, halfDayCount);
    }

    /** Shared by scoring, draft edits, publication and dated substitutions. */
    public boolean classUnavailable(Long classId, int dayOfWeek, int periodNo) {
        return match(ConstraintType.CLASS_UNAVAILABLE,
                entry -> ConstraintEntryMatcher.classSlot(entry, classId, dayOfWeek, periodNo)) != null;
    }

    private static List<EntryRule> activeEntries(
            ConstraintType type, ConstraintConfig config,
            Map<String, List<ConstraintEntry>> entriesByType, ObjectMapper mapper) {
        List<ConstraintEntry> rows = new ArrayList<>(
                entriesByType.getOrDefault(type.name(), List.of()));
        rows.sort(Comparator.comparing(ConstraintEntry::getId,
                Comparator.nullsLast(Comparator.naturalOrder())));
        List<EntryRule> active = new ArrayList<>();
        for (ConstraintEntry row : rows) {
            // A deleted row is in the recycle bin, not paused: it must not be evaluated
            // or change the fingerprint, exactly like a row that was never saved.
            if (!row.isEnabled() || row.getDeletedAt() != null) {
                continue;
            }
            Map<String, Object> params = readParams(row.getParamsJson(), mapper);
            // An empty map is a real entry only for an entry-backed type whose target is
            // optional: the explicit "every course / the sport class" row.
            if (params.isEmpty() && !type.isEntryBacked()) {
                continue;
            }
            boolean hard = row.getHard() != null ? row.getHard() : config.isHard();
            int weight = row.getWeight() != null ? row.getWeight() : config.getWeight();
            String group = row.getGroupKey() == null || !StringUtils.hasText(row.getGroupKey())
                    ? null : row.getGroupKey().trim();
            active.add(new EntryRule(group, hard, Math.max(0, Math.min(100, weight)), params));
        }
        return active;
    }

    /**
     * Groups active rows into requirements. Rows sharing a group key are one
     * requirement; an ungrouped row is its own. Save-time validation keeps the controls
     * inside a group identical, so "any hard, else highest weight" is only the tolerant
     * reading of a legacy or hand-edited configuration — never how a saved group behaves.
     */
    private static List<Requirement> requirementsOf(List<EntryRule> entries) {
        Map<String, List<EntryRule>> grouped = new LinkedHashMap<>();
        int index = 0;
        for (EntryRule entry : entries) {
            String key = entry.group() == null ? "row#" + index++ : "group#" + entry.group();
            grouped.computeIfAbsent(key, ignored -> new ArrayList<>()).add(entry);
        }
        List<Requirement> requirements = new ArrayList<>();
        for (List<EntryRule> group : grouped.values()) {
            boolean hard = group.stream().anyMatch(EntryRule::hard);
            int weight = group.stream()
                    .filter(entry -> !entry.hard())
                    .mapToInt(EntryRule::weight)
                    .max()
                    .orElse(0);
            requirements.add(new Requirement(hard, weight,
                    group.stream().map(EntryRule::params).toList()));
        }
        return requirements;
    }

    private static Map<String, List<ConstraintEntry>> groupEntries(List<ConstraintEntry> entries) {
        Map<String, List<ConstraintEntry>> byType = new LinkedHashMap<>();
        for (ConstraintEntry entry : entries == null ? List.<ConstraintEntry>of() : entries) {
            if (entry.getType() == null) {
                continue;
            }
            byType.computeIfAbsent(entry.getType(), key -> new ArrayList<>()).add(entry);
        }
        return byType;
    }

    private static Map<String, Object> readParams(String json, ObjectMapper mapper) {
        if (json == null || !StringUtils.hasText(json)) {
            return Map.of();
        }
        try {
            return mapper.readValue(json, new TypeReference<Map<String, Object>>() {});
        } catch (Exception ignored) {
            return Map.of();
        }
    }

    public boolean enabled(ConstraintType type) {
        return rules.containsKey(type);
    }

    /** The type-level default hard/soft choice (a requirement may override it). */
    public boolean hard(ConstraintType type) {
        Rule rule = rules.get(type);
        return rule != null && rule.hard();
    }

    /** The type-level default soft weight (a requirement may override it). */
    public int weight(ConstraintType type) {
        Rule rule = rules.get(type);
        return rule == null ? 0 : rule.weight();
    }

    /** Every active parameter row of the type, in stored order. */
    public List<Map<String, Object>> entries(ConstraintType type) {
        Rule rule = rules.get(type);
        if (rule == null) {
            return List.of();
        }
        List<Map<String, Object>> flattened = new ArrayList<>();
        rule.requirements().forEach(requirement -> flattened.addAll(requirement.entries()));
        return List.copyOf(flattened);
    }

    /** The requirements of one type, in stored order. */
    public List<Requirement> requirements(ConstraintType type) {
        Rule rule = rules.get(type);
        return rule == null ? List.of() : rule.requirements();
    }

    /**
     * The control of a type that carries no requirement rows (the single switches).
     * Null for an entry-backed type: "no rows" means not configured, and inventing the
     * type default would evaluate a rule the user never wrote.
     */
    public Control control(ConstraintType type) {
        Rule rule = rules.get(type);
        if (rule == null || type.isEntryBacked()) {
            return null;
        }
        return new Control(rule.hard(), rule.weight());
    }

    /**
     * The strongest control among the requirements whose rows match one violation fact:
     * hard if any matching requirement is hard, otherwise the highest soft weight.
     *
     * <p>A requirement matches when <em>any</em> of its rows matches, which is how a
     * card that expanded into several slots still counts the same fact once. Returns
     * null when no requirement matches, i.e. the rule is not in force for that fact.
     */
    public Control match(ConstraintType type, Predicate<Map<String, Object>> entryMatches) {
        Rule rule = rules.get(type);
        if (rule == null) {
            return null;
        }
        boolean matched = false;
        boolean hard = false;
        int weight = -1;
        for (Requirement requirement : rule.requirements()) {
            boolean hit = false;
            for (Map<String, Object> entry : requirement.entries()) {
                if (entryMatches.test(entry)) {
                    hit = true;
                    break;
                }
            }
            if (!hit) {
                continue;
            }
            matched = true;
            if (requirement.hard()) {
                hard = true;
            } else {
                weight = Math.max(weight, requirement.weight());
            }
        }
        if (!matched) {
            return null;
        }
        return hard ? new Control(true, 0) : new Control(false, weight);
    }

    /** One minimum requirement for a teacher: the number and the control of the same row set. */
    public record Minimum(int value, Control control) {}

    /**
     * The minimum that applies to one teacher for {@code type}, using the same
     * specificity rule as thresholds: a concrete teacher row replaces a group row, and
     * a group row replaces the global row. Within the winning level a hard requirement
     * wins over every soft one, otherwise the highest soft weight wins; the largest
     * number is the strictest because these rules are lower bounds ("at least N free
     * half-days"). A blank {@code teacherId} means every teacher.
     */
    public Minimum minimumFor(ConstraintType type, Long teacherId, String valueField) {
        Rule rule = rules.get(type);
        if (rule == null) {
            return null;
        }
        int bestTier = Integer.MAX_VALUE;
        for (Requirement requirement : rule.requirements()) {
            for (Map<String, Object> entry : requirement.entries()) {
                if (ConstraintEntryMatcher.teacherOrAll(entry, teacherId)
                        && intValue(entry.get(valueField)) != null) {
                    bestTier = Math.min(bestTier, minimumTier(entry));
                }
            }
        }
        if (bestTier == Integer.MAX_VALUE) {
            return null;
        }
        boolean hard = false;
        int weight = -1;
        for (Requirement requirement : rule.requirements()) {
            if (minimumInTier(requirement, teacherId, valueField, bestTier) == null) {
                continue;
            }
            if (requirement.hard()) {
                hard = true;
            } else {
                weight = Math.max(weight, requirement.weight());
            }
        }
        int best = -1;
        for (Requirement requirement : rule.requirements()) {
            if (hard ? !requirement.hard() : requirement.weight() != weight) {
                continue;
            }
            Integer value = minimumInTier(requirement, teacherId, valueField, bestTier);
            if (value != null) {
                best = Math.max(best, value);
            }
        }
        if (best < 0) {
            return null;
        }
        return new Minimum(best, hard ? new Control(true, 0) : new Control(false, weight));
    }

    /** 0 = one concrete teacher, 1 = a teacher group, 2 = every teacher. */
    private static int minimumTier(Map<String, Object> entry) {
        if (entry.get(ConstraintParams.TEACHER_ID) == null) {
            return 2;
        }
        return isGroupExpanded(entry) ? 1 : 0;
    }

    private static Integer minimumInTier(
            Requirement requirement, Long teacherId, String valueField, int tier) {
        Integer best = null;
        for (Map<String, Object> entry : requirement.entries()) {
            if (minimumTier(entry) != tier
                    || !ConstraintEntryMatcher.teacherOrAll(entry, teacherId)) {
                continue;
            }
            Integer value = intValue(entry.get(valueField));
            if (value != null && (best == null || value > best)) {
                best = value;
            }
        }
        return best;
    }

    /**
     * True when any active entry targets the given course: a blank {@code courseId}
     * means "every course". Entries are combined with OR, so an "all courses" entry
     * overlapping a specific one still matches the course exactly once.
     */
    public boolean matchesCourse(ConstraintType type, Long courseId) {
        for (Map<String, Object> entry : entries(type)) {
            Long configured = ConstraintParams.courseId(entry);
            if (configured == null || configured.equals(courseId)) {
                return true;
            }
        }
        return false;
    }

    /** The scoped value of one field for a course-targeted type; null when no entry matches. */
    public Integer courseScalar(ConstraintType type, Long courseId, String field) {
        for (Map<String, Object> entry : entries(type)) {
            if (Objects.equals(ConstraintParams.courseId(entry), courseId)) {
                return intValue(entry.get(field));
            }
        }
        return null;
    }

    /** The text value of one field for a course-targeted type; null when no entry matches. */
    public String courseText(ConstraintType type, Long courseId, String field) {
        for (Map<String, Object> entry : entries(type)) {
            if (Objects.equals(ConstraintParams.courseId(entry), courseId)) {
                Object value = entry.get(field);
                return value == null ? null : value.toString();
            }
        }
        return null;
    }

    /**
     * The effective threshold for one object of a scoped threshold type:
     *
     * <pre>
     * single-object rule, else group rule, else global default, else no limit at all
     * </pre>
     *
     * <p>Several live rules may target the same object once a group is expanded (a
     * teacher's own cap plus a group cap, or two overlapping groups). The selection is
     * deterministic: a specific rule wins over a group rule regardless of strength,
     * and among rules of the same level the <em>smallest</em> value wins — every
     * threshold is an upper bound, so the smallest is the strictest. Equal values keep
     * hard over soft, then the first one in stored order. See
     * {@link #thresholdFor(ConstraintType, Long)}; {@link #thresholdControl} reads the
     * same selection, so the number and its control can never come from different rows.
     *
     * <p>"No limit at all" is a real answer: an exceptions-only configuration never
     * invents a default for the objects it did not list.
     */
    public Integer limitOrNull(ConstraintType type, Long objectId) {
        if (type == ConstraintType.COURSE_MAX_PER_DAY) {
            return courseLimitOrNull(objectId, null, null);
        }
        ThresholdSelection selection = thresholdFor(type, objectId);
        return selection == null ? null : selection.value();
    }

    /**
     * The control that belongs to the threshold actually selected for this object. It is
     * resolved together with the value in {@link #thresholdFor(ConstraintType, Long)}, so
     * a group rule's smaller number is never paired with a specific rule's control. The
     * global is never layered back on top of a replacing exception (ticket-14 spec:
     * 先替代再判重叠).
     */
    public Control thresholdControl(ConstraintType type, Long objectId) {
        if (type == ConstraintType.COURSE_MAX_PER_DAY) {
            return courseThresholdControl(objectId, null, null);
        }
        ThresholdSelection selection = thresholdFor(type, objectId);
        return selection == null ? null : selection.control();
    }

    /**
     * Effective {@code COURSE_MAX_PER_DAY} limit for a concrete {@code (course, class, grade)}
     * bucket, resolved by strict 5-tier precedence:
     * {@code concrete(course+class) > concrete(course+grade) > concrete(course) > courseGroup(depth) > global}.
     */
    public Integer courseLimitOrNull(Long courseId, Long classId, Long gradeId) {
        ThresholdSelection selection = courseThresholdFor(courseId, classId, gradeId);
        return selection == null ? null : selection.value();
    }

    /** Control paired with {@link #courseLimitOrNull(Long, Long, Long)}. */
    public Control courseThresholdControl(Long courseId, Long classId, Long gradeId) {
        ThresholdSelection selection = courseThresholdFor(courseId, classId, gradeId);
        return selection == null ? null : selection.control();
    }

    /** True when {@code count} still respects this scoped course limit; unlimited is within. */
    public boolean withinCourseLimit(Long courseId, Long classId, Long gradeId, int count) {
        Integer limit = courseLimitOrNull(courseId, classId, gradeId);
        return limit == null || count <= limit;
    }

    /** One selected threshold: the number and the hard/soft choice of the same row. */
    private record ThresholdSelection(int value, Control control) {}

    private ThresholdSelection courseThresholdFor(Long courseId, Long classId, Long gradeId) {
        ConstraintType type = ConstraintType.COURSE_MAX_PER_DAY;
        ConstraintType.ThresholdScope scope = type.thresholdScope();
        // Order: 0..2 concrete (class, grade, school), 3..5 group (class, grade, school),
        // 6..8 global (class, grade, school). Lower index wins strictly.
        ThresholdSelection[] tiers = new ThresholdSelection[9];
        for (Requirement requirement : requirements(type)) {
            for (Map<String, Object> entry : requirement.entries()) {
                Integer value = intValue(entry.get(scope.valueField()));
                if (value == null) {
                    continue;
                }
                int depth = scopeDepth(entry, classId, gradeId);
                if (depth < 0) {
                    continue;
                }
                Object rawCourse = entry.get(scope.objectField());
                Long targetCourse = longValue(rawCourse);
                if (rawCourse != null && targetCourse == null) {
                    continue;
                }
                int baseTier;
                if (targetCourse == null) {
                    baseTier = 6;
                } else if (Objects.equals(targetCourse, courseId)) {
                    baseTier = isGroupExpanded(entry) ? 3 : 0;
                } else {
                    continue;
                }
                int index = baseTier + (2 - depth);
                tiers[index] = stricter(tiers[index], value, requirement.control());
            }
        }
        for (ThresholdSelection candidate : tiers) {
            if (candidate != null) {
                return candidate;
            }
        }
        return null;
    }

    /** Returns 2 for matching class, 1 for matching grade, 0 for school, or -1 if unmatched/invalid. */
    private static int scopeDepth(Map<String, Object> entry, Long classId, Long gradeId) {
        Object rawClass = entry.get(ConstraintParams.CLASS_ID);
        Object rawGrade = entry.get(ConstraintParams.GRADE_ID);
        if (rawClass != null && rawGrade != null) {
            return -1;
        }
        if (rawClass != null) {
            Long targetClass = longValue(rawClass);
            return targetClass != null && Objects.equals(targetClass, classId) ? 2 : -1;
        }
        if (rawGrade != null) {
            Long targetGrade = longValue(rawGrade);
            return targetGrade != null && Objects.equals(targetGrade, gradeId) ? 1 : -1;
        }
        return 0;
    }

    /**
     * Picks the threshold rule that governs one object: the object's own live rule
     * first, then a rule expanded from a group, then the global default. Within one
     * level the smallest value is the strictest upper bound; ties prefer hard, then the
     * row seen first. Returns null when no live rule yields a value.
     */
    private ThresholdSelection thresholdFor(ConstraintType type, Long objectId) {
        ConstraintType.ThresholdScope scope = type.thresholdScope();
        if (scope == null) {
            return null;
        }
        ThresholdSelection specific = null;
        ThresholdSelection grouped = null;
        ThresholdSelection global = null;
        for (Requirement requirement : requirements(type)) {
            for (Map<String, Object> entry : requirement.entries()) {
                Integer value = intValue(entry.get(scope.valueField()));
                if (value == null) {
                    continue;
                }
                Long target = longValue(entry.get(scope.objectField()));
                if (target == null) {
                    global = stricter(global, value, requirement.control());
                } else if (objectId != null && target.equals(objectId)) {
                    if (isGroupExpanded(entry)) {
                        grouped = stricter(grouped, value, requirement.control());
                    } else {
                        specific = stricter(specific, value, requirement.control());
                    }
                }
            }
        }
        if (specific != null) {
            return specific;
        }
        return grouped != null ? grouped : global;
    }

    /** Smaller value wins (every threshold is an upper bound); a tie prefers hard. */
    private static ThresholdSelection stricter(
            ThresholdSelection current, int value, Control control) {
        if (current == null || value < current.value()) {
            return new ThresholdSelection(value, control);
        }
        if (value == current.value() && control.hard() && !current.control().hard()) {
            return new ThresholdSelection(value, control);
        }
        return current;
    }

    private static boolean isGroupExpanded(Map<String, Object> entry) {
        Object marker = entry.get(GROUP_EXPANDED);
        return Boolean.TRUE.equals(marker) || "true".equalsIgnoreCase(String.valueOf(marker));
    }

    /** True when {@code count} still respects this object's limit; unlimited is always within. */
    public boolean withinLimit(ConstraintType type, Long objectId, int count) {
        Integer limit = limitOrNull(type, objectId);
        return limit == null || count <= limit;
    }

    /**
     * A deterministic, order-independent fingerprint of everything that changes a rule
     * verdict: the enabled types, their hard/soft defaults and the effective controls
     * and parameters of every requirement. Two settings built from the same rows in a
     * different order share a fingerprint; any change to hardness, weight or params
     * changes it, so a stale preview can be refused after someone edits the rules.
     */
    public String fingerprint() {
        StringBuilder text = new StringBuilder();
        text.append(teachingDays).append('|').append(halfDayCount).append('|');
        List<ConstraintType> types = new ArrayList<>(rules.keySet());
        types.sort(Comparator.comparing(ConstraintType::name));
        for (ConstraintType type : types) {
            Rule rule = rules.get(type);
            text.append(type.name()).append('|').append(rule.hard()).append('|')
                    .append(rule.weight()).append('|');
            List<String> requirements = new ArrayList<>();
            for (Requirement requirement : rule.requirements()) {
                List<String> entries = new ArrayList<>();
                for (Map<String, Object> entry : requirement.entries()) {
                    entries.add(paramsText(entry));
                }
                entries.sort(Comparator.naturalOrder());
                requirements.add((requirement.hard() ? "H" : "S") + requirement.weight()
                        + ":" + String.join(";", entries));
            }
            requirements.sort(Comparator.naturalOrder());
            text.append(String.join("||", requirements)).append('\n');
        }
        return sha256(text.toString());
    }

    /** One entry's params in a stable form: keys sorted, values via {@code String.valueOf}. */
    private static String paramsText(Map<String, Object> params) {
        List<String> pairs = new ArrayList<>();
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            pairs.add(entry.getKey() + "=" + String.valueOf(entry.getValue()));
        }
        pairs.sort(Comparator.naturalOrder());
        return String.join(",", pairs);
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16))
                        .append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

    /** Reads an entry's numeric field, tolerating both numbers and numeric text. */
    public static Long longValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && StringUtils.hasText(text)) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }

    public static Integer intValue(Object value) {
        Long parsed = longValue(value);
        return parsed == null ? null : parsed.intValue();
    }
}
