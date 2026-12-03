# Scheduling and publish

Auto-scheduling runs a Timefold solver job for the active semester (applying baseline course spread and daily class load balance when no explicit spread rule is paused), warns on missing prerequisites and partial-grade scopes, checks publish readiness, publishes a read-only baseline timetable with class, teacher, and school views (including fixed activity block overlays from `GET /api/timetable/activity-blocks`) plus PDF/Excel export, and allows withdrawing an active baseline back into an editable draft.

## Sub-features

- `auto-current-semester` marks the first non-deleted semester as current on creation without replacing an existing non-deleted current semester (`SemesterService.create`).
- `solve-run` displays `prerequisite-hint` when assignments or periods are missing while leaving the button enabled (submit returns `job-submit-error`), disables **开始排课** when `isJobRunning || partialScopeBlocked` (hiding it without `scheduling:run`; `partial-scope-warning` offers **全选全部年级**), and starts a Timefold job.
- `solve-status-diagnostics` polls `ActiveJobCard`. Clean completion collapses to one green line showing `已完成`, **展开详情**, and **打开草稿**; running, conflicted, or failed jobs stay expanded, show `已完成，但存在冲突暂不可发布` in `active-job-status` and `本次排课仍有 <N> 处排课冲突，暂不可发布` or `本次排课存在阻塞项，暂不可发布` in `data-testid="job-conflict-warning"` when blockers remain, show expandable `JobDiagnostics` rows (`toggle-diagnostic-<teacherId>` when messages or classes exist), show `metrics-hard-conflicts` when hard conflicts exist, and offer **连带重排这些年级** (`rerun-diagnosed-grades`).
- `draft-readiness` opens `/workbench/drafts/:id` via **打开草稿** (`ActiveJobCard`), **打开编辑器** (drafts table), or **查看草稿** (history table), showing non-conflict blockers in `publish-blockers` and hard conflicts in `publish-blocker[data-code="HARD_CONFLICTS"]` inside the stats strip; fixed-activity blocks come from `blockedSlots` mapped in `useDraftEditor` and render as `.no-class--activity` cells in `DraftGrid`.
- `workbench-history` collapses **排课历史** below the drafts table by default and expands it only when the semester has no drafts and the latest job failed or was cancelled.
- `publish-baseline` writes the validated draft into the read-only `timetable_entry` baseline.
- `timetable-views` displays the published timetable across class, teacher, and virtualized school views on `/workbench/timetable`, fetches `GET /api/timetable/activity-blocks` to render fixed activity blocks (`data-testid="timetable-activity-block"` and `.activity-conflict` `占位冲突：<label>`, formatted cleanly in school view via `formatSchoolCellText`), skips `/api/classes` when no current semester exists, places the **导出** dropdown in the page title row, restores `mode`, `id`, `date`, and `view` from `route.query` via `resolveTimetableFilters`, and writes filter changes back with `router.replace` (omitting `id` in `school` mode). With `view=latest` the `date` filter selects its Monday-to-Sunday week and every day of that week shows its effective substitution; `view=baseline` and dates before the semester start ignore substitutions.
- `export-pdf-and-excel` downloads an A4 landscape PDF (`%PDF-`) from the UI **导出** dropdown (`导出 PDF`) and exposes `GET /api/timetable/{scope}/{id}/export/pdf|excel` for class and teacher plus `GET /api/timetable/school/export/pdf|excel` (no `{id}`) for the school view, rendering gray activity cells (and `（占位冲突：<label>）` suffixes without merging across consecutive lessons).
- `withdraw-publish` withdraws an active baseline via **撤回为草稿** (`withdraw-draft`) back to `DRAFT` status without deleting substitution rows.

## How to reach it

- Open `/` (`排课流程` visual pipeline Stage 3/4) or click **课表工作台** under **排课主流程** in the left navigation bar (`/workbench`). Pipeline managers see `data-testid="pipeline-context-bar"` above `/workbench*`; users with a linked teacher profile, `timetable:view:own`, and no draft-management permission see only the **课表** tab and land directly on `/workbench/timetable` after login, while other read-only users land on `/`.
- Choose grade scope, optional 草稿名称, and 最大求解时长, then click **开始排课** at the bottom right.
- Open a generated draft via **打开草稿** on `ActiveJobCard`, **打开编辑器** in the drafts table, or **查看草稿** inside the expanded **排课历史** section (`/workbench/drafts/:id`), then click **发布课表** or **撤回为草稿**.
- Open the **课表** tab (`/workbench/timetable`) for class, teacher, and school views, and click **导出** → **导出 PDF** in the title row for PDF downloads (or call `/export/excel` directly).

