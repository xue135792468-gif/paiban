# 05: 钉钉双通讯录端到端 E2E 测试、验证地图同步与全量门禁验收

**What to build:** 新增 Playwright 端到端测试覆盖钉钉内部教职工预演收口、工作通知发送探针与家校通讯录同步完整业务闭环，同步更新 `.agents/skills/verify-paiban/` 验证地图，在集成工作分支上执行全量门禁验证（`scripts/verify-run.sh`）与双轴 `/code-review`（Standards + Spec），并将唯一实测统计记录于本票交付记录及 `.scratch/HANDOFF.md`。

**Blocked by:** 04

**Status:** done

参考：[正式规格](../spec.md)、[ADR-0041](../../../docs/adr/0041-dingtalk-dual-directory-sync-and-preview-polish.md)、[验证规范](../../../docs/agents/verification.md)

## Scope

- Playwright E2E 测试：新增 `frontend/e2e/dingtalk-dual-directory-sync.spec.ts`（如需测试数据构造端点仅在 fake 模式下开放或复用现有 fake 种子机制，严禁在生产配置暴露测试后门）
- 验证技能地图：更新 `.agents/skills/verify-paiban/`，补充内部通讯录匹配依据/单候选批量合并、家校通讯录预演同步与测试工作通知探针路径
- 验收与收尾：运行完整 `scripts/verify-run.sh <run-id> --full`、执行双轴 `/code-review`（Standards + Spec）、更新本票 `## Delivery record` 与 `.scratch/HANDOFF.md`
- 不在范围：第 2 期排课规则原语（半天留白配额与禁止同日连堂）

## Acceptance criteria

- [x] 新增 Playwright E2E 用例从默认落地页 `/` 通过真实可见导航进入设置页钉钉集成区（严守 `CODING_STANDARDS.md` 入口可达性要求），端到端验证：① 内部教职工预演展示匹配依据、多候选同名不被「全部合并同名教师」误合并并确认导入；② 点击「发送测试通知」获得成功反馈；③ 选择目标学期预演家校通讯录（含缺失班主任黄色提醒与正常匹配班主任班级）并确认导入后，在「数据管理 → 行政班」及首页排课流程总控台核对年级、班级学生人数与班主任生效。
- [x] 更新 `.agents/skills/verify-paiban/` 功能地图，准确记录双通讯录预演同步、工作通知探针与排课流程钉钉引导入口。
- [x] 在冻结验证运行（`scripts/verify-run.sh <run-id> --full`）中全量通过所有门禁：`SOURCE_IDENTICAL=1`、全部仓库守卫（含 SFC ≤ 600 行、module boundaries、migration versions 含 `V69__dingtalk_home_school_external_ids.sql`、blank checks、ticket statuses、AI HTTP timeouts）、前端 `eslint --max-warnings 0` / `vue-tsc -b && vite build` / Vitest 全绿、后端 `./mvnw -B verify` 全绿、全套 Playwright E2E 全绿。
- [x] 完成双轴 `/code-review`（Standards 轴对照 `CODING_STANDARDS.md`，Spec 轴对照 `spec.md` 与 `ADR-0041`），所有阻断与边界缺陷均在最终验证前修复并通过回归测试。
- [x] 按 `docs/agents/issue-tracker.md` 约定，在本票 `## Delivery record` 集中记录唯一一份实测统计与验证回执链接，并在 `.scratch/HANDOFF.md` 更新本次交付状态指针（不重复抄写统计数字）。

## Delivery record

- 交付提交：`ca66f7fe`（集成分支 `feat/dingtalk-dual-directory-sync`；包含票 01-05 与评审修复）。
- 冻结验证：`VITEST_MAX_WORKERS=4 bash scripts/verify-run.sh dingtalk-dual-directory-sync-r3 --full`
  - 回执：[receipt.txt](../../verification/dingtalk-dual-directory-sync-r3/receipt.txt)
  - `COMMAND_EXIT_CODE=0`、`TOOL_EXIT_CODE=0`、`SOURCE_IDENTICAL=1`、`SOURCE_DRIFT_FILES=0`
  - 前端：ESLint `--max-warnings 0`、`vue-tsc -b && vite build`、Vitest **130 个文件 / 977 个用例**全绿
  - 后端：`./mvnw -B verify` **1433 个用例，0 failures / 0 errors / 8 skipped**（跳过项为 `PostgresContainerIT` 等无 Docker 场景）
  - Playwright：**165 passed**（含新增 `dingtalk-dual-directory-sync.spec.ts`）
  - 仓库守卫：SFC ≤600、module boundaries、migration versions（68 个唯一版本，含 `V69__dingtalk_home_school_external_ids.sql`）、blank checks、ticket statuses、AI HTTP timeouts 全绿
- 双轴 `/code-review`（固定点 `48f2eb66`，Standards + Spec）：
  - Standards：2 个硬问题已修（预演汇总计数改为与同屏 `grades` 同源；`isUserIncluded` 的部门 ID/ref 分支补齐单测）；判断项已处理（空名称预演判 `SKIP`、`88/60020` 不再误判家校权限、E2E toast 文案提取常量）。状态字符串 `CREATE/UPDATE/UNCHANGED/SKIP` 保留为 DTO 契约，不改为枚举。
  - Spec：已修家校审计进入同步日志、年级改名刷新「{年级名}班主任」分组、回收站同名年级/班级返回 409、无学期分支入口收窄、E2E 补人数/班主任落库校验。以下为有意口径：「未分年级」虚拟组不可导入（避免无年级外键的行政班）；`HomeroomGroupSync` 只维护当前学期，符合 ADR-0038「始终依据当前学期」。
- V69 迁移门说明：
  - **双向门**：仅新增可空列 `dingtalk_dept_id` 与标准唯一索引，不改写存量数据；回滚时 drop index/column 不触碰本地年级、行政班与课表。
  - **单向门**：一旦家校同步已写入外部 ID，再删除该列会丢失稳定幂等映射，后续只能按名称匹配；标准回滚应只回退应用版本、保留列。软删除时清空外部 ID，H2 2.3 与 PostgreSQL 的唯一索引均允许多个 `NULL`。
- 真实钉钉租户未在 CI 验证（E2E 使用 fake 客户端）；部署后需由超级管理员在设置页执行「发送测试通知」与「预演家校通讯录」，确认 AgentId、工作通知权限与家校通讯录读取权限。
