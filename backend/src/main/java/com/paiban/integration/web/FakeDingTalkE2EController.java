package com.paiban.integration.web;

import com.paiban.common.web.ApiException;
import com.paiban.identity.domain.Permissions;
import com.paiban.integration.dingtalk.FakeDingTalkClient;
import com.paiban.integration.domain.DingUser;
import com.paiban.integration.domain.HomeSchoolDeptType;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * E2E 种子端点：只在 {@code fake=true} 且 {@code e2e-seed=true} 时注册，后者仅由
 * {@code application-e2e.yml} 打开。
 *
 * <p>Playwright 用它在确定性假钉钉目录里注入教职工与家校通讯录，再走真实前端流程。
 * 生产 profile 的 fake=false 让整个 bean 不存在；单元/集成测试只开 fake=true 时也不会
 * 注册，避免 Mockito 替换 {@code DingTalkClient} 后这里按具体类型注入失败。
 */
@RestController
@RequestMapping("/api/e2e/dingtalk")
@ConditionalOnProperty(
        name = {"paiban.integration.dingtalk.fake", "paiban.integration.dingtalk.e2e-seed"},
        havingValue = "true")
public class FakeDingTalkE2EController {

    private static final Map<String, String> OK = Map.of("status", "ok");

    private final FakeDingTalkClient fakeDingTalk;

    public FakeDingTalkE2EController(FakeDingTalkClient fakeDingTalk) {
        this.fakeDingTalk = fakeDingTalk;
    }

    /** Restores the two-teacher baseline and clears the home-school tree. */
    @PostMapping("/reset")
    @PreAuthorize("hasAuthority('" + Permissions.INTEGRATION_MANAGE + "')")
    public Map<String, String> reset() {
        fakeDingTalk.resetToDefault();
        return OK;
    }

    /**
     * Clears the staff directory (keeping the root department) so a journey can run
     * against exactly its own seeded users instead of the shared default 张三/李四.
     */
    @PostMapping("/clear-users")
    @PreAuthorize("hasAuthority('" + Permissions.INTEGRATION_MANAGE + "')")
    public Map<String, String> clearUsers() {
        fakeDingTalk.clearDirectory();
        return OK;
    }

    /** Adds one employee to the fake staff directory; the root department is the default. */
    @PostMapping("/users")
    @PreAuthorize("hasAuthority('" + Permissions.INTEGRATION_MANAGE + "')")
    public Map<String, String> addUser(@RequestBody AddUserRequest request) {
        long departmentId = request.departmentId() == null
                ? FakeDingTalkClient.ROOT_DEPARTMENT_ID
                : request.departmentId();
        fakeDingTalk.addUser(departmentId, new DingUser(
                request.userId(), request.name(), request.mobile(), null, request.jobNumber(),
                request.title(), true, List.of(), List.of()));
        return OK;
    }

    /**
     * Replaces the fake home-school departments and rosters while keeping the staff
     * directory, then rebuilds the tree from the request in declaration order.
     */
    @PostMapping("/home-school")
    @PreAuthorize("hasAuthority('" + Permissions.INTEGRATION_MANAGE + "')")
    public Map<String, String> seedHomeSchool(@RequestBody HomeSchoolSeedRequest request) {
        fakeDingTalk.clearHomeSchoolDirectory();
        List<DepartmentSeed> departments =
                request.departments() == null ? List.of() : request.departments();
        for (DepartmentSeed seed : departments) {
            if (seed == null) {
                continue;
            }
            fakeDingTalk.addHomeSchoolDepartment(
                    seed.deptId(), seed.name(), deptType(seed.deptType()), seed.parentDeptId());
        }
        List<RosterSeed> rosters = request.rosters() == null ? List.of() : request.rosters();
        for (RosterSeed seed : rosters) {
            if (seed == null) {
                continue;
            }
            fakeDingTalk.setHomeSchoolClassRoster(
                    seed.classDeptId(),
                    seed.studentCount() == null ? 0 : seed.studentCount(),
                    seed.headTeacherUserIds() == null ? List.of() : seed.headTeacherUserIds());
        }
        return OK;
    }

    private HomeSchoolDeptType deptType(String value) {
        if (!StringUtils.hasText(value)) {
            throw ApiException.badRequest("deptType 不能为空");
        }
        try {
            return HomeSchoolDeptType.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw ApiException.badRequest("不支持的 deptType: " + value);
        }
    }

    public record AddUserRequest(
            Long departmentId, String userId, String name, String mobile, String jobNumber, String title) {}

    public record HomeSchoolSeedRequest(
            List<DepartmentSeed> departments, List<RosterSeed> rosters) {}

    public record DepartmentSeed(
            Long deptId, String name, String deptType, Long parentDeptId) {}

    public record RosterSeed(
            Long classDeptId, Integer studentCount, List<String> headTeacherUserIds) {}
}
