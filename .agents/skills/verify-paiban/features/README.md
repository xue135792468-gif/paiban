# Paiban verification map

This directory documents how to verify user-facing behavior in Paiban (排课系统). Read this index before running checks, then follow the matching feature file.

## Baseline preconditions

- Launch an isolated Paiban instance with `node .agents/skills/verify-paiban/scripts/control-paiban.mjs launch`.
- Use the isolated ports assigned by `launch` (defaults start at `28180` and `25273`), and never drive ports `8080` or `5173` unless asked.
- Run `node .agents/skills/verify-paiban/scripts/control-paiban.mjs doctor` and require `HEALTHY` (exit code `0`) before driving any feature.
- Confirm `git_revision` and `backend_build_fresh` pass in `doctor` so you never test a stale JAR.
- Log in at `/login` with bootstrap credentials `admin` and `admin123` (`super_admin` role) unless a feature tests the `admin` or `teacher` role.
- Never drive an instance that `control-paiban.mjs` did not start.
- `control-paiban.mjs` resolves the repo root from `--repo-root <path>`, then `PAIBAN_REPO_ROOT`, then `git rev-parse --show-toplevel` from `cwd`, and finally its own repo root. Run it from inside any git worktree or pass `--repo-root <worktree>` instead of copying `.agents/`.
- When updating this feature map after a branch change, run `git diff --name-only <base>...HEAD` first and inspect only the feature files whose modules changed.

## Driving conventions

- Start each feature journey in a fresh semester created through `/api/semesters`, `/api/grades`, `/api/classes`, `/api/teachers`, `/api/courses`, and `/api/assignments` with a unique suffix so journeys on one instance do not collide.
- Select elements by `getByRole`, `getByPlaceholder`, visible labels, or `data-testid` attributes instead of DOM paths or pixel coordinates.
- Run commands in each feature file verbatim.
- No auto-popup `driver.js` onboarding tour runs on login (`onboarding/tour.ts` is inactive at runtime; `paiban.tour.seen` and `paiban.tour.advanced` in `localStorage` remain harmless legacy keys).
- Run `node .agents/skills/verify-paiban/scripts/control-paiban.mjs cleanup` after every run, including failed runs. Cleanup stops test processes and deletes temp scratch files while preserving `test-results/verify-paiban/<runId>/`.

## Proof and skip reporting

- Save screenshots of both the action and the resulting state, not only a toast or final screen.
- Store full-page screenshots (`*.png`), ARIA snapshots (`*.aria.txt`), `console-and-network.json`, and `proof.json` in `test-results/verify-paiban/<runId>/<feature>/`.
- Pair each state-changing UI test with an independent read-only check, such as a full page reload, a second page such as `/workbench/timetable`, or an independent `GET` API or binary response check.
- Record `feature`, `runId`, `gitHead`, and `entryPoints` in `proof.json`.
- If a precondition is missing or a step fails, report the command run and the unmet precondition, then document the trap under `Gotchas`. Never weaken assertions to make a run pass.
- Never report a stubbed or manual path, such as fake DingTalk or missing AI credentials, as a live integration test.

## Feature entry contract

Each feature file opens with an H1 title and one paragraph describing the user-facing behavior, followed by four H2 sections in this order:

1. `Sub-features`. Short IDs with one line per user-facing behavior.
2. `How to reach it`. Navigation items, routes, and buttons that open the feature.
3. `Driving it with control-paiban`. Starts with `Preconditions:` and pairs each user action with an exact command or selector and its expected result.
4. `Gotchas`. Traps that can break or invalidate a verification run.

## Features

- [Scheduling pipeline control center](./scheduling-pipeline.md) covers the home visual pipeline (`flowchart` default B and Settings-switched `stepper` A), live readiness diagnostics (`GET /api/onboarding/pipeline`), the top-of-`<el-main>` `PipelineContextBar` return strip, the 4 navigation subtractions, and `TeacherHomeView`.
- [Scheduling and publish](./scheduling-and-publish.md) covers auto-scheduling, draft readiness, publishing the baseline timetable, class/teacher/school views, fixed activity block overlays, PDF/Excel exports, and withdrawing a published baseline.
- [Draft editing and locks](./draft-editing-and-locks.md) covers drag-and-drop moves and swaps, fixed-activity and `COURSE_FIXED_SLOT` guards, cycle-plan resolution, undo, single and batch lesson locks, and lock warnings.
- [Rules and groups](./rules-and-groups.md) covers the sentence-builder rule editor (including `COURSE_FIXED_SLOT` 固定排课, fixed-activity `rule-activity-label`, `rule-course-scope` grade/class narrowing, and the teacher rest rules `TEACHER_FREE_HALF_DAYS` / `TEACHER_FREE_FULL_DAYS` / `TEACHER_HALF_DAY_CONSECUTIVE`), pinned system baselines, multi-day rules, teacher/course/time groups, AI 4-category diagnostics and inline completion (`/resolve`), save concurrency, and recycle-bin deletion.
- [Substitution workbench](./substitution-workbench.md) covers the three-step admin substitution wizard for cover and same-class swap cycles, future-date rules, cross-subject warnings, self-service approval tabs, and date-overlaid timetables.
- [Manual import and recipes](./manual-import-and-recipes.md) covers the unified import entry (manual mapping by default, AI mode as a switch), upload validation, preview stats, draft commits, reusable recipes, and automatic recipe matching.
- [Teaching matrix and course hours](./teaching-matrix.md) covers the grade-by-course assignment matrix, inline cell editing and undo, dual-sheet `.xlsx` template/export/import (`各科课时统计` + `各班级教师任课表`) with per-course `weeklyHours`, placeholder teacher detection/resolution/batch replacement, deep-link highlights, **列表视图** / **返回任课表**, and automatic homeroom teacher rule-group sync.
- [Settings centre and teacher profile dialog](./settings-and-teacher-profiles.md) covers per-card settings saves (`/settings/general`, `/settings/ai` with `/ai` redirect, `PipelineLayoutCard` for `ui.pipeline.layout`), DingTalk/notification/audit permission gates, folded settings, the teacher `占位` badge, conditional `teacher-placeholder-switch`, **更多信息** section, status tag layout, and `/api/teachers/options` subject labels.
- [DingTalk dual-directory sync](./dingtalk-dual-directory-sync.md) covers the internal staff preview (match basis, single-candidate batch merge boundary, department-id exclusion), the work-notification probe, home-school preview/confirm (target semester, student count, homeroom teacher, missing-teacher warning, never deleting local classes), and the pipeline DingTalk shortcut.
