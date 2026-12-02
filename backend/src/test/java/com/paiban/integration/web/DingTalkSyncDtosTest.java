package com.paiban.integration.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.paiban.integration.domain.DingUser;
import com.paiban.integration.org.DingTalkSyncPlan;
import com.paiban.integration.org.DingTalkSyncPlan.Category;
import com.paiban.integration.org.DingTalkSyncPlan.Item;
import com.paiban.integration.org.DingTalkSyncPreview;
import com.paiban.integration.org.DingTalkTeacherMatcher.MatchBasis;
import com.paiban.integration.web.DingTalkSyncDtos.SyncItemDto;
import com.paiban.integration.web.DingTalkSyncDtos.SyncPreviewDto;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The wire shape keeps department identity and the specific match key visible. */
class DingTalkSyncDtosTest {

    @Test
    void sameNamedSubDepartmentsStayInSeparateGroups() {
        DingUser first = user("dd-1", "甲老师", 21L, "高一年级");
        DingUser second = user("dd-2", "乙老师", 22L, "高一年级");
        DingTalkSyncPlan plan = new DingTalkSyncPlan(
                List.of(item(first, MatchBasis.EMPLOYEE_NO), item(second, MatchBasis.PHONE)),
                List.of(),
                0);

        SyncPreviewDto dto = DingTalkSyncDtos.from(preview(plan));

        assertThat(dto.departments()).hasSize(2);
        assertThat(dto.departments()).extracting(group -> group.departmentId())
                .containsExactly(21L, 22L);
        assertThat(dto.departments()).extracting(group -> group.department())
                .containsExactly("高一年级", "高一年级");
    }

    @Test
    void exposesTheMatchBasisAndItsChineseLabel() {
        DingUser user = user("dd-1", "甲老师", 21L, "高一年级");
        DingTalkSyncPlan plan = new DingTalkSyncPlan(
                List.of(
                        item(user, MatchBasis.DINGTALK_USER_ID),
                        item(user, MatchBasis.EMPLOYEE_NO),
                        item(user, MatchBasis.PHONE)),
                List.of(),
                0);

        List<SyncItemDto> items = DingTalkSyncDtos.from(preview(plan)).departments().get(0).items();

        assertThat(items).extracting(SyncItemDto::matchBasis)
                .containsExactly("DINGTALK_USER_ID", "EMPLOYEE_NO", "PHONE");
        assertThat(items).extracting(SyncItemDto::matchBasisLabel)
                .containsExactly("匹配钉钉 UserID", "匹配工号", "匹配手机号");
    }

    @Test
    void leavesTheBasisNullWhenThereIsNoKeyMatch() {
        SyncItemDto item = DingTalkSyncDtos.from(preview(new DingTalkSyncPlan(
                        List.of(item(user("dd-1", "甲老师", 21L, "高一年级"), null)), List.of(), 0)))
                .departments().get(0).items().get(0);

        assertThat(item.matchBasis()).isNull();
        assertThat(item.matchBasisLabel()).isNull();
    }

    private DingUser user(String userId, String name, Long departmentId, String departmentName) {
        return new DingUser(
                userId, name, null, null, null, true,
                List.of(departmentName),
                List.of(new DingUser.DepartmentRef(departmentId, departmentName)));
    }

    private Item item(DingUser user, MatchBasis basis) {
        return new Item(
                user, Category.CREATE, "新增教师", null, null,
                List.of(), List.of(), List.of(), basis);
    }

    private DingTalkSyncPreview preview(DingTalkSyncPlan plan) {
        return new DingTalkSyncPreview(
                true, "预演完成", 1, plan.items().size(), 0, 0, 0,
                List.of(), plan, true, null, List.of());
    }
}
