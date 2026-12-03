package com.paiban.integration.org;

import static org.assertj.core.api.Assertions.assertThat;

import com.paiban.foundation.domain.AdminPositionClassifier;
import com.paiban.foundation.domain.StaffType;
import com.paiban.foundation.domain.Teacher;
import com.paiban.integration.domain.DingUser;
import com.paiban.integration.org.DingTalkSyncPlan.FieldChange;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 职位与人员类型的纯规则：不连数据库、不连钉钉。 */
class DingTalkMergeRulesTest {

    private final DingTalkMergeRules rules = new DingTalkMergeRules();

    @Test
    void aSubjectTitleOnlyFillsThePosition() {
        Teacher teacher = teacher();
        DingUser user = user("语文教师");

        assertThat(rules.fills(teacher, user)).extracting(FieldChange::field)
                .contains(DingTalkMergeRules.POSITION)
                .doesNotContain(DingTalkMergeRules.STAFF_TYPE);

        rules.apply(teacher, user);

        assertThat(teacher.getPosition()).isEqualTo("语文教师");
        assertThat(teacher.getStaffType()).isEqualTo(StaffType.TEACHER);
    }

    @Test
    void anAdministrativeTitleFillsPositionAndStaffType() {
        Teacher teacher = teacher();
        DingUser user = user("教务主任");

        assertThat(rules.fills(teacher, user)).extracting(FieldChange::field)
                .contains(DingTalkMergeRules.POSITION, DingTalkMergeRules.STAFF_TYPE);

        rules.apply(teacher, user);

        assertThat(teacher.getPosition()).isEqualTo("教务主任");
        assertThat(teacher.getStaffType()).isEqualTo(StaffType.ADMIN);
    }

    @Test
    void homeroomDutyIsNotAnAdministrativePost() {
        assertThat(AdminPositionClassifier.classify("班主任")).isEqualTo(StaffType.TEACHER);
        assertThat(AdminPositionClassifier.classify("备课组长")).isEqualTo(StaffType.TEACHER);
        assertThat(AdminPositionClassifier.classify("语文教师")).isEqualTo(StaffType.TEACHER);
        assertThat(AdminPositionClassifier.classify("年级主任")).isEqualTo(StaffType.ADMIN);
        assertThat(AdminPositionClassifier.classify("副校长")).isEqualTo(StaffType.ADMIN);
        assertThat(AdminPositionClassifier.classify(null)).isEqualTo(StaffType.TEACHER);
    }

    @Test
    void anExistingPositionIsAConflictAndIsNeverOverwritten() {
        Teacher teacher = teacher();
        teacher.setPosition("语文教师");
        DingUser user = user("教务主任");

        assertThat(rules.fills(teacher, user)).extracting(FieldChange::field)
                .doesNotContain(DingTalkMergeRules.POSITION, DingTalkMergeRules.STAFF_TYPE);
        assertThat(rules.conflicts(teacher, user)).extracting(FieldChange::field)
                .contains(DingTalkMergeRules.POSITION);

        rules.apply(teacher, user);

        assertThat(teacher.getPosition()).isEqualTo("语文教师");
        assertThat(teacher.getStaffType()).isEqualTo(StaffType.TEACHER);
    }

    @Test
    void aManuallyMarkedAdministratorIsNotDowngradedByASubjectTitle() {
        Teacher teacher = teacher();
        teacher.setStaffType(StaffType.ADMIN);

        rules.apply(teacher, user("语文教师"));

        assertThat(teacher.getPosition()).isEqualTo("语文教师");
        assertThat(teacher.getStaffType()).isEqualTo(StaffType.ADMIN);
    }

    private Teacher teacher() {
        Teacher teacher = new Teacher();
        teacher.setName("王老师");
        return teacher;
    }

    private DingUser user(String title) {
        return new DingUser(
                "dd-1", "王老师", "13800000001", null, "EMP1", title, true, List.of(), List.of());
    }
}
