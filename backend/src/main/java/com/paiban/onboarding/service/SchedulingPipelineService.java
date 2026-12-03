package com.paiban.onboarding.service;

import com.paiban.common.settings.SettingsService;
import com.paiban.foundation.domain.AdminClass;
import com.paiban.foundation.domain.AdminClassRepository;
import com.paiban.foundation.domain.Course;
import com.paiban.foundation.domain.CourseRepository;
import com.paiban.foundation.domain.Grade;
import com.paiban.foundation.domain.GradeRepository;
import com.paiban.foundation.domain.Period;
import com.paiban.foundation.domain.PeriodRepository;
import com.paiban.foundation.domain.Teacher;
import com.paiban.foundation.domain.TeacherRepository;
import com.paiban.foundation.service.SemesterService;
import com.paiban.foundation.web.SemesterDtos.SemesterDto;
import com.paiban.onboarding.web.OnboardingDtos.PipelineActionDto;
import com.paiban.onboarding.web.OnboardingDtos.PipelineDiagnosticDto;
import com.paiban.onboarding.web.OnboardingDtos.PipelineDto;
import com.paiban.onboarding.web.OnboardingDtos.PipelineStageDto;
import com.paiban.onboarding.web.OnboardingDtos.PipelineSubNodeDto;
import com.paiban.onboarding.web.OnboardingDtos.SemesterOptionDto;
import com.paiban.scheduling.domain.Assignment;
import com.paiban.scheduling.domain.AssignmentRepository;
import com.paiban.scheduling.domain.ConstraintConfig;
import com.paiban.scheduling.domain.ConstraintConfigRepository;
import com.paiban.scheduling.domain.ConstraintEntry;
import com.paiban.scheduling.domain.ConstraintEntryRepository;
import com.paiban.scheduling.domain.ConstraintType;
import com.paiban.scheduling.domain.RuleGroup;
import com.paiban.scheduling.domain.RuleGroupRepository;
import com.paiban.scheduling.domain.SchedulingJob;
import com.paiban.scheduling.domain.SchedulingJobRepository;
import com.paiban.scheduling.domain.TimetableDraft;
import com.paiban.scheduling.domain.TimetableDraftRepository;
import com.paiban.scheduling.service.ClassCapacityPlanner;
import com.paiban.scheduling.service.ClassCapacityService;
import com.paiban.scheduling.service.ConstraintService;
import com.paiban.scheduling.service.DraftValidator;
import com.paiban.scheduling.solver.ConstraintSettings;
import com.paiban.scheduling.solver.CourseFixedSlotResolver;
import com.paiban.scheduling.solver.CourseFixedSlotResolver.FixedCourseSlotFact;
import com.paiban.timetable.domain.TimetablePublish;
import com.paiban.timetable.domain.TimetablePublishRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Computes real-time, database-backed readiness diagnostics for the 4-stage
 * scheduling pipeline ({@code foundation -> rules -> scheduling -> publish}).
 */
@Service
public class SchedulingPipelineService {

    private static final String STATUS_DONE = "DONE";
    private static final String STATUS_READY = "READY";
    private static final String STATUS_WARNING = "WARNING";
    private static final String STATUS_ERROR = "ERROR";
    private static final String STATUS_BLOCKED = "BLOCKED";
    private static final String STATUS_RUNNING = "RUNNING";
    private static final String STATUS_PENDING = "PENDING";

    private static final String SEVERITY_OK = "OK";
    private static final String SEVERITY_WARNING = "WARNING";
    private static final String SEVERITY_ERROR = "ERROR";

    private final SemesterService semesters;
    private final PeriodRepository periods;
    private final GradeRepository grades;
    private final AdminClassRepository adminClasses;
    private final TeacherRepository teachers;
    private final CourseRepository courses;
    private final AssignmentRepository assignments;
    private final ClassCapacityService capacity;
    private final ConstraintService constraints;
    private final ConstraintConfigRepository constraintConfigs;
    private final ConstraintEntryRepository constraintEntries;
    private final RuleGroupRepository ruleGroups;
    private final SchedulingJobRepository schedulingJobs;
    private final TimetableDraftRepository drafts;
    private final DraftValidator draftValidator;
    private final TimetablePublishRepository publishes;
    private final SettingsService settingsService;

    public SchedulingPipelineService(
            SemesterService semesters,
            PeriodRepository periods,
            GradeRepository grades,
            AdminClassRepository adminClasses,
            TeacherRepository teachers,
            CourseRepository courses,
            AssignmentRepository assignments,
            ClassCapacityService capacity,
            ConstraintService constraints,
            ConstraintConfigRepository constraintConfigs,
            ConstraintEntryRepository constraintEntries,
            RuleGroupRepository ruleGroups,
            SchedulingJobRepository schedulingJobs,
            TimetableDraftRepository drafts,
            DraftValidator draftValidator,
            TimetablePublishRepository publishes,
            SettingsService settingsService) {
        this.semesters = semesters;
        this.periods = periods;
        this.grades = grades;
        this.adminClasses = adminClasses;
        this.teachers = teachers;
        this.courses = courses;
        this.assignments = assignments;
        this.capacity = capacity;
        this.constraints = constraints;
        this.constraintConfigs = constraintConfigs;
        this.constraintEntries = constraintEntries;
        this.ruleGroups = ruleGroups;
        this.schedulingJobs = schedulingJobs;
        this.drafts = drafts;
        this.draftValidator = draftValidator;
        this.publishes = publishes;
        this.settingsService = settingsService;
    }

