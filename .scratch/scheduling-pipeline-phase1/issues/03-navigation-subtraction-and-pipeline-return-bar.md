# 03: 四项导航减法瘦身、设置页样式切换与顶部常驻流程返航条

**What to build:** 落地 ADR-0040 确认的 4 项结构减法，消除重复引导与分散入口：精简侧栏导航并收拢「AI 配置」至设置页签、在数据管理中将「授课任务」收拢为任课表列表视图切换并将「导入配方」下沉至数据导入页内、清理旧 `/onboarding` 手动向导与首次弹窗新手教程；同时在设置页接入 `ui.pipeline.layout`（默认节点连线流程图 / 横向流水线步进）切换选项，并在 `MainLayout` 为管理员的非首页编辑页挂载轻量顶部常驻「◀ 返回排课流程 + 4 阶段状态点」返航条。

**Blocked by:** 02

**Status:** ready-for-agent

参考：[正式规格](../spec.md)、[ADR-0040](../../../docs/adr/0040-scheduling-pipeline-dual-sheet-and-rule-primitives.md)

## Scope

- 导航、路由与布局：`frontend/src/router/index.ts`、`frontend/src/layouts/navigation.ts`、`frontend/src/layouts/sectionTabs.ts`、`frontend/src/layouts/MainLayout.vue`、`frontend/src/layouts/DataLayout.vue`、`frontend/src/layouts/SettingsLayout.vue`
- 设置与 AI 合并：`frontend/src/views/SettingsView.vue`、`frontend/src/views/AiProvidersView.vue`（整合 `AiSettingsCard`）、新增设置项卡片或通用设置区块中的「排课流程展示样式」
- 下沉入口微调：`frontend/src/views/TeachingMatrixView.vue`（右上角「列表视图」切换）、`frontend/src/views/AssignmentsView.vue`（顶部「返回任课表」按钮）、`frontend/src/views/DataImportView.vue`（右上角「管理导入配方」按钮）
- 共享状态与返航条：`frontend/src/stores/pipeline.ts`、`frontend/src/components/layout/PipelineContextBar.vue`
- 清理旧引导：下线 `OnboardingView.vue`（`/onboarding` 重定向至 `/`）、移除设置页 `#wizard-reenter` 与 `#tour-reopen` 卡片及 `MainLayout.vue` 自动弹窗新手教程
- 前端单元测试覆盖导航分组、权限落地路径、路由重定向与返航条状态
- 不在范围：首页流程图/步进主视图具体实现（见票 05）、双 Sheet 任课表预演弹窗（见票 04）

## Acceptance criteria

- [ ] 侧栏导航精简为「排课主流程」（排课流程 `/`、课表工作台 `/workbench`、排课规则 `/rules`、调代课 `/substitution`）与「数据与系统」（数据管理 `/data`、设置 `/settings`）两组；一级菜单不再出现「AI 助手」；「设置」二级页签新增「AI 配置」（`/settings/ai`）并整合 `AiSettingsCard` 与供应商/模型配置，通用设置页不再重复展示 AI 开关；旧书签 `/ai` 自动重定向至 `/settings/ai`。
- [ ] 「数据管理」顶部页签完成两项减法：① 持 `assignment:manage` 权限时「排课输入」仅显示「任课表」（`/data/teaching-matrix`），原列表页收拢为任课表工具栏「列表视图」按钮，授课任务页提供「返回任课表」按钮，且仅持 `assignment:view:own` 的普通教师仍只看到「授课任务」；② 「导入配方」从顶部主标签移除，收拢至「数据导入」页头部右侧「管理导入配方」次要入口；`/data/assignments` 与 `/data/recipes` 直达路由均保持可用。
- [ ] 旧引导彻底清空：`/onboarding` 路由重定向至 `/`；删除设置页中的「初始化向导」（`#wizard-reenter`）与「新手教程」（`#tour-reopen`）两张卡片；登录进入 `/` 或 `/workbench` 不再自动弹出新手教程遮罩。
- [ ] 设置中心通用设置新增「排课流程展示样式」单选（`节点连线流程图（默认）` / `横向流水线步进`），读写 `ui.pipeline.layout` 设置项并即时同步到共享 `usePipelineStore`；首页不新增多余布局切换按钮。
- [ ] 顶部常驻返航条 `PipelineContextBar.vue` 仅对具备排课/数据/规则管理权限的用户在非 `/` 路由时展示，提供「◀ 返回排课流程」按钮与 4 阶段红/黄/绿状态点，点击阶段或返回按钮可顺滑回跳 `/`；对普通任课教师隐藏。
- [ ] 全部改动 SFC 均不超过 600 行，遵循 `CODING_STANDARDS.md` 权限与相邻 `<el-tag>` 规范；Vitest 单元测试（含导航、路由重定向、设置页签与权限矩阵）及 `eslint --max-warnings 0`、`vue-tsc -b && vite build` 全部通过。
