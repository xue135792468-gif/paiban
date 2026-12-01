package com.paiban.scheduling.service;

import com.paiban.common.excel.ExcelTableReader;
import com.paiban.foundation.web.ImportDtos.ImportError;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.util.StringUtils;

final class TeachingMatrixWorkbook {

    static final String CLASS = "班级";
    static final String STUDENTS = "人数";
    static final String HOMEROOM = "班主任";
    static final String WEEKLY_TOTAL = "每周总节数";
    static final String HOURS_SHEET_NAME = "各科课时统计";
    static final String TEACHERS_SHEET_NAME = "各班级教师任课表";
    static final List<String> CLASS_HEADERS = List.of(CLASS, STUDENTS, HOMEROOM);

    private static final Set<String> SUMMARY_COLUMNS = Set.of("每周总节数", "总课时", "总节数", "合计", "小计");
    private static final Set<String> SUMMARY_ROWS = Set.of("合计", "总计", "小计");
    private static final Pattern NON_NEGATIVE_INT = Pattern.compile("^[0-9]+$");
    private static final Pattern LAST_NUMBER = Pattern.compile("([0-9]+)(?!.*[0-9])");
    private static final Pattern IN_BRACKETS = Pattern.compile("\\(([0-9]+)\\)\\s*班?$");

    record InputRow(
            int number,
            String className,
            String students,
            String homeroom,
            Map<String, String> cells,
            Map<String, Integer> cellHours) {
        InputRow(int number, String className, String students, String homeroom, Map<String, String> cells) {
            this(number, className, students, homeroom, cells, Map.of());
        }
    }

    record Input(List<InputRow> rows, List<ImportError> errors, Set<String> courseHeaders) {
        Input(List<InputRow> rows, List<ImportError> errors) {
            this(rows, errors, Set.of());
        }
    }

    record ExportRow(
            String className,
            int studentCount,
            String headTeacher,
            Map<String, String> teachers,
            Map<String, Integer> hours) {}

    private enum SheetRole { HOURS, TEACHERS }

    private record Tab(Sheet sheet, Row header, Map<Integer, String> columns, boolean hasSummaryColumn) {}

    private record ParsedTab(Tab tab, SheetRole role, List<InputRow> rows, Set<String> courseHeaders,
                             List<ImportError> errors) {}

    private TeachingMatrixWorkbook() {}

    static Input read(InputStream input) throws IOException {
        try (Workbook workbook = WorkbookFactory.create(input)) {
            DataFormatter formatter = new DataFormatter();
            FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator();
            List<ParsedTab> parsedTabs = new ArrayList<>();
            for (Sheet sheet : workbook) {
                Tab candidate = header(sheet, formatter, evaluator);
                if (candidate != null) {
                    ParsedTab parsed = readTab(candidate, formatter, evaluator);
                    if (!parsed.errors().isEmpty()) {
                        return new Input(List.of(), parsed.errors(), parsed.courseHeaders());
                    }
                    parsedTabs.add(parsed);
                }
            }
            if (parsedTabs.isEmpty()) {
                return failure("未找到包含「班级」的表头");
            }
            List<ParsedTab> hoursTabs = parsedTabs.stream().filter(t -> t.role() == SheetRole.HOURS).toList();
            List<ParsedTab> teacherTabs = parsedTabs.stream().filter(t -> t.role() == SheetRole.TEACHERS).toList();
            if (teacherTabs.size() > 1) {
                return failure("找到多张教师任课表，请只保留目标年级的一张任课表");
            }
            if (hoursTabs.size() > 1) {
                return failure("找到多张课时统计表，请只保留目标年级的一张课时统计表");
            }
            if (teacherTabs.isEmpty()) {
                return failure("仅找到课时统计表，缺少教师任课表");
            }
            ParsedTab teachersTab = teacherTabs.getFirst();
            if (hoursTabs.isEmpty()) {
                return new Input(teachersTab.rows(), List.of(), teachersTab.courseHeaders());
            }
            return mergeDualTabs(hoursTabs.getFirst(), teachersTab);
        }
    }

    private static Tab header(Sheet sheet, DataFormatter formatter, FormulaEvaluator evaluator) {
        for (Row row : sheet) {
            Map<Integer, String> rawColumns = new LinkedHashMap<>();
            for (Cell cell : row) {
                String text = cleanHeader(formatter.formatCellValue(cell, evaluator));
                if (StringUtils.hasText(text)) {
                    rawColumns.put(cell.getColumnIndex(), text);
                }
            }
            if (rawColumns.containsValue(CLASS)) {
                boolean hasSummary = rawColumns.values().stream().anyMatch(SUMMARY_COLUMNS::contains);
                Map<Integer, String> columns = new LinkedHashMap<>();
                for (var entry : rawColumns.entrySet()) {
                    if (!SUMMARY_COLUMNS.contains(entry.getValue())) {
                        columns.put(entry.getKey(), entry.getValue());
                    }
                }
                return new Tab(sheet, row, columns, hasSummary);
            }
        }
        return null;
    }

