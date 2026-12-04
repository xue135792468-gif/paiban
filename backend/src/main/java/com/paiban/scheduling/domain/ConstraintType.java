package com.paiban.scheduling.domain;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The preset constraint catalogue. Each entry declares its parameter schema so
 * the UI can render a form and the API can validate input without per-type code.
 *
 * <p>Since ADR-0028 a type is either <em>entry-backed</em> (one row per target in
 * {@code constraint_entry}) or single-valued. Entry-backed types have no legacy
 * fallback: an empty entry list means "not configured", never "every target"
 * (see the empty-entry rule in the ticket-10 spec).
 */
public enum ConstraintType {

    TEACHER_CONFLICT("教师不冲突", Category.CONFLICT, true, 100,
            "同一教师在同一课节只能出现在一个班级", List.of()),
    CLASS_CONFLICT("班级不冲突", Category.CONFLICT, true, 100,
            "同一班级在同一课节只能有一门课", List.of()),
    CLASS_UNAVAILABLE("每周不上课时段", Category.PEDAGOGY, true, 100,
            "指定行政班每周这些课节必须留空，原有周课时安排到其他位置",
            List.of(Param.idOptional("classId", "行政班（留空表示全校）"), Param.day("dayOfWeek", "星期"),
                    Param.period("periodNo", "第几节"), Param.textOptional("activityLabel", "活动名称（可选）", 30))),
    TEACHER_UNAVAILABLE("教师禁排时段", Category.PREFERENCE, true, 100,
            "指定教师在某个课节不排课（如周三下午教研）",
            List.of(Param.id("teacherId", "教师"), Param.day("dayOfWeek", "星期"),
                    Param.period("periodNo", "第几节"))),
    COURSE_UNAVAILABLE("课程禁排时段", Category.PEDAGOGY, true, 100,
            "指定课程在某些课节不排课（如体育不排上午第1、2节）",
            List.of(Param.id("courseId", "课程"),
                    Param.idOptional("gradeId", "年级（留空表示全校）"),
                    Param.idOptional("classId", "行政班（留空表示全校）"),
                    Param.day("dayOfWeek", "星期"),
                    Param.period("periodNo", "第几节"))),
    COURSE_FIXED_SLOT("课程固排", Category.PEDAGOGY, true, 100,
            "将本学期任课表中已开设的指定课程固定安排在指定课节（未开课的行政班不受影响）",
            List.of(Param.id("courseId", "课程"),
                    Param.idOptional("gradeId", "年级（留空表示全校）"),
                    Param.idOptional("classId", "行政班（留空表示全校）"),
                    Param.day("dayOfWeek", "星期"),
                    Param.period("periodNo", "第几节"))),
    SAME_COURSE_ONCE_PER_DAY("同一课程一天最多一节", Category.PEDAGOGY, true, 100,
            "同一班级的同一课程每天最多安排一节",
            List.of(Param.idOptional("courseId", "课程（留空表示全部）"))),

    TEACHER_MAX_PER_DAY("教师一天最多 N 节", Category.PEDAGOGY, false, 60,
            "限制教师单日授课节数，避免过度集中",
            List.of(Param.idOptional("teacherId", "教师（留空表示全局默认）"),
                    Param.integer("maxPerDay", "每天最多节数", 1, 12, 4))),
    CLASS_MAX_PER_DAY("班级一天最多 N 节", Category.PEDAGOGY, false, 50,
            "限制班级单日课程总数",
            List.of(Param.idOptional("classId", "行政班（留空表示全局默认）"),
                    Param.integer("maxPerDay", "每天最多节数", 1, 12, 8))),
    COURSE_MAX_PER_DAY("课程一天最多 N 节", Category.PEDAGOGY, false, 50,
            "限制同一班级某课程的单日节数",
            List.of(Param.idOptional("courseId", "课程（留空表示全局默认）"),
                    Param.idOptional("gradeId", "年级（留空表示全校）"),
                    Param.idOptional("classId", "行政班（留空表示全校）"),
                    Param.integer("maxPerDay", "每天最多节数", 1, 8, 2))),

