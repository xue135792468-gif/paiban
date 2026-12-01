# 第 1 期：可视化排课流程总控台、导航减法与双工作表任课表

Status: ready-for-agent
日期：2026-12-01
参考：[术语表](../../GLOSSARY.md)、[ADR-0040](../../docs/adr/0040-scheduling-pipeline-dual-sheet-and-rule-primitives.md)、[ADR-0038](../../docs/adr/0038-course-weekly-hours-and-teaching-matrix.md)、[ADR-0039](../../docs/adr/0039-course-fixed-slot-fixed-activity-and-ai-grounding.md)

## Problem statement

在重新与甲方对齐从零开始排课的真实使用路径后，现行系统存在三项直接影响上手与开局效率的体验断层：

1. **排课入口过多、过程不直观，且新旧引导重复堆叠。** 左侧一级导航并列 7 项，「数据管理」顶部平铺 9 个子页签，首页既有文字版「还差什么」又有 4 张与左侧菜单重复的快捷卡片，设置里还藏着需人工勾选完成的旧版 7 步向导 `/onboarding` 与首次弹窗新手教程。教务人员从零排课时既看不出当前走到哪一步、缺什么数据、为什么报错，也容易在「任课表」与「授课任务」、「AI 助手」与「设置 → AI 开关」之间迷路。
2. **后台仅检查“表是否为空”，缺少求解前静态数据体检。** 现有 `OnboardingService.hints()` 仅做布尔空表检查，无法在排课前主动暴露「某班周总课时超出作息净可用课节（扣除每周不上课时段后）」「存在未确认真实教师的占位教师」「课程固排与每周不上课时段直接打架」等高频卡点，也无法让用户点击报错直达具体修复位置。
3. **标准任课表格式不匹配且无法妥善处理学科占位名。** 甲方真实开局表格为双 Sheet Excel 工作簿（Sheet 1《各科课时统计》含合并标题行、每班各科周课时与底部合计行；Sheet 2《各班级教师任课表》为班级 × 课程的教师矩阵），且表格中常见以学科名代替教师名的占位写法（如「信息科技」整列填「信息技术」）。现有 `TeachingMatrixWorkbook` 遇到多 Sheet 直接报错拒收，也不识别或提醒占位教师。

## Solution

严守 ADR-0040 确立的演进边界：**完整保留 Timefold 求解器、共享校验器、草稿微调与调代课核心能力，不推倒重构**；通过「可视化流程总控台 + 4 项精准减法 + 双工作表任课表与占位教师闭环」完成第 1 期体验重塑：

1. **数据驱动的可视化排课流程总控台（`SchedulingPipeline`）与实时体检（`ReadinessDiagnostics`）。**
   - 后端新增只读体检端点 `GET /api/onboarding/pipeline`（支持可选 `semesterId`，默认当前学期），按「1. 初始数据准备 → 2. 排课规则设置 → 3. 自动排课 → 4. 手动微调与发布」4 个阶段实时扫描数据库，自动算出每阶段状态与逐条红/黄/绿灯诊断项及一键修复路由。
   - 首页 `/` 对具备排课/数据管理权限的管理员升级为**排课流程总控台**：默认展示**节点连线流程图**（方案 B，`flowchart`），并在「设置」页提供键值项 `ui.pipeline.layout`（复用 `app_setting`，合法值 `flowchart` / `stepper`），支持切换为**横向流水线步进**（方案 A，`stepper`）；首页画布本身不放置多余切换按钮。
   - 点击任意步骤节点或报错/提醒项，直接进入对应的全宽编辑页（保证大矩阵表与规则卡片操作视野），并在所有非首页编辑页顶部常驻轻量「◀ 返回排课流程 + 4 阶段状态点」返航条。
   - 不具备排课/数据管理权限的普通教师访问 `/` 时，呈现精简的教师个人工作台（直达课表查看与我的调代），不展示管理员排课流水线。

