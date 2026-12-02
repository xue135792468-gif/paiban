package com.paiban.integration.org;

import com.paiban.foundation.domain.Teacher;
import com.paiban.foundation.domain.TeacherRepository;
import com.paiban.integration.domain.DingUser;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Fixed matching order for DingTalk users: {@code dingtalk_user_id} -> employee
 * number -> phone. Names are deliberately not used here; an ambiguous name match is
 * surfaced for confirmation by the caller instead of being merged automatically.
 */
@Component
public class DingTalkTeacherMatcher {

    /** Which key produced the match; the preview shows it on every MERGE row. */
    public enum MatchBasis {
        DINGTALK_USER_ID,
        EMPLOYEE_NO,
        PHONE
    }

    public record MatchResult(Teacher teacher, MatchBasis basis) {}

    private final TeacherRepository teachers;

    public DingTalkTeacherMatcher(TeacherRepository teachers) {
        this.teachers = teachers;
    }

    /** Compatibility entry point for callers that only need the teacher. */
    public Optional<Teacher> match(DingUser user) {
        return matchWithBasis(user).map(MatchResult::teacher);
    }

    public Optional<MatchResult> matchWithBasis(DingUser user) {
        if (user == null) {
            return Optional.empty();
        }
        if (StringUtils.hasText(user.userId())) {
            Optional<Teacher> byDingtalkId = teachers.findByDingtalkUserId(user.userId());
            if (byDingtalkId.isPresent()) {
                return Optional.of(new MatchResult(byDingtalkId.get(), MatchBasis.DINGTALK_USER_ID));
            }
        }
        if (StringUtils.hasText(user.jobNumber())) {
            Optional<Teacher> byEmployeeNo = teachers.findByEmployeeNo(user.jobNumber());
            if (byEmployeeNo.isPresent()) {
                return Optional.of(new MatchResult(byEmployeeNo.get(), MatchBasis.EMPLOYEE_NO));
            }
        }
        if (StringUtils.hasText(user.mobile())) {
            return teachers.findByPhone(user.mobile())
                    .map(teacher -> new MatchResult(teacher, MatchBasis.PHONE));
        }
        return Optional.empty();
    }
}
