# 课程固排、固定活动占位与 AI 约束上下文锚定

Status: accepted

2026-11-29 确认方案 1 到 3 均采用 A 方案，正式规格见 [.scratch/ai-constraint-grounding/spec.md](../../.scratch/ai-constraint-grounding/spec.md)。

## 背景

在真实学校测试中，「每周一第7节固定为班会课」「每周五第7节固定为全体教师会议」「所有行政周五上午不安排上课」「毕业班数学尽量上午上」这类口语规则经常被 AI 帮填拒绝。原因有三点。

1. 约束目录缺少「课程固排」，`CLASS_UNAVAILABLE` 禁用自然语言生成且没有可选活动名称字段，课表与导出 PDF 上无法印出「全体教师会议」「班会」等名称。
2. 高频课程规则不支持按年级或行政班收窄作用范围。
3. 模型上下文缺少本学期的 `RuleGroup`、完整作息起止时间，以及任课表中已开设的课程清单，建议卡片也无法原地创建分组并完成四类结构化诊断。

## 决定

1. **Neuro-Symbolic 边界与单一约束快照（ADR-0003、ADR-0028）。** 大模型只负责语义理解、澄清、等价翻译与结构化诊断。Timefold 求解器、草稿校验 `ConstraintChecker`、调代搜索与独立校验 `SwapPlanner`、影响预估 `RuleImpactService` 及前端规则编译器 `compiler.ts` 全链路共用同一套确定性目录与 `ConstraintSettings` 快照。AI 建议绝不静默自动保存，手工规则页与 AI 帮填共用同一套 `RuleCard` 和 `constraint_entry` 结构。

2. **固定活动占位零迁移存储与三视角同源渲染。** 扩展 `CLASS_UNAVAILABLE` 的 `params_json`，增加可选 `activityLabel`（`ParamType.TEXT`，trim 后不超过 30 个字符；空白视作未设置），继续复用 `constraint_entry` 表且不新增 Flyway 迁移，保留「全校，除了某班」例外语义。严守 ADR-0008，`timetable_entry` 只保存真实授课条目，不在课程目录或任课表中创建虚拟课程。新增后端解析器 `FixedActivityResolver` 与只读接口 `GET /api/timetable/activity-blocks`，保持 `/api/timetable/class/{id}` 与 `/api/timetable/teacher/{id}` 原有 JSON 数组响应契约。草稿 `blockedSlots`、已发布课表三视角网格与 PDF/Excel 导出使用同一套规则：全校级活动占位和排除例外班后生效的全校活动占位同时渲染在行政班课表、全校总课表与教师课表中；指定行政班的活动占位只渲染在该班课表与全校总课表中；未填写 `activityLabel` 的普通不上课时段在草稿显示「不上课」，在已发布课表与导出文件中保持留空。

3. **课程固排（CourseFixedSlot）与 4 类高频课程规则范围收窄。**
   - 目录新增 `COURSE_FIXED_SLOT`（`ENTRY_BACKED` 与 `SLOT_GROUPED`），采用槽位锚定语义。对于作用域内任课表中实际开设该课程的行政班，每个固排槽位必须排上一节该课程；该课周课时多出的其余节次自由排课；未开设该课程的行政班不受强加。求解器在 `TimetableSolution` 中通过轻量 `FixedCourseSlotFact` 事实计分，不使用 `@PlanningPin`，从而支持「必须」与「尽量」切换、草稿拖拽校验、调代校验及影响预估。
   - 在 `COURSE_FIXED_SLOT`、`COURSE_UNAVAILABLE`、`MAIN_SUBJECT_MORNING`、`COURSE_MAX_PER_DAY` 4 类高频课程规则的 `params_json` 中支持可选且互斥的 `gradeId` 与 `classId`。两者均为空时表示全校，保存按年级生效的规则时不静态展开为多条 `classId` 记录，确保同年级后续新增行政班自动覆盖。`Lesson` 与 `ConstraintContext.ClassView` 补齐 `gradeId`。`COURSE_MAX_PER_DAY` 的作用域解析优先顺序依次为 `具体(课程+班)`、`具体(课程+年级)`、`具体课程(全校)`、`课程组`、`全局`。其余 4 类低频课程规则（`SAME_COURSE_ONCE_PER_DAY`、`COURSE_SPREAD`、`CONSECUTIVE_LESSONS`、`PE_LAST_PERIOD_AVOID`）维持全校课程粒度。

4. **AI 上下文锚定、原地补齐、四类诊断与评测集重建。**
   - 向模型注入脱敏后的当前学期全部 `RuleGroup`（教师组含自动同步的班主任组、课程组、时间组）、`Period` 完整信息（`label`、`startTime`、`endTime`）、年级与行政班列表，以及任课表中已开设的课程清单。
   - 放开 `CLASS_UNAVAILABLE` 的自然语言生成限制，支持正反等价口语（如将「音体美尽量排下午」编译为课程组 `COURSE_UNAVAILABLE` 上午节次「尽量」）展开为 1 到 N 条原子规则并展示展开说明。识别「固定某节为某课」时，若任课表已有该课程则生成 `COURSE_FIXED_SLOT`；若无则在建议卡片提供一键「转为固定活动占位」或保留去任课表先建课的提示。
   - 将未就绪与拒答归类为四类诊断：1. 缺基础数据；2. 缺定义或重名歧义；3. 超出系统能力边界；4. 与作息或已有规则矛盾。缺教师或课程群体时，卡片直接展开成员多选框，支持一键创建 `RuleGroup` 落库并调用 `/resolve` 重验；缺星期、节次或数值时在卡片内补齐后走 `/resolve`，不重复调用大模型且保持原始 `model_content` 只读不覆盖。
   - 在 `backend/src/test` 重建黄金评测套件，将原 C01 到 C22 与现行 19 类约束目录对齐（如 C03 改由教师组表达、已下线场地要求归入第 3 类诊断、C19 毕业班数学上午升级为 `READY`），并追加 3 条真实失败语料及等价变体作为固定回归基线。

## Considered options

- 方案 B1：为固定活动占位新增 Flyway `V60` 发布快照表。拒绝，因为这会扩大发布与撤回链路及导出快照状态维护成本，并与实时草稿禁排模型产生双轨逻辑；复用 `params_json` 与统一解析器更简单且可逆。
- 方案 B2：向全部 8 类课程规则开放年级与班级范围，或将年级静态展开为 `classId` 列表。拒绝，因为静态展开会导致条目膨胀且新增行政班无法继承；聚焦 4 类高频课程规则已覆盖实际场景需求。
- 方案 B3：删除原 C01 到 C22 中涉及已下线类型的评测条目。拒绝，按现行目录重构旧语料并验证第 3 类拒答诊断才能防止新旧语义退化。

## Consequences

- 修改 `CLASS_UNAVAILABLE` 的 `activityLabel` 后，已发布课表展示与导出文件会即时体现最新标签，不影响已排授课条目和调代基线统计。
- 放开 `CLASS_UNAVAILABLE` 自然语言生成后，`ConstraintProposalNormalizer` 与 `ConstraintConfigService` 必须坚持全校与指定班级的矩形分组规则及冲突检查。
- 存量 `constraint_entry` 数据无需迁移脚本即可直接兼容；缺少 `activityLabel`、`gradeId` 或 `classId` 时按原有的普通不上课时段与全校课程语义读取。