2. **做加法的同时执行 4 项结构减法，清空重复入口。**
   - **清空重复引导**：彻底移除旧首页文字版「还差什么」、4 张重复快捷卡、底部开发态「后端服务 UP」标签、手动勾选的 `OnboardingView.vue` 向导页、设置页 `#wizard-reenter` 与 `#tour-reopen` 卡片以及首次进站自动弹出的遮罩新手教程（`/onboarding` 路由保留重定向至 `/` 防止 404，`onboarding_progress` 数据表保留不删以保持非破坏性迁移）。
   - **收敛左侧导航**：将低频配置项「AI 助手」从左侧一级菜单移除，迁入「设置」二级页签「AI 配置」（`/settings/ai`，`/ai` 保留重定向至 `/settings/ai`）；左侧菜单清晰分为「排课主流程」（排课流程、课表工作台、排课规则、调代课）与「数据与系统」（数据管理、设置）两组。
   - **合并任课表与授课任务入口**：「数据管理」顶部页签中，对持 `assignment:manage` 的管理员仅保留「任课表」作为唯一默认排课输入入口，原「授课任务」收拢为任课表页右上角的「列表视图」切换按钮（`/data/assignments` 路由保留，仅持 `assignment:view:own` 的普通教师仍只看到自己的授课任务入口）。
   - **下沉导入配方**：将「导入配方」从「数据管理」顶部主标签移除，收拢为「数据导入」页右上角的次要管理按钮（`/data/recipes` 路由保留）。

3. **双工作表标准任课表（`DualSheetTeachingMatrix`）与占位教师（`PlaceholderTeacher`）双路径。**
   - 扩展 `TeachingMatrixWorkbook` 与 `TeachingMatrixPlanner`：将「Sheet 1《各科课时统计》+ Sheet 2《各班级教师任课表》」定为标准模板（下载模板与导出均产出该双 Sheet 结构），自动跳过顶部合并标题行、末行「合计/总计」及「每周总节数」等汇总列，按「行政班 × 课程」联合解析每班每科周课时与任课教师，同时保持对既有单 Sheet 任课表的 100% 向后兼容。
   - 新增非破坏性增量迁移 `V68__teacher_placeholder_flag.sql`（`teacher.placeholder BOOLEAN NOT NULL DEFAULT FALSE`，`V60..V67` 已在 `main` 占用），为「占位教师」提供确定性持久化标识。
   - 导入预演阶段确定性识别疑似学科/岗位占位名（如「信息技术」），标黄提醒并提供双路径：① 预演页当场批量指定已有真实教师或新建真实教师名；② 允许勾选按「占位教师」先导入参与排课，落库后在任课表显示黄灯徽章并在排课流程总控台持续挂黄灯提醒，且支持在任课表页一键批量替换为真实教师。

## Domain terms

本规格严格沿用 [GLOSSARY.md](../../GLOSSARY.md) 中的规范术语：
- **排课流程总控台 (SchedulingPipeline)**
- **数据就绪度体检 (ReadinessDiagnostics)**
- **双工作表任课表 (DualSheetTeachingMatrix)**
- **占位教师 (PlaceholderTeacher)**
- **任课表 (TeachingMatrix)** / **授课任务 (Assignment)** / **周课时数 (WeeklyHours)**
- **每周不上课时段 (WeeklyNoClassSlot)** / **课程固排 (CourseFixedSlot)**

## User stories

