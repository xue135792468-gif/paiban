# Draft editing and locks

Draft editing lets schedulers drag lessons to empty slots, swap lessons within a class, jump to hard conflicts and pick valid replacement slots, resolve teacher conflicts through same-class swap cycles with a read-only teacher preview, undo changes (with `Ctrl/Cmd+Z` and an unload prompt while undo history exists), and lock single or batched lessons against manual edits and continued optimization.

## Sub-features

- `editor-chrome` renders below `PipelineContextBar` (`data-testid="pipeline-context-bar"`, shown for pipeline managers) and keeps the draft toolbar on one row: 返回排课, draft name and status, the `draft.editing` info icon, 撤销 (plus 撤销（N） when N>0, `Ctrl/Cmd+Z`, and a `beforeunload` prompt while `canUndo` is true via `useUndoShortcut`), **更多** (`draft-more-menu`), and a single action button: **发布课表** (`success`) or **撤回为草稿** (`warning`). **更多** holds 继续优化, 比较草稿, 重命名, 刷新, and 删除草稿. `draft-status-summary` displays conflict status, 已排 x/y 节, 未排 N 节, 已锁定 N 节, and the 排课详情 (`draft-score-info`) popover.
- `drag-move-and-swap` moves a lesson to an empty slot or swaps two same-class lessons via drag-and-drop or **选择位置** (`DraftTargetDialog`), while intercepting drops onto `CLASS_UNAVAILABLE` fixed-activity slots (`.no-class.no-class--activity`, `aria-disabled="true"`, `.blocked-slot.invalid-target`) in `DraftGrid.onDrop` with zero API writes.
- `conflict-locator-and-picker` lets users click **逐条定位 →** (`blocker-action-HARD_CONFLICTS`, changing to `逐条定位（k/N）` after the first click) in `draft-status-summary` to switch to class view, scroll, and cycle `[data-highlighted="true"]` across conflicting lessons. Clicking a conflicting cell in **按行政班** view or read-only mode opens **冲突原因** (`conflict-ack` **知道了**, `conflict-relocate` **换到别的位置**). When a lesson occupies a fixed-activity slot, conflict text displays `占用了不上课时段（<activity>），可将课程移走`. `DraftTargetDialog` marks each period `.period-chip[data-status="..."]` as enabled (`available`, `swappable`「本班已占用」) or disabled (`current`, `teacher-busy`, `blocked` — including fixed-activity labels and `COURSE_FIXED_SLOT` 「课程固排」, `locked`, `unavailable`) without blocking periods occupied only by other classes.
- `teacher-view-drag` renders the source class grid (`.grid.drag-class-view`) during drags in teacher view and rejects cross-class drops, while clicking or pressing `Enter` or `Space` on a lesson in editable **按教师** view starts same-class swap mode (`swap-swappable`, `swap-blocked`).
- `cycle-plan-search` finds up to three same-class swap cycles (`cycle-plan-0`, `2` to `10` lessons based on exchange policy) when a direct swap would add any conflict, links teacher names (`cycle-plan-teacher-{index}-{teacherId}`) to `CyclePlanTeacherPreview` (`cycle-plan-teacher-preview` with **应用后预览** and **当前安排** via `cycle-plan-preview-mode`, `cycle-plan-preview-teachers`, and narrow-screen `cycle-plan-preview-back`), applies the cycle atomically, and undoes it in one click.
- `lesson-locks` toggles single locks (`lock-single`, `unlock-single`), multi-select batch locks (`toggle-selection`), and day or class scope locks (**按范围** `scope-menu` in **按行政班** view), persisting across reloads.
- `locked-guard` blocks dragging, swapping, relocating, or undoing across locked lessons (`请先解锁`, `先解锁后再...`, `需先解锁`, or `落点课节已锁定，不能换位`) with zero writes, while **更多** then **继续优化** (`optimization-entry`, inner `optimization-continue`, subtitle `继承锁定 N 节`) opens continued optimization and preserves locked lessons. The outer `optimization-entry` dropdown item disables when all lessons are locked; `optimization-all-locked` marks the inner label and shows `全部课节已锁定`.
- `optimization-restore` restores the optimization panel across a `?job=` page reload without submitting a second job, offering 打开新草稿, 与原稿比较, 取消任务, and 重新发起.

## How to reach it

