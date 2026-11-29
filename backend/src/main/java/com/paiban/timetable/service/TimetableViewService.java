package com.paiban.timetable.service;

import com.paiban.common.web.ApiException;
import com.paiban.foundation.domain.AdminClass;
import com.paiban.foundation.domain.AdminClassRepository;
import com.paiban.foundation.domain.Course;
import com.paiban.foundation.domain.CourseRepository;
import com.paiban.foundation.domain.Period;
import com.paiban.foundation.domain.PeriodRepository;
import com.paiban.foundation.domain.Teacher;
import com.paiban.foundation.domain.TeacherRepository;
import com.paiban.foundation.service.SemesterService;
import com.paiban.foundation.web.FoundationDtos.ClassDto;
import com.paiban.identity.domain.AppUser;
import com.paiban.identity.service.UserService;
import com.paiban.scheduling.service.FixedActivityResolver;
import com.paiban.scheduling.service.FixedActivityResolver.ResolvedActivityBlocks;
import com.paiban.substitution.domain.Substitution;
import com.paiban.substitution.domain.SubstitutionRepository;
import com.paiban.substitution.domain.SubstitutionRequest;
import com.paiban.substitution.domain.SubstitutionRequestRepository;
import com.paiban.timetable.domain.TimetableEntry;
import com.paiban.timetable.domain.TimetableEntryRepository;
import com.paiban.timetable.domain.TimetablePublish;
import com.paiban.timetable.domain.TimetablePublishRepository;
import com.paiban.timetable.overlay.TimetableOverlay;
import com.paiban.timetable.overlay.TimetableOverlay.BaselineSlot;
import com.paiban.timetable.overlay.TimetableOverlay.OverlayRow;
import com.paiban.timetable.overlay.TimetableOverlay.PeriodCoord;
import com.paiban.timetable.overlay.TimetableOverlay.ResolvedSlot;
import com.paiban.timetable.web.TimetableDtos.ActivityBlocksDto;
import com.paiban.timetable.web.TimetableDtos.ClassActivityBlockDto;
import com.paiban.timetable.web.TimetableDtos.SchoolTimetableDto;
import com.paiban.timetable.web.TimetableDtos.TeacherActivityBlockDto;
import com.paiban.timetable.web.TimetableDtos.TimetableEntryDto;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read model for timetables. The baseline is read from timetable_entry and the
 * substitution overlay is merged here via {@link TimetableOverlay} (ADR-0008, ADR-0030),
 * so callers never see two tables.
 */
@Service
public class TimetableViewService {

    private final TimetableEntryRepository entries;
    private final PeriodRepository periods;
    private final CourseRepository courses;
    private final TeacherRepository teachers;
    private final AdminClassRepository adminClasses;
    private final SubstitutionRepository substitutions;
    private final SubstitutionRequestRepository substitutionRequests;
    private final TimetablePublishRepository publishes;
    private final SemesterService semesters;
    private final UserService users;
    private final FixedActivityResolver fixedActivities;

    public TimetableViewService(
            TimetableEntryRepository entries,
            PeriodRepository periods,
            CourseRepository courses,
            TeacherRepository teachers,
            AdminClassRepository adminClasses,
            SubstitutionRepository substitutions,
            SubstitutionRequestRepository substitutionRequests,
            TimetablePublishRepository publishes,
            SemesterService semesters,
            UserService users) {
        this(entries, periods, courses, teachers, adminClasses, substitutions,
                substitutionRequests, publishes, semesters, users, null);
    }

    @Autowired
    public TimetableViewService(
            TimetableEntryRepository entries,
            PeriodRepository periods,
            CourseRepository courses,
            TeacherRepository teachers,
            AdminClassRepository adminClasses,
            SubstitutionRepository substitutions,
            SubstitutionRequestRepository substitutionRequests,
            TimetablePublishRepository publishes,
            SemesterService semesters,
            UserService users,
            FixedActivityResolver fixedActivities) {
        this.entries = entries;
        this.periods = periods;
        this.courses = courses;
        this.teachers = teachers;
        this.adminClasses = adminClasses;
        this.substitutions = substitutions;
        this.substitutionRequests = substitutionRequests;
        this.publishes = publishes;
        this.semesters = semesters;
        this.users = users;
        this.fixedActivities = fixedActivities;
    }

