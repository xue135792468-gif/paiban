package com.paiban.integration.domain;

import java.util.List;

/**
 * 钉钉家校通讯录中一个行政班的成员统计：去重后的学生人数与班主任
 * {@code userid} 列表（不落库学生个人档案）。
 */
public record DingHomeSchoolClassRoster(
        long classDeptId,
        int studentCount,
        List<String> headTeacherUserIds) {

    public DingHomeSchoolClassRoster {
        headTeacherUserIds = headTeacherUserIds == null ? List.of() : List.copyOf(headTeacherUserIds);
    }
}
