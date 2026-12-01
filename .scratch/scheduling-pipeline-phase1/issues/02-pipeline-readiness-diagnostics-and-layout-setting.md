# 02: 后端数据就绪度体检接口与排课流程样式配置项

**What to build:** 在 `com.paiban.onboarding` 模块新增数据驱动的实时体检服务 `SchedulingPipelineService` 及接口 `GET /api/onboarding/pipeline`，按「初始数据准备 → 排课规则设置 → 自动排课 → 手动微调与发布」4 个阶段返回红/黄/绿灯实时诊断（含净可用课节容量核对、占位教师提醒、无授课任务班级提醒、课程固排与不上课时段硬冲突预检与一键修复深链接）；同时在设置中心新增零迁移键值项 `ui.pipeline.layout`（默认 `flowchart`，支持切换 `stepper`）并透出至最小公开设置白名单。

**Blocked by:** 01

**Status:** ready-for-agent

参考：[正式规格](../spec.md)、[ADR-0040](../../../docs/adr/0040-scheduling-pipeline-dual-sheet-and-rule-primitives.md)

## Scope

- 设置中心：`SettingsService.java`、`SettingsController.java` 及对应测试
- 排课流程体检：`com.paiban.onboarding.service.SchedulingPipelineService`、`OnboardingController.java`、`OnboardingDtos.java`、`OnboardingService.java`
- 后端单元测试与集成测试：`SettingsIntegrationTest.java`、`SettingsOnboardingIntegrationTest.java` 及新增 `SchedulingPipelineIntegrationTest.java`
- 不在范围：前端界面与导航改版（见票 03、05）

## Acceptance criteria

- [ ] `SettingsService` 新增常量 `UI_PIPELINE_LAYOUT = "ui.pipeline.layout"`，默认值为 `"flowchart"`；`SettingsController` 允许持有 `Permissions.SETTINGS_MANAGE` 的用户修改为 `"flowchart"` 或 `"stepper"` 并拒绝其余非法值（400）；`GET /api/settings/public` 仅返回最小白名单字段（`schoolName` 与 `pipelineLayout`），不泄露任何集成或 AI 密钥。
- [ ] 新增 `GET /api/onboarding/pipeline`（支持可选查询参数 `semesterId`，默认当前激活学期），要求调用方持有排课/数据/规则管理任一权限（无管理权限的普通教师返回 403）；响应包含 `semesterId`、`semesterName`、`semesters`、`overallStatus`、`stages`（固定 4 阶段顺序：`foundation`、`rules`、`scheduling`、`publish`）与推荐下一步动作 `nextAction`。
- [ ] 阶段 1（`foundation`）确定性检测：缺学期、缺作息课节、缺年级/行政班、缺教师、缺课程、缺授课任务均产出 `ERROR`；**净可用课节容量超标（`CLASS_CAPACITY_EXCEEDED`）**准确扣除对该行政班生效的全校/指定班/排除例外班后的 `CLASS_UNAVAILABLE` 去重槽位数，超标时按班产出 `ERROR` 并附带直达 `/data/teaching-matrix?semesterId=...&gradeId=...&classId=...` 修复路由；存在 `teacher.placeholder == true` 的有效授课任务时按占位教师聚合产出 `WARNING`（`PLACEHOLDER_TEACHER_ASSIGNED`）并附带直达 `/data/teaching-matrix?semesterId=...&gradeId=...&highlightTeacherId=...` 路由；存在 0 授课任务的行政班产出 `WARNING`。
- [ ] 阶段 2（`rules`）确定性检测：统计当前学期启用规则与规则分组数；检测同一开设课程的行政班在同一 `(dayOfWeek, periodNo)` 是否存在多条不同课程的生效硬 `COURSE_FIXED_SLOT`（`RULE_FIXED_SLOT_CONFLICT`），以及硬 `COURSE_FIXED_SLOT` 是否与对该班生效的 `CLASS_UNAVAILABLE` 重叠（`RULE_FIXED_SLOT_UNAVAILABLE_CONFLICT`），命中则产出 `ERROR` 并指向 `/rules`；无硬冲突且未配自定义规则时状态为 `READY`。
- [ ] 阶段 3（`scheduling`）与阶段 4（`publish`）状态严谨一致：阶段 1 或阶段 2 存在任一 `ERROR` 时，阶段 3 必须返回 `BLOCKED`；草稿可发布判定严格读取完整 `publishable` 结果，不以 `hardConflicts == 0` 单一反推；已有草稿时阶段 4 返回直达 `/workbench/drafts/{draftId}` 路由，已发布时返回 `/workbench/timetable` 路由与最近发布时间。
- [ ] 既有 `GET /api/onboarding/status` 保持向后兼容，但 `showWizard` 恒返回 `false`；`scripts/check-module-boundaries.sh` 与 `scripts/check-blank-checks.sh` 通过，全量后端测试覆盖空学期、容量超标、占位教师、固排打架、就绪与已发布状态并全部通过。