1. 作为第一次上手排课系统的教务管理员，我希望登录后首页直接展示「初始数据准备 → 排课规则设置 → 自动排课 → 手动微调与发布」节点连线流程图，一眼看清当前进度、已有数据量、缺失项与报错项，无需在多个菜单里来回翻找。
2. 作为习惯简洁进度条风格的教务管理员，我希望能在「设置」页将首页排课流程切换为「横向流水线步进」样式（默认是节点连线流程图），刷新和重新登录后保持生效，且首页画布不出现多余的切换按钮。
3. 作为教务管理员，我希望所有流程节点状态均由后端根据真实数据实时算出，绝不需要我手工点「标记完成」；当我在编辑页修完数据返回流程图时，红灯/黄灯自动变为绿灯。
4. 作为教务管理员，我希望在点「开始自动排课」前，系统自动核对每个行政班的周总课时是否超出作息净可用课节（已扣除对该班生效的「每周不上课时段」），若超标则在流程图标红阻断并给出「去任课表修复」一键直达按钮。
5. 作为教务管理员，我希望系统在自动排课前预检已启用的硬「课程固排」之间、以及硬「课程固排」与「每周不上课时段」之间是否在同一班同一槽位互相冲突，若冲突则在流程图标红阻断并给出「去规则页修复」一键直达按钮。
6. 作为教务管理员，我希望从流程图点击任意修复入口进入全宽编辑页（任课表、作息表、规则页等）时，页面顶部常驻细长的「◀ 返回排课流程」返航条与 4 阶段迷你状态点，随时一键回到流程图不迷路。
7. 作为教务管理员，我希望左侧菜单和「数据管理」顶部页签彻底精简，不再看到重复的「初始化向导」「新手教程弹窗」「首页 4 张重复快捷卡」「一级菜单 AI 助手」「并列的授课任务页签」「顶部导入配方页签」和「后端服务 UP」开发标签。
8. 作为教务管理员，我希望直接上传学校现成的双 Sheet Excel（Sheet 1《各科课时统计》含顶部标题与底部合计 + Sheet 2《各班级教师任课表》），无需手动删标题、删合计或拆表即可一次完成预演和导入，同时以前导过的单 Sheet 模板也能继续导入。
9. 作为教务管理员，我希望在任课表导出或下载模板时，拿到符合学校习惯的双 Sheet 标准模板（Sheet 1 课时统计 + Sheet 2 教师任课表）。
10. 作为教务管理员，我希望导入任课表时遇到「信息技术」这类以学科名代替具体老师名的单元格，系统标黄提醒并让我二选一：① 预演页当场批量指定真实教师；② 允许按「占位教师」先导入参与排课，之后随时从流程总控台黄灯提醒跳回任课表一键批量替换为真实教师。
11. 作为普通任课教师，我希望登录后首页仍简洁直达我的课表和调代申请，看不到管理员专属的排课流程总控台和顶部流程返航条。

## Implementation decisions

### 1. 数据模型与配置契约

- **增量迁移 `V68__teacher_placeholder_flag.sql`（仅新增可空安全布尔列，严格双向门；`V60..V67` 已在 `main` 占用）**：
  - `ALTER TABLE teacher ADD COLUMN placeholder BOOLEAN NOT NULL DEFAULT FALSE;`
  - `Teacher` 实体新增 `private boolean placeholder = false;`；`FoundationDtos.TeacherDto` 与 `SaveTeacherRequest` 补齐只读/可选 `placeholder` 字段（默认 `false`，保持既有调用方兼容）。
  - 既有教师全量默认为 `false`；仅当任课表导入时用户明确选择「按占位教师先导入」新建教师时置为 `true`。将占位教师在教师管理编辑为真实教师或通过批量替换清零引用后，对应警告自动消除。
- **流程展示布局配置（零迁移，复用 `app_setting`）**：
  - `SettingsService` 新增常量 `UI_PIPELINE_LAYOUT = "ui.pipeline.layout"`，默认值 `"flowchart"`，校验白名单仅允许 `"flowchart"`（节点连线流程图，方案 B）或 `"stepper"`（横向流水线步进，方案 A）。
  - 加入 `SettingsController.EDITABLE`（需 `settings:manage` 权限修改），同时加入 `GET /api/settings/public` 最小 allowlist 返回 `pipelineLayout`（与 `schoolName` 并列，不泄露任何集成密钥），使任意已登录管理员角色（即使无 `settings:manage` 权限）均可按学校设定渲染首页流程样式。

### 2. 后端数据就绪度体检（`SchedulingPipelineService`）

