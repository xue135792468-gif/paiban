package com.paiban.foundation.web;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.paiban.common.web.StrictIntegerDeserializer;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;

public final class FoundationDtos {

    private FoundationDtos() {}

    public record TeacherDto(Long id, String name, String employeeNo, String phone, String email,
                             String subject, String position, String staffType, boolean active,
                             String dingtalkUserId, String bindingStatus, boolean placeholder) {
        public TeacherDto(Long id, String name, String employeeNo, String phone, String email,
                          String subject, boolean active, String dingtalkUserId,
                          String bindingStatus, boolean placeholder) {
            this(id, name, employeeNo, phone, email, subject, null, "TEACHER", active,
                    dingtalkUserId, bindingStatus, placeholder);
        }

        public TeacherDto(Long id, String name, String employeeNo, String phone, String email,
                          String subject, boolean active, String dingtalkUserId,
                          String bindingStatus) {
            this(id, name, employeeNo, phone, email, subject, active, dingtalkUserId, bindingStatus, false);
        }
    }

    public record TeacherOptionDto(Long id, String name, String subject, boolean placeholder) {
        public TeacherOptionDto(Long id, String name, String subject) {
            this(id, name, subject, false);
        }
    }

    public record SaveTeacherRequest(@NotBlank(message = "姓名不能为空") @Size(max = 100) String name,
                                     @Size(max = 50) String employeeNo,
                                     @Size(max = 30) String phone,
                                     @Size(max = 120) String email,
                                     @Size(max = 100) String subject,
                                     @Size(max = 100) String position,
                                     @Size(max = 20) String staffType,
                                     Boolean active,
                                     @Size(max = 100) String dingtalkUserId,
                                     Boolean placeholder) {
        public SaveTeacherRequest(String name, String employeeNo, String phone, String email,
                                  String subject, Boolean active, String dingtalkUserId,
                                  Boolean placeholder) {
            this(name, employeeNo, phone, email, subject, null, null, active, dingtalkUserId, placeholder);
        }

        public SaveTeacherRequest(String name, String employeeNo, String phone, String email,
                                  String subject, Boolean active, String dingtalkUserId) {
            this(name, employeeNo, phone, email, subject, active, dingtalkUserId, null);
        }
    }

    public record CourseDto(Long id, String name, String subject, boolean allowConsecutive,
                            String color, boolean active, Integer weeklyHours) {}

    public record SaveCourseRequest(@NotBlank(message = "课程名称不能为空") @Size(max = 100) String name,
                                    @Size(max = 100) String subject,
                                    Boolean allowConsecutive,
                                    @Size(max = 20) String color,
                                    @Min(1) @Max(20)
                                    @JsonDeserialize(using = StrictIntegerDeserializer.class)
                                    Integer weeklyHours) {}

    public record GradeDto(Long id, String name, int sortOrder, boolean active) {}

    public record SaveGradeRequest(@NotBlank(message = "年级名称不能为空") @Size(max = 100) String name,
                                   Integer sortOrder) {}

    public record ClassDto(Long id, String name, Long gradeId, String gradeName, Long headTeacherId,
                           String headTeacherName, int studentCount, Long teachingClassId,
                           boolean active) {}

    public record SaveClassRequest(@NotNull(message = "年级不能为空") Long gradeId,
                                   @NotBlank(message = "班级名称不能为空") @Size(max = 100) String name,
                                   Long headTeacherId,
                                   @Positive Integer studentCount) {}

    public record AuditLogDto(Long id, String actor, String action, String entityType, String detail,
                              int successRows, int failedRows, Instant createdAt) {}
}
