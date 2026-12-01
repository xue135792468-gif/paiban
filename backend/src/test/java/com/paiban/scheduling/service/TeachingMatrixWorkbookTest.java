package com.paiban.scheduling.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class TeachingMatrixWorkbookTest {

    @Test
    void detectsTheHeaderAndUsesSheetRowNumbersAndUnroundedStudentCounts() throws IOException {
        try (var workbook = new XSSFWorkbook(); var bytes = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet("八年级");
            sheet.createRow(2).createCell(0).setCellValue("学校任课表");
            var header = sheet.createRow(4);
            header.createCell(0).setCellValue("班　级");
            header.createCell(1).setCellValue("人数");
            header.createCell(2).setCellValue("道德与法\n治");
            var row = sheet.createRow(7);
            row.createCell(0).setCellValue(1);
            var count = row.createCell(1);
            count.setCellValue(42.5);
            var roundedFormat = workbook.createCellStyle();
            roundedFormat.setDataFormat(workbook.createDataFormat().getFormat("0"));
            count.setCellStyle(roundedFormat);
            row.createCell(2).setCellValue("李老师");
            workbook.write(bytes);

            var input = TeachingMatrixWorkbook.read(new ByteArrayInputStream(bytes.toByteArray()));
            assertThat(input.errors()).isEmpty();
            assertThat(input.rows()).singleElement().satisfies(result -> {
                assertThat(result.number()).isEqualTo(8);
                assertThat(result.className()).isEqualTo("1");
                assertThat(result.students()).isEqualTo("42.5");
                assertThat(result.cells()).containsOnlyKeys("道德与法治").containsValue("李老师");
            });
        }
    }

    @Test
    void duplicateNormalizedSubjectHeadersAreRejected() throws IOException {
        byte[] contents = com.paiban.support.ExcelFixtures.workbook(
                java.util.List.of("班级", "道德与法治", "道德与法\n治"), java.util.List.of());
        var input = TeachingMatrixWorkbook.read(new ByteArrayInputStream(contents));
        assertThat(input.rows()).isEmpty();
        assertThat(input.errors()).singleElement().satisfies(error -> {
            assertThat(error.row()).isEqualTo(1);
            assertThat(error.field()).isEqualTo("道德与法治");
            assertThat(error.message()).contains("重复");
        });
    }

    @Test
    void readsDualSheetWorkbookWithMergedTitlesSummaryColumnsAndBottomTotalRow() throws IOException {
        try (var workbook = new XSSFWorkbook(); var bytes = new ByteArrayOutputStream()) {
            var hoursSheet = workbook.createSheet("各科课时统计");
            hoursSheet.createRow(0).createCell(0).setCellValue("2025学年八年级第一学期 各科周课时统计（单位：节/周）");
            hoursSheet.addMergedRegion(new CellRangeAddress(0, 0, 0, 4));
            var hHeader = hoursSheet.createRow(1);
            hHeader.createCell(0).setCellValue("班级");
            hHeader.createCell(1).setCellValue("语文");
            hHeader.createCell(2).setCellValue("道德与法治");
            hHeader.createCell(3).setCellValue("信息科技");
            hHeader.createCell(4).setCellValue("每周总节数");
            var hRow1 = hoursSheet.createRow(2);
            hRow1.createCell(0).setCellValue("八（1）班");
            hRow1.createCell(1).setCellValue(5);
            hRow1.createCell(2).setCellValue(2);
            hRow1.createCell(3).setCellValue(1);
            hRow1.createCell(4).setCellValue(8);
            var hRow2 = hoursSheet.createRow(3);
            hRow2.createCell(0).setCellValue("八（2）班");
            hRow2.createCell(1).setCellValue(5);
            hRow2.createCell(2).setCellValue(0);
            hRow2.createCell(3).setCellValue(1);
            hRow2.createCell(4).setCellValue(6);
            var hTotal = hoursSheet.createRow(4);
            hTotal.createCell(0).setCellValue("合计");
            hTotal.createCell(1).setCellValue(10);
            hTotal.createCell(2).setCellValue(2);
            hTotal.createCell(3).setCellValue(2);
            hTotal.createCell(4).setCellValue(14);

            var teachersSheet = workbook.createSheet("各班级教师任课表");
            teachersSheet.createRow(0).createCell(0).setCellValue("八年级任课教师安排");
            teachersSheet.addMergedRegion(new CellRangeAddress(0, 0, 0, 5));
            var tHeader = teachersSheet.createRow(1);
            tHeader.createCell(0).setCellValue("班级");
            tHeader.createCell(1).setCellValue("人数");
            tHeader.createCell(2).setCellValue("班主任");
            tHeader.createCell(3).setCellValue("语文");
            tHeader.createCell(4).setCellValue("道德与法治");
            tHeader.createCell(5).setCellValue("信息科技");
            var tRow1 = teachersSheet.createRow(2);
            tRow1.createCell(0).setCellValue(1);
            tRow1.createCell(1).setCellValue(42);
            tRow1.createCell(2).setCellValue("张老师");
            tRow1.createCell(3).setCellValue("张老师");
            tRow1.createCell(4).setCellValue("王老师");
            tRow1.createCell(5).setCellValue("信息技术");
            var tRow2 = teachersSheet.createRow(3);
            tRow2.createCell(0).setCellValue(2);
            tRow2.createCell(1).setCellValue(40);
            tRow2.createCell(2).setCellValue("李老师");
            tRow2.createCell(3).setCellValue("李老师");
            tRow2.createCell(5).setCellValue("信息技术");
            workbook.write(bytes);

            var input = TeachingMatrixWorkbook.read(new ByteArrayInputStream(bytes.toByteArray()));
            assertThat(input.errors()).isEmpty();
            assertThat(input.rows()).hasSize(2);
            assertThat(input.rows().get(0)).satisfies(r -> {
                assertThat(r.number()).isEqualTo(3);
                assertThat(r.className()).isEqualTo("1");
                assertThat(r.students()).isEqualTo("42");
                assertThat(r.homeroom()).isEqualTo("张老师");
                assertThat(r.cells()).containsExactlyInAnyOrderEntriesOf(
                        Map.of("语文", "张老师", "道德与法治", "王老师", "信息科技", "信息技术"));
                assertThat(r.cellHours()).containsExactlyInAnyOrderEntriesOf(
                        Map.of("语文", 5, "道德与法治", 2, "信息科技", 1));
            });
            assertThat(input.rows().get(1)).satisfies(r -> {
                assertThat(r.className()).isEqualTo("2");
                assertThat(r.cells()).containsExactlyInAnyOrderEntriesOf(
                        Map.of("语文", "李老师", "信息科技", "信息技术"));
                assertThat(r.cellHours()).containsExactlyInAnyOrderEntriesOf(
                        Map.of("语文", 5, "信息科技", 1));
            });
        }
    }

    @Test
    void rejectsPositiveHoursWhenTeacherIsMissingAndRejectsInvalidSheetCombinations() throws IOException {
        try (var workbook = new XSSFWorkbook(); var bytes = new ByteArrayOutputStream()) {
            var hoursSheet = workbook.createSheet("各科课时统计");
            var hHeader = hoursSheet.createRow(0);
            hHeader.createCell(0).setCellValue("班级");
            hHeader.createCell(1).setCellValue("体育");
            var hRow = hoursSheet.createRow(1);
            hRow.createCell(0).setCellValue("1");
            hRow.createCell(1).setCellValue(3);

            var teachersSheet = workbook.createSheet("各班级教师任课表");
            var tHeader = teachersSheet.createRow(0);
            tHeader.createCell(0).setCellValue("班级");
            tHeader.createCell(1).setCellValue("体育");
            teachersSheet.createRow(1).createCell(0).setCellValue("1");
            workbook.write(bytes);

            var input = TeachingMatrixWorkbook.read(new ByteArrayInputStream(bytes.toByteArray()));
            assertThat(input.errors()).singleElement().satisfies(err -> {
                assertThat(err.row()).isEqualTo(2);
                assertThat(err.field()).isEqualTo("体育");
                assertThat(err.message()).contains("未填任课教师");
            });
        }

        byte[] hoursOnly = com.paiban.support.ExcelFixtures.workbook(
                List.of("班级", "体育"), List.of(List.of("1", "3")));
        var hoursOnlyInput = TeachingMatrixWorkbook.read(new ByteArrayInputStream(hoursOnly));
        assertThat(hoursOnlyInput.errors()).singleElement().satisfies(err ->
                assertThat(err.message()).contains("缺少教师任课表"));

        try (var workbook = new XSSFWorkbook(); var bytes = new ByteArrayOutputStream()) {
            var s1 = workbook.createSheet("表1");
            s1.createRow(0).createCell(0).setCellValue("班级");
            s1.getRow(0).createCell(1).setCellValue("语文");
            s1.createRow(1).createCell(0).setCellValue("1");
            s1.getRow(1).createCell(1).setCellValue("张老师");
            var s2 = workbook.createSheet("表2");
            s2.createRow(0).createCell(0).setCellValue("班级");
            s2.getRow(0).createCell(1).setCellValue("数学");
            s2.createRow(1).createCell(0).setCellValue("1");
            s2.getRow(1).createCell(1).setCellValue("李老师");
            workbook.write(bytes);

            var dupTeachers = TeachingMatrixWorkbook.read(new ByteArrayInputStream(bytes.toByteArray()));
            assertThat(dupTeachers.errors()).singleElement().satisfies(err ->
                    assertThat(err.message()).contains("多张教师任课表"));
        }
    }

    @Test
    void writesStandardDualSheetWorkbookThatRoundTripsThroughRead() throws IOException {
        byte[] bytes = TeachingMatrixWorkbook.writeDualSheet(
                "八年级",
                List.of("语文", "体育"),
                List.of(new TeachingMatrixWorkbook.ExportRow(
                        "八年级（1）班",
                        42,
                        "张老师",
                        Map.of("语文", "张老师", "体育", "王老师"),
                        Map.of("语文", 5, "体育", 3))),
                false);
        try (var wb = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(2);
            assertThat(wb.getSheetAt(0).getSheetName()).isEqualTo("各科课时统计");
            assertThat(wb.getSheetAt(1).getSheetName()).isEqualTo("各班级教师任课表");
            assertThat(wb.getSheetAt(0).getRow(1).getCell(3).getStringCellValue()).isEqualTo("每周总节数");
            assertThat(wb.getSheetAt(0).getRow(3).getCell(0).getStringCellValue()).isEqualTo("合计");
            assertThat(wb.getSheetAt(0).getRow(3).getCell(3).getNumericCellValue()).isEqualTo(8.0);
        }
        var readBack = TeachingMatrixWorkbook.read(new ByteArrayInputStream(bytes));
        assertThat(readBack.errors()).isEmpty();
        assertThat(readBack.rows()).singleElement().satisfies(r -> {
            assertThat(r.className()).isEqualTo("八年级（1）班");
            assertThat(r.cells()).containsEntry("语文", "张老师").containsEntry("体育", "王老师");
            assertThat(r.cellHours()).containsEntry("语文", 5).containsEntry("体育", 3);
        });
    }
}
