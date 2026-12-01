package com.paiban.scheduling.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paiban.foundation.domain.AdminClass;
import com.paiban.foundation.domain.Course;
import com.paiban.foundation.domain.Grade;
import com.paiban.foundation.domain.Teacher;
import com.paiban.scheduling.service.TeachingMatrixPlanner.Catalogue;
import com.paiban.scheduling.service.TeachingMatrixWorkbook.Input;
import com.paiban.scheduling.service.TeachingMatrixWorkbook.InputRow;
import com.paiban.scheduling.web.TeachingMatrixDtos.Options;
import com.paiban.scheduling.web.TeachingMatrixDtos.ResolutionAction;
import com.paiban.scheduling.web.TeachingMatrixDtos.TeacherResolution;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TeachingMatrixPlannerTest {

    @Test
    void detectsCourseLikeAndKeywordPlaceholdersWithoutFlaggingRealTeachersAcrossManyClasses() {
        Grade grade = grade(1L, "八年级");
        Teacher existingReal = teacher(10L, "张老师", false);
        Teacher existingPlaceholder = teacher(11L, "外聘音乐", true);

        List<InputRow> rows = new ArrayList<>();
        for (int i = 1; i <= 14; i++) {
            rows.add(new InputRow(
                    i + 1,
                    String.valueOf(i),
                    "40",
                    null,
                    Map.of(
                            "音乐", "尤海秋",
                            "美术", "彭晓蓓",
                            "信息科技", "信息技术",
                            "体育", i == 1 ? "外聘音乐" : "待定",
                            "语文", "张老师"),
                    Map.of("音乐", 1, "美术", 1, "信息科技", 1, "体育", 2, "语文", 5)));
        }

        Catalogue catalogue = new Catalogue(
                grade,
                List.of(),
                List.of(existingReal, existingPlaceholder),
                List.of(course(100L, "信息科技", 1)),
                List.of(),
                Map.of(),
                35);
        Input input = new Input(rows, List.of(), Set.of("音乐", "美术", "信息科技", "体育", "语文"));

        var plan = new TeachingMatrixPlanner(catalogue, null).plan(input);
        assertThat(plan.report().errors()).isEmpty();
        assertThat(plan.report().canCommit()).isFalse();
        assertThat(plan.report().suspectedPlaceholders())
                .extracting("rawName", "classCount", "resolved")
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("信息技术", 14, false),
                        org.assertj.core.groups.Tuple.tuple("外聘音乐", 1, false),
                        org.assertj.core.groups.Tuple.tuple("待定", 13, false));
        assertThat(plan.report().teachers())
                .extracting("name")
                .contains("尤海秋", "彭晓蓓", "张老师")
                .doesNotHaveDuplicates();
    }

    @Test
    void supportsReplaceExistingReplaceNewKeepAsPlaceholderAndChangesPreviewKey() {
        Grade grade = grade(1L, "八年级");
        Teacher realTeacher = teacher(10L, "王老师", false);
        Input input = new Input(
                List.of(
                        new InputRow(2, "1", "42", null, Map.of("信息科技", "信息技术", "体育", "待定"),
                                Map.of("信息科技", 1, "体育", 2)),
                        new InputRow(3, "2", "41", null, Map.of("信息科技", "信息技术", "体育", "外聘"),
                                Map.of("信息科技", 2, "体育", 2))),
                List.of(),
                Set.of("信息科技", "体育"));
        Catalogue catalogue = new Catalogue(grade, List.of(), List.of(realTeacher), List.of(), List.of(), Map.of(), 35);

        Options opt1 = new Options(Map.of(), false, Map.of(
                "信息技术", new TeacherResolution(ResolutionAction.REPLACE_EXISTING, 10L, null),
                "待定", new TeacherResolution(ResolutionAction.REPLACE_NEW, null, "赵教练"),
                "外聘", new TeacherResolution(ResolutionAction.KEEP_AS_PLACEHOLDER, null, null)));
        var plan1 = new TeachingMatrixPlanner(catalogue, opt1).plan(input);
        assertThat(plan1.report().errors()).isEmpty();
        assertThat(plan1.report().canCommit()).isTrue();
        assertThat(plan1.report().suspectedPlaceholders()).allMatch(p -> p.resolved());
        assertThat(plan1.report().rows().get(0).assignments())
                .extracting("course", "teacher", "weeklyLessons")
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("信息科技", "王老师", 1),
                        org.assertj.core.groups.Tuple.tuple("体育", "赵教练", 2));
        assertThat(plan1.report().rows().get(1).assignments())
                .extracting("course", "teacher", "weeklyLessons")
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("信息科技", "王老师", 2),
                        org.assertj.core.groups.Tuple.tuple("体育", "外聘", 2));
        assertThat(plan1.report().teachers())
                .extracting("name", "placeholder")
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("王老师", false),
                        org.assertj.core.groups.Tuple.tuple("赵教练", false),
                        org.assertj.core.groups.Tuple.tuple("外聘", true));

        Options opt2 = new Options(Map.of(), false, Map.of(
                "信息技术", new TeacherResolution(ResolutionAction.KEEP_AS_PLACEHOLDER, null, null),
                "待定", new TeacherResolution(ResolutionAction.REPLACE_NEW, null, "赵教练"),
                "外聘", new TeacherResolution(ResolutionAction.KEEP_AS_PLACEHOLDER, null, null)));
        var plan2 = new TeachingMatrixPlanner(catalogue, opt2).plan(input);

        ObjectMapper mapper = new ObjectMapper();
        String key1 = TeachingMatrixPreviewKey.of(mapper, 1L, 1L, opt1, plan1);
        String key2 = TeachingMatrixPreviewKey.of(mapper, 1L, 1L, opt2, plan2);
        assertThat(key1).isNotEqualTo(key2);
    }

    private static Grade grade(Long id, String name) {
        Grade grade = new Grade();
        grade.setId(id);
        grade.setName(name);
        return grade;
    }

    private static Teacher teacher(Long id, String name, boolean placeholder) {
        Teacher teacher = new Teacher();
        teacher.setId(id);
        teacher.setName(name);
        teacher.setPlaceholder(placeholder);
        return teacher;
    }

    private static Course course(Long id, String name, Integer weeklyHours) {
        Course course = new Course();
        course.setId(id);
        course.setName(name);
        course.setWeeklyHours(weeklyHours);
        return course;
    }
}