- **模块归属（严格遵守 `scripts/check-module-boundaries.sh`）**：
  - 落在 `com.paiban.onboarding` 模块（`SchedulingPipelineService` 与 `OnboardingController` 新增 `GET /api/onboarding/pipeline`），该模块已合法依赖 `foundation`、`scheduling`、`timetable`，绝不引入 `scheduling -> timetable` 反向依赖。
  - `GET /api/onboarding/pipeline` 接受可选参数 `?semesterId=<id>`（缺省取当前激活学期，若尚无学期则返回空学期开局态）；权限要求持有任一排课/基础数据/规则管理权限（或仅对普通教师返回 403/前端按权限分流，避免普通教师拉取全校排课体检细节）。
  - 既有 `GET /api/onboarding/status` 保留接口结构兼容，但 `showWizard` 恒返回 `false`（彻底停止旧向导强制弹窗/跳转）。
- **四阶段确定性体检规则**：
  ```ts
  type StageStatus = 'DONE' | 'READY' | 'WARNING' | 'ERROR' | 'BLOCKED' | 'RUNNING' | 'PENDING'
  type DiagnosticSeverity = 'OK' | 'WARNING' | 'ERROR'
  ```
  - **阶段 1 · 初始数据准备（`foundation`）**：
    - `SEMESTER_MISSING`（`ERROR`）：无有效学期 → `/data/semesters`
    - `PERIODS_MISSING`（`ERROR`）：当前学期作息课节数为 0 → `/data/semesters/{id}/schedule`
    - `GRADES_MISSING` / `CLASSES_MISSING`（`ERROR`）：无启用年级或行政班 → `/data/grades` 或 `/data/classes`
    - `TEACHERS_MISSING`（`ERROR`）：无启用教师 → `/data/teachers`
    - `COURSES_MISSING`（`ERROR`）：无启用课程 → `/data/courses`
    - `ASSIGNMENTS_MISSING`（`ERROR`）：当前学期有效授课任务数为 0 → `/data/teaching-matrix`
    - `CLASS_CAPACITY_EXCEEDED`（`ERROR`，按行政班逐条输出）：`sum(active assignments.weeklyLessons) > (totalSchedulePeriods - distinctEffectiveClassUnavailableSlots(classId))` → `/data/teaching-matrix?semesterId={sid}&gradeId={gid}&classId={cid}`
    - `PLACEHOLDER_TEACHER_ASSIGNED`（`WARNING`，按占位教师聚合输出，注明涉及课程与班级数）：存在有效授课任务指向 `teacher.placeholder == true` → `/data/teaching-matrix?semesterId={sid}&gradeId={gid}&highlightTeacherId={tid}`
    - `CLASS_WITHOUT_ASSIGNMENTS`（`WARNING`，按班级聚合）：存在启用行政班在本学期有效授课任务数为 0 → `/data/teaching-matrix?semesterId={sid}&gradeId={gid}&classId={cid}`
  - **阶段 2 · 排课规则设置（`rules`）**：
    - 统计当前学期已启用的约束要求条数（含固排与固定活动占位）与规则分组数；
    - `RULE_FIXED_SLOT_CONFLICT`（`ERROR`）：同一行政班同一 `(dayOfWeek, periodNo)` 存在两条及以上不同课程的生效硬 `COURSE_FIXED_SLOT`（按年级/全校作用域仅对实际在任课表开设该课的行政班展开校验）→ `/rules`
    - `RULE_FIXED_SLOT_UNAVAILABLE_CONFLICT`（`ERROR`）：某开设该课的行政班的生效硬 `COURSE_FIXED_SLOT` 与对该班生效的 `CLASS_UNAVAILABLE` 重叠在同一 `(dayOfWeek, periodNo)` → `/rules`
    - 无 `ERROR` 时：已配置规则为 `DONE`，未配置自定义规则为 `READY`（提示「已内置防冲突底线，可直接排课或按需添加规则」）。
  - **阶段 3 · 自动排课（`scheduling`）**：
    - 若阶段 1 或阶段 2 存在任意 `ERROR`，阶段 3 状态固定为 `BLOCKED`（禁用主按钮，明确列出阻断原因条数）。
    - 否则读取当前学期最新排课任务与草稿摘要：运行中为 `RUNNING`；尚无草稿为 `READY`（主动作前往 `/workbench`）；已有草稿为 `DONE`（或存在硬冲突/不可发布时附带 `WARNING` 提示，状态判定严格读取完整 `publishable` 布尔结果，绝不以 `hardConflicts === 0` 单一反推）。
  - **阶段 4 · 手动微调与发布（`publish`）**：
    - 尚无草稿且未发布 → `PENDING`；
    - 已有草稿但尚未发布 → `READY`（一键直达最新草稿微调 `/workbench/drafts/{latestDraftId}`）；
    - 已发布基线课表 → `DONE`（展示最近发布时间与「查看已发布课表」`/workbench/timetable` 及「进入草稿微调」入口）。

