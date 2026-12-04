package com.paiban.scheduling.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paiban.scheduling.domain.ConstraintType;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.ClassRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.Context;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.CourseGroupRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.CourseRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.ExistingRuleRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.GradeRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.PeriodRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.SlotRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.TeacherGroupRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.TeacherRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.TimeGroupRef;
import com.paiban.scheduling.solver.CourseFixedSlotResolver.ClassCourse;
import com.paiban.scheduling.web.ConstraintProposalDtos.ConstraintProposalDto;
import com.paiban.scheduling.web.ConstraintProposalDtos.ProposalActionDto;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Unit tests for Ticket 04 grounding, semantic equivalence, dual-path routing, and diagnostics. */
class ConstraintProposalNormalizerTest {

    private final ConstraintProposalParser parser = new ConstraintProposalParser(new ObjectMapper());

    @Test
    void supportsWholeSchoolFixedActivityWithLabelAndExceptClass() {
        ConstraintProposalDto wholeSchool = normalizeOne("""
                {"type":"CLASS_UNAVAILABLE","status":"READY","strength":"SOFT",
                 "days":[5],"periods":[7],"activityLabel":"全体教师会议"}""");

        assertThat(wholeSchool.status()).isEqualTo(ConstraintProposalNormalizer.READY);
        assertThat(wholeSchool.effectiveHard()).isTrue();
        assertThat(wholeSchool.effectiveWeight()).isNull();
        assertThat(wholeSchool.entries()).hasSize(1);
        assertThat(wholeSchool.entries().get(0).params())
                .containsEntry("dayOfWeek", 5)
                .containsEntry("periodNo", 7)
                .containsEntry("activityLabel", "全体教师会议")
                .doesNotContainKey("classId");
        assertThat(wholeSchool.equivalenceNote()).contains("全体教师会议");

        ConstraintProposalDto withException = normalizeOne("""
                {"type":"CLASS_UNAVAILABLE","status":"READY","days":[5],"periods":[7],
                 "activityLabel":"全校活动","exceptClassNames":["九(2)班"]}""");

        assertThat(withException.status()).isEqualTo(ConstraintProposalNormalizer.READY);
        assertThat(withException.entries()).hasSize(3);
        assertThat(withException.entries())
                .extracting(e -> ((Number) e.params().get("classId")).longValue())
                .containsExactlyInAnyOrder(31L, 32L, 33L);
        assertThat(withException.entries())
                .allMatch(e -> "全校活动".equals(e.params().get("activityLabel")));
        assertThat(withException.entries())
                .extracting(e -> e.groupKey())
                .containsOnly("nl-1-p1");
    }

    @Test
    void gradeAndMultiClassUnavailableAssignPerClassGroupKeyWhileWholeSchoolSharesOne() {
        // Grade-scoped CLASS_UNAVAILABLE (七年级 = classes 31, 32) across 2 days:
        // each class gets its own groupKey across its slots, never sharing one multi-class groupKey.
        ConstraintProposalDto gradeScoped = normalizeOne("""
                {"type":"CLASS_UNAVAILABLE","status":"READY","days":[1,5],"periods":[7],
                 "gradeName":"七年级","activityLabel":"七年级班会"}""");

        assertThat(gradeScoped.status()).isEqualTo(ConstraintProposalNormalizer.READY);
        assertThat(gradeScoped.entries()).hasSize(4);
        assertThat(gradeScoped.entries().stream()
                .filter(e -> Long.valueOf(31L).equals(((Number) e.params().get("classId")).longValue()))
                .map(e -> e.groupKey()))
                .containsOnly("nl-1-p1-c31");
        assertThat(gradeScoped.entries().stream()
                .filter(e -> Long.valueOf(32L).equals(((Number) e.params().get("classId")).longValue()))
                .map(e -> e.groupKey()))
                .containsOnly("nl-1-p1-c32");

        // Explicit multi-class CLASS_UNAVAILABLE: distinct per-class groupKey per class.
        ConstraintProposalDto multiClass = normalizeOne("""
                {"type":"CLASS_UNAVAILABLE","status":"READY","days":[5],"periods":[7],
                 "classNames":["七(1)班","九(1)班"],"activityLabel":"指定班会"}""");

        assertThat(multiClass.status()).isEqualTo(ConstraintProposalNormalizer.READY);
        assertThat(multiClass.entries()).hasSize(2);
        assertThat(multiClass.entries())
                .extracting(e -> e.groupKey())
                .containsExactlyInAnyOrder("nl-1-p1-c31", "nl-1-p1-c33");
    }

