# 01: 占位教师持久化标识与双工作表任课表后端解析/导出

**What to build:** 为教师实体新增非破坏性 `placeholder` 标识（`V68` 迁移，`V60..V67` 已在 `main` 占用），扩展 `TeachingMatrixWorkbook`、`TeachingMatrixPlanner` 与 `TeachingMatrixService` 完整支持甲方标准「双 Sheet 工作簿」（Sheet 1《各科课时统计》含合并标题行、每周总节数列与底部合计行 + Sheet 2《各班级教师任课表》），同时 100% 兼容既有单 Sheet 任课表；在导入预演阶段确定性识别「信息技术」等疑似学科/岗位占位名，支持双路径决定（批量替换为已有/新建真实教师，或按占位教师先导入），并提供导入后批量替换占位教师的单事务接口。

**Blocked by:** None (can start immediately)

**Status:** in-progress

参考：[正式规格](../spec.md)、[ADR-0040](../../../docs/adr/0040-scheduling-pipeline-dual-sheet-and-rule-primitives.md)、[ADR-0038](../../../docs/adr/0038-course-weekly-hours-and-teaching-matrix.md)

## Scope

- 数据库与基础域：`backend/src/main/resources/db/migration/V68__teacher_placeholder_flag.sql`、`Teacher.java`、`FoundationDtos.java`、`FoundationService.java`
- 任课表解析、预演、落库、导出与批量替换：`TeachingMatrixWorkbook.java`、`TeachingMatrixPlanner.java`、`TeachingMatrixPreviewKey.java`、`TeachingMatrixService.java`、`TeachingMatrixDtos.java`、`TeachingMatrixController.java`
- 后端单测与集成测试：`TeachingMatrixWorkbookTest.java`、`TeachingMatrixIntegrationTest.java` 等
- 不在范围：前端弹窗与页面交互（见票 04）、排课流程体检接口（见票 02）

## Acceptance criteria

- [ ] 新增 Flyway 迁移 `V68__teacher_placeholder_flag.sql`（`V60..V67` 已在 `main` 占用）：`ALTER TABLE teacher ADD COLUMN placeholder BOOLEAN NOT NULL DEFAULT FALSE;`；`Teacher` 实体与 `TeacherDto` 同步暴露 `placeholder` 字段，在 Hibernate `ddl-auto=validate` 下全量通过，既有教师数据默认均为 `false`。
- [ ] `TeachingMatrixWorkbook.read` 自动扫描全部工作表，跳过表头上方合并大标题行、忽略汇总列（`每周总节数`/`总课时`/`总节数`/`合计`/`小计`）与底部汇总行（`合计`/`总计`/`小计`），自动识别「1 张课时统计表 + 1 张教师任课表」双 Sheet 模板并按「行政班 × 课程」主键联合解析单元格级周课时与教师；同时保持既有单 Sheet 任课表向后兼容；对仅有课时表或多张同类型表返回明确中文阻断错误。
- [ ] 双 Sheet 联合校验准确处理边界：任课表有教师且课时表有正整数课时时采纳单元格级周课时（支持同年级不同班同科周课时差异）；课时表 > 0 而任课表未填教师时输出带行号和课程名的阻断错误；课时表为 0 且任课表为空时跳过；缺失课时时沿用课程默认 `weeklyHours` 或预演覆盖。
- [ ] `TeachingMatrixService.export`（导出与下载模板）统一产出标准双 Sheet 工作簿（Sheet 1《各科课时统计》含标题行、各班周课时、每周总节数列与底部合计行；Sheet 2《各班级教师任课表》），且导出结果可直接重新导入回环无损。
- [ ] `TeachingMatrixPlanner` 内置确定性占位教师检测纯函数：准确识别与学科高度重合（如「信息科技」列填「信息技术」）或带占位关键词（`待定`/`待分配`/`外聘`/`教研组`/`机房`/`占位` 等）的未建档名称，**不误伤**跨全年级任教的真实姓名（如「尤海秋」「彭晓蓓」）；未做决策的占位名阻断提交（`canCommit() == false`），并在 `Options` 支持 `REPLACE_EXISTING`、`REPLACE_NEW`、`KEEP_AS_PLACEHOLDER` 三种显式决定且纳入 `TeachingMatrixPreviewKey` 防漂移。
- [ ] 新增 `POST /api/teaching-matrix/replace-placeholder`（权限 `Permissions.ASSIGNMENT_MANAGE`），在单事务加 `SchoolDataWriteLock` 下将指定学期（及可选年级）中指向某占位教师的有效授课任务批量改派给目标真实教师并记录审计日志；非法参数（如源与目标相同、目标不存在或已停用）返回 400。
- [ ] 新增代码遵循 `CODING_STANDARDS.md`（使用 `StringUtils.hasText`，不引入 `scheduling -> timetable/substitution` 依赖），后端单元测试与集成测试覆盖真实双 Sheet 夹具、单 Sheet 兼容、占位检测与替换全路径并全部通过。
