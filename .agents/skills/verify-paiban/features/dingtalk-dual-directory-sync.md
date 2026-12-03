# DingTalk dual-directory sync and preview

The DingTalk integration card at **设置 → 钉钉集成** previews and confirms two directories: the internal staff directory (with an explicit match basis and per-user suspected-name decisions) and the home-school directory (grades, classes, student counts, and homeroom teachers). The E2E journey also probes the work-notification channel and checks the synced organization on the home pipeline and under 数据管理 → 行政班.

## Sub-features

- `dingtalk-internal-preview-match-basis` classifies every remote staff user as 新增 / 补齐 / 疑似同名 / 跳过; a MERGE row matched by key shows `dingtalk-match-basis` with 匹配钉钉 UserID, 匹配工号, or 匹配手机号. A name-only match never merges automatically.
- `dingtalk-single-candidate-merge-boundary` renders 全部合并同名教师 (`dingtalk-merge-all`) only when at least one suspected row has exactly one candidate; it merges those single-candidate rows but leaves every multi-candidate row on 本次跳过 and shows 多候选同名需逐条选择.
- `dingtalk-department-id-exclusion` groups users by department id and name, excludes a whole department through `excludedDepartmentIds` (not just the display name), keeps a user who also belongs to another included department, and automatically skips negative-id special departments such as `-7` 家校通讯录 (`DingDepartment.isSpecial()`), listing them under 已跳过特殊部门 without querying their users.
- `dingtalk-work-notification-probe` sends one work notification to the signed-in administrator's own bound DingTalk user (`dingtalk-test-notification`), returning `{success, message}` and showing 测试工作通知已发送至 in a toast; unbound or disabled configurations return actionable 400 messages instead.
- `dingtalk-home-school-preview` reads 学段 → 年级 → 班级 through the home-school API, shows the selected target semester (`home-school-semester`), and classifies each class as 新增 / 更新 / 无变化 / 跳过 without writing local data.
- `dingtalk-home-school-confirm` posts the target `semesterId` plus the checked class dept ids to `home-school/sync/confirm`, idempotently creates or updates `Grade` / `AdminClass` (including `studentCount`, `headTeacherId`, `dingtalkDeptId`, backed by the V69 `dingtalk_dept_id` columns and per-semester unique indexes), and reports 同步完成 in `home-school-result`.
- `dingtalk-home-school-student-count-and-head-teacher` renders the roster's student count and the locally matched homeroom teacher name per class row; a missing local teacher shows the yellow `home-school-head-teacher-warning` 班主任尚未导入本地教师库 and confirms with an empty homeroom slot.
- `dingtalk-home-school-never-delete` only processes checked classes and their grades; local grades or classes absent from the remote directory are never deleted, and ungraded remote classes stay unimportable.
- `pipeline-dingtalk-sync-entry` adds 前往钉钉同步 (`pipeline-dingtalk-sync-org-teachers` / `diagnostic-dingtalk-sync`) to the organization sub-node in the flowchart layout or to the selected stage's diagnostic row in the stepper layout, only when DingTalk is enabled and the organization stage is missing data; the entry routes to `/settings/general#dingtalk-integration`.

## How to reach it

- Log in as `admin` / `admin123`, land on `/` (`pipeline-flowchart`), then click **设置** in the left navigation (`layout-menu`) to open `/settings/general`. The card is `#dingtalk-integration` and requires `integration:manage`.
- Inside the card: **预演同步** (`dingtalk-preview`), **发送测试通知** (`dingtalk-test-notification`), **预演家校通讯录** (`dingtalk-home-school-preview`), and the internal preview mounted as `.org-sync-preview` with `dingtalk-merge-all`, `dingtalk-deactivate-checkbox-{accountId}`, and `dingtalk-confirm`.
- The home-school dialog is `home-school-dialog`; its semester select is `home-school-semester`, its class checkboxes are `home-school-class-{classDeptId}`, its warning tag is `home-school-head-teacher-warning`, its confirm button is `home-school-confirm`, and its success alert is `home-school-result`.
- Open **数据管理** in the left navigation, then the **行政班** tab under 基础档案 (`/data/classes`), to inspect grade, class name, homeroom teacher, and student count rows.
- Return to **排课流程** (`/`) and inspect `pipeline-subnode-org-teachers` in the default flowchart layout; in the stepper layout the same action appears in the selected stage's diagnostic row instead. The DingTalk shortcut only exists while `GET /api/onboarding/pipeline` reports DingTalk enabled and the organization stage in `ERROR`.

## Driving it with control-paiban

Preconditions:

