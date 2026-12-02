package com.paiban.integration.dingtalk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.paiban.integration.domain.DingHomeSchoolClassRoster;
import com.paiban.integration.domain.DingHomeSchoolDept;
import com.paiban.integration.domain.HomeSchoolDeptType;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Deterministic home-school tree used by offline tests and E2E. */
class FakeDingTalkClientHomeSchoolTest {

    @Test
    void buildersExposeDepartmentsByParentInInsertionOrder() {
        FakeDingTalkClient client = new FakeDingTalkClient();
        client.addHomeSchoolDepartment(100L, "小学部", HomeSchoolDeptType.CAMPUS, null)
                .addHomeSchoolDepartment(101L, "一年级", HomeSchoolDeptType.GRADE, 100L)
                .addHomeSchoolDepartment(102L, "二年级", HomeSchoolDeptType.GRADE, 100L)
                .addHomeSchoolDepartment(103L, "一班", HomeSchoolDeptType.CLASS, 101L);

        assertThat(client.listHomeSchoolDepartments(null)).containsExactly(
                new DingHomeSchoolDept(100L, "小学部", HomeSchoolDeptType.CAMPUS, null));
        assertThat(client.listHomeSchoolDepartments(100L)).containsExactly(
                new DingHomeSchoolDept(101L, "一年级", HomeSchoolDeptType.GRADE, 100L),
                new DingHomeSchoolDept(102L, "二年级", HomeSchoolDeptType.GRADE, 100L));
        assertThat(client.listHomeSchoolDepartments(103L)).isEmpty();
    }

    @Test
    void rosterBuilderReturnsTheConfiguredRosterOrAnEmptyOne() {
        FakeDingTalkClient client = new FakeDingTalkClient();
        client.setHomeSchoolClassRoster(103L, 42, List.of("teacher-1"));

        assertThat(client.getHomeSchoolClassRoster(103L))
                .isEqualTo(new DingHomeSchoolClassRoster(103L, 42, List.of("teacher-1")));
        assertThat(client.getHomeSchoolClassRoster(999L))
                .isEqualTo(new DingHomeSchoolClassRoster(999L, 0, List.of()));
    }

    @Test
    void failureModeMakesBothHomeSchoolReadsThrow() {
        FakeDingTalkClient client = new FakeDingTalkClient();
        DingTalkApiException failure = new DingTalkApiException(
                "读取家校通讯录", 60011, 0, "no permission");
        client.failHomeSchool(failure);

        assertThatThrownBy(() -> client.listHomeSchoolDepartments(null)).isSameAs(failure);
        assertThatThrownBy(() -> client.getHomeSchoolClassRoster(1L)).isSameAs(failure);
    }

    @Test
    void resetToDefaultClearsHomeSchoolTreeRostersAndFailure() {
        FakeDingTalkClient client = new FakeDingTalkClient();
        client.addHomeSchoolDepartment(100L, "小学部", HomeSchoolDeptType.CAMPUS, null)
                .setHomeSchoolClassRoster(103L, 42, List.of("teacher-1"))
                .failHomeSchool(new DingTalkApiException("读取家校通讯录", 60011, 0, null));

        client.resetToDefault();

        assertThat(client.listHomeSchoolDepartments(null)).isEmpty();
        assertThat(client.getHomeSchoolClassRoster(103L))
                .isEqualTo(new DingHomeSchoolClassRoster(103L, 0, List.of()));
    }
}
