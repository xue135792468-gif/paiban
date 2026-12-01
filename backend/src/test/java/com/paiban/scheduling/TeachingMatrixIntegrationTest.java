package com.paiban.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;

import com.paiban.support.ApiIntegrationTest;
import com.paiban.support.ExcelFixtures;
import com.paiban.support.TestData;
import io.restassured.response.Response;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class TeachingMatrixIntegrationTest extends ApiIntegrationTest {

    private static final String ROOT = "/api/assignments/matrix";
    private static final String HOURS = """
            {"weeklyHours":{"道德与法治":3,"体育":2},"saveAsDefaults":true}
            """;

    @Autowired private JdbcTemplate jdbc;

    @Test
    void previewsReadOnlyThenImportsExportsAndMergesOnlyNamedAssignments() throws IOException {
        String token = adminToken();
        long semester = TestData.semester(token);
        long grade = TestData.grade(token, semester, "八年级");
        byte[] original = ExcelFixtures.workbook(List.of("学校八年级任课表"), List.of(
                List.of(" 班 级 ", "人数", "班主任", "道德与法\n治", "体育"),
                List.of("1", "42", "张老师", "张老师", "李老师"),
                List.of("2", "39", "李老师", "", "李老师")));
        upload(token, "preview", semester, grade, original, null).then().statusCode(200)
                .body("courses.find { it.name == '道德与法治' }.missingHours", equalTo(true))
                .body("summary.classes.created", equalTo(2))
                .body("summary.teachers.created", equalTo(2));
        upload(token, "preview", semester, grade, original, HOURS).then().statusCode(200)
                .body("warnings[0].requested", equalTo(5))
                .body("rows[0].assignments[0].weeklyLessons", equalTo(3));
        assertEmptyBusinessTables();
        assertThat(count("audit_log")).isZero();

        commitAfterPreview(token, semester, grade, original, HOURS).then().statusCode(200)
                .body("summary.assignments.created", equalTo(3));
        as(token).queryParam("semesterId", semester).when().get("/api/classes")
                .then().statusCode(200)
                .body("find { it.name == '八年级（1）班' }.studentCount", equalTo(42))
                .body("find { it.name == '八年级（1）班' }.headTeacherName", equalTo("张老师"));
        as(token).queryParam("type", "TEACHER").when().get("/api/rule-groups")
                .then().statusCode(200)
                .body("find { it.name == '班主任' }.members.name", hasSize(2))
                .body("find { it.name == '八年级班主任' }.members.name", hasItem("张老师"));

        byte[] template = download(token, semester, grade, "template");
        try (var workbook = WorkbookFactory.create(new ByteArrayInputStream(template))) {
            assertThat(workbook.getNumberOfSheets()).isEqualTo(2);
            assertThat(workbook.getSheetAt(0).getSheetName()).isEqualTo("各科课时统计");
            assertThat(workbook.getSheetAt(1).getSheetName()).isEqualTo("各班级教师任课表");
            var sheet = workbook.getSheetAt(1);
            assertThat(sheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("班级");
            assertThat(sheet.getRow(1).getCell(0).getStringCellValue()).isEqualTo("八年级（1）班");
            assertThat(sheet.getRow(1).getCell(2).getStringCellValue()).isEqualTo("张老师");
            assertThat(sheet.getRow(1).getCell(3)).isNull();
        }

        byte[] partial = ExcelFixtures.workbook(List.of("班级", "人数", "班主任", "道德与法治"),
                List.of(List.of("01", "46", "李老师", "李老师"), List.of("2", "", "", "")));
        commitAfterPreview(token, semester, grade, partial,
                "{\"weeklyHours\":{\"道德与法治\":4}}").then().statusCode(200)
                .body("rows[0].assignments[0].action", equalTo("UPDATE_TEACHER"))
                .body("summary.assignments.updated", equalTo(1));
        assertThat(count("assignment")).isEqualTo(3);
        as(token).when().get("/api/courses").then().statusCode(200)
                .body("find { it.name == '道德与法治' }.weeklyHours", equalTo(3));

        byte[] exported = download(token, semester, grade, "export");
        upload(token, "preview", semester, grade, exported, null).then().statusCode(200)
                .body("errors", hasSize(0))
                .body("rows.action", everyItem(equalTo("UNCHANGED")))
                .body("summary.assignments.unchanged", equalTo(3));
        commitAfterPreview(token, semester, grade, exported, null).then().statusCode(200)
                .body("summary.assignments.updated", equalTo(0));
        as(token).queryParam("semesterId", semester).when().get("/api/assignments").then().statusCode(200)
                .body("find { it.courseName == '道德与法治' }.weeklyLessons", equalTo(4));
    }

    @Test
    void invalidRowsRejectTheWholeBatchAndAreAudited() throws IOException {
        String token = adminToken();
        long semester = TestData.semester(token);
        long grade = TestData.grade(token, semester, "八年级");
        TestData.teacher(token, "重名");
        TestData.teacher(token, "重名");
        byte[] invalid = ExcelFixtures.workbook(List.of("班级", "人数", "班主任", "体育"),
                List.of(List.of("1", "40", "有效教师", "有效教师"),
                        List.of("2", "-1", "重名", "重名"),
                        List.of("01", "", "", "")));
        upload(token, "preview", semester, grade, invalid, "{\"weeklyHours\":{\"体育\":2}}")
                .then().statusCode(200)
                .body("errors.row", hasItem(3))
                .body("errors.row", hasItem(4))
                .body("errors.message", hasItem(containsString("同名教师")))
                .body("errors.message", hasItem(containsString("正整数")))
                .body("errors.message", hasItem(containsString("班级重复")));
        upload(token, "commit", semester, grade, invalid, "{\"weeklyHours\":{\"体育\":2}}")
                .then().statusCode(400);
        assertThat(count("teacher")).isEqualTo(2);
        assertThat(count("course")).isZero();
        assertThat(count("admin_class")).isZero();
        assertThat(count("assignment")).isZero();
        assertThat(jdbc.queryForObject("select count(*) from audit_log where entity_type = 'teaching-matrix'"
                + " and success_rows = 0 and failed_rows > 0", Integer.class)).isOne();

        long anotherSemester = TestData.semester(token);
        upload(token, "commit", anotherSemester, grade, invalid, null)
                .then().statusCode(400).body("errors[0].field", equalTo("年级"));
        upload(null, "preview", semester, grade, invalid, null).then().statusCode(401);
        long teacherId = TestData.teacher(token, "只有查看权限");
        as(token).body(Map.of("username", "matrix_reader", "displayName", "任课教师",
                        "password", "testpassword123", "roleCodes", List.of("teacher"), "teacherId", teacherId))
                .when().post("/api/users").then().statusCode(200);
        String reader = login("matrix_reader", "testpassword123");
        upload(reader, "preview", semester, grade, invalid, null).then().statusCode(403);
        upload(reader, "commit", semester, grade, invalid, null).then().statusCode(403);
    }

    @Test
    void rejectsMissingHoursAndRecycleConflictsWhileLeavingExistingDataAlone() throws IOException {
        String token = adminToken();
        long semester = TestData.semester(token);
        long grade = TestData.grade(token, semester, "八年级");
        byte[] file = ExcelFixtures.workbook(List.of("班级", "体育"), List.of(List.of("1", "金老师")));
        upload(token, "commit", semester, grade, file, null).then().statusCode(400)
                .body("courses[0].missingHours", equalTo(true));
        assertEmptyBusinessTables();

        commitAfterPreview(token, semester, grade, file, "{\"weeklyHours\":{\"体育\":2}}")
                .then().statusCode(200);
        int id = as(token).queryParam("semesterId", semester).when().get("/api/assignments")
                .then().statusCode(200).extract().path("[0].id");
        as(token).when().delete("/api/assignments/" + id).then().statusCode(200);
        upload(token, "preview", semester, grade, file, null).then().statusCode(200)
                .body("errors[0].row", equalTo(2))
                .body("errors[0].message", containsString("最近删除"));
        upload(token, "commit", semester, grade, file, null).then().statusCode(400);
        assertThat(count("assignment")).isOne();
    }

    @Test
    void missingTeachingClassIsReportedBeforeWriting() throws IOException {
        String token = adminToken();
        long semester = TestData.semester(token);
        long grade = TestData.grade(token, semester, "八年级");
        long broken = TestData.adminClass(token, semester, grade, "八（2）");
        jdbc.update("delete from teaching_class where admin_class_id = ?", broken);
        byte[] file = ExcelFixtures.workbook(List.of("班级", "班主任", "体育"),
                List.of(List.of("1", "金老师", "金老师"), List.of("2", "高老师", "高老师")));
        String options = "{\"weeklyHours\":{\"体育\":2}}";
        upload(token, "preview", semester, grade, file, options).then().statusCode(200)
                .body("errors[0].row", equalTo(3))
                .body("errors[0].field", equalTo("班级"))
                .body("errors[0].message", containsString("缺少对应的教学班"));
        upload(token, "commit", semester, grade, file, options)
                .then().statusCode(400).body("errors[0].row", equalTo(3));
        assertThat(count("teacher")).isZero();
        assertThat(count("course")).isZero();
        assertThat(count("admin_class")).isOne();
        assertThat(count("assignment")).isZero();
        assertThat(count("rule_group_member")).isZero();
    }

    @Test
    void newPlanRequiresConfirmationWhenTheHeadTeacherChangesAfterPreview() throws IOException {
        String token = adminToken();
        long semester = TestData.semester(token);
        long grade = TestData.grade(token, semester, "八年级");
        long teacher = TestData.teacher(token, "原姓名");
        long classId = classWithHeadTeacher(token, semester, grade, teacher);
        byte[] exported = download(token, semester, grade, "export");

        String previewKey = upload(token, "preview", semester, grade, exported, null).then().statusCode(200)
                .body("summary.teachers.created", equalTo(0))
                .body("rows[0].action", equalTo("UNCHANGED"))
                .extract().path("previewKey");
        assertThat(previewKey).isNotBlank();
        upload(token, "commit", semester, grade, exported, null).then().statusCode(409);
        as(token).body(Map.of("name", "修改后的姓名"))
                .when().put("/api/teachers/" + teacher).then().statusCode(200);

        upload(token, "commit", semester, grade, exported, null, previewKey).then().statusCode(409)
                .body("message", containsString("重新预演"));
        assertThat(count("teacher")).isOne();
        assertThat(jdbc.queryForObject("select head_teacher_id from admin_class where id = ?", Long.class, classId))
                .isEqualTo(teacher);
        commitAfterPreview(token, semester, grade, exported, null).then().statusCode(200)
                .body("summary.teachers.created", equalTo(1));
    }

    @Test
    void exportingAndReimportingDoesNotRecreateADeletedHeadTeacher() throws IOException {
        String token = adminToken();
        long semester = TestData.semester(token);
        long grade = TestData.grade(token, semester, "八年级");
        long teacher = TestData.teacher(token, "回收站班主任");
        long classId = classWithHeadTeacher(token, semester, grade, teacher);
        as(token).when().delete("/api/teachers/" + teacher).then().statusCode(200);

        byte[] exported = download(token, semester, grade, "export");
        try (var workbook = WorkbookFactory.create(new ByteArrayInputStream(exported))) {
            assertThat(workbook.getSheetAt(1).getRow(1).getCell(2)).isNull();
        }
        commitAfterPreview(token, semester, grade, exported, null).then().statusCode(200)
                .body("rows[0].action", equalTo("UNCHANGED"))
                .body("summary.teachers.created", equalTo(0));
        assertThat(count("teacher")).isOne();
        assertThat(jdbc.queryForObject("select head_teacher_id from admin_class where id = ?", Long.class, classId))
                .isEqualTo(teacher);
    }

    @Test
    void numericClassIsMatchedInsideTheSelectedGrade() throws IOException {
        String token = adminToken();
        long semester = TestData.semester(token);
        long other = TestData.grade(token, semester, "七年级");
        long grade = TestData.grade(token, semester, "八年级");
        TestData.adminClass(token, semester, other, "1");
        TestData.adminClass(token, semester, grade, "八（1）");
        byte[] file = ExcelFixtures.workbook(List.of("班级", "人数"), List.of(List.of("1", "39")));

        commitAfterPreview(token, semester, grade, file, null).then().statusCode(200)
                .body("rows[0].className", equalTo("八（1）"))
                .body("summary.classes.updated", equalTo(1));
    }

    @Test
    void numericClassWithMultipleMatchesRequiresFullName() throws IOException {
        String token = adminToken();
        long semester = TestData.semester(token);
        long grade = TestData.grade(token, semester, "八年级");
        TestData.adminClass(token, semester, grade, "1");
        TestData.adminClass(token, semester, grade, "八（1）");
        byte[] file = ExcelFixtures.workbook(List.of("班级", "人数"), List.of(List.of("1", "39")));

        upload(token, "preview", semester, grade, file, null).then().statusCode(200)
                .body("previewKey", equalTo(null))
                .body("errors[0].row", equalTo(2))
                .body("errors[0].message", containsString("匹配到多个班级"));
    }

    @Test
    void unexpectedWriteFailureRollsBackAllImportedRecords() throws IOException {
        String token = adminToken();
        long semester = TestData.semester(token);
        long grade = TestData.grade(token, semester, "八年级");
        byte[] file = ExcelFixtures.workbook(List.of("班级", "人数", "班主任", "体育"),
                List.of(List.of("1", "40", "金老师", "金老师"), List.of("2", "777", "高老师", "高老师")));
        jdbc.execute("alter table admin_class add constraint ck_review_reject_count check (student_count <> 777)");
        try {
            commitAfterPreview(token, semester, grade, file, "{\"weeklyHours\":{\"体育\":2}}")
                    .then().statusCode(400);
        } finally {
            jdbc.execute("alter table admin_class drop constraint ck_review_reject_count");
        }
        assertEmptyBusinessTables();
        assertThat(count("rule_group_member")).isZero();
    }

    @Test
    void dualSheetImportDetectsPlaceholderSupportsBothPathsAndBatchReplaces() throws IOException {
        String token = adminToken();
        long semester = TestData.semester(token);
        long grade8 = TestData.grade(token, semester, "八年级");
        long grade9 = TestData.grade(token, semester, "九年级");
        long realTeacherId = TestData.teacher(token, "陈真名");

        byte[] dualWorkbook = dualSheetWithPlaceholder();
        upload(token, "preview", semester, grade8, dualWorkbook, null).then().statusCode(200)
                .body("errors", hasSize(0))
                .body("previewKey", equalTo(null))
                .body("suspectedPlaceholders", hasSize(1))
                .body("suspectedPlaceholders[0].rawName", equalTo("信息技术"))
                .body("suspectedPlaceholders[0].classCount", equalTo(2))
                .body("teachers.find { it.name == '尤海秋' }.placeholder", equalTo(false));

        upload(token, "commit", semester, grade8, dualWorkbook, null).then().statusCode(400);
        assertThat(count("assignment")).isZero();

        String keepOptions = """
                {"teacherResolutions":{"信息技术":{"action":"KEEP_AS_PLACEHOLDER"}}}
                """;
        commitAfterPreview(token, semester, grade8, dualWorkbook, keepOptions).then().statusCode(200)
                .body("summary.assignments.created", equalTo(4));

        long placeholderId = as(token).when().get("/api/teachers").then().statusCode(200)
                .extract().jsonPath().getLong("find { it.name == '信息技术' }.id");
        assertThat(as(token).when().get("/api/teachers").then().statusCode(200)
                .extract().jsonPath().getBoolean("find { it.id == " + placeholderId + " }.placeholder"))
                .isTrue();

        byte[] exported = download(token, semester, grade8, "export");
        upload(token, "preview", semester, grade8, exported, keepOptions).then().statusCode(200)
                .body("errors", hasSize(0))
                .body("rows.action", everyItem(equalTo("UNCHANGED")))
                .body("summary.assignments.unchanged", equalTo(4));

        // Also create an assignment in grade9 pointing to the same placeholder teacher to verify grade filtering.
        long g9Class = TestData.adminClass(token, semester, grade9, "九（1）班");
        long infoCourseId = as(token).when().get("/api/courses").then().statusCode(200)
                .extract().jsonPath().getLong("find { it.name == '信息科技' }.id");
        as(token).queryParam("semesterId", semester)
                .body(Map.of("classId", g9Class, "courseId", infoCourseId,
                        "teacherId", placeholderId, "weeklyLessons", 1))
                .when().post("/api/assignments").then().statusCode(200);

        // Auth & parameter validation checks on /api/teaching-matrix/replace-placeholder
        io.restassured.RestAssured.given().contentType("application/json")
                .body(Map.of("semesterId", semester, "placeholderTeacherId", placeholderId, "targetTeacherId", realTeacherId))
                .when().post("/api/teaching-matrix/replace-placeholder").then().statusCode(401);

        long readerTeacher = TestData.teacher(token, "普通教师甲");
        as(token).body(Map.of("username", "matrix_teacher_user", "displayName", "普通教师甲",
                        "password", "testpassword123", "roleCodes", List.of("teacher"), "teacherId", readerTeacher))
                .when().post("/api/users").then().statusCode(200);
        String teacherToken = login("matrix_teacher_user", "testpassword123");
        as(teacherToken).body(Map.of("semesterId", semester, "placeholderTeacherId", placeholderId, "targetTeacherId", realTeacherId))
                .when().post("/api/teaching-matrix/replace-placeholder").then().statusCode(403);

        as(token).body(Map.of("semesterId", semester, "placeholderTeacherId", placeholderId, "targetTeacherId", placeholderId))
                .when().post("/api/teaching-matrix/replace-placeholder").then().statusCode(400);
        as(token).body(Map.of("semesterId", semester, "placeholderTeacherId", placeholderId, "targetTeacherId", 999999L))
                .when().post("/api/teaching-matrix/replace-placeholder").then().statusCode(400);

        long disabledTeacher = TestData.teacher(token, "停用教师");
        as(token).when().post("/api/teachers/" + disabledTeacher + "/disable").then().statusCode(200);
        as(token).body(Map.of("semesterId", semester, "placeholderTeacherId", placeholderId, "targetTeacherId", disabledTeacher))
                .when().post("/api/teaching-matrix/replace-placeholder").then().statusCode(400);

        // Grade-scoped replacement updates only grade8 (2 assignments), leaving grade9 untouched.
        as(token).body(Map.of("semesterId", semester, "gradeId", grade8,
                        "placeholderTeacherId", placeholderId, "targetTeacherId", realTeacherId))
                .when().post("/api/teaching-matrix/replace-placeholder").then().statusCode(200)
                .body("updatedCount", equalTo(2));

        assertThat(jdbc.queryForObject(
                "select count(*) from assignment where semester_id = ? and teacher_id = ? and deleted_at is null",
                Integer.class, semester, placeholderId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from assignment where semester_id = ? and teacher_id = ? and deleted_at is null",
                Integer.class, semester, realTeacherId)).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select count(*) from audit_log where action = 'ASSIGNMENT_BATCH_REPLACE' and success_rows = 2",
                Integer.class)).isOne();

        // Semester-wide replacement updates the remaining grade9 assignment.
        as(token).body(Map.of("semesterId", semester,
                        "placeholderTeacherId", placeholderId, "targetTeacherId", realTeacherId))
                .when().post("/api/teaching-matrix/replace-placeholder").then().statusCode(200)
                .body("updatedCount", equalTo(1));
        assertThat(jdbc.queryForObject(
                "select count(*) from assignment where semester_id = ? and teacher_id = ? and deleted_at is null",
                Integer.class, semester, realTeacherId)).isEqualTo(3);

        // Also verify REPLACE_NEW in preview/commit path on a fresh grade.
        long grade7 = TestData.grade(token, semester, "七年级");
        String replaceNewOptions = """
                {"teacherResolutions":{"信息技术":{"action":"REPLACE_NEW","teacherName":"林信息"}}}
                """;
        commitAfterPreview(token, semester, grade7, dualWorkbook, replaceNewOptions).then().statusCode(200)
                .body("summary.assignments.created", equalTo(4));
        assertThat(as(token).when().get("/api/teachers").then().statusCode(200)
                .extract().jsonPath().getBoolean("find { it.name == '林信息' }.placeholder"))
                .isFalse();
    }

    private byte[] dualSheetWithPlaceholder() throws IOException {
        try (var workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook();
             var out = new java.io.ByteArrayOutputStream()) {
            var hSheet = workbook.createSheet("各科课时统计");
            hSheet.createRow(0).createCell(0).setCellValue("2025学年第一学期 各科周课时统计");
            hSheet.addMergedRegion(new org.apache.poi.ss.util.CellRangeAddress(0, 0, 0, 3));
            var hHead = hSheet.createRow(1);
            hHead.createCell(0).setCellValue("班级");
            hHead.createCell(1).setCellValue("音乐");
            hHead.createCell(2).setCellValue("信息科技");
            hHead.createCell(3).setCellValue("每周总节数");
            var h1 = hSheet.createRow(2);
            h1.createCell(0).setCellValue("1");
            h1.createCell(1).setCellValue(1);
            h1.createCell(2).setCellValue(1);
            h1.createCell(3).setCellValue(2);
            var h2 = hSheet.createRow(3);
            h2.createCell(0).setCellValue("2");
            h2.createCell(1).setCellValue(2);
            h2.createCell(2).setCellValue(1);
            h2.createCell(3).setCellValue(3);
            var hTotal = hSheet.createRow(4);
            hTotal.createCell(0).setCellValue("合计");
            hTotal.createCell(1).setCellValue(3);
            hTotal.createCell(2).setCellValue(2);
            hTotal.createCell(3).setCellValue(5);

            var tSheet = workbook.createSheet("各班级教师任课表");
            var tHead = tSheet.createRow(0);
            tHead.createCell(0).setCellValue("班级");
            tHead.createCell(1).setCellValue("人数");
            tHead.createCell(2).setCellValue("音乐");
            tHead.createCell(3).setCellValue("信息科技");
            var t1 = tSheet.createRow(1);
            t1.createCell(0).setCellValue("1");
            t1.createCell(1).setCellValue("42");
            t1.createCell(2).setCellValue("尤海秋");
            t1.createCell(3).setCellValue("信息技术");
            var t2 = tSheet.createRow(2);
            t2.createCell(0).setCellValue("2");
            t2.createCell(1).setCellValue("40");
            t2.createCell(2).setCellValue("尤海秋");
            t2.createCell(3).setCellValue("信息技术");
            workbook.write(out);
            return out.toByteArray();
        }
    }

    private long classWithHeadTeacher(String token, long semester, long grade, long teacher) {
        return as(token).queryParam("semesterId", semester)
                .body(Map.of("gradeId", grade, "name", "八（1）", "headTeacherId", teacher))
                .when().post("/api/classes").then().statusCode(200).extract().jsonPath().getLong("id");
    }

    private Response commitAfterPreview(String token, long semester, long grade, byte[] workbook, String options) {
        String previewKey = upload(token, "preview", semester, grade, workbook, options)
                .then().statusCode(200).extract().path("previewKey");
        assertThat(previewKey).isNotBlank();
        return upload(token, "commit", semester, grade, workbook, options, previewKey);
    }

    private Response upload(String token, String phase, long semester, long grade, byte[] workbook, String options) {
        return upload(token, phase, semester, grade, workbook, options, null);
    }

    private Response upload(String token, String phase, long semester, long grade, byte[] workbook,
            String options, String previewKey) {
        var request = (token == null ? io.restassured.RestAssured.given() : as(token))
                .contentType("multipart/form-data").multiPart("file", "matrix.xlsx", workbook)
                .queryParam("semesterId", semester).queryParam("gradeId", grade);
        if (options != null) {
            request.multiPart("options", "options.json", options.getBytes(StandardCharsets.UTF_8), "application/json");
        }
        if (previewKey != null) {
            request.multiPart("previewKey", previewKey);
        }
        return request.when().post(ROOT + "/import/" + phase);
    }

    private byte[] download(String token, long semester, long grade, String type) {
        return as(token).queryParam("semesterId", semester).queryParam("gradeId", grade)
                .when().get(ROOT + "/" + type).then().statusCode(200).extract().asByteArray();
    }

    private void assertEmptyBusinessTables() {
        assertThat(count("teacher")).isZero();
        assertThat(count("course")).isZero();
        assertThat(count("admin_class")).isZero();
        assertThat(count("assignment")).isZero();
    }

    private int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }
}
