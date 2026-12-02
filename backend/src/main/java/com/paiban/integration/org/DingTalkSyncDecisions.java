package com.paiban.integration.org;

import com.paiban.common.web.ApiException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.util.StringUtils;

/**
 * What the administrator chose on the preview screen. An empty instance is the
 * safe default used by the one-click sync: everything readable is imported, and
 * same-name candidates are left untouched instead of being merged.
 */
public record DingTalkSyncDecisions(
        Set<String> excludedDepartments,
        Set<Long> excludedDepartmentIds,
        Set<String> excludedUserIds,
        Map<String, SuspectedDecision> suspectedDecisions,
        List<DeactivationSelection> deactivationSelections) {

    public enum Action {
        /** Merge the DingTalk user into an existing same-name teacher. */
        MERGE,
        /** The names collide but they are different people: create a new teacher. */
        CREATE,
        /** Leave the DingTalk user out of this run. */
        SKIP
    }

    public record SuspectedDecision(Action action, Long teacherId) {}

    /** Input form that names the DingTalk user the decision belongs to. */
    public record Decision(String userId, Action action, Long teacherId) {}

    /** The account and binding the administrator actually selected in this preview. */
    public record DeactivationSelection(Long accountId, Long teacherId, String dingtalkUserId) {}

    /** Legacy callers that only exclude departments by name. */
    public DingTalkSyncDecisions(
            Set<String> excludedDepartments,
            Set<String> excludedUserIds,
            Map<String, SuspectedDecision> suspectedDecisions) {
        this(excludedDepartments, Set.of(), excludedUserIds, suspectedDecisions, List.of());
    }

    public DingTalkSyncDecisions(
            Set<String> excludedDepartments,
            Set<String> excludedUserIds,
            Map<String, SuspectedDecision> suspectedDecisions,
            List<DeactivationSelection> deactivationSelections) {
        this(excludedDepartments, Set.of(), excludedUserIds, suspectedDecisions, deactivationSelections);
    }

    public DingTalkSyncDecisions(
            Set<String> excludedDepartments,
            Set<Long> excludedDepartmentIds,
            Set<String> excludedUserIds,
            Map<String, SuspectedDecision> suspectedDecisions) {
        this(excludedDepartments, excludedDepartmentIds, excludedUserIds, suspectedDecisions, List.of());
    }

    public DingTalkSyncDecisions {
        excludedDepartments = excludedDepartments == null ? Set.of() : Set.copyOf(excludedDepartments);
        excludedDepartmentIds =
                excludedDepartmentIds == null ? Set.of() : Set.copyOf(excludedDepartmentIds);
        excludedUserIds = excludedUserIds == null ? Set.of() : Set.copyOf(excludedUserIds);
        suspectedDecisions = suspectedDecisions == null ? Map.of() : Map.copyOf(suspectedDecisions);
        deactivationSelections = validateSelections(deactivationSelections);
    }

    private static List<DeactivationSelection> validateSelections(List<DeactivationSelection> selections) {
        if (selections == null) {
            return List.of();
        }
        Set<Long> accountIds = new HashSet<>();
        for (DeactivationSelection selection : selections) {
            if (selection == null || selection.accountId() == null || selection.accountId() <= 0
                    || selection.teacherId() == null || selection.teacherId() <= 0
                    || !StringUtils.hasText(selection.dingtalkUserId())) {
                throw ApiException.badRequest("停用选择必须包含有效的账号、教师和钉钉ID");
            }
            if (!accountIds.add(selection.accountId())) {
                throw ApiException.badRequest("同一账号不能重复选择停用");
            }
        }
        return List.copyOf(selections);
    }

    public static DingTalkSyncDecisions none() {
        return new DingTalkSyncDecisions(Set.of(), Set.of(), Set.of(), Map.of(), List.of());
    }

    public static DingTalkSyncDecisions of(
            List<String> excludedDepartments,
            List<String> excludedUserIds,
            List<Decision> suspectedDecisions) {
        return of(excludedDepartments, List.of(), excludedUserIds, suspectedDecisions, List.of());
    }

    public static DingTalkSyncDecisions of(
            List<String> excludedDepartments,
            List<String> excludedUserIds,
            List<Decision> suspectedDecisions,
            List<DeactivationSelection> deactivationSelections) {
        return of(excludedDepartments, List.of(), excludedUserIds, suspectedDecisions, deactivationSelections);
    }

    public static DingTalkSyncDecisions of(
            List<String> excludedDepartments,
            List<Long> excludedDepartmentIds,
            List<String> excludedUserIds,
            List<Decision> suspectedDecisions,
            List<DeactivationSelection> deactivationSelections) {
        Map<String, SuspectedDecision> decisions = new java.util.LinkedHashMap<>();
        if (suspectedDecisions != null) {
            for (Decision decision : suspectedDecisions) {
                if (decision != null && decision.userId() != null) {
                    decisions.put(decision.userId(), new SuspectedDecision(decision.action(), decision.teacherId()));
                }
            }
        }
        return new DingTalkSyncDecisions(
                clean(excludedDepartments),
                cleanIds(excludedDepartmentIds),
                clean(excludedUserIds),
                decisions,
                deactivationSelections);
    }

    private static Set<String> clean(List<String> values) {
        if (values == null) {
            return Set.of();
        }
        Set<String> cleaned = new java.util.LinkedHashSet<>();
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                cleaned.add(value);
            }
        }
        return Set.copyOf(cleaned);
    }

    private static Set<Long> cleanIds(List<Long> values) {
        if (values == null) {
            return Set.of();
        }
        Set<Long> cleaned = new java.util.LinkedHashSet<>();
        for (Long value : values) {
            if (value != null) {
                cleaned.add(value);
            }
        }
        return Set.copyOf(cleaned);
    }
}
