# 04: 家校通讯录同步前端预演界面与排课流程总控台联动

**What to build:** 在设置页钉钉集成卡片内接入「同步家校年级与班级」入口（含目标学期选择器与独立组件 `HomeSchoolSyncPreview.vue`，支持按年级/班级勾选、展示学生人数、班主任匹配状态及缺失班主任黄色提醒），同时在后端 `SchedulingPipelineService` 的「组织与教师」诊断项中，当学校已启用钉钉集成时提供直达钉钉同步设置的快捷引导入口。

**Blocked by:** 01, 03

**Status:** ready-for-agent

参考：[正式规格](../spec.md)、[ADR-0041](../../../docs/adr/0041-dingtalk-dual-directory-sync-and-preview-polish.md)

## Scope

- 前端 API 与类型：`frontend/src/api/integration.ts`
- 前端设置与家校预演组件：`frontend/src/components/HomeSchoolSyncPreview.vue`、`frontend/src/components/settings/DingtalkIntegrationActions.vue`、`frontend/src/views/SettingsView.vue`
- 排课流程总控台联动：`backend/src/main/java/com/paiban/onboarding/service/SchedulingPipelineService.java`（注入 `SettingsService`，仅在 `dingtalkEnabled()` 时为缺失组织/教师诊断项补充直达 `/settings/general#dingtalk-integration` 的操作或元数据）及前端 `PipelineDiagnosticsPanel.vue`（如有次要动作按钮展示）
- 测试：前端 Vitest 单测（`HomeSchoolSyncPreview.spec.ts`）与后端 `SchedulingPipelineIntegrationTest.java` 补充钉钉已启用/未启用对比用例
- 不在范围：全量 Playwright E2E 回归与验收收口（见票 05）

## Acceptance criteria

- [ ] 设置页钉钉集成卡片提供「预演家校通讯录」入口，默认选中当前激活学期并允许切换目标学期；点击后调用 `POST /api/integrations/dingtalk/home-school/sync/preview`，由独立组件 `HomeSchoolSyncPreview.vue` 展示扫描统计、权限错误提示或按年级分组的班级预演表（含班级名称、动作标签、学生人数、匹配到的班主任姓名及「班主任尚未导入本地教师库」黄色提示标签）。
- [ ] `HomeSchoolSyncPreview.vue` 支持按年级全选/取消勾选或逐班勾选要同步的行政班，确认按钮实时显示已选班级数；点击确认后调用 `POST /api/integrations/dingtalk/home-school/sync/confirm`，展示同步结果汇总并刷新同步日志。
- [ ] `SchedulingPipelineService` 在阶段 1（`foundation`）检测到缺失年级、行政班或教师且 `settings.dingtalkEnabled()` 为 `true` 时，为对应诊断项补充直达 `/settings/general#dingtalk-integration` 的引导入口（「前往钉钉同步」）；钉钉未启用时不出现该入口，保持既有默认行为不变。
- [ ] 所有改动与新增 SFC（`SettingsView.vue`、`DingtalkIntegrationActions.vue`、`HomeSchoolSyncPreview.vue`、`PipelineDiagnosticsPanel.vue`）均严格不超过 600 行，遵循 `CODING_STANDARDS.md`（相邻 `<el-tag>` 加 `disable-transitions` 与 `:key`），Vitest 单测与后端测试全部通过。