### 3. 双工作表任课表解析与占位教师双路径

- **双工作表识别与联合解析（`TeachingMatrixWorkbook` & `TeachingMatrixPlanner`）**：
  - 扫描工作簿全部 Sheet，对每张 Sheet 寻找首个含 `"班级"` 单元格的表头行（自动跳过其上方的合并大标题行，如 `2025学年八年级第一学期 各科周课时统计（单位：节/周）`）。
  - 表头清理后自动忽略汇总列（`每周总节数`、`总课时`、`总节数`、`合计`、`小计`）；读取数据行时自动跳过「班级」列值为 `合计` / `总计` / `小计` 的汇总行。
  - **自动判别工作表角色**：
    - 若表头含 `"班级"` 且除 `班级/人数/班主任` 外的有效数据格全部为非负整数（或数字字符串），判为 **课时统计表（`HOURS`）**；
    - 否则若有效数据格包含文本姓名，判为 **教师任课表（`TEACHERS`）**。
  - **三种合法/非法工作簿形态**：
    1. **1 张 `HOURS` + 1 张 `TEACHERS`（双 Sheet 标准模板）**：按规范化班名/班号与课程名主键联合，将 `HOURS` 表的每班每科周课时写入对应单元格 `cellWeeklyHours`。
       - 若 `TEACHERS` 有值且 `HOURS` 该格为正整数 → 直接采纳该单元格周课时（允许同年级不同班同科不同周课时）；
       - 若 `TEACHERS` 有值但 `HOURS` 缺失该课程或该格为空 → 回退课程默认 `weeklyHours` 或预演 UI 手填覆盖（缺失则标 `missingHours`）；
       - 若 `HOURS` 该格 > 0 但 `TEACHERS` 对应格为空 → 产生行级阻断错误 `ImportError(row, course, "课时表有周课时但任课表未填任课教师")`；
       - 若 `HOURS` 该格 == 0 且 `TEACHERS` 为空 → 视为未开设，跳过。
    2. **仅 1 张 `TEACHERS`（既有单 Sheet 模板）**：完全保持既有解析与周课时回退行为（100% 向后兼容）。
    3. **其余组合**（如无表头、超过 1 张 `TEACHERS`、超过 1 张 `HOURS`、仅有 `HOURS` 无 `TEACHERS`）：返回明确中文阻断错误。
  - **模板下载与导出（`TeachingMatrixService.export`）**：
    - 导出与模板下载统一产出双 Sheet 工作簿：Sheet 1 `各科课时统计`（含标题行、各班各科周课时、每周总节数列、底部合计行），Sheet 2 `各班级教师任课表`（`班级 | 人数 | 班主任 | 各课程列`）。
