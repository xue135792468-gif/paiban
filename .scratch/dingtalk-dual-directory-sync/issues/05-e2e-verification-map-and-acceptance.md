# 05: 钉钉双通讯录端到端 E2E 测试、验证地图同步与全量门禁验收

**What to build:** 新增 Playwright 端到端测试覆盖钉钉内部教职工预演收口、工作通知发送探针与家校通讯录同步完整业务闭环，同步更新 `.agents/skills/verify-paiban/` 验证地图，在集成工作分支上执行全量门禁验证（`scripts/verify-run.sh`）与双轴 `/code-review`（Standards + Spec），并将唯一实测统计记录于本票交付记录及 `.scratch/HANDOFF.md`。

**Blocked by:** 04

**Status:** in-progress

参考：[正式规格](../spec.md)、[ADR-0041](../../../docs/adr/0041-dingtalk-dual-directory-sync-and-preview-polish.md)、[验证规范](../../../docs/agents/verification.md)

## Scope

- Playwright E2E 测试：新增 `frontend/e2e/dingtalk-dual-directory-sync.spec.ts`（如需测试数据构造端点仅在 fake 模式下开放或复用现有 fake 种子机制，严禁在生产配置暴露测试后门）
- 验证技能地图：更新 `.agents/skills/verify-paiban/`，补充内部通讯录匹配依据/单候选批量合并、家校通讯录预演同步与测试工作通知探针路径
- 验收与收尾：运行完整 `scripts/verify-run.sh <run-id> --full`、执行双轴 `/code-review`（Standards + Spec）、更新本票 `## Delivery record` 与 `.scratch/HANDOFF.md`
- 不在范围：第 2 期排课规则原语（半天留白配额与禁止同日连堂）

## Acceptance criteria

- [ ] 新增 Playwright E2E 用例从默认落地页 `/` 通过真实可见导航进入设置页钉钉集成区（严守 `CODING_STANDARDS.md` 入口可达性要求），端到端验证：① 内部教职工预演展示匹配依据、多候选同名不被「全部合并同名教师」误合并并确认导入；② 点击「发送测试通知」获得成功反馈；③ 选择目标学期预演家校通讯录（含缺失班主任黄色提醒与正常匹配班主任班级）并确认导入后，在「数据管理 → 行政班」及首页排课流程总控台核对年级、班级学生人数与班主任生效。
- [ ] 更新 `.agents/skills/verify-paiban/` 功能地图，准确记录双通讯录预演同步、工作通知探针与排课流程钉钉引导入口。
- [ ] 在冻结验证运行（`scripts/verify-run.sh <run-id> --full`）中全量通过所有门禁：`SOURCE_IDENTICAL=1`、全部仓库守卫（含 SFC ≤ 600 行、module boundaries、migration versions 含 `V69__dingtalk_home_school_external_ids.sql`、blank checks、ticket statuses、AI HTTP timeouts）、前端 `eslint --max-warnings 0` / `vue-tsc -b && vite build` / Vitest 全绿、后端 `./mvnw -B verify` 全绿、全套 Playwright E2E 全绿。
- [ ] 完成双轴 `/code-review`（Standards 轴对照 `CODING_STANDARDS.md`，Spec 轴对照 `spec.md` 与 `ADR-0041`），所有阻断与边界缺陷均在最终验证前修复并通过回归测试。
- [ ] 按 `docs/agents/issue-tracker.md` 约定，在本票 `## Delivery record` 集中记录唯一一份实测统计与验证回执链接，并在 `.scratch/HANDOFF.md` 更新本次交付状态指针（不重复抄写统计数字）。

## Delivery record

- 最终全量门禁与双轴 code review 由集成负责人在合并后执行；统计数字以 `.scratch/verification/<run-id>/` 收据为准，待回填。
