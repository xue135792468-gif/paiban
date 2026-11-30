package com.paiban.scheduling.eval;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.paiban.scheduling.web.ConstraintProposalDtos.ProposalEntryDto;
import com.paiban.support.TestData;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Seeds the synthetic school fixture for the golden constraint evaluation suite
 * through the public REST API.
 *
 * <p>Matches {@code natural-language-constraint-corpus.md} and ADR-0039:
 * Mon–Fri, 10 periods/day (P1–P4 morning 08:00–11:30, P5–P8 afternoon 14:00–17:30,
 * P9–P10 evening 19:00–20:40), homonyms ({@code 张伟甲}/{@code 张伟乙}), subject group
 * ({@code 语文教研组}), course group ({@code 音体美}), auto-synced homeroom group
 * ({@code 班主任}), grades ({@code 七年级}/{@code 九年级}), and 4 admin classes.
 */
public final class GoldenSchoolFixture {

    public final String token;
    public final long semesterId;

    public final long teacherWang;
    public final long teacherLi;
    public final long teacherZhang1;
    public final long teacherZhang2;
    public final long teacherChinese1;
    public final long teacherChinese2;

    public final long courseChinese;
    public final long courseMath;
    public final long courseEnglish;
    public final long courseSport;
    public final long courseChemistry;
    public final long courseMusic;
    public final long courseArt;

    public final long grade7;
    public final long grade9;

    public final long class71;
    public final long class72;
    public final long class91;
    public final long class92;

    public final long chineseGroupId;
    public final long artSportGroupId;
    public final long homeroomGroupId;
    public final long morningTimeGroupId;
    public final long afternoonTimeGroupId;

    private Long homeroomCourseId;

    private GoldenSchoolFixture(String token) {
        this.token = token;
        this.semesterId = TestData.semester(token);
        as(token).body(Map.of("morningCount", 4, "afternoonCount", 4, "eveningCount", 2))
                .when().post("/api/semesters/" + semesterId + "/periods/default")
                .then().statusCode(200);

        this.teacherWang = createTeacher("王明", "T001", "数学");
        this.teacherLi = createTeacher("李华", "T002", "英语");
        this.teacherZhang1 = createTeacher("张伟甲", "T003", "物理");
        this.teacherZhang2 = createTeacher("张伟乙", "T004", "化学");
        this.teacherChinese1 = createTeacher("周语文", "T005", "语文");
        this.teacherChinese2 = createTeacher("陈语文", "T006", "语文");

        this.courseChinese = createCourse("语文", "语文");
        this.courseMath = createCourse("数学", "数学");
        this.courseEnglish = createCourse("英语", "英语");
        this.courseSport = createCourse("体育", "体育");
        this.courseChemistry = createCourse("化学", "化学");
        this.courseMusic = createCourse("音乐", "音乐");
        this.courseArt = createCourse("美术", "美术");

        this.grade7 = TestData.grade(token, semesterId, "七年级");
        this.grade9 = TestData.grade(token, semesterId, "九年级");

        this.class71 = createClass("七年级1班", grade7, teacherWang);
        this.class72 = createClass("七年级2班", grade7, null);
        this.class91 = createClass("九年级1班", grade9, teacherLi);
        this.class92 = createClass("九年级2班", grade9, null);

        // Seed active teaching matrix assignments (note: 班会 is NOT active initially)
        assign(class71, courseChinese, teacherChinese1, 5);
        assign(class71, courseMath, teacherWang, 5);
        assign(class71, courseEnglish, teacherLi, 5);
        assign(class91, courseChinese, teacherChinese2, 5);
        assign(class91, courseMath, teacherWang, 5);
        assign(class91, courseChemistry, teacherZhang2, 3);
        assign(class92, courseMath, teacherWang, 5);

        this.chineseGroupId = createGroup("TEACHER", "语文教研组",
                List.of(Map.of("teacherId", teacherChinese1), Map.of("teacherId", teacherChinese2)));
        this.artSportGroupId = createGroup("COURSE", "音体美",
                List.of(Map.of("courseId", courseMusic), Map.of("courseId", courseSport),
                        Map.of("courseId", courseArt)));

        this.homeroomGroupId = findGroupId("TEACHER", "班主任");
        this.morningTimeGroupId = findGroupId("TIME", "上午");
        this.afternoonTimeGroupId = findGroupId("TIME", "下午");
    }

    public static GoldenSchoolFixture create(String adminToken) {
        return new GoldenSchoolFixture(adminToken);
    }

    /** Creates the {@code 班会} course and an assignment so C23a sees it in {@code activeCourseNames}. */
    public long activateHomeroomCourse() {
        if (homeroomCourseId == null) {
            homeroomCourseId = createCourse("班会", "德育");
            assign(class71, homeroomCourseId, teacherWang, 1);
            assign(class91, homeroomCourseId, teacherLi, 1);
        }
        return homeroomCourseId;
    }

    public long createAdminTeacherGroup() {
        return createGroup("TEACHER", "行政",
                List.of(Map.of("teacherId", teacherWang), Map.of("teacherId", teacherLi)));
    }

