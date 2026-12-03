ALTER TABLE grade ADD COLUMN dingtalk_dept_id BIGINT;
ALTER TABLE admin_class ADD COLUMN dingtalk_dept_id BIGINT;

CREATE UNIQUE INDEX uk_grade_semester_dingtalk_dept
    ON grade (semester_id, dingtalk_dept_id);

CREATE UNIQUE INDEX uk_class_semester_dingtalk_dept
    ON admin_class (semester_id, dingtalk_dept_id);
