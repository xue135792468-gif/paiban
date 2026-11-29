package com.paiban.timetable.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.paiban.foundation.domain.AdminClass;
import com.paiban.foundation.domain.AdminClassRepository;
import com.paiban.foundation.domain.Course;
import com.paiban.foundation.domain.CourseRepository;
import com.paiban.foundation.domain.Period;
import com.paiban.foundation.domain.PeriodRepository;
import com.paiban.foundation.domain.Semester;
import com.paiban.foundation.domain.Teacher;
import com.paiban.foundation.domain.TeacherRepository;
import com.paiban.foundation.service.SemesterService;
import com.paiban.identity.service.UserService;
import com.paiban.substitution.domain.Substitution;
import com.paiban.substitution.domain.SubstitutionRepository;
import com.paiban.substitution.domain.SubstitutionRequest;
import com.paiban.substitution.domain.SubstitutionRequestRepository;
import com.paiban.timetable.domain.TimetableEntry;
import com.paiban.timetable.domain.TimetableEntryRepository;
import com.paiban.timetable.domain.TimetablePublish;
import com.paiban.timetable.domain.TimetablePublishRepository;
import com.paiban.timetable.web.TimetableDtos.TimetableEntryDto;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class TimetableViewServiceTest {

    private static final LocalDate MONDAY = LocalDate.of(2025, 9, 1);

    @Test
    void overlayingMultipleSubstitutionsDoesNotTriggerPerEntryQueries() {
        TimetableEntryRepository entries = mock(TimetableEntryRepository.class);
        PeriodRepository periods = mock(PeriodRepository.class);
        CourseRepository courses = mock(CourseRepository.class);
        TeacherRepository teachers = mock(TeacherRepository.class);
        AdminClassRepository adminClasses = mock(AdminClassRepository.class);
        SubstitutionRepository substitutions = mock(SubstitutionRepository.class);
        SubstitutionRequestRepository requests = mock(SubstitutionRequestRepository.class);
        TimetablePublishRepository publishes = mock(TimetablePublishRepository.class);
        SemesterService semesters = mock(SemesterService.class);
        UserService users = mock(UserService.class);

        Semester semester = new Semester();
        semester.setId(1L);
        semester.setStartDate(MONDAY);
        semester.setEndDate(MONDAY.plusDays(60));
        when(semesters.requireCurrent()).thenReturn(semester);
        when(semesters.require(1L)).thenReturn(semester);
        when(publishes.findFirstBySemesterIdAndStatusOrderByPublishedAtDesc(1L, TimetablePublish.ACTIVE))
                .thenReturn(Optional.of(new TimetablePublish()));

        AdminClass clazz = new AdminClass();
        clazz.setId(10L);
        clazz.setName("高一1班");
        when(adminClasses.findBySemesterIdOrderByGradeIdAscNameAsc(1L)).thenReturn(List.of(clazz));

        Course course = new Course();
        course.setId(20L);
        course.setName("语文");
        when(courses.findAll()).thenReturn(List.of(course));

        Teacher t1 = teacher(1L, "张老师");
        Teacher t2 = teacher(2L, "李老师");
        when(teachers.findAll()).thenReturn(List.of(t1, t2));

        List<Period> periodList = new ArrayList<>();
        List<TimetableEntry> entryList = new ArrayList<>();
        List<Substitution> subList = new ArrayList<>();
        List<SubstitutionRequest> reqList = new ArrayList<>();
        for (int day = 1; day <= 5; day++) {
            long periodId = day * 100L + 1;
            Period p = new Period();
            p.setId(periodId);
            p.setDayOfWeek(day);
            p.setPeriodNo(1);
            periodList.add(p);

            long entryId = 1000L + day;
            TimetableEntry e = new TimetableEntry();
            e.setId(entryId);
            e.setSemesterId(1L);
            e.setAdminClassId(10L);
            e.setCourseId(20L);
            e.setTeacherId(1L);
            e.setPeriodId(periodId);
            e.setDayOfWeek(day);
            e.setPeriodNo(1);
            entryList.add(e);

            long reqId = 2000L + day;
            SubstitutionRequest req = new SubstitutionRequest();
            req.setId(reqId);
            req.setReason("第" + day + "天代课");
            reqList.add(req);

            LocalDate date = MONDAY.plusDays(day - 1L);
            Substitution s = new Substitution();
            s.setId(3000L + day);
            s.setSemesterId(1L);
            s.setRequestId(reqId);
            s.setEntryId(entryId);
            s.setEffectiveDate(date);
            s.setOriginalLessonDate(date);
            s.setLessonDate(date);
            s.setOriginalTeacherId(1L);
            s.setSubstituteTeacherId(2L);
            s.setType(Substitution.TYPE_COVER);
            s.setStatus(Substitution.EFFECTIVE);
            s.setCreatedAt(Instant.EPOCH.plusSeconds(day));
            subList.add(s);
        }
        when(periods.findBySemesterIdOrderByDayOfWeekAscPeriodNoAsc(1L)).thenReturn(periodList);
        when(entries.findBySemesterIdAndAdminClassId(1L, 10L)).thenReturn(entryList);
        when(substitutions.findBySemesterIdAndStatus(1L, Substitution.EFFECTIVE)).thenReturn(subList);
        when(requests.findAllById(any())).thenReturn(reqList);

        TimetableViewService service = new TimetableViewService(
                entries, periods, courses, teachers, adminClasses,
                substitutions, requests, publishes, semesters, users);

        List<TimetableEntryDto> result = service.classView(10L, "latest", MONDAY);

        assertThat(result).hasSize(5);
        assertThat(result).allSatisfy(dto -> {
            assertThat(dto.substituted()).isTrue();
            assertThat(dto.teacherName()).isEqualTo("李老师");
            assertThat(dto.originalTeacherName()).isEqualTo("张老师");
            assertThat(dto.substitutionReason()).startsWith("第");
        });
        verify(teachers, never()).findById(anyLong());
        verify(requests, never()).findById(anyLong());
        verify(requests, times(1)).findAllById(any());
    }

    private static Teacher teacher(long id, String name) {
        Teacher t = new Teacher();
        t.setId(id);
        t.setName(name);
        return t;
    }
}