    @Transactional(readOnly = true)
    public PipelineDto inspect(Long requestedSemesterId) {
        List<SemesterDto> allSemesters = semesters.list();
        List<SemesterOptionDto> semesterOptions = allSemesters.stream()
                .map(s -> new SemesterOptionDto(s.id(), s.name(), s.current()))
                .toList();

        SemesterDto target = resolveTargetSemester(requestedSemesterId, allSemesters);
        Long semesterId = target == null ? null : target.id();
        String semesterName = target == null ? null : target.name();

        Map<Long, Teacher> allTeachersById = new LinkedHashMap<>();
        List<Teacher> activeTeachers = new ArrayList<>();
        for (Teacher teacher : teachers.findAllByDeletedAtIsNullOrderByNameAsc()) {
            allTeachersById.put(teacher.getId(), teacher);
            if (teacher.isActive()) {
                activeTeachers.add(teacher);
            }
        }

        Map<Long, Course> activeCoursesById = new LinkedHashMap<>();
        for (Course course : courses.findAllByDeletedAtIsNullOrderByNameAsc()) {
            if (course.isActive()) {
                activeCoursesById.put(course.getId(), course);
            }
        }

        ConstraintSettings settings = semesterId == null ? null : constraints.settings(semesterId);
        List<AdminClass> activeClasses = semesterId == null
                ? List.of()
                : adminClasses.findBySemesterIdAndDeletedAtIsNullOrderByGradeIdAscNameAsc(semesterId).stream()
                        .filter(AdminClass::isActive)
                        .toList();
        Map<Long, AdminClass> classById = new LinkedHashMap<>();
        activeClasses.forEach(c -> classById.put(c.getId(), c));

        PipelineStageDto foundationStage = buildFoundationStage(
                target, allTeachersById, activeTeachers, activeCoursesById, activeClasses, classById, settings);
        PipelineStageDto rulesStage = buildRulesStage(
                semesterId, settings, classById, activeCoursesById);

        boolean blockedByUpstream = STATUS_ERROR.equals(foundationStage.status())
                || STATUS_ERROR.equals(rulesStage.status());
        int upstreamErrors = countErrors(foundationStage) + countErrors(rulesStage);

        List<TimetableDraft> draftList = semesterId == null
                ? List.of()
                : drafts.findBySemesterIdOrderByCreatedAtDesc(semesterId);
        TimetableDraft latestDraft = draftList.isEmpty() ? null : draftList.get(0);
        Optional<TimetablePublish> activePublish = semesterId == null
                ? Optional.empty()
                : publishes.findFirstBySemesterIdAndStatusOrderByPublishedAtDesc(
                        semesterId, TimetablePublish.ACTIVE);

        DraftValidator.ValidationResult draftValidation = (!blockedByUpstream && latestDraft != null)
                ? draftValidator.validateDraft(latestDraft.getId())
                : null;

        PipelineStageDto schedulingStage = buildSchedulingStage(
                semesterId, blockedByUpstream, upstreamErrors, latestDraft, draftValidation, activePublish);
        PipelineStageDto publishStage = buildPublishStage(
                semesterId, blockedByUpstream, latestDraft, draftValidation, activePublish);

        List<PipelineStageDto> stages = List.of(
                foundationStage, rulesStage, schedulingStage, publishStage);
        String overallStatus = resolveOverallStatus(stages, schedulingStage, publishStage);
        PipelineActionDto nextAction = resolveNextAction(
                foundationStage, rulesStage, schedulingStage, publishStage);

        return new PipelineDto(semesterId, semesterName, semesterOptions, overallStatus, stages, nextAction);
    }

    private SemesterDto resolveTargetSemester(Long requestedSemesterId, List<SemesterDto> allSemesters) {
        if (requestedSemesterId != null) {
            var semester = semesters.require(requestedSemesterId);
            return new SemesterDto(
                    semester.getId(), semester.getName(), semester.getStartDate(),
                    semester.getEndDate(), semester.isCurrent(), semester.isActive());
        }
        return semesters.current().orElseGet(() -> allSemesters.isEmpty() ? null : allSemesters.get(0));
    }