    private static ParsedTab readTab(Tab tab, DataFormatter formatter, FormulaEvaluator evaluator) {
        List<ImportError> errors = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Set<String> courseHeaders = new LinkedHashSet<>();
        int headerLine = tab.header().getRowNum() + 1;
        for (String name : tab.columns().values()) {
            if (!seen.add(name)) {
                errors.add(new ImportError(headerLine, name, "表头重复"));
            } else if (name.length() > 100) {
                errors.add(new ImportError(headerLine, name, "课程名称不能超过 100 个字符"));
            } else if (!CLASS_HEADERS.contains(name)) {
                courseHeaders.add(name);
            }
        }
        if (!errors.isEmpty()) {
            return new ParsedTab(tab, SheetRole.TEACHERS, List.of(), courseHeaders, errors);
        }

        List<InputRow> rows = new ArrayList<>();
        int nonEmptyCourseCells = 0;
        boolean allCourseCellsNonNegativeInt = true;
        for (Row row : tab.sheet()) {
            if (row.getRowNum() < headerLine) {
                continue;
            }
            Map<String, String> values = new LinkedHashMap<>();
            for (var column : tab.columns().entrySet()) {
                String name = column.getValue();
                Cell cell = row.getCell(column.getKey());
                String value = numericOrText(cell, formatter, evaluator, name);
                if (StringUtils.hasText(value)) {
                    values.put(name, value);
                }
            }
            if (values.isEmpty()) {
                continue;
            }
            String className = values.remove(CLASS);
            if (StringUtils.hasText(className) && SUMMARY_ROWS.contains(cleanHeader(className))) {
                continue;
            }
            String students = values.remove(STUDENTS);
            String homeroom = values.remove(HOMEROOM);
            for (String cellValue : values.values()) {
                nonEmptyCourseCells++;
                if (!NON_NEGATIVE_INT.matcher(cellValue).matches()) {
                    allCourseCellsNonNegativeInt = false;
                }
            }
            rows.add(new InputRow(row.getRowNum() + 1, className, students, homeroom, values));
        }

        SheetRole role;
        if (nonEmptyCourseCells > 0) {
            role = allCourseCellsNonNegativeInt ? SheetRole.HOURS : SheetRole.TEACHERS;
        } else {
            boolean looksLikeHours = tab.hasSummaryColumn()
                    || cleanHeader(tab.sheet().getSheetName()).contains("课时");
            role = looksLikeHours ? SheetRole.HOURS : SheetRole.TEACHERS;
        }
        return new ParsedTab(tab, role, rows, courseHeaders, errors);
    }

