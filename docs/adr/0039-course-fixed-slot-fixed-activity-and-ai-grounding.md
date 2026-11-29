# 课程固排、固定活动占位与 AI 约束语义锚定

Status: accepted（2026-11-29，技术拍板点 1–3 全选方案 A，规格已发布至 `.scratch/ai-constraint-grounding/spec.md`）

## 背景

真实学校测试中，「每周一第7节固定为班会课」「每周五第7节固定为全体教师会议」「所有行政周五上午不安排上课」「毕业班数学尽量上午上」等高频口语要求在现行 AI 帮填中出现大量拒收，根本原因在于三处能力与契约断层：

1. 约束目录缺少「课程固排」能力，`CLASS_UNAVAILABLE` 被硬编码禁止自然语言生成且缺少可选活动名称标签（无法在课表与 PDF 上印出「全体教师会议」「班会」）；
2. 高频课程规则缺少按年级/行政班收窄范围的能力；
3. 模型上下文未注入本学期规则分组（含自动同步的班主任组）、完整作息时间及已有授课任务课程清单，也缺少原地创建分组与四类结构化诊断的闭环。

## 决定

1. **保持 Neuro-Symbolic 边界与单一约束快照（ADR-0003 / ADR-0028）**
   大模型只负责语义理解、澄清、等价翻译与结构化诊断；Timefold 求解器、草稿校验（`ConstraintChecker`）、调代搜索与独立校验（`SwapPlanner`）、影响预估（`RuleImpactService`）及前端规则编译器（`compiler.ts`）仍全链路共享同一套确定性目录与 `ConstraintSettings` 快照。AI 建议绝不静默自动保存，手工规则页与 AI 帮填共用同一套 `RuleCard` / `constraint_entry` 结构。

2. **固定活动占位（FixedActivityBlock）采用零迁移方案，三视角与导出同源渲染**
   - **存储**：扩展现有 `CLASS_UNAVAILABLE` 的 `params_json`，增加可选 `activityLabel`（`ParamType.TEXT`，trim 后 ≤30 字；空值保持普通「不上课」语义），复用 `constraint_entry` 表，不新增 Flyway 迁移，继续保留「全校，除了某班」例外语义。
   - **渲染与契约兼容**：严守 ADR-0008，`timetable_entry` 只保存真实授课条目，不在课程目录或任课表中造虚拟课。新增单一后端活动占位解析器及只读端点 `GET /api/timetable/activity-blocks`（不破坏 `/api/timetable/class/{id}` 与 `/api/timetable/teacher/{id}` 现有的 JSON 数组响应契约），草稿 `blockedSlots`、已发布课表网格三视角与 PDF/Excel 导出统一消费同一解析规则：全校级活动占位（含排除例外班后仍生效的全校范围）同时印在行政班课表、全校总课表与教师课表中；指定行政班活动占位仅印在该班课表与全校总课表中；无 `activityLabel` 的普通不上课时段在草稿显示「不上课」，在已发布课表与导出中留空。

3. **课程固排（CourseFixedSlot）与 4 类高频课程规则范围收窄**
   - **课程固排**：新增约束类型 `COURSE_FIXED_SLOT`（`ENTRY_BACKED` + `SLOT_GROUPED`），采用**槽位锚定**语义：对作用域内任课表中实际开设该课程的行政班，每个固排槽位必须排上一节该课程；若该课周课时大于固排槽位数，其余节次自由排课；未开设该课程的行政班不受强加。求解器通过 `TimetableSolution` 轻量 `FixedCourseSlotFact` 实现（不滥用 `@PlanningPin`），从而完整支持必须/尽量切换与草稿拖拽校验、调代校验及影响预估。
   - **按年级/行政班收窄范围**：在 `COURSE_FIXED_SLOT`、`COURSE_UNAVAILABLE`、`MAIN_SUBJECT_MORNING`、`COURSE_MAX_PER_DAY` 4 类高频课程规则的 `params_json` 中原生支持可选互斥的 `gradeId` / `classId`（均空表示全校，不静态展开为多条 `classId` 行，保证该年级后续新增行政班自动生效）。在 `Lesson` 与 `ConstraintContext.ClassView` 补齐 `gradeId`；`COURSE_MAX_PER_DAY` 的作用域优先级扩展为 `具体(课程+班) > 具体(课程+年级) > 具体课程(全校) > 课程组 > 全局`。其余 4 类低频课程规则（`SAME_COURSE_ONCE_PER_DAY`、`COURSE_SPREAD`、`CONSECUTIVE_LESSONS`、`PE_LAST_PERIOD_AVOID`）维持全校课程粒度。