- The isolated instance passes `doctor` (exit code `0`) and runs with the `e2e` profile, whose `paiban.integration.dingtalk.fake=true` registers `FakeDingTalkClient`; `application-e2e.yml` additionally sets `paiban.integration.dingtalk.e2e-seed=true`, which registers the seed controller.
- Test-seed endpoints exist only in the `e2e` profile (fake + e2e-seed) and require `integration:manage`: `POST /api/e2e/dingtalk/reset` restores the two-teacher baseline; `POST /api/e2e/dingtalk/clear-users` empties both the staff directory and the home-school tree/rosters while keeping the root department; `POST /api/e2e/dingtalk/users` accepts `{departmentId?, userId, name, mobile?, jobNumber?}` (root department `1` by default); `POST /api/e2e/dingtalk/home-school` accepts `{departments:[{deptId,name,deptType,parentDeptId?}], rosters:[{classDeptId,studentCount,headTeacherUserIds}]}` and replaces only the home-school tree, keeping the staff directory.
- The spec seeds unique-suffix local teachers and fake users, always creates a dedicated semester, and never changes the global current semester; it selects the target explicitly in the home-school dialog, `/data/classes`, and the pipeline selector. Do not reuse its suffixes or rely on leftover fake directory state.
- Run the journey with `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/dingtalk-dual-directory-sync.spec.ts`.

- **Internal preview and merge boundary.** After 预演同步 returns `200`, assert the 匹配依据老师 row shows `dingtalk-match-basis` 匹配工号, the 多候选同名 row stays 本次跳过 before and after **全部合并同名教师**, the 单候选同名 row switches to 合并到同名教师, and 多候选同名需逐条选择 is visible. Uncheck every `dingtalk-deactivate-checkbox-{accountId}` from the response's `deactivations`, confirm `将停用 0`, then click `dingtalk-confirm` and wait for `/api/integrations/dingtalk/sync/confirm` `200`; `.sync-result` must appear and the preview must unmount.
- **Work notification probe.** Click `dingtalk-test-notification`, wait for `/api/integrations/dingtalk/test-notification` `200`, read `success: true`, and check the toast 测试工作通知已发送至 once (toast text is auxiliary; the API result is authoritative).
- **Home-school preview and confirm.** Seed the fake tree, open `home-school-dialog`, switch `home-school-semester` to the dedicated target semester (wait for the second preview response), assert class 1 shows `41` and the local homeroom teacher, class 2 shows `38` plus `home-school-head-teacher-warning`, click `home-school-confirm`, wait for `/home-school/sync/confirm` `200`, and assert `home-school-result` contains 同步完成.
- **Verify persisted organization.** On `/data/classes`, filter rows by class name: class 1 contains `41` and the homeroom teacher name, class 2 contains `38` and `—` in the 班主任 column. On `/`, assert `pipeline-subnode-org-teachers` contains the target semester's grade and class counts (`1 年级` / `2 班` in a freshly created semester).
- **Inspect proof artifacts.** Capture screenshots of the preview rows, the confirmed home-school dialog, and the `/data/classes` rows; confirm `browserErrors` is empty and no production endpoint was touched.

## Gotchas

- The seed controller is annotated `@ConditionalOnProperty(fake=true, e2e-seed=true)`, so it is absent from production and from ordinary `test`-profile contexts; never describe this fake-backed journey as a live DingTalk tenant test.
- Real home-school API contract, which the fake client does not enforce: `/topapi/edu/dept/list` caps `page_size` at 30 and omits `super_id` for the root (passing 0 returns errcode 200003); items come back under `result.details`. `/topapi/edu/user/list` requires `class_id` and `role` (student/teacher), caps `page_size` at 30, returns `result.details`, and marks the head teacher with `is_adviser="1"`. `HttpDingTalkClientTest` pins these requests; a real tenant is still the only proof they work end to end.
- The shared Playwright database can contain 将停用 candidates from earlier specs. Always read `deactivations` from the preview response and uncheck every checkbox; otherwise confirming opens the extra warning dialog.
- The spec calls `clear-users` before seeding so it never imports the fake default 张三/李四; `finally` calls `reset`, restoring them for `dingtalk-sync.spec`. Do not let this journey import those two.
- `dingtalk-merge-all` only affects suspected rows with exactly one local candidate. Multi-candidate rows intentionally stay 本次跳过, and the server also rejects a MERGE decision whose `teacherId` is not one of that user's same-name candidates.
- The spec always creates its own target semester and selects it in each page, so other specs' grades/classes and their `set-current` calls cannot pollute the `1 年级 · 2 班` pipeline summary. It never mutates the global current semester.
- The home-school dialog selects the current semester on open; the spec then switches it to its dedicated semester. When driving manually with no current semester, the dialog falls back to the first semester in the list; with no semesters it warns and does not preview.
- Missing homeroom teachers are warnings, not failures: the class still imports with an empty `headTeacherId`, and the local class list shows `—`.
- The home-school seed call replaces the home-school tree but preserves the staff directory; `clear-users` empties both the staff directory and the home-school tree, and `reset` restores both defaults. Do not assume a previous spec's fake users are still present.
