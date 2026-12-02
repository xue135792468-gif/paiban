# 钉钉双通讯录同步（内部教职工与家校年级班级）及预演体验收口

Status: ready-for-agent
日期：2026-12-02
参考：[术语表](../../GLOSSARY.md)、[ADR-0041](../../docs/adr/0041-dingtalk-dual-directory-sync-and-preview-polish.md)、[ADR-0023](../../docs/adr/0023-dingtalk-sync-scope-follows-permissions.md)、[ADR-0024](../../docs/adr/0024-dingtalk-sync-preview-and-merge.md)、[ADR-0036](../../docs/adr/0036-dingtalk-first-login-identity-and-password-recovery.md)、[ADR-0038](../../docs/adr/0038-course-weekly-hours-and-teaching-matrix.md)

## Problem statement

在与甲方确认真实钉钉组织数据维护方式后，明确学校通过**钉钉内部通讯录**维护教职工档案，通过**钉钉家校通讯录**维护学段、年级、行政班、学生人数与班主任。对照现行系统，存在三项必须解决的差距：

1. **家校通讯录同步能力空白。** 现行同步仅遍历内部通讯录并主动跳过负数 ID（如 `-7` 家校通讯录），导致年级、行政班、班级有效学生人数与班主任无法从钉钉直接同步，教务仍需手工建班或依赖 Excel 导入。
2. **内部通讯录预演存在防误操作体验债与通道探针缺口。** 存量内部通讯录预演未展示「补齐（MERGE）」条目的具体匹配依据（钉钉 UserID / 工号 / 手机）；当存在多名同名候选教师时，「全部合并同名教师」按钮仍允许批量一键合并；部门分组与排除按部门名称而非部门 ID 聚合；根部门名称硬编码；同时设置页缺少针对 `AgentId` 的工作通知发送探针，导致部署前无法端到端验证通知通道。
3. **首页排课流程总控台缺少钉钉同步快捷入口。** 已上线的 `SchedulingPipelineService` 在「组织与教师」诊断项中仅指向 `/data/grades` 或 `/data/classes`，当学校已启用钉钉集成时，未给出直达钉钉同步的引导动作。

## Solution

严守 ADR-0041 确立的边界，构建双通道预演同步与配置诊断闭环：

1. **内部通讯录（`DirectorySync`）保持仅同步教职工，并收口关键防误操作体验债。**
   - 内部通讯录递归遍历继续严格跳过 `id < 0` 的家校与特殊分支，确保学生与家长绝不会混入本地教师表；保持既有的匹配优先级（`dingtalk_user_id` → 工号 → 手机）及受保护管理员档案防自动首次绑定红线（ADR-0036）。
   - `DingTalkTeacherMatcher` 返回命中的具体匹配依据 `MatchBasis`（`DINGTALK_USER_ID` / `EMPLOYEE_NO` / `PHONE`），在预演表中明确展示。
   - 预演页「全部合并同名教师」按钮仅对**唯一候选**（`candidates.size === 1`）的疑似同名条目生效；存在 2 个及以上同名候选的条目必须由管理员逐条人工选择。
   - 部门 ID（`departmentId`）贯通预演分组与排除请求（保留按名称排除 `excludedDepartments` 的向后兼容），避免学校存在同名子部门时误合并或误排除；根部门名称采用接口实际返回名称（默认回退「根部门」）。

