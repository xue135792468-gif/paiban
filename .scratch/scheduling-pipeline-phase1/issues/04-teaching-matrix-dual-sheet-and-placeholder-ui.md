# 04: 任课表双工作表预演交互与占位教师双路径前端闭环

**What to build:** 升级任课表导入预演弹窗与任课表主网格，让教务管理员可直接上传甲方标准双 Sheet 任课表（自动回显每班各科周课时与预演统计），遇到「信息技术」等疑似占位教师时弹出清晰黄色警示卡并支持双路径决策（① 当场批量指定已有或新建真实教师；② 允许勾选按占位教师先导入）；导入后在任课表网格对占位教师显示黄色徽章，响应来自排课流程总控台的深链接定位参数，并提供「批量替换占位教师」一键修复弹窗。

**Blocked by:** 01

**Status:** ready-for-agent

参考：[正式规格](../spec.md)、[ADR-0040](../../../docs/adr/0040-scheduling-pipeline-dual-sheet-and-rule-primitives.md)

## Scope

- 任课表前端模块：`frontend/src/teachingMatrix/importApi.ts`、`frontend/src/teachingMatrix/TeachingMatrixImportDialog.vue`、新增子组件 `PlaceholderResolutionPanel.vue` 与 `ReplacePlaceholderDialog.vue`、`frontend/src/views/TeachingMatrixView.vue`
- 前端单测与 Playwright E2E：Vitest 覆盖占位教师决策状态机与 API 契约；Playwright 新增 E2E 用例上传真实双 Sheet 夹具测试双路径与导入后一键批量替换
- 不在范围：后端双 Sheet 解析逻辑（票 01 已交付）、排课流程总控台首页画布（见票 05）

## Acceptance criteria

- [ ] `TeachingMatrixImportDialog.vue` 支持上传双 Sheet 工作簿（并说明支持「课时统计 + 教师任课表」双表或既有单表），预演结果准确呈现各班单元格周课时、容量预警与阻断错误；双 Sheet 已提供完整周课时时无需手工重复填写课程默认课时。
- [ ] 当预演返回 `suspectedPlaceholders` 时，由独立子组件 `PlaceholderResolutionPanel.vue` 展示黄色警示卡（列出占位名、涉及课程与班级数），对每项提供明确双路径操作：① 选择已有真实教师或输入新真实教师名批量替换；② 明确选择「按占位教师先导入（后续在任课表替换）」；未全部完成决策前「确认导入」保持禁用并提示原因，点击「更新预演」刷新 `previewKey` 后即可提交。
- [ ] `TeachingMatrixView.vue` 在教师单元格上对 `placeholder === true` 的教师展示黄色「占位」角标，且当当前年级存在占位教师时在工具栏上方显示轻量黄灯提示条与「批量替换占位教师」按钮；点击打开 `ReplacePlaceholderDialog.vue` 选择真实教师后调用 `POST /api/teaching-matrix/replace-placeholder`，完成后刷新任课表并通知流程总控台状态刷新。
- [ ] `TeachingMatrixView.vue` 支持读取路由查询参数 `?semesterId=&gradeId=&classId=&highlightTeacherId=` 自动切换对应学期与年级、高亮定位目标行政班行或占位教师单元格，支撑从排课流程总控台一键直达修复。
- [ ] 全部涉及 SFC（`TeachingMatrixImportDialog.vue`、`TeachingMatrixView.vue` 及新增子组件）均不超过 600 行；Vitest 单测与 Playwright E2E（覆盖双 Sheet 上传、路径 1 预演期替换真实教师、路径 2 按占位导入后在任课表一键批量替换）全部通过。
