package com.paiban.scheduling.service;

import static com.paiban.scheduling.service.TeachingMatrixWorkbook.CLASS;
import static com.paiban.scheduling.service.TeachingMatrixWorkbook.HOMEROOM;
import static com.paiban.scheduling.service.TeachingMatrixWorkbook.STUDENTS;
import static com.paiban.scheduling.web.TeachingMatrixDtos.Action.*;

import com.paiban.foundation.domain.AdminClass;
import com.paiban.foundation.domain.Course;
import com.paiban.foundation.domain.Grade;
import com.paiban.foundation.domain.Teacher;
import com.paiban.foundation.web.ImportDtos.ImportError;
import com.paiban.scheduling.domain.Assignment;
import com.paiban.scheduling.web.TeachingMatrixDtos.*;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.util.StringUtils;

final class TeachingMatrixPlanner {

    private static final Pattern NUMERIC_CLASS = Pattern.compile("[0-9]+");
    private static final Pattern COURSE_SUFFIX = Pattern.compile("(?:老师|教师|与健康|活动|技术|科技|课程|课)$");
    private static final List<String> PLACEHOLDER_KEYWORDS = List.of(
            "待定", "待分配", "未定", "暂定", "外聘", "教研组", "备课组", "学科组", "机房", "微机室", "占位", "TBA", "TBD");

    record Catalogue(Grade grade, List<AdminClass> classes, List<Teacher> teachers,
                     List<Course> courses, List<Assignment> assignments, Map<Long, Long> teachingClassIds,
                     int availablePeriods) {}

    record TeacherPlan(String name, Teacher existing, boolean placeholder) {
        TeacherPlan(String name, Teacher existing) {
            this(name, existing, existing != null && existing.isPlaceholder());
        }

        TeacherPreview preview() {
            return new TeacherPreview(name, existing == null ? CREATE : UNCHANGED, placeholder);
        }
    }

    record CoursePlan(String name, Course existing, Integer override, boolean saveAsDefault) {
        Integer defaultHours() {
            return existing == null ? null : existing.getWeeklyHours();
        }

        Integer effectiveHours() {
            return override == null ? defaultHours() : override;
        }

        CoursePreview preview(boolean missing) {
            Action action = existing == null ? CREATE : (saveAsDefault ? UPDATE : UNCHANGED);
            return new CoursePreview(name, action, defaultHours(), effectiveHours(), missing);
        }
    }

    record CellPlan(CoursePlan course, TeacherPlan teacher, Assignment existing, Integer hours, Action action) {
        CellPreview preview() {
            return new CellPreview(course.name(), teacher.name(), hours, action);
        }
    }

    record RowPlan(int line, String name, AdminClass existing, Long teachingClassId, int students, TeacherPlan headTeacher,
                   Action action, List<CellPlan> cells) {
        RowPreview preview() {
            return new RowPreview(line, name, students, headTeacher == null ? null : headTeacher.name(),
                    action, cells.stream().map(CellPlan::preview).toList());
        }
    }

    record Plan(List<TeacherPlan> teachers, List<CoursePlan> courses, List<RowPlan> rows, Report report) {}

    private final Catalogue catalogue;
    private final Map<String, Integer> overrides;
    private final boolean saveDefaults;
    private final Map<String, TeacherResolution> resolutions;
    private final Map<String, AdminClass> classesByName;
    private final Map<String, List<AdminClass>> classesByNumber;
    private final Map<String, List<Teacher>> teachersByName;
    private final Map<Long, Teacher> teachersById;
    private final Map<String, List<Course>> coursesByName;
    private final Map<Long, Map<Long, Assignment>> assignmentsByClass;
    private final List<ImportError> errors = new ArrayList<>();
    private final List<CapacityWarning> warnings = new ArrayList<>();
    private final Map<String, TeacherPlan> teacherPlans = new LinkedHashMap<>();
    private final Map<String, CoursePlan> coursePlans = new LinkedHashMap<>();
    private final Map<String, SuspectedPlaceholder> suspectedPlaceholders = new LinkedHashMap<>();
    private final Set<String> resolutionErrorsReported = new HashSet<>();
    private final Set<String> seenClasses = new HashSet<>();
    private final Set<String> missingHours = new HashSet<>();