2. **新增独立的「家校通讯录同步（`HomeSchoolDirectorySync`）」（只读预演 → 显式确认落库）。**
   - 新增独立接口 `POST /api/integrations/dingtalk/home-school/sync/preview` 与 `POST /api/integrations/dingtalk/home-school/sync/confirm`（均受 `Permissions.INTEGRATION_MANAGE` 保护），与内部教职工同步分开执行。
   - **目标学期显式绑定**：预演与确认请求必须传入目标 `semesterId`（前端默认选中当前激活学期），严格遵守 ADR-0011 学期数据隔离。
   - **克制的落库粒度（不建学生花名册）**：从钉钉家校通讯录读取学段/年级节点、行政班节点、班级有效学生总数（写入 `AdminClass.studentCount`，不落库学生与家长个人档案）以及班主任 `userid`。
   - **班主任自动绑定与规则分组联动**：用钉钉返回的班主任 `userid` 匹配本地 `teacher.dingtalk_user_id`（仅匹配未删除教师）；命中后更新 `AdminClass.headTeacherId` 并发布 `HomeroomChangedEvent`，自动复用 ADR-0038 机制同步「班主任」及「{年级名}班主任」规则分组。若班主任尚未导入本地教师库，预演标黄提示「班主任尚未导入本地教师库」，允许先导入班级（班主任暂空）或先执行内部教职工同步。
   - **幂等匹配与非破坏性原则**：新增可空增量迁移 `V69__dingtalk_home_school_external_ids.sql`，为 `grade` 与 `admin_class` 增加 `dingtalk_dept_id BIGINT` 及 `(semester_id, dingtalk_dept_id)` 唯一索引（兼容 PostgreSQL 与 H2 2.3）；同步时优先按 `(semester_id, dingtalk_dept_id)` 匹配、次选按 `(semester_id, name)` 匹配；支持在预演页勾选要同步的年级/班级节点，确认时仅新增或更新人数与班主任，**绝不删除**本地已有年级或行政班。
   - **权限缺口隔离**：当钉钉租户未开通家校通讯录接口权限时，家校预演返回清晰的中文权限开通指引，绝不影响内部教职工同步与免登/通知功能。

3. **新增工作通知探针（`WorkNotificationProbe`）并串联排课流程总控台。**
   - 新增 `POST /api/integrations/dingtalk/test-notification`（受 `Permissions.INTEGRATION_MANAGE` 保护），读取当前登录管理员关联教师档案的 `dingtalk_user_id` 并调用工作通知发送测试消息，端到端验证 `AgentId` 与工作通知通道；未绑定钉钉或集成未启用时返回清晰提示，不写入业务表。
   - `SchedulingPipelineService` 在「组织与教师」诊断项中，当 `settings.dingtalkEnabled()` 为 `true` 时附带直达 `/settings/general#dingtalk-integration` 的快捷引导动作。

## Domain terms

本规格严格沿用 [GLOSSARY.md](../../GLOSSARY.md) 中的规范术语：
- **通讯录同步 (DirectorySync)**
- **家校通讯录同步 (HomeSchoolDirectorySync)**
- **匹配依据 (MatchBasis)**
- **工作通知探针 (WorkNotificationProbe)**
- **同步预演 (SyncPreview)** / **疑似同名 (SuspectedDuplicate)**
- **年级 (Grade)** / **行政班 (AdminClass)** / **班主任分组 (HomeroomGroup)**

## User stories

1. 作为学校超级管理员，我希望在设置页执行「预演内部教职工同步」时，每条「补齐」记录都清晰标注命中的匹配依据（钉钉 UserID / 工号 / 手机），且存在多名同名候选的记录不会被「全部合并同名教师」按钮误批量合并。
2. 作为学校超级管理员，我希望同步内部教职工时，同名子部门按部门 ID 独立分组和排除，不会因为两个年级下都有「语文组」而混在一起。
3. 作为学校超级管理员，我希望在设置页配置好 `AgentId` 后，点击「发送测试工作通知」即可给我的钉钉账号发一条测试消息，上线前直接验证工作通知通道可用。
4. 作为学校超级管理员，我希望在设置页选择目标学期后点击「预演家校通讯录」，查看钉钉家校通讯录中的年级、行政班、各班有效学生总数及匹配到的班主任姓名，并勾选需要同步的年级或班级。
5. 作为学校超级管理员，我希望确认导入家校通讯录后，系统自动在目标学期创建或更新年级、行政班、班级人数（`studentCount`）与班主任（`headTeacherId`），自动刷新「班主任」规则分组，且绝不删除我之前手工建立或任课表导入的本地班级。
6. 作为学校超级管理员，如果我在同步内部教职工之前先预演家校通讯录，遇到本地教师库尚未存在的班主任时，我希望预演界面以黄色提醒标出该班主任未匹配，并允许我先导入班级（班主任暂空）或提示我先同步教职工。
7. 作为学校超级管理员，如果学校钉钉应用尚未开通「家校通讯录」开放平台权限，我希望家校预演给出明确的权限开通提示，且不影响内部教职工同步与通知功能。
8. 作为教务管理员，当学校已启用钉钉集成但首页排课流程总控台检测到缺少年级、班级或教师时，我希望诊断面板能给出直达钉钉同步设置的快捷入口。