- Open **课表工作台** (`/workbench`) and click **打开编辑器** on a draft row, or **打开草稿** on `ActiveJobCard` (or follow Stage 4 links on `/` pipeline diagnostics), to open `/workbench/drafts/:id`.
- Below `pipeline-context-bar`, the editor top bar contains 返回排课, draft name and status, 撤销（N）, **更多** (`draft-more-menu`), and **发布课表** or **撤回为草稿**. 比较草稿, 重命名, 刷新, and 删除草稿 appear only inside **更多**.
- Switch between **按行政班** and **按教师** in the view toggle bar.
- Drag any `.lesson` card onto another `.cell`. In **按行政班** view, click or press `Enter` on a card to use **选择位置**, **跨班换人**, or **锁定**; in editable **按教师** view, click or press `Enter` to start same-class swap mode.
- Click **逐条定位 →** in `draft-status-summary`, or click a red-outlined cell in **按行政班** view, to open **冲突原因** and **换到别的位置**.
- Click any `cycle-plan-teacher-{index}-{teacherId}` link in a cycle-plan card to open `cycle-plan-teacher-preview` before applying.
- Click **多选** (`toggle-selection`) and **按范围** (`scope-menu`) for batch locks, or click **更多** then **继续优化** (`optimization-entry`) to re-solve with locked lessons preserved.

## Driving it with control-paiban

Preconditions:

- An isolated instance passes `doctor`, or `control-paiban.mjs spec` starts a Playwright instance.
- A solvable semester with at least two classes, shared teachers, and an unpublished draft exists (seeded by the Playwright specs).

- **Test drag, cycle plans, teacher preview, undo, and stale-version guard.** Run `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/draft-drag.spec.ts`. This covers same-class direct swaps, empty-slot moves, teacher-view class overlays without cross-class writes, `cycle-plan-0`, zero-write `cycle-plan-teacher-preview`, apply and one-step undo, **选择位置**, and HTTP `409` reload recovery.
- **Test teacher-view click swaps.** Run `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/teacher-view-swap.spec.ts`.
- **Test single and batch locks.** Run `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/draft-locks.spec.ts`. This covers single lock persistence across `page.reload()`, multi-select locks, day and class scope locks (plus the single disabled item in teacher view), locked-card rejection, keyboard lock/unlock, and soft-deleting a locked draft.
- **Test continued optimization with locks.** Run `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/draft-optimize.spec.ts`. This covers **更多** then **继续优化**, `optimization-all-locked`, `?job=` reload recovery without duplicate submission, and locked slot preservation in the new draft.
- **Test fixed-activity drop interception.** Run `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/fixed-activity-block.spec.ts` to confirm `.no-class.no-class--activity` displays the activity name with `aria-disabled="true"` and rejects drops with zero `POST /changes` writes.
- **Check compact chrome at 1440×900.** Open `/workbench/drafts/:id`, confirm `pipeline-context-bar` sits above the single-row `DraftEditorToolbar`, confirm `draft-more-menu` is the only menu holding 比较草稿, 重命名, 刷新, and 删除草稿, confirm `draft-status-summary` shows `N 处排课冲突`, `无冲突 · 可发布`, or `无冲突 · 还需处理 N 项`, and confirm at least five `.lesson` cards appear above the fold. Screenshot the initial view and the open dropdown.
- **Inspect proof artifacts.** Confirm exit code `0`. `draft-drag.spec.ts` and `teacher-view-swap.spec.ts` write `.png` screenshots such as `draft-drag-overlap.png` into `test-results/verify-paiban/<runId>/specs/`, while `draft-locks.spec.ts` and `draft-optimize.spec.ts` check assertions inline without saving files into `specs/`.

## Gotchas

- Under heavy CPU load, dragging immediately after **撤销** can drop pointer events before the grid re-renders. Wait for `GET /api/timetable-drafts/{id}` to finish before starting the next drag.
- In teacher view, dragging renders `.grid.drag-class-view` for the dragged lesson's class only. Dropping outside valid slots must send zero `POST /changes` requests.
- Day and whole-class scope locks are disabled in **按教师** view. The **按范围** (`scope-menu`) dropdown renders only after **多选** (`toggle-selection`) is active, and in teacher view it shows one disabled item (`教师视角只能按所选锁定，请切换到「按行政班」`). Switch to **按行政班** first.
- `optimization-entry` appears twice once `DraftOptimizationSection` mounts: once inside **更多** and once as a non-interactive section anchor. Scope clicks to `.el-dropdown-menu:visible` and check the subtitle `继承锁定 N 节`.
- `draft-status-summary` shows one of three strings: `N 处排课冲突`, `无冲突 · 还需处理 N 项`, or `无冲突 · 可发布`. Assert the exact string before claiming publish readiness.
- Deleting a draft moves it to `/settings/recycle-bin` for seven days and removes its locks upon confirmation.
- `e2e/draft-drag.spec.ts` clicks only an empty slot in `DraftTargetDialog`. Conflict cycling (`blocker-action-HARD_CONFLICTS`), `conflict-relocate`, `swappable` and `teacher-busy` `.period-chip` states, and the `beforeunload` undo prompt are tested in Vitest (`DraftEditorView.spec.ts`, `DraftTargetDialog.spec.ts`, `targetAvailability.spec.ts`, `useUndoShortcut.spec.ts`) or an ad-hoc Chromium check. Clicking a cell in editable **按教师** view runs `useTeacherSwap` rather than opening `DraftConflictDialog`.
