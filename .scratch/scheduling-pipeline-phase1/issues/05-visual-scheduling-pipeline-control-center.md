# 05: 首页可视化排课流程总控台（默认节点流程图 + 设置切换横向步进）

**What to build:** 将首页 `/` 彻底重塑为数据驱动的「可视化排课流程总控台」，替代旧首页的文字版「还差什么」、4 张重复快捷卡与「后端服务 UP」开发标签；默认渲染**节点连线流程图**（方案 B，`PipelineFlowchart.vue`），根据 `ui.pipeline.layout` 配置无缝切换为**横向流水线步进**（方案 A，`PipelineStepper.vue`），共享同一套实时体检数据面板（`PipelineDiagnosticsPanel.vue`）与一键直达修复交互；同时为无管理权限的普通教师提供简洁专属首页（`TeacherHomeView.vue`）。

**Blocked by:** 02, 03

**Status:** ready-for-agent

参考：[正式规格](../spec.md)、[ADR-0040](../../../docs/adr/0040-scheduling-pipeline-dual-sheet-and-rule-primitives.md)

## Scope

- 首页与流程组件：`frontend/src/views/HomeView.vue`（按权限分流管理员与普通教师）、`frontend/src/components/pipeline/SchedulingPipelineView.vue`、`PipelineFlowchart.vue`、`PipelineStepper.vue`、`PipelineDiagnosticsPanel.vue`、`frontend/src/components/home/TeacherHomeView.vue`
- 前端单测与 Playwright E2E：组件单测覆盖 B/A 两种布局与 3 种状态（空学期、有报错/提醒、全绿已就绪）；Playwright E2E 覆盖从首页流程图一键跳全宽任课表修复超标课时 → 返回流程图变绿解锁排课、在设置切换 A/B 样式生效、以及普通教师角色首页隔离
- 不在范围：后端体检逻辑（票 02 已交付）、全库旧 E2E 迁移与验收收口（见票 06）

## Acceptance criteria

- [ ] 管理员访问 `/` 时展示 `SchedulingPipelineView.vue`：顶部含学期切换下拉与总体就绪摘要，**不出现**旧版「还差什么」文字列表、4 张重复快捷卡、「后端服务 UP」标签以及多余的首页布局切换按钮。
- [ ] 默认按 `ui.pipeline.layout === 'flowchart'` 渲染节点连线流程图（方案 B）：将 4 个阶段及阶段 1 内部的子节点（学期与作息 / 组织与教师 / 课程与任课表）以带红/黄/绿状态色和箭头连线的节点图清晰展示，点击任意节点联动下方/右侧诊断详情面板；当用户在「设置」切为 `stepper` 时，首页自动切换为横向流水线步进视图（方案 A），两者共享同一套诊断数据与修复动作。
- [ ] 诊断面板按严重级别（🔴 阻断报错 → 🟡 温和提醒 → 🟢 已就绪明细）清晰列出后端返回的每条检查结果，每条报错/提醒自带直达修复按钮（如「去任课表修复」「处理占位教师」「去规则页修复」「配置作息表」），点击后携带深链接参数跳转对应全宽编辑页；阶段 1 或阶段 2 存在阻断错误时，阶段 3「开始自动排课」主按钮呈禁用/阻断态并明确说明阻断原因。
- [ ] 当用户在编辑页完成修复并通过顶部常驻返航条回到 `/` 时，流程总控台自动重新拉取最新体检数据，对应节点与连线即时翻绿，无须手动勾选完成或手动刷新浏览器。
- [ ] 不具备排课/数据/规则管理权限的普通教师访问 `/` 时展示精简的 `TeacherHomeView.vue`（直达「课表查看」与「我的调代」），不触发管理员体检接口（不报 403），也不显示顶部流程返航条。
- [ ] 所有新增与修改 SFC 均严格不超过 600 行（遵循 `<el-tag disable-transitions :key>` 与无溢出规范）；Vitest 组件单测与 Playwright E2E 全部通过。
