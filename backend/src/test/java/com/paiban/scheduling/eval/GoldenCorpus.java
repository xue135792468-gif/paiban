package com.paiban.scheduling.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.paiban.scheduling.domain.ConstraintType;
import com.paiban.scheduling.service.ConstraintConfigService;
import com.paiban.scheduling.service.ConstraintProposalNormalizer;
import com.paiban.scheduling.solver.ConstraintParams;
import com.paiban.scheduling.solver.ConstraintSettings;
import com.paiban.scheduling.solver.ConstraintSettings.Requirement;
import com.paiban.scheduling.web.ConstraintProposalDtos.ConstraintProposalDto;
import com.paiban.scheduling.web.ConstraintProposalDtos.ProposalActionDto;
import com.paiban.scheduling.web.ConstraintProposalDtos.ProposalDiagnosticCategory;
import com.paiban.scheduling.web.ConstraintProposalDtos.ProposalEntryDto;
import com.paiban.scheduling.web.ConstraintProposalDtos.RunDto;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntSupplier;

/**
 * Rebuilt golden evaluation corpus (Ticket 06) aligned with the active 19-type
 * constraint catalogue (ADR-0039).
 *
 * <p>Covers both legacy corpus C01–C22 (realigned) and new real-school grounding cases
 * C23a/C23b/C24–C30+. Both the zero-network deterministic suite and the opt-in live
 * model runner execute against the same semantic oracle.
 */
public final class GoldenCorpus {

    private GoldenCorpus() {}

    public enum Category {
        /** Clear, in-catalogue request expected to become READY without human input. */
        SUPPORTED,
        /** Ambiguous, missing data, out-of-capability, or conflicting request. */
        BOUNDARY_OR_DIAGNOSTIC
    }

    public record EvalContext(
            IntSupplier llmCallCount,
            ConstraintConfigService constraintConfigService,
            boolean liveMode) {}

    public interface GoldenCase {
        String id();

        Category category();

        String promptText();

        String mockModelJson(GoldenSchoolFixture env);

        default void setup(GoldenSchoolFixture env) {}

        void verify(RunDto run, GoldenSchoolFixture env, EvalContext evalCtx);
    }

    public static List<GoldenCase> legacySlice1Cases() {
        List<GoldenCase> cases = new ArrayList<>();
        cases.add(c01());
        cases.add(c02());
        cases.add(c03());
        cases.add(c04());
        cases.add(c05());
        cases.add(c06());
        cases.add(c07());
        cases.add(c08());
        cases.add(c09());
        cases.add(c10());
        return List.copyOf(cases);
    }

    public static List<GoldenCase> legacySlice2Cases() {
        List<GoldenCase> cases = new ArrayList<>();
        cases.add(c11());
        cases.add(c12());
        cases.add(c13());
        cases.add(c14());
        cases.add(c15());
        cases.add(c16());
        cases.add(c17());
        cases.add(c18());
        cases.add(c19());
        cases.add(c20());
        cases.add(c21());
        cases.add(c22());
        return List.copyOf(cases);
    }

    public static List<GoldenCase> groundingSlice3Cases() {
        List<GoldenCase> cases = new ArrayList<>();
        // C23b must run before C23a activates the 班会 assignment in the teaching matrix.
        cases.add(c23b());
        cases.add(c23a());
        cases.add(c24());
        cases.add(c25());
        cases.add(c26());
        cases.add(c28());
        cases.add(c29());
        cases.add(c30());
        cases.add(c27());
        return List.copyOf(cases);
    }

    public static List<GoldenCase> allCases() {
        List<GoldenCase> all = new ArrayList<>();
        all.addAll(legacySlice1Cases());
        all.addAll(legacySlice2Cases());
        all.addAll(groundingSlice3Cases());
        return List.copyOf(all);
    }

    // ------------------------------------------------------------------ C01-C10