    @Test
    void rejectsOverlongActivityLabelAsInvalid() {
        ConstraintProposalDto dto = normalizeOne("""
                {"type":"CLASS_UNAVAILABLE","status":"READY","days":[5],"periods":[7],
                 "activityLabel":"这是一个超过三十个字符长度限制的超级无敌长活动名称测试文本啊一二三四五"}""");

        assertThat(dto.status()).isEqualTo(ConstraintProposalNormalizer.INVALID);
        assertThat(dto.diagnosticCategory()).isEqualTo("CONFLICT_WITH_SCHEDULE_OR_RULES");
        assertThat(dto.entries()).isEmpty();
    }

    @Test
    void courseFixedSlotRoutesToDualPathWhenCourseNotInActiveAssignments() {
        // Case A: Course does not exist in directory or assignments ("班会")
        ConstraintProposalDto noCourse = normalizeOne("""
                {"type":"COURSE_FIXED_SLOT","status":"READY","strength":"HARD",
                 "courseName":"班会","days":[1],"periods":[7]}""");

        assertThat(noCourse.status()).isEqualTo(ConstraintProposalNormalizer.NEEDS_INPUT);
        assertThat(noCourse.diagnosticCategory()).isEqualTo("MISSING_DATA");
        assertThat(noCourse.entries()).isEmpty();
        assertThat(noCourse.actions()).extracting(ProposalActionDto::kind)
                .containsExactly("CONVERT_TO_FIXED_ACTIVITY", "KEEP_GUIDANCE");
        assertThat(noCourse.actions().get(0).payload())
                .containsEntry("targetType", "CLASS_UNAVAILABLE")
                .containsEntry("activityLabel", "班会")
                .containsEntry("days", List.of(1))
                .containsEntry("periods", List.of(7));

        // Case B: Course exists in Course table ("体育") but has NO Assignment in this semester
        ConstraintProposalDto inactiveCourse = normalizeOne("""
                {"type":"COURSE_FIXED_SLOT","status":"READY","strength":"HARD",
                 "courseName":"体育","days":[1],"periods":[7]}""");

        assertThat(inactiveCourse.status()).isEqualTo(ConstraintProposalNormalizer.NEEDS_INPUT);
        assertThat(inactiveCourse.diagnosticCategory()).isEqualTo("MISSING_DATA");
        assertThat(inactiveCourse.actions()).extracting(ProposalActionDto::kind)
                .containsExactly("CONVERT_TO_FIXED_ACTIVITY", "KEEP_GUIDANCE");

        // Case C: Course IS in activeCourseIds ("数学") with gradeName narrowing -> READY
        ConstraintProposalDto activeCourse = normalizeOne("""
                {"type":"COURSE_FIXED_SLOT","status":"READY","strength":"HARD",
                 "courseName":"数学","gradeName":"九年级","days":[1],"periods":[1]}""");

        assertThat(activeCourse.status()).isEqualTo(ConstraintProposalNormalizer.READY);
        assertThat(activeCourse.entries()).hasSize(1);
        assertThat(activeCourse.entries().get(0).params())
                .containsEntry("courseId", 21L)
                .containsEntry("gradeId", 2L)
                .containsEntry("dayOfWeek", 1)
                .containsEntry("periodNo", 1);
    }

    @Test
    void highFrequencyCourseRulesSupportGradeAndClassAndRejectSimultaneousScope() {
        ConstraintProposalDto gradSeniorMath = normalizeOne("""
                {"type":"MAIN_SUBJECT_MORNING","status":"READY","strength":"SOFT",
                 "courseName":"数学","gradeName":"九年级"}""");

        assertThat(gradSeniorMath.status()).isEqualTo(ConstraintProposalNormalizer.READY);
        assertThat(gradSeniorMath.effectiveHard()).isFalse();
        assertThat(gradSeniorMath.entries()).hasSize(1);
        assertThat(gradSeniorMath.entries().get(0).params())
                .containsEntry("courseId", 21L)
                .containsEntry("gradeId", 2L)
                .containsEntry("beforePeriodNo", 4);
        assertThat(gradSeniorMath.equivalenceNote()).contains("第 4 节");

        ConstraintProposalDto bothScopes = normalizeOne("""
                {"type":"COURSE_MAX_PER_DAY","status":"READY","courseName":"数学",
                 "gradeName":"九年级","className":"九(1)班","values":{"maxPerDay":2}}""");

        assertThat(bothScopes.status()).isEqualTo(ConstraintProposalNormalizer.INVALID);
        assertThat(bothScopes.diagnosticCategory()).isEqualTo("CONFLICT_WITH_SCHEDULE_OR_RULES");
        assertThat(bothScopes.entries()).isEmpty();
    }