## Driving it with control-paiban

Preconditions:

- `node .agents/skills/verify-paiban/scripts/control-paiban.mjs doctor` exits `0`.
- A solvable current semester with periods, grade, class, teachers, courses, and assignments exists (`drive scheduling-and-publish` seeds this).

- **Run the main flow.** Execute `node .agents/skills/verify-paiban/scripts/control-paiban.mjs drive scheduling-and-publish`. The command logs in at `/login`, clicks **开始排课** on `/workbench`, opens the draft, publishes it, checks class and school views on `/workbench/timetable`, downloads the PDF export, and withdraws the baseline back to `DRAFT`.
- **Check solve completion and the collapsed card.** `02-solve-completed.png` captures `/workbench` showing the one-line green summary with **展开详情** and **打开草稿**. No draft grid appears on this screen.
- **Check draft readiness.** `03-draft-ready.png` shows the draft page with `.lesson` cards and an enabled **发布课表** button. The zero-conflict proof comes from `GET /api/timetable-drafts/{draftId}/validation`, and `drive` waits for the first `.lesson` rather than counting all six.
- **Check publish, views, and PDF export.** The `课表已发布` toast appears before `04-draft-published.png`, `05-timetable-class-view.png` shows six lessons in the class grid, and `06-timetable-school-view.png` shows the virtualized 全校 table after clicking 全校.
- **Verify API state and PDF header.** `drive` checks `GET /api/timetable/publish-info` (`published: true, status: "ACTIVE"`), `GET /api/timetable/class/{classId}?view=baseline` (six entries), and `GET /api/timetable/class/{classId}/export/pdf?view=baseline` (HTTP `200` starting with `%PDF-`), then records `validationHardConflicts`, `renderedLessons`, `baselineEntryCount`, `pdfExportBytes`, and `statusAfterWithdraw` under `verifiedFacts` in `proof.json`.
- **Verify publish withdrawal.** In `07-after-withdraw.png`, clicking `data-testid="withdraw-draft"` and confirming **撤回为草稿** restores the **发布课表** button, and `GET /api/timetable-drafts/{draftId}` returns `status: "DRAFT"`.
- **Check collapsed history manually.** Because `drive` leaves **排课历史** collapsed, open `/workbench`, expand **排课历史**, and confirm the completed job appears with **查看草稿**.
- **Run extended Playwright specs.** Execute `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/scheduling.spec.ts`, `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/withdraw.spec.ts`, `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/schedule-by-grade.spec.ts`, `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/fixed-activity-block.spec.ts`, and `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/scheduling-pipeline.spec.ts` to test hard-conflict publish blocking, future-substitution withdrawal warnings, grade-scoped scheduling, fixed-activity blocks on 3-view timetables, and pipeline-to-workbench navigation.
- **Check activity blocks & Excel export via API.** With an admin Bearer token, query `GET /api/timetable/activity-blocks` and `GET /api/timetable/class/{classId}/export/excel?view=baseline` (`.xlsx` binary).

## Gotchas

- The solver executor uses one thread (`AsyncConfig`). Never submit two solve jobs concurrently against one instance.
- Publishing rebuilds `timetable_entry` IDs. Never reuse `DraftLesson` IDs when querying published entries or creating substitutions.
- Classrooms (`room`) were removed in `V55`, so lesson cards must not display a `· 固定教室` tail.
- A `课表已发布` toast alone does not prove publication. Also verify `/workbench/timetable` and `/api/timetable/publish-info`.
- `publish-blockers` lists non-conflict blockers only. Hard conflicts render in `publish-blocker[data-code="HARD_CONFLICTS"]` inside the stats strip, so query `GET /api/timetable-drafts/{id}/validation` to prove publishability.
- A clean solve collapses `ActiveJobCard` to one line. Click **展开详情** before querying `metrics-hard-conflicts` or `JobDiagnostics`.
- **排课历史** starts collapsed. Expand it before querying **查看草稿** or per-job **取消**.
- **导出** is in the timetable title row rather than the filter bar.
- `drive scheduling-and-publish` does not cover `partial-scope-warning`, `job-conflict-warning`, `JobDiagnostics`, `job-submit-error`, the post-withdraw empty `/workbench/timetable` banner, URL query sync (`mode`, `id`, `date`, `view`), or role/option fallbacks. Verify those with `SchedulingView.spec.ts`, `ActiveJobCard.spec.ts`, `GradeScopePicker.spec.ts`, `JobDiagnostics.spec.ts`, `TimetableView.spec.ts`, or a browser run. On initial mount, invalid `route.query` parameters stay in the URL bar until the user changes a filter.
