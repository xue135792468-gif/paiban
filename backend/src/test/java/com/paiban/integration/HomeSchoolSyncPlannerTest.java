package com.paiban.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.paiban.foundation.domain.AdminClass;
import com.paiban.foundation.domain.AdminClassRepository;
import com.paiban.foundation.domain.Grade;
import com.paiban.foundation.domain.GradeRepository;
import com.paiban.foundation.domain.Teacher;
import com.paiban.foundation.domain.TeacherRepository;
import com.paiban.integration.domain.DingHomeSchoolClassRoster;
import com.paiban.integration.domain.DingHomeSchoolDept;
import com.paiban.integration.domain.HomeSchoolDeptType;
import com.paiban.integration.org.HomeSchoolSyncPlanner;
import com.paiban.integration.org.HomeSchoolSyncPreview;
import com.paiban.integration.org.HomeSchoolSyncPreview.ClassPreview;
import com.paiban.integration.org.HomeSchoolSyncPreview.GradePreview;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Pure planner tests: tree ownership, matching order and warnings. No Spring context. */
class HomeSchoolSyncPlannerTest {

    private static final long SEMESTER = 7L;

    private final GradeRepository grades = mock(GradeRepository.class);
    private final AdminClassRepository classes = mock(AdminClassRepository.class);
    private final TeacherRepository teachers = mock(TeacherRepository.class);

    private HomeSchoolSyncPlanner planner;

    @BeforeEach
    void setUp() {
        planner = new HomeSchoolSyncPlanner(grades, classes, teachers);
    }

    @Test
    void assignsClassesToTheNearestGradeAndNumbersGradesInTraversalOrder() {
        List<DingHomeSchoolDept> departments = List.of(
                dept(1, "小学部", HomeSchoolDeptType.PERIOD, null),
                dept(10, "一年级", HomeSchoolDeptType.GRADE, 1L),
                dept(101, "一年级1班", HomeSchoolDeptType.CLASS, 10L),
                dept(102, "一年级2班", HomeSchoolDeptType.CLASS, 10L),
                dept(20, "二年级", HomeSchoolDeptType.GRADE, 1L),
                dept(201, "二年级1班", HomeSchoolDeptType.CLASS, 20L));
        Map<Long, DingHomeSchoolClassRoster> rosters = Map.of(
                101L, new DingHomeSchoolClassRoster(101, 41, List.of("uid-hit")),
                102L, new DingHomeSchoolClassRoster(102, 38, List.of("uid-missing")),
                201L, new DingHomeSchoolClassRoster(201, 40, List.of()));
        when(teachers.findByDingtalkUserId("uid-hit")).thenReturn(Optional.of(teacher(55, "张老师")));

        HomeSchoolSyncPreview preview = planner.plan(SEMESTER, departments, rosters);

        assertThat(preview.gradesScanned()).isEqualTo(2);
        assertThat(preview.classesScanned()).isEqualTo(3);
        assertThat(preview.grades()).hasSize(2);
        assertThat(preview.grades().get(0).gradeName()).isEqualTo("一年级");
        assertThat(preview.grades().get(0).sortOrder()).isZero();
        assertThat(preview.grades().get(0).gradeAction()).isEqualTo("CREATE");
        assertThat(preview.grades().get(0).importable()).isTrue();
        assertThat(preview.grades().get(0).classes()).extracting(ClassPreview::className)
                .containsExactly("一年级1班", "一年级2班");
        assertThat(preview.grades().get(1).gradeName()).isEqualTo("二年级");
        assertThat(preview.grades().get(1).sortOrder()).isEqualTo(1);

        ClassPreview first = preview.grades().get(0).classes().get(0);
        assertThat(first.classAction()).isEqualTo("CREATE");
        assertThat(first.studentCount()).isEqualTo(41);
        assertThat(first.headTeacherUserId()).isEqualTo("uid-hit");
        assertThat(first.headTeacherId()).isEqualTo(55L);
        assertThat(first.headTeacherName()).isEqualTo("张老师");
        assertThat(first.warning()).isNull();

        ClassPreview second = preview.grades().get(0).classes().get(1);
        assertThat(second.studentCount()).isEqualTo(38);
        assertThat(second.headTeacherId()).isNull();
        assertThat(second.warning()).isEqualTo("HEAD_TEACHER_NOT_FOUND");
        assertThat(second.warningMessage()).contains("班主任");
    }

