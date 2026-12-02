package com.paiban.integration.org;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.paiban.foundation.domain.Teacher;
import com.paiban.foundation.domain.TeacherRepository;
import com.paiban.integration.domain.DingUser;
import com.paiban.integration.org.DingTalkTeacherMatcher.MatchBasis;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Matching order and the basis reported to the preview are one pure contract. */
class DingTalkTeacherMatcherTest {

    private final TeacherRepository teachers = mock(TeacherRepository.class);
    private final DingTalkTeacherMatcher matcher = new DingTalkTeacherMatcher(teachers);

    @Test
    void reportsTheDingtalkUserIdWhenItWinsOverOtherKeys() {
        Teacher byId = teacher(1, "钉钉命中");
        when(teachers.findByDingtalkUserId("dd-1")).thenReturn(Optional.of(byId));
        when(teachers.findByEmployeeNo("EMP1")).thenReturn(Optional.of(teacher(2, "工号命中")));
        when(teachers.findByPhone("13800000001")).thenReturn(Optional.of(teacher(3, "手机命中")));

        assertThat(matcher.matchWithBasis(user("dd-1", "EMP1", "13800000001")))
                .get()
                .satisfies(result -> {
                    assertThat(result.teacher().getId()).isEqualTo(1L);
                    assertThat(result.basis()).isEqualTo(MatchBasis.DINGTALK_USER_ID);
                });
    }

    @Test
    void reportsTheEmployeeNumberWhenTheUserIsNotBoundButTheJobNumberMatches() {
        Teacher byEmployeeNo = teacher(2, "工号命中");
        when(teachers.findByDingtalkUserId("dd-1")).thenReturn(Optional.empty());
        when(teachers.findByEmployeeNo("EMP1")).thenReturn(Optional.of(byEmployeeNo));

        assertThat(matcher.matchWithBasis(user("dd-1", "EMP1", "13800000001")))
                .get()
                .satisfies(result -> {
                    assertThat(result.teacher().getId()).isEqualTo(2L);
                    assertThat(result.basis()).isEqualTo(MatchBasis.EMPLOYEE_NO);
                });
        verify(teachers, never()).findByPhone(anyString());
    }

    @Test
    void reportsThePhoneWhenOnlyThePhoneMatches() {
        Teacher byPhone = teacher(3, "手机命中");
        when(teachers.findByDingtalkUserId("dd-1")).thenReturn(Optional.empty());
        when(teachers.findByEmployeeNo("EMP1")).thenReturn(Optional.empty());
        when(teachers.findByPhone("13800000001")).thenReturn(Optional.of(byPhone));

        assertThat(matcher.matchWithBasis(user("dd-1", "EMP1", "13800000001")))
                .get()
                .satisfies(result -> {
                    assertThat(result.teacher().getId()).isEqualTo(3L);
                    assertThat(result.basis()).isEqualTo(MatchBasis.PHONE);
                });
    }

    @Test
    void returnsEmptyWhenNoKeyMatches() {
        when(teachers.findByDingtalkUserId(anyString())).thenReturn(Optional.empty());
        when(teachers.findByEmployeeNo(anyString())).thenReturn(Optional.empty());
        when(teachers.findByPhone(anyString())).thenReturn(Optional.empty());

        assertThat(matcher.matchWithBasis(user("dd-1", "EMP1", "13800000001"))).isEmpty();
    }

    @Test
    void ignoresBlankKeysAndKeepsTheLegacyMatchContract() {
        Teacher byPhone = teacher(3, "手机命中");
        when(teachers.findByPhone("13800000001")).thenReturn(Optional.of(byPhone));

        DingUser blankKeys = new DingUser(" ", "王老师", "13800000001", null, " ");
        assertThat(matcher.match(blankKeys)).contains(byPhone);
        verify(teachers, never()).findByDingtalkUserId(anyString());
        verify(teachers, never()).findByEmployeeNo(anyString());
    }

    private DingUser user(String userId, String employeeNo, String phone) {
        return new DingUser(userId, "王老师", phone, null, employeeNo);
    }

    private Teacher teacher(long id, String name) {
        Teacher teacher = new Teacher();
        teacher.setId(id);
        teacher.setName(name);
        teacher.setActive(true);
        return teacher;
    }
}