    @Transactional(readOnly = true)
    public List<TimetableEntryDto> classView(Long classId, String view, LocalDate date) {
        Long semesterId = semesters.requireCurrent().getId();
        if (!hasActivePublish(semesterId)) {
            return List.of();
        }
        return resolveWeekDtos(entries.findBySemesterIdAndAdminClassId(semesterId, classId), semesterId, view, date);
    }

    @Transactional(readOnly = true)
    public List<TimetableEntryDto> teacherView(Long teacherId, String view, LocalDate date) {
        Long semesterId = semesters.requireCurrent().getId();
        if (!hasActivePublish(semesterId)) {
            return List.of();
        }
        // ADR-0030：先叠加当周实际生效的调代，再按「最终有效教师」过滤。
        // 被解除安排的原教师不再看到这节课，接替者恰好看到一次。
        return resolveWeekDtos(entries.findBySemesterId(semesterId), semesterId, view, date).stream()
                .filter(dto -> teacherId.equals(dto.teacherId()))
                .toList();
    }

    @Transactional(readOnly = true)
    public SchoolTimetableDto schoolView(String view, LocalDate date) {
        Long semesterId = semesters.requireCurrent().getId();
        if (!hasActivePublish(semesterId)) {
            return new SchoolTimetableDto(List.of(), List.of());
        }
        List<ClassDto> classes = adminClasses
                .findBySemesterIdAndDeletedAtIsNullOrderByGradeIdAscNameAsc(semesterId).stream()
                .map(adminClass -> new ClassDto(
                        adminClass.getId(), adminClass.getName(), adminClass.getGradeId(), null,
                        adminClass.getHeadTeacherId(), null, adminClass.getStudentCount(), null,
                        adminClass.isActive()))
                .toList();
        List<TimetableEntryDto> all = resolveWeekDtos(entries.findBySemesterId(semesterId), semesterId, view, date);
        return new SchoolTimetableDto(classes.stream().map(ClassDto::id).toList(), all);
    }

    public boolean canViewClass(String username, boolean canViewAll, boolean canViewClassScope, Long classId) {
        if (canViewAll) {
            return true;
        }
        if (!canViewClassScope) {
            return false;
        }
        AppUser user = users.getByUsername(username);
        if (user.getTeacherId() == null) {
            return false;
        }
        return adminClasses.findById(classId)
                .map(adminClass -> user.getTeacherId().equals(adminClass.getHeadTeacherId()))
                .orElse(false);
    }

    public boolean canViewTeacher(String username, boolean canViewAll, boolean canViewOwn, Long teacherId) {
        if (canViewAll) {
            return true;
        }
        if (!canViewOwn) {
            return false;
        }
        AppUser user = users.getByUsername(username);
        return user.getTeacherId() != null && user.getTeacherId().equals(teacherId);
    }

    @Transactional(readOnly = true)
    public ActivityBlocksDto activityBlocks(
            String username, boolean canViewAll, boolean canViewClassScope, boolean canViewOwn) {
        if (fixedActivities == null) {
            return new ActivityBlocksDto(List.of(), List.of());
        }
        Long semesterId = semesters.requireCurrent().getId();
        ResolvedActivityBlocks resolved = fixedActivities.resolveForSemester(semesterId);
        List<ClassActivityBlockDto> classBlocks;
        if (canViewAll) {
            classBlocks = resolved.classBlocks().stream()
                    .map(block -> new ClassActivityBlockDto(
                            block.classId(), block.periodId(), block.dayOfWeek(),
                            block.periodNo(), block.activityLabel()))
                    .toList();
        } else if (canViewClassScope) {
            AppUser user = users.getByUsername(username);
            Set<Long> headClassIds = new HashSet<>();
            if (user.getTeacherId() != null) {
                adminClasses.findBySemesterIdOrderByGradeIdAscNameAsc(semesterId).stream()
                        .filter(item -> user.getTeacherId().equals(item.getHeadTeacherId()))
                        .forEach(item -> headClassIds.add(item.getId()));
            }
            classBlocks = resolved.classBlocks().stream()
                    .filter(block -> headClassIds.contains(block.classId()))
                    .map(block -> new ClassActivityBlockDto(
                            block.classId(), block.periodId(), block.dayOfWeek(),
                            block.periodNo(), block.activityLabel()))
                    .toList();
        } else {
            classBlocks = List.of();
        }
        List<TeacherActivityBlockDto> teacherBlocks = (canViewAll || canViewOwn || canViewClassScope)
                ? resolved.teacherBlocks().stream()
                        .map(block -> new TeacherActivityBlockDto(
                                block.periodId(), block.dayOfWeek(), block.periodNo(),
                                block.activityLabel()))
                        .toList()
                : List.of();
        return new ActivityBlocksDto(classBlocks, teacherBlocks);
    }

