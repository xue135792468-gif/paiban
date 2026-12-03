package com.paiban.integration.web;

import com.paiban.foundation.domain.AdminPositionClassifier;
import com.paiban.integration.org.DingTalkMergeRules;
import com.paiban.integration.org.DingTalkSyncPlan;
import com.paiban.integration.org.DingTalkSyncPlan.Category;
import com.paiban.integration.org.DingTalkSyncPlan.FieldChange;
import com.paiban.integration.org.DingTalkSyncPlan.Item;
import com.paiban.integration.org.DingTalkDeactivationPlanner;
import com.paiban.integration.org.DingTalkSyncPreview;
import com.paiban.integration.org.DingTalkTeacherMatcher.MatchBasis;
import com.paiban.integration.domain.DingDepartment;
import com.paiban.integration.domain.DingUser;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Wire format of the DingTalk sync preview and confirm flow. */
public final class DingTalkSyncDtos {

    private DingTalkSyncDtos() {}

    public record SyncPreviewDto(
            boolean success,
            String message,
            int departmentsScanned,
            int usersScanned,
            int skippedDepartments,
            int failedDepartments,
            long elapsedMs,
            List<String> skippedDepartmentNames,
            SummaryDto summary,
            List<DepartmentGroupDto> departments,
            boolean scanComplete,
            String deactivationWarning,
            List<DeactivationCandidateDto> deactivations) {}

    /** 票 04：预演里的「将停用」候选；confirm 会按 {@code accountId} 明确选择。 */
    public record DeactivationCandidateDto(
            Long accountId,
            String accountName,
            String displayName,
            Long teacherId,
            String teacherName,
            String dingtalkUserId) {}

    public record SummaryDto(long create, long merge, long suspected, long skip) {}

    public record DepartmentGroupDto(Long departmentId, String department, List<SyncItemDto> items) {}

    public record SyncItemDto(
            String userId,
            String name,
            String employeeNo,
            String phone,
            String position,
            String staffType,
            List<String> departments,
            List<Long> departmentIds,
            List<DepartmentRefDto> departmentRefs,
            boolean active,
            String category,
            String reason,
            Long matchedTeacherId,
            String matchedTeacherName,
            List<FieldChangeDto> fills,
            List<FieldChangeDto> conflicts,
            List<CandidateDto> candidates,
            String matchBasis,
            String matchBasisLabel) {}

    /** Department identity as a pair; keeps same-named siblings distinguishable. */
    public record DepartmentRefDto(Long id, String name) {}

    public record FieldChangeDto(String field, String label, String localValue, String remoteValue) {}

    public record CandidateDto(Long id, String name, String employeeNo, String phone) {}

    /**
     * Selection sent to the preview and confirm endpoints. All fields are optional:
     * an empty body means "everything readable, no suspected merges, no account deactivation".
     */
    public record ConfirmRequest(
            List<String> excludedDepartments,
            List<Long> excludedDepartmentIds,
            List<String> excludedUserIds,
            List<SuspectedDecisionDto> suspectedDecisions,
            List<DeactivationSelectionDto> deactivationSelections) {
        public ConfirmRequest(
                List<String> excludedDepartments,
                List<String> excludedUserIds,
                List<SuspectedDecisionDto> suspectedDecisions) {
            this(excludedDepartments, List.of(), excludedUserIds, suspectedDecisions, List.of());
        }

        public ConfirmRequest(
                List<String> excludedDepartments,
                List<String> excludedUserIds,
                List<SuspectedDecisionDto> suspectedDecisions,
                List<DeactivationSelectionDto> deactivationSelections) {
            this(excludedDepartments, List.of(), excludedUserIds, suspectedDecisions, deactivationSelections);
        }
    }

    public record DeactivationSelectionDto(Long accountId, Long teacherId, String dingtalkUserId) {}

    /** {@code action} is MERGE, CREATE or SKIP; MERGE requires {@code teacherId}. */
    public record SuspectedDecisionDto(String userId, String action, Long teacherId) {}