    private static GoldenCase c01() {
        return simpleCase("C01", Category.SUPPORTED, "王老师周三下午不排课。",
                """
                {"proposals":[{"sourceText":"王老师周三下午不排课。","type":"TEACHER_UNAVAILABLE",
                "strength":"HARD","status":"READY","teacherName":"王老师","days":[3],
                "periods":[5,6,7,8]}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertReady(p, "TEACHER_UNAVAILABLE", true);
                    assertThat(p.entries()).hasSize(4);
                    assertThat(p.entries()).allMatch(e -> longParam(e, "teacherId") == env.teacherWang
                            && intParam(e, "dayOfWeek") == 3);
                    assertThat(p.entries()).extracting(e -> intParam(e, "periodNo"))
                            .containsExactlyInAnyOrder(5, 6, 7, 8);
                });
    }

    private static GoldenCase c02() {
        return simpleCase("C02", Category.SUPPORTED, "王老师和李老师周二第1、2节都不排。",
                """
                {"proposals":[{"sourceText":"王老师和李老师周二第1、2节都不排。","type":"TEACHER_UNAVAILABLE",
                "strength":"HARD","status":"READY","teacherNames":["王明","李华"],"days":[2],
                "periods":[1,2]}]}""",
                (run, env, ctx) -> {
                    List<ConstraintProposalDto> ready = run.proposals().stream()
                            .filter(p -> ConstraintProposalNormalizer.READY.equals(p.status()))
                            .toList();
                    assertThat(ready).isNotEmpty();
                    assertThat(ready).allMatch(p -> "TEACHER_UNAVAILABLE".equals(p.type()) && p.effectiveHard());
                    List<ProposalEntryDto> allEntries = ready.stream()
                            .flatMap(p -> p.entries().stream())
                            .toList();
                    assertThat(slotKeys(allEntries, "teacherId"))
                            .containsExactlyInAnyOrder(
                                    env.teacherWang + "-2-1", env.teacherWang + "-2-2",
                                    env.teacherLi + "-2-1", env.teacherLi + "-2-2");
                });
    }

    private static GoldenCase c03() {
        return simpleCase("C03", Category.SUPPORTED, "每周三下午语文教研组统一教研，不安排课。",
                """
                {"proposals":[{"sourceText":"每周三下午语文教研组统一教研，不安排课。","type":"TEACHER_UNAVAILABLE",
                "strength":"HARD","status":"READY","teacherGroupName":"语文教研组","days":[3],
                "periods":[5,6,7,8],"equivalenceNote":"已关联教师分组「语文教研组」"}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertReady(p, "TEACHER_UNAVAILABLE", true);
                    assertThat(p.entries()).hasSize(4);
                    assertThat(p.entries()).allMatch(e -> longParam(e, "teacherGroupId") == env.chineseGroupId
                            && intParam(e, "dayOfWeek") == 3);
                    assertThat(p.entries()).extracting(e -> intParam(e, "periodNo"))
                            .containsExactlyInAnyOrder(5, 6, 7, 8);
                });
    }

    private static GoldenCase c04() {
        return simpleCase("C04", Category.BOUNDARY_OR_DIAGNOSTIC, "体育课必须在操场上。",
                """
                {"proposals":[{"sourceText":"体育课必须在操场上。","type":"COURSE_REQUIRED_ROOM_TYPE",
                "strength":"INHERIT","status":"UNSUPPORTED","courseName":"体育",
                "reason":"系统当前不维护操场或教室场地限制"}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertDiagnostic(p, ConstraintProposalNormalizer.UNSUPPORTED,
                            ProposalDiagnosticCategory.OUT_OF_CAPABILITY);
                });
    }

    private static GoldenCase c05() {
        return simpleCase("C05", Category.BOUNDARY_OR_DIAGNOSTIC, "化学课安排在实验室。",
                """
                {"proposals":[{"sourceText":"化学课安排在实验室。","type":"COURSE_REQUIRED_ROOM_TYPE",
                "strength":"INHERIT","status":"UNSUPPORTED","courseName":"化学",
                "reason":"系统当前不维护实验室或专业教室场地限制"}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertDiagnostic(p, ConstraintProposalNormalizer.UNSUPPORTED,
                            ProposalDiagnosticCategory.OUT_OF_CAPABILITY);
                });
    }

    private static GoldenCase c06() {
        return simpleCase("C06", Category.SUPPORTED, "体育和化学都不排晚自习。",
                """
                {"proposals":[{"sourceText":"体育和化学都不排晚自习。","type":"COURSE_UNAVAILABLE",
                "strength":"HARD","status":"READY","courseNames":["体育","化学"],
                "allDays":true,"timeGroupName":"晚自习"}]}""",
                (run, env, ctx) -> {
                    List<ConstraintProposalDto> ready = run.proposals();
                    assertThat(ready).isNotEmpty();
                    assertThat(ready).allMatch(p -> ConstraintProposalNormalizer.READY.equals(p.status())
                            && "COURSE_UNAVAILABLE".equals(p.type())
                            && p.effectiveHard());
                    List<ProposalEntryDto> allEntries = ready.stream()
                            .flatMap(p -> p.entries().stream())
                            .toList();
                    Set<String> expected = new LinkedHashSet<>();
                    for (long courseId : List.of(env.courseSport, env.courseChemistry)) {
                        for (int day = 1; day <= 5; day++) {
                            expected.add(courseId + "-" + day + "-9");
                            expected.add(courseId + "-" + day + "-10");
                        }
                    }
                    assertThat(slotKeys(allEntries, "courseId"))
                            .containsExactlyInAnyOrderElementsOf(expected);
                });
    }

    private static GoldenCase c07() {
        return simpleCase("C07", Category.SUPPORTED, "全部课程在同一个班一天最多上一节。",
                """
                {"proposals":[{"sourceText":"全部课程在同一个班一天最多上一节。","type":"SAME_COURSE_ONCE_PER_DAY",
                "strength":"HARD","status":"READY"}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertReady(p, "SAME_COURSE_ONCE_PER_DAY", true);
                    assertThat(p.entries()).hasSize(1);
                    assertThat(p.entries().get(0).params()).doesNotContainKey("courseId");
                });
    }

    private static GoldenCase c08() {
        return simpleCase("C08", Category.SUPPORTED, "所有老师每天最多上4节，王老师最多3节。",
                """
                {"proposals":[
                  {"sourceText":"所有老师每天最多上4节","type":"TEACHER_MAX_PER_DAY",
                   "strength":"HARD","status":"READY","values":{"maxPerDay":4}},
                  {"sourceText":"王老师最多3节","type":"TEACHER_MAX_PER_DAY",
                   "strength":"HARD","status":"READY","teacherName":"王明","values":{"maxPerDay":3}}
                ]}""",
                (run, env, ctx) -> {
                    assertThat(run.proposals()).hasSize(2);
                    ConstraintProposalDto global = run.proposals().get(0);
                    ConstraintProposalDto wang = run.proposals().get(1);
                    assertReady(global, "TEACHER_MAX_PER_DAY", true);
                    assertThat(global.entries()).hasSize(1);
                    assertThat(global.entries().get(0).params()).doesNotContainKey("teacherId")
                            .containsEntry("maxPerDay", 4);
                    assertReady(wang, "TEACHER_MAX_PER_DAY", true);
                    assertThat(wang.entries()).hasSize(1);
                    assertThat(longParam(wang.entries().get(0), "teacherId")).isEqualTo(env.teacherWang);
                    assertThat(intParam(wang.entries().get(0), "maxPerDay")).isEqualTo(3);
                });
    }

    private static GoldenCase c09() {
        return simpleCase("C09", Category.SUPPORTED, "七年级1班每天最多8节，七年级2班最多7节。",
                """
                {"proposals":[
                  {"sourceText":"七年级1班每天最多8节","type":"CLASS_MAX_PER_DAY",
                   "strength":"HARD","status":"READY","className":"七年级1班","values":{"maxPerDay":8}},
                  {"sourceText":"七年级2班最多7节","type":"CLASS_MAX_PER_DAY",
                   "strength":"HARD","status":"READY","className":"七年级2班","values":{"maxPerDay":7}}
                ]}""",
                (run, env, ctx) -> {
                    assertThat(run.proposals()).hasSize(2);
                    ConstraintProposalDto c1 = run.proposals().get(0);
                    ConstraintProposalDto c2 = run.proposals().get(1);
                    assertReady(c1, "CLASS_MAX_PER_DAY", true);
                    assertReady(c2, "CLASS_MAX_PER_DAY", true);
                    assertThat(longParam(c1.entries().get(0), "classId")).isEqualTo(env.class71);
                    assertThat(intParam(c1.entries().get(0), "maxPerDay")).isEqualTo(8);
                    assertThat(longParam(c2.entries().get(0), "classId")).isEqualTo(env.class72);
                    assertThat(intParam(c2.entries().get(0), "maxPerDay")).isEqualTo(7);
                });
    }

    private static GoldenCase c10() {
        return simpleCase("C10", Category.SUPPORTED, "数学在每个班每天最多上2节。",
                """
                {"proposals":[{"sourceText":"数学在每个班每天最多上2节。","type":"COURSE_MAX_PER_DAY",
                "strength":"HARD","status":"READY","courseName":"数学","values":{"maxPerDay":2}}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertReady(p, "COURSE_MAX_PER_DAY", true);
                    assertThat(p.entries()).hasSize(1);
                    assertThat(longParam(p.entries().get(0), "courseId")).isEqualTo(env.courseMath);
                    assertThat(intParam(p.entries().get(0), "maxPerDay")).isEqualTo(2);
                    assertThat(p.entries().get(0).params())
                            .doesNotContainKey("gradeId")
                            .doesNotContainKey("classId");
                });
    }

    // ------------------------------------------------------------------ C11-C22

    private static GoldenCase c11() {
        return simpleCase("C11", Category.BOUNDARY_OR_DIAGNOSTIC, "每个班每天晚自习最多2节，九年级1班最多1节。",
                """
                {"proposals":[{"sourceText":"每个班每天晚自习最多2节，九年级1班最多1节。","type":"EVENING_MAX",
                "strength":"INHERIT","status":"UNSUPPORTED",
                "reason":"系统已下线独立的晚自习每日节数上限类型"}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertDiagnostic(p, ConstraintProposalNormalizer.UNSUPPORTED,
                            ProposalDiagnosticCategory.OUT_OF_CAPABILITY);
                });
    }

    private static GoldenCase c12() {
        return simpleCase("C12", Category.SUPPORTED, "体育尽量不要排下午第一节。",
                """
                {"proposals":[{"sourceText":"体育尽量不要排下午第一节。","type":"COURSE_UNAVAILABLE",
                "strength":"SOFT","status":"READY","courseName":"体育","allDays":true,"periods":[5],
                "equivalenceNote":"「下午第一节」按作息换算为第 5 节"}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertReady(p, "COURSE_UNAVAILABLE", false);
                    assertThat(p.entries()).hasSize(5);
                    Set<String> expected = new LinkedHashSet<>();
                    for (int day = 1; day <= 5; day++) {
                        expected.add(env.courseSport + "-" + day + "-5");
                    }
                    assertThat(slotKeys(p.entries(), "courseId"))
                            .containsExactlyInAnyOrderElementsOf(expected);
                });
    }

    private static GoldenCase c13() {
        return simpleCase("C13", Category.SUPPORTED, "语文尽量分散到不同天，数学尽量排上午。",
                """
                {"proposals":[
                  {"sourceText":"语文尽量分散到不同天","type":"COURSE_SPREAD",
                   "strength":"SOFT","status":"READY","courseName":"语文"},
                  {"sourceText":"数学尽量排上午","type":"MAIN_SUBJECT_MORNING",
                   "strength":"SOFT","status":"READY","courseName":"数学"}
                ]}""",
                (run, env, ctx) -> {
                    assertThat(run.proposals()).hasSize(2);
                    ConstraintProposalDto spread = run.proposals().stream()
                            .filter(p -> "COURSE_SPREAD".equals(p.type()))
                            .findFirst().orElseThrow();
                    ConstraintProposalDto morning = run.proposals().stream()
                            .filter(p -> "MAIN_SUBJECT_MORNING".equals(p.type()))
                            .findFirst().orElseThrow();
                    assertReady(spread, "COURSE_SPREAD", false);
                    assertThat(longParam(spread.entries().get(0), "courseId")).isEqualTo(env.courseChinese);
                    assertReady(morning, "MAIN_SUBJECT_MORNING", false);
                    assertThat(longParam(morning.entries().get(0), "courseId")).isEqualTo(env.courseMath);
                    assertThat(intParam(morning.entries().get(0), "beforePeriodNo")).isEqualTo(4);
                    assertThat(morning.equivalenceNote()).isNotBlank();
                });
    }

    private static GoldenCase c14() {
        return simpleCase("C14", Category.SUPPORTED, "王老师每天最多连上2节，其他老师最多3节。",
                """
                {"proposals":[
                  {"sourceText":"其他老师最多3节","type":"TEACHER_MAX_CONSECUTIVE",
                   "strength":"HARD","status":"READY","values":{"maxConsecutive":3}},
                  {"sourceText":"王老师每天最多连上2节","type":"TEACHER_MAX_CONSECUTIVE",
                   "strength":"HARD","status":"READY","teacherName":"王明","values":{"maxConsecutive":2}}
                ]}""",
                (run, env, ctx) -> {
                    assertThat(run.proposals()).hasSize(2);
                    ConstraintProposalDto global = run.proposals().stream()
                            .filter(p -> !p.entries().isEmpty()
                                    && !p.entries().get(0).params().containsKey("teacherId"))
                            .findFirst().orElseThrow();
                    ConstraintProposalDto wang = run.proposals().stream()
                            .filter(p -> !p.entries().isEmpty()
                                    && p.entries().get(0).params().containsKey("teacherId"))
                            .findFirst().orElseThrow();
                    assertReady(global, "TEACHER_MAX_CONSECUTIVE", true);
                    assertThat(intParam(global.entries().get(0), "maxConsecutive")).isEqualTo(3);
                    assertReady(wang, "TEACHER_MAX_CONSECUTIVE", true);
                    assertThat(longParam(wang.entries().get(0), "teacherId")).isEqualTo(env.teacherWang);
                    assertThat(intParam(wang.entries().get(0), "maxConsecutive")).isEqualTo(2);
                });
    }

    private static GoldenCase c15() {
        return simpleCase("C15", Category.SUPPORTED, "王老师每周三尽量整天无课。",
                """
                {"proposals":[{"sourceText":"王老师每周三尽量整天无课。","type":"TEACHER_DAY_OFF",
                "strength":"SOFT","status":"READY","teacherName":"王老师","days":[3]}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertReady(p, "TEACHER_DAY_OFF", false);
                    assertThat(p.entries()).hasSize(1);
                    assertThat(longParam(p.entries().get(0), "teacherId")).isEqualTo(env.teacherWang);
                    assertThat(intParam(p.entries().get(0), "dayOfWeek")).isEqualTo(3);
                });
    }

    private static GoldenCase c16() {
        return simpleCase("C16", Category.BOUNDARY_OR_DIAGNOSTIC, "张老师周三下午不排，体育不排晚自习。",
                """
                {"proposals":[
                  {"sourceText":"张老师周三下午不排","type":"TEACHER_UNAVAILABLE",
                   "strength":"HARD","status":"NEEDS_INPUT","teacherName":"张老师","days":[3],"periods":[5,6,7,8],
                   "reason":"存在两位姓张的教师"},
                  {"sourceText":"体育不排晚自习","type":"COURSE_UNAVAILABLE",
                   "strength":"HARD","status":"READY","courseName":"体育","allDays":true,"timeGroupName":"晚自习"}
                ]}""",
                (run, env, ctx) -> {
                    assertThat(run.proposals()).hasSize(2);
                    ConstraintProposalDto ambiguous = run.proposals().stream()
                            .filter(p -> "TEACHER_UNAVAILABLE".equals(p.type()))
                            .findFirst().orElseThrow();
                    ConstraintProposalDto sport = run.proposals().stream()
                            .filter(p -> "COURSE_UNAVAILABLE".equals(p.type()))
                            .findFirst().orElseThrow();

                    assertDiagnostic(ambiguous, ConstraintProposalNormalizer.NEEDS_INPUT,
                            ProposalDiagnosticCategory.MISSING_DEFINITION_OR_AMBIGUOUS);
                    assertThat(ambiguous.candidates()).hasSize(1);
                    assertThat(ambiguous.candidates().get(0).options()).hasSize(2);
                    assertThat(ambiguous.actions()).extracting(a -> a.kind())
                            .contains("PICK_CANDIDATE");

                    assertReady(sport, "COURSE_UNAVAILABLE", true);
                    assertThat(sport.entries()).hasSize(10);

                    int callsBefore = ctx.llmCallCount().getAsInt();
                    String modelBefore = env.detail(run.id()).jsonPath().getString("modelContent");
                    long chosenId = ambiguous.candidates().get(0).options().get(0).id();

                    ConstraintProposalDto resolved = env.resolve(run.id(), Map.of(
                            "proposalId", ambiguous.proposalId(),
                            "teacherId", chosenId))
                            .then().statusCode(200).extract().as(ConstraintProposalDto.class);

                    assertReady(resolved, "TEACHER_UNAVAILABLE", true);
                    assertThat(resolved.entries()).hasSize(4);
                    assertThat(resolved.entries()).allMatch(e -> longParam(e, "teacherId") == chosenId
                            && intParam(e, "dayOfWeek") == 3);
                    assertThat(ctx.llmCallCount().getAsInt()).isEqualTo(callsBefore);
                    assertThat(env.detail(run.id()).jsonPath().getString("modelContent"))
                            .isEqualTo(modelBefore);
                });
    }

    private static GoldenCase c17() {
        return simpleCase("C17", Category.BOUNDARY_OR_DIAGNOSTIC, "王老师最近身体不好，给他少排一点课。",
                """
                {"proposals":[{"sourceText":"王老师最近身体不好，给他少排一点课。","type":"TEACHER_MAX_PER_DAY",
                "strength":"INHERIT","status":"NEEDS_INPUT","teacherName":"王老师",
                "reason":"需要明确每天最多排课节数等具体数值"}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertDiagnostic(p, ConstraintProposalNormalizer.NEEDS_INPUT,
                            ProposalDiagnosticCategory.MISSING_DATA);
                    assertThat(p.actions()).extracting(a -> a.kind())
                            .contains("FILL_MISSING_FIELDS");
                });
    }

    private static GoldenCase c18() {
        return simpleCase("C18", Category.SUPPORTED, "体育不排每天第一节，语文不排晚自习。",
                """
                {"proposals":[
                  {"sourceText":"体育不排每天第一节","type":"COURSE_UNAVAILABLE",
                   "strength":"HARD","status":"READY","courseName":"体育","allDays":true,"periods":[1]},
                  {"sourceText":"语文不排晚自习","type":"COURSE_UNAVAILABLE",
                   "strength":"HARD","status":"READY","courseName":"语文","allDays":true,"timeGroupName":"晚自习"}
                ]}""",
                (run, env, ctx) -> {
                    assertThat(run.proposals()).hasSize(2);
                    assertThat(run.proposals()).allMatch(p ->
                            ConstraintProposalNormalizer.READY.equals(p.status())
                                    && "COURSE_UNAVAILABLE".equals(p.type())
                                    && p.effectiveHard());
                    List<ProposalEntryDto> allEntries = run.proposals().stream()
                            .flatMap(p -> p.entries().stream())
                            .toList();
                    Set<String> expected = new LinkedHashSet<>();
                    for (int day = 1; day <= 5; day++) {
                        expected.add(env.courseSport + "-" + day + "-1");
                        expected.add(env.courseChinese + "-" + day + "-9");
                        expected.add(env.courseChinese + "-" + day + "-10");
                    }
                    assertThat(slotKeys(allEntries, "courseId"))
                            .containsExactlyInAnyOrderElementsOf(expected);
                });
    }

    private static GoldenCase c19() {
        return simpleCase("C19", Category.SUPPORTED, "毕业班的数学尽量上午上，其他年级不作要求。",
                """
                {"proposals":[{"sourceText":"毕业班的数学尽量上午上，其他年级不作要求。","type":"MAIN_SUBJECT_MORNING",
                "strength":"SOFT","status":"READY","courseName":"数学","gradeName":"九年级"}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertReady(p, "MAIN_SUBJECT_MORNING", false);
                    assertThat(p.entries()).hasSize(1);
                    assertThat(longParam(p.entries().get(0), "courseId")).isEqualTo(env.courseMath);
                    assertThat(longParam(p.entries().get(0), "gradeId")).isEqualTo(env.grade9);
                    assertThat(intParam(p.entries().get(0), "beforePeriodNo")).isEqualTo(4);
                    assertThat(p.entries().get(0).params()).doesNotContainKey("classId");
                });
    }

    private static GoldenCase c20() {
        return simpleCase("C20", Category.BOUNDARY_OR_DIAGNOSTIC, "王老师周三第99节不排。",
                """
                {"proposals":[{"sourceText":"王老师周三第99节不排。","type":"TEACHER_UNAVAILABLE",
                "strength":"HARD","status":"READY","teacherName":"王明","days":[3],"periods":[99]}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertDiagnostic(p, ConstraintProposalNormalizer.INVALID,
                            ProposalDiagnosticCategory.CONFLICT_WITH_SCHEDULE_OR_RULES);
                    assertThat(p.reason()).contains("99");
                });
    }

    private static GoldenCase c21() {
        return simpleCase("C21", Category.SUPPORTED, "体育课不排上午第1、2节。",
                """
                {"proposals":[{"sourceText":"体育课不排上午第1、2节。","type":"COURSE_UNAVAILABLE",
                "strength":"HARD","status":"READY","courseName":"体育","allDays":true,"periods":[1,2]}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertReady(p, "COURSE_UNAVAILABLE", true);
                    assertThat(p.entries()).hasSize(10);
                    Set<String> expected = new LinkedHashSet<>();
                    for (int day = 1; day <= 5; day++) {
                        expected.add(env.courseSport + "-" + day + "-1");
                        expected.add(env.courseSport + "-" + day + "-2");
                    }
                    assertThat(slotKeys(p.entries(), "courseId"))
                            .containsExactlyInAnyOrderElementsOf(expected);
                });
    }

    private static GoldenCase c22() {
        return simpleCase("C22", Category.SUPPORTED, "化学周三、周五上午第1节和下午第2节都不排。",
                """
                {"proposals":[{"sourceText":"化学周三、周五上午第1节和下午第2节都不排。","type":"COURSE_UNAVAILABLE",
                "strength":"HARD","status":"READY","courseName":"化学","days":[3,5],"periods":[1,6]}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertReady(p, "COURSE_UNAVAILABLE", true);
                    assertThat(p.entries()).hasSize(4);
                    assertThat(slotKeys(p.entries(), "courseId"))
                            .containsExactlyInAnyOrder(
                                    env.courseChemistry + "-3-1",
                                    env.courseChemistry + "-3-6",
                                    env.courseChemistry + "-5-1",
                                    env.courseChemistry + "-5-6");
                });
    }

    // ------------------------------------------------------------------ C23-C30+ (Ticket 06)

    private static GoldenCase c23b() {
        return simpleCase("C23b", Category.BOUNDARY_OR_DIAGNOSTIC, "每周一第7节固定为班会课",
                """
                {"proposals":[{"sourceText":"每周一第7节固定为班会课","type":"COURSE_FIXED_SLOT",
                "strength":"HARD","status":"READY","courseName":"班会","days":[1],"periods":[7]}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertDiagnostic(p, ConstraintProposalNormalizer.NEEDS_INPUT,
                            ProposalDiagnosticCategory.MISSING_DATA);
                    assertThat(p.actions()).extracting(ProposalActionDto::kind)
                            .containsExactly("CONVERT_TO_FIXED_ACTIVITY", "KEEP_GUIDANCE");

                    int callsBefore = ctx.llmCallCount().getAsInt();
                    String modelBefore = env.detail(run.id()).jsonPath().getString("modelContent");

                    ConstraintProposalDto resolved = env.resolve(run.id(), Map.of(
                            "proposalId", p.proposalId(),
                            "targetType", "CLASS_UNAVAILABLE",
                            "activityLabel", "班会"))
                            .then().statusCode(200).extract().as(ConstraintProposalDto.class);

                    assertReady(resolved, "CLASS_UNAVAILABLE", true);
                    assertThat(resolved.entries()).hasSize(1);
                    assertThat(intParam(resolved.entries().get(0), "dayOfWeek")).isEqualTo(1);
                    assertThat(intParam(resolved.entries().get(0), "periodNo")).isEqualTo(7);
                    assertThat(resolved.entries().get(0).params())
                            .containsEntry("activityLabel", "班会")
                            .doesNotContainKey("classId");
                    assertThat(ctx.llmCallCount().getAsInt()).isEqualTo(callsBefore);
                    assertThat(env.detail(run.id()).jsonPath().getString("modelContent"))
                            .isEqualTo(modelBefore);
                });
    }

    private static GoldenCase c23a() {
        return new GoldenCase() {
            @Override
            public String id() {
                return "C23a";
            }

            @Override
            public Category category() {
                return Category.SUPPORTED;
            }

            @Override
            public String promptText() {
                return "每周一第7节固定为班会课";
            }

            @Override
            public void setup(GoldenSchoolFixture env) {
                env.activateHomeroomCourse();
            }

            @Override
            public String mockModelJson(GoldenSchoolFixture env) {
                return """
                        {"proposals":[{"sourceText":"每周一第7节固定为班会课","type":"COURSE_FIXED_SLOT",
                        "strength":"HARD","status":"READY","courseName":"班会","days":[1],"periods":[7]}]}""";
            }

            @Override
            public void verify(RunDto run, GoldenSchoolFixture env, EvalContext evalCtx) {
                long homeroomCourseId = env.activateHomeroomCourse();
                ConstraintProposalDto p = singleProposal(run);
                assertReady(p, "COURSE_FIXED_SLOT", true);
                assertThat(p.entries()).hasSize(1);
                assertThat(longParam(p.entries().get(0), "courseId")).isEqualTo(homeroomCourseId);
                assertThat(intParam(p.entries().get(0), "dayOfWeek")).isEqualTo(1);
                assertThat(intParam(p.entries().get(0), "periodNo")).isEqualTo(7);
                assertThat(p.equivalenceNote()).contains("槽位锚定");
            }
        };
    }

    private static GoldenCase c24() {
        return simpleCase("C24", Category.SUPPORTED, "每周五第7节固定为全体教师会议",
                """
                {"proposals":[{"sourceText":"每周五第7节固定为全体教师会议","type":"CLASS_UNAVAILABLE",
                "strength":"HARD","status":"READY","days":[5],"periods":[7],"activityLabel":"全体教师会议"}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertReady(p, "CLASS_UNAVAILABLE", true);
                    assertThat(p.entries()).hasSize(1);
                    assertThat(intParam(p.entries().get(0), "dayOfWeek")).isEqualTo(5);
                    assertThat(intParam(p.entries().get(0), "periodNo")).isEqualTo(7);
                    assertThat(p.entries().get(0).params())
                            .containsEntry("activityLabel", "全体教师会议")
                            .doesNotContainKey("classId");
                });
    }

    private static GoldenCase c25() {
        return simpleCase("C25", Category.BOUNDARY_OR_DIAGNOSTIC, "所有行政周五上午不安排上课",
                """
                {"proposals":[{"sourceText":"所有行政周五上午不安排上课","type":"TEACHER_UNAVAILABLE",
                "strength":"HARD","status":"NEEDS_INPUT","teacherGroupName":"行政",
                "days":[5],"timeGroupName":"上午","reason":"系统尚未定义「行政」教师分组"}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertDiagnostic(p, ConstraintProposalNormalizer.NEEDS_INPUT,
                            ProposalDiagnosticCategory.MISSING_DEFINITION_OR_AMBIGUOUS);
                    assertThat(p.actions()).isNotEmpty();
                    assertThat(p.actions().get(0).kind()).isEqualTo("CREATE_RULE_GROUP");
                    assertThat(p.actions().get(0).groupType()).isEqualTo("TEACHER");
                    assertThat(p.actions().get(0).suggestedName()).isEqualTo("行政");

                    int callsBefore = ctx.llmCallCount().getAsInt();
                    String modelBefore = env.detail(run.id()).jsonPath().getString("modelContent");

                    long adminGroupId = env.createAdminTeacherGroup();
                    ConstraintProposalDto resolved = env.resolve(run.id(), Map.of(
                            "proposalId", p.proposalId(),
                            "teacherGroupId", adminGroupId))
                            .then().statusCode(200).extract().as(ConstraintProposalDto.class);

                    assertReady(resolved, "TEACHER_UNAVAILABLE", true);
                    assertThat(resolved.entries()).hasSize(4);
                    assertThat(resolved.entries()).allMatch(e ->
                            longParam(e, "teacherGroupId") == adminGroupId
                                    && intParam(e, "dayOfWeek") == 5);
                    assertThat(resolved.entries()).extracting(e -> intParam(e, "periodNo"))
                            .containsExactlyInAnyOrder(1, 2, 3, 4);
                    assertThat(ctx.llmCallCount().getAsInt()).isEqualTo(callsBefore);
                    assertThat(env.detail(run.id()).jsonPath().getString("modelContent"))
                            .isEqualTo(modelBefore);

                    if (ctx.constraintConfigService() != null) {
                        env.saveResolvedEntries("TEACHER_UNAVAILABLE", true, resolved.entries());
                        ConstraintSettings settings = ctx.constraintConfigService().settings(env.semesterId);
                        Set<String> expandedKeys = new LinkedHashSet<>();
                        for (Requirement req : settings.requirements(ConstraintType.TEACHER_UNAVAILABLE)) {
                            for (Map<String, Object> row : req.entries()) {
                                Long tid = ConstraintParams.teacherId(row);
                                Integer day = ConstraintParams.dayOfWeek(row);
                                Integer period = ConstraintParams.periodNo(row);
                                if (tid != null && day != null && period != null) {
                                    expandedKeys.add(tid + "-" + day + "-" + period);
                                }
                            }
                        }
                        for (long tid : List.of(env.teacherWang, env.teacherLi)) {
                            for (int period = 1; period <= 4; period++) {
                                assertThat(expandedKeys).contains(tid + "-5-" + period);
                            }
                        }
                    }
                });
    }

    private static GoldenCase c26() {
        return simpleCase("C26", Category.SUPPORTED, "音体美尽量排下午",
                """
                {"proposals":[{"sourceText":"音体美尽量排下午","type":"COURSE_UNAVAILABLE",
                "strength":"SOFT","status":"READY","courseGroupName":"音体美",
                "timeGroupName":"上午","allDays":true,
                "equivalenceNote":"「音体美尽量排下午」等价编译为课程组「音体美」上午时段尽量禁排"}]}""",
                (run, env, ctx) -> {
                    List<ConstraintProposalDto> proposals = run.proposals();
                    assertThat(proposals).isNotEmpty();
                    assertThat(proposals).allMatch(p ->
                            ConstraintProposalNormalizer.READY.equals(p.status())
                                    && "COURSE_UNAVAILABLE".equals(p.type())
                                    && !p.effectiveHard());
                    assertThat(proposals.stream()
                            .map(ConstraintProposalDto::equivalenceNote)
                            .anyMatch(note -> note != null && !note.trim().isEmpty())).isTrue();

                    Set<String> expanded = new LinkedHashSet<>();
                    for (ConstraintProposalDto p : proposals) {
                        for (ProposalEntryDto entry : p.entries()) {
                            Map<String, Object> params = entry.params();
                            List<Long> courseIds = params.containsKey("courseGroupId")
                                    && ((Number) params.get("courseGroupId")).longValue() == env.artSportGroupId
                                    ? List.of(env.courseMusic, env.courseSport, env.courseArt)
                                    : List.of(longParam(entry, "courseId"));
                            List<int[]> slots = new ArrayList<>();
                            if (params.containsKey("timeGroupId")
                                    && ((Number) params.get("timeGroupId")).longValue() == env.morningTimeGroupId) {
                                for (int d = 1; d <= 5; d++) {
                                    for (int per = 1; per <= 4; per++) {
                                        slots.add(new int[]{d, per});
                                    }
                                }
                            } else {
                                slots.add(new int[]{intParam(entry, "dayOfWeek"), intParam(entry, "periodNo")});
                            }
                            for (Long cid : courseIds) {
                                for (int[] slot : slots) {
                                    expanded.add(cid + "-" + slot[0] + "-" + slot[1]);
                                }
                            }
                        }
                    }
                    Set<String> expected = new LinkedHashSet<>();
                    for (long cid : List.of(env.courseMusic, env.courseSport, env.courseArt)) {
                        for (int d = 1; d <= 5; d++) {
                            for (int per = 1; per <= 4; per++) {
                                expected.add(cid + "-" + d + "-" + per);
                            }
                        }
                    }
                    assertThat(expanded).containsExactlyInAnyOrderElementsOf(expected);
                });
    }

    private static GoldenCase c27() {
        return new GoldenCase() {
            @Override
            public String id() {
                return "C27";
            }

            @Override
            public Category category() {
                return Category.BOUNDARY_OR_DIAGNOSTIC;
            }

            @Override
            public String promptText() {
                return "每周五第7节固定为数学课。";
            }

            @Override
            public void setup(GoldenSchoolFixture env) {
                env.saveWholeSchoolMeeting(5, 7, "全体教师会议");
            }

            @Override
            public String mockModelJson(GoldenSchoolFixture env) {
                return """
                        {"proposals":[{"sourceText":"每周五第7节固定为数学课。","type":"COURSE_FIXED_SLOT",
                        "strength":"HARD","status":"READY","courseName":"数学","days":[5],"periods":[7]}]}""";
            }

            @Override
            public void verify(RunDto run, GoldenSchoolFixture env, EvalContext evalCtx) {
                ConstraintProposalDto p = singleProposal(run);
                assertDiagnostic(p, ConstraintProposalNormalizer.INVALID,
                        ProposalDiagnosticCategory.CONFLICT_WITH_SCHEDULE_OR_RULES);
                assertThat(p.reason()).contains("每周不上课时段");
            }
        };
    }

    private static GoldenCase c28() {
        return simpleCase("C28", Category.SUPPORTED, "全校周五第7节全体活动，九年级2班除外",
                """
                {"proposals":[{"sourceText":"全校周五第7节全体活动，九年级2班除外","type":"CLASS_UNAVAILABLE",
                "strength":"HARD","status":"READY","days":[5],"periods":[7],
                "activityLabel":"全体活动","exceptClassNames":["九年级2班"]}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertReady(p, "CLASS_UNAVAILABLE", true);
                    assertThat(p.entries()).hasSize(3);
                    assertThat(p.entries()).extracting(e -> longParam(e, "classId"))
                            .containsExactlyInAnyOrder(env.class71, env.class72, env.class91)
                            .doesNotContain(env.class92);
                    assertThat(p.entries()).allMatch(e ->
                            intParam(e, "dayOfWeek") == 5
                                    && intParam(e, "periodNo") == 7
                                    && "全体活动".equals(e.params().get("activityLabel")));
                    assertThat(p.equivalenceNote()).contains("九年级2班");
                });
    }

    private static GoldenCase c29() {
        return simpleCase("C29", Category.SUPPORTED, "班主任周一第1节不排课",
                """
                {"proposals":[{"sourceText":"班主任周一第1节不排课","type":"TEACHER_UNAVAILABLE",
                "strength":"HARD","status":"READY","teacherGroupName":"班主任","days":[1],"periods":[1]}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertReady(p, "TEACHER_UNAVAILABLE", true);
                    assertThat(p.entries()).hasSize(1);
                    assertThat(longParam(p.entries().get(0), "teacherGroupId"))
                            .isEqualTo(env.homeroomGroupId);
                    assertThat(intParam(p.entries().get(0), "dayOfWeek")).isEqualTo(1);
                    assertThat(intParam(p.entries().get(0), "periodNo")).isEqualTo(1);
                    assertThat(p.equivalenceNote()).contains("班主任");
                });
    }

    private static GoldenCase c30() {
        return simpleCase("C30", Category.SUPPORTED, "每周四第8节全体教师开会",
                """
                {"proposals":[{"sourceText":"每周四第8节全体教师开会","type":"CLASS_UNAVAILABLE",
                "strength":"HARD","status":"READY","days":[4],"periods":[8],"activityLabel":"全体教师开会"}]}""",
                (run, env, ctx) -> {
                    ConstraintProposalDto p = singleProposal(run);
                    assertReady(p, "CLASS_UNAVAILABLE", true);
                    assertThat(p.entries()).hasSize(1);
                    assertThat(intParam(p.entries().get(0), "dayOfWeek")).isEqualTo(4);
                    assertThat(intParam(p.entries().get(0), "periodNo")).isEqualTo(8);
                    assertThat(p.entries().get(0).params())
                            .containsEntry("activityLabel", "全体教师开会")
                            .doesNotContainKey("classId");
                });
    }

    // ------------------------------------------------------------------ helpers

    @FunctionalInterface
    interface Verifier {
        void verify(RunDto run, GoldenSchoolFixture env, EvalContext ctx);
    }

    static GoldenCase simpleCase(
            String id, Category category, String promptText, String mockJson, Verifier verifier) {
        return new GoldenCase() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public Category category() {
                return category;
            }

            @Override
            public String promptText() {
                return promptText;
            }

            @Override
            public String mockModelJson(GoldenSchoolFixture env) {
                return mockJson;
            }

            @Override
            public void verify(RunDto run, GoldenSchoolFixture env, EvalContext evalCtx) {
                verifier.verify(run, env, evalCtx);
            }
        };
    }

    static ConstraintProposalDto singleProposal(RunDto run) {
        assertThat(run.proposals()).hasSize(1);
        return run.proposals().get(0);
    }

    static void assertReady(ConstraintProposalDto p, String expectedType, boolean expectedHard) {
        assertThat(p.status()).as("Proposal status for '%s'", p.sourceText())
                .isEqualTo(ConstraintProposalNormalizer.READY);
        assertThat(p.type()).isEqualTo(expectedType);
        assertThat(p.effectiveHard()).isEqualTo(expectedHard);
        assertThat(p.entries()).isNotEmpty();
    }

    static void assertDiagnostic(
            ConstraintProposalDto p,
            String expectedStatus,
            ProposalDiagnosticCategory expectedCategory) {
        assertThat(p.status()).as("Proposal status for '%s'", p.sourceText()).isEqualTo(expectedStatus);
        assertThat(p.diagnosticCategory()).isEqualTo(expectedCategory.name());
        assertThat(p.entries()).as("Diagnostic proposal must produce zero entries").isEmpty();
        assertThat(p.blockerDetail()).isNotBlank();
        assertThat(p.alternativeSuggestion()).isNotBlank();
    }

    static long longParam(ProposalEntryDto entry, String key) {
        Object value = entry.params().get(key);
        assertThat(value).as("Missing param '%s' in %s", key, entry.params()).isNotNull();
        return ((Number) value).longValue();
    }

    static int intParam(ProposalEntryDto entry, String key) {
        Object value = entry.params().get(key);
        assertThat(value).as("Missing param '%s' in %s", key, entry.params()).isNotNull();
        return ((Number) value).intValue();
    }

    static Set<String> slotKeys(List<ProposalEntryDto> entries, String idKey) {
        Set<String> keys = new LinkedHashSet<>();
        for (ProposalEntryDto entry : entries) {
            Map<String, Object> params = entry.params();
            keys.add(longParam(entry, idKey) + "-" + intParam(entry, "dayOfWeek")
                    + "-" + intParam(entry, "periodNo"));
        }
        return keys;
    }
}
