# Teaching matrix and course hours

The teaching matrix (`/data/teaching-matrix`) shows a grade-by-course grid of homeroom teachers and course assignments for the semester picked in its 学期 selector (the current semester by default), supporting inline cell creation, editing, and deletion with undo, dual-sheet `.xlsx` template and export downloads (`各科课时统计` + `各班级教师任课表`, while remaining 100% backward-compatible with single-sheet imports), two-phase Excel import with suspected placeholder teacher detection (`PlaceholderResolutionPanel`) and optional course-default saving (`同步保存为课程默认周课时`, `V64`), batch placeholder replacement (`ReplacePlaceholderDialog` → `POST /api/teaching-matrix/replace-placeholder`, `V68`), deep-link highlighting (`?semesterId=&gradeId=&classId=&highlightTeacherId=`), a **列表视图** button to `/data/assignments`, and automatic `班主任` and `<gradeName>班主任` rule-group synchronization (`V65`).

## Sub-features

- `course-weekly-hours` adds an optional `weeklyHours` (`1` to `20`, `V64`) column and form field on `/data/courses` (`CoursesView.vue`), displayed as `默认 N 节`, or `默认 —` when unset, in each matrix column header.
- `matrix-inline-edit` opens `TeachingMatrixCellDialog` from any cell (`<className> · <courseName> · <teacherName|添加任课教师>`) to assign or change a teacher and weekly lessons, or trigger `DeleteImpactDialog` deletion with an inline **撤销** banner (`restoreDeletion`).
- `matrix-excel-roundtrip` downloads a standard dual-sheet template (`任课表导入模板.xlsx`) or populated `.xlsx` (`任课表.xlsx`) and runs two-phase Excel import (**预演** or **更新预演**, followed by **确认导入**) inside `TeachingMatrixImportDialog`, supporting both dual-sheet workbooks (skipping merged title rows and summary rows/columns) and legacy single-sheet workbooks.
- `placeholder-teacher-resolution` (`V68`) detects suspected placeholder names (such as `信息技术` for `信息科技` or `待定`/`外聘`) during import preview, drives resolution inside `PlaceholderResolutionPanel` (`data-testid="placeholder-item-<rawName>"` and `data-testid="placeholder-select-<rawName>"`), gates commit until each item is resolved to an existing/new real teacher or explicitly confirmed as `KEEP_AS_PLACEHOLDER`, marks placeholder cells with a yellow `占位` tag, and offers **批量替换占位教师** (`ReplacePlaceholderDialog` with `data-testid="replace-target-teacher"`) in the grid banner.
- `homeroom-group-sync` updates `班主任` and `<gradeName>班主任` (`autoFilled: true`, `V65`) on `/rules` (`RuleGroupSection`) when homeroom teachers are saved or imported.

## How to reach it

- Open **数据管理** in the left navigation bar (`/data`), then select **任课表** under **排课输入** (`/data/teaching-matrix`, permission `assignment:manage`). Select a grade via `data-testid="matrix-grade-select"`, use `data-testid="matrix-list-view"` (**列表视图**) in the matrix toolbar to open `/data/assignments`, and use `data-testid="assignments-matrix-view"` (**返回任课表**, shown when active semesters exist) to return.
- Edit default course weekly hours under **数据管理**, then **基础档案**, then **课程** (`/data/courses`).

## Driving it with control-paiban

Preconditions:

- `node .agents/skills/verify-paiban/scripts/control-paiban.mjs doctor` exits `0`.
- Logged in as `admin` with password `admin123` (`assignment:manage` and `constraint:manage`).

- **Run full matrix E2E spec.** Execute `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/teaching-matrix.spec.ts`. The spec seeds an empty semester and grade, imports a `.xlsx` matrix on `/data/teaching-matrix`, fills `<courseName>本次周课时数` with `同步保存为课程默认周课时`, commits, deletes a cell via `delete-impact-delete` and restores it via **撤销**, exports `任课表.xlsx` and re-previews `不变`, verifies `班主任` and `<gradeName>班主任` on `/rules` (`rule-groups-toggle`), saves a rule using `<gradeName>班主任`, and confirms `/workbench` solves without violating it.
- **Run dual-sheet & placeholder E2E spec.** Execute `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/teaching-matrix-dual-sheet.spec.ts`. This seeds a dual-sheet `.xlsx` workbook, exercises inline replacement via `placeholder-item-*` / `placeholder-select-*`, switches grades with `matrix-grade-select`, verifies Path 2 (`KEEP_AS_PLACEHOLDER` → `占位` tag + banner), tests `?semesterId=&gradeId=&highlightTeacherId=` and `?classId=` deep-link highlights, and runs batch replacement via `replace-target-teacher`.
- **Inspect proof artifacts.** Confirm exit code `0` and zero errors. Both `e2e/teaching-matrix.spec.ts` and `e2e/teaching-matrix-dual-sheet.spec.ts` save screenshots via `testInfo.attach(...)` and `frontend/playwright.config.ts` uses the `list` reporter, so those attachments never reach `test-results/verify-paiban/<runId>/specs/`. Judge both specs by assertions and console.
- **Optional list-view roundtrip check.** As `admin`, open `/data/teaching-matrix` with an active semester, click `matrix-list-view` (**列表视图** → `/data/assignments`), and click `assignments-matrix-view` (**返回任课表** → `/data/teaching-matrix`).

## Gotchas

- An empty grade displays `这个年级还没有行政班` in the matrix panel instead of `EmptyStateGuide`, while **导入** stays enabled whenever a semester and grade are selected.
- **确认导入** stays disabled whenever courses lack `weeklyHours` (each empty `<courseName>本次周课时数` shows `待填写周课时数`) OR `suspectedPlaceholders` has unresolved or edited resolutions (including re-import of teachers already marked `placeholder: true`) until **更新预演** runs; the footer hint `请先处理疑似占位教师并点击「更新预演」后再确认导入` appears only for the placeholder case.
- **返回任课表** (`assignments-matrix-view`) on `/data/assignments` only renders when at least one active semester exists.
- The **任课表** link is inside the **排课输入** navigation group (`page.getByRole('navigation', { name: '排课输入' }).getByRole('link', { name: '任课表' })`), not in the top-level sidebar.