- **疑似占位教师检测与双路径决策**：
  - 确定性检测规则（纯函数，避免误伤真名如一人教 14 班的「尤海秋」「彭晓蓓」）：当单元格教师名未命中本地非占位教师时，满足以下任一条件即标为 `suspectedPlaceholder = true`：
    1. 命中本地已存在的 `placeholder == true` 教师；
    2. 与本工作簿或课程目录中任一课程名高度重合（标准化去除 `课/老师/教师/与健康/活动/技术/科技` 等后缀后相等，或互为包含，或共享 ≥ 2 字前缀且位于对应课程列，如「信息技术」↔「信息科技」）；
    3. 命中明确占位后缀/关键词（`待定`、`待分配`、`未定`、`暂定`、`外聘`、`教研组`、`备课组`、`学科组`、`机房`、`微机室`、`占位`、`TBA`、`TBD`）。
  - **预演选项扩展（`TeachingMatrixDtos.Options`）**：
    - 新增可选 `Map<String, TeacherResolution> teacherResolutions`（键为原始占位名）：
      - `REPLACE_EXISTING`（指定 `teacherId`）：将本次导入中该占位名全部替换为指定已有真实教师；
      - `REPLACE_NEW`（指定 `teacherName`）：将本次导入中该占位名全部替换为新真实教师名（`placeholder = false`）；
      - `KEEP_AS_PLACEHOLDER`：明确确认按占位教师导入（新建或复用 `placeholder = true` 的教师）。
    - 当 `report.suspectedPlaceholders` 中存在尚未给出决定的项时，`canCommit()` 返回 `false`，前端预演弹窗展示黄色警示卡要求管理员对每项占位名完成二选一后点击「更新预演」再确认导入。
  - **导入后一键批量替换占位教师**：
    - 新增端点 `POST /api/teaching-matrix/replace-placeholder`（权限 `assignment:manage`），入参 `{ semesterId, gradeId?, placeholderTeacherId, targetTeacherId }`，单事务将作用域内所有指向该占位教师的有效授课任务改派给目标真实教师，并记录 `ASSIGNMENT_BATCH_REPLACE` 审计日志；若目标教师与原占位教师相同或目标教师不存在则 400 拒绝。

### 4. 前端减法瘦身、导航结构与 SFC 拆分约束

- **4 项减法落地清单**：
  1. 首页 `/`：具备排课/数据管理权限的角色渲染 `SchedulingPipelineView.vue`；无管理权限的普通教师渲染精简 `TeacherHomeView.vue`（课表 + 我的调代）。彻底移除旧版「还差什么」文本列表、4 张重复快捷卡、底部「后端服务 UP」标签、`OnboardingView.vue`、设置页 `#wizard-reenter` 与 `#tour-reopen` 卡片，以及 `MainLayout.vue` 中的首次自动弹窗新手教程逻辑。`/onboarding` 路由重定向至 `/`。
  2. 侧栏导航（`frontend/src/layouts/navigation.ts`）：拆分为两组——「排课主流程」（排课流程 `/`、课表工作台 `/workbench`、排课规则 `/rules`、调代课 `/substitution`）与「数据与系统」（数据管理 `/data`、设置 `/settings`）；移除一级菜单「AI 助手」，在 `SettingsLayout` 页签加入「AI 配置」（`/settings/ai`），并将 `/ai` 重定向至 `/settings/ai`；「设置 → 通用设置」保留 `AiSettingsCard` 或与「AI 配置」合并，确保不出现两处重复的 AI 入口（本规格明确：将 `AiSettingsCard` 迁入「AI 配置」页签，通用设置页不再重复展示 AI 开关）。
  3. 「数据管理」页签（`DataLayout.vue`）：对持 `assignment:manage` 权限的用户，「排课输入」分组仅展示「任课表」（`/data/teaching-matrix`）；「授课任务」（`/data/assignments`）收拢为任课表页工具栏右侧的「列表视图」切换按钮（在授课任务页顶部提供「返回任课表」按钮）。仅持 `assignment:view:own` 的普通教师仍保留「授课任务」页签。
  4. 「导入配方」下沉：从 `DataLayout.vue` 顶部「批量导入」分组移除「导入配方」页签，在 `DataImportView.vue` 页面头部右侧提供次要按钮「管理导入配方」跳转 `/data/recipes`。
- **顶部常驻排课流程返航条（`PipelineContextBar.vue`）**：
  - 挂载于 `MainLayout.vue` 内容区顶部（仅对具备排课流程权限的用户且当前路由非 `/` 时展示），提供「◀ 返回排课流程」按钮与 4 阶段迷你红/黄/绿状态点，状态由共享 Pinia store（`usePipelineStore`）统一拉取与刷新，避免切页重复抖动。
