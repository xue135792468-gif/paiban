# 06: 既有 E2E 迁移、验证地图同步与第 1 期全量门禁验收

**What to build:** 迁移或清理受 4 项导航精简影响的既有 Playwright E2E 用例，包括旧版 `00-onboarding.spec.ts`、`tour.spec.ts` 以及直访 `/ai` 的导航检查。同步更新项目真机验证技能地图 `.agents/skills/verify-paiban/`。在集成分支上运行 `scripts/verify-run.sh` 全量门禁，覆盖后端 Maven、前端 ESLint、类型检查、Vitest、前端构建、全部仓库守卫脚本和全套 Playwright E2E，并完成双轴 `/code-review`，最后把验收证据写入本票交付记录与 `.scratch/HANDOFF.md`。

**Blocked by:** 03, 04, 05

**Status:** done

参考：[正式规格](../spec.md)、[ADR-0040](../../../docs/adr/0040-scheduling-pipeline-dual-sheet-and-rule-primitives.md)、[验证规范](../../../docs/agents/verification.md)

## Scope

- **E2E 回归适配。** 调整 `frontend/e2e/00-onboarding.spec.ts` 以验证空库首次登录后的排课流程总控台和 `/onboarding` 重定向，调整 `frontend/e2e/tour.spec.ts` 以确认旧新手教程不再自动弹出，并同步更新 `frontend/e2e/global-scroll.spec.ts` 以及其他受菜单精简影响的 E2E 用例。
- **验证地图同步。** 更新 `.agents/skills/verify-paiban/`，反映首页排课流程、精简后的导航路径以及双工作表任课表入口。
- **验收与收尾。** 运行完整的 `scripts/verify-run.sh <run-id> --full` 和双轴 `/code-review`，分别检查 Standards 与 Spec 两项，随后更新本票 `## Delivery record` 与 `.scratch/HANDOFF.md`。
- **不在范围。** 本票不包含第 2 期新约束类型和第 3 期钉钉班级同步功能。

## Acceptance criteria

- [x] 受影响的既有 Playwright E2E 用例全部对齐。用例从默认落地页 `/` 通过真实可见控件进入目标流程，符合 `CODING_STANDARDS.md` 的入口可达性要求，并验证 `/onboarding` 重定向至 `/`、`/ai` 重定向至 `/settings/ai` 以及旧教程不再自动弹窗。
- [x] 更新 `.agents/skills/verify-paiban/` 功能地图，准确记录排课流程总控台、设置中的 AI 配置页签、任课表默认主入口、数据导入页中的导入配方入口以及双工作表任课表导入流程。
- [x] 通过冻结验证运行 `scripts/verify-run.sh <run-id> --full`，结果满足 `SOURCE_IDENTICAL=1`。全部仓库守卫通过，涵盖 SFC 行数不超过 600 行、module boundaries、migration versions、blank checks 与 ticket statuses。前端 `eslint --max-warnings 0`、`vue-tsc -b && vite build` 与 Vitest 全部通过，后端 `./mvnw -B verify` 与全套 Playwright E2E 全部通过。
- [x] 完成双轴 `/code-review`，Standards 轴对照 `CODING_STANDARDS.md`，Spec 轴对照 `spec.md` 与 `ADR-0040`。审查发现的阻断问题与边界缺陷在最终验证前全部修复并通过回归测试。
- [x] 按 `docs/agents/issue-tracker.md` 约定，在本票 `## Delivery record` 中集中保存唯一一份实测统计与验证回执链接，并在 `.scratch/HANDOFF.md` 更新第 1 期状态指针，不重复抄写统计数字。

## Delivery record

- **验证收据。** 详见 [`scheduling-pipeline-phase1-r2/receipt.txt`](../../verification/scheduling-pipeline-phase1-r2/receipt.txt)。记录值为 `HEAD=a679f141c6c0e0433e5176a4deacd6f6b5f48c4f`、`SOURCE_IDENTICAL=1`、`COMMAND_EXIT_CODE=0` 与 `TOOL_EXIT_CODE=0`。
- **仓库守卫。** `check-sfc-size`、`check-local-dates`、`check-e2e-helpers`、`check-e2e-testids` 共 894 项、`check-blank-checks`、`check-module-boundaries`、`check-migrations` 共 67 个唯一版本含 `V68__teacher_placeholder_flag.sql`、`check-ticket-status` 与 `check-ai-http-timeouts` 全部通过。
- **前端门禁。** `eslint . --max-warnings 0` 与 `vue-tsc -b && vite build` 通过。Vitest 单元测试 129 个文件共 960 条用例全部通过。
- **后端验证。** 运行 `./mvnw -B verify -DforkCount=0`，共 1355 条用例，0 失败，0 错误，8 条跳过。跳过项均因本地未配置 Docker、外网密钥或基准开关，包括 `DeepSeekManualIT` 2 条、`ManualImportIntegrationTest` 2 条、`PerformanceBenchmarkIT` 2 条、`GoldenConstraintLiveEvalIT` 1 条与 `PostgresContainerIT` 1 条。真实 PostgreSQL 迁移测试需要在 CI 或 `--deploy` 环境中执行。
- **Playwright E2E。** 在隔离端口 `28080/25173` 上共 164 条端到端用例全部通过，涵盖新增的 `teaching-matrix-dual-sheet.spec.ts` 与 `scheduling-pipeline.spec.ts`，以及重构对齐的 `00-onboarding.spec.ts`、`tour.spec.ts`、`global-scroll.spec.ts`、`tooltips.spec.ts` 与 `recipe-management.spec.ts`。
