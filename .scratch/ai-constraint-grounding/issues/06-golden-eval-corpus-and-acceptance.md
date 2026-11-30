# 06: 黄金评测集重建（C01–C22 + 新增语料）与全链路回归验收

**What to build:** 在测试套件中重建对齐现行 19 类约束目录的黄金评测夹具，将原 C01–C22 与本次新增的 3 条真实失败语料（「每周一第7节固定为班会课」双态、「每周五第7节固定为全体教师会议」、「所有行政周五上午不安排上课」）及其正反等价、收窄、边界变体统一纳入自动回归基线，并完成本轮端到端全量门禁验收。

**Blocked by:** 04 — AI 约束上下文锚定、语义降维与四类结构化诊断（后端与契约）, 05 — 建议卡片原地一站式补齐与规则页无损转换（前端交互与 E2E）

**Status:** done

参考：[正式规格](../spec.md)、[ADR-0039](../../../docs/adr/0039-course-fixed-slot-fixed-activity-and-ai-grounding.md)

## Acceptance criteria

- [x] 在后端测试包重建黄金评测夹具：CI 默认使用确定性模型响应夹具运行全量语料断言（零外网依赖）；同时保留独立人工触发开关与预算/整句正确率统计守卫，供人工连接真实模型评测使用。
- [x] 完成原 C01–C22 对齐现行目录的口径更新：例如 C03 教研改由教师组表达、C04/C05 等已下线场地类型归入第 ③ 类能力边界诊断、C19（毕业班数学尽量排上午）因支持按年级收窄升级为 `READY`；确保旧语料重构后与新语料共同处于有效基线内。
- [x] 追加并固化新增黄金语料（C23–C30+）：覆盖「每周一第7节固定为班会课」（任课表有课直接固排 vs 任课表无课双路径）、「每周五第7节固定为全体教师会议」（全校固定活动占位）、「所有行政周五上午不安排上课」（未定义群体第 ② 类诊断 + 原地建组重验）、「音体美尽量排下午」（1→N 等价展开）及与已有规则冲突的矛盾变体（第 ④ 类诊断）。
- [x] 全量跑通仓库验证门禁（后端单元测试与集成测试、前端单元测试与构建、模块边界检查、SFC 大小检查、空白判断检查、ticket 状态检查及 Playwright E2E），全部绿色通过。
- [x] 将本轮真实运行统计与验收证据集中记录于本票交付记录（或统一交付报告），不散落重复抄写统计数字，并同步更新 `HANDOFF.md` 进度入口。

## Delivery Record

- **Integration branch / verified HEAD**: `feat/ai-constraint-grounding` at `a273baa8a904bf472e969777c8f8fc2819e87b2c`
- **Authoritative frozen verification run**: `ai-constraint-grounding-final3` ([receipt.txt](../../verification/ai-constraint-grounding-final3/receipt.txt), [log-summary.txt](../../verification/ai-constraint-grounding-final3/log-summary.txt)) — `COMMAND_EXIT_CODE=0`, `TOOL_EXIT_CODE=0`, `SOURCE_IDENTICAL=1` (1167 tracked source files, 0 drift).
- **Repo guards (`verify.sh --full`)**: all 10 checks passed (`SFC size ok`, `local dates ok`, `e2e helpers ok`, `e2e testids ok`, `untracked specs ok`, `isBlank ok`, `module boundaries ok`, `migration versions ok`, `stale ticket statuses ok`, `AI HTTP timeouts ok`).
- **Frontend lint, build & Vitest**: `eslint . --max-warnings 0` passed; `vue-tsc -b && vite build` passed; Vitest `125 passed` files, `940 passed` tests.
- **Backend Maven (`./mvnw -B verify -DforkCount=0`)**: `Tests run: 1340, Failures: 0, Errors: 0, Skipped: 8` (`BUILD SUCCESS`; skipped 8 = `DeepSeekManualIT` 2, `ManualImportIntegrationTest` 2, `PerformanceBenchmarkIT` 2, `GoldenConstraintLiveEvalIT` 1, `PostgresContainerIT` 1 — opt-in manual/live/Docker tests skipped by design in local no-Docker zero-network mode).
- **Playwright E2E (`PAIBAN_E2E_ISOLATED=1`)**: `162 passed (17.1m)`.
- **Two-axis `/code-review` summary**:
  - Standards review flagged 2 E2E helper-duplication & landing-page navigation issues across new E2E specs; Spec review found 0 missing requirements and 2 edge-case bugs (grade/multi-class `CLASS_UNAVAILABLE` leaking into `teacherBlocks`; multi-round `/resolve` dropping prior inline overrides). All 4 findings were fixed and regression-tested prior to the final verification run (`f705b796`).
