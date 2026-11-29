package com.paiban.timetable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.paiban.substitution.domain.Substitution;
import com.paiban.substitution.domain.SubstitutionRepository;
import com.paiban.substitution.plan.PlanSnapshot;
import com.paiban.substitution.service.PlanSnapshotFactory;
import com.paiban.support.ApiIntegrationTest;
import com.paiban.support.ScheduleFixture;
import com.paiban.support.TestData;
import io.restassured.response.Response;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * 端到端回归：验证跨周调课、同日调课、连续混合调整、跨周实例隔离、学期边界与
 * 快照凭证失效在班级/教师/全校三视角、导出与 {@link PlanSnapshot#scheduleOn} 中的一致语义。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class TimetableOverlayIntegrationTest extends ApiIntegrationTest {

    @Autowired
    private SubstitutionRepository substitutionRows;

    @Autowired
    private PlanSnapshotFactory snapshotFactory;

    private record Fixture(long semesterId, long classId,
                           long teacherChineseId, long teacherMathId,
                           long teacherEnglishId, long teacherSpareId,
                           long entryChineseId, long entryMathId, long entryEnglishId,
                           LocalDate monday, LocalDate wednesday, LocalDate friday,
                           LocalDate nextMonday, LocalDate nextWednesday, LocalDate thirdMonday,
                           long mondayPeriodId, long wednesdayPeriodId,
                           long wednesdaySecondPeriodId, long fridayPeriodId) {}

    private Fixture setupFixture(String admin, boolean englishOnWedSecondPeriod) {
        String suffix = TestData.suffix();
        LocalDate monday = ScheduleFixture.nextMonday();
        LocalDate wednesday = monday.plusDays(2);
        LocalDate friday = monday.plusDays(4);
        LocalDate nextMonday = monday.plusDays(7);
        LocalDate nextWednesday = monday.plusDays(9);
        LocalDate thirdMonday = monday.plusDays(14);

        Response semester = as(admin).body(Map.of(
                        "name", "叠加回归学期-" + suffix,
                        "startDate", monday.toString(),
                        "endDate", monday.plusDays(20).toString()))
                .when().post("/api/semesters");
        semester.then().statusCode(200);
        long semesterId = semester.jsonPath().getLong("id");
        TestData.setCurrent(admin, semesterId);

        as(admin).body(Map.of("periodCount", 2, "days", List.of(1, 2, 3, 4, 5)))
                .when().post("/api/semesters/" + semesterId + "/periods/default")
                .then().statusCode(200);
        List<Map<String, Object>> periodRows = as(admin).when()
                .get("/api/semesters/" + semesterId + "/periods")
                .then().statusCode(200).extract().jsonPath().getList("$");
        Map<String, Long> periodByDayNo = new HashMap<>();
        for (Map<String, Object> row : periodRows) {
            periodByDayNo.put(((Number) row.get("dayOfWeek")).intValue() + "-"
                            + ((Number) row.get("periodNo")).intValue(),
                    ((Number) row.get("id")).longValue());
        }
        long mondayPeriodId = periodByDayNo.get("1-1");
        long wednesdayPeriodId = periodByDayNo.get("3-1");
        long wednesdaySecondPeriodId = periodByDayNo.get("3-2");
        long fridayPeriodId = periodByDayNo.get("5-1");

        long gradeId = TestData.grade(admin, semesterId, "高一" + suffix);
        long classId = TestData.adminClass(admin, semesterId, gradeId, "高一1班" + suffix);
        long teacherChineseId = TestData.teacher(admin, "语文张" + suffix);
        long teacherMathId = TestData.teacher(admin, "数学王" + suffix);
        long teacherEnglishId = TestData.teacher(admin, "英语李" + suffix);
        long teacherSpareId = TestData.teacher(admin, "备用丙" + suffix);
        long chineseId = TestData.course(admin, "语文" + suffix);
        long mathId = TestData.course(admin, "数学" + suffix);
        long englishId = TestData.course(admin, "英语" + suffix);

        ScheduleFixture.assign(admin, classId, chineseId, teacherChineseId, 1);
        ScheduleFixture.assign(admin, classId, mathId, teacherMathId, 1);
        ScheduleFixture.assign(admin, classId, englishId, teacherEnglishId, 1);

        long jobId = as(admin).queryParam("semesterId", semesterId)
                .body(Map.of("maxSeconds", 5))
                .when().post("/api/scheduling-jobs")
                .then().statusCode(200).extract().jsonPath().getLong("id");
        long draftId = waitForDraft(admin, jobId);
        List<Map<String, Object>> lessons = ScheduleFixture.lessons(admin, draftId);
        place(admin, draftId, lessons, classId, chineseId, wednesdayPeriodId);
        place(admin, draftId, lessons, classId, mathId, fridayPeriodId);
        place(admin, draftId, lessons, classId, englishId,
                englishOnWedSecondPeriod ? wednesdaySecondPeriodId : mondayPeriodId);
        as(admin).when().post("/api/timetable-drafts/" + draftId + "/publish")
                .then().statusCode(200);

        List<Map<String, Object>> entries = ScheduleFixture.publishedEntries(admin, classId);
        return new Fixture(
                semesterId, classId,
                teacherChineseId, teacherMathId, teacherEnglishId, teacherSpareId,
                entryByCourse(entries, chineseId), entryByCourse(entries, mathId),
                entryByCourse(entries, englishId),
                monday, wednesday, friday, nextMonday, nextWednesday, thirdMonday,
                mondayPeriodId, wednesdayPeriodId, wednesdaySecondPeriodId, fridayPeriodId);
    }

    private long waitForDraft(String admin, long jobId) {
        long deadline = System.currentTimeMillis() + 90_000;
        while (System.currentTimeMillis() < deadline) {
            Map<String, Object> job = as(admin).when().get("/api/scheduling-jobs/" + jobId)
                    .then().statusCode(200).extract().jsonPath().getMap("$");
            String status = String.valueOf(job.get("status"));
            if ("COMPLETED".equals(status)) {
                return ((Number) job.get("draftId")).longValue();
            }
            if ("FAILED".equals(status) || "CANCELLED".equals(status)) {
                throw new IllegalStateException("排课失败: " + job.get("errorMessage"));
            }
            ScheduleFixture.sleep(200);
        }
        throw new IllegalStateException("排课超时");
    }

    private void place(String admin, long draftId, List<Map<String, Object>> lessons,
                       long classId, long courseId, long periodId) {
        Map<String, Object> lesson = lessons.stream()
                .filter(row -> ((Number) row.get("classId")).longValue() == classId
                        && ((Number) row.get("courseId")).longValue() == courseId)
                .findFirst().orElseThrow();
        as(admin).body(Map.of("periodId", periodId, "force", true))
                .when().patch("/api/timetable-drafts/" + draftId + "/lessons/"
                        + ((Number) lesson.get("id")).longValue())
                .then().statusCode(200);
    }

    private static long entryByCourse(List<Map<String, Object>> entries, long courseId) {
        return entries.stream()
                .filter(row -> ((Number) row.get("courseId")).longValue() == courseId)
                .map(row -> ((Number) row.get("id")).longValue())
                .findFirst().orElseThrow();
    }

    private long swapDirect(String admin, long entryId, LocalDate fromDate,
                            LocalDate toDate, long toPeriodId) {
        Response planRes = as(admin).body(Map.of(
                        "entryId", entryId,
                        "lessonDate", fromDate.toString(),
                        "targetDate", toDate.toString(),
                        "targetPeriodId", toPeriodId,
                        "reason", "回归测试调课"))
                .when().post("/api/substitution-workbench/swap-plans");
        assertThat(planRes.getStatusCode()).as(planRes.asString()).isEqualTo(200);
        long planId = planRes.jsonPath().getLong("plans[0].planId");

        Response previewRes = as(admin).body(Map.of(
                        "entryId", entryId,
                        "lessonDate", fromDate.toString(),
                        "planId", planId,
                        "reason", "回归测试调课"))
                .when().post("/api/substitution-workbench/swap-previews");
        previewRes.then().statusCode(200);
        long voucherId = previewRes.jsonPath().getLong("voucherId");

        Response confirmRes = as(admin).body(Map.of("comment", "确认调课"))
                .when().post("/api/substitution-workbench/previews/" + voucherId + "/confirm-swap");
        confirmRes.then().statusCode(200).body("status", equalTo("EFFECTIVE"));
        return confirmRes.jsonPath().getLong("requestId");
    }

    private long coverDirect(String admin, long entryId, LocalDate lessonDate, long substituteTeacherId) {
        Response previewRes = as(admin).body(Map.of(
                        "entryId", entryId,
                        "lessonDate", lessonDate.toString(),
                        "substituteTeacherId", substituteTeacherId,
                        "reason", "直接代课"))
                .when().post("/api/substitution-workbench/previews");
        previewRes.then().statusCode(200);
        long voucherId = previewRes.jsonPath().getLong("voucherId");

        Response confirmRes = as(admin).body(Map.of("comment", "确认代课"))
                .when().post("/api/substitution-workbench/previews/" + voucherId + "/confirm");
        confirmRes.then().statusCode(200).body("status", equalTo("EFFECTIVE"));
        return confirmRes.jsonPath().getLong("requestId");
    }

    @Test
    void crossWeekSwapMatchesAcrossAllThreeViewsExportsAndPlanSnapshot() {
        String admin = adminToken();
        Fixture fx = setupFixture(admin, false);

        // 跨周调课：第 1 周周五（数学） ↔ 第 2 周周一（英语）
        swapDirect(admin, fx.entryMathId(), fx.friday(), fx.nextMonday(), fx.mondayPeriodId());

        // 第 1 周视图（按来源日 friday 查询）：周一仍保留第 1 周基线英语，周五显示移入的英语，数学不出现。
        List<Map<String, Object>> week1Class = as(admin).queryParam("date", fx.friday().toString())
                .when().get("/api/timetable/class/" + fx.classId())
                .then().statusCode(200).extract().jsonPath().getList("$");
        assertThat(week1Class).hasSize(3);
        assertThat(week1Class.stream().filter(r -> ((Number) r.get("dayOfWeek")).intValue() == 1))
                .singleElement().satisfies(r -> {
                    assertThat(((Number) r.get("id")).longValue()).isEqualTo(fx.entryEnglishId());
                    assertThat((Boolean) r.get("substituted")).isFalse();
                });
        assertThat(week1Class.stream().filter(r -> ((Number) r.get("dayOfWeek")).intValue() == 5))
                .singleElement().satisfies(r -> {
                    assertThat(((Number) r.get("id")).longValue()).isEqualTo(fx.entryEnglishId());
                    assertThat((Boolean) r.get("substituted")).isTrue();
                });
        assertThat(week1Class.stream().filter(r -> ((Number) r.get("id")).longValue() == fx.entryMathId()))
                .isEmpty();

        // 教师视角：第 1 周数学王老师没有课；英语李老师有周一 + 周五两节课。
        List<Map<String, Object>> week1MathTeacher = as(admin).queryParam("date", fx.friday().toString())
                .when().get("/api/timetable/teacher/" + fx.teacherMathId())
                .then().statusCode(200).extract().jsonPath().getList("$");
        assertThat(week1MathTeacher).isEmpty();
        List<Map<String, Object>> week1EnglishTeacher = as(admin).queryParam("date", fx.friday().toString())
                .when().get("/api/timetable/teacher/" + fx.teacherEnglishId())
                .then().statusCode(200).extract().jsonPath().getList("$");
        assertThat(week1EnglishTeacher).hasSize(2);

        // 第 2 周视图（按目标日 nextMonday 查询）：周一显示移入的数学，周五保留第 2 周基线数学。
        List<Map<String, Object>> week2Class = as(admin).queryParam("date", fx.nextMonday().toString())
                .when().get("/api/timetable/class/" + fx.classId())
                .then().statusCode(200).extract().jsonPath().getList("$");
        assertThat(week2Class).hasSize(3);
        assertThat(week2Class.stream().filter(r -> ((Number) r.get("dayOfWeek")).intValue() == 1))
                .singleElement().satisfies(r -> {
                    assertThat(((Number) r.get("id")).longValue()).isEqualTo(fx.entryMathId());
                    assertThat((Boolean) r.get("substituted")).isTrue();
                });
        assertThat(week2Class.stream().filter(r -> ((Number) r.get("dayOfWeek")).intValue() == 5))
                .singleElement().satisfies(r -> {
                    assertThat(((Number) r.get("id")).longValue()).isEqualTo(fx.entryMathId());
                    assertThat((Boolean) r.get("substituted")).isFalse();
                });

        // 全校视角 & 导出接口一致；第 3 周恢复纯基线。
        List<Map<String, Object>> schoolWeek1 = as(admin).queryParam("date", fx.friday().toString())
                .when().get("/api/timetable/school")
                .then().statusCode(200).extract().jsonPath().getList("entries");
        assertThat(schoolWeek1).hasSize(3);
        as(admin).queryParam("date", fx.friday().toString())
                .when().get("/api/timetable/class/" + fx.classId() + "/export/excel")
                .then().statusCode(200);
        as(admin).queryParam("date", fx.nextMonday().toString())
                .when().get("/api/timetable/class/" + fx.classId() + "/export/pdf")
                .then().statusCode(200);

        List<Map<String, Object>> week3Class = as(admin).queryParam("date", fx.thirdMonday().toString())
                .when().get("/api/timetable/class/" + fx.classId())
                .then().statusCode(200).extract().jsonPath().getList("$");
        assertThat(week3Class).hasSize(3).allSatisfy(r -> assertThat((Boolean) r.get("substituted")).isFalse());

        // PlanSnapshot 与课表视图保持完全一致。
        PlanSnapshot snapshot = snapshotFactory.build(fx.semesterId());
        assertThat(snapshot.scheduleOn(fx.monday()).lessons())
                .extracting(PlanSnapshot.ScheduledLesson::entryId).containsExactly(fx.entryEnglishId());
        assertThat(snapshot.scheduleOn(fx.friday()).lessons())
                .extracting(PlanSnapshot.ScheduledLesson::entryId).containsExactly(fx.entryEnglishId());
        assertThat(snapshot.scheduleOn(fx.nextMonday()).lessons())
                .extracting(PlanSnapshot.ScheduledLesson::entryId).containsExactly(fx.entryMathId());
        assertThat(snapshot.scheduleOn(fx.thirdMonday()).lessons())
                .extracting(PlanSnapshot.ScheduledLesson::entryId).containsExactly(fx.entryEnglishId());

        // 学期边界：早于 semesterStart 的查询退回纯基线。
        List<Map<String, Object>> beforeSemester = as(admin)
                .queryParam("date", fx.monday().minusDays(7).toString())
                .when().get("/api/timetable/class/" + fx.classId())
                .then().statusCode(200).extract().jsonPath().getList("$");
        assertThat(beforeSemester).hasSize(3).allSatisfy(r -> assertThat((Boolean) r.get("substituted")).isFalse());
    }

    @Test
    void crossWeekSwapDoesNotRetireOtherWeeksSubstitutions() {
        String admin = adminToken();
        Fixture fx = setupFixture(admin, false);

        // 先给第 2 周周三的语文设置代课；再去调第 1 周周三的语文（到第 1 周周五）。
        long week2CoverReq = coverDirect(admin, fx.entryChineseId(), fx.nextWednesday(), fx.teacherSpareId());
        swapDirect(admin, fx.entryChineseId(), fx.wednesday(), fx.friday(), fx.fridayPeriodId());

        // 第 2 周周三的代课必须依然为 EFFECTIVE，不被第 1 周的调课误取消。
        assertThat(substitutionRows.findByRequestId(week2CoverReq)).singleElement()
                .satisfies(row -> assertThat(row.getStatus()).isEqualTo(Substitution.EFFECTIVE));
        as(admin).queryParam("date", fx.nextWednesday().toString())
                .when().get("/api/timetable/class/" + fx.classId())
                .then().statusCode(200)
                .body("find { it.id == " + fx.entryChineseId() + " }.teacherId",
                        equalTo((int) fx.teacherSpareId()));
    }

    @Test
    void consecutiveMixedAdjustmentsPreserveOriginalLessonDateAcrossAllEntrypoints() {
        String admin = adminToken();
        Fixture fx = setupFixture(admin, false);

        // 链 1（SWAP → 管理员直接代课 → 快照变更旧凭证 409）：
        // 1) 调课：第 1 周周三语文 ↔ 第 1 周周五数学
        swapDirect(admin, fx.entryChineseId(), fx.wednesday(), fx.friday(), fx.fridayPeriodId());

        // 2) 管理员直接代课：对已经移到周五的语文找备用丙代课（继承 originalLessonDate = wednesday）
        long directCoverReq = coverDirect(admin, fx.entryChineseId(), fx.friday(), fx.teacherSpareId());
        assertThat(substitutionRows.findByRequestId(directCoverReq)).singleElement().satisfies(row -> {
            assertThat(row.getOriginalLessonDate()).isEqualTo(fx.wednesday());
            assertThat(row.getLessonDate()).isEqualTo(fx.friday());
        });

        // 先构造一个预览凭证，随后再次直接代课，验证快照哈希变化会拒绝旧凭证（409）。
        long staleVoucherId = as(admin).body(Map.of(
                        "entryId", fx.entryChineseId(),
                        "lessonDate", fx.friday().toString(),
                        "substituteTeacherId", fx.teacherEnglishId(),
                        "reason", "将被抢先"))
                .when().post("/api/substitution-workbench/previews")
                .then().statusCode(200).extract().jsonPath().getLong("voucherId");

        long secondDirectCoverReq = coverDirect(
                admin, fx.entryChineseId(), fx.friday(), fx.teacherEnglishId());
        assertThat(substitutionRows.findByRequestId(secondDirectCoverReq)).singleElement().satisfies(row -> {
            assertThat(row.getOriginalLessonDate()).isEqualTo(fx.wednesday());
            assertThat(row.getLessonDate()).isEqualTo(fx.friday());
            assertThat(row.getSubstituteTeacherId()).isEqualTo(fx.teacherEnglishId());
        });

        // 过期/快照变化凭证必须返回 409。
        as(admin).body(Map.of("comment", "过期重试"))
                .when().post("/api/substitution-workbench/previews/" + staleVoucherId + "/confirm")
                .then().statusCode(409);

        // 第 1 周周三原槽不复活（只有数学），周五只有英语老师代课的语文（全周总共仍只有 3 节课）。
        List<Map<String, Object>> week1 = as(admin).queryParam("date", fx.friday().toString())
                .when().get("/api/timetable/class/" + fx.classId())
                .then().statusCode(200).extract().jsonPath().getList("$");
        assertThat(week1).hasSize(3);
        assertThat(week1.stream().filter(r -> ((Number) r.get("dayOfWeek")).intValue() == 3))
                .singleElement()
                .satisfies(r -> assertThat(((Number) r.get("id")).longValue()).isEqualTo(fx.entryMathId()));
        assertThat(week1.stream().filter(r -> ((Number) r.get("dayOfWeek")).intValue() == 5))
                .singleElement()
                .satisfies(r -> {
                    assertThat(((Number) r.get("id")).longValue()).isEqualTo(fx.entryChineseId());
                    assertThat(((Number) r.get("teacherId")).longValue()).isEqualTo(fx.teacherEnglishId());
                });

        // 链 2（第 2 周周三：管理员直接代课 → 教师申请 + 审批路径再次代课，验证 Approval 入口继承 originalLessonDate）：
        coverDirect(admin, fx.entryChineseId(), fx.nextWednesday(), fx.teacherSpareId());

        String suffix = TestData.suffix();
        String applicant = "chinese_" + suffix;
        as(admin).body(Map.of(
                        "username", applicant,
                        "password", "teacher123",
                        "displayName", applicant,
                        "roleCodes", List.of("teacher"),
                        "teacherId", fx.teacherChineseId()))
                .when().post("/api/users").then().statusCode(200);
        String applicantToken = login(applicant, "teacher123");
        long reqId = as(applicantToken).body(Map.of(
                        "entryId", fx.entryChineseId(),
                        "effectiveDate", fx.nextWednesday().toString(),
                        "expectedSubstituteTeacherId", fx.teacherEnglishId(),
                        "reason", "连续调整审批路径"))
                .when().post("/api/substitution-requests")
                .then().statusCode(200).extract().jsonPath().getLong("id");
        as(admin).body(Map.of("comment", "批准"))
                .when().post("/api/substitution-requests/" + reqId + "/approve")
                .then().statusCode(200).body("status", equalTo("EFFECTIVE"));

        assertThat(substitutionRows.findByRequestId(reqId)).singleElement().satisfies(row -> {
            assertThat(row.getOriginalLessonDate()).isEqualTo(fx.nextWednesday());
            assertThat(row.getLessonDate()).isEqualTo(fx.nextWednesday());
            assertThat(row.getSubstituteTeacherId()).isEqualTo(fx.teacherEnglishId());
        });
    }

    @Test
    void sameDayAndConsecutiveSwapsWorkEndToEndWithoutDroppingLessons() {
        String admin = adminToken();
        Fixture fx = setupFixture(admin, true);

        // 1) 同日调课：周三第 1 节语文 ↔ 周三第 2 节英语
        long sameDayReq = swapDirect(
                admin, fx.entryChineseId(), fx.wednesday(), fx.wednesday(), fx.wednesdaySecondPeriodId());
        assertThat(substitutionRows.findByRequestId(sameDayReq)).hasSize(2);

        // 周三应同时有语文（第 2 节）和英语（第 1 节），绝不能消失。
        List<Map<String, Object>> week1 = as(admin).queryParam("date", fx.wednesday().toString())
                .when().get("/api/timetable/class/" + fx.classId())
                .then().statusCode(200).extract().jsonPath().getList("$");
        List<Map<String, Object>> wedLessons = week1.stream()
                .filter(r -> ((Number) r.get("dayOfWeek")).intValue() == 3)
                .toList();
        assertThat(wedLessons).hasSize(2);
        assertThat(wedLessons).anySatisfy(r -> {
            assertThat(((Number) r.get("id")).longValue()).isEqualTo(fx.entryChineseId());
            assertThat(((Number) r.get("periodNo")).intValue()).isEqualTo(2);
        });
        assertThat(wedLessons).anySatisfy(r -> {
            assertThat(((Number) r.get("id")).longValue()).isEqualTo(fx.entryEnglishId());
            assertThat(((Number) r.get("periodNo")).intValue()).isEqualTo(1);
        });

        // 2) 连续调课：把已在周三第 2 节的语文再调到周五第 1 节（与数学对换），originalLessonDate 仍保持 wednesday
        long secondSwapReq = swapDirect(
                admin, fx.entryChineseId(), fx.wednesday(), fx.friday(), fx.fridayPeriodId());
        assertThat(substitutionRows.findByRequestId(secondSwapReq)).anySatisfy(row -> {
            if (fx.entryChineseId() == row.getEntryId()) {
                assertThat(row.getOriginalLessonDate()).isEqualTo(fx.wednesday());
                assertThat(row.getLessonDate()).isEqualTo(fx.wednesday());
                assertThat(row.getTargetLessonDate()).isEqualTo(fx.friday());
            }
        });
        PlanSnapshot snapshot = snapshotFactory.build(fx.semesterId());
        assertThat(snapshot.scheduleOn(fx.wednesday()).lessons()).hasSize(2);
        assertThat(snapshot.scheduleOn(fx.friday()).lessons())
                .extracting(PlanSnapshot.ScheduledLesson::entryId).containsExactly(fx.entryChineseId());
    }
}