    private PipelineStageDto buildFoundationStage(
            SemesterDto semester,
            Map<Long, Teacher> allTeachersById,
            List<Teacher> activeTeachers,
            Map<Long, Course> activeCoursesById,
            List<AdminClass> activeClasses,
            Map<Long, AdminClass> classById,
            ConstraintSettings settings) {
        List<PipelineDiagnosticDto> diagnostics = new ArrayList<>();
        Long semesterId = semester == null ? null : semester.id();
        String dingtalkSyncRoute = settingsService.dingtalkEnabled()
                ? "/settings/general#dingtalk-integration"
                : null;

        if (semester == null) {
            diagnostics.add(diag(
                    "SEMESTER_MISSING", SEVERITY_ERROR, "尚未创建学期",
                    "当前系统还没有有效学期，请先创建学期并设为当前学期",
                    "去创建学期", "/data/semesters", Map.of()));
            if (activeTeachers.isEmpty()) {
                diagnostics.add(diag(
                        "TEACHERS_MISSING", SEVERITY_ERROR, "尚未录入教师",
                        "系统内还没有启用的教师数据，请先录入或导入教师",
                        "去录入教师", "/data/teachers", dingtalkMeta(dingtalkSyncRoute)));
            }
            if (activeCoursesById.isEmpty()) {
                diagnostics.add(diag(
                        "COURSES_MISSING", SEVERITY_ERROR, "尚未录入课程",
                        "系统内还没有启用的课程数据，请先录入课程",
                        "去录入课程", "/data/courses", Map.of()));
            }
            List<PipelineSubNodeDto> subNodes = List.of(
                    new PipelineSubNodeDto(
                            "semester-schedule", "学期与作息", STATUS_ERROR,
                            "未创建学期", "去创建学期", "/data/semesters", null),
                    new PipelineSubNodeDto(
                            "org-teachers", "组织与教师", STATUS_ERROR,
                            activeTeachers.size() + " 位教师 · 需先创建学期",
                            activeTeachers.isEmpty() ? "去录入教师" : "去创建学期",
                            activeTeachers.isEmpty() ? "/data/teachers" : "/data/semesters",
                            activeTeachers.isEmpty() ? dingtalkSyncRoute : null),
                    new PipelineSubNodeDto(
                            "courses-matrix", "课程与任课表", STATUS_ERROR,
                            activeCoursesById.size() + " 门课程 · 需先创建学期",
                            activeCoursesById.isEmpty() ? "去录入课程" : "去创建学期",
                            activeCoursesById.isEmpty() ? "/data/courses" : "/data/semesters",
                            null));
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("periodCount", 0);
            metrics.put("gradeCount", 0);
            metrics.put("classCount", 0);
            metrics.put("teacherCount", activeTeachers.size());
            metrics.put("courseCount", activeCoursesById.size());
            metrics.put("assignmentCount", 0);
            metrics.put("totalWeeklyLessons", 0);
            metrics.put("placeholderTeacherCount", 0);
            metrics.put("capacityShortageCount", 0);
            return new PipelineStageDto(
                    "foundation", "初始数据准备", "配置学期作息、年级班级、教师课程与任课表",
                    STATUS_ERROR, "尚未创建学期，请先完成基础开局",
                    metrics, subNodes, diagnostics, firstActionFrom(diagnostics, "/data/semesters", "去创建学期"));
        }

        List<Period> periodList = periods.findBySemesterIdOrderByDayOfWeekAscPeriodNoAsc(semesterId);
        List<Grade> activeGrades = grades.findBySemesterIdAndDeletedAtIsNullOrderBySortOrderAscNameAsc(semesterId)
                .stream().filter(Grade::isActive).toList();
        List<Assignment> activeAssignments = assignments.findBySemesterIdAndDeletedAtIsNull(semesterId);

        if (periodList.isEmpty()) {
            diagnostics.add(diag(
                    "PERIODS_MISSING", SEVERITY_ERROR, "尚未配置作息表",
                    "当前学期作息课节数为 0，排课前必须配置作息表",
                    "配置作息表", "/data/semesters/" + semesterId + "/schedule", Map.of()));
        }
        if (activeGrades.isEmpty()) {
            diagnostics.add(diag(
                    "GRADES_MISSING", SEVERITY_ERROR, "尚未录入年级",
                    "当前学期还没有启用的年级，请先添加年级",
                    "去录入年级", "/data/grades", dingtalkMeta(dingtalkSyncRoute)));
        }
        if (activeClasses.isEmpty()) {
            diagnostics.add(diag(
                    "CLASSES_MISSING", SEVERITY_ERROR, "尚未录入行政班",
                    "当前学期还没有启用的行政班，请先添加班级",
                    "去录入行政班", "/data/classes", dingtalkMeta(dingtalkSyncRoute)));
        }
        if (activeTeachers.isEmpty()) {
            diagnostics.add(diag(
                    "TEACHERS_MISSING", SEVERITY_ERROR, "尚未录入教师",
                    "系统内还没有启用的教师数据，请先录入或导入教师",
                    "去录入教师", "/data/teachers", dingtalkMeta(dingtalkSyncRoute)));
        }
        if (activeCoursesById.isEmpty()) {
            diagnostics.add(diag(
                    "COURSES_MISSING", SEVERITY_ERROR, "尚未录入课程",
                    "系统内还没有启用的课程数据，请先录入课程",
                    "去录入课程", "/data/courses", Map.of()));
        }
        if (activeAssignments.isEmpty()) {
            diagnostics.add(diag(
                    "ASSIGNMENTS_MISSING", SEVERITY_ERROR, "尚未录入任课表",
                    "当前学期有效授课任务数为 0，请导入或录入任课表",
                    "去录入任课表", "/data/teaching-matrix?semesterId=" + semesterId, Map.of()));
        }

        int capacityShortageCount = 0;
        if (!periodList.isEmpty() && !activeAssignments.isEmpty()) {
            List<ClassCapacityPlanner.Load> shortages = capacity.shortages(semesterId, settings);
            for (ClassCapacityPlanner.Load load : shortages) {
                AdminClass adminClass = classById.get(load.classId());
                if (adminClass == null) {
                    continue;
                }
                capacityShortageCount++;
                String route = teachingMatrixRoute(semesterId, adminClass.getGradeId(), adminClass.getId(), null);
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("classId", load.classId());
                meta.put("gradeId", adminClass.getGradeId());
                meta.put("required", load.required());
                meta.put("available", load.available());
                meta.put("shortage", load.shortage());
                diagnostics.add(diag(
                        "CLASS_CAPACITY_EXCEEDED", SEVERITY_ERROR,
                        "「" + adminClass.getName() + "」周课时超标",
                        "「" + adminClass.getName() + "」周总课时 " + load.required()
                                + " 节，超出净可用课节 " + load.available() + " 节（缺 " + load.shortage() + " 节），请减少授课任务或调整不上课时段",
                        "去任课表修复", route, meta));
            }
        }

        Map<Long, Integer> assignmentCountByClass = new LinkedHashMap<>();
        Map<Long, PlaceholderAggregation> placeholderByTeacher = new LinkedHashMap<>();
        int totalWeeklyLessons = 0;
        for (Assignment assignment : activeAssignments) {
            totalWeeklyLessons += assignment.getWeeklyLessons();
            if (assignment.getAdminClassId() != null) {
                assignmentCountByClass.merge(assignment.getAdminClassId(), 1, Integer::sum);
            }
            Teacher teacher = assignment.getTeacherId() == null ? null : allTeachersById.get(assignment.getTeacherId());
            if (teacher != null && teacher.isPlaceholder() && teacher.getDeletedAt() == null) {
                PlaceholderAggregation agg = placeholderByTeacher.computeIfAbsent(
                        teacher.getId(), ignored -> new PlaceholderAggregation(teacher));
                Course course = assignment.getCourseId() == null ? null : activeCoursesById.get(assignment.getCourseId());
                if (course != null) {
                    agg.courseNames.add(course.getName());
                }
                if (assignment.getAdminClassId() != null) {
                    agg.classIds.add(assignment.getAdminClassId());
                    AdminClass adminClass = classById.get(assignment.getAdminClassId());
                    if (adminClass != null && agg.firstGradeId == null) {
                        agg.firstGradeId = adminClass.getGradeId();
                    }
                }
            }
        }

        for (PlaceholderAggregation agg : placeholderByTeacher.values()) {
            String coursesLabel = agg.courseNames.isEmpty()
                    ? "未命名课程"
                    : String.join("、", agg.courseNames);
            String route = teachingMatrixRoute(semesterId, agg.firstGradeId, null, agg.teacher.getId());
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("teacherId", agg.teacher.getId());
            meta.put("gradeId", agg.firstGradeId);
            meta.put("classCount", agg.classIds.size());
            meta.put("courses", List.copyOf(agg.courseNames));
            diagnostics.add(diag(
                    "PLACEHOLDER_TEACHER_ASSIGNED", SEVERITY_WARNING,
                    "存在占位教师「" + agg.teacher.getName() + "」",
                    "占位教师「" + agg.teacher.getName() + "」仍承担 " + agg.classIds.size()
                            + " 个班级的 " + coursesLabel + " 授课任务，建议替换为真实教师",
                    "处理占位教师", route, meta));
        }

        if (!activeAssignments.isEmpty()) {
            for (AdminClass adminClass : activeClasses) {
                if (assignmentCountByClass.getOrDefault(adminClass.getId(), 0) == 0) {
                    String route = teachingMatrixRoute(semesterId, adminClass.getGradeId(), adminClass.getId(), null);
                    Map<String, Object> meta = new LinkedHashMap<>();
                    meta.put("classId", adminClass.getId());
                    meta.put("gradeId", adminClass.getGradeId());
                    diagnostics.add(diag(
                            "CLASS_WITHOUT_ASSIGNMENTS", SEVERITY_WARNING,
                            "「" + adminClass.getName() + "」尚无授课任务",
                            "「" + adminClass.getName() + "」在本学期有效授课任务数为 0，请核对是否漏填",
                            "去任课表补充", route, meta));
                }
            }
        }

        boolean hasError = diagnostics.stream().anyMatch(d -> SEVERITY_ERROR.equals(d.severity()));
        boolean hasWarning = diagnostics.stream().anyMatch(d -> SEVERITY_WARNING.equals(d.severity()));
        String stageStatus = hasError ? STATUS_ERROR : (hasWarning ? STATUS_WARNING : STATUS_DONE);

        if (!hasError && !hasWarning) {
            diagnostics.add(diag(
                    "FOUNDATION_READY", SEVERITY_OK, "初始数据已就绪",
                    activeClasses.size() + " 个行政班共 " + totalWeeklyLessons
                            + " 节周课时，均在净可用课节容量内",
                    null, null, Map.of()));
        }

        List<PipelineSubNodeDto> subNodes = buildFoundationSubNodes(
                semester, periodList.size(), activeGrades.size(), activeClasses.size(),
                activeTeachers.size(), activeCoursesById.size(), activeAssignments.size(),
                totalWeeklyLessons, placeholderByTeacher.size(), capacityShortageCount,
                assignmentCountByClass.size(), dingtalkSyncRoute);

        String summary = hasError
                ? "存在 " + countSeverity(diagnostics, SEVERITY_ERROR) + " 项前置缺失或超标待修复"
                : (hasWarning
                        ? "基础数据已连通，含 " + countSeverity(diagnostics, SEVERITY_WARNING) + " 项提醒待确认"
                        : activeClasses.size() + " 班 · " + activeAssignments.size() + " 条任课（" + totalWeeklyLessons + " 节/周）");

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("periodCount", periodList.size());
        metrics.put("gradeCount", activeGrades.size());
        metrics.put("classCount", activeClasses.size());
        metrics.put("teacherCount", activeTeachers.size());
        metrics.put("courseCount", activeCoursesById.size());
        metrics.put("assignmentCount", activeAssignments.size());
        metrics.put("totalWeeklyLessons", totalWeeklyLessons);
        metrics.put("placeholderTeacherCount", placeholderByTeacher.size());
        metrics.put("capacityShortageCount", capacityShortageCount);

        PipelineActionDto primaryAction = firstActionFrom(
                diagnostics,
                "/data/teaching-matrix?semesterId=" + semesterId,
                "查看任课表");

        return new PipelineStageDto(
                "foundation", "初始数据准备", "配置学期作息、年级班级、教师课程与任课表",
                stageStatus, summary, metrics, subNodes, diagnostics, primaryAction);
    }

