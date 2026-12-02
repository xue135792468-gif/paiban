package com.paiban.scheduling.web;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.paiban.common.web.StrictIntegerDeserializer;
import com.paiban.foundation.web.ImportDtos.ImportError;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;

public final class TeachingMatrixDtos {

    private TeachingMatrixDtos() {}

    public enum ResolutionAction { REPLACE_EXISTING, REPLACE_NEW, KEEP_AS_PLACEHOLDER }

    public record TeacherResolution(ResolutionAction action, Long teacherId, String teacherName) {}

    public record Options(
            @JsonDeserialize(contentUsing = StrictIntegerDeserializer.class) Map<String, Integer> weeklyHours,
            boolean saveAsDefaults,
            Map<String, TeacherResolution> teacherResolutions) {

        public Options {
            if (weeklyHours == null) {
                weeklyHours = Map.of();
            }
            if (teacherResolutions == null) {
                teacherResolutions = Map.of();
            }
        }

        public Options(Map<String, Integer> weeklyHours, boolean saveAsDefaults) {
            this(weeklyHours, saveAsDefaults, Map.of());
        }
    }

    public enum Action { CREATE, UPDATE_TEACHER, UPDATE_HOURS, UPDATE, UNCHANGED }

    public record Counts(int created, int updated, int unchanged) {}

    public record Summary(Counts classes, Counts teachers, Counts courses, Counts assignments) {}

    public record TeacherPreview(String name, Action action, boolean placeholder) {
        public TeacherPreview(String name, Action action) {
            this(name, action, false);
        }
    }

    public record CoursePreview(String name, Action action, Integer defaultHours, Integer effectiveHours,
                                boolean missingHours) {}

    public record CellPreview(String course, String teacher, Integer weeklyLessons, Action action) {}

    public record RowPreview(int row, String className, int studentCount, String headTeacher, Action action,
                             List<CellPreview> assignments) {}

    public record CapacityWarning(int row, String className, int requested, int available) {}

    public record SuspectedPlaceholder(
            String rawName,
            List<String> courses,
            int classCount,
            String reason,
            boolean resolved,
            ResolutionAction resolutionAction,
            Long resolvedTeacherId,
            String resolvedTeacherName) {}

    public record Report(Summary summary, List<TeacherPreview> teachers, List<CoursePreview> courses,
                         List<RowPreview> rows, List<ImportError> errors, List<CapacityWarning> warnings,
                         List<SuspectedPlaceholder> suspectedPlaceholders, String previewKey) {

        public Report(Summary summary, List<TeacherPreview> teachers, List<CoursePreview> courses,
                List<RowPreview> rows, List<ImportError> errors, List<CapacityWarning> warnings) {
            this(summary, teachers, courses, rows, errors, warnings, List.of(), null);
        }

        public Report(Summary summary, List<TeacherPreview> teachers, List<CoursePreview> courses,
                List<RowPreview> rows, List<ImportError> errors, List<CapacityWarning> warnings,
                String previewKey) {
            this(summary, teachers, courses, rows, errors, warnings, List.of(), previewKey);
        }

        public Report withPreviewKey(String key) {
            return new Report(summary, teachers, courses, rows, errors, warnings, suspectedPlaceholders, key);
        }

        public boolean canCommit() {
            return errors.isEmpty()
                    && courses.stream().noneMatch(CoursePreview::missingHours)
                    && (suspectedPlaceholders == null
                            || suspectedPlaceholders.stream().allMatch(SuspectedPlaceholder::resolved));
        }
    }

    public record ReplacePlaceholderRequest(
            @NotNull(message = "学期不能为空") Long semesterId,
            Long gradeId,
            @NotNull(message = "占位教师不能为空") Long placeholderTeacherId,
            @NotNull(message = "目标教师不能为空") Long targetTeacherId) {}

    public record ReplacePlaceholderResult(
            int updatedCount,
            Long placeholderTeacherId,
            String placeholderTeacherName,
            Long targetTeacherId,
            String targetTeacherName) {}
}
