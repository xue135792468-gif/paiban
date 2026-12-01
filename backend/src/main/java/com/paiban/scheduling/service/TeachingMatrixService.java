package com.paiban.scheduling.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paiban.common.event.SchoolDataWriteLock;
import com.paiban.common.web.ApiException;
import com.paiban.foundation.domain.AdminClass;
import com.paiban.foundation.domain.AdminClassRepository;
import com.paiban.foundation.domain.Course;
import com.paiban.foundation.domain.CourseRepository;
import com.paiban.foundation.domain.Grade;
import com.paiban.foundation.domain.GradeRepository;
import com.paiban.foundation.domain.Teacher;
import com.paiban.foundation.domain.TeacherRepository;
import com.paiban.foundation.domain.TeachingClass;
import com.paiban.foundation.domain.TeachingClassRepository;
import com.paiban.foundation.service.FoundationService;
import com.paiban.foundation.service.SemesterService;
import com.paiban.foundation.web.FoundationDtos.CourseDto;
import com.paiban.foundation.web.FoundationDtos.SaveClassRequest;
import com.paiban.foundation.web.FoundationDtos.SaveCourseRequest;
import com.paiban.foundation.web.FoundationDtos.SaveTeacherRequest;
import com.paiban.foundation.web.ImportDtos.ImportError;
import com.paiban.scheduling.domain.Assignment;
import com.paiban.scheduling.domain.AssignmentRepository;
import com.paiban.scheduling.service.TeachingMatrixPlanner.Catalogue;
import com.paiban.scheduling.service.TeachingMatrixPlanner.Plan;
import com.paiban.scheduling.web.TeachingMatrixDtos.Action;
import com.paiban.scheduling.web.TeachingMatrixDtos.Options;
import com.paiban.scheduling.web.TeachingMatrixDtos.ReplacePlaceholderRequest;
import com.paiban.scheduling.web.TeachingMatrixDtos.ReplacePlaceholderResult;
import com.paiban.scheduling.web.TeachingMatrixDtos.Report;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

@Service
public class TeachingMatrixService {

    private static final String AUDIT_TYPE = "teaching-matrix";

    private final FoundationService foundation;
    private final SemesterService semesters;
    private final GradeRepository grades;
    private final AdminClassRepository classes;
    private final TeacherRepository teachers;
    private final TeachingClassRepository teachingClasses;
    private final CourseRepository courses;
    private final AssignmentRepository assignments;
    private final SchoolDataWriteLock schoolDataLock;
    private final TransactionTemplate transaction;
    private final ObjectMapper json;

    public TeachingMatrixService(FoundationService foundation, SemesterService semesters, GradeRepository grades,
            AdminClassRepository classes, TeacherRepository teachers, TeachingClassRepository teachingClasses,
            CourseRepository courses,
            AssignmentRepository assignments, SchoolDataWriteLock schoolDataLock,
            PlatformTransactionManager transactionManager, ObjectMapper json) {
        this.foundation = foundation;
        this.semesters = semesters;
        this.grades = grades;
        this.classes = classes;
        this.teachingClasses = teachingClasses;
        this.teachers = teachers;
        this.courses = courses;
        this.assignments = assignments;
        this.schoolDataLock = schoolDataLock;
        this.transaction = new TransactionTemplate(transactionManager);
        this.json = json;
    }

    @Transactional(readOnly = true)
    public Report preview(Long semesterId, Long gradeId, MultipartFile file, Options options) {
        Plan plan = plan(semesterId, gradeId, read(file), options);
        Report report = plan.report();
        return report.canCommit()
                ? report.withPreviewKey(TeachingMatrixPreviewKey.of(json, semesterId, gradeId, options, plan))
                : report;
    }

