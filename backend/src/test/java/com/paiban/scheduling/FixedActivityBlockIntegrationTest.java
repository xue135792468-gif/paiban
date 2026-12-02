package com.paiban.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;

import com.paiban.identity.domain.PermissionRepository;
import com.paiban.identity.domain.Permissions;
import com.paiban.identity.domain.Role;
import com.paiban.identity.domain.RoleRepository;
import com.paiban.scheduling.domain.DraftLesson;
import com.paiban.scheduling.domain.DraftLessonRepository;
import com.paiban.scheduling.domain.TimetableDraft;
import com.paiban.scheduling.domain.TimetableDraftRepository;
import com.paiban.support.ApiIntegrationTest;
import com.paiban.support.ScheduleFixture;
import com.paiban.support.TestData;
import io.restassured.RestAssured;
import io.restassured.response.Response;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * 固定活动占位（FixedActivityBlock）契约测试：
 * - 参数校验（trim、30 字符上限、空白视作未设置、同组一致性）
 * - 草稿 blockedSlots 返回 activityLabel 且普通留空仍返回 null
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class FixedActivityBlockIntegrationTest extends ApiIntegrationTest {

    @Autowired private TimetableDraftRepository drafts;
    @Autowired private DraftLessonRepository lessons;
    @Autowired private RoleRepository roles;
    @Autowired private PermissionRepository permissions;

    @Test
    void trimsActivityLabelDropsBlankAndRejectsOver30CharsOrMismatchedGroupLabels() {
        Fixture f = fixture();

        // 1. Over 30 chars rejected without advancing version.
        long v0 = version(f);
        saveRaw(f, List.of(banConfig(List.of(
                entry(null, 1, 1, "too-long", "1234567890123456789012345678901")))))
                .then().statusCode(400);
        assertThat(version(f)).isEqualTo(v0);

        // 2. Mismatched activityLabel in the same groupKey rejected.
        saveRaw(f, List.of(banConfig(List.of(
                entry(null, 1, 1, "mismatch", "班会"),
                entry(null, 1, 2, "mismatch", "教研")))))
                .then().statusCode(400);
        assertThat(version(f)).isEqualTo(v0);

        // 3. Whitespace-only activityLabel is omitted, while valid label is trimmed and persisted.
        saveRaw(f, List.of(banConfig(List.of(
                entry(null, 1, 1, "labeled", "  全体教师会议  "),
                entry(f.classA(), 1, 2, "unlabeled", "   ")))))
                .then().statusCode(200);

        List<Map<String, Object>> savedEntries = as(f.token())
                .queryParam("semesterId", f.semesterId())
                .get("/api/constraints/state")
                .then().statusCode(200)
                .extract().jsonPath()
                .getList("configs.find { it.type == 'CLASS_UNAVAILABLE' }.entries");

        assertThat(savedEntries).hasSize(2);
        Map<?, ?> labeledParams = (Map<?, ?>) savedEntries.stream()
                .filter(row -> "labeled".equals(row.get("groupKey")))
                .findFirst().orElseThrow().get("params");
        assertThat(labeledParams.get("activityLabel")).isEqualTo("全体教师会议");

        Map<?, ?> unlabeledParams = (Map<?, ?>) savedEntries.stream()
                .filter(row -> "unlabeled".equals(row.get("groupKey")))
                .findFirst().orElseThrow().get("params");
        assertThat(unlabeledParams.containsKey("activityLabel")).isFalse();
    }

    @Test
    void draftBlockedSlotsExposeActivityLabelAndKeepUnlabeledSlotsNull() {
        Fixture f = fixture();
        saveRaw(f, List.of(banConfig(List.of(
                entry(null, 1, 1, "meeting", "全体教师会议"),
                entry(f.classA(), 1, 2, "plain", null)))))
                .then().statusCode(200);

        List<Map<String, Object>> blocked = as(f.token())
                .get("/api/timetable-drafts/" + f.draftId())
                .then().statusCode(200)
                .body("blockedSlots", hasSize(3))
                .extract().jsonPath().getList("blockedSlots");

        Map<String, Object> meetingSlot = blocked.stream()
                .filter(slot -> ((Number) slot.get("classId")).longValue() == f.classA()
                        && ((Number) slot.get("periodId")).longValue() == f.period1())
                .findFirst().orElseThrow();
        assertThat(meetingSlot.get("reason")).isEqualTo("全校规则");
        assertThat(meetingSlot.get("activityLabel")).isEqualTo("全体教师会议");

        Map<String, Object> plainSlot = blocked.stream()
                .filter(slot -> ((Number) slot.get("classId")).longValue() == f.classA()
                        && ((Number) slot.get("periodId")).longValue() == f.period2())
                .findFirst().orElseThrow();
        assertThat(plainSlot.get("reason")).isEqualTo("指定班级规则（本班）");
        assertThat(plainSlot.get("activityLabel")).isNull();

        // Class A also cannot receive a lesson at the fixed activity slot.
        as(f.token()).body(Map.of("periodId", f.period1(), "force", true))
                .patch("/api/timetable-drafts/" + f.draftId() + "/lessons/" + f.lessonId())
                .then().statusCode(200)
                .body("saved", equalTo(false))
                .body("conflicts[0].type", equalTo("CLASS_UNAVAILABLE"));
    }

    @Test
    void activityBlocksEndpointRespectsScopePermissionsAndPreservesExistingArrayContracts() {
        PublishedFixture pf = publishedFixtureWithActivities();

        // Unauthenticated is rejected.
        RestAssured.given().get("/api/timetable/activity-blocks").then().statusCode(401);

        // Admin sees all classBlocks and teacherBlocks.
        Response adminRes = as(pf.token()).get("/api/timetable/activity-blocks");
        adminRes.then().statusCode(200);
        List<Map<String, Object>> teacherBlocks = adminRes.jsonPath().getList("teacherBlocks");
        List<Map<String, Object>> classBlocks = adminRes.jsonPath().getList("classBlocks");

        assertThat(teacherBlocks).extracting(row -> row.get("activityLabel"))
                .containsExactlyInAnyOrder("全体教师会议", "大课间");
        assertThat(classBlocks.stream()
                .filter(row -> ((Number) row.get("classId")).longValue() == pf.classA())
                .map(row -> row.get("activityLabel"))
                .toList())
                .containsExactlyInAnyOrder("全体教师会议", "大课间", "一班班会");
        assertThat(classBlocks.stream()
                .filter(row -> ((Number) row.get("classId")).longValue() == pf.classB())
                .map(row -> row.get("activityLabel"))
                .toList())
                .containsExactlyInAnyOrder("全体教师会议", "大课间");
        assertThat(classBlocks.stream()
                .filter(row -> ((Number) row.get("classId")).longValue() == pf.classC())
                .map(row -> row.get("activityLabel"))
                .toList())
                .containsExactly("大课间");

        // Existing class/teacher array contracts stay pure lesson arrays (no virtual courses).
        List<Map<String, Object>> classEntries = as(pf.token())
                .get("/api/timetable/class/" + pf.classA())
                .then().statusCode(200).extract().jsonPath().getList("$");
        assertThat(classEntries).hasSize(1);
        assertThat(classEntries.get(0).get("courseName").toString()).startsWith("语文");

        List<Map<String, Object>> teacherEntries = as(pf.token())
                .get("/api/timetable/teacher/" + pf.teacherId())
                .then().statusCode(200).extract().jsonPath().getList("$");
        assertThat(teacherEntries).hasSize(1);

        // Built-in teacher role (has TIMETABLE_VIEW + TIMETABLE_VIEW_OWN) gets 200.
        Response teacherRes = as(pf.teacherToken()).get("/api/timetable/activity-blocks");
        teacherRes.then().statusCode(200);
        assertThat(teacherRes.jsonPath().getList("teacherBlocks", Map.class)).hasSize(2);
        assertThat(teacherRes.jsonPath().getList("classBlocks", Map.class)).hasSize(6);

        // Role with ONLY TIMETABLE_VIEW_OWN gets teacherBlocks and empty classBlocks.
        String ownRole = "own_only_" + TestData.suffix();
        Role own = new Role(ownRole, "仅看个人");
        own.setPermissions(java.util.Set.of(
                permissions.findByCode(Permissions.TIMETABLE_VIEW_OWN).orElseThrow()));
        roles.save(own);
        String ownUser = "own_u_" + TestData.suffix();
        as(pf.token()).body(Map.of(
                        "username", ownUser,
                        "password", "teacher123",
                        "displayName", ownUser,
                        "roleCodes", List.of(ownRole),
                        "teacherId", pf.teacherId()))
                .post("/api/users").then().statusCode(200);
        Response ownRes = as(login(ownUser, "teacher123")).get("/api/timetable/activity-blocks");
        ownRes.then().statusCode(200);
        assertThat(ownRes.jsonPath().getList("teacherBlocks", Map.class)).hasSize(2);
        assertThat(ownRes.jsonPath().getList("classBlocks", Map.class)).isEmpty();

        // Role without any timetable view permission gets 403.
        String noPermRole = "no_tt_" + TestData.suffix();
        Role noPerm = new Role(noPermRole, "无课表权限");
        noPerm.setPermissions(java.util.Set.of(
                permissions.findByCode(Permissions.FOUNDATION_VIEW).orElseThrow()));
        roles.save(noPerm);
        String noPermUser = "nott_u_" + TestData.suffix();
        as(pf.token()).body(Map.of(
                        "username", noPermUser,
                        "password", "teacher123",
                        "displayName", noPermUser,
                        "roleCodes", List.of(noPermRole)))
                .post("/api/users").then().statusCode(200);
        as(login(noPermUser, "teacher123")).get("/api/timetable/activity-blocks")
                .then().statusCode(403);
    }

    @Test
    void pdfAndExcelExportsRenderActivityLabelsAcrossScopesAndKeepUnlabeledBlank() throws Exception {
        PublishedFixture pf = publishedFixtureWithActivities();

        // 1. Class A Excel & PDF: includes whole-school, whole-school-minus-C, and class A's own label.
        String classAExcelText = readExcelText(as(pf.token())
                .get("/api/timetable/class/" + pf.classA() + "/export/excel")
                .then().statusCode(200).extract().asByteArray(), 0);
        assertThat(classAExcelText).contains("全体教师会议").contains("大课间").contains("一班班会");

        String classAPdfText = readPdfText(as(pf.token())
                .get("/api/timetable/class/" + pf.classA() + "/export/pdf")
                .then().statusCode(200).extract().asByteArray());
        assertThat(classAPdfText).contains("全体教师会议").contains("大课间").contains("一班班会");

        // 2. Class C Excel & PDF: excluded from 全体教师会议, does not see 一班班会, sees 大课间.
        String classCExcelText = readExcelText(as(pf.token())
                .get("/api/timetable/class/" + pf.classC() + "/export/excel")
                .then().statusCode(200).extract().asByteArray(), 0);
        assertThat(classCExcelText).contains("大课间")
                .doesNotContain("全体教师会议")
                .doesNotContain("一班班会");

        // 3. Class B Excel: unlabeled no-class slot at period 4 stays blank.
        byte[] classBExcel = as(pf.token())
                .get("/api/timetable/class/" + pf.classB() + "/export/excel")
                .then().statusCode(200).extract().asByteArray();
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(classBExcel))) {
            Sheet sheet = wb.getSheetAt(0);
            // Row index 3..7 = periods 1..5; period 4 is row index 6, Monday (day 1) is col 1.
            assertThat(sheet.getRow(6).getCell(1).getStringCellValue()).isEmpty();
        }

        // 4. Teacher Excel & PDF: includes whole-school labels, never class-scoped 一班班会.
        String teacherExcelText = readExcelText(as(pf.token())
                .get("/api/timetable/teacher/" + pf.teacherId() + "/export/excel")
                .then().statusCode(200).extract().asByteArray(), 0);
        assertThat(teacherExcelText).contains("全体教师会议").contains("大课间")
                .doesNotContain("一班班会");

        String teacherPdfText = readPdfText(as(pf.token())
                .get("/api/timetable/teacher/" + pf.teacherId() + "/export/pdf")
                .then().statusCode(200).extract().asByteArray());
        assertThat(teacherPdfText).contains("全体教师会议").contains("大课间")
                .doesNotContain("一班班会");

        // 5. School Excel & PDF: has sheets for all 3 classes with per-class blocks.
        byte[] schoolExcel = as(pf.token())
                .get("/api/timetable/school/export/excel")
                .then().statusCode(200).extract().asByteArray();
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(schoolExcel))) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(3);
            String allSheets = readAllExcelText(wb);
            assertThat(allSheets).contains("全体教师会议").contains("大课间").contains("一班班会");
        }
        String schoolPdfText = readPdfText(as(pf.token())
                .get("/api/timetable/school/export/pdf")
                .then().statusCode(200).extract().asByteArray());
        assertThat(schoolPdfText).contains("全体教师会议").contains("大课间").contains("一班班会");
    }

    @Test
    void gradeAndMultiClassActivityBlocksStayOutOfTeacherBlocksAndInactiveClassesDoNotTriggerWholeSchool() {
        String token = adminToken();
        String suffix = TestData.suffix();
        long semester = TestData.semesterStarting(token, ScheduleFixture.nextMonday());
        as(token).body(Map.of("morningCount", 4, "afternoonCount", 0, "eveningCount", 0,
                        "days", List.of(1)))
                .post("/api/semesters/" + semester + "/periods/default").then().statusCode(200);
        List<Map<String, Object>> slots = as(token).get("/api/semesters/" + semester + "/periods")
                .then().statusCode(200).extract().jsonPath().getList("$");
        long p4 = ((Number) slots.get(3).get("id")).longValue();

        long grade1 = TestData.grade(token, semester, "高一" + suffix);
        long grade2 = TestData.grade(token, semester, "高二" + suffix);
        long classA = TestData.adminClass(token, semester, grade1, "高一1班" + suffix);
        long classB = TestData.adminClass(token, semester, grade1, "高一2班" + suffix);
        long classC = TestData.adminClass(token, semester, grade2, "高二1班" + suffix);
        long teacher = TestData.teacher(token, "活动师" + suffix);
        long course = TestData.course(token, "语文" + suffix);
        long aid = as(token).body(Map.of(
                        "classId", classA, "teacherId", teacher,
                        "courseId", course, "weeklyLessons", 1))
                .post("/api/assignments").then().statusCode(200).extract().jsonPath().getLong("id");

        TimetableDraft draft = new TimetableDraft();
        draft.setSemesterId(semester);
        draft.setName("作用域草稿" + suffix);
        draft = drafts.save(draft);
        DraftLesson dl = new DraftLesson();
        dl.setDraftId(draft.getId());
        dl.setAssignmentId(aid);
        dl.setLessonIndex(1);
        dl.setAdminClassId(classA);
        dl.setTeacherId(teacher);
        dl.setCourseId(course);
        dl.setStudentCount(45);
        dl.setPeriodId(p4);
        lessons.save(dl);

        List<Map<String, Object>> all = new ArrayList<>();
        for (String type : List.of("TEACHER_CONFLICT", "CLASS_CONFLICT", "CLASS_GAP_MINIMIZED")) {
            all.add(Map.of("type", type, "params", Map.of(), "enabled", true,
                    "hard", true, "weight", 100));
        }
        all.add(banConfig(List.of(
                // (a) whole-school (classId == null) -> teacherBlocks + all classBlocks
                entry(null, 1, 1, "whole-all", "全校例会"),
                // (a) whole-school-minus-exception (3 classes minus classC, shared groupKey) -> teacherBlocks
                entry(classA, 1, 2, "whole-exc", "除三班活动"),
                entry(classB, 1, 2, "whole-exc", "除三班活动"),
                // (b) grade-scoped / multi-class with per-class groupKeys -> classBlocks ONLY
                entry(classA, 1, 3, "grade1-c" + classA, "高一班会"),
                entry(classB, 1, 3, "grade1-c" + classB, "高一班会"))));
        long ver = as(token).queryParam("semesterId", semester).get("/api/constraints/state")
                .then().statusCode(200).extract().jsonPath().getLong("version");
        as(token).queryParam("semesterId", semester).queryParam("baseVersion", ver)
                .body(Map.of("configs", all)).put("/api/constraints").then().statusCode(200);
        as(token).post("/api/timetable-drafts/" + draft.getId() + "/publish").then().statusCode(200);

        Response activeRes = as(token).get("/api/timetable/activity-blocks");
        activeRes.then().statusCode(200);
        assertThat(activeRes.jsonPath().getList("teacherBlocks.activityLabel", String.class))
                .containsExactlyInAnyOrder("全校例会", "除三班活动")
                .doesNotContain("高一班会");
        assertThat(activeRes.jsonPath().getList("classBlocks", Map.class).stream()
                .filter(b -> "高一班会".equals(b.get("activityLabel")))
                .map(b -> ((Number) b.get("classId")).longValue())
                .toList())
                .containsExactlyInAnyOrder(classA, classB);

        // Soft-delete classB so only classA remains active in "whole-exc":
        // activeTargetCount drops to 1 (< 2), so "除三班活动" must no longer count as whole-school.
        as(token).delete("/api/classes/" + classB).then().statusCode(200);
        Response afterDelete = as(token).get("/api/timetable/activity-blocks");
        afterDelete.then().statusCode(200);
        assertThat(afterDelete.jsonPath().getList("teacherBlocks.activityLabel", String.class))
                .containsExactly("全校例会");
    }

    private static String readExcelText(byte[] bytes, int sheetIndex) throws Exception {
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            return sheetText(wb.getSheetAt(sheetIndex));
        }
    }

    private static String readAllExcelText(Workbook wb) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < wb.getNumberOfSheets(); i++) {
            sb.append(sheetText(wb.getSheetAt(i))).append('\n');
        }
        return sb.toString();
    }

    private static String sheetText(Sheet sheet) {
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r <= sheet.getLastRowNum(); r++) {
            Row row = sheet.getRow(r);
            if (row == null) {
                continue;
            }
            for (int c = 0; c < row.getLastCellNum(); c++) {
                var cell = row.getCell(c);
                if (cell != null && cell.getCellType() == org.apache.poi.ss.usermodel.CellType.STRING) {
                    sb.append(cell.getStringCellValue()).append('\n');
                }
            }
        }
        return sb.toString();
    }

    private static String readPdfText(byte[] bytes) throws Exception {
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            return new PDFTextStripper().getText(doc);
        }
    }

    private PublishedFixture publishedFixtureWithActivities() {
        String token = adminToken();
        String suffix = TestData.suffix();
        long semester = TestData.semesterStarting(token, ScheduleFixture.nextMonday());
        as(token).body(Map.of("morningCount", 5, "afternoonCount", 0, "eveningCount", 0,
                        "days", List.of(1)))
                .post("/api/semesters/" + semester + "/periods/default").then().statusCode(200);
        List<Map<String, Object>> slots = as(token).get("/api/semesters/" + semester + "/periods")
                .then().statusCode(200).extract().jsonPath().getList("$");
        long p5 = ((Number) slots.get(4).get("id")).longValue();

        long grade = TestData.grade(token, semester, "发布级" + suffix);
        long classA = TestData.adminClass(token, semester, grade, "发布1班" + suffix);
        long classB = TestData.adminClass(token, semester, grade, "发布2班" + suffix);
        long classC = TestData.adminClass(token, semester, grade, "发布3班" + suffix);
        long teacher = TestData.teacher(token, "发布师甲" + suffix);
        long teacherB = TestData.teacher(token, "发布师乙" + suffix);
        long teacherC = TestData.teacher(token, "发布师丙" + suffix);
        long course = TestData.course(token, "语文" + suffix);

        TimetableDraft draft = new TimetableDraft();
        draft.setSemesterId(semester);
        draft.setName("活动发布草稿" + suffix);
        draft = drafts.save(draft);

        List<Long> classList = List.of(classA, classB, classC);
        List<Long> teacherList = List.of(teacher, teacherB, teacherC);
        for (int i = 0; i < classList.size(); i++) {
            long cid = classList.get(i);
            long tid = teacherList.get(i);
            long aid = as(token).body(Map.of(
                            "classId", cid, "teacherId", tid,
                            "courseId", course, "weeklyLessons", 1))
                    .post("/api/assignments").then().statusCode(200).extract().jsonPath().getLong("id");
            DraftLesson dl = new DraftLesson();
            dl.setDraftId(draft.getId());
            dl.setAssignmentId(aid);
            dl.setLessonIndex(1);
            dl.setAdminClassId(cid);
            dl.setTeacherId(tid);
            dl.setCourseId(course);
            dl.setStudentCount(45);
            dl.setPeriodId(p5);
            lessons.save(dl);
        }

        // Save fixed activity blocks + plain no-class before publishing (period 5 is free of bans).
        List<Map<String, Object>> all = new ArrayList<>();
        for (String type : List.of("TEACHER_CONFLICT", "CLASS_CONFLICT", "CLASS_GAP_MINIMIZED")) {
            all.add(Map.of("type", type, "params", Map.of(), "enabled", true,
                    "hard", true, "weight", 100));
        }
        all.add(banConfig(List.of(
                entry(classA, 1, 1, "school-exc", "全体教师会议"),
                entry(classB, 1, 1, "school-exc", "全体教师会议"),
                entry(null, 1, 2, "school-all", "大课间"),
                entry(classA, 1, 3, "class-a", "一班班会"),
                entry(classB, 1, 4, "plain-b", null))));
        long ver = as(token).queryParam("semesterId", semester).get("/api/constraints/state")
                .then().statusCode(200).extract().jsonPath().getLong("version");
        as(token).queryParam("semesterId", semester).queryParam("baseVersion", ver)
                .body(Map.of("configs", all)).put("/api/constraints").then().statusCode(200);

        as(token).post("/api/timetable-drafts/" + draft.getId() + "/publish")
                .then().statusCode(200);

        String username = "act_t_" + suffix;
        as(token).body(Map.of(
                        "username", username,
                        "password", "teacher123",
                        "displayName", username,
                        "roleCodes", List.of("teacher"),
                        "teacherId", teacher))
                .post("/api/users").then().statusCode(200);
        String teacherToken = login(username, "teacher123");

        return new PublishedFixture(token, teacherToken, semester, classA, classB, classC, teacher);
    }

    private record PublishedFixture(String token, String teacherToken, long semesterId,
                                    long classA, long classB, long classC, long teacherId) {}

    private Response saveRaw(Fixture f, List<Map<String, Object>> extraConfigs) {
        List<Map<String, Object>> all = new ArrayList<>();
        for (String type : List.of("TEACHER_CONFLICT", "CLASS_CONFLICT", "CLASS_GAP_MINIMIZED")) {
            all.add(Map.of("type", type, "params", Map.of(), "enabled", true,
                    "hard", true, "weight", 100));
        }
        all.addAll(extraConfigs);
        return as(f.token())
                .queryParam("semesterId", f.semesterId())
                .queryParam("baseVersion", version(f))
                .body(Map.of("configs", all))
                .put("/api/constraints");
    }

    private long version(Fixture f) {
        return as(f.token()).queryParam("semesterId", f.semesterId())
                .get("/api/constraints/state")
                .then().statusCode(200).extract().jsonPath().getLong("version");
    }

    private Map<String, Object> banConfig(List<Map<String, Object>> entries) {
        return new LinkedHashMap<>(Map.of(
                "type", "CLASS_UNAVAILABLE", "params", Map.of(),
                "enabled", true, "hard", true, "weight", 100, "entries", entries));
    }

    private Map<String, Object> entry(
            Long classId, int dayOfWeek, int periodNo, String groupKey, String activityLabel) {
        Map<String, Object> params = new LinkedHashMap<>();
        if (classId != null) {
            params.put("classId", classId);
        }
        params.put("dayOfWeek", dayOfWeek);
        params.put("periodNo", periodNo);
        if (activityLabel != null) {
            params.put("activityLabel", activityLabel);
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("params", params);
        entry.put("enabled", true);
        entry.put("hard", true);
        entry.put("groupKey", groupKey);
        return entry;
    }

    private Fixture fixture() {
        String token = adminToken();
        String suffix = TestData.suffix();
        long semester = TestData.semesterStarting(token, ScheduleFixture.nextMonday());
        as(token).body(Map.of("morningCount", 3, "afternoonCount", 0, "eveningCount", 0,
                        "days", List.of(1)))
                .post("/api/semesters/" + semester + "/periods/default").then().statusCode(200);
        List<Map<String, Object>> slots = as(token).get("/api/semesters/" + semester + "/periods")
                .then().statusCode(200).extract().jsonPath().getList("$");
        long p1 = ((Number) slots.get(0).get("id")).longValue();
        long p2 = ((Number) slots.get(1).get("id")).longValue();
        long p3 = ((Number) slots.get(2).get("id")).longValue();
        long grade = TestData.grade(token, semester, "活动级" + suffix);
        long classA = TestData.adminClass(token, semester, grade, "活动1班" + suffix);
        long classB = TestData.adminClass(token, semester, grade, "活动2班" + suffix);
        long teacher = TestData.teacher(token, "活动师" + suffix);
        long course = TestData.course(token, "活动课" + suffix);
        long assignment = as(token).body(Map.of(
                        "classId", classA, "teacherId", teacher,
                        "courseId", course, "weeklyLessons", 1))
                .post("/api/assignments").then().statusCode(200).extract().jsonPath().getLong("id");
        TimetableDraft draft = new TimetableDraft();
        draft.setSemesterId(semester);
        draft.setName("活动草稿" + suffix);
        draft = drafts.save(draft);
        DraftLesson lesson = new DraftLesson();
        lesson.setDraftId(draft.getId());
        lesson.setAssignmentId(assignment);
        lesson.setAdminClassId(classA);
        lesson.setTeacherId(teacher);
        lesson.setCourseId(course);
        lesson.setStudentCount(40);
        lesson.setPeriodId(p3);
        lesson = lessons.save(lesson);
        return new Fixture(token, semester, classA, classB, draft.getId(), lesson.getId(), p1, p2);
    }

    private record Fixture(String token, long semesterId, long classA, long classB,
                           long draftId, long lessonId, long period1, long period2) {}
}