## Implementation decisions

### 1. 数据库增量迁移（`V69__dingtalk_home_school_external_ids.sql`）

- 严格遵守 H2 2.3 与 PostgreSQL 双兼容要求（不写 `CREATE UNIQUE INDEX ... WHERE`，标准唯一索引在两库中均允许多个 `NULL`）：
  ```sql
  ALTER TABLE grade ADD COLUMN dingtalk_dept_id BIGINT;
  ALTER TABLE admin_class ADD COLUMN dingtalk_dept_id BIGINT;

  CREATE UNIQUE INDEX uk_grade_semester_dingtalk_dept
      ON grade (semester_id, dingtalk_dept_id);

  CREATE UNIQUE INDEX uk_class_semester_dingtalk_dept
      ON admin_class (semester_id, dingtalk_dept_id);
  ```
- `Grade` 与 `AdminClass` 实体新增 `@Column(name = "dingtalk_dept_id") private Long dingtalkDeptId;`；`GradeRepository` 与 `AdminClassRepository` 新增 `findBySemesterIdAndDingtalkDeptId(Long semesterId, Long dingtalkDeptId)`。
- 当管理员软删除某个年级或行政班时，同步清空其 `dingtalkDeptId`（置 `null`），确保后续重新从家校通讯录同步该部门时不会触发唯一键冲突。

### 2. 钉钉开放平台端口扩展（`DingTalkClient`、`HttpDingTalkClient`、`FakeDingTalkClient`）

- **部门详情补充**：`DingTalkClient` 新增 `default DingDepartment getDepartment(long departmentId)`（默认回退 `new DingDepartment(departmentId, "根部门", null)`），`HttpDingTalkClient` 通过 `/topapi/v2/department/get` 读取真实根部门名称。
- **家校通讯录端口模型与方法**：
  ```java
  public enum HomeSchoolDeptType {
      CAMPUS, PERIOD, GRADE, CLASS, OTHER
  }

  public record DingHomeSchoolDept(
      long deptId,
      String name,
      HomeSchoolDeptType deptType,
      Long parentDeptId
  ) {}

  public record DingHomeSchoolClassRoster(
      long classDeptId,
      int studentCount,
      List<String> headTeacherUserIds
  ) {}
  ```
- `DingTalkClient` 新增两个端口方法：
  - `List<DingHomeSchoolDept> listHomeSchoolDepartments(Long superId)`：对接钉钉家校部门列表接口（`POST /topapi/edu/dept/list?access_token=...`，分页拉取 `super_id` 下的直接子部门，将 `dept_type` 映射为 `CAMPUS` / `PERIOD` / `GRADE` / `CLASS` / `OTHER`）。
  - `DingHomeSchoolClassRoster getHomeSchoolClassRoster(long classDeptId)`：对接钉钉家校人员列表接口（`POST /topapi/edu/user/list?access_token=...`），分页统计 `role="student"` 的去重学生总数作为 `studentCount`，并读取 `role="teacher"` 中标记为班主任（`is_head_teacher == true` 或 `role_type` 班主任标识，无显式标记时若仅 1 名老师则作为候选）的 `userid` 列表。
- **家校权限错误识别**：`DingTalkApiException` 新增 `isHomeSchoolPermissionDenied()` 判定（覆盖家校接口常见未授权错误码如 `60011`、`50004`、`88` 及权限拒绝提示），转换为明确中文引导：「钉钉家校通讯录权限未开通，请在钉钉开放平台为当前应用勾选『家校通讯录』读取权限后重试」。
- `FakeDingTalkClient` 同步补充确定性内存模型与重置方法（`addHomeSchoolDepartment`、`setHomeSchoolClassRoster`、`failHomeSchool`），保证 CI 与 E2E 零外网依赖。

