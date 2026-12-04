package com.paiban.foundation.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "teacher")
@Getter
@Setter
@NoArgsConstructor
public class Teacher {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(name = "employee_no", length = 50)
    private String employeeNo;

    @Column(length = 30)
    private String phone;

    @Column(length = 120)
    private String email;

    @Column(length = 100)
    private String subject;

    /** 钉钉职位原文（例如「教务主任」「语文教师」）；本身不决定排课资格。 */
    @Column(name = "position_name", length = 100)
    private String position;

    /** 任课教师进排课候选；行政人员只保留在教师管理页。 */
    @Enumerated(EnumType.STRING)
    @Column(name = "staff_type", nullable = false, length = 20)
    private StaffType staffType = StaffType.TEACHER;

    @Column(name = "dingtalk_user_id", length = 100)
    private String dingtalkUserId;

    @Column(nullable = false)
    private boolean active = true;

    @Column(nullable = false)
    private boolean placeholder = false;

    /** 软删除标记：行仍在库中，删除/恢复只切换这个字段。 */
    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();
}