    private Set<String> allCourseNames = Set.of();
    private Map<String, Set<String>> coursesByRawTeacher = Map.of();
    private Map<String, Set<Integer>> rowsByRawTeacher = Map.of();

    TeachingMatrixPlanner(Catalogue catalogue, Options options) {
        this.catalogue = catalogue;
        this.overrides = options == null ? Map.of() : options.weeklyHours();
        this.saveDefaults = options != null && options.saveAsDefaults();
        this.resolutions = options == null ? Map.of() : options.teacherResolutions();
        classesByName = catalogue.classes().stream().collect(Collectors.toMap(AdminClass::getName, Function.identity()));
        classesByNumber = catalogue.classes().stream()
                .filter(this::inTargetGrade)
                .filter(item -> TeachingMatrixWorkbook.classNumber(item.getName()) != null)
                .collect(Collectors.groupingBy(item -> TeachingMatrixWorkbook.classNumber(item.getName())));
        teachersByName = catalogue.teachers().stream().filter(item -> item.getDeletedAt() == null)
                .collect(Collectors.groupingBy(Teacher::getName));
        teachersById = catalogue.teachers().stream().collect(Collectors.toMap(Teacher::getId, Function.identity()));
        coursesByName = catalogue.courses().stream()
                .collect(Collectors.groupingBy(item -> TeachingMatrixWorkbook.cleanHeader(item.getName())));
        assignmentsByClass = new HashMap<>();
        for (Assignment item : catalogue.assignments()) {
            var byCourse = assignmentsByClass.computeIfAbsent(item.getAdminClassId(), ignored -> new HashMap<>());
            byCourse.put(item.getCourseId(), item);
        }
    }

    static Plan rejected(List<ImportError> errors) {
        var empty = new Counts(0, 0, 0);
        return new Plan(List.of(), List.of(), List.of(),
                new Report(new Summary(empty, empty, empty, empty), List.of(), List.of(), List.of(), errors, List.of()));
    }

    Plan plan(TeachingMatrixWorkbook.Input input) {
        if (!input.errors().isEmpty()) {
            return rejected(input.errors());
        }
        collectPlaceholderContext(input);

        List<RowPlan> rows = new ArrayList<>();
        for (var inputRow : input.rows()) {
            RowPlan planned = planRow(inputRow);
            if (planned != null) {
                rows.add(planned);
            }
        }
        for (var override : overrides.entrySet()) {
            if (!coursePlans.containsKey(override.getKey())) {
                errors.add(new ImportError(0, override.getKey(), "该课程没有可导入的任课单元格"));
            }
        }

        var teacherPreviews = teacherPlans.values().stream().map(TeacherPlan::preview).toList();
        var coursePreviews = coursePlans.values().stream()
                .map(course -> course.preview(missingHours.contains(course.name()))).toList();
        var rowPreviews = rows.stream().map(RowPlan::preview).toList();
        var summary = new Summary(
                count(rowPreviews.stream().map(RowPreview::action).toList()),
                count(teacherPreviews.stream().map(TeacherPreview::action).toList()),
                count(coursePreviews.stream().map(CoursePreview::action).toList()),
                count(rowPreviews.stream().flatMap(row -> row.assignments().stream())
                        .map(CellPreview::action).toList()));
        return new Plan(
                List.copyOf(teacherPlans.values()),
                List.copyOf(coursePlans.values()),
                rows,
                new Report(
                        summary,
                        teacherPreviews,
                        coursePreviews,
                        rowPreviews,
                        errors,
                        warnings,
                        List.copyOf(suspectedPlaceholders.values()),
                        null));
    }