    CONSECUTIVE_LESSONS("连堂课连排", Category.PEDAGOGY, false, 60,
            "允许连堂的课程尽量安排在相邻课节",
            List.of(Param.id("courseId", "课程"), Param.integer("minConsecutive", "连排节数", 2, 4, 2))),
    COURSE_SPREAD("同一课程分散到不同天", Category.PEDAGOGY, false, 50,
            "同一班级的课程尽量分散到不同工作日",
            List.of(Param.idOptional("courseId", "课程（留空表示全部）"))),
    MAIN_SUBJECT_MORNING("主科尽量排上午", Category.PEDAGOGY, false, 55,
            "语文、数学、英语等主科优先安排在上午",
            List.of(Param.id("courseId", "课程"),
                    Param.idOptional("gradeId", "年级（留空表示全校）"),
                    Param.idOptional("classId", "行政班（留空表示全校）"),
                    Param.integer("beforePeriodNo", "上午截止节次", 2, 8, 4))),

    TEACHER_PREFERRED_SLOT("教师偏好时段", Category.PREFERENCE, false, 40,
            "尽量把指定教师的课排在其偏好课节",
            List.of(Param.id("teacherId", "教师"), Param.day("dayOfWeek", "星期"),
                    Param.period("periodNo", "第几节"))),
    TEACHER_MAX_CONSECUTIVE("教师连续上课上限", Category.PREFERENCE, false, 45,
            "同一教师连续授课不超过 N 节",
            List.of(Param.idOptional("teacherId", "教师（留空表示全局默认）"),
                    Param.integer("maxConsecutive", "最多连续节数", 1, 8, 3))),
    TEACHER_NO_FIRST_PERIOD("教师不排第一节", Category.PREFERENCE, false, 35,
            "尽量不把指定教师的课排在每天第一节",
            List.of(Param.id("teacherId", "教师"))),
    TEACHER_DAY_OFF("教师固定无课日", Category.PREFERENCE, false, 30,
            "尽量为指定教师保留一天无课",
            List.of(Param.id("teacherId", "教师"), Param.day("dayOfWeek", "星期"))),
    TEACHER_FREE_HALF_DAYS("教师每周至少 N 个半天无课", Category.PREFERENCE, false, 50,
            "指定教师或教师组每周至少保留 N 个半天不排课；上午、下午各算一个半天，"
                    + "完整一天算两个半天",
            List.of(Param.idOptional("teacherId", "教师（留空表示全部教师）"),
                    Param.integer("minFreeHalfDays", "至少无课半天数", 1, 14, 2))),
    TEACHER_FREE_FULL_DAYS("教师每周至少 N 天完整无课", Category.PREFERENCE, false, 55,
            "指定教师或教师组每周至少保留 N 天完整无课；完整一天要求同一天上午和下午都不排课",
            List.of(Param.idOptional("teacherId", "教师（留空表示全部教师）"),
                    Param.integer("minFreeFullDays", "至少完整无课天数", 1, 7, 1))),
    CLASS_GAP_MINIMIZED("班级尽量不空堂", Category.PEDAGOGY, false, 30,
            "同一班级的课程尽量连续，减少空堂",
            List.of()),
    TEACHER_HALF_DAY_CONSECUTIVE("教师半天内尽量连堂", Category.PEDAGOGY, false, 50,
            "同一教师同一个半天内的课尽量安排在相邻节次；同班或不同班都适用",
            List.of(Param.idOptional("teacherId", "教师（留空表示全部教师）"))),
    PE_LAST_PERIOD_AVOID("体育不在最后一节", Category.PEDAGOGY, false, 35,
            "体育课避免安排在当天最后一节",
            List.of(Param.idOptional("courseId", "课程（留空表示体育类）")));

