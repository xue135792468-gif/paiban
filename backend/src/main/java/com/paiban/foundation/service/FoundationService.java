package com.paiban.foundation.service;

import com.paiban.common.event.HomeroomChangedEvent;
import com.paiban.common.event.SchoolDataWriteLock;
import com.paiban.common.web.ApiException;
import com.paiban.foundation.domain.AdminClass;
import com.paiban.foundation.domain.AdminClassRepository;
import com.paiban.foundation.domain.AdminPositionClassifier;
import com.paiban.foundation.domain.AuditLog;
import com.paiban.foundation.domain.AuditLogRepository;
import com.paiban.foundation.domain.Course;
import com.paiban.foundation.domain.CourseRepository;
import com.paiban.foundation.domain.Grade;
import com.paiban.foundation.domain.GradeRepository;
import com.paiban.foundation.domain.StaffType;
import com.paiban.foundation.domain.Teacher;
import com.paiban.foundation.domain.TeacherRepository;
import com.paiban.foundation.domain.TeachingClass;
import com.paiban.foundation.domain.TeachingClassRepository;
import com.paiban.foundation.web.FoundationDtos.AuditLogDto;
import com.paiban.foundation.web.FoundationDtos.ClassDto;
import com.paiban.foundation.web.FoundationDtos.CourseDto;
import com.paiban.foundation.web.FoundationDtos.GradeDto;
import com.paiban.foundation.web.FoundationDtos.SaveClassRequest;
import com.paiban.foundation.web.FoundationDtos.SaveCourseRequest;
import com.paiban.foundation.web.FoundationDtos.SaveGradeRequest;
import com.paiban.foundation.web.FoundationDtos.SaveTeacherRequest;
import com.paiban.foundation.web.FoundationDtos.TeacherDto;
import com.paiban.identity.service.AccountMutationGuard;
import com.paiban.identity.service.DingTalkBindingPolicy;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class FoundationService {

    private final TeacherRepository teachers;
    private final CourseRepository courses;
    private final GradeRepository grades;
    private final AdminClassRepository classes;
    private final TeachingClassRepository teachingClasses;
    private final AuditLogRepository auditLogs;
    private final SemesterService semesters;
    private final AccountMutationGuard accountMutationGuard;
    private final DingTalkBindingPolicy dingTalkBindingPolicy;
    private final EntityManager entityManager;

    private final SchoolDataWriteLock schoolDataLock;
    private final ApplicationEventPublisher events;

    public FoundationService(
            TeacherRepository teachers,
            CourseRepository courses,
            GradeRepository grades,
            AdminClassRepository classes,
            TeachingClassRepository teachingClasses,
            AuditLogRepository auditLogs,
            SemesterService semesters,
            AccountMutationGuard accountMutationGuard,
            DingTalkBindingPolicy dingTalkBindingPolicy,
            EntityManager entityManager, ApplicationEventPublisher events, SchoolDataWriteLock schoolDataLock) {
        this.schoolDataLock = schoolDataLock;
        this.events = events;
        this.teachers = teachers;
        this.courses = courses;
        this.grades = grades;
        this.classes = classes;
        this.teachingClasses = teachingClasses;
        this.auditLogs = auditLogs;
        this.semesters = semesters;
        this.accountMutationGuard = accountMutationGuard;
        this.dingTalkBindingPolicy = dingTalkBindingPolicy;
        this.entityManager = entityManager;
    }

    // ---------- teachers ----------

    @Transactional(readOnly = true)
    public List<TeacherDto> listTeachers() {
        return teachers.findAllByDeletedAtIsNullOrderByNameAsc().stream().map(this::toDto).toList();
    }

    /** Dropdown options: deleted, disabled and administrative staff are all hidden. */
    @Transactional(readOnly = true)
    public List<TeacherDto> listTeacherOptions() {
        return teachers.findAllByDeletedAtIsNullAndActiveTrueAndStaffTypeOrderByNameAsc(StaffType.TEACHER)
                .stream()
                .map(this::toDto)
                .toList();
    }

    @Transactional
    public TeacherDto createTeacher(SaveTeacherRequest request) {
        schoolDataLock.acquire();
        // 03-C：手工写钉钉 UID 与账号变更共用同一个锚点锁；校验必须在任何字段落笔之前。
        accountMutationGuard.lock();
        dingTalkBindingPolicy.validateManualBinding(null, request.dingtalkUserId());
        Teacher teacher = new Teacher();
        apply(teacher, request);
        teacher.setCreatedAt(Instant.now());
        return toDto(teachers.save(teacher));
    }

    @Transactional
    public TeacherDto updateTeacher(Long id, SaveTeacherRequest request) {
        schoolDataLock.acquire();
        // 锁序：锚点 -> 锁后重读原档案 -> 校验 UID 变化 -> 再落字段。
        // 先重读再改，避免 refresh 把本次刚写入的姓名 / 工号覆盖回数据库旧值。
        accountMutationGuard.lock();
        Teacher teacher = teachers.findById(id).orElseThrow(() -> ApiException.notFound("教师不存在: " + id));
        entityManager.refresh(teacher);
        dingTalkBindingPolicy.validateManualBinding(teacher, request.dingtalkUserId());
        apply(teacher, request);
        return toDto(teacher);
    }

    private void apply(Teacher teacher, SaveTeacherRequest request) {
        if (request.employeeNo() != null && !request.employeeNo().isBlank()) {
            teachers.findByEmployeeNo(request.employeeNo())
                    .filter(existing -> !existing.getId().equals(teacher.getId()))
                    .ifPresent(existing -> {
                        throw ApiException.conflict("工号已存在: " + request.employeeNo());
                    });
        }
        teacher.setName(request.name());
        teacher.setEmployeeNo(blankToNull(request.employeeNo()));
        teacher.setPhone(blankToNull(request.phone()));
        teacher.setEmail(blankToNull(request.email()));
        teacher.setSubject(blankToNull(request.subject()));
        // 职位按「传了才改」处理：老前端/旧导入不传这个字段，现有职位不被清空。
        if (request.position() != null) {
            teacher.setPosition(blankToNull(request.position()));
            if (!StringUtils.hasText(request.staffType())) {
                teacher.setStaffType(AdminPositionClassifier.classify(teacher.getPosition()));
            }
        }
        StaffType staffType = parseStaffType(request.staffType());
        if (staffType != null) {
            teacher.setStaffType(staffType);
        }
        // Binding ids are optional on update: an omitted value leaves the existing binding
        // intact (the teacher edit dialog does not always carry them), a blank clears it.
        if (request.dingtalkUserId() != null) {
            teacher.setDingtalkUserId(blankToNull(request.dingtalkUserId()));
        }
        if (request.active() != null) {
            teacher.setActive(request.active());
        }
        if (request.placeholder() != null) {
            teacher.setPlaceholder(request.placeholder());
        }
    }

    // ---------- courses ----------

    @Transactional(readOnly = true)
    public List<CourseDto> listCourses() {
        return courses.findAllByDeletedAtIsNullOrderByNameAsc().stream().map(this::toDto).toList();
    }

    @Transactional
    public CourseDto createCourse(SaveCourseRequest request) {
        schoolDataLock.acquire();
        if (courses.findByName(request.name()).isPresent()) {
            throw ApiException.conflict("课程名称已存在: " + request.name());
        }
        Course course = new Course();
        apply(course, request);
        course.setCreatedAt(Instant.now());
        return toDto(courses.save(course));
    }

    @Transactional
    public CourseDto updateCourse(Long id, SaveCourseRequest request) {
        schoolDataLock.acquire();
        Course course = courses.findById(id).orElseThrow(() -> ApiException.notFound("课程不存在: " + id));
        courses.findByName(request.name())
                .filter(existing -> !existing.getId().equals(id))
                .ifPresent(existing -> {
                    throw ApiException.conflict("课程名称已存在: " + request.name());
                });
        apply(course, request);
        return toDto(course);
    }

    private void apply(Course course, SaveCourseRequest request) {
        course.setName(request.name());
        course.setSubject(blankToNull(request.subject()));
        if (request.allowConsecutive() != null) {
            course.setAllowConsecutive(request.allowConsecutive());
        }
        course.setColor(blankToNull(request.color()));
        course.setWeeklyHours(request.weeklyHours());
    }

    // ---------- grades ----------

    @Transactional(readOnly = true)
    public List<GradeDto> listGrades(Long semesterId) {
        Long resolved = resolveSemester(semesterId);
        return grades.findBySemesterIdAndDeletedAtIsNullOrderBySortOrderAscNameAsc(resolved).stream()
                .map(this::toDto)
                .toList();
    }

    @Transactional
    public GradeDto createGrade(Long semesterId, SaveGradeRequest request) {
        schoolDataLock.acquire();
        Long resolved = resolveSemester(semesterId);
        if (grades.existsBySemesterIdAndName(resolved, request.name())) {
            throw ApiException.conflict("年级已存在: " + request.name());
        }
        Grade grade = new Grade();
        grade.setSemesterId(resolved);
        grade.setName(request.name());
        grade.setSortOrder(request.sortOrder() == null ? 0 : request.sortOrder());
        return toDto(grades.save(grade));
    }

    @Transactional
    public GradeDto updateGrade(Long id, SaveGradeRequest request) {
        schoolDataLock.acquire();
        Grade grade = grades.findById(id).orElseThrow(() -> ApiException.notFound("年级不存在: " + id));
        grades.findBySemesterIdAndName(grade.getSemesterId(), request.name())
                .filter(existing -> !existing.getId().equals(id))
                .ifPresent(existing -> {
                    throw ApiException.conflict("年级已存在: " + request.name());
                });
        grade.setName(request.name());
        if (request.sortOrder() != null) {
            grade.setSortOrder(request.sortOrder());
        }
        events.publishEvent(new HomeroomChangedEvent());
        return toDto(grade);
    }

    // ---------- classes ----------

    @Transactional(readOnly = true)
    public List<ClassDto> listClasses(Long semesterId) {
        Long resolved = resolveSemester(semesterId);
        Map<Long, String> gradeNames = grades.findBySemesterIdAndDeletedAtIsNullOrderBySortOrderAscNameAsc(resolved)
                .stream()
                .collect(Collectors.toMap(Grade::getId, Grade::getName));
        Map<Long, String> teacherNames = teachers.findAll().stream()
                .collect(Collectors.toMap(Teacher::getId, Teacher::getName));
        Map<Long, Long> teachingIds = teachingClasses.findBySemesterId(resolved).stream()
                .collect(Collectors.toMap(TeachingClass::getAdminClassId, TeachingClass::getId));
        return classes.findBySemesterIdAndDeletedAtIsNullOrderByGradeIdAscNameAsc(resolved).stream()
                .map(adminClass -> toDto(
                        adminClass,
                        gradeNames.get(adminClass.getGradeId()),
                        adminClass.getHeadTeacherId() == null ? null : teacherNames.get(adminClass.getHeadTeacherId()),
                        teachingIds.get(adminClass.getId())))
                .toList();
    }

    @Transactional
    public ClassDto createClass(Long semesterId, SaveClassRequest request) {
        schoolDataLock.acquire();
        Long resolved = resolveSemester(semesterId);
        Grade grade = grades.findById(request.gradeId())
                .orElseThrow(() -> ApiException.notFound("年级不存在: " + request.gradeId()));
        if (!grade.getSemesterId().equals(resolved)) {
            throw ApiException.badRequest("年级不属于当前学期");
        }
        if (classes.existsBySemesterIdAndName(resolved, request.name())) {
            throw ApiException.conflict("班级已存在: " + request.name());
        }
        validateHeadTeacher(request.headTeacherId());
        AdminClass adminClass = new AdminClass();
        adminClass.setSemesterId(resolved);
        adminClass.setGradeId(request.gradeId());
        adminClass.setName(request.name());
        adminClass.setHeadTeacherId(request.headTeacherId());
        if (request.studentCount() != null) {
            adminClass.setStudentCount(request.studentCount());
        }
        AdminClass saved = classes.save(adminClass);
        TeachingClass teachingClass = new TeachingClass();
        teachingClass.setSemesterId(resolved);
        teachingClass.setAdminClassId(saved.getId());
        teachingClass.setName(saved.getName());
        TeachingClass savedTeaching = teachingClasses.save(teachingClass);
        if (saved.getHeadTeacherId() != null) {
            events.publishEvent(new HomeroomChangedEvent());
        }
        return toDto(saved, grade.getName(), headTeacherName(saved.getHeadTeacherId()), savedTeaching.getId());
    }

    @Transactional
    public ClassDto updateClass(Long id, SaveClassRequest request) {
        schoolDataLock.acquire();
        AdminClass adminClass = classes.findById(id).orElseThrow(() -> ApiException.notFound("班级不存在: " + id));
        Grade grade = grades.findById(request.gradeId())
                .orElseThrow(() -> ApiException.notFound("年级不存在: " + request.gradeId()));
        if (!grade.getSemesterId().equals(adminClass.getSemesterId())) {
            throw ApiException.badRequest("年级不属于该班级所在学期");
        }
        classes.findBySemesterIdAndName(adminClass.getSemesterId(), request.name())
                .filter(existing -> !existing.getId().equals(id))
                .ifPresent(existing -> {
                    throw ApiException.conflict("班级已存在: " + request.name());
                });
        validateHeadTeacher(request.headTeacherId());
        boolean homeroomChanged = !java.util.Objects.equals(adminClass.getHeadTeacherId(), request.headTeacherId())
                || !adminClass.getGradeId().equals(request.gradeId());
        adminClass.setGradeId(request.gradeId());
        adminClass.setName(request.name());
        adminClass.setHeadTeacherId(request.headTeacherId());
        if (request.studentCount() != null) {
            adminClass.setStudentCount(request.studentCount());
        }
        teachingClasses.findByAdminClassId(id).ifPresent(teachingClass -> teachingClass.setName(request.name()));
        Long teachingId = teachingClasses.findByAdminClassId(id).map(TeachingClass::getId).orElse(null);
        if (homeroomChanged) {
            events.publishEvent(new HomeroomChangedEvent());
        }
        return toDto(adminClass, grade.getName(), headTeacherName(adminClass.getHeadTeacherId()), teachingId);
    }

    @Transactional(readOnly = true)
    public List<AuditLogDto> auditLogs() {
        // 票 02：账号事件只在账号审计页（audit:view:account）出现。这个通用接口由
        // foundation:manage 打开，教务管理员也持有，所以过滤放在数据库查询里，
        // 而不是让有权限的人拿到账号操作再在前端隐藏。
        return auditLogs.findRecentOutsideCategory(
                        "ACCOUNT", org.springframework.data.domain.PageRequest.of(0, 100))
                .stream()
                .map(log -> new AuditLogDto(
                        log.getId(), log.getActor(), log.getAction(), log.getEntityType(),
                        log.getDetail(), log.getSuccessRows(), log.getFailedRows(), log.getCreatedAt()))
                .toList();
    }

    public void audit(String actor, String action, String entityType, String detail, int success, int failed) {
        auditLogs.save(new AuditLog(actor, action, entityType, detail, success, failed));
    }

    // ---------- helpers ----------

    public Long resolveSemester(Long semesterId) {
        return semesterId != null ? semesterId : semesters.requireCurrent().getId();
    }

    public Teacher requireTeacher(Long id) {
        return teachers.findById(id)
                .filter(teacher -> teacher.getDeletedAt() == null)
                .orElseThrow(() -> ApiException.notFound("教师不存在: " + id));
    }

    @Transactional(readOnly = true)
    public AdminClass requireAdminClass(Long id) {
        return classes.findById(id)
                .filter(adminClass -> adminClass.getDeletedAt() == null)
                .orElseThrow(() -> ApiException.notFound("班级不存在: " + id));
    }

    @Transactional(readOnly = true)
    public Course requireCourse(Long id) {
        return courses.findById(id)
                .filter(course -> course.getDeletedAt() == null)
                .orElseThrow(() -> ApiException.notFound("课程不存在: " + id));
    }

    @Transactional(readOnly = true)
    public Grade requireGradeById(Long id) {
        return grades.findById(id)
                .filter(grade -> grade.getDeletedAt() == null)
                .orElseThrow(() -> ApiException.notFound("年级不存在: " + id));
    }

    @Transactional(readOnly = true)
    public List<AdminClass> listClassEntities(Long semesterId) {
        return classes.findBySemesterIdOrderByGradeIdAscNameAsc(semesterId);
    }

    @Transactional(readOnly = true)
    public Map<Long, ClassDto> classesById(Long semesterId) {
        return listClasses(semesterId).stream()
                .collect(Collectors.toMap(ClassDto::id, Function.identity()));
    }

    @Transactional(readOnly = true)
    public Map<Long, CourseDto> coursesById() {
        return listCourses().stream().collect(Collectors.toMap(CourseDto::id, Function.identity()));
    }

    @Transactional(readOnly = true)
    public Map<Long, TeacherDto> teachersById() {
        return listTeachers().stream().collect(Collectors.toMap(TeacherDto::id, Function.identity()));
    }

    @Transactional(readOnly = true)
    public Map<Long, GradeDto> gradesById(Long semesterId) {
        return listGrades(semesterId).stream().collect(Collectors.toMap(GradeDto::id, Function.identity()));
    }

    public Grade requireGrade(Long semesterId, String name) {
        return grades.findBySemesterIdAndName(semesterId, name)
                .orElseThrow(() -> ApiException.badRequest("年级不存在: " + name));
    }

    private void validateHeadTeacher(Long headTeacherId) {
        // Soft-deleted / disabled teachers keep their row so an existing class link can
        // still resolve the name. Only a truly missing id is rejected; deleting a head
        // teacher must not make their class uneditable.
        if (headTeacherId != null && teachers.findById(headTeacherId).isEmpty()) {
            throw ApiException.notFound("班主任不存在: " + headTeacherId);
        }
    }

    private String headTeacherName(Long id) {
        return id == null ? null : teachers.findById(id).map(Teacher::getName).orElse(null);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static StaffType parseStaffType(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return StaffType.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw ApiException.badRequest("人员类型只能是 TEACHER 或 ADMIN");
        }
    }

    private TeacherDto toDto(Teacher teacher) {
        return new TeacherDto(
                teacher.getId(), teacher.getName(), teacher.getEmployeeNo(), teacher.getPhone(),
                teacher.getEmail(), teacher.getSubject(), teacher.getPosition(),
                teacher.getStaffType() == null ? StaffType.TEACHER.name() : teacher.getStaffType().name(),
                teacher.isActive(), teacher.getDingtalkUserId(), bindingStatus(teacher),
                teacher.isPlaceholder());
    }

    private static String bindingStatus(Teacher teacher) {
        return teacher.getDingtalkUserId() != null ? "dingtalk" : "none";
    }

    private CourseDto toDto(Course course) {
        return new CourseDto(
                course.getId(), course.getName(), course.getSubject(), course.isAllowConsecutive(),
                course.getColor(), course.isActive(), course.getWeeklyHours());
    }

    private GradeDto toDto(Grade grade) {
        return new GradeDto(grade.getId(), grade.getName(), grade.getSortOrder(), grade.isActive());
    }

    private ClassDto toDto(AdminClass adminClass, String gradeName, String headTeacherName, Long teachingClassId) {
        return new ClassDto(
                adminClass.getId(), adminClass.getName(), adminClass.getGradeId(), gradeName,
                adminClass.getHeadTeacherId(), headTeacherName, adminClass.getStudentCount(),
                teachingClassId, adminClass.isActive());
    }

    public Map<Long, String> teacherNames() {
        return teachers.findAll().stream().collect(Collectors.toMap(Teacher::getId, Teacher::getName));
    }

    public Function<Long, String> teacherNameResolver() {
        Map<Long, String> names = teacherNames();
        return id -> id == null ? null : names.get(id);
    }
}