    private void collectPlaceholderContext(TeachingMatrixWorkbook.Input input) {
        Set<String> courseNames = new LinkedHashSet<>(input.courseHeaders());
        catalogue.courses().stream()
                .filter(c -> c.getDeletedAt() == null)
                .map(Course::getName)
                .forEach(courseNames::add);
        Map<String, Set<String>> teacherCourses = new HashMap<>();
        Map<String, Set<Integer>> teacherRows = new HashMap<>();
        for (var row : input.rows()) {
            for (var cell : row.cells().entrySet()) {
                courseNames.add(cell.getKey());
                if (StringUtils.hasText(cell.getValue())) {
                    teacherCourses.computeIfAbsent(cell.getValue(), ignored -> new LinkedHashSet<>()).add(cell.getKey());
                    teacherRows.computeIfAbsent(cell.getValue(), ignored -> new LinkedHashSet<>()).add(row.number());
                }
            }
        }
        this.allCourseNames = Set.copyOf(courseNames);
        this.coursesByRawTeacher = teacherCourses;
        this.rowsByRawTeacher = teacherRows;
    }

    private RowPlan planRow(TeachingMatrixWorkbook.InputRow row) {
        int line = row.number();
        if (row.className() == null) {
            errors.add(new ImportError(line, CLASS, "班级不能为空"));
            return null;
        }
        int errorsBeforeMatch = errors.size();
        AdminClass adminClass = matchClass(line, row.className());
        if (errors.size() != errorsBeforeMatch) {
            return null;
        }
        String name = adminClass == null ? newClassName(row.className()) : adminClass.getName();
        if (name == null || name.length() > 100) {
            errors.add(new ImportError(line, CLASS, "请填写本年级已有班名或有效班号（新建班名最多 100 字）"));
            return null;
        }
        if (adminClass == null && classesByName.containsKey(name)) {
            errors.add(new ImportError(line, CLASS, "将新建的班名已占用：" + name));
            return null;
        }
        if (!seenClasses.add(name)) {
            errors.add(new ImportError(line, CLASS, "班级重复：" + name));
            return null;
        }

        int count = studentCount(line, row.students(), adminClass);
        TeacherPlan head = row.homeroom() == null ? existingHomeroom(adminClass)
                : teacher(line, HOMEROOM, row.homeroom());
        Long previousHead = adminClass == null ? null : adminClass.getHeadTeacherId();
        boolean changedHead = row.homeroom() != null && head != null
                && (head.existing() == null || !Objects.equals(previousHead, head.existing().getId()));
        Action action = adminClass == null ? CREATE
                : (count != adminClass.getStudentCount() || changedHead ? UPDATE : UNCHANGED);
        Map<Long, Assignment> previous = adminClass == null ? Map.of()
                : assignmentsByClass.getOrDefault(adminClass.getId(), Map.of());
        List<CellPlan> cells = new ArrayList<>();
        for (var cell : row.cells().entrySet()) {
            CellPlan planned = planCell(line, cell.getKey(), cell.getValue(), row.cellHours().get(cell.getKey()), previous);
            if (planned != null) {
                cells.add(planned);
            }
        }
        Long teachingClassId = adminClass == null ? null : catalogue.teachingClassIds().get(adminClass.getId());
        if (adminClass != null && teachingClassId == null && cells.stream().anyMatch(cell -> cell.action() == CREATE)) {
            errors.add(new ImportError(line, CLASS, "班级缺少对应的教学班"));
        }
        capacity(line, name, previous, cells);
        return new RowPlan(line, name, adminClass, teachingClassId, count, head, action, cells);
    }

    private AdminClass matchClass(int line, String name) {
        AdminClass exact = classesByName.get(name);
        boolean numeric = NUMERIC_CLASS.matcher(Normalizer.normalize(name, Normalizer.Form.NFKC)).matches();
        if (exact != null && !numeric) {
            if (!inTargetGrade(exact)) {
                errors.add(new ImportError(line, CLASS, "该班级不属于目标年级：" + name));
            } else if (exact.getDeletedAt() != null) {
                errors.add(new ImportError(line, CLASS, "该班级在最近删除中，请先恢复：" + name));
            }
            return exact;
        }
        String number = TeachingMatrixWorkbook.classNumber(name);
        List<AdminClass> matches = number == null ? List.of() : classesByNumber.getOrDefault(number, List.of());
        if (matches.size() > 1) {
            errors.add(new ImportError(line, CLASS, "班号 " + number + " 匹配到多个班级，请填写完整班名"));
            return null;
        }
        if (matches.isEmpty()) {
            return null;
        }
        AdminClass match = matches.getFirst();
        if (match.getDeletedAt() != null) {
            errors.add(new ImportError(line, CLASS, "该班级在最近删除中，请先恢复：" + match.getName()));
        }
        return match;
    }

