# 01: 内部通讯录预演防误操作收口与工作通知探针

**What to build:** 收口内部教职工通讯录同步预演的防误操作体验债（在预演表中展示「补齐」条目的具体匹配依据 `MatchBasis`、限制「全部合并同名教师」仅作用于唯一候选条目、将部门 ID 贯通预演分组与排除请求、采用真实根部门名称），并新增工作通知发送测试探针接口及设置页交互按钮，使超级管理员可在部署前直接验证 `AgentId` 通知通道。

**Blocked by:** None (can start immediately)

**Status:** ready-for-agent

参考：[正式规格](../spec.md)、[ADR-0041](../../../docs/adr/0041-dingtalk-dual-directory-sync-and-preview-polish.md)、[ADR-0024](../../../docs/adr/0024-dingtalk-sync-preview-and-merge.md)

## Scope

- 内部通讯录匹配与预演模型：`DingTalkTeacherMatcher.java`、`DingUser.java`、`DingTalkClient.java`、`HttpDingTalkClient.java`、`FakeDingTalkClient.java`、`DingTalkDirectoryLoader.java`、`DingTalkSyncPlan.java`、`DingTalkSyncPlanner.java`、`DingTalkSyncDecisions.java`、`DingTalkSyncDtos.java`
- 工作通知探针与控制器：`IntegrationController.java`、`IntegrationDtos.java`（及 `DingTalkWorkNotificationProbeService` 若拆出独立服务）
- 前端设置与预演组件：`frontend/src/api/integration.ts`、`frontend/src/components/DingTalkSyncPreview.vue`、`frontend/src/components/settings/DingtalkIntegrationActions.vue`、`frontend/src/views/SettingsView.vue`
- 测试：后端匹配/预演/探针单元测试与集成测试、`DingTalkSyncPreview.spec.ts`
- 不在范围：家校通讯录接口读取与班级入库（见票 02、03、04）

## Acceptance criteria

- [ ] `DingTalkTeacherMatcher` 返回命中的具体 `MatchBasis`（`DINGTALK_USER_ID` / `EMPLOYEE_NO` / `PHONE`）；`SyncItemDto` 透出 `matchBasis` 与中文标签（`匹配钉钉 UserID` / `匹配工号` / `匹配手机号`），且 `DingTalkSyncPreview.vue` 在「补齐」行明确展示该依据。
- [ ] 预演页「全部合并同名教师」按钮仅在存在唯一候选的疑似同名条目（`category === 'SUSPECTED' && candidates.length === 1`）时显示，点击后仅批量设置唯一候选条目为 `MERGE`，存在 2 个及以上同名候选的条目保持 `SKIP` 并明确提示需逐条人工选择。
- [ ] `DepartmentGroupDto` 携带 `departmentId`，`ConfirmRequest` 与 `DingTalkSyncDecisions` 支持 `excludedDepartmentIds`（按部门 ID 排除，同时向后兼容 `excludedDepartments` 名称排除）；同名子部门在预演中按独立部门分组互不合并；根部门名称优先采用接口返回名称（默认回退「根部门」）。
- [ ] 新增 `POST /api/integrations/dingtalk/test-notification`（受 `Permissions.INTEGRATION_MANAGE` 保护）：校验集成已启用、`AgentId` 非空且当前登录管理员关联教师已绑定 `dingtalkUserId`（不满足返回 400 明确指引），调用 `DingTalkClient.sendWorkNotification` 发送测试工作通知，不写入业务表；设置页提供「发送测试通知」按钮并展示反馈。
- [ ] 改动后所有 SFC 均不超过 600 行，遵循 `CODING_STANDARDS.md`（使用 `StringUtils.hasText`，不输出敏感 Token），后端测试与 Vitest 单元测试全部通过。