    private List<PipelineSubNodeDto> buildFoundationSubNodes(
            SemesterDto semester,
            int periodCount,
            int gradeCount,
            int classCount,
            int teacherCount,
            int courseCount,
            int assignmentCount,
            int totalWeeklyLessons,
            int placeholderCount,
            int capacityShortageCount,
            int assignedClassCount,
            String dingtalkSyncRoute) {
        Long semesterId = semester.id();
        String scheduleStatus = periodCount == 0 ? STATUS_ERROR : STATUS_DONE;
        PipelineSubNodeDto scheduleNode = new PipelineSubNodeDto(
                "semester-schedule", "学期与作息", scheduleStatus,
                periodCount == 0 ? "未配置作息课节" : semester.name() + " · " + periodCount + " 节/周",
                periodCount == 0 ? "配置作息表" : "查看作息",
                "/data/semesters/" + semesterId + "/schedule", null);

        String orgStatus = (gradeCount == 0 || classCount == 0 || teacherCount == 0)
                ? STATUS_ERROR
                : (placeholderCount > 0 ? STATUS_WARNING : STATUS_DONE);
        String orgRoute = gradeCount == 0 ? "/data/grades"
                : (classCount == 0 ? "/data/classes"
                        : (teacherCount == 0 ? "/data/teachers" : "/data/classes"));
        String orgSummary = gradeCount + " 年级 · " + classCount + " 班 · " + teacherCount + " 教师"
                + (placeholderCount > 0 ? "（含 " + placeholderCount + " 占位）" : "");
        PipelineSubNodeDto orgNode = new PipelineSubNodeDto(
                "org-teachers", "组织与教师", orgStatus, orgSummary,
                orgStatus.equals(STATUS_ERROR) ? "去补齐" : "查看档案", orgRoute,
                orgStatus.equals(STATUS_ERROR) ? dingtalkSyncRoute : null);

        boolean hasUnassignedClass = assignmentCount > 0 && assignedClassCount < classCount;
        String matrixStatus = (courseCount == 0 || assignmentCount == 0 || capacityShortageCount > 0)
                ? STATUS_ERROR
                : ((placeholderCount > 0 || hasUnassignedClass) ? STATUS_WARNING : STATUS_DONE);
        String matrixRoute = courseCount == 0
                ? "/data/courses"
                : "/data/teaching-matrix?semesterId=" + semesterId;
        String matrixSummary = courseCount + " 门课 · " + assignmentCount + " 条任课（" + totalWeeklyLessons + " 节/周）";
        PipelineSubNodeDto matrixNode = new PipelineSubNodeDto(
                "courses-matrix", "课程与任课表", matrixStatus, matrixSummary,
                matrixStatus.equals(STATUS_ERROR) ? "去修复" : "查看任课表", matrixRoute, null);

        return List.of(scheduleNode, orgNode, matrixNode);
    }