    private boolean inTargetGrade(AdminClass item) {
        return catalogue.grade().getId().equals(item.getGradeId());
    }

    private String newClassName(String name) {
        String number = TeachingMatrixWorkbook.classNumber(name);
        return number == null ? null : catalogue.grade().getName() + "（" + number + "）班";
    }

    private int studentCount(int line, String value, AdminClass adminClass) {
        int fallback = adminClass == null ? AdminClass.DEFAULT_STUDENT_COUNT : adminClass.getStudentCount();
        if (value == null) {
            return fallback;
        }
        try {
            int parsed = Integer.parseInt(value);
            if (parsed > 0) {
                return parsed;
            }
        } catch (NumberFormatException ignored) {
        }
        errors.add(new ImportError(line, STUDENTS, "人数必须为正整数"));
        return fallback;
    }

    private TeacherPlan existingHomeroom(AdminClass adminClass) {
        Teacher previous = adminClass == null ? null : teachersById.get(adminClass.getHeadTeacherId());
        return previous == null ? null : new TeacherPlan(previous.getName(), previous);
    }

    private TeacherPlan teacher(int line, String field, String rawName) {
        if (rawName.length() > 100) {
            errors.add(new ImportError(line, field, "教师姓名不能超过 100 个字符"));
            return null;
        }
        TeacherResolution resolution = resolutions.get(rawName);
        List<Teacher> directMatches = teachersByName.getOrDefault(rawName, List.of());
        if (resolution == null && directMatches.size() > 1) {
            errors.add(new ImportError(line, field, "存在多名同名教师，请先在教师管理中区分：" + rawName));
            return null;
        }
        Teacher directExisting = directMatches.size() == 1 ? directMatches.getFirst() : null;
        String placeholderReason = detectPlaceholderReason(
                rawName,
                directExisting,
                coursesByRawTeacher.getOrDefault(rawName, Set.of()),
                allCourseNames);

        if (resolution != null && resolution.action() != null) {
            return resolveTeacherWithDecision(rawName, directMatches, directExisting, placeholderReason, resolution);
        }

        if (placeholderReason != null) {
            recordSuspectedPlaceholder(rawName, placeholderReason, false, null, null, null);
        }
        boolean isPlaceholder = directExisting != null && directExisting.isPlaceholder();
        String planKey = teacherPlanKey(directExisting, rawName);
        return teacherPlans.computeIfAbsent(planKey, ignored -> new TeacherPlan(rawName, directExisting, isPlaceholder));
    }