    public static SyncPreviewDto from(DingTalkSyncPreview preview) {
        DingTalkSyncPlan plan = preview.plan();
        Map<GroupKey, List<SyncItemDto>> grouped = new LinkedHashMap<>();
        for (Item item : plan.items()) {
            DingUser user = item.user();
            GroupKey key = new GroupKey(user.primaryDepartmentId(), groupName(user));
            grouped.computeIfAbsent(key, ignored -> new ArrayList<>()).add(item(item));
        }
        List<DepartmentGroupDto> departments = grouped.entrySet().stream()
                .map(entry -> new DepartmentGroupDto(
                        entry.getKey().departmentId(), entry.getKey().department(), entry.getValue()))
                .toList();
        return new SyncPreviewDto(
                preview.success(),
                preview.message(),
                preview.departmentsScanned(),
                preview.usersScanned(),
                preview.skippedDepartments(),
                preview.failedDepartments(),
                preview.elapsedMs(),
                preview.skippedDepartmentDetails().stream().map(DingDepartment::name).toList(),
                new SummaryDto(
                        plan.count(Category.CREATE),
                        plan.count(Category.MERGE),
                        plan.count(Category.SUSPECTED),
                        plan.count(Category.SKIP)),
                departments,
                preview.scanComplete(),
                preview.deactivationWarning(),
                preview.deactivations().stream()
                        .map(DingTalkSyncDtos::deactivation)
                        .toList());
    }

    private static DeactivationCandidateDto deactivation(DingTalkDeactivationPlanner.Candidate candidate) {
        return new DeactivationCandidateDto(
                candidate.accountId(),
                candidate.accountName(),
                candidate.displayName(),
                candidate.teacherId(),
                candidate.teacherName(),
                candidate.dingtalkUserId());
    }

    private static String groupName(DingUser user) {
        String department = user.primaryDepartmentName();
        return department == null || department.isBlank() ? "未分组" : department;
    }

    /**
     * 只标出「这次会变成行政人员」的行，避免把已有职位冲突的 MERGE 行误标成行政。
     * CREATE 行按远程职位判定，MERGE 行看补齐项里是否包含人员类型。
     */
    private static String staffType(Item item) {
        if (item.category() == Category.CREATE) {
            return AdminPositionClassifier.isAdminPosition(item.user().title()) ? "ADMIN" : null;
        }
        boolean upgrades = item.fills().stream()
                .anyMatch(change -> DingTalkMergeRules.STAFF_TYPE.equals(change.field()));
        return upgrades ? "ADMIN" : null;
    }

    private static SyncItemDto item(Item item) {
        DingUser user = item.user();
        return new SyncItemDto(
                user.userId(),
                user.name(),
                user.jobNumber(),
                user.mobile(),
                user.title(),
                staffType(item),
                user.departmentNames(),
                user.departmentRefs().stream()
                        .map(DingUser.DepartmentRef::id)
                        .filter(java.util.Objects::nonNull)
                        .toList(),
                user.departmentRefs().stream()
                        .map(ref -> new DepartmentRefDto(ref.id(), ref.name()))
                        .toList(),
                user.active(),
                item.category().name(),
                item.reason(),
                item.matchedTeacherId(),
                item.matchedTeacherName(),
                item.fills().stream().map(DingTalkSyncDtos::change).toList(),
                item.conflicts().stream().map(DingTalkSyncDtos::change).toList(),
                item.candidates().stream()
                        .map(candidate -> new CandidateDto(
                                candidate.id(), candidate.name(), candidate.employeeNo(), candidate.phone()))
                        .toList(),
                item.matchBasis() == null ? null : item.matchBasis().name(),
                matchBasisLabel(item.matchBasis()));
    }

    private static String matchBasisLabel(MatchBasis basis) {
        if (basis == null) {
            return null;
        }
        return switch (basis) {
            case DINGTALK_USER_ID -> "匹配钉钉 UserID";
            case EMPLOYEE_NO -> "匹配工号";
            case PHONE -> "匹配手机号";
        };
    }

    /** Same id means the same department even when two siblings share a display name. */
    private record GroupKey(Long departmentId, String department) {}

    private static FieldChangeDto change(FieldChange change) {
        return new FieldChangeDto(
                change.field(), change.label(), change.localValue(), change.remoteValue());
    }
}