    private PipelineStageDto buildRulesStage(
            Long semesterId,
            ConstraintSettings settings,
            Map<Long, AdminClass> classById,
            Map<Long, Course> activeCoursesById) {
        if (semesterId == null) {
            return new PipelineStageDto(
                    "rules", "排课规则设置", "配置不上课时段、课程固排与教学偏好规则",
                    STATUS_PENDING, "需先在阶段 1 创建学期",
                    Map.of("activeRuleCount", 0, "ruleGroupCount", 0, "hardConflictCount", 0),
                    List.of(), List.of(),
                    new PipelineActionDto("配置排课规则", "/rules", true, "请先创建学期"));
        }

        Map<String, ConstraintConfig> configByType = new LinkedHashMap<>();
        int customSwitchCount = 0;
        for (ConstraintConfig cfg : constraintConfigs.findBySemesterId(semesterId)) {
            configByType.put(cfg.getType(), cfg);
            if (cfg.getDeletedAt() == null && cfg.isEnabled()
                    && !ConstraintType.TEACHER_CONFLICT.name().equals(cfg.getType())
                    && !ConstraintType.CLASS_CONFLICT.name().equals(cfg.getType())
                    && !isEntryBackedType(cfg.getType())) {
                customSwitchCount++;
            }
        }

        int activeEntryCount = 0;
        for (ConstraintEntry entry : constraintEntries.findBySemesterId(semesterId)) {
            if (entry.getDeletedAt() != null || !entry.isEnabled()) {
                continue;
            }
            ConstraintConfig cfg = configByType.get(entry.getType());
            if (cfg != null && (!cfg.isEnabled() || cfg.getDeletedAt() != null)) {
                continue;
            }
            activeEntryCount++;
        }

        int customGroupCount = (int) ruleGroups.findByDeletedAtIsNullOrderByGroupTypeAscNameAsc().stream()
                .filter(g -> !g.isAutoFilled())
                .filter(g -> g.getSemesterId() == null || semesterId.equals(g.getSemesterId()))
                .count();
        int activeRuleCount = activeEntryCount + customSwitchCount;

        Map<Long, String> classNames = new LinkedHashMap<>();
        classById.forEach((id, ac) -> classNames.put(id, ac.getName()));
        Map<Long, String> courseNames = new LinkedHashMap<>();
        activeCoursesById.forEach((id, course) -> courseNames.put(id, course.getName()));

        List<FixedCourseSlotFact> hardFixedFacts = CourseFixedSlotResolver.resolve(
                        settings, capacity.offeredCourses(semesterId), capacity.gradeByClass(semesterId))
                .stream()
                .filter(fact -> fact.control().hard())
                .toList();

        List<PipelineDiagnosticDto> diagnostics = new ArrayList<>();
        Map<ClassSlotKey, List<FixedCourseSlotFact>> byClassSlot = new LinkedHashMap<>();
        for (FixedCourseSlotFact fact : hardFixedFacts) {
            if (settings != null && settings.classUnavailable(fact.adminClassId(), fact.dayOfWeek(), fact.periodNo())) {
                String className = classNames.getOrDefault(fact.adminClassId(), "班级#" + fact.adminClassId());
                String courseName = courseNames.getOrDefault(fact.courseId(), "课程#" + fact.courseId());
                String slot = CourseFixedSlotResolver.slotLabel(fact.dayOfWeek(), fact.periodNo());
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("classId", fact.adminClassId());
                meta.put("courseId", fact.courseId());
                meta.put("dayOfWeek", fact.dayOfWeek());
                meta.put("periodNo", fact.periodNo());
                diagnostics.add(diag(
                        "RULE_FIXED_SLOT_UNAVAILABLE_CONFLICT", SEVERITY_ERROR,
                        "课程固排与不上课时段冲突",
                        "「" + className + "」的「" + courseName + "」在 " + slot + " 设为硬固排，与每周不上课时段重叠",
                        "去规则页修复", "/rules", meta));
            }
            byClassSlot.computeIfAbsent(
                    new ClassSlotKey(fact.adminClassId(), fact.dayOfWeek(), fact.periodNo()),
                    ignored -> new ArrayList<>()).add(fact);
        }

        for (Map.Entry<ClassSlotKey, List<FixedCourseSlotFact>> entry : byClassSlot.entrySet()) {
            List<FixedCourseSlotFact> facts = entry.getValue();
            List<Long> distinctCourseIds = facts.stream().map(FixedCourseSlotFact::courseId).distinct().toList();
            if (distinctCourseIds.size() < 2) {
                continue;
            }
            ClassSlotKey key = entry.getKey();
            String className = classNames.getOrDefault(key.classId(), "班级#" + key.classId());
            List<String> names = distinctCourseIds.stream()
                    .map(id -> "「" + courseNames.getOrDefault(id, "课程#" + id) + "」")
                    .toList();
            String slot = CourseFixedSlotResolver.slotLabel(key.dayOfWeek(), key.periodNo());
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("classId", key.classId());
            meta.put("dayOfWeek", key.dayOfWeek());
            meta.put("periodNo", key.periodNo());
            meta.put("courseIds", distinctCourseIds);
            diagnostics.add(diag(
                    "RULE_FIXED_SLOT_CONFLICT", SEVERITY_ERROR,
                    "同一课节多门课程固排冲突",
                    "「" + className + "」在 " + slot + " 同时设置了多门课程硬固排（"
                            + String.join("、", names) + "），同一课节无法同时排多门课",
                    "去规则页修复", "/rules", meta));
        }

        boolean hasError = !diagnostics.isEmpty();
        boolean hasCustom = activeRuleCount > 0 || customGroupCount > 0;
        String status;
        String summary;
        if (hasError) {
            status = STATUS_ERROR;
            summary = "检测到 " + diagnostics.size() + " 处硬固排冲突，需修复后才能排课";
        } else if (hasCustom) {
            status = STATUS_DONE;
            summary = "已启用 " + activeRuleCount + " 条自定义规则"
                    + (customGroupCount > 0 ? " · " + customGroupCount + " 个规则分组" : "");
            diagnostics.add(diag(
                    "RULES_CONFIGURED", SEVERITY_OK, "排课规则已配置",
                    summary + "，硬固排预检无冲突",
                    null, null, Map.of()));
        } else {
            status = STATUS_READY;
            summary = "已内置防冲突底线，可直接排课或按需添加规则";
            diagnostics.add(diag(
                    "RULES_BASELINE_READY", SEVERITY_OK, "已内置防冲突底线",
                    "已内置防冲突底线（教师不冲突、班级不冲突），可直接排课或按需添加规则",
                    null, null, Map.of()));
        }

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("activeRuleCount", activeRuleCount);
        metrics.put("ruleGroupCount", customGroupCount);
        metrics.put("hardConflictCount", countSeverity(diagnostics, SEVERITY_ERROR));

        PipelineActionDto primaryAction = hasError
                ? firstActionFrom(diagnostics, "/rules", "去规则页修复")
                : new PipelineActionDto(hasCustom ? "管理排课规则" : "配置排课规则", "/rules", false, null);

        return new PipelineStageDto(
                "rules", "排课规则设置", "设置不上课时段、课程固排、教师禁排与教学偏好",
                status, summary, metrics, List.of(), diagnostics, primaryAction);
    }

