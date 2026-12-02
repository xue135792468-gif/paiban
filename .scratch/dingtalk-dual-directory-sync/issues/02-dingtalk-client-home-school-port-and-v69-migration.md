# 02: 家校通讯录客户端端口扩展与 V69 外部部门 ID 迁移

**What to build:** 新增兼容 PostgreSQL 与 H2 2.3 的 Flyway 增量迁移 `V69__dingtalk_home_school_external_ids.sql`（为 `grade` 与 `admin_class` 增加可空 `dingtalk_dept_id` 列及学期内唯一索引，并在软删除时清理外部 ID），并扩展 `DingTalkClient`、`HttpDingTalkClient`、`FakeDingTalkClient` 与 `DingTalkApiException`，提供家校部门树与班级花名册统计（学生人数与班主任 `userid`）读取能力及家校权限缺失错误识别。

**Blocked by:** None (can start immediately)

**Status:** ready-for-agent

参考：[正式规格](../spec.md)、[ADR-0041](../../../docs/adr/0041-dingtalk-dual-directory-sync-and-preview-polish.md)

## Scope

- 数据库与实体：`backend/src/main/resources/db/migration/V69__dingtalk_home_school_external_ids.sql`、`Grade.java`、`AdminClass.java`、`GradeRepository.java`、`AdminClassRepository.java`（及软删除清理处 `DeletionService` / `FoundationService`）
- 钉钉家校端口与实现：`DingTalkClient.java`、`HttpDingTalkClient.java`、`FakeDingTalkClient.java`、`DingTalkApiException.java`、新增域记录 `HomeSchoolDeptType` / `DingHomeSchoolDept` / `DingHomeSchoolClassRoster`
- 后端单元测试与 HTTP stub 测试：`HttpDingTalkClientTest.java`、`FakeDingTalkClient` 测试与 `V69` 迁移验证
- 不在范围：家校同步预演/确认业务服务与接口（见票 03）、前端设置页面（见票 04）

## Acceptance criteria

- [ ] 新增 `V69__dingtalk_home_school_external_ids.sql`：为 `grade` 与 `admin_class` 添加 `dingtalk_dept_id BIGINT` 可空列，并建立兼容 PostgreSQL 与 H2 2.3 的标准唯一索引 `uk_grade_semester_dingtalk_dept (semester_id, dingtalk_dept_id)` 与 `uk_class_semester_dingtalk_dept (semester_id, dingtalk_dept_id)`（不使用 H2 不支持的 `WHERE` 子句）；软删除年级或行政班时清空 `dingtalk_dept_id`，避免后续重新同步冲突。
- [ ] `DingTalkClient` 新增 `listHomeSchoolDepartments(Long superId)` 与 `getHomeSchoolClassRoster(long classDeptId)`；`HttpDingTalkClient` 正确调用钉钉家校部门列表与班级成员列表接口，统计去重学生总数作为 `studentCount` 并提取班主任 `userid` 列表，且严格遵守 `CODING_STANDARDS.md`（不打印或透传 `access_token` 明文）。
- [ ] `DingTalkApiException` 新增 `isHomeSchoolPermissionDenied()`，当家校接口返回未授权错误码时生成清晰的中文权限开通指引（「钉钉家校通讯录权限未开通，请在钉钉开放平台为当前应用勾选『家校通讯录』读取权限后重试」）。
- [ ] `FakeDingTalkClient` 提供确定性的内存家校部门树与班级成员构建器（`addHomeSchoolDepartment`、`setHomeSchoolClassRoster`、`failHomeSchool`），并在 `resetToDefault()` 中重置状态，确保离线单测与 E2E 可完整模拟家校树、缺失班主任与权限异常。
- [ ] 后端 `HttpDingTalkClientTest` 与迁移测试全部通过。