    @Test
    void compilesEquivalentOralExpressionsWithGroupsAndMorningAfternoonTimes() {
        // "音体美尽量排下午" -> COURSE_UNAVAILABLE + courseGroupId + timeGroupId(上午) + SOFT
        ConstraintProposalDto artAfternoon = normalizeOne("""
                {"type":"COURSE_UNAVAILABLE","status":"READY","strength":"SOFT",
                 "courseGroupName":"音体美","timeGroupName":"上午","allDays":true,
                 "equivalenceNote":"「尽量排下午」等价编译为上午时段尽量禁排"}""");

        assertThat(artAfternoon.status()).isEqualTo(ConstraintProposalNormalizer.READY);
        assertThat(artAfternoon.effectiveHard()).isFalse();
        assertThat(artAfternoon.entries()).hasSize(1);
        assertThat(artAfternoon.entries().get(0).params())
                .containsEntry("courseGroupId", 201L)
                .containsEntry("timeGroupId", 301L);
        assertThat(artAfternoon.equivalenceNote()).contains("音体美").contains("上午");

        // "所有行政周五上午不安排上课" when group "行政" is missing -> MISSING_DEFINITION_OR_AMBIGUOUS + CREATE_RULE_GROUP
        ConstraintProposalDto missingAdminGroup = normalizeOne("""
                {"type":"TEACHER_UNAVAILABLE","status":"NEEDS_INPUT","strength":"HARD",
                 "teacherGroupName":"行政","days":[5],"timeGroupName":"上午"}""");

        assertThat(missingAdminGroup.status()).isEqualTo(ConstraintProposalNormalizer.NEEDS_INPUT);
        assertThat(missingAdminGroup.diagnosticCategory()).isEqualTo("MISSING_DEFINITION_OR_AMBIGUOUS");
        assertThat(missingAdminGroup.actions()).hasSize(1);
        assertThat(missingAdminGroup.actions().get(0).kind()).isEqualTo("CREATE_RULE_GROUP");
        assertThat(missingAdminGroup.actions().get(0).groupType()).isEqualTo("TEACHER");
        assertThat(missingAdminGroup.actions().get(0).suggestedName()).isEqualTo("行政");

        // When group "班主任" exists with Friday + 上午 -> expands to concrete Friday morning slots!
        ConstraintProposalDto homeroomFriMorning = normalizeOne("""
                {"type":"TEACHER_UNAVAILABLE","status":"READY","strength":"HARD",
                 "teacherGroupName":"班主任","days":[5],"timeGroupName":"上午"}""");

        assertThat(homeroomFriMorning.status()).isEqualTo(ConstraintProposalNormalizer.READY);
        assertThat(homeroomFriMorning.entries()).hasSize(4);
        assertThat(homeroomFriMorning.entries())
                .allMatch(e -> Long.valueOf(101L).equals(e.params().get("teacherGroupId"))
                        && Integer.valueOf(5).equals(e.params().get("dayOfWeek")));
    }