    private PipelineStageDto buildSchedulingStage(
            Long semesterId,
            boolean blockedByUpstream,
            int upstreamErrors,
            TimetableDraft latestDraft,
            DraftValidator.ValidationResult validation,
            Optional<TimetablePublish> activePublish) {
        if (blockedByUpstream) {
            String reason = "前置阶段存在 " + upstreamErrors + " 项阻断错误，请先修复后再自动排课";
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("upstreamErrors", upstreamErrors);
            return new PipelineStageDto(
                    "scheduling", "自动排课", "运行智能求解器生成无冲突课表草稿",
                    STATUS_BLOCKED, reason,
                    metrics, List.of(), List.of(),
                    new PipelineActionDto("开始自动排课", "/workbench", true, reason));
        }

        List<SchedulingJob> jobs = schedulingJobs.findBySemesterIdOrderByCreatedAtDesc(semesterId);
        SchedulingJob latestJob = jobs.isEmpty() ? null : jobs.get(0);
        if (latestJob != null && (SchedulingJob.PENDING.equals(latestJob.getStatus())
                || SchedulingJob.RUNNING.equals(latestJob.getStatus()))) {
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("jobId", latestJob.getId());
            metrics.put("jobStatus", latestJob.getStatus());
            metrics.put("progress", latestJob.getProgress());
            return new PipelineStageDto(
                    "scheduling", "自动排课", "运行智能求解器生成无冲突课表草稿",
                    STATUS_RUNNING, "排课任务正在执行中（进度 " + latestJob.getProgress() + "%）",
                    metrics, List.of(), List.of(),
                    new PipelineActionDto("查看排课进度", "/workbench", false, null));
        }

        if (latestDraft == null) {
            return new PipelineStageDto(
                    "scheduling", "自动排课", "运行智能求解器生成无冲突课表草稿",
                    STATUS_READY, "前置检查已通过，可立即开始自动排课",
                    Map.of(), List.of(),
                    List.of(diag("SCHEDULING_READY", SEVERITY_OK, "准备就绪",
                            "数据与规则均无阻断错误，可进入工作台启动自动排课",
                            null, null, Map.of())),
                    new PipelineActionDto("开始自动排课", "/workbench", false, null));
        }

        boolean publishable = validation != null && validation.publishable();
        // When an earlier draft is already published, a newer draft's publishable() is false due to
        // SEMESTER_ALREADY_PUBLISHED; validation.valid() still verifies all content blockers (empty/unscheduled/invalid/hard).
        boolean alreadyPublished = activePublish.isPresent()
                && (activePublish.get().getDraftId().equals(latestDraft.getId())
                        || (validation != null && validation.valid()));
        boolean done = publishable || alreadyPublished;

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("latestDraftId", latestDraft.getId());
        metrics.put("latestDraftName", latestDraft.getName());
        metrics.put("hardConflicts", validation == null ? 0 : validation.hardConflicts());
        metrics.put("publishable", publishable);

        if (done) {
            String message = alreadyPublished
                    ? "已完成自动排课并发布基线课表"
                    : "最新草稿「" + latestDraft.getName() + "」已生成且通过全部发布校验";
            return new PipelineStageDto(
                    "scheduling", "自动排课", "运行智能求解器生成无冲突课表草稿",
                    STATUS_DONE, message,
                    metrics, List.of(),
                    List.of(diag("SCHEDULING_DONE", SEVERITY_OK, "排课草稿已就绪", message, null, null, Map.of())),
                    new PipelineActionDto("查看排课草稿", "/workbench/drafts/" + latestDraft.getId(), false, null));
        }

        String blockerMsg = (validation != null && !validation.blockers().isEmpty())
                ? validation.blockers().get(0).message()
                : "最新草稿存在未排课节或冲突，尚不可直接发布";
        String draftRoute = "/workbench/drafts/" + latestDraft.getId();
        return new PipelineStageDto(
                "scheduling", "自动排课", "运行智能求解器生成无冲突课表草稿",
                STATUS_WARNING, blockerMsg,
                metrics, List.of(),
                List.of(diag("DRAFT_NOT_PUBLISHABLE", SEVERITY_WARNING,
                        "草稿尚不可发布", blockerMsg,
                        "前往草稿微调", draftRoute, Map.of("draftId", latestDraft.getId()))),
                new PipelineActionDto("前往草稿微调", draftRoute, false, null));
    }

