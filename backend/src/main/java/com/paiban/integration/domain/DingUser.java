package com.paiban.integration.domain;

import java.util.List;

/**
 * A DingTalk user as returned by {@code topapi/v2/user/list}.
 *
 * <p>{@code departmentNames} carries every department the user was found in; the
 * directory loader merges duplicates that appear in more than one branch.
 * {@code departmentRefs} keeps the same departments with their stable ids, so two
 * same-named sub-departments stay distinguishable in the preview and in exclusions.
 * {@code active} is false when DingTalk says the account is inactive or when the
 * user only appears in a department whose name marks leavers.
 *
 * <p>{@code title} is the vendor's free-text 职位 (for example 「教务主任」 or
 * 「语文教师」). It is kept verbatim; whether it means an administrative post is
 * decided by {@code AdminPositionClassifier}, not by this record.
 */
public record DingUser(
        String userId,
        String name,
        String mobile,
        String email,
        String jobNumber,
        String title,
        boolean active,
        List<String> departmentNames,
        List<DepartmentRef> departmentRefs) {

    public record DepartmentRef(Long id, String name) {}

    /** Event payloads and callers that do not care about departments use this shape. */
    public DingUser(String userId, String name, String mobile, String email, String jobNumber) {
        this(userId, name, mobile, email, jobNumber, null, true, List.of(), List.of());
    }

    /** Existing seven-argument callers keep compiling; refs are only known to the loader. */
    public DingUser(
            String userId,
            String name,
            String mobile,
            String email,
            String jobNumber,
            boolean active,
            List<String> departmentNames) {
        this(userId, name, mobile, email, jobNumber, null, active, departmentNames, List.of());
    }

    /** Callers that know departments but not the title (older tests and fixtures). */
    public DingUser(
            String userId,
            String name,
            String mobile,
            String email,
            String jobNumber,
            boolean active,
            List<String> departmentNames,
            List<DepartmentRef> departmentRefs) {
        this(userId, name, mobile, email, jobNumber, null, active, departmentNames, departmentRefs);
    }

    public DingUser {
        departmentNames = departmentNames == null ? List.of() : List.copyOf(departmentNames);
        departmentRefs = departmentRefs == null ? List.of() : List.copyOf(departmentRefs);
    }

    public String primaryDepartmentName() {
        return departmentNames.isEmpty() ? null : departmentNames.get(0);
    }

    public Long primaryDepartmentId() {
        return departmentRefs.stream()
                .map(DepartmentRef::id)
                .filter(id -> id != null)
                .findFirst()
                .orElse(null);
    }
}