### 3. 内部通讯录预演收口（`DingTalkTeacherMatcher`、`DingTalkSyncPlanner`、`DingTalkSyncDtos`、`DingTalkSyncPreview.vue`）

- `DingTalkTeacherMatcher` 新增 `enum MatchBasis { DINGTALK_USER_ID, EMPLOYEE_NO, PHONE }` 及 `record MatchResult(Teacher teacher, MatchBasis basis)`，保留原 `Optional<Teacher> match(DingUser)` 委托以兼容既有调用方。
- `DingTalkSyncPlan.Item` 新增 `MatchBasis matchBasis`（`MERGE` 时填充，其余为 `null`）；`DingTalkSyncDtos.SyncItemDto` 同步透出 `matchBasis` 与 `matchBasisLabel`（「匹配钉钉 UserID」「匹配工号」「匹配手机号」）。
- 部门 ID 贯通：`DingUser` 补充部门 ID 与名称映射（保留原有构造函数兼容）；`SyncPreviewDto.DepartmentGroupDto` 增加 `Long departmentId`；`ConfirmRequest` 与 `DingTalkSyncDecisions` 新增 `Set<Long> excludedDepartmentIds`（与既有 `excludedDepartments` 名称排除并存，任一命中即排除，仅当用户所属全部部门均被排除时才跳过该用户）。
- 前端 `DingTalkSyncPreview.vue`：
  - 在「补齐」条目说明区展示 `matchBasisLabel` 徽章；
  - `hasSingleCandidateSuspected` 仅统计 `category === 'SUSPECTED' && candidates.length === 1` 的条目；「全部合并同名教师」按钮仅在存在此类条目时显示，且只批量设置单候选条目，多候选条目保持 `SKIP` 并在提示文案中注明「多候选同名需逐条选择」。

### 4. 家校通讯录预演与确认（`HomeSchoolSyncPlanner`、`HomeSchoolSyncService`、`IntegrationController`）

- **树形归属解析规则（`HomeSchoolSyncPlanner`）**：
  - 从根节点递归遍历家校部门树，识别 `GRADE` 节点作为年级（保留遍历序作为 `sortOrder` 初始值），收集其子树下的 `CLASS` 节点作为该年级下的行政班；若存在未挂在 `GRADE` 下的顶层 `CLASS` 节点，归入名为「未分年级」的虚拟预览分组（可勾选跳过）。
  - 匹配目标学期（`semesterId`）本地现有年级与班级：优先匹配 `(semesterId, dingtalkDeptId)`，未命中则按 `(semesterId, name)` 匹配；命中后记录 `action = UPDATE`（若名称、所属年级、学生人数或班主任有变化）或 `UNCHANGED`，未命中则记录 `action = CREATE`。
  - 班主任匹配：取 `headTeacherUserIds` 首个非空 `userid` 匹配本地未删除教师 `teachers.findByDingtalkUserId(userId)`；命中则填充 `headTeacherId` 与 `headTeacherName`；未命中则 `headTeacherId = null` 并写入警告 `HEAD_TEACHER_NOT_FOUND`（「班主任在本地教师库中未找到，确认后将暂空班主任」）。
- **API 契约（均需 `Permissions.INTEGRATION_MANAGE`）**：
  - `POST /api/integrations/dingtalk/home-school/sync/preview`：请求 `{ semesterId: number }`（必填，缺失或学期不存在返回 400）；严格只读不写库不写审计，返回扫描统计、年级/班级预览列表（含 `gradeDeptId`、`gradeName`、`gradeAction`、班级列表 `classDeptId`、`className`、`classAction`、`studentCount`、`headTeacherUserId`、`headTeacherName`、`warning`）。
  - `POST /api/integrations/dingtalk/home-school/sync/confirm`：请求 `{ semesterId: number, selectedClassDeptIds: number[] }`；重新拉取家校目录并按勾选的班级集合在单事务（持有 `SchoolDataWriteLock`）中幂等写入年级与行政班（新建班自动同步创建 `TeachingClass`），若任一班级 `headTeacherId` 或所属年级发生变化则发布 `HomeroomChangedEvent`，最后记录 `DINGTALK_HOME_SCHOOL_SYNC` 审计日志（**绝不删除**未在本次家校目录中的本地班级）。