    @Test
    void detectsContradictionsWithExistingRulesBeforeMarkingReady() {
        List<ExistingRuleRef> existing = List.of(
                new ExistingRuleRef(ConstraintType.CLASS_UNAVAILABLE, null, null, null, null,
                        5, 7, true, "全体教师会议", "全校 周五第7节 不上课（全体教师会议）"),
                new ExistingRuleRef(ConstraintType.COURSE_FIXED_SLOT, null, 2L, 21L, null,
                        1, 1, true, null, "九年级 数学 周一第1节 课程固排（必须）"));

        Context ctxWithRules = richContext(existing);

        // Hard COURSE_FIXED_SLOT colliding with whole-school CLASS_UNAVAILABLE on Fri P7
        ConstraintProposalDto collidesNoClass = normalizeOne("""
                {"type":"COURSE_FIXED_SLOT","status":"READY","strength":"HARD",
                 "courseName":"数学","days":[5],"periods":[7]}""", ctxWithRules);

        assertThat(collidesNoClass.status()).isEqualTo(ConstraintProposalNormalizer.INVALID);
        assertThat(collidesNoClass.diagnosticCategory()).isEqualTo("CONFLICT_WITH_SCHEDULE_OR_RULES");
        assertThat(collidesNoClass.reason()).contains("每周不上课时段");
        assertThat(collidesNoClass.entries()).isEmpty();

        // Hard COURSE_FIXED_SLOT for English on Grade 2 Mon P1 colliding with Grade 2 Math fixed slot
        ConstraintProposalDto collidesFixedSlot = normalizeOne("""
                {"type":"COURSE_FIXED_SLOT","status":"READY","strength":"HARD",
                 "courseName":"英语","gradeName":"九年级","days":[1],"periods":[1]}""", ctxWithRules);

        assertThat(collidesFixedSlot.status()).isEqualTo(ConstraintProposalNormalizer.INVALID);
        assertThat(collidesFixedSlot.diagnosticCategory()).isEqualTo("CONFLICT_WITH_SCHEDULE_OR_RULES");
        assertThat(collidesFixedSlot.reason()).contains("课程固排");

        // Non-overlapping Grade 1 English on Mon P1 -> READY (no false positive!)
        ConstraintProposalDto nonOverlapping = normalizeOne("""
                {"type":"COURSE_FIXED_SLOT","status":"READY","strength":"HARD",
                 "courseName":"英语","gradeName":"七年级","days":[1],"periods":[1]}""", ctxWithRules);

        assertThat(nonOverlapping.status()).isEqualTo(ConstraintProposalNormalizer.READY);
        assertThat(nonOverlapping.entries()).hasSize(1);

        // Reverse direction: CLASS_UNAVAILABLE on Grade 2 Mon P1 collides with active hard COURSE_FIXED_SLOT
        ConstraintProposalDto reverseCollision = normalizeOne("""
                {"type":"CLASS_UNAVAILABLE","status":"READY","gradeName":"九年级",
                 "days":[1],"periods":[1],"activityLabel":"年级大会"}""", ctxWithRules);

        assertThat(reverseCollision.status()).isEqualTo(ConstraintProposalNormalizer.INVALID);
        assertThat(reverseCollision.diagnosticCategory()).isEqualTo("CONFLICT_WITH_SCHEDULE_OR_RULES");
        assertThat(reverseCollision.reason()).contains("课程固排");
    }

    @Test
    void fallsBackToPeriodStartTimeWhenTimeGroupIsAbsent() {
        Context noTimeGroupContext = new Context(
                List.of(new TeacherRef(11, "王明", "数学")),
                List.of(new CourseRef(21, "数学", "数学")),
                List.of(new GradeRef(1, "七年级")),
                List.of(new ClassRef(31, "七(1)班", 1L, "七年级")),
                timetableMap(),
                List.of(),
                List.of(),
                List.of(), // no timeGroups
                Set.of(21L),
                Set.of(new ClassCourse(31L, 21L)),
                List.of());

        ConstraintProposalDto dto = normalizeOne("""
                {"type":"TEACHER_UNAVAILABLE","status":"READY","strength":"HARD",
                 "teacherName":"王明","days":[3],"timeGroupName":"下午"}""", noTimeGroupContext);

        assertThat(dto.status()).isEqualTo(ConstraintProposalNormalizer.READY);
        assertThat(dto.entries()).hasSize(4);
        assertThat(dto.entries())
                .extracting(e -> ((Number) e.params().get("periodNo")).intValue())
                .containsExactly(5, 6, 7, 8);
        assertThat(dto.equivalenceNote()).contains("作息起止时间");
    }

    // ------------------------------------------------------------------ fixture

    @Test
    void buildsHalfDayAndFullDayRulesWithTeacherGroups() {
        ConstraintProposalDto half = normalizeOne("""
                {"type":"TEACHER_FREE_HALF_DAYS","status":"READY",
                 "teacherGroupName":"班主任","values":{"minFreeHalfDays":2}}""");

        assertThat(half.status()).isEqualTo(ConstraintProposalNormalizer.READY);
        assertThat(half.entries()).hasSize(1);
        assertThat(half.entries().get(0).params())
                .containsEntry("teacherGroupId", 101L)
                .containsEntry("minFreeHalfDays", 2);

        ConstraintProposalDto full = normalizeOne("""
                {"type":"TEACHER_FREE_FULL_DAYS","status":"READY",
                 "teacherName":"王明","values":{"minFreeFullDays":1}}""");

        assertThat(full.status()).isEqualTo(ConstraintProposalNormalizer.READY);
        assertThat(full.entries()).hasSize(1);
        assertThat(full.entries().get(0).params())
                .containsEntry("teacherId", 11L)
                .containsEntry("minFreeFullDays", 1);
    }

    @Test
    void halfDayConsecutiveWithNoTeacherMeansEveryTeacher() {
        ConstraintProposalDto proposal = normalizeOne("""
                {"type":"TEACHER_HALF_DAY_CONSECUTIVE","status":"READY"}""");

        assertThat(proposal.status()).isEqualTo(ConstraintProposalNormalizer.READY);
        assertThat(proposal.entries()).hasSize(1);
        assertThat(proposal.entries().get(0).params()).isEmpty();
    }