    private PipelineStageDto buildPublishStage(
            Long semesterId,
            boolean blockedByUpstream,
            TimetableDraft latestDraft,
            DraftValidator.ValidationResult validation,
            Optional<TimetablePublish> activePublish) {
        if (semesterId != null && activePublish.isPresent()) {
            TimetablePublish publish = activePublish.get();
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("publishedAt", publish.getPublishedAt());
            metrics.put("publishedDraftId", publish.getDraftId());
            metrics.put("publishedBy", publish.getPublishedBy());
            if (latestDraft != null) {
                metrics.put("latestDraftId", latestDraft.getId());
            }
            return new PipelineStageDto(
                    "publish", "手动微调与发布", "人工微调课表草稿并发布全校正式基线课表",
                    STATUS_DONE, "已发布全校基线课表",
                    metrics, List.of(),
                    List.of(diag("TIMETABLE_PUBLISHED", SEVERITY_OK, "基线课表已发布",
                            "全校基线课表已发布，教师与班级可查看课表或发起调代课",
                            null, null, Map.of())),
                    new PipelineActionDto("查看已发布课表", "/workbench/timetable", false, null));
        }

        if (latestDraft != null) {
            String draftRoute = "/workbench/drafts/" + latestDraft.getId();
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("latestDraftId", latestDraft.getId());
            metrics.put("latestDraftName", latestDraft.getName());
            if (validation != null) {
                metrics.put("publishable", validation.publishable());
            }
            return new PipelineStageDto(
                    "publish", "手动微调与发布", "人工微调课表草稿并发布全校正式基线课表",
                    STATUS_READY, "最新草稿「" + latestDraft.getName() + "」等待微调或发布",
                    metrics, List.of(), List.of(),
                    new PipelineActionDto("进入草稿微调", draftRoute, false, null));
        }

        String reason = blockedByUpstream
                ? "请先修复前置阻断问题并运行自动排课"
                : "请先运行自动排课生成课表草稿";
        return new PipelineStageDto(
                "publish", "手动微调与发布", "人工微调课表草稿并发布全校正式基线课表",
                STATUS_PENDING, "等待自动排课生成草稿",
                Map.of(), List.of(), List.of(),
                new PipelineActionDto("前往课表工作台", "/workbench", true, reason));
    }