    @Transactional(readOnly = true)
    public Long semesterId() {
        return semesters.requireCurrent().getId();
    }

    /** A withdrawn publish is history: views answer with an empty grid, never a 404. */
    private boolean hasActivePublish(Long semesterId) {
        return publishes.findFirstBySemesterIdAndStatusOrderByPublishedAtDesc(
                semesterId, TimetablePublish.ACTIVE).isPresent();
    }

    public void requireClassExists(Long classId) {
        if (!adminClasses.existsById(classId)) {
            throw ApiException.notFound("班级不存在: " + classId);
        }
    }

    private List<TimetableEntryDto> resolveWeekDtos(
            List<TimetableEntry> source, Long semesterId, String view, LocalDate date) {
        Map<Long, AdminClass> classMap = new HashMap<>();
        adminClasses.findBySemesterIdOrderByGradeIdAscNameAsc(semesterId)
                .forEach(adminClass -> classMap.put(adminClass.getId(), adminClass));
        Map<Long, Course> courseMap = new HashMap<>();
        courses.findAll().forEach(course -> courseMap.put(course.getId(), course));
        Map<Long, Teacher> teacherMap = new HashMap<>();
        teachers.findAll().forEach(teacher -> teacherMap.put(teacher.getId(), teacher));
        Map<Long, PeriodCoord> periodMap = new HashMap<>();
        periods.findBySemesterIdOrderByDayOfWeekAscPeriodNoAsc(semesterId)
                .forEach(period -> periodMap.put(
                        period.getId(),
                        new PeriodCoord(period.getId(), period.getDayOfWeek(), period.getPeriodNo())));

        LocalDate cutoff = date != null ? date : LocalDate.now();
        LocalDate semesterStart = semesters.require(semesterId).getStartDate();
        boolean baselineOnly = "baseline".equalsIgnoreCase(view) || cutoff.isBefore(semesterStart);

        List<BaselineSlot> baseline = source.stream()
                .map(entry -> new BaselineSlot(
                        entry.getId(), entry.getAdminClassId(), entry.getCourseId(),
                        entry.getTeacherId(), entry.getPeriodId(),
                        entry.getDayOfWeek(), entry.getPeriodNo()))
                .toList();

        if (baselineOnly) {
            List<TimetableEntryDto> result = new ArrayList<>(baseline.size());
            for (BaselineSlot slot : baseline) {
                result.add(toBaselineDto(slot, classMap, courseMap, teacherMap));
            }
            result.sort(Comparator.comparingInt(TimetableEntryDto::dayOfWeek)
                    .thenComparingInt(TimetableEntryDto::periodNo));
            return result;
        }

        List<Substitution> effective = substitutions.findBySemesterIdAndStatus(semesterId, Substitution.EFFECTIVE);
        Map<Long, Substitution> subById = new HashMap<>(effective.size());
        List<OverlayRow> overlayRows = new ArrayList<>(effective.size());
        for (Substitution item : effective) {
            if (item.getEntryId() == null) {
                continue;
            }
            subById.put(item.getId(), item);
            overlayRows.add(new OverlayRow(
                    item.getId(),
                    item.getEntryId(),
                    item.getEffectiveDate(),
                    item.getOriginalLessonDate(),
                    item.getLessonDate(),
                    item.getTargetLessonDate(),
                    item.getCreatedAt(),
                    item.getNewPeriodId(),
                    item.getNewDayOfWeek(),
                    item.getNewPeriodNo(),
                    item.getSubstituteTeacherId(),
                    item.getType()));
        }

        List<ResolvedSlot> resolvedWeek = TimetableOverlay.resolveWeek(
                cutoff, semesterStart, baseline, overlayRows, periodMap);

        Set<Long> requestIds = new HashSet<>();
        for (ResolvedSlot resolved : resolvedWeek) {
            if (resolved.applied() != null) {
                Substitution sub = subById.get(resolved.applied().id());
                if (sub != null && sub.getRequestId() != null) {
                    requestIds.add(sub.getRequestId());
                }
            }
        }
        Map<Long, String> reasonMap = new HashMap<>();
        if (!requestIds.isEmpty()) {
            substitutionRequests.findAllById(requestIds)
                    .forEach(req -> reasonMap.put(req.getId(), req.getReason()));
        }

        List<TimetableEntryDto> result = new ArrayList<>(resolvedWeek.size());
        for (ResolvedSlot resolved : resolvedWeek) {
            BaselineSlot slot = resolved.baseline();
            AdminClass adminClass = classMap.get(slot.classId());
            Course course = courseMap.get(slot.courseId());
            String className = adminClass == null ? null : adminClass.getName();
            String courseName = course == null ? null : course.getName();
            if (resolved.applied() == null) {
                Teacher teacher = teacherMap.get(slot.teacherId());
                result.add(new TimetableEntryDto(
                        slot.entryId(),
                        slot.classId(),
                        className,
                        slot.courseId(),
                        courseName,
                        slot.teacherId(),
                        teacher == null ? null : teacher.getName(),
                        slot.periodId(),
                        slot.dayOfWeek(),
                        slot.periodNo(),
                        "周" + slot.dayOfWeek() + "第" + slot.periodNo() + "节",
                        false,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null));
                continue;
            }
            Substitution sub = subById.get(resolved.applied().id());
            Teacher baselineTeacher = teacherMap.get(slot.teacherId());
            Teacher substitute = teacherMap.get(sub.getSubstituteTeacherId());
            Teacher original = teacherMap.get(sub.getOriginalTeacherId());
            String teacherName = substitute != null
                    ? substitute.getName()
                    : (baselineTeacher == null ? null : baselineTeacher.getName());
            result.add(new TimetableEntryDto(
                    slot.entryId(),
                    slot.classId(),
                    className,
                    slot.courseId(),
                    courseName,
                    sub.getSubstituteTeacherId(),
                    teacherName,
                    resolved.periodId(),
                    resolved.dayOfWeek(),
                    resolved.periodNo(),
                    "周" + resolved.dayOfWeek() + "第" + resolved.periodNo() + "节",
                    true,
                    sub.getType() == null ? Substitution.TYPE_COVER : sub.getType(),
                    sub.getSubstituteTeacherId(),
                    substitute == null ? null : substitute.getName(),
                    original == null ? null : original.getName(),
                    reasonMap.get(sub.getRequestId()),
                    "调代生效于 " + sub.getEffectiveDate(),
                    sub.getLessonDate(),
                    sub.getTargetLessonDate()));
        }
        result.sort(Comparator.comparingInt(TimetableEntryDto::dayOfWeek)
                .thenComparingInt(TimetableEntryDto::periodNo));
        return result;
    }

    private static TimetableEntryDto toBaselineDto(
            BaselineSlot slot,
            Map<Long, AdminClass> classMap,
            Map<Long, Course> courseMap,
            Map<Long, Teacher> teacherMap) {
        AdminClass adminClass = classMap.get(slot.classId());
        Course course = courseMap.get(slot.courseId());
        Teacher teacher = teacherMap.get(slot.teacherId());
        return new TimetableEntryDto(
                slot.entryId(),
                slot.classId(),
                adminClass == null ? null : adminClass.getName(),
                slot.courseId(),
                course == null ? null : course.getName(),
                slot.teacherId(),
                teacher == null ? null : teacher.getName(),
                slot.periodId(),
                slot.dayOfWeek(),
                slot.periodNo(),
                "周" + slot.dayOfWeek() + "第" + slot.periodNo() + "节",
                false,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }
}