    public void saveWholeSchoolMeeting(int dayOfWeek, int periodNo, String label) {
        saveConstraintEntries("CLASS_UNAVAILABLE", true, List.of(Map.of("params", Map.of(
                "dayOfWeek", dayOfWeek,
                "periodNo", periodNo,
                "activityLabel", label))));
    }

    public void saveResolvedEntries(String type, boolean hard, List<ProposalEntryDto> entries) {
        List<Map<String, Object>> serialized = entries.stream()
                .map(entry -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("params", entry.params());
                    if (entry.groupKey() != null) {
                        item.put("groupKey", entry.groupKey());
                    }
                    item.put("enabled", entry.enabled());
                    item.put("hard", hard);
                    return item;
                })
                .toList();
        saveConstraintEntries(type, hard, serialized);
    }

    @SuppressWarnings("unchecked")
    private void saveConstraintEntries(String type, boolean hard, List<Map<String, Object>> newEntries) {
        Response current = as(token).queryParam("semesterId", semesterId)
                .when().get("/api/constraints/state");
        current.then().statusCode(200);
        long baseVersion = current.jsonPath().getLong("version");
        List<Map<String, Object>> existingConfigs = current.jsonPath().getList("configs");
        List<Map<String, Object>> configs = new java.util.ArrayList<>();
        boolean merged = false;
        if (existingConfigs != null) {
            for (Map<String, Object> cfg : existingConfigs) {
                Map<String, Object> copy = new LinkedHashMap<>(cfg);
                if (type.equals(copy.get("type"))) {
                    List<Map<String, Object>> combined = new java.util.ArrayList<>();
                    Object prevEntries = copy.get("entries");
                    if (prevEntries instanceof List<?> list) {
                        for (Object o : list) {
                            combined.add((Map<String, Object>) o);
                        }
                    }
                    combined.addAll(newEntries);
                    copy.put("entries", combined);
                    copy.put("enabled", true);
                    merged = true;
                }
                configs.add(copy);
            }
        }
        if (!merged) {
            configs.add(Map.of(
                    "type", type,
                    "weight", 100,
                    "hard", hard,
                    "enabled", true,
                    "entries", newEntries));
        }
        as(token).queryParam("semesterId", semesterId)
                .queryParam("baseVersion", baseVersion)
                .body(Map.of("configs", configs, "decisions", List.of()))
                .when().put("/api/constraints")
                .then().statusCode(200);
    }

    public Response generate(String clientRunId, String text) {
        return as(token).queryParam("semesterId", semesterId)
                .body(Map.of("clientRunId", clientRunId, "text", text))
                .when().post("/api/constraint-proposals");
    }

    public Response resolve(long runId, Map<String, Object> body) {
        return as(token).body(body)
                .when().post("/api/constraint-proposals/" + runId + "/resolve");
    }

    public Response detail(long runId) {
        return as(token).when().get("/api/constraint-proposals/" + runId);
    }

    private long createTeacher(String name, String employeeNo, String subject) {
        Response res = as(token)
                .body(Map.of("name", name, "employeeNo", employeeNo, "subject", subject))
                .when().post("/api/teachers");
        res.then().statusCode(200);
        return res.jsonPath().getLong("id");
    }

    private long createCourse(String name, String subject) {
        Response res = as(token)
                .body(Map.of("name", name, "subject", subject, "allowConsecutive", false))
                .when().post("/api/courses");
        res.then().statusCode(200);
        return res.jsonPath().getLong("id");
    }

    private long createClass(String name, long gradeId, Long headTeacherId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("gradeId", gradeId);
        body.put("name", name);
        body.put("studentCount", 45);
        if (headTeacherId != null) {
            body.put("headTeacherId", headTeacherId);
        }
        Response res = as(token).queryParam("semesterId", semesterId)
                .body(body)
                .when().post("/api/classes");
        res.then().statusCode(200);
        return res.jsonPath().getLong("id");
    }

    private void assign(long classId, long courseId, long teacherId, int weeklyLessons) {
        as(token).queryParam("semesterId", semesterId)
                .body(Map.of(
                        "classId", classId,
                        "courseId", courseId,
                        "teacherId", teacherId,
                        "weeklyLessons", weeklyLessons))
                .when().post("/api/assignments")
                .then().statusCode(200);
    }

    private long createGroup(String type, String name, List<Map<String, Object>> members) {
        Response res = as(token)
                .body(Map.of("type", type, "name", name, "members", members))
                .when().post("/api/rule-groups");
        res.then().statusCode(200);
        return res.jsonPath().getLong("id");
    }

    private long findGroupId(String type, String name) {
        RequestSpecification req = as(token).queryParam("type", type);
        if ("TIME".equals(type)) {
            req = req.queryParam("semesterId", semesterId);
        }
        Response res = req.when().get("/api/rule-groups");
        res.then().statusCode(200);
        List<Map<String, Object>> rows = res.jsonPath().getList("$");
        Long found = rows.stream()
                .filter(row -> name.equals(row.get("name")))
                .map(row -> ((Number) row.get("id")).longValue())
                .findFirst()
                .orElse(null);
        assertThat(found).as("Expected rule group %s (%s)", name, type).isNotNull();
        return found;
    }

    private RequestSpecification as(String authToken) {
        return given().contentType(ContentType.JSON)
                .header("Authorization", "Bearer " + authToken);
    }
}