    @Test
    void freeTimeRulesAskForTheMissingCountAndRejectCountsBeyondTheTimetable() {
        ConstraintProposalDto missing = normalizeOne("""
                {"type":"TEACHER_FREE_HALF_DAYS","status":"READY","teacherGroupName":"班主任"}""");
        assertThat(missing.status()).isEqualTo(ConstraintProposalNormalizer.NEEDS_INPUT);
        assertThat(missing.reason()).contains("缺少至少无课半天数");

        // The fixture has 3 days / 6 half-days, so 7 is impossible.
        ConstraintProposalDto impossible = normalizeOne("""
                {"type":"TEACHER_FREE_HALF_DAYS","status":"READY",
                 "values":{"minFreeHalfDays":7}}""");
        assertThat(impossible.status()).isEqualTo(ConstraintProposalNormalizer.INVALID);
        assertThat(impossible.reason()).contains("只有 6 个半天");
    }

    private ConstraintProposalDto normalizeOne(String proposalJson) {
        return normalizeOne(proposalJson, richContext(List.of()));
    }

    private ConstraintProposalDto normalizeOne(String proposalJson, Context context) {
        return ConstraintProposalNormalizer
                .normalize(parser.parse("{\"proposals\":[" + proposalJson + "]}"), context, "nl-1")
                .get(0);
    }

    private static Context richContext(List<ExistingRuleRef> existingRules) {
        return new Context(
                List.of(
                        new TeacherRef(11, "王明", "数学"),
                        new TeacherRef(12, "张伟甲", "英语"),
                        new TeacherRef(13, "张伟乙", "物理")),
                List.of(
                        new CourseRef(21, "数学", "数学"),
                        new CourseRef(22, "英语", "英语"),
                        new CourseRef(23, "音乐", "音乐"),
                        new CourseRef(24, "体育", "体育"),
                        new CourseRef(25, "美术", "美术")),
                List.of(new GradeRef(1, "七年级"), new GradeRef(2, "九年级")),
                List.of(
                        new ClassRef(31, "七(1)班", 1L, "七年级"),
                        new ClassRef(32, "七(2)班", 1L, "七年级"),
                        new ClassRef(33, "九(1)班", 2L, "九年级"),
                        new ClassRef(34, "九(2)班", 2L, "九年级")),
                timetableMap(),
                List.of(new TeacherGroupRef(101L, "班主任", List.of(11L, 12L),
                        List.of("王明", "张伟甲"), true)),
                List.of(new CourseGroupRef(201L, "音体美", List.of(23L, 24L, 25L),
                        List.of("音乐", "体育", "美术"))),
                List.of(new TimeGroupRef(301L, "上午",
                        List.of(new SlotRef(1, 1), new SlotRef(1, 2), new SlotRef(1, 3), new SlotRef(1, 4),
                                new SlotRef(5, 1), new SlotRef(5, 2), new SlotRef(5, 3), new SlotRef(5, 4)),
                        true)),
                Set.of(21L, 22L), // 数学 & 英语 active; 体育 NOT active
                Set.of(
                        new ClassCourse(31L, 21L),
                        new ClassCourse(31L, 22L),
                        new ClassCourse(33L, 21L),
                        new ClassCourse(33L, 22L),
                        new ClassCourse(34L, 21L)),
                existingRules);
    }

    private static Map<Integer, List<PeriodRef>> timetableMap() {
        Map<Integer, List<PeriodRef>> map = new LinkedHashMap<>();
        for (int day : List.of(1, 3, 5)) {
            map.put(day, List.of(
                    new PeriodRef(day, 1, "第1节", LocalTime.of(8, 0), LocalTime.of(8, 45)),
                    new PeriodRef(day, 2, "第2节", LocalTime.of(8, 55), LocalTime.of(9, 40)),
                    new PeriodRef(day, 3, "第3节", LocalTime.of(9, 50), LocalTime.of(10, 35)),
                    new PeriodRef(day, 4, "第4节", LocalTime.of(10, 45), LocalTime.of(11, 30)),
                    new PeriodRef(day, 5, "第5节", LocalTime.of(14, 0), LocalTime.of(14, 45)),
                    new PeriodRef(day, 6, "第6节", LocalTime.of(14, 55), LocalTime.of(15, 40)),
                    new PeriodRef(day, 7, "第7节", LocalTime.of(15, 50), LocalTime.of(16, 35)),
                    new PeriodRef(day, 8, "第8节", LocalTime.of(16, 45), LocalTime.of(17, 30))));
        }
        return map;
    }
}