    private static Input mergeDualTabs(ParsedTab hoursTab, ParsedTab teachersTab) {
        List<ImportError> errors = new ArrayList<>();
        Map<String, InputRow> hoursByExactName = new LinkedHashMap<>();
        Map<String, List<InputRow>> hoursByNumber = new HashMap<>();
        for (InputRow hRow : hoursTab.rows()) {
            if (!StringUtils.hasText(hRow.className())) {
                errors.add(new ImportError(hRow.number(), CLASS, "课时表班级不能为空"));
                continue;
            }
            String normName = normalizeClassKey(hRow.className());
            if (hoursByExactName.containsKey(normName)) {
                errors.add(new ImportError(hRow.number(), CLASS, "课时表班级重复：" + hRow.className()));
                continue;
            }
            hoursByExactName.put(normName, hRow);
            String num = classNumber(hRow.className());
            if (num != null) {
                hoursByNumber.computeIfAbsent(num, ignored -> new ArrayList<>()).add(hRow);
            }
        }

        Map<String, Integer> teacherNumberCounts = new HashMap<>();
        for (InputRow tRow : teachersTab.rows()) {
            if (StringUtils.hasText(tRow.className())) {
                String num = classNumber(tRow.className());
                if (num != null) {
                    teacherNumberCounts.merge(num, 1, Integer::sum);
                }
            }
        }

        Set<InputRow> consumedHoursRows = new HashSet<>();
        List<InputRow> mergedRows = new ArrayList<>();
        for (InputRow tRow : teachersTab.rows()) {
            InputRow matchedHours = matchHoursRow(tRow, hoursByExactName, hoursByNumber, teacherNumberCounts);
            Map<String, Integer> cellHours = new LinkedHashMap<>();
            if (matchedHours != null) {
                consumedHoursRows.add(matchedHours);
                for (var entry : matchedHours.cells().entrySet()) {
                    String course = entry.getKey();
                    Integer parsedHours = parseNonNegativeInt(entry.getValue());
                    if (parsedHours == null) {
                        errors.add(new ImportError(matchedHours.number(), course, "周课时必须为非负整数"));
                        continue;
                    }
                    String teacherValue = tRow.cells().get(course);
                    if (parsedHours > 0) {
                        if (!StringUtils.hasText(teacherValue)) {
                            errors.add(new ImportError(tRow.number(), course, "课时表有周课时但任课表未填任课教师"));
                        } else {
                            cellHours.put(course, parsedHours);
                        }
                    } else if (StringUtils.hasText(teacherValue)) {
                        cellHours.put(course, 0);
                    }
                }
            }
            String students = StringUtils.hasText(tRow.students()) ? tRow.students()
                    : (matchedHours == null ? null : matchedHours.students());
            String homeroom = StringUtils.hasText(tRow.homeroom()) ? tRow.homeroom()
                    : (matchedHours == null ? null : matchedHours.homeroom());
            mergedRows.add(new InputRow(tRow.number(), tRow.className(), students, homeroom, tRow.cells(), cellHours));
        }

        for (InputRow unconsumed : hoursTab.rows()) {
            if (consumedHoursRows.contains(unconsumed)) {
                continue;
            }
            for (var entry : unconsumed.cells().entrySet()) {
                Integer parsedHours = parseNonNegativeInt(entry.getValue());
                if (parsedHours != null && parsedHours > 0) {
                    errors.add(new ImportError(unconsumed.number(), entry.getKey(), "课时表有周课时但任课表未填任课教师"));
                }
            }
        }

        Set<String> allCourses = new LinkedHashSet<>(teachersTab.courseHeaders());
        allCourses.addAll(hoursTab.courseHeaders());
        if (!errors.isEmpty()) {
            return new Input(List.of(), errors, allCourses);
        }
        return new Input(mergedRows, List.of(), allCourses);
    }

    private static InputRow matchHoursRow(
            InputRow tRow,
            Map<String, InputRow> hoursByExactName,
            Map<String, List<InputRow>> hoursByNumber,
            Map<String, Integer> teacherNumberCounts) {
        if (!StringUtils.hasText(tRow.className())) {
            return null;
        }
        InputRow exact = hoursByExactName.get(normalizeClassKey(tRow.className()));
        if (exact != null) {
            return exact;
        }
        String num = classNumber(tRow.className());
        if (num == null || teacherNumberCounts.getOrDefault(num, 0) != 1) {
            return null;
        }
        List<InputRow> candidates = hoursByNumber.getOrDefault(num, List.of());
        return candidates.size() == 1 ? candidates.getFirst() : null;
    }

