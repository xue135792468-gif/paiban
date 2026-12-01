# 06: 黄金评测集重建（C01 到 C22 与新增语料）及全链路回归验收

**What to build:** 在测试套件中重建对齐现行 19 类约束目录的黄金评测夹具，将原 C01 到 C22 与本次新增的 3 条真实失败语料（「每周一第7节固定为班会课」双态、「每周五第7节固定为全体教师会议」、「所有行政周五上午不安排上课」）及其正反等价、收窄、边界变体统一纳入自动回归基线，并完成本轮端到端全量门禁验收。

**Blocked by:** 04, 05

**Status:** done

参考：[正式规格](../spec.md)、[ADR-0039](../../../docs/adr/0039-course-fixed-slot-fixed-activity-and-ai-grounding.md)

## Acceptance criteria

- [x] 在后端测试包重建黄金评测夹具：CI 默认使用确定性模型响应夹具运行全量语料断言（零外网依赖）；同时保留独立人工触发开关与预算及整句正确率统计守卫，供人工连接真实模型评测使用。
- [x] 完成原 C01 到 C22 对齐现行目录的口径更新：例如 C03 教研改由教师组表达，C04 与 C05 等已下线场地类型归入第 3 类能力边界诊断，C19（毕业班数学尽量排上午）因支持按年级收窄升级为 `READY`，确保新旧语料共同处于有效基线内。
- [x] 追加并固化新增黄金语料（C23 到 C30+）：覆盖「每周一第7节固定为班会课」（任课表有课直接固排、任课表无课双路径）、「每周五第7节固定为全体教师会议」（全校固定活动占位）、「所有行政周五上午不安排上课」（未定义群体第 2 类诊断与原地建组重验）、「音体美尽量排下午」（1 到 N 等价展开）及与已有规则冲突的矛盾变体（第 4 类诊断）。
- [x] 全量跑通仓库验证门禁（后端单元测试与集成测试、前端单元测试与构建、模块边界检查、SFC 大小检查、空白判断检查、ticket 状态检查及 Playwright E2E），全部通过。
- [x] 将本轮真实运行统计与验收证据集中记录于本票交付记录，不散落重复抄写统计数字，并同步更新 `HANDOFF.md` 进度入口。

## Delivery record

- 集成工作分支 `feat/ai-constraint-grounding`，最终验证基线提交 `a273baa8a904bf472e969777c8f8fc2819e87b2c`。
- 冻结验证运行编号 `ai-constraint-grounding-final3`（见 [receipt.txt](../../verification/ai-constraint-grounding-final3/receipt.txt) 与 [log-summary.txt](../../verification/ai-constraint-grounding-final3/log-summary.txt)）：`COMMAND_EXIT_CODE=0`、`TOOL_EXIT_CODE=0`、`SOURCE_IDENTICAL=1`（覆盖 1167 个已跟踪源码文件，0 漂移）。
- 仓库守卫（`verify.sh --full`）10 项检查全部通过：`SFC size ok`、`local dates ok`、`e2e helpers ok`、`e2e testids ok`、`untracked specs ok`、`isBlank ok`、`module boundaries ok`、`migration versions ok`、`stale ticket statuses ok`、`AI HTTP timeouts ok`。
- 前端 `eslint . --max-warnings 0`、`vue-tsc -b && vite build` 通过；Vitest `125 passed` 文件，`940 passed` 用例。
- 后端 Maven（`./mvnw -B verify -DforkCount=0`）：`Tests run: 1340, Failures: 0, Errors: 0, Skipped: 8`（`BUILD SUCCESS`）。跳过的 8 条均为预设的无 Docker 或无外网密钥条件跳过项：`DeepSeekManualIT` 2 条、`ManualImportIntegrationTest` 2 条、`PerformanceBenchmarkIT` 2 条、`GoldenConstraintLiveEvalIT` 1 条、`PostgresContainerIT` 1 条。
- Playwright E2E（`PAIBAN_E2E_ISOLATED=1`）：`162 passed (17.1m)`。
- 双轴 `/code-review` 结论：Standards 轴检出 2 项新增 E2E 的辅助函数重复与落地页导航起点问题；Spec 轴确认核心需求无缺失，并检出 2 项边界缺陷（年级或多班 `CLASS_UNAVAILABLE` 外溢到 `teacherBlocks`；多轮 `/resolve` 丢弃前序内联修改）。以上 4 项均已在最终验证前修复并通过回归测试（提交 `f705b796`）。
