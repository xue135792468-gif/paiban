# Scheduling pipeline control center

The home view (`/`) adapts by role: users holding any of the 8 `PIPELINE_MANAGER_PERMISSIONS` (`semester:manage`, `foundation:manage`, `assignment:manage`, `constraint:manage`, `scheduling:run`, `scheduling:view`, `timetable:edit`, `timetable:publish`, checked by `canAccessSchedulingPipeline`) see `SchedulingPipelineView.vue` powered by `GET /api/onboarding/pipeline` and `GET /api/settings/public` (which returns `pipelineLayout`, mapped from `app_setting` key `ui.pipeline.layout` used by `GET/PUT /api/settings`). Regular teachers see `TeacherHomeView.vue` (`课表查看`, plus `我的调代` when `substitution:submit` is granted) with zero calls to `/api/onboarding/pipeline`. On non-home routes, `PipelineContextBar.vue` renders at the top of `<el-main>` (scrolling with the main content, not CSS sticky/fixed) for managers to return directly to `/` or focus any stage (`/?stage=<key>`).

## Sub-features

- `pipeline-flowchart-default` renders `PipelineFlowchart.vue` (`ui.pipeline.layout = "flowchart"`, Scheme B) by default on `/`: Stage 1 (`初始数据准备`, expanded into `semester-schedule`, `org-teachers`, and `courses-matrix` sub-nodes) → Stage 2 (`排课规则设置`) → Stage 3 (`自动排课`) → Stage 4 (`手动微调与发布`). No layout toggle button appears on the home canvas.
- `pipeline-stepper-layout` renders `PipelineStepper.vue` (`ui.pipeline.layout = "stepper"`, Scheme A) when switched in `/settings/general` (`PipelineLayoutCard.vue`), sharing the exact same stage statuses and `PipelineDiagnosticsPanel.vue`.
- `readiness-diagnostics` scans live DB state via `GET /api/onboarding/pipeline`: missing semester/periods/grades/classes/teachers/courses/assignments (`ERROR`), `CLASS_CAPACITY_EXCEEDED` deducting effective `CLASS_UNAVAILABLE` slots (`ERROR` with deep link to `/data/teaching-matrix?semesterId=&gradeId=&classId=`), `PLACEHOLDER_TEACHER_ASSIGNED` (`WARNING` with deep link `?highlightTeacherId=`), `CLASS_WITHOUT_ASSIGNMENTS` (`WARNING`), and hard `COURSE_FIXED_SLOT` conflicts / `CLASS_UNAVAILABLE` overlaps (`RULE_FIXED_SLOT_CONFLICT`, `RULE_FIXED_SLOT_UNAVAILABLE_CONFLICT` → `/rules`). Any Stage 1/2 `ERROR` sets Stage 3 to `BLOCKED` with its primary button disabled.
- `pipeline-context-bar` renders `◀ 返回排课流程` and 4 stage status pills on non-home pages for pipeline managers, auto-refreshing `/` on return.
- `navigation-subtraction` organizes the sidebar into two groups (`排课主流程` and `数据与系统`), moves AI configuration under `/settings/ai` (`/ai` redirects to `/settings/ai`), removes `/onboarding` (redirects to `/`) and the auto-popup tour, keeps `任课表` as the sole `排课输入` tab for `assignment:manage` (with a **列表视图** button to `/data/assignments`), and moves `导入配方` under `DataImportView`'s **管理导入配方** button.

## How to reach it

- Log in as an administrator (`admin` / `admin123`) to land directly on `/` (`排课流程`). Regular teachers linked to a `teacherId` with `timetable:view:own` (and without draft-management permissions) land on `/workbench/timetable` after login via `useLoginLanding.ts` and reach `TeacherHomeView` by navigating to `/` (for example clicking sidebar **排课流程**).
- Switch layout style under **设置** (`/settings/general`, `排课流程展示样式` card: `flowchart` / `stepper`).
- Click any diagnostic action button or node to open the full-width editor with `PipelineContextBar` at the top of `<el-main>`. When DingTalk is enabled and the organization stage is missing data, the organization sub-node in the flowchart layout exposes 前往钉钉同步 (`pipeline-dingtalk-sync-org-teachers`), and the selected stage's diagnostic row exposes the same action (`diagnostic-dingtalk-sync`) in both layouts; see [DingTalk dual-directory sync](./dingtalk-dual-directory-sync.md).

## Driving it with control-paiban

Preconditions:

- `node .agents/skills/verify-paiban/scripts/control-paiban.mjs doctor` exits `0`.
- `e2e/scheduling-pipeline.spec.ts`, `e2e/00-onboarding.spec.ts`, and `e2e/tour.spec.ts` cover empty-DB startup, capacity blocker -> teaching matrix fix -> return bar auto-green, A/B layout switching in Settings, regular teacher home isolation, and absence of auto-popup onboarding tours.

- **Run pipeline and tour E2E specs.** Execute:
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/00-onboarding.spec.ts`
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/scheduling-pipeline.spec.ts`
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/tour.spec.ts`
- **Verify teacher home isolation.** Log in as a `teacher` user linked to a `teacherId`, navigate to `/` via sidebar **排课流程**, and verify `/` renders `TeacherHomeView` with no `[data-testid="pipeline-flowchart"]`, no `[data-testid="pipeline-context-bar"]`, `我的调代` gated by `substitution:submit`, and zero HTTP `403` calls to `/api/onboarding/pipeline`.

## Gotchas

- `ui.pipeline.layout` (exposed on `GET /api/settings/public` as `pipelineLayout`) is a global school setting stored in `app_setting`. Any verification run that switches it to `stepper` must restore it to `flowchart` in cleanup so subsequent runs see Scheme B by default.
- Never mount a layout toggle button on `/` itself; layout selection belongs exclusively to `/settings/general`.
- Legacy `frontend/src/onboarding/tour.ts` and `paiban.tour.*` localStorage keys remain in the repo but are never imported or triggered at runtime; `e2e/tour.spec.ts` asserts zero `.driver-popover` overlays appear on fresh storage.
