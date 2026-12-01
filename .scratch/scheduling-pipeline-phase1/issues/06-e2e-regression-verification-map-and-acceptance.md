# 06: 既有 E2E 迁移、验证地图同步与第 1 期全量门禁验收

**What to build:** 同步迁移或退役受 4 项导航减法影响的既有 Playwright E2E 用例（如旧版 `00-onboarding.spec.ts`、`tour.spec.ts` 及直访 `/ai` 的导航检查），更新项目真机验证技能地图 `.agents/skills/verify-paiban/`，在集成工作分支上执行全量门禁验证（`scripts/verify-run.sh` 覆盖后端 Maven、前端 ESLint/类型检查/Vitest/构建、全部仓库守卫脚本及全套 Playwright E2E）与双轴 `/code-review`，并将最终验收证据写入交付记录与 `.scratch/HANDOFF.md`。

**Blocked by:** 03, 04, 05

**Status:** ready-for-agent

参考：[正式规格](../spec.md)、[ADR-0040](../../../docs/adr/0040-scheduling-pipeline-dual-sheet-and-rule-primitives.md)、[验证规范](../../../docs/agents/verification.md)

## Scope

- E2E 回归适配：`frontend/e2e/00-onboarding.spec.ts`（重构为验证空库首登排课流程总控台与 `/onboarding` 重定向）、`frontend/e2e/tour.spec.ts`（确认不再自动弹出旧教程遮罩或清理退役）、`frontend/e2e/global-scroll.spec.ts` 及受菜单精简影响的其余 E2E spec
- 验证地图同步：`.agents/skills/verify-paiban/`（更新首页排课流程、精简导航与双 Sheet 任课表入口路径）
- 验收与收尾：运行完整 `scripts/verify-run.sh <run-id> --full`、双轴 `/code-review`（Standards + Spec）、更新本票 `## Delivery record` 及 `.scratch/HANDOFF.md`
- 不在范围：新增第 2 期规则原语或第 3 期钉钉班级同步功能

## Acceptance criteria

- [ ] 全部既有受影响的 Playwright E2E 用例完成对齐：从默认落地页 `/` 通过真实可见控件进入目标流程（严守 `CODING_STANDARDS.md` 入口可达性要求），验证 `/onboarding` 重定向至 `/`、`/ai` 重定向至 `/settings/ai`、旧教程不再自动弹窗。
- [ ] 更新 `.agents/skills/verify-paiban/` 功能地图，准确反映排课流程总控台、设置内 AI 配置页签、任课表默认主入口、导入配方下沉入口及双 Sheet 任课表导入闭环。
- [ ] 在冻结验证运行（`scripts/verify-run.sh <run-id> --full`）中全量通过所有门禁：`SOURCE_IDENTICAL=1`、仓库守卫全绿（含 SFC ≤ 600 行、module boundaries、migration versions、blank checks、ticket statuses 等）、前端 `eslint --max-warnings 0` / `vue-tsc -b && vite build` / Vitest 全绿、后端 `./mvnw -B verify` 全绿、全套 Playwright E2E 全绿。
- [ ] 完成双轴 `/code-review`（Standards 轴对照 `CODING_STANDARDS.md`，Spec 轴对照 `spec.md` 与 `ADR-0040`），所有阻断与边界缺陷均在最终验证前修复并回归通过。
- [ ] 按 `docs/agents/issue-tracker.md` 约定，在本票 `## Delivery record` 集中记录唯一一份实测统计与验证回执链接，并在 `.scratch/HANDOFF.md` 更新第 1 期状态指针（不重复抄写统计数字）。
