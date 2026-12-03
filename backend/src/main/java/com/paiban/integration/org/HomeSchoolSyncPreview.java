package com.paiban.integration.org;

import java.util.List;

/**
 * 家校通讯录预演结果：只描述「如果确认会怎样」，不包含任何写库动作。
 *
 * <p>{@code warning} 使用稳定代码（如 {@code HEAD_TEACHER_NOT_FOUND}），
 * {@code warningMessage} 是给管理员看的中文说明；两者分开是为了前端样式与文案解耦。
 * {@code existingGradeId}/{@code existingClassId} 是预演阶段的本地匹配结果，确认时复用，
 * 不要求出现在 HTTP DTO 里。
 */
public record HomeSchoolSyncPreview(
        boolean success,
        String message,
        int gradesScanned,
        int classesScanned,
        long elapsedMs,
        List<GradePreview> grades,
        List<String> warnings) {

    public HomeSchoolSyncPreview {
        grades = grades == null ? List.of() : List.copyOf(grades);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }

    public static HomeSchoolSyncPreview failed(String message) {
        return new HomeSchoolSyncPreview(false, message, 0, 0, 0, List.of(), List.of());
    }

    /** 一个年级节点的预演；{@code gradeDeptId == null} 表示「未分年级」虚拟分组。 */
    public record GradePreview(
            Long gradeDeptId,
            String gradeName,
            String gradeAction,
            int sortOrder,
            boolean importable,
            Long existingGradeId,
            List<ClassPreview> classes) {

        public GradePreview {
            classes = classes == null ? List.of() : List.copyOf(classes);
        }
    }

    /** 一个班级节点的预演；{@code existingClassId} 供确认时复用匹配结果。 */
    public record ClassPreview(
            long classDeptId,
            String className,
            String classAction,
            int studentCount,
            String headTeacherUserId,
            Long headTeacherId,
            String headTeacherName,
            String warning,
            String warningMessage,
            Long existingClassId) {}
}