    public Report commit(Long semesterId, Long gradeId, MultipartFile file, Options options,
            String previewKey, String actor) {
        var input = read(file);
        try {
            return transaction.execute(status -> {
                schoolDataLock.acquire();
                Plan plan = plan(semesterId, gradeId, input, options);
                if (plan.report().canCommit()) {
                    String currentKey = TeachingMatrixPreviewKey.of(json, semesterId, gradeId, options, plan);
                    if (!Objects.equals(previewKey, currentKey)) {
                        throw ApiException.conflict("导入内容或基础数据已变更，请重新预演后再确认");
                    }
                    apply(semesterId, gradeId, plan);
                }
                audit(actor, semesterId, gradeId, plan.report());
                return plan.report();
            });
        } catch (ApiException | DataIntegrityViolationException ex) {
            String message = ex instanceof ApiException ? ex.getMessage() : "基础数据刚刚发生变更，请重新预演";
            Report rejected = TeachingMatrixPlanner.rejected(List.of(new ImportError(0, "提交", message))).report();
            transaction.executeWithoutResult(status -> audit(actor, semesterId, gradeId, rejected));
            if (ex instanceof ApiException api && api.getStatus() == HttpStatus.CONFLICT) {
                throw api;
            }
            return rejected;
        }
    }

    private TeachingMatrixWorkbook.Input read(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            return TeachingMatrixWorkbook.failure("请上传 Excel 文件");
        }
        try (var input = file.getInputStream()) {
            return TeachingMatrixWorkbook.read(input);
        } catch (IOException | RuntimeException ex) {
            return TeachingMatrixWorkbook.failure("无法解析 Excel 文件，请检查文件是否为有效工作簿");
        }
    }

    private Plan plan(Long semesterId, Long gradeId, TeachingMatrixWorkbook.Input input, Options options) {
        if (!input.errors().isEmpty()) {
            return TeachingMatrixPlanner.rejected(input.errors());
        }
        Grade grade = grades.findById(gradeId).orElse(null);
        if (grade == null || grade.getDeletedAt() != null || !grade.isActive()
                || !grade.getSemesterId().equals(semesterId)) {
            return TeachingMatrixPlanner.rejected(List.of(new ImportError(0, "年级", "请选择目标学期内的有效年级")));
        }
        Map<Long, Long> teachingClassIds = teachingClasses.findBySemesterId(semesterId).stream()
                .collect(Collectors.toMap(TeachingClass::getAdminClassId, TeachingClass::getId));
        Catalogue catalogue = new Catalogue(grade, classes.findBySemesterIdOrderByGradeIdAscNameAsc(semesterId),
                teachers.findAllByOrderByNameAsc(), courses.findAllByOrderByNameAsc(),
                assignments.findBySemesterIdAndRecycleSlotIsNotNull(semesterId), teachingClassIds,
                semesters.listPeriods(semesterId).size());
        return new TeachingMatrixPlanner(catalogue, options).plan(input);
    }

    private void apply(Long semesterId, Long gradeId, Plan plan) {
        Map<String, Long> teacherIds = new HashMap<>();
        for (var teacher : plan.teachers()) {
            Long id = teacher.existing() == null
                    ? foundation.createTeacher(new SaveTeacherRequest(
                            teacher.name(), null, null, null, null, true, null, teacher.placeholder())).id()
                    : teacher.existing().getId();
            teacherIds.put(teacher.name(), id);
        }
        Map<String, Long> courseIds = new HashMap<>();
        for (var course : plan.courses()) {
            Course existing = course.existing();
            Long id;
            if (existing == null) {
                var request = new SaveCourseRequest(course.name(), null, false, null,
                        course.saveAsDefault() ? course.override() : null);
                id = foundation.createCourse(request).id();
            } else {
                if (course.saveAsDefault()) {
                    existing.setWeeklyHours(course.override());
                }
                id = existing.getId();
            }
            courseIds.put(course.name(), id);
        }

        Map<String, ClassIds> classIds = new HashMap<>();
        for (var row : plan.rows()) {
            classIds.put(row.name(), applyClass(semesterId, gradeId, row, teacherIds));
        }
        for (var row : plan.rows()) {
            for (var cell : row.cells()) {
                if (cell.action() != Action.UNCHANGED) {
                    applyAssignment(semesterId, classIds.get(row.name()), courseIds, teacherIds, cell);
                }
            }
        }
    }

    private ClassIds applyClass(Long semesterId, Long gradeId, TeachingMatrixPlanner.RowPlan row,
            Map<String, Long> teacherIds) {
        if (row.action() == Action.UNCHANGED) {
            Long classId = row.existing().getId();
            return new ClassIds(classId, row.teachingClassId());
        }
        var teacher = row.headTeacher();
        Long headTeacherId = teacher == null ? null : (teacher.existing() != null
                ? teacher.existing().getId() : teacherIds.get(teacher.name()));
        var request = new SaveClassRequest(gradeId, row.name(), headTeacherId, row.students());
        var saved = row.existing() == null ? foundation.createClass(semesterId, request)
                : foundation.updateClass(row.existing().getId(), request);
        return new ClassIds(saved.id(), saved.teachingClassId());
    }

    private record ClassIds(Long adminClassId, Long teachingClassId) {}

    private void applyAssignment(Long semesterId, ClassIds classIds, Map<String, Long> courseIds,
            Map<String, Long> teacherIds, TeachingMatrixPlanner.CellPlan cell) {
        Assignment assignment = cell.existing();
        if (assignment == null) {
            assignment = new Assignment();
            assignment.setSemesterId(semesterId);
            assignment.setAdminClassId(classIds.adminClassId());
            assignment.setTeachingClassId(classIds.teachingClassId());
            assignment.setCourseId(courseIds.get(cell.course().name()));
            assignment.setCreatedAt(Instant.now());
        }
        Long teacherId = cell.teacher().existing() != null
                ? cell.teacher().existing().getId() : teacherIds.get(cell.teacher().name());
        assignment.setTeacherId(teacherId);
        assignment.setWeeklyLessons(cell.hours());
        if (cell.existing() == null) {
            assignments.save(assignment);
        }
    }

    private void audit(String actor, Long semesterId, Long gradeId, Report report) {
        String context = "学期 " + semesterId + "，年级 " + gradeId;
        if (report.canCommit()) {
            foundation.audit(actor, "IMPORT", AUDIT_TYPE, context + "，任课表已导入",
                    report.rows().size(), 0);
        } else {
            int errors = report.errors().size() + (int) report.courses().stream().filter(course -> course.missingHours()).count();
            foundation.audit(actor, "IMPORT", AUDIT_TYPE, context + "，校验未通过，未导入任何业务数据",
                    0, errors);
        }
    }

    @Transactional(readOnly = true)
    public byte[] export(Long semesterId, Long gradeId, boolean template) {
        semesters.require(semesterId);
        var selectedGrade = foundation.listGrades(semesterId).stream()
                .filter(grade -> grade.id().equals(gradeId) && grade.active())
                .findFirst()
                .orElseThrow(() -> ApiException.badRequest("请选择目标学期内的有效年级"));
        var classList = foundation.listClasses(semesterId).stream()
                .filter(adminClass -> adminClass.gradeId().equals(gradeId)).toList();
        Set<Long> selectedClasses = new HashSet<>();
        classList.forEach(adminClass -> selectedClasses.add(adminClass.id()));
        Map<Long, Map<Long, String>> teacherCells = new HashMap<>();
        Map<Long, Map<Long, Integer>> hourCells = new HashMap<>();
        Set<Long> assignedCourses = new HashSet<>();
        var teachersById = foundation.teachersById();
        for (Assignment assignment : assignments.findBySemesterIdForList(semesterId)) {
            if (selectedClasses.contains(assignment.getAdminClassId())) {
                var teacher = teachersById.get(assignment.getTeacherId());
                if (teacher != null) {
                    teacherCells.computeIfAbsent(assignment.getAdminClassId(), ignored -> new HashMap<>())
                            .put(assignment.getCourseId(), teacher.name());
                    hourCells.computeIfAbsent(assignment.getAdminClassId(), ignored -> new HashMap<>())
                            .put(assignment.getCourseId(), assignment.getWeeklyLessons());
                }
                assignedCourses.add(assignment.getCourseId());
            }
        }
        var courseList = foundation.listCourses().stream()
                .filter(course -> course.active() || assignedCourses.contains(course.id())).toList();
        List<String> courseNames = courseList.stream().map(CourseDto::name).toList();
        List<TeachingMatrixWorkbook.ExportRow> exportRows = new ArrayList<>();
        for (var adminClass : classList) {
            var headTeacher = adminClass.headTeacherId() == null ? null : teachersById.get(adminClass.headTeacherId());
            Map<Long, String> byCourseTeacher = teacherCells.getOrDefault(adminClass.id(), Map.of());
            Map<Long, Integer> byCourseHours = hourCells.getOrDefault(adminClass.id(), Map.of());
            Map<String, String> teachersByCourseName = new LinkedHashMap<>();
            Map<String, Integer> hoursByCourseName = new LinkedHashMap<>();
            if (!template) {
                for (var course : courseList) {
                    String teacherName = byCourseTeacher.get(course.id());
                    if (StringUtils.hasText(teacherName)) {
                        teachersByCourseName.put(course.name(), teacherName);
                        Integer hours = byCourseHours.get(course.id());
                        if (hours != null) {
                            hoursByCourseName.put(course.name(), hours);
                        }
                    }
                }
            }
            exportRows.add(new TeachingMatrixWorkbook.ExportRow(
                    adminClass.name(),
                    adminClass.studentCount(),
                    headTeacher == null ? null : headTeacher.name(),
                    teachersByCourseName,
                    hoursByCourseName));
        }
        try {
            return TeachingMatrixWorkbook.writeDualSheet(selectedGrade.name(), courseNames, exportRows, template);
        } catch (IOException ex) {
            throw new IllegalStateException("生成任课表失败", ex);
        }
    }

    @Transactional
    public ReplacePlaceholderResult replacePlaceholder(ReplacePlaceholderRequest request, String actor) {
        schoolDataLock.acquire();
        if (semesters.list().stream().noneMatch(s -> s.id().equals(request.semesterId()))) {
            throw ApiException.badRequest("学期不存在或已删除");
        }
        Set<Long> gradeClassIds = null;
        if (request.gradeId() != null) {
            Grade grade = grades.findById(request.gradeId()).orElse(null);
            if (grade == null || grade.getDeletedAt() != null || !grade.isActive()
                    || !grade.getSemesterId().equals(request.semesterId())) {
                throw ApiException.badRequest("请选择目标学期内的有效年级");
            }
            gradeClassIds = classes.findByGradeIdAndDeletedAtIsNull(request.gradeId()).stream()
                    .filter(c -> c.getSemesterId().equals(request.semesterId()))
                    .map(AdminClass::getId)
                    .collect(Collectors.toSet());
        }
        if (Objects.equals(request.placeholderTeacherId(), request.targetTeacherId())) {
            throw ApiException.badRequest("原占位教师与目标教师不能相同");
        }
        Teacher source = teachers.findById(request.placeholderTeacherId()).orElse(null);
        if (source == null || source.getDeletedAt() != null) {
            throw ApiException.badRequest("原占位教师不存在或已删除");
        }
        Teacher target = teachers.findById(request.targetTeacherId()).orElse(null);
        if (target == null || target.getDeletedAt() != null || !target.isActive()) {
            throw ApiException.badRequest("目标教师不存在、已停用或已删除");
        }
        if (target.isPlaceholder()) {
            throw ApiException.badRequest("目标教师不能是占位教师");
        }
        int updatedCount = 0;
        for (Assignment assignment : assignments.findBySemesterIdAndDeletedAtIsNull(request.semesterId())) {
            if (!Objects.equals(assignment.getTeacherId(), source.getId())) {
                continue;
            }
            if (gradeClassIds != null && !gradeClassIds.contains(assignment.getAdminClassId())) {
                continue;
            }
            assignment.setTeacherId(target.getId());
            updatedCount++;
        }
        String scope = request.gradeId() == null ? "全校" : "年级 " + request.gradeId();
        String detail = "学期 " + request.semesterId() + "，" + scope + "，将占位教师 "
                + source.getName() + "(#" + source.getId() + ") 替换为 "
                + target.getName() + "(#" + target.getId() + ")，共更新 " + updatedCount + " 条授课任务";
        foundation.audit(
                StringUtils.hasText(actor) ? actor : "system",
                "ASSIGNMENT_BATCH_REPLACE",
                AUDIT_TYPE,
                detail,
                updatedCount,
                0);
        return new ReplacePlaceholderResult(
                updatedCount, source.getId(), source.getName(), target.getId(), target.getName());
    }
}
