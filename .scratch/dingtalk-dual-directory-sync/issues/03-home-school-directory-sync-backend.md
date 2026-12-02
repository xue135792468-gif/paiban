# 03: 家校通讯录只读预演与显式确认落库后端服务

**What to build:** 实现家校通讯录同步的核心规划器与事务写入服务（`HomeSchoolSyncPlanner`、`HomeSchoolSyncService`）及接口 `POST /api/integrations/dingtalk/home-school/sync/preview`、`POST /api/integrations/dingtalk/home-school/sync/confirm`，支持显式绑定目标学期、层级识别学段/年级/行政班、统计有效学生人数写入 `AdminClass.studentCount`、按 `dingtalk_user_id` 匹配本地教师关联班主任并触发 `HomeroomChangedEvent` 同步班主任规则分组、幂等创建/更新且绝不删除本地已有班级，并对未命中班主任与家校权限不足给出友好提示。

**Blocked by:** 02

**Status:** ready-for-agent

参考：[正式规格](../spec.md)、[ADR-0041](../../../docs/adr/0041-dingtalk-dual-directory-sync-and-preview-polish.md)、[ADR-0011](../../../docs/adr/0011-semester-data-isolation.md)、[ADR-0038](../../../docs/adr/0038-course-weekly-hours-and-teaching-matrix.md)

## Scope

- 家校同步规划与落库：`com.paiban.integration.org.HomeSchoolSyncPlanner`、`HomeSchoolSyncService`、`HomeSchoolSyncPreview`、`HomeSchoolSyncResult`
- Web 接口与 DTO：`IntegrationController.java`、`HomeSchoolSyncDtos.java`（受 `Permissions.INTEGRATION_MANAGE` 保护）
- 后端集成测试：新增 `HomeSchoolDirectorySyncIntegrationTest.java`
- 不在范围：前端预演弹窗与设置页按钮（见票 04）

## Acceptance criteria

- [ ] 新增 `POST /api/integrations/dingtalk/home-school/sync/preview` 与 `POST /api/integrations/dingtalk/home-school/sync/confirm`（均要求 `Permissions.INTEGRATION_MANAGE`）；两接口均校验 `semesterId` 必填且对应有效学期（缺失或不存在返回 400）。
- [ ] `preview` 严格只读（不写 `grade`、`admin_class`、`teaching_class` 与 `audit_log`）：递归遍历家校部门树，将 `GRADE` 节点及其子树下的 `CLASS` 节点归组，拉取各班 `studentCount`（不落库学生与家长个人明细）与班主任 `userid`；优先按 `(semesterId, dingtalkDeptId)`、次选按 `(semesterId, name)` 匹配本地年级与班级，标注 `CREATE` / `UPDATE` / `UNCHANGED`；当班主任 `userid` 在本地未删除教师中未命中时，标记 `HEAD_TEACHER_NOT_FOUND` 黄色提醒并允许继续选择导入（确认后班主任暂空）。
- [ ] `confirm` 接收 `semesterId` 与 `selectedClassDeptIds`：重新拉取家校目录并在单事务（持有 `SchoolDataWriteLock`）中按勾选集合幂等创建或更新年级、行政班（同步创建对应 `TeachingClass`）、`studentCount`、`headTeacherId` 与 `dingtalkDeptId`；当任一班级 `headTeacherId` 或所属年级变更时发布 `HomeroomChangedEvent`，验证「班主任」及「{年级名}班主任」规则分组同步更新；**绝不删除**未出现在本次家校目录中的本地已有年级或行政班；写入 `DINGTALK_HOME_SCHOOL_SYNC` 审计日志。
- [ ] 当钉钉返回家校权限未开通异常时，`preview` 返回 `success = false` 与清晰中文权限开通指引，不抛出 500，且完全不影响内部教职工同步与免登/通知。
- [ ] 后端集成测试覆盖全量同步、学期隔离、二次幂等更新（含改名后按 `dingtalkDeptId` 命中）、本地手工班级不被删除、缺失班主任标黄提醒、班主任规则分组自动联动及权限缺失降级，全部通过。