    /**
     * Types the product no longer offers. The set is empty after the room and
     * evening/timetable-shape rules were removed from the product; the mechanism stays
     * so a future retirement can still hide a constant from the catalogue while old
     * {@code constraint_config}/{@code constraint_entry} rows stay readable.
     */
    private static final Set<ConstraintType> RETIRED = EnumSet.noneOf(ConstraintType.class);

    /**
     * The single registry that decides which types read their configuration from
     * entry rows. Every type listed here ignores {@code constraint_config.params_json}
     * during evaluation (V26/V27/V28 migrated the old single value into one entry row),
     * so "no rows" means "not configured".
     *
     * <p>Ticket 10/04 added the four thresholds: one entry per scope, i.e. a global
     * default (no object field) plus per-object exceptions. The single-switch types
     * never join it.
     */
    private static final Set<ConstraintType> ENTRY_BACKED = EnumSet.of(
            CLASS_UNAVAILABLE,
            TEACHER_UNAVAILABLE,
            COURSE_UNAVAILABLE,
            COURSE_FIXED_SLOT,
            SAME_COURSE_ONCE_PER_DAY,
            CONSECUTIVE_LESSONS,
            COURSE_SPREAD,
            MAIN_SUBJECT_MORNING,
            TEACHER_PREFERRED_SLOT,
            TEACHER_NO_FIRST_PERIOD,
            TEACHER_DAY_OFF,
            TEACHER_FREE_HALF_DAYS,
            TEACHER_FREE_FULL_DAYS,
            TEACHER_HALF_DAY_CONSECUTIVE,
            PE_LAST_PERIOD_AVOID,
            TEACHER_MAX_PER_DAY,
            CLASS_MAX_PER_DAY,
            COURSE_MAX_PER_DAY,
            TEACHER_MAX_CONSECUTIVE);

    /**
     * Types whose one editable card owns several (weekday, period) rows. The card is
     * the user-managed requirement; the rows are the concrete slots it expands into.
     * The evaluator never reads this set — it groups by each row's {@code groupKey} —
     * but the editor uses it to render one card per requirement.
     */
    private static final Set<ConstraintType> SLOT_GROUPED = EnumSet.of(
            CLASS_UNAVAILABLE,
            TEACHER_UNAVAILABLE,
            TEACHER_PREFERRED_SLOT,
            COURSE_UNAVAILABLE,
            COURSE_FIXED_SLOT);

    /**
     * Where a threshold type reads its scope and its number from: the object field is
     * blank for the global default and filled for that object's exception, the value
     * field carries the number. Declared once so validation, evaluation and the UI
     * cannot disagree about which field means what.
     */
    public record ThresholdScope(String objectField, String valueField) {}

    private static final Map<ConstraintType, ThresholdScope> THRESHOLDS = Map.of(
            TEACHER_MAX_PER_DAY, new ThresholdScope("teacherId", "maxPerDay"),
            CLASS_MAX_PER_DAY, new ThresholdScope("classId", "maxPerDay"),
            COURSE_MAX_PER_DAY, new ThresholdScope("courseId", "maxPerDay"),
            TEACHER_MAX_CONSECUTIVE, new ThresholdScope("teacherId", "maxConsecutive"));

    public enum Category {
        CONFLICT("冲突类"),
        RESOURCE("资源类"),
        PEDAGOGY("教学规律"),
        PREFERENCE("教师偏好");

        private final String label;