    private TeacherPlan resolveTeacherWithDecision(
            String rawName,
            List<Teacher> directMatches,
            Teacher directExisting,
            String placeholderReason,
            TeacherResolution resolution) {
        return switch (resolution.action()) {
            case REPLACE_EXISTING -> {
                Teacher target = resolution.teacherId() == null ? null : teachersById.get(resolution.teacherId());
                if (target == null || target.getDeletedAt() != null || !target.isActive()) {
                    addResolutionErrorOnce(rawName, "指定的替换教师不存在或已停用");
                    yield null;
                }
                if (target.isPlaceholder()) {
                    addResolutionErrorOnce(rawName, "目标替换教师不能是占位教师");
                    yield null;
                }
                if (placeholderReason != null) {
                    recordSuspectedPlaceholder(rawName, placeholderReason, true,
                            ResolutionAction.REPLACE_EXISTING, target.getId(), target.getName());
                }
                String planKey = teacherPlanKey(target, target.getName());
                yield teacherPlans.computeIfAbsent(planKey, ignored -> new TeacherPlan(target.getName(), target, false));
            }
            case REPLACE_NEW -> {
                if (!StringUtils.hasText(resolution.teacherName())) {
                    addResolutionErrorOnce(rawName, "新教师姓名不能为空");
                    yield null;
                }
                String newName = resolution.teacherName().trim();
                if (newName.length() > 100) {
                    addResolutionErrorOnce(rawName, "新教师姓名不能超过 100 个字符");
                    yield null;
                }
                List<Teacher> matches = teachersByName.getOrDefault(newName, List.of());
                if (matches.size() > 1) {
                    addResolutionErrorOnce(rawName, "存在多名同名教师，请直接选择已有教师：" + newName);
                    yield null;
                }
                Teacher existingNew = matches.isEmpty() ? null : matches.getFirst();
                if (existingNew != null && existingNew.isPlaceholder()) {
                    addResolutionErrorOnce(rawName, "目标教师在系统中是占位教师，请选择其他真实教师：" + newName);
                    yield null;
                }
                if (placeholderReason != null) {
                    recordSuspectedPlaceholder(rawName, placeholderReason, true,
                            ResolutionAction.REPLACE_NEW,
                            existingNew == null ? null : existingNew.getId(),
                            newName);
                }
                String planKey = teacherPlanKey(existingNew, newName);
                yield teacherPlans.computeIfAbsent(planKey, ignored -> new TeacherPlan(newName, existingNew, false));
            }
            case KEEP_AS_PLACEHOLDER -> {
                if (directMatches.size() > 1) {
                    addResolutionErrorOnce(rawName, "存在多名同名教师，请先在教师管理中区分：" + rawName);
                    yield null;
                }
                if (placeholderReason != null) {
                    recordSuspectedPlaceholder(rawName, placeholderReason, true,
                            ResolutionAction.KEEP_AS_PLACEHOLDER,
                            directExisting == null ? null : directExisting.getId(),
                            rawName);
                }
                String planKey = teacherPlanKey(directExisting, rawName);
                yield teacherPlans.computeIfAbsent(planKey, ignored -> new TeacherPlan(rawName, directExisting, true));
            }
        };
    }

    private void addResolutionErrorOnce(String rawName, String message) {
        if (resolutionErrorsReported.add(rawName)) {
            errors.add(new ImportError(0, rawName, message));
        }
    }

    private void recordSuspectedPlaceholder(
            String rawName,
            String reason,
            boolean resolved,
            ResolutionAction action,
            Long resolvedTeacherId,
            String resolvedTeacherName) {
        suspectedPlaceholders.computeIfAbsent(rawName, ignored -> new SuspectedPlaceholder(
                rawName,
                List.copyOf(coursesByRawTeacher.getOrDefault(rawName, Set.of())),
                rowsByRawTeacher.getOrDefault(rawName, Set.of()).size(),
                reason,
                resolved,
                action,
                resolvedTeacherId,
                resolvedTeacherName));
    }

    private static String teacherPlanKey(Teacher existing, String name) {
        return existing != null ? "ID:" + existing.getId() : "NEW:" + name;
    }

    static String detectPlaceholderReason(
            String rawName,
            Teacher existing,
            Set<String> teacherCourses,
            Set<String> allCourses) {
        if (existing != null) {
            return existing.isPlaceholder() ? "已标记为占位教师" : null;
        }
        if (!StringUtils.hasText(rawName)) {
            return null;
        }
        String cleanName = TeachingMatrixWorkbook.cleanHeader(rawName);
        String upperName = cleanName.toUpperCase(Locale.ROOT);
        for (String keyword : PLACEHOLDER_KEYWORDS) {
            if (cleanName.contains(keyword) || upperName.contains(keyword)) {
                return "包含占位关键词（" + keyword + "）";
            }
        }
        String normTeacher = stripCourseSuffixes(cleanName);
        for (String courseName : allCourses) {
            String cleanCourse = TeachingMatrixWorkbook.cleanHeader(courseName);
            String normCourse = stripCourseSuffixes(cleanCourse);
            if (cleanName.equals(cleanCourse)) {
                return "与课程「" + courseName + "」名称相同";
            }
            if (StringUtils.hasText(normTeacher) && normTeacher.equals(normCourse)) {
                return "与课程「" + courseName + "」高度重合";
            }
            if (normTeacher.length() >= 2 && normCourse.length() >= 2
                    && (normCourse.contains(normTeacher) || normTeacher.contains(normCourse))) {
                return "与课程「" + courseName + "」高度重合";
            }
        }
        for (String colCourse : teacherCourses) {
            String cleanCol = TeachingMatrixWorkbook.cleanHeader(colCourse);
            if (commonPrefixLength(cleanName, cleanCol) >= 2) {
                return "与所在课程「" + colCourse + "」前缀重合";
            }
        }
        return null;
    }