    @Test
    void topLevelClassBecomesNonImportableVirtualUngradedGroup() {
        List<DingHomeSchoolDept> departments = List.of(
                dept(1, "小学部", HomeSchoolDeptType.PERIOD, null),
                dept(99, "未挂班", HomeSchoolDeptType.CLASS, null));
        Map<Long, DingHomeSchoolClassRoster> rosters =
                Map.of(99L, new DingHomeSchoolClassRoster(99, 12, List.of()));

        HomeSchoolSyncPreview preview = planner.plan(SEMESTER, departments, rosters);

        assertThat(preview.grades()).hasSize(1);
        GradePreview virtual = preview.grades().get(0);
        assertThat(virtual.gradeDeptId()).isNull();
        assertThat(virtual.gradeName()).isEqualTo("未分年级");
        assertThat(virtual.importable()).isFalse();
        assertThat(virtual.gradeAction()).isEqualTo("SKIP");
        assertThat(virtual.classes()).hasSize(1);
        assertThat(virtual.classes().get(0).classAction()).isEqualTo("SKIP");
        assertThat(virtual.classes().get(0).warning()).isEqualTo("GRADE_NOT_FOUND");
        assertThat(virtual.classes().get(0).warningMessage()).contains("年级");
    }

    @Test
    void matchesGradeByDingtalkDeptIdBeforeNameAndReportsUpdate() {
        Grade local = grade(100, "旧年级名", 3, 10L);
        when(grades.findBySemesterIdAndDingtalkDeptId(SEMESTER, 10L)).thenReturn(Optional.of(local));
        Grade sameNameButDifferent = grade(101, "一年级", 0, null);
        when(grades.findBySemesterIdAndName(SEMESTER, "一年级")).thenReturn(Optional.of(sameNameButDifferent));

        HomeSchoolSyncPreview preview = planner.plan(
                SEMESTER,
                List.of(dept(10, "一年级", HomeSchoolDeptType.GRADE, null)),
                Map.of());

        GradePreview match = preview.grades().get(0);
        assertThat(match.existingGradeId()).isEqualTo(100L);
        assertThat(match.gradeAction()).isEqualTo("UPDATE");
    }

    @Test
    void fallsBackToNameMatchAndIgnoresSoftDeletedRows() {
        Grade softDeleted = grade(200, "一年级", 0, null);
        softDeleted.setDeletedAt(Instant.now());
        when(grades.findBySemesterIdAndName(SEMESTER, "一年级")).thenReturn(Optional.of(softDeleted));

        HomeSchoolSyncPreview preview = planner.plan(
                SEMESTER,
                List.of(dept(10, "一年级", HomeSchoolDeptType.GRADE, null)),
                Map.of());

        assertThat(preview.grades().get(0).existingGradeId()).isNull();
        assertThat(preview.grades().get(0).gradeAction()).isEqualTo("CREATE");
    }

    @Test
    void existingGradeWithSameNameAndDeptButDifferentSortOrderIsStillUnchanged() {
        Grade local = grade(100, "一年级", 5, 10L);
        when(grades.findBySemesterIdAndDingtalkDeptId(SEMESTER, 10L)).thenReturn(Optional.of(local));

        HomeSchoolSyncPreview preview = planner.plan(
                SEMESTER,
                List.of(dept(10, "一年级", HomeSchoolDeptType.GRADE, null)),
                Map.of());

        assertThat(preview.grades().get(0).gradeAction()).isEqualTo("UNCHANGED");
    }

    @Test
    void matchesClassByDingtalkDeptIdAndUpdatesChangedFields() {
        Grade localGrade = grade(100, "一年级", 0, 10L);
        when(grades.findBySemesterIdAndDingtalkDeptId(SEMESTER, 10L)).thenReturn(Optional.of(localGrade));
        AdminClass localClass = adminClass(500, 100, "旧班名", 45, null, 101L);
        when(classes.findBySemesterIdAndDingtalkDeptId(SEMESTER, 101L)).thenReturn(Optional.of(localClass));
        AdminClass sameName = adminClass(501, 100, "一年级1班", 45, null, null);
        when(classes.findBySemesterIdAndName(SEMESTER, "一年级1班")).thenReturn(Optional.of(sameName));

        HomeSchoolSyncPreview preview = planner.plan(
                SEMESTER,
                List.of(
                        dept(10, "一年级", HomeSchoolDeptType.GRADE, null),
                        dept(101, "一年级1班", HomeSchoolDeptType.CLASS, 10L)),
                Map.of(101L, new DingHomeSchoolClassRoster(101, 41, List.of())));

        ClassPreview match = preview.grades().get(0).classes().get(0);
        assertThat(match.existingClassId()).isEqualTo(500L);
        assertThat(match.classAction()).isEqualTo("UPDATE");
        assertThat(match.studentCount()).isEqualTo(41);
    }