        Category(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    public enum ParamType {
        ID, INT, DAY, PERIOD, TEXT
    }

    public record Param(String name,
                        String label,
                        ParamType type,
                        boolean required,
                        Integer min,
                        Integer max,
                        Object defaultValue,
                        List<String> options) {

        public static Param id(String name, String label) {
            return new Param(name, label, ParamType.ID, true, null, null, null, List.of());
        }

        public static Param idOptional(String name, String label) {
            return new Param(name, label, ParamType.ID, false, null, null, null, List.of());
        }

        public static Param integer(String name, String label, int min, int max, int defaultValue) {
            return new Param(name, label, ParamType.INT, true, min, max, defaultValue, List.of());
        }

        public static Param day(String name, String label) {
            return new Param(name, label, ParamType.DAY, true, 1, 7, 1, List.of());
        }

        public static Param period(String name, String label) {
            return new Param(name, label, ParamType.PERIOD, true, 1, 20, 1, List.of());
        }

        public static Param textOptional(String name, String label) {
            return new Param(name, label, ParamType.TEXT, false, null, null, null, List.of());
        }

        public static Param textOptional(String name, String label, int maxLength) {
            return new Param(name, label, ParamType.TEXT, false, null, maxLength, null, List.of());
        }
    }

    private final String displayName;
    private final Category category;
    private final boolean defaultHard;
    private final int defaultWeight;
    private final String description;
    private final List<Param> params;

    ConstraintType(
            String displayName,
            Category category,
            boolean defaultHard,
            int defaultWeight,
            String description,
            List<Param> params) {
        this.displayName = displayName;
        this.category = category;
        this.defaultHard = defaultHard;
        this.defaultWeight = defaultWeight;
        this.description = description;
        this.params = params;
    }

    public String getDisplayName() {
        return displayName;
    }

    public Category getCategory() {
        return category;
    }

    public boolean isDefaultHard() {
        return defaultHard;
    }

    public int getDefaultWeight() {
        return defaultWeight;
    }

    public String getDescription() {
        return description;
    }

    public List<Param> getParams() {
        return params;
    }

    /**
     * True when this type is configured by entry rows only. Such a type never
     * synthesises an entry from {@code params_json} and its objectives are combined
     * across entries (union / any-of), never "last one wins".
     */
    public boolean isEntryBacked() {
        return ENTRY_BACKED.contains(this);
    }

    public boolean isHardOnly() {
        return this == CLASS_UNAVAILABLE;
    }

    /** True for high-frequency course rules that allow narrowing by gradeId or classId. */
    public boolean supportsCourseScopeNarrowing() {
        return this == COURSE_UNAVAILABLE
                || this == COURSE_FIXED_SLOT
                || this == MAIN_SUBJECT_MORNING
                || this == COURSE_MAX_PER_DAY;
    }

    /** True when the type is no longer offered and must never be evaluated. */
    public boolean isRetired() {
        return RETIRED.contains(this);
    }

    /** The catalogue as the API and every UI consume it: retired types excluded. */
    public static List<ConstraintType> activeValues() {
        return List.of(values()).stream().filter(type -> !type.isRetired()).toList();
    }

    public boolean supportsNaturalLanguage() {
        return !isRetired();
    }

    /**
     * True when the editor shows this type as a card that owns several weekday/period
     * slots (one requirement, many stored rows). Purely an editing shape: evaluation
     * reads {@code groupKey} so a legacy one-row-per-slot configuration still means
     * exactly what it did.
     */
    public boolean isSlotGrouped() {
        return SLOT_GROUPED.contains(this);
    }

    /**
     * The scope fields of a threshold type, or null for every other type. A threshold
     * stores one entry per scope: no object field is the global default, a filled one
     * is that object's exception (which replaces the default for that object only).
     */
    public ThresholdScope thresholdScope() {
        return THRESHOLDS.get(this);
    }

    /** True for the five numeric-limit types that support a global default plus exceptions. */
    public boolean isScopedThreshold() {
        return THRESHOLDS.containsKey(this);
    }

    /**
     * True when every parameter is optional, i.e. an entry may carry no object
     * condition at all. That single entry is the explicit "every course / the sport
     * class" target; an empty <em>list</em> still means "not configured".
     */
    public boolean allowsEmptyTarget() {
        return params.stream().noneMatch(Param::required);
    }
}