    private static String stripCourseSuffixes(String text) {
        String current = text;
        while (StringUtils.hasText(current)) {
            String next = COURSE_SUFFIX.matcher(current).replaceFirst("");
            if (next.equals(current) || !StringUtils.hasText(next)) {
                break;
            }
            current = next;
        }
        return current;
    }

    private static int commonPrefixLength(String a, String b) {
        int limit = Math.min(a.length(), b.length());
        int count = 0;
        while (count < limit && a.charAt(count) == b.charAt(count)) {
            count++;
        }
        return count;
    }

    private CoursePlan course(int line, String name) {
        List<Course> matches = coursesByName.getOrDefault(name, List.of());
        if (matches.size() > 1) {
            errors.add(new ImportError(line, name, "清理表头空格后匹配到多门同名课程"));
            return null;
        }
        Course course = matches.isEmpty() ? null : matches.getFirst();
        if (course != null && course.getDeletedAt() != null) {
            errors.add(new ImportError(line, name, "该课程在最近删除中，请先恢复"));
            return null;
        }
        Integer override = overrides.get(name);
        if (overrides.containsKey(name) && (override == null || override < 1 || override > 20)) {
            errors.add(new ImportError(line, name, "每周节数必须为 1–20 的整数"));
        }
        boolean saveAsDefault = saveDefaults && override != null
                && (course == null || !Objects.equals(course.getWeeklyHours(), override));
        return coursePlans.computeIfAbsent(name, key -> new CoursePlan(key, course, override, saveAsDefault));
    }

    private CellPlan planCell(
            int line,
            String name,
            String teacherName,
            Integer cellHours,
            Map<Long, Assignment> previous) {
        CoursePlan course = course(line, name);
        TeacherPlan teacher = teacher(line, name, teacherName);
        if (course == null || teacher == null) {
            return null;
        }
        Assignment existing = course.existing() == null ? null : previous.get(course.existing().getId());
        if (existing != null && existing.getDeletedAt() != null) {
            errors.add(new ImportError(line, name, AssignmentService.DELETED_ASSIGNMENT_MESSAGE));
            return null;
        }
        if (cellHours != null && (cellHours < 1 || cellHours > 20)) {
            errors.add(new ImportError(line, name, "每周节数必须为 1–20 的整数"));
        }
        Integer hours;
        if (cellHours != null) {
            hours = cellHours;
        } else if (course.override() != null) {
            hours = course.override();
        } else if (existing != null) {
            hours = existing.getWeeklyLessons();
        } else {
            hours = course.effectiveHours();
        }
        if (hours == null) {
            missingHours.add(name);
        }
        Action action;
        if (existing == null) {
            action = CREATE;
        } else if (teacher.existing() == null || !existing.getTeacherId().equals(teacher.existing().getId())) {
            action = UPDATE_TEACHER;
        } else {
            action = Objects.equals(hours, existing.getWeeklyLessons()) ? UNCHANGED : UPDATE_HOURS;
        }
        return new CellPlan(course, teacher, existing, hours, action);
    }

    private void capacity(int line, String name, Map<Long, Assignment> previous, List<CellPlan> cells) {
        int total = previous.values().stream().filter(item -> item.getDeletedAt() == null && item.isActive())
                .mapToInt(Assignment::getWeeklyLessons).sum();
        for (CellPlan cell : cells) {
            if (cell.hours() == null) {
                continue;
            }
            if (cell.existing() == null) {
                total += cell.hours();
            } else if (cell.existing().isActive()) {
                total += cell.hours() - cell.existing().getWeeklyLessons();
            }
        }
        if (total > catalogue.availablePeriods()) {
            warnings.add(new CapacityWarning(line, name, total, catalogue.availablePeriods()));
        }
    }

    private static Counts count(List<Action> actions) {
        int created = (int) actions.stream().filter(action -> action == CREATE).count();
        int unchanged = (int) actions.stream().filter(action -> action == UNCHANGED).count();
        return new Counts(created, actions.size() - created - unchanged, unchanged);
    }
}