4. **AI 约束上下文锚定、原地补齐、四类诊断与评测集重建**
   - **上下文注入**：向模型注入本学期全部 `RuleGroup`（教师组含自动同步的班主任组、课程组、时间组）、`Period` 完整信息（`label`、`startTime`、`endTime`）、年级与行政班列表，以及本学期已有授课任务的课程清单。
   - **语义降维与双路径分流**：放开 `CLASS_UNAVAILABLE` 的自然语言生成限制；支持正反等价口语（如「音体美尽量排下午」→ 课程组 `COURSE_UNAVAILABLE` 上午节次「尽量」）编译为 1~N 条原子规则并透明展示展开含义。识别「固定某节为某课」时，若本学期任课表已有该课程则生成 `COURSE_FIXED_SLOT`；若无则在建议卡片提供一键「转为固定活动占位」或「保留提示去任课表先建课」。
   - **原地补齐与四类结构化诊断**：未就绪/拒答统一归类为四类诊断（① 缺基础数据；② 缺定义或重名歧义；③ 超出系统能力边界；④ 与作息或已有规则矛盾）。缺教师/课程群体时卡片内直接展开多选框，支持一键创建 `RuleGroup` 落库并触发 `/resolve` 服务端重验；缺星期/节次/数值时也在卡片内原地补齐走 `/resolve`，不重复调用大模型且保持原始 `model_content` 只读不覆盖。
   - **评测集重建**：在 `backend/src/test` 重建黄金评测套件，对齐原 C01–C22 与现行 19 类约束目录（如 C03 改由教师组表达、已下线教室要求归入第 ③ 类诊断、C19 毕业班数学上午升级为 `READY`），并追加 3 条真实失败语料及等价变体作为固定回归基线。

## Considered Options

- **方案 B1（固定活动占位新增 Flyway `V60` 发布快照表）**：拒绝。会扩充发布/撤回链路及导出快照状态维护，与现有 `CLASS_UNAVAILABLE` 实时草稿拦截模型形成双轨；零迁移复用 `params_json` + 统一解析器更简洁且可逆。
- **方案 B2（全部 8 类课程规则放开年级/班级，或将年级静态展开为 `classId` 列表）**：拒绝。静态展开会导致条目膨胀且新增行政班漏生效；全部 8 类放开则会显著增加规则卡片与 `compiler.ts` 复杂度，聚焦 4 类高频规则即可覆盖已验证的真实需求。
- **方案 B3（剔除原 C01–C22 中涉及已下线类型的评测条目）**：拒绝。将旧语料按现行目录重构（含第 ③ 类拒答覆盖）才能真正防止新旧语义退化。

## Consequences

- `CLASS_UNAVAILABLE` 的活动名称修改后会即时反映在已发布课表展示与导出中（不影响已排授课条目与调代基线）。
- 放开 `CLASS_UNAVAILABLE` 自然语言生成后，需严格保持 `ConstraintProposalNormalizer` 与 `ConstraintConfigService` 的「全校 vs 指定班级矩形」及冲突检测护栏。
- 旧的 `constraint_entry` 数据无需迁移脚本即可平滑兼容：缺失 `activityLabel`、`gradeId`、`classId` 时默认按原有普通禁排与全校课程语义读取。