    private String resolveOverallStatus(
            List<PipelineStageDto> stages,
            PipelineStageDto schedulingStage,
            PipelineStageDto publishStage) {
        if (stages.stream().anyMatch(s -> STATUS_ERROR.equals(s.status()))) {
            return STATUS_ERROR;
        }
        if (STATUS_RUNNING.equals(schedulingStage.status())) {
            return STATUS_RUNNING;
        }
        if (stages.stream().anyMatch(s -> STATUS_WARNING.equals(s.status()))) {
            return STATUS_WARNING;
        }
        if (STATUS_DONE.equals(publishStage.status())) {
            return STATUS_DONE;
        }
        return STATUS_READY;
    }

    private PipelineActionDto resolveNextAction(
            PipelineStageDto foundationStage,
            PipelineStageDto rulesStage,
            PipelineStageDto schedulingStage,
            PipelineStageDto publishStage) {
        if (STATUS_ERROR.equals(foundationStage.status())) {
            return foundationStage.primaryAction();
        }
        if (STATUS_ERROR.equals(rulesStage.status())) {
            return rulesStage.primaryAction();
        }
        if (STATUS_RUNNING.equals(schedulingStage.status())
                || STATUS_READY.equals(schedulingStage.status())
                || STATUS_WARNING.equals(schedulingStage.status())) {
            return schedulingStage.primaryAction();
        }
        return publishStage.primaryAction();
    }

    private static boolean isEntryBackedType(String typeName) {
        try {
            return ConstraintType.valueOf(typeName).isEntryBacked();
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static String teachingMatrixRoute(
            Long semesterId, Long gradeId, Long classId, Long highlightTeacherId) {
        StringBuilder sb = new StringBuilder("/data/teaching-matrix?semesterId=").append(semesterId);
        if (gradeId != null) {
            sb.append("&gradeId=").append(gradeId);
        }
        if (classId != null) {
            sb.append("&classId=").append(classId);
        }
        if (highlightTeacherId != null) {
            sb.append("&highlightTeacherId=").append(highlightTeacherId);
        }
        return sb.toString();
    }

    private static PipelineDiagnosticDto diag(
            String code,
            String severity,
            String title,
            String message,
            String actionLabel,
            String actionRoute,
            Map<String, Object> metadata) {
        return new PipelineDiagnosticDto(code, severity, title, message, actionLabel, actionRoute, metadata);
    }

    /** Adds the DingTalk sync shortcut only when the integration is enabled. */
    private static Map<String, Object> dingtalkMeta(String dingtalkSyncRoute) {
        if (dingtalkSyncRoute == null) {
            return Map.of();
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("dingtalkSyncRoute", dingtalkSyncRoute);
        return metadata;
    }

    private static PipelineActionDto firstActionFrom(
            List<PipelineDiagnosticDto> diagnostics, String fallbackRoute, String fallbackLabel) {
        for (String severity : List.of(SEVERITY_ERROR, SEVERITY_WARNING)) {
            for (PipelineDiagnosticDto d : diagnostics) {
                if (severity.equals(d.severity()) && d.actionRoute() != null) {
                    return new PipelineActionDto(d.actionLabel(), d.actionRoute(), false, null);
                }
            }
        }
        return new PipelineActionDto(fallbackLabel, fallbackRoute, false, null);
    }

    private static int countErrors(PipelineStageDto stage) {
        return countSeverity(stage.diagnostics(), SEVERITY_ERROR);
    }

    private static int countSeverity(List<PipelineDiagnosticDto> diagnostics, String severity) {
        return (int) diagnostics.stream().filter(d -> severity.equals(d.severity())).count();
    }

    private record ClassSlotKey(long classId, int dayOfWeek, int periodNo) {}

    private static final class PlaceholderAggregation {
        private final Teacher teacher;
        private final Set<String> courseNames = new LinkedHashSet<>();
        private final Set<Long> classIds = new LinkedHashSet<>();
        private Long firstGradeId;

        private PlaceholderAggregation(Teacher teacher) {
            this.teacher = teacher;
        }
    }
}