- **SFC 大小红线（严格 ≤ 600 行）**：
  - 排课流程总控台按职责拆分为：`SchedulingPipelineView.vue`、`PipelineFlowchart.vue`（默认方案 B）、`PipelineStepper.vue`（设置可切换方案 A）、`PipelineDiagnosticsPanel.vue`、`PipelineContextBar.vue`、`TeacherHomeView.vue`。
  - 任课表双 Sheet 预演与占位替换拆分为：`TeachingMatrixImportDialog.vue`、`PlaceholderResolutionPanel.vue`、`ReplacePlaceholderDialog.vue`。

## Testing decisions

所有测试验证外部可观察行为（HTTP 契约、数据库持久化、Excel 文件内容、纯函数输入输出与真实浏览器交互），不耦合私有方法实现：

1. **双 Sheet 解析与占位教师后端测试**：
   - 使用真实结构的双 Sheet 工作簿（含合并标题行、每班每科周课时、每周总节数列、底部合计行及含「信息技术」占位单元格的教师表）验证解析、联合、占位检测、双路径预演/提交、单 Sheet 向后兼容、以及双 Sheet 模板导出再回导的往返一致性。
   - 验证 `POST /api/teaching-matrix/replace-placeholder` 事务替换、权限守卫、审计日志与重复/非法参数拒绝。
2. **数据就绪度体检与布局设置后端集成测试**：
   - 验证 `GET /api/onboarding/pipeline` 覆盖空学期、缺作息、班级周课时超作息净可用课节（含扣除 `CLASS_UNAVAILABLE`）、占位教师黄灯提醒、硬固排冲突红灯阻断、草稿未发布与已发布基线等全场景。
   - 验证 `ui.pipeline.layout` 默认返回 `flowchart`，可修改为 `stepper`，拒绝非法值，且 `/api/settings/public` 仅返回最小白名单字段。
3. **前端单元测试（Vitest）**：
   - 覆盖精简后导航分组与权限落地路径、路由重定向（`/onboarding` → `/`、`/ai` → `/settings/ai`）、`PipelineFlowchart` / `PipelineStepper` 节点状态渲染与聚焦联动、`PlaceholderResolutionPanel` 双路径状态机。
4. **Playwright E2E 端到端测试**：
   - 覆盖教务管理员从首页默认节点流程图出发 → 识别容量超标红灯 → 点一键直达全宽任课表修复（核对顶部常驻返航条）→ 返回流程图变绿解锁排课；
   - 覆盖上传双 Sheet 任课表、识别「信息技术」占位教师分别走「批量指定真实教师」与「按占位先导入 + 从流程图黄灯直达任课表一键替换」两条路径；
   - 覆盖在「设置」页将流程样式切换为「横向流水线步进」并在首页生效；
   - 覆盖普通教师登录首页不显示管理员排课流程与返航条；
   - 同步更新或清理受 4 项减法影响的既有 E2E 用例与 `.agents/skills/verify-paiban/` 功能地图。

## Out of scope

- 第 2 期排课规则原语：半天留白配额（`HalfDayBlankQuota`）与禁止同日连堂（`CourseNoConsecutive`）
- 第 3 期钉钉组织同步扩展（待甲方提供钉钉后台截图确认企业部门树 vs 家校通讯录后再规划）
- 自动排课后的草稿微调交互改动与调代课功能改动（甲方明确表示满意，保持不动）
- 物理删除 `onboarding_progress` 数据库表（保留兼容，不做破坏性删表）
- 首页画布内置 A/B 样式切换按钮（严格仅在「设置」页提供切换，保持首页极简）

## Further notes

- 视觉交互蓝图已在交互原型评审中锁定：**默认方案 B（节点连线流程图）+ 设置可切方案 A（横向流水线步进）**，方案 C 已淘汰。
- 实施时须先确保 `docs/adr/0040-scheduling-pipeline-dual-sheet-and-rule-primitives.md` 与 `GLOSSARY.md` 已提交基线，并遵循 `AGENTS.md` 与 `CODING_STANDARDS.md` 全部门禁守卫。