    private static Integer parseNonNegativeInt(String value) {
        if (!StringUtils.hasText(value) || !NON_NEGATIVE_INT.matcher(value).matches()) {
            return null;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String normalizeClassKey(String name) {
        return cleanHeader(Normalizer.normalize(name, Normalizer.Form.NFKC));
    }

    static String classNumber(String name) {
        String normalized = Normalizer.normalize(name, Normalizer.Form.NFKC);
        if (normalized.matches("[+-]?[0-9]+(?:\\.[0-9]+)?") && !normalized.matches("[0-9]+")) {
            return null;
        }
        var inBrackets = IN_BRACKETS.matcher(normalized);
        var last = LAST_NUMBER.matcher(normalized);
        String number = inBrackets.find() ? inBrackets.group(1) : (last.find() ? last.group(1) : null);
        if (number == null) {
            return null;
        }
        String positive = number.replaceFirst("^0+", "");
        return positive.isEmpty() ? null : positive;
    }

    private static String numericOrText(Cell cell, DataFormatter formatter, FormulaEvaluator evaluator, String header) {
        if (cell == null) {
            return "";
        }
        String number = ExcelTableReader.exactNumber(cell, evaluator);
        if (number != null && (CLASS.equals(header) || STUDENTS.equals(header) || !CLASS_HEADERS.contains(header))) {
            return number;
        }
        return formatter.formatCellValue(cell, evaluator).replaceAll("^[\\p{Z}\\s]+|[\\p{Z}\\s]+$", "");
    }

    static String cleanHeader(String text) {
        return text.replaceAll("[\\p{Z}\\s]+", "");
    }

    static Input failure(String message) {
        return new Input(List.of(), List.of(new ImportError(0, "文件", message)), Set.of());
    }

    static byte[] writeDualSheet(String gradeName, List<String> courses, List<ExportRow> rows, boolean template)
            throws IOException {
        try (var workbook = new XSSFWorkbook(); var output = new ByteArrayOutputStream()) {
            var boldFont = workbook.createFont();
            boldFont.setBold(true);
            var headerStyle = workbook.createCellStyle();
            headerStyle.setFont(boldFont);

            var titleFont = workbook.createFont();
            titleFont.setBold(true);
            titleFont.setFontHeightInPoints((short) 13);
            var titleStyle = workbook.createCellStyle();
            titleStyle.setFont(titleFont);
            titleStyle.setAlignment(HorizontalAlignment.CENTER);

            writeHoursSheet(workbook, gradeName, courses, rows, template, titleStyle, headerStyle);
            writeTeachersSheet(workbook, courses, rows, template, headerStyle);

            workbook.write(output);
            return output.toByteArray();
        }
    }

    private static void writeHoursSheet(
            Workbook workbook,
            String gradeName,
            List<String> courses,
            List<ExportRow> rows,
            boolean template,
            org.apache.poi.ss.usermodel.CellStyle titleStyle,
            org.apache.poi.ss.usermodel.CellStyle headerStyle) {
        Sheet sheet = workbook.createSheet(HOURS_SHEET_NAME);
        int lastCol = 1 + courses.size();

        Row titleRow = sheet.createRow(0);
        Cell titleCell = titleRow.createCell(0);
        titleCell.setCellValue(gradeName + " 各科周课时统计（单位：节/周）");
        titleCell.setCellStyle(titleStyle);
        sheet.addMergedRegion(new CellRangeAddress(0, 0, 0, lastCol));

        Row header = sheet.createRow(1);
        List<String> headers = new ArrayList<>();
        headers.add(CLASS);
        headers.addAll(courses);
        headers.add(WEEKLY_TOTAL);
        for (int i = 0; i < headers.size(); i++) {
            Cell cell = header.createCell(i);
            cell.setCellValue(headers.get(i));
            cell.setCellStyle(headerStyle);
            sheet.setColumnWidth(i, 16 * 256);
        }

        int rowIndex = 2;
        int[] colTotals = new int[courses.size()];
        int grandTotal = 0;
        for (ExportRow exportRow : rows) {
            Row row = sheet.createRow(rowIndex++);
            row.createCell(0).setCellValue(exportRow.className());
            int rowTotal = 0;
            for (int c = 0; c < courses.size(); c++) {
                Integer hours = template ? null : exportRow.hours().get(courses.get(c));
                if (hours != null) {
                    row.createCell(c + 1).setCellValue(hours);
                    rowTotal += hours;
                    colTotals[c] += hours;
                    grandTotal += hours;
                }
            }
            if (!template) {
                row.createCell(lastCol).setCellValue(rowTotal);
            }
        }

        Row totalRow = sheet.createRow(rowIndex);
        Cell totalLabel = totalRow.createCell(0);
        totalLabel.setCellValue("合计");
        totalLabel.setCellStyle(headerStyle);
        if (!template) {
            for (int c = 0; c < courses.size(); c++) {
                Cell cell = totalRow.createCell(c + 1);
                cell.setCellValue(colTotals[c]);
                cell.setCellStyle(headerStyle);
            }
            Cell grandCell = totalRow.createCell(lastCol);
            grandCell.setCellValue(grandTotal);
            grandCell.setCellStyle(headerStyle);
        }
        sheet.createFreezePane(1, 2);
    }

    private static void writeTeachersSheet(
            Workbook workbook,
            List<String> courses,
            List<ExportRow> rows,
            boolean template,
            org.apache.poi.ss.usermodel.CellStyle headerStyle) {
        Sheet sheet = workbook.createSheet(TEACHERS_SHEET_NAME);
        List<String> headers = new ArrayList<>(CLASS_HEADERS);
        headers.addAll(courses);
        Row header = sheet.createRow(0);
        for (int i = 0; i < headers.size(); i++) {
            Cell cell = header.createCell(i);
            cell.setCellValue(headers.get(i));
            cell.setCellStyle(headerStyle);
            sheet.setColumnWidth(i, 18 * 256);
        }
        int rowIndex = 1;
        for (ExportRow exportRow : rows) {
            Row row = sheet.createRow(rowIndex++);
            row.createCell(0).setCellValue(exportRow.className());
            row.createCell(1).setCellValue(String.valueOf(exportRow.studentCount()));
            if (StringUtils.hasText(exportRow.headTeacher())) {
                row.createCell(2).setCellValue(exportRow.headTeacher());
            }
            if (!template) {
                for (int c = 0; c < courses.size(); c++) {
                    String teacherName = exportRow.teachers().get(courses.get(c));
                    if (StringUtils.hasText(teacherName)) {
                        row.createCell(c + 3).setCellValue(teacherName);
                    }
                }
            }
        }
        sheet.createFreezePane(3, 1);
    }
}
