# Settings centre and teacher profile dialog

The settings centre saves each configuration card separately with no page-level save button, gates DingTalk configuration and account audit views on super-admin permissions, gates notification delivery logs on `substitution:view`, keeps status tags on one line in the teachers table, uses a seven-field core teacher dialog plus a collapsible **更多信息** panel whose `dingtalkUserId` input requires `integration:manage`, and returns `subject` from `/api/teachers/options` for dropdown labels.

## Sub-features

- `settings-per-card-save` saves school info (`school-save`), pipeline layout (`PipelineLayoutCard`, `ui.pipeline.layout`: `flowchart` or `stepper`), and substitution policy (`policy-save`, holding `调课搜索窗口`, `最多变动几节课`, and `方案排序`) on `/settings/general`, while AI settings (`ai-save`) and provider/task configuration live on the sibling **AI 配置** tab (`/settings/ai`, `SettingsAiView.vue`). Each card sends only its own keys to `PUT /api/settings`. No 保存收件人 control is mounted on the page: `SubstitutionRecipientsCard.vue` still calls `PUT /api/settings/substitution-recipients`, but `SettingsView.vue` never renders it.
- `settings-dingtalk-and-logs` hides `#dingtalk-integration` (including `DingtalkConnectionProbe` / `dingtalk-probe`) unless `integration:manage` is granted, saves 保存钉钉配置 (`dingtalk-save`) by calling `PUT /api/integrations/dingtalk/config` followed by `PUT /api/settings` for `integration.dingtalk.event-token`, and displays **通知发送记录** (`NotificationDeliveryLogsCard`, calling `GET /api/notification-delivery-logs` on expand) when `substitution:view` is granted.
- `settings-advanced-folding` keeps 外部访问地址 inside collapsed 高级设置（外部访问地址）, keeps the AppKey/AppSecret connection probe visible inside `#dingtalk-integration`, removes AgentId, CorpId, and 事件令牌 from the DOM while 启用集成 is off, and omits the frozen 代课人选推荐 row.
- `account-audit-tab` mounts `/settings/account-audit` (`AccountAuditView`, `audit:view:account`) as a sibling tab beside `设置` (`/settings/general`), `AI 配置` (`/settings/ai`), `账号` (`/settings/users`), and `最近删除` (`/settings/recycle-bin`).
- `teacher-core-fields` renders 姓名 (required), 工号, 任教学科, 职位 (`data-testid="teacher-position"`), 人员类型 (`data-testid="teacher-staff-type"`: 任课教师 or 行政人员), 联系电话, and 状态 in 新建教师 and 编辑教师, shows a yellow `占位` badge next to `row.name` for placeholder teachers and a conditional **占位标识** switch (`data-testid="teacher-placeholder-switch"`) when editing a placeholder teacher, renders a 职位 column (`min-width="140"`) that appends a 行政 or 教师 tag (`data-testid="teacher-staff-type-{id}"`), renders a 平台绑定 column (`width="92"`) with 钉钉 for `bindingStatus === 'dingtalk'` and 未绑定 otherwise, sets the table's 状态 column to `width="92" min-width="92"` with `.status-tag` (`white-space: nowrap`), and compacts column widths (`1092px` total min-width) so **正常** and **已停用** display without clipping at `1440×900`.
- `teacher-more-info` hides 电子邮箱 and 钉钉 UserID (`data-testid="teacher-dingtalk-userid"`) inside `teacher-more-toggle` (**更多信息（电子邮箱、钉钉绑定）**), expands it when either field already has a value, and disables and omits `dingtalkUserId` on submit unless `integration:manage` is granted.
- `teacher-options-subject` returns `{ id, name, subject, placeholder }` (omitting `phone` and `email`) from `GET /api/teachers/options` so `/data/assignments` dropdowns display `姓名 (学科)` and `/data/teaching-matrix` flags placeholder teachers. Only `staffType=TEACHER` rows are returned: administrative staff stay on `/data/teachers` but never reach scheduling, homeroom, substitution, or rule-builder dropdowns.

## How to reach it

- Open **设置** in the left navigation bar (`/settings/general`). Each card has its own save button with no page-level 保存设置 button. Switch tabs for **AI 配置** (`/settings/ai`; legacy `/ai` and `/admin/ai-providers` redirect here), **账号**, **账号审计**, and **最近删除** according to permissions. The DingTalk card's 预演同步 / 发送测试通知 / 预演家校通讯录 journeys are documented in [DingTalk dual-directory sync](./dingtalk-dual-directory-sync.md).
- Open **数据管理**, then **基础档案**, then **教师** (`/data/teachers`), and click **新建教师** or a row's **编辑** button.
- Admins (`assignment:manage`) reach `/data/assignments` via **数据管理**, then **排课输入** → **任课表** (`/data/teaching-matrix`), then **列表视图** (`data-testid="matrix-list-view"`) to verify teacher options show `姓名 (学科)`; the **授课任务** tab under **排课输入** renders only for `assignment:view:own`-only users.

