package com.paiban.substitution.plan;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paiban.common.policy.ExchangeRankingPreset;
import com.paiban.scheduling.domain.ConstraintConfig;
import com.paiban.scheduling.domain.ConstraintEntry;
import com.paiban.scheduling.domain.ConstraintType;
import com.paiban.scheduling.solver.ConstraintSettings;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class SwapPlannerTest {

    private static final long CLASS_1 = PlanFixtures.CLASS_1;
    private static final long CLASS_2 = PlanFixtures.CLASS_2;

    @Test
    void findsATwoTeacherSameDayCycle() {
        PlanFixtures.Builder builder = base();
        long first = builder.addLesson(CLASS_1, 1, 1, 1, 1);
        long second = builder.addLesson(CLASS_1, 2, 2, 1, 2);
        PlanSnapshot snapshot = builder.build();

        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(1, 2)),
                SwapPlanner.Options.defaults());

        assertThat(result.candidates()).isNotEmpty();
        CandidatePlan plan = result.candidates().get(0);
        assertThat(plan.cycleLength()).isEqualTo(2);
        assertThat(plan.impactDays()).isEqualTo(1);
        assertThat(plan.impactTeachers()).isEqualTo(2);
        assertThat(plan.moves()).extracting(PlanMove::entryId).containsExactlyInAnyOrder(first, second);
        assertThat(plan.moves()).anySatisfy(move -> {
            if (move.entryId() == first) {
                assertThat(move.toPeriodId()).isEqualTo(PlanFixtures.periodId(1, 2));
            }
        });
    }

    @Test
    void escalatesToAThreeTeacherCycleWhenTheDirectPathIsBlocked() {
        PlanFixtures.Builder builder = base();
        long first = builder.addLesson(CLASS_1, 1, 1, 1, 1);
        long second = builder.addLesson(CLASS_1, 2, 2, 1, 2);
        long third = builder.addLesson(CLASS_1, 3, 3, 1, 3);
        // Teacher 2 is already teaching class 2 at Monday period 1, so they cannot
        // take the source slot; the cycle has to bring teacher 3 in.
        builder.lesson(CLASS_2, 4, 2, 4L, 1, 1);
        PlanSnapshot snapshot = builder.build();

        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(1, 2)),
                SwapPlanner.Options.defaults());

        assertThat(result.candidates()).isNotEmpty();
        CandidatePlan plan = result.candidates().get(0);
        assertThat(plan.cycleLength()).isEqualTo(3);
        assertThat(plan.impactTeachers()).isEqualTo(3);
        assertThat(plan.moves()).extracting(PlanMove::entryId)
                .containsExactlyInAnyOrder(first, second, third);
    }

    @Test
    void explainsWhyNoCycleExists() {
        PlanFixtures.Builder builder = base();
        long first = builder.addLesson(CLASS_1, 1, 1, 1, 1);
        builder.lesson(CLASS_1, 2, 2, 2L, 1, 2);
        builder.lesson(CLASS_1, 3, 3, 3L, 1, 3);
        builder.lesson(CLASS_2, 4, 2, 4L, 1, 1);
        builder.lesson(CLASS_2, 5, 2, 5L, 1, 3);
        builder.lesson(CLASS_2, 6, 3, 6L, 1, 1);
        PlanSnapshot snapshot = builder.build();

        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(1, 2)),
                SwapPlanner.Options.defaults());

        assertThat(result.candidates()).isEmpty();
        assertThat(result.diagnoses()).extracting(PlanDiagnosis::code)
                .contains("TEACHER_BUSY");
        assertThat(result.diagnoses()).extracting(PlanDiagnosis::code).contains("NO_SOLUTION");
    }

    @Test
    void gradeScopedCourseUnavailableBlocksSwapOnlyInThatGrade() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        long grade9 = 90L;
        long grade7 = 70L;
        ConstraintConfig cfg = config(ConstraintType.COURSE_UNAVAILABLE, true, 100, mapper);
        ConstraintEntry gradeBan = new ConstraintEntry();
        gradeBan.setType(ConstraintType.COURSE_UNAVAILABLE.name());
        gradeBan.setCreatedAt(Instant.EPOCH);
        gradeBan.setEnabled(true);
        gradeBan.setHard(true);
        gradeBan.setParamsJson(mapper.writeValueAsString(
                Map.of("courseId", 1L, "gradeId", grade9, "dayOfWeek", 1, "periodNo", 2)));
        ConstraintSettings settings = ConstraintSettings.from(
                List.of(config(ConstraintType.TEACHER_CONFLICT, true, 100, mapper),
                        config(ConstraintType.CLASS_CONFLICT, true, 100, mapper),
                        cfg),
                List.of(gradeBan), mapper);

        PlanFixtures.Builder b9 = PlanFixtures.builder()
                .adminClass(CLASS_1, "九（1）班", 45, null, grade9)
                .adminClass(CLASS_2, "七（1）班", 45, null, grade7)
                .teacher(1, "张老师", "数学")
                .teacher(2, "李老师", "语文")
                .course(1, "数学", null)
                .course(2, "语文", null)
                .settings(settings);
        long math9 = b9.addLesson(CLASS_1, 1, 1, 1, 1);
        b9.addLesson(CLASS_1, 2, 2, 1, 2);
        PlanSnapshot snapshot = b9.build();

        PlanningResult blocked = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, math9, PlanFixtures.date(1), PlanFixtures.periodId(1, 2)),
                SwapPlanner.Options.defaults());
        assertThat(blocked.candidates()).isEmpty();
        assertThat(blocked.diagnoses()).extracting(PlanDiagnosis::code)
                .contains("COURSE_UNAVAILABLE");

        PlanFixtures.Builder b7 = PlanFixtures.builder()
                .adminClass(CLASS_1, "九（1）班", 45, null, grade9)
                .adminClass(CLASS_2, "七（1）班", 45, null, grade7)
                .teacher(1, "张老师", "数学")
                .teacher(2, "李老师", "语文")
                .course(1, "数学", null)
                .course(2, "语文", null)
                .settings(settings);
        long math7b = b7.addLesson(CLASS_2, 1, 1, 1, 1);
        b7.addLesson(CLASS_2, 2, 2, 1, 2);
        PlanningResult allowed = SwapPlanner.plan(
                b7.build(),
                new SwapPlanner.Request(CLASS_2, math7b, PlanFixtures.date(1), PlanFixtures.periodId(1, 2)),
                SwapPlanner.Options.defaults());
        assertThat(allowed.candidates()).isNotEmpty();
    }

    @Test
    void findsACrossDayCycleAndKeepsEachDaysLessonCount() {
        PlanFixtures.Builder builder = base();
        long fridayFirst = builder.addLesson(CLASS_1, 1, 1, 5, 1);
        long fridaySecond = builder.addLesson(CLASS_1, 2, 2, 5, 2);
        long mondaySecond = builder.addLesson(CLASS_1, 3, 3, 1, 2);
        // Teacher 2 cannot take Friday period 1, so the cycle has to use next Monday.
        builder.lesson(CLASS_2, 4, 2, 4L, 5, 1);
        PlanSnapshot snapshot = builder.build();
        java.time.LocalDate friday = PlanFixtures.date(5);

        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, fridayFirst, friday, PlanFixtures.periodId(5, 2)),
                SwapPlanner.Options.of(7, 6, ExchangeRankingPreset.MIN_IMPACT));

        assertThat(result.candidates()).isNotEmpty();
        CandidatePlan plan = result.candidates().get(0);
        assertThat(plan.cycleLength()).isEqualTo(3);
        assertThat(plan.impactDays()).isEqualTo(2);
        assertThat(plan.sameWeek()).isFalse();
        assertThat(plan.moves()).extracting(PlanMove::entryId)
                .containsExactlyInAnyOrder(fridayFirst, fridaySecond, mondaySecond);
        assertThat(plan.moves()).anySatisfy(move -> {
            if (move.entryId() == mondaySecond) {
                assertThat(move.toDate()).isEqualTo(friday);
                assertThat(move.fromDate()).isEqualTo(PlanFixtures.date(1).plusDays(7));
            }
        });
    }

    @Test
    void findsKnownThreeCourseCycleDespiteTemporarySameCourseCollision() {
        PlanFixtures.Builder builder = base()
                .settings(sameCourseOncePerDay());
        long first = builder.addLesson(CLASS_1, 1, 1, 1, 1);
        long second = builder.addLesson(CLASS_1, 2, 2, 2, 1);
        long third = builder.addLesson(CLASS_1, 1, 3, 2, 2);
        PlanSnapshot snapshot = builder.build();

        List<PlanMove> knownCycle = List.of(
                move(first, 1, 1, 1, 1, 2, 1, 0),
                move(second, 2, 2, 2, 1, 2, 2, 1),
                move(third, 1, 3, 2, 2, 1, 1, 2));
        assertThat(PlanVerifier.verify(snapshot, knownCycle, PlanVerifier.Kind.SWAP, -1).passed())
                .isTrue();

        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(2, 1)),
                SwapPlanner.Options.of(2, 6, ExchangeRankingPreset.MIN_IMPACT));

        assertThat(result.candidates()).isNotEmpty();
        CandidatePlan plan = result.candidates().get(0);
        assertThat(plan.moves()).extracting(PlanMove::entryId)
                .containsExactlyInAnyOrder(first, second, third);
        assertThat(plan.moves())
                .filteredOn(move -> move.entryId() == first)
                .singleElement()
                .satisfies(move -> {
                    assertThat(move.toDate()).isEqualTo(PlanFixtures.date(2));
                    assertThat(move.toPeriodId()).isEqualTo(PlanFixtures.periodId(2, 1));
                });
        PlanVerifier.Result verification = PlanVerifier.verify(
                snapshot, plan.moves(), PlanVerifier.Kind.SWAP, plan.softPenalty());
        assertThat(verification.issues()).isEmpty();
        assertThat(verification.passed()).isTrue();
    }

    @Test
    void finalHardRuleStillRejectsCycleThatLeavesSameCourseCollision() {
        PlanFixtures.Builder builder = base()
                .settings(sameCourseOncePerDay());
        long first = builder.addLesson(CLASS_1, 1, 1, 1, 1);
        builder.addLesson(CLASS_1, 2, 2, 2, 1);
        builder.addLesson(CLASS_1, 1, 3, 2, 2);
        // Teacher 3 is already teaching another class in the source slot, so the
        // third lesson cannot move back and the collision cannot be repaired.
        builder.lesson(CLASS_2, 3, 3, 3L, 1, 1);
        PlanSnapshot snapshot = builder.build();

        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(2, 1)),
                SwapPlanner.Options.of(2, 6, ExchangeRankingPreset.MIN_IMPACT));

        assertThat(result.candidates()).isEmpty();
    }

    @Test
    void budgetExhaustionDoesNotClaimNoSolution() {
        PlanFixtures.Builder builder = base()
                .settings(sameCourseOncePerDay());
        long first = builder.addLesson(CLASS_1, 1, 1, 1, 1);
        builder.addLesson(CLASS_1, 2, 2, 2, 1);
        builder.addLesson(CLASS_1, 1, 3, 2, 2);
        PlanSnapshot snapshot = builder.build();

        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(2, 1)),
                new SwapPlanner.Options(2, 6, ExchangeRankingPreset.MIN_IMPACT, 1, 200));

        assertThat(result.candidates()).isEmpty();
        assertThat(result.timedOut()).isTrue();
        assertThat(result.diagnoses()).extracting(PlanDiagnosis::code)
                .contains("SEARCH_BUDGET")
                .doesNotContain("NO_SOLUTION");
        assertThat(result.diagnoses())
                .filteredOn(diagnosis -> "SEARCH_BUDGET".equals(diagnosis.code()))
                .singleElement()
                .satisfies(diagnosis ->
                        assertThat(diagnosis.message()).contains("不能据此判定无解"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("boundedKnownCycles")
    void findsKnownCycleInBoundedSmallLayout(String label, KnownCycleCase testCase) {
        PlanFixtures.Builder builder = base()
                .settings(sameCourseOncePerDay());
        long[] entryIds = new long[testCase.lessons().size()];
        for (int i = 0; i < entryIds.length; i++) {
            LessonSeed lesson = testCase.lessons().get(i);
            entryIds[i] = builder.addLesson(CLASS_1, lesson.courseId(), lesson.teacherId(),
                    lesson.dayOfWeek(), lesson.periodNo());
        }
        PlanSnapshot snapshot = builder.build();

        LessonSeed target = testCase.lessons().get(testCase.targetIndex());
        List<PlanMove> knownCycle = testCase.moves().stream()
                .map(spec -> move(entryIds[spec.entryIndex()],
                        testCase.lessons().get(spec.entryIndex()).courseId(),
                        testCase.lessons().get(spec.entryIndex()).teacherId(),
                        spec.fromDayOfWeek(), spec.fromPeriodNo(),
                        spec.toDayOfWeek(), spec.toPeriodNo(), spec.order()))
                .toList();
        assertThat(PlanVerifier.verify(snapshot, knownCycle, PlanVerifier.Kind.SWAP, -1).passed())
                .isTrue();

        LessonSeed source = testCase.lessons().get(testCase.sourceIndex());
        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, entryIds[testCase.sourceIndex()],
                        PlanFixtures.date(source.dayOfWeek()),
                        PlanFixtures.periodId(target.dayOfWeek(), target.periodNo())),
                SwapPlanner.Options.of(testCase.searchWindowDays(), 6, ExchangeRankingPreset.MIN_IMPACT));

        assertThat(result.candidates()).as(label).isNotEmpty();
        CandidatePlan plan = result.candidates().get(0);
        assertThat(plan.moves()).extracting(PlanMove::entryId)
                .containsExactlyInAnyOrderElementsOf(
                        Arrays.stream(entryIds).boxed().toList());
        assertThat(PlanVerifier.verify(
                snapshot, plan.moves(), PlanVerifier.Kind.SWAP, plan.softPenalty()).passed())
                .isTrue();
    }

    static Stream<Arguments> boundedKnownCycles() {
        return Stream.of(
                Arguments.of("周三第1节到周五第2节", new KnownCycleCase(
                        3,
                        List.of(new LessonSeed(1, 1, 1, 3, 1),
                                new LessonSeed(2, 2, 2, 5, 2),
                                new LessonSeed(1, 3, 3, 5, 3)),
                        1,
                        List.of(new MoveSeed(0, 3, 1, 5, 2, 0),
                                new MoveSeed(1, 5, 2, 5, 3, 1),
                                new MoveSeed(2, 5, 3, 3, 1, 2)))),
                Arguments.of("周一第1节到周三第2节", new KnownCycleCase(
                        3,
                        List.of(new LessonSeed(1, 1, 1, 1, 1),
                                new LessonSeed(2, 2, 2, 3, 2),
                                new LessonSeed(1, 3, 3, 3, 4)),
                        1,
                        List.of(new MoveSeed(0, 1, 1, 3, 2, 0),
                                new MoveSeed(1, 3, 2, 3, 4, 1),
                                new MoveSeed(2, 3, 4, 1, 1, 2)))),
                Arguments.of("周二第2节到周四第1节", new KnownCycleCase(
                        3,
                        List.of(new LessonSeed(1, 1, 1, 2, 2),
                                new LessonSeed(2, 2, 2, 4, 1),
                                new LessonSeed(1, 3, 3, 4, 3)),
                        1,
                        List.of(new MoveSeed(0, 2, 2, 4, 1, 0),
                                new MoveSeed(1, 4, 1, 4, 3, 1),
                                new MoveSeed(2, 4, 3, 2, 2, 2)))));
    }

    @Test
    void rejectsCrossDayCyclesOutsideTheWindow() {
        PlanFixtures.Builder builder = base();
        long fridayFirst = builder.addLesson(CLASS_1, 1, 1, 5, 1);
        builder.lesson(CLASS_1, 2, 2, 2L, 5, 2);
        builder.lesson(CLASS_1, 3, 3, 3L, 1, 2);
        builder.lesson(CLASS_2, 4, 2, 4L, 5, 1);
        PlanSnapshot snapshot = builder.build();

        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, fridayFirst, PlanFixtures.date(5),
                        PlanFixtures.periodId(5, 2)),
                SwapPlanner.Options.of(2, 6, ExchangeRankingPreset.MIN_IMPACT));

        assertThat(result.candidates()).isEmpty();
    }

    @Test
    void respectsTheTeacherCap() {
        PlanFixtures.Builder builder = base();
        long first = builder.addLesson(CLASS_1, 1, 1, 1, 1);
        builder.lesson(CLASS_1, 2, 2, 2L, 1, 2);
        builder.lesson(CLASS_1, 3, 3, 3L, 1, 3);
        builder.lesson(CLASS_2, 4, 2, 4L, 1, 1);
        PlanSnapshot snapshot = builder.build();

        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(1, 2)),
                SwapPlanner.Options.of(7, 2, ExchangeRankingPreset.MIN_IMPACT));

        assertThat(result.candidates()).isEmpty();
    }

    @Test
    void presetsOrderTheSameCandidatesDifferently() {
        CandidatePlan sameDayThreeTeachers = new CandidatePlan(List.of(), 1, 3, 0, 3, true);
        CandidatePlan crossDayTwoTeachers = new CandidatePlan(List.of(), 2, 2, 0, 2, false);

        assertThat(List.of(sameDayThreeTeachers, crossDayTwoTeachers).stream()
                .sorted(ExchangeRankingPreset.MIN_IMPACT.comparator()).toList())
                .containsExactly(sameDayThreeTeachers, crossDayTwoTeachers);
        assertThat(List.of(sameDayThreeTeachers, crossDayTwoTeachers).stream()
                .sorted(ExchangeRankingPreset.MIN_TEACHERS.comparator()).toList())
                .containsExactly(crossDayTwoTeachers, sameDayThreeTeachers);
        assertThat(List.of(sameDayThreeTeachers, crossDayTwoTeachers).stream()
                .sorted(ExchangeRankingPreset.STABLE_TIMETABLE.comparator()).toList())
                .containsExactly(sameDayThreeTeachers, crossDayTwoTeachers);
    }

    // ------------------------------------------------- 票 05：明确目标日期的调课

    @Test
    void explicitTargetDatePlansTheCycleOnThatExactDate() {
        PlanFixtures.Builder builder = base();
        long first = builder.addLesson(CLASS_1, 1, 1, 1, 1);
        long second = builder.addLesson(CLASS_1, 2, 2, 3, 1);
        PlanSnapshot snapshot = builder.build();
        // 明确指定下周三：不会被替换成同星期的另一周（本周三，旧推算的落点）。
        java.time.LocalDate nextWednesday = PlanFixtures.MONDAY.plusDays(9);

        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(3, 1), nextWednesday),
                SwapPlanner.Options.of(10, 6, ExchangeRankingPreset.MIN_IMPACT));

        assertThat(result.candidates()).isNotEmpty();
        CandidatePlan plan = result.candidates().get(0);
        assertThat(plan.cycleLength()).isEqualTo(2);
        assertThat(plan.moves()).anySatisfy(move -> {
            if (move.entryId() == first) {
                assertThat(move.toDate()).isEqualTo(nextWednesday);
            }
            if (move.entryId() == second) {
                assertThat(move.fromDate()).isEqualTo(nextWednesday);
                assertThat(move.toDate()).isEqualTo(PlanFixtures.date(1));
            }
        });
    }

    @Test
    void sameWeekdayNextWeekIsNotMistakenForTheOriginalSlot() {
        PlanFixtures.Builder builder = base();
        long first = builder.addLesson(CLASS_1, 1, 1, 1, 1);
        long second = builder.addLesson(CLASS_1, 2, 2, 1, 2);
        PlanSnapshot snapshot = builder.build();
        java.time.LocalDate nextMonday = PlanFixtures.MONDAY.plusDays(7);

        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(1, 2), nextMonday),
                SwapPlanner.Options.of(8, 6, ExchangeRankingPreset.MIN_IMPACT));

        assertThat(result.candidates()).isNotEmpty();
        assertThat(result.candidates().get(0).moves()).anySatisfy(move -> {
            if (move.entryId() == first) {
                // 目标落点是传入的下周一，不是同一星期的本周一（原槽）。
                assertThat(move.toDate()).isEqualTo(nextMonday);
            }
            if (move.entryId() == second) {
                assertThat(move.fromDate()).isEqualTo(nextMonday);
                assertThat(move.toDate()).isEqualTo(PlanFixtures.date(1));
            }
        });
    }

    @Test
    void multiTeacherCycleWorksWithAnExplicitTargetDate() {
        PlanFixtures.Builder builder = base();
        long first = builder.addLesson(CLASS_1, 1, 1, 1, 1);
        long second = builder.addLesson(CLASS_1, 2, 2, 1, 2);
        long third = builder.addLesson(CLASS_1, 3, 3, 1, 3);
        // Teacher 2 在周一第 1 节已被高一2班占用，直接互移不可行，需要第三人成环。
        builder.lesson(CLASS_2, 4, 2, 4L, 1, 1);
        PlanSnapshot snapshot = builder.build();

        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(1, 2), PlanFixtures.date(1)),
                SwapPlanner.Options.defaults());

        assertThat(result.candidates()).isNotEmpty();
        CandidatePlan plan = result.candidates().get(0);
        assertThat(plan.cycleLength()).isEqualTo(3);
        assertThat(plan.moves()).extracting(PlanMove::entryId)
                .containsExactlyInAnyOrder(first, second, third);
        assertThat(plan.moves()).extracting(PlanMove::toDate)
                .contains(PlanFixtures.date(1));
    }

    @Test
    void explicitTargetDateBeforeTheSourceIsRejected() {
        PlanFixtures.Builder builder = base();
        long first = builder.addLesson(CLASS_1, 1, 1, 1, 1);
        builder.addLesson(CLASS_1, 2, 2, 3, 1);
        PlanSnapshot snapshot = builder.build();

        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(3, 1), PlanFixtures.date(1).minusDays(1)),
                SwapPlanner.Options.of(10, 6, ExchangeRankingPreset.MIN_IMPACT));

        assertThat(result.candidates()).isEmpty();
        assertThat(result.diagnoses()).extracting(PlanDiagnosis::code)
                .contains("TARGET_OUT_OF_WINDOW");
    }

    @Test
    void explicitTargetDateBeyondTheWindowIsRejected() {
        PlanFixtures.Builder builder = base();
        long first = builder.addLesson(CLASS_1, 1, 1, 1, 1);
        builder.addLesson(CLASS_1, 2, 2, 3, 1);
        PlanSnapshot snapshot = builder.build();

        // 窗口 7 天 → [周一, 周日]；下周二越界（旧推算的落点最多到 +6 天）。
        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(3, 1), PlanFixtures.date(1).plusDays(8)),
                SwapPlanner.Options.of(7, 6, ExchangeRankingPreset.MIN_IMPACT));

        assertThat(result.candidates()).isEmpty();
        assertThat(result.diagnoses()).extracting(PlanDiagnosis::code)
                .contains("TARGET_OUT_OF_WINDOW");
    }

    @Test
    void explicitTargetDateBeyondTheSemesterIsRejected() {
        PlanFixtures.Builder builder = base();
        builder.semesterEndsAfter(10);
        long first = builder.addLesson(CLASS_1, 1, 1, 1, 1);
        builder.addLesson(CLASS_1, 2, 2, 3, 1);
        PlanSnapshot snapshot = builder.build();

        // 目标日期在窗口（30 天）内但超出学期最后一天（MONDAY+10 是周四，与课节星期一致）。
        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(4, 1), PlanFixtures.MONDAY.plusDays(10)),
                SwapPlanner.Options.of(30, 6, ExchangeRankingPreset.MIN_IMPACT));

        assertThat(result.candidates()).isEmpty();
        assertThat(result.diagnoses()).extracting(PlanDiagnosis::code)
                .contains("TARGET_OUT_OF_SEMESTER");
    }

    @Test
    void explicitTargetDateOnAnEmptySlotIsRejected() {
        PlanFixtures.Builder builder = base();
        long first = builder.addLesson(CLASS_1, 1, 1, 1, 1);
        PlanSnapshot snapshot = builder.build();

        // 明确目标日期当天（周三），本班第 4 节没有课：空格只挪不补。
        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(3, 4), PlanFixtures.date(3)),
                SwapPlanner.Options.of(7, 6, ExchangeRankingPreset.MIN_IMPACT));

        assertThat(result.candidates()).isEmpty();
        assertThat(result.diagnoses()).extracting(PlanDiagnosis::code)
                .contains("TARGET_EMPTY");
    }

    @Test
    void explicitTargetDateWithMismatchedWeekdayIsRejected() {
        PlanFixtures.Builder builder = base();
        long first = builder.addLesson(CLASS_1, 1, 1, 1, 1);
        builder.addLesson(CLASS_1, 2, 2, 3, 1);
        PlanSnapshot snapshot = builder.build();

        // 目标课节是周三第 1 节，目标日期却是周二：明确拒绝而不是静默换日。
        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(3, 1), PlanFixtures.date(2)),
                SwapPlanner.Options.of(7, 6, ExchangeRankingPreset.MIN_IMPACT));

        assertThat(result.candidates()).isEmpty();
        assertThat(result.diagnoses()).extracting(PlanDiagnosis::code)
                .contains("TARGET_DAY_MISMATCH");
    }

    // ------------------------------------------------- 冻结槽（票 07，部分已开始的环）

    @Test
    void frozenSlotsAreSkippedWhenSearchingCycleNodes() {
        PlanFixtures.Builder builder = base();
        long first = builder.addLesson(CLASS_1, 1, 1, 1, 1);
        long second = builder.addLesson(CLASS_1, 2, 2, 1, 2);
        PlanSnapshot snapshot = builder.build();

        // 不带冻结槽：周一第 1 → 第 2 的二人环可解。
        PlanningResult open = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(1, 2)),
                SwapPlanner.Options.defaults());
        assertThat(open.candidates()).isNotEmpty();

        // 目标槽（周一第 2 节）已开始：冻结后不可再作为落点或环节点，无解并给出原因。
        PlanningResult frozen = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(1, 2), null,
                        Set.of(new FrozenSlot(PlanFixtures.date(1),
                                PlanFixtures.periodId(1, 2)))),
                SwapPlanner.Options.defaults());
        assertThat(frozen.candidates()).isEmpty();
        assertThat(frozen.diagnoses()).extracting(PlanDiagnosis::code)
                .contains("TARGET_FROZEN");
    }

    @Test
    void frozenSourceSlotIsRejectedWithASourceDiagnosis() {
        PlanFixtures.Builder builder = base();
        long first = builder.addLesson(CLASS_1, 1, 1, 1, 1);
        builder.addLesson(CLASS_1, 2, 2, 1, 2);
        PlanSnapshot snapshot = builder.build();

        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(1, 2), null,
                        Set.of(new FrozenSlot(PlanFixtures.date(1),
                                PlanFixtures.periodId(1, 1)))),
                SwapPlanner.Options.defaults());

        assertThat(result.candidates()).isEmpty();
        assertThat(result.diagnoses()).extracting(PlanDiagnosis::code)
                .contains("SOURCE_FROZEN");
    }

    @Test
    void cycleDetoursAroundFrozenIntermediateSlots() {
        PlanFixtures.Builder builder = base();
        long first = builder.addLesson(CLASS_1, 1, 1, 1, 1);
        long second = builder.addLesson(CLASS_1, 2, 2, 1, 2);
        long third = builder.addLesson(CLASS_1, 3, 3, 2, 1);
        PlanSnapshot snapshot = builder.build();

        // 目标 = 周二第 1 节（third）。不冻结时既有二人环也有经周一第 2 节（second）
        // 的三人环；冻结周一第 2 节后，三条腿的环被排除，只剩不碰冻结槽的二人环。
        PlanningResult open = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(2, 1)),
                SwapPlanner.Options.defaults());
        assertThat(open.candidates()).isNotEmpty();

        PlanningResult result = SwapPlanner.plan(
                snapshot,
                new SwapPlanner.Request(CLASS_1, first, PlanFixtures.date(1),
                        PlanFixtures.periodId(2, 1), null,
                        Set.of(new FrozenSlot(PlanFixtures.date(1),
                                PlanFixtures.periodId(1, 2)))),
                SwapPlanner.Options.defaults());

        assertThat(result.candidates()).isNotEmpty();
        assertThat(result.candidates()).allSatisfy(plan -> {
            assertThat(plan.moves()).extracting(PlanMove::entryId).doesNotContain(second);
            assertThat(plan.moves()).allSatisfy(move -> {
                boolean touchesFrozenFrom = move.fromDate().equals(PlanFixtures.date(1))
                        && move.fromPeriodId() == PlanFixtures.periodId(1, 2);
                boolean touchesFrozenTo = move.toDate().equals(PlanFixtures.date(1))
                        && move.toPeriodId() == PlanFixtures.periodId(1, 2);
                assertThat(touchesFrozenFrom || touchesFrozenTo).isFalse();
            });
        });
        assertThat(result.candidates().get(0).moves())
                .extracting(PlanMove::entryId)
                .containsExactlyInAnyOrder(first, third);
    }

    @Test
    void courseFixedSlotBlocksDisplacingSwapAndAllowsCycleKeepingCourseInSlot() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ConstraintConfig fixedCfg = config(ConstraintType.COURSE_FIXED_SLOT, true, 100, mapper);
        ConstraintEntry fixedEntry = new ConstraintEntry();
        fixedEntry.setType(ConstraintType.COURSE_FIXED_SLOT.name());
        fixedEntry.setCreatedAt(Instant.EPOCH);
        fixedEntry.setEnabled(true);
        fixedEntry.setHard(true);
        fixedEntry.setParamsJson(mapper.writeValueAsString(
                Map.of("courseId", 1L, "dayOfWeek", 1, "periodNo", 1)));
        ConstraintSettings settings = ConstraintSettings.from(
                List.of(config(ConstraintType.TEACHER_CONFLICT, true, 100, mapper),
                        config(ConstraintType.CLASS_CONFLICT, true, 100, mapper),
                        fixedCfg),
                List.of(fixedEntry), mapper);

        // 1. Without another Math lesson in window, swapping Mon P1 (Math) -> Mon P2 (Chinese) is blocked
        PlanFixtures.Builder blockedBuilder = base().settings(settings);
        long monMath = blockedBuilder.addLesson(CLASS_1, 1, 1, 1, 1);
        long monChi = blockedBuilder.addLesson(CLASS_1, 2, 2, 1, 2);
        PlanSnapshot blockedSnapshot = blockedBuilder.build();

        PlanningResult blocked = SwapPlanner.plan(
                blockedSnapshot,
                new SwapPlanner.Request(CLASS_1, monMath, PlanFixtures.date(1),
                        PlanFixtures.periodId(1, 2)),
                SwapPlanner.Options.defaults());
        assertThat(blocked.candidates()).isEmpty();
        assertThat(blocked.diagnoses()).extracting(PlanDiagnosis::code)
                .contains("COURSE_FIXED_SLOT");

        PlanVerifier.Result verifiedBad = PlanVerifier.verify(
                blockedSnapshot,
                List.of(move(monMath, 1, 1, 1, 1, 1, 2, 0),
                        move(monChi, 2, 2, 1, 2, 1, 1, 1)),
                PlanVerifier.Kind.SWAP, -1);
        assertThat(verifiedBad.passed()).isFalse();
        assertThat(verifiedBad.issues()).extracting(PlanVerifier.Issue::code)
                .contains("COURSE_FIXED_SLOT");

        // 2. Swapping a second Math lesson on Tue P1 -> Tue P2 succeeds (Mon P1 is unaffected)
        PlanFixtures.Builder freeBuilder = base().settings(settings);
        freeBuilder.addLesson(CLASS_1, 1, 1, 1, 1);
        long tueMath = freeBuilder.addLesson(CLASS_1, 1, 1, 2, 1);
        freeBuilder.addLesson(CLASS_1, 2, 2, 2, 2);
        PlanSnapshot freeSnapshot = freeBuilder.build();

        PlanningResult allowed = SwapPlanner.plan(
                freeSnapshot,
                new SwapPlanner.Request(CLASS_1, tueMath, PlanFixtures.date(2),
                        PlanFixtures.periodId(2, 2)),
                SwapPlanner.Options.defaults());
        assertThat(allowed.candidates()).isNotEmpty();
        CandidatePlan plan = allowed.candidates().get(0);
        assertThat(PlanVerifier.verify(
                freeSnapshot, plan.moves(), PlanVerifier.Kind.SWAP, plan.softPenalty()).passed())
                .isTrue();
    }

    private static PlanFixtures.Builder base() {
        PlanFixtures.Builder builder = PlanFixtures.builder()
                .adminClass(CLASS_1, "高一1班", 45, null)
                .adminClass(CLASS_2, "高一2班", 45, null);
        for (long teacher = 1; teacher <= 10; teacher++) {
            builder.teacher(teacher, "老师" + teacher, "科目" + teacher);
            builder.course(teacher, "课程" + teacher, null);
        }
        return builder;
    }

    private static PlanMove move(long entryId, long courseId, long teacherId,
                                 int fromDay, int fromPeriodNo,
                                 int toDay, int toPeriodNo, int order) {
        return new PlanMove(entryId, CLASS_1, courseId, teacherId,
                PlanFixtures.periodId(fromDay, fromPeriodNo), fromDay, fromPeriodNo,
                PlanFixtures.date(fromDay),
                PlanFixtures.periodId(toDay, toPeriodNo), toDay, toPeriodNo,
                PlanFixtures.date(toDay), order);
    }

    private record LessonSeed(long courseId, long teacherId, long ignoredRoomId,
                              int dayOfWeek, int periodNo) {}

    private record MoveSeed(int entryIndex, int fromDayOfWeek, int fromPeriodNo,
                            int toDayOfWeek, int toPeriodNo, int order) {}

    private record KnownCycleCase(int searchWindowDays, List<LessonSeed> lessons,
                                  int targetIndex, List<MoveSeed> moves) {

        int sourceIndex() {
            return 0;
        }
    }

    private static ConstraintSettings sameCourseOncePerDay() {
        ObjectMapper mapper = new ObjectMapper();
        List<ConstraintConfig> configs = List.of(
                config(ConstraintType.TEACHER_CONFLICT, true, 100, mapper),
                config(ConstraintType.CLASS_CONFLICT, true, 100, mapper),
                config(ConstraintType.SAME_COURSE_ONCE_PER_DAY, true, 100, mapper));
        return ConstraintSettings.from(configs, List.of(entry(
                ConstraintType.SAME_COURSE_ONCE_PER_DAY, mapper)), mapper);
    }

    private static ConstraintConfig config(
            ConstraintType type, boolean hard, int weight, ObjectMapper mapper) {
        ConstraintConfig config = new ConstraintConfig();
        config.setType(type.name());
        config.setHard(hard);
        config.setWeight(weight);
        config.setEnabled(true);
        try {
            config.setParamsJson(mapper.writeValueAsString(Map.of()));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
        return config;
    }

    private static ConstraintEntry entry(ConstraintType type, ObjectMapper mapper) {
        ConstraintEntry entry = new ConstraintEntry();
        entry.setType(type.name());
        entry.setCreatedAt(Instant.EPOCH);
        try {
            entry.setParamsJson(mapper.writeValueAsString(Map.of()));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
        return entry;
    }
}