    @Test
    void classUnderNewGradeMatchesLocalSameNameAsUpdateAndKeepsExistingClassId() {
        AdminClass sameName = adminClass(501, 999, "一年级1班", 45, null, null);
        when(classes.findBySemesterIdAndName(SEMESTER, "一年级1班")).thenReturn(Optional.of(sameName));

        HomeSchoolSyncPreview preview = planner.plan(
                SEMESTER,
                List.of(
                        dept(10, "一年级", HomeSchoolDeptType.GRADE, null),
                        dept(101, "一年级1班", HomeSchoolDeptType.CLASS, 10L)),
                Map.of(101L, new DingHomeSchoolClassRoster(101, 41, List.of())));

        ClassPreview matched = preview.grades().get(0).classes().get(0);
        assertThat(matched.existingClassId()).isEqualTo(501L);
        assertThat(matched.classAction()).isEqualTo("UPDATE");
    }

    @Test
    void classUnderNewGradeWithoutLocalSameNameStaysCreate() {
        HomeSchoolSyncPreview preview = planner.plan(
                SEMESTER,
                List.of(
                        dept(10, "一年级", HomeSchoolDeptType.GRADE, null),
                        dept(101, "一年级1班", HomeSchoolDeptType.CLASS, 10L)),
                Map.of(101L, new DingHomeSchoolClassRoster(101, 41, List.of())));

        ClassPreview created = preview.grades().get(0).classes().get(0);
        assertThat(created.existingClassId()).isNull();
        assertThat(created.classAction()).isEqualTo("CREATE");
    }

    @Test
    void missingRosterYieldsZeroStudentsAndRosterWarning() {
        HomeSchoolSyncPreview preview = planner.plan(
                SEMESTER,
                List.of(
                        dept(10, "一年级", HomeSchoolDeptType.GRADE, null),
                        dept(101, "一年级1班", HomeSchoolDeptType.CLASS, 10L)),
                Map.of());

        ClassPreview previewClass = preview.grades().get(0).classes().get(0);
        assertThat(previewClass.studentCount()).isZero();
        assertThat(previewClass.headTeacherId()).isNull();
        assertThat(previewClass.warning()).isEqualTo("ROSTER_UNAVAILABLE");
        assertThat(previewClass.warningMessage()).isNotBlank();
    }

    @Test
    void blankGradeNameIsSkippedAndNotImportableWithNameMissingWarning() {
        HomeSchoolSyncPreview preview = planner.plan(
                SEMESTER,
                List.of(
                        dept(10, " ", HomeSchoolDeptType.GRADE, null),
                        dept(101, "一年级1班", HomeSchoolDeptType.CLASS, 10L)),
                Map.of(101L, new DingHomeSchoolClassRoster(101, 41, List.of())));

        GradePreview grade = preview.grades().get(0);
        assertThat(grade.gradeName()).isBlank();
        assertThat(grade.gradeAction()).isEqualTo("SKIP");
        assertThat(grade.importable()).isFalse();
        assertThat(preview.warnings()).contains("NAME_MISSING");
        assertThat(preview.classesScanned()).isEqualTo(1);
    }

    @Test
    void blankClassNameIsSkippedWithNameMissingWarning() {
        HomeSchoolSyncPreview preview = planner.plan(
                SEMESTER,
                List.of(
                        dept(10, "一年级", HomeSchoolDeptType.GRADE, null),
                        dept(101, "", HomeSchoolDeptType.CLASS, 10L)),
                Map.of(101L, new DingHomeSchoolClassRoster(101, 41, List.of())));

        ClassPreview previewClass = preview.grades().get(0).classes().get(0);
        assertThat(previewClass.classAction()).isEqualTo("SKIP");
        assertThat(previewClass.warning()).isEqualTo("NAME_MISSING");
        assertThat(previewClass.warningMessage()).contains("名称");
        assertThat(preview.warnings()).contains("NAME_MISSING");
    }

    private static DingHomeSchoolDept dept(long id, String name, HomeSchoolDeptType type, Long parentId) {
        return new DingHomeSchoolDept(id, name, type, parentId);
    }

    private static Grade grade(long id, String name, int sortOrder, Long deptId) {
        Grade grade = new Grade();
        grade.setId(id);
        grade.setSemesterId(SEMESTER);
        grade.setName(name);
        grade.setSortOrder(sortOrder);
        grade.setDingtalkDeptId(deptId);
        return grade;
    }

    private static AdminClass adminClass(
            long id, long gradeId, String name, int studentCount, Long headTeacherId, Long deptId) {
        AdminClass adminClass = new AdminClass();
        adminClass.setId(id);
        adminClass.setSemesterId(SEMESTER);
        adminClass.setGradeId(gradeId);
        adminClass.setName(name);
        adminClass.setStudentCount(studentCount);
        adminClass.setHeadTeacherId(headTeacherId);
        adminClass.setDingtalkDeptId(deptId);
        return adminClass;
    }

    private static Teacher teacher(long id, String name) {
        Teacher teacher = new Teacher();
        teacher.setId(id);
        teacher.setName(name);
        return teacher;
    }
}