### 5. 工作通知探针与排课流程联动

- `POST /api/integrations/dingtalk/test-notification`（`Permissions.INTEGRATION_MANAGE`）：
  - 校验 `settings.dingtalkEnabled()` 为 `true` 且 `AgentId` 非空（否则 400 提示先启用集成并填写 AgentId）；
  - 读取当前登录用户的 `teacherId` 及关联教师的 `dingtalkUserId`（未关联教师或未绑定钉钉 ID 时返回 400 提示「当前管理员账号尚未绑定钉钉教师档案，请先在教师档案或钉钉免登绑定后再测试」）；
  - 在事务外调用 `DingTalkClient.sendWorkNotification(...)` 发送一条标题为「排课系统通知通道测试」的测试卡片；发送成功返回 `{ success: true, message: "测试工作通知已发送至「{教师名}」的钉钉" }`，失败返回 `{ success: false, message: "发送失败，请检查 AgentId 与应用工作通知权限" }`。
- `SchedulingPipelineService` 联动：
  - 在 `buildFoundationStage` 的 `org-teachers` 子节点与相关缺失诊断中，当 `settings.dingtalkEnabled()` 为 `true` 时，为缺失年级/班级/教师的诊断项补充 `dingtalkSyncRoute = "/settings/general#dingtalk-integration"` 元数据或快捷操作引导，方便管理员直接前往钉钉同步。

### 6. 前端组件与 SFC 大小红线（≤ 600 行）

- 拆分为独立组件，确保所有 SFC 远低于 600 行：
  - `frontend/src/components/DingTalkSyncPreview.vue`（保持 ≤ 500 行）
  - `frontend/src/components/HomeSchoolSyncPreview.vue`（新增家校预演组件，≤ 450 行）
  - `frontend/src/components/settings/DingtalkIntegrationActions.vue`（新增「预演家校通讯录」与「发送测试通知」按钮，≤ 200 行）

## Testing decisions

所有测试验证外部可观察行为（HTTP 契约、数据库持久化、审计记录、纯函数输出与真实浏览器交互）：

1. **内部通讯录收口与工作通知探针后端测试**：
   - 验证 `DingTalkTeacherMatcher` 返回精确 `MatchBasis`；验证多候选同名不触发批量全合并；验证同名为部门独立按 `departmentId` 分组与排除；验证 `POST /api/integrations/dingtalk/test-notification` 覆盖未绑定钉钉拒绝、未启用拒绝与发送成功场景。
2. **家校通讯录同步后端集成测试**：
   - 使用 `FakeDingTalkClient` 构建「学段 → 年级 → 行政班 + 学生人数 + 班主任」目录，验证 `preview` 只读分类、目标学期隔离、`confirm` 幂等创建/更新 `Grade` / `AdminClass`（含 `studentCount`、`headTeacherId`、`dingtalkDeptId`）并自动更新「班主任」规则分组、绝不删除本地已有班级、缺失班主任标黄警告、以及家校权限不足时的友好错误降级。
3. **前端单元测试（Vitest）**：
   - 覆盖 `DingTalkSyncPreview` 单候选与多候选合并边界、部门 ID 排除、匹配依据展示，以及 `HomeSchoolSyncPreview` 学期选择与节点勾选。
4. **Playwright E2E 端到端测试**：
   - 新增 `frontend/e2e/dingtalk-dual-directory-sync.spec.ts`，从默认落地页进入「设置 → 钉钉集成」完整走通内部教职工预演确认、发送测试工作通知、选择学期预演并确认家校通讯录同步，随后在「数据管理 → 行政班」与首页排课流程总控台验证同步后的年级、班级人数与班主任生效。
   - 同步更新 `.agents/skills/verify-paiban/` 验证地图。

## Out of scope

- 导入全校学生姓名、学号与家长联系方式花名册（仅同步行政班有效学生总数 `studentCount`）
- 自动删除本地已有年级或行政班
- 钉钉 Stream 模式长连接实时事件订阅客户端
- 电脑浏览器独立钉钉扫码登录（Web OAuth QR Login）
- 钉钉互动卡片审批回写
