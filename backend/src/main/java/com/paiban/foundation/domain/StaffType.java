package com.paiban.foundation.domain;

/**
 * 人员类型。既有教师和普通任课教师都是 {@link #TEACHER}；行政人员不进入排课、
 * 班主任、调代等教师下拉框，但仍保留在教师管理页可查可改。
 */
public enum StaffType {
    TEACHER,
    ADMIN
}
