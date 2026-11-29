# 04: AI 约束上下文锚定、语义降维与四类结构化诊断（后端与契约）

**What to build:** 升级自然语言约束后端链路：向大模型注入当前学期规则分组（含自动同步的班主任分组）、完整作息时间、年级与行政班映射、已有授课任务的课程清单以及关键既有规则摘要；放开「每周不上课时段」自然语言生成并接入「课程固排」与年级/班级收窄；支持 1→N 正反等价编译、班会类需求任课表存在性双路径分流、四类结构化诊断以及不重调大模型的多能力 `/resolve` 重验契约。

**Blocked by:** 01 — 固定活动占位（FixedActivityBlock）全链路与课表/PDF 渲染, 02 — 高频课程规则按年级/行政班收窄范围, 03 — 课程固排（CourseFixedSlot）约束全链路

**Status:** ready-for-agent

参考：[正式规格](../spec.md)、[ADR-0039](../../../docs/adr/0039-course-fixed-slot-fixed-activity-and-ai-grounding.md)

## Acceptance criteria

- [ ] AI 上下文构建在脱敏（不含联系方式）前提下完整注入：本学期教师组（含自动同步的「班主任」及各年级班主任组）、课程组、时间组、完整课节（`label`/`startTime`/`endTime`）、年级与行政班列表、本学期已有授课任务的课程清单（`activeCourseNames`）及已启用的关键禁排/固排规则摘要。
- [ ] 解除「每周不上课时段」的自然语言禁令并允许生成带 `activityLabel` 与例外班级的固定活动占位；同步开放「课程固排」、高频课程规则的年级/行政班范围及教师组/课程组/时间组引用；支持将正反等价口语（如「音体美尽量排下午」「全体教师开会」）编译为 1~N 条原子规则并输出 `equivalenceNote` 透明解释。
- [ ] 确定性实现「固定某节为某课」双路径分流：若所指课程在当前学期 `activeCourseNames` 中则生成「课程固排」；若不在则规范化为 `NEEDS_INPUT`（诊断类别 `MISSING_DATA`）并附带两个可执行动作（一键转为固定活动占位 / 保留去任课表先建课提示），绝不静默伪造课程或退化扩大范围。
- [ ] 重构建议 DTO 的未就绪/拒答返回结构，明确归类四类 `ProposalDiagnosticCategory`（`MISSING_DATA`、`MISSING_DEFINITION_OR_AMBIGUOUS`、`OUT_OF_CAPABILITY`、`CONFLICT_WITH_SCHEDULE_OR_RULES`），并在规范化阶段对新建议与本学期作息及已有生效规则（如全校不上课时段 vs 硬课程固排）做矛盾检测。
- [ ] 扩展 `/resolve` 接口支持 `teacherGroupId`、`courseGroupId`、`timeGroupId`、`gradeId`、`targetType`、`activityLabel`、`exceptClassIds`、`days`、`periods`、`values`、`strength` 的组合重验；严格保持不再次调用大模型、不覆盖审计表原始 `modelContent`，且未保存前不改动任何生效配置。
- [ ] 补齐使用确定性 AI stub 的 REST 集成测试与规范化器单元测试，验证上下文字段完整性、1→N 等价展开、双路径分流、四类诊断分类、规则矛盾检测、`/resolve` 幂等重验及原始模型输出不可变审计。
