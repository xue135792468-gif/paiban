package com.paiban.integration.web;

import com.paiban.integration.org.HomeSchoolSyncPreview;
import com.paiban.integration.org.HomeSchoolSyncPreview.ClassPreview;
import com.paiban.integration.org.HomeSchoolSyncPreview.GradePreview;
import com.paiban.integration.org.HomeSchoolSyncResult;
import java.util.List;

/** 家校通讯录预演与确认的 HTTP 契约。 */
public final class HomeSchoolSyncDtos {

    private HomeSchoolSyncDtos() {}

    public record PreviewRequest(Long semesterId) {}

    public record ConfirmRequest(Long semesterId, List<Long> selectedClassDeptIds) {}

    public record PreviewDto(
            boolean success,
            String message,
            int gradesScanned,
            int classesScanned,
            long elapsedMs,
            List<GradeDto> grades) {}

    public record GradeDto(
            Long gradeDeptId,
            String gradeName,
            String gradeAction,
            boolean importable,
            List<ClassDto> classes) {}

    public record ClassDto(
            long classDeptId,
            String className,
            String classAction,
            int studentCount,
            String headTeacherUserId,
            String headTeacherName,
            String warning,
            String warningMessage) {}

    public record ConfirmResultDto(
            boolean success,
            String message,
            int gradesCreated,
            int gradesUpdated,
            int classesCreated,
            int classesUpdated,
            int skipped,
            long elapsedMs) {}

    public static PreviewDto from(HomeSchoolSyncPreview preview) {
        return new PreviewDto(
                preview.success(),
                preview.message(),
                preview.gradesScanned(),
                preview.classesScanned(),
                preview.elapsedMs(),
                preview.grades().stream().map(HomeSchoolSyncDtos::grade).toList());
    }

    public static ConfirmResultDto from(HomeSchoolSyncResult result) {
        return new ConfirmResultDto(
                result.success(),
                result.message(),
                result.gradesCreated(),
                result.gradesUpdated(),
                result.classesCreated(),
                result.classesUpdated(),
                result.skipped(),
                result.elapsedMs());
    }

    private static GradeDto grade(GradePreview preview) {
        return new GradeDto(
                preview.gradeDeptId(),
                preview.gradeName(),
                preview.gradeAction(),
                preview.importable(),
                preview.classes().stream().map(HomeSchoolSyncDtos::adminClass).toList());
    }

    private static ClassDto adminClass(ClassPreview preview) {
        return new ClassDto(
                preview.classDeptId(),
                preview.className(),
                preview.classAction(),
                preview.studentCount(),
                preview.headTeacherUserId(),
                preview.headTeacherName(),
                preview.warning(),
                preview.warningMessage());
    }
}
