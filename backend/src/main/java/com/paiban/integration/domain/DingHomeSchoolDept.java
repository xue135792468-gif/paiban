package com.paiban.integration.domain;

/**
 * 钉钉家校通讯录中的一个部门节点。{@code parentDeptId} 来自接口的
 * {@code super_id}，{@code null} 表示顶层节点。
 */
public record DingHomeSchoolDept(
        long deptId,
        String name,
        HomeSchoolDeptType deptType,
        Long parentDeptId) {}