## Driving it with control-paiban

Preconditions:

- `node .agents/skills/verify-paiban/scripts/control-paiban.mjs doctor` exits `0`.
- Logged in as `admin` with password `admin123` (`super_admin`, holding `integration:manage` and `audit:view:account`), with optional teacher records seeded via `POST /api/teachers`.

- **Check per-card settings saves & AI tab split.** Open `/settings/general`, verify `school-save`, `pipeline-layout-save`, `policy-save`, and `dingtalk-save` exist while `ai-save`, `#tour-reopen`, `#wizard-reenter`, and a 保存设置 button do not. Change 最多变动几节课, click 保存调代与通知策略 (`PUT /api/settings`), reload, and confirm the value persists in `GET /api/settings`. Navigate to `/ai` and confirm redirect to `/settings/ai` with `ai-save` and `AI 供应商`. Run `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/settings-policy.spec.ts` and `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/scheduling-pipeline.spec.ts` (for `PipelineLayoutCard`).
- **Run DingTalk, notification log, and account audit specs.** Execute:
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/dingtalk-connection.spec.ts`
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/dingtalk-roles.spec.ts`
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/notification-delivery-logs.spec.ts`
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/account-audit.spec.ts`
- **Check teacher disclosure, position/staff type, status column, and option labels.** On `/data/teachers`, click 新建教师 and confirm 姓名, 工号, 任教学科, 职位, 人员类型, 联系电话, and 状态 are visible while `teacher-more-toggle` has `aria-expanded="false"` and 电子邮箱, `teacher-dingtalk-userid`, and `teacher-placeholder-switch` stay unmounted. Switch `teacher-staff-type` to 行政人员, save, confirm the row shows the 行政 tag, and confirm `GET /api/teachers/options` no longer contains that teacher. Expand `teacher-more-toggle`, enter 姓名, 任教学科, and 电子邮箱, save, reopen 编辑 to confirm `aria-expanded="true"`, verify `.status-tag` stays one line and `tagBox.right <= actionCell.left` at `1440×900`, seed/edit a `placeholder: true` teacher to confirm the `占位` badge and toggling `teacher-placeholder-switch` off clears it via `PUT /api/teachers/{id}`, verify `GET /api/teachers/options` returns `{ id, name, subject, placeholder }` without `phone` or `email`, and verify `/data/assignments` dropdowns show `姓名 (学科)`.
- **Inspect proof artifacts.** Capture full-page screenshots after each state and inspect `console-and-network.json` for console errors or failed `/api/` calls. Run the teacher disclosure and option-label checks ad hoc against a `launch` instance because no built-in `drive` journey covers them yet.

## Gotchas

- Saving one settings card leaves unsaved changes in other cards unsaved because there is no page-level 保存设置 button.
- `#dingtalk-integration` and `dingtalk-probe` stay hidden for academic `admin` users without `integration:manage`, and `/api/integrations/dingtalk/**` returns HTTP `403`.
- 保存钉钉配置 persists `integration.dingtalk.event-token` in a second `PUT /api/settings` request. AgentId, CorpId, and 事件令牌 stay unmounted until 启用集成 is turned on, while the connection probe stays visible inside `#dingtalk-integration`.
- 预演同步 enables from local toggle state before saving the enabled flag, and 外部访问地址 is inside a collapsed `el-collapse`.
- Core teacher dialog fields have no `data-testid` of their own: the hooks inside the dialog are `data-testid="teacher-more-toggle"`, `data-testid="teacher-dingtalk-userid"`, and conditional `data-testid="teacher-placeholder-switch"` (only mounted when editing a placeholder teacher). Select the five core fields by label or placeholder, noting that 状态 is a switch beside four text inputs.
- Only `super_admin` (`integration:manage`) can edit or clear `teacher-dingtalk-userid`. Academic admins see it disabled and omit `dingtalkUserId` from `PUT /api/teachers/{id}`, while `FoundationService` rejects unauthorized edits.
- **Narrow viewport table overflow.** `TeachersView.vue` sums to `1092px` min-width across columns and fits at `1440×900` (`scrollWidth === 1122`), while viewports narrower than `1280px` trigger horizontal scrolling where the `fixed="right"` **操作** column overlaps **状态** until scrolled right. Measure bounding-box overlap at `1440×900` instead of `.status-tag` height alone.
- Logo upload posts to `/api/settings/logo` independently of 保存学校信息. `settings-policy.spec.ts` updates a global setting and restores it in `finally`.
