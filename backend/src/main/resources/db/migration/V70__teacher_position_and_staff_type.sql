-- 钉钉教师同步：记录钉钉返回的职位，并区分任课教师与行政人员。
-- 列名用 position_name 而不是 position：POSITION 是 SQL 标准函数名，避免方言歧义。
-- 既有教师默认 TEACHER，迁移不会把任何人排除出排课候选。
ALTER TABLE teacher ADD COLUMN position_name VARCHAR(100);
ALTER TABLE teacher ADD COLUMN staff_type VARCHAR(20) NOT NULL DEFAULT 'TEACHER';
