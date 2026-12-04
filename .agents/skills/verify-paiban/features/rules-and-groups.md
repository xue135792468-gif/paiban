# Rules and groups

The rule builder page lets schedulers write scheduling constraints as structured sentences (scope — including `全校` / `grade:<id>` / `class:<id>` narrowing on high-frequency course rules — time, requirement, `COURSE_FIXED_SLOT` 固定排课, and `CLASS_UNAVAILABLE` fixed-activity `活动名称`), manage teacher, course, and time groups (including auto-synced `班主任` and `<gradeName>班主任` homeroom groups and pre-built `上午` and `下午` time groups), ground AI proposals via 4 diagnostic categories and card-inline completion (`/resolve`), save versioned rule sets with a leave-page guard, and move deleted rules into the seven-day recycle bin.

## Sub-features

- `system-baseline` pins the two non-removable hard baselines (teacher no-conflict and class no-conflict) at the top of `/rules`.
- `sentence-builder` builds school, class, teacher, course (`COURSE_UNAVAILABLE`, `COURSE_FIXED_SLOT` 固定排课, `COURSE_MAX_PER_DAY`, `MAIN_SUBJECT_MORNING` with `适用范围` `rule-course-scope` values `school` / `grade:<id>` / `class:<id>`, plus `CLASS_UNAVAILABLE` optional `活动名称` `rule-activity-label` propagated to draft grids, published 3-view timetables `timetable-activity-block`, and exports), and multi-day rules in `rule-form` with live preview (`rule-preview`), optional **AI 帮填** (`rule-ai-toggle`) gated by `GET /api/constraint-proposals/availability`, and optimistic version locking (`PUT /api/constraints`).
- `ai-proposal-diagnostics` classifies non-`READY` natural-language proposals into four diagnostic categories (`MISSING_DATA`, `MISSING_DEFINITION_OR_AMBIGUOUS`, `OUT_OF_CAPABILITY`, `CONFLICT_WITH_SCHEDULE_OR_RULES` via `constraint-proposal-diagnostic-category`), shows `equivalenceNote`, and supports card-inline completion (`CREATE_RULE_GROUP`, `CONVERT_TO_FIXED_ACTIVITY` / `KEEP_GUIDANCE`, `FILL_MISSING_FIELDS`, `PICK_CANDIDATE`) re-validated via `POST /api/constraint-proposals/{id}/resolve` without a second LLM call.
- `rule-groups` manages teacher groups (`autoFilled` `班主任` and `<gradeName>班主任` via `HomeroomGroupSync`), course groups, and pre-built or custom semester time groups inside the **分组** (`rule-groups-toggle`) panel, expanding them into solver constraints via `RuleGroupExpander`.
- `teacher-rest-rules` adds three teacher/teacher-group rules: `TEACHER_FREE_HALF_DAYS` (每人每周至少 N 个半天无课), `TEACHER_FREE_FULL_DAYS` (每人每周至少 N 天完整无课; the same day must be empty in both halves) and `TEACHER_HALF_DAY_CONSECUTIVE` (同一教师同一个半天内的课尽量相邻, across classes). All three accept a teacher group or a blank target (= every teacher), use the same noon-based half-day boundary in the solver and the checker, and default to 尽量 in the rule form (switchable to 必须).
- `unsaved-guard` shows dirty or saved state on `RuleSaveBar` (`rule-save-bar`, `rule-unsaved-indicator` `有未保存的修改`, `rule-saved-indicator` `当前规则已保存`) and intercepts route leaves (`onBeforeRouteLeave`) and browser unloads (`beforeunload`).
- `rule-lifecycle` disables, edits, or deletes a rule card into `/settings/recycle-bin` for seven days after checking `POST /api/rules/impact` and confirming **删除** in the `删除规则` dialog.
- `copy-rules` copies a rule set from an earlier semester via **复制往期规则** (`rule-copy-open`) and marks incompatible rules as `本学期用不上`.

## How to reach it

- Click **排课规则** under **排课主流程** in the left navigation bar (`/rules`), or follow Stage 2 links from `/` (`排课流程`). Pipeline managers see `data-testid="pipeline-context-bar"` above `/rules`.
- Click **新建规则** (`rule-new`) to open `rule-form`, fill the rule fields, click **完成** (`rule-submit`) to add the card to the list, and click **保存规则** (`rule-save`) in `RuleSaveBar`.
- Click **分组** (`rule-groups-toggle`) on `/rules` to open the teacher, course, and time group sections. Click **AI 帮填** (`rule-ai-toggle`) when `GET /api/constraint-proposals/availability` returns available (enabled when the natural-language setting is on and a provider/model is bound; otherwise absent). Click **复制往期规则** (`rule-copy-open`) to import rules from an earlier semester.

## Driving it with control-paiban

Preconditions:

- `node .agents/skills/verify-paiban/scripts/control-paiban.mjs doctor` exits `0`.
- A current semester with configured periods and at least one teacher exists (`drive rules-and-groups` seeds this).

- **Run core rule creation and persistence.** Execute `node .agents/skills/verify-paiban/scripts/control-paiban.mjs drive rules-and-groups`. The command checks `rule-system-baseline`, creates a school unavailable rule (`全校 周五第 7 节 不上课`) and a multi-day teacher rule (周一 and 周三, 第 5、6 节), clicks `rule-save`, reloads `/rules`, and verifies both rendered `rule-card` items and `GET /api/constraints/state`.
- **Inspect proof files.** Confirm `01-rules-empty-with-baseline.png`, `02-rules-saved.png`, `03-rules-after-reload.png`, their `.aria.txt` files, and `proof.json` recording `schoolEntries: 1` and `teacherEntries: 4`.
- **Check the AI button gate.** When no provider is bound or `ai.features.natural-language-constraints` is off, call `GET /api/constraint-proposals/availability` and expect `available: false`, zero `rule-ai-toggle` elements on `/rules`, and no `constraint-ai-panel`. Enable the setting, bind a provider/model, reload `/rules`, and confirm `rule-ai-toggle` opens `constraint-ai-panel`. `e2e/rule-ai-proposals.spec.ts` covers the enabled branch; the hidden branch has no E2E spec.
- **Run extended Playwright specs.** Execute:
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/rule-builder.spec.ts` (disable, edit, delete to recycle bin, quantity and shape rules)
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/rule-builder-full.spec.ts` (multi-sentence cards, exceptions, impact preview, duplicate, search, grade/class scope narrowing)
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/rule-ai-proposals.spec.ts` (availability gate, AI proposals, save audit)
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/course-fixed-slot.spec.ts` (`COURSE_FIXED_SLOT` CRUD, grade/class scope, HARD/SOFT)
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/fixed-activity-block.spec.ts` (`rule-activity-label`, draft drag-drop interception, published 3-view rendering)
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/ai-constraint-grounding.spec.ts` (4-category diagnostics, inline group creation + `/resolve`, missing-course `KEEP_GUIDANCE` vs `CONVERT_TO_FIXED_ACTIVITY`)
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/teacher-groups.spec.ts`
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/course-groups.spec.ts`
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/time-groups.spec.ts`
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/copy-rules.spec.ts`
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/teaching-matrix.spec.ts` (homeroom auto-synced `班主任` and `<gradeName>班主任` groups)
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/lifecycle-extended.spec.ts` (rule deletion and recycle-bin restore)

## Gotchas

- `TEACHER_FREE_HALF_DAYS` / `TEACHER_FREE_FULL_DAYS` / `TEACHER_HALF_DAY_CONSECUTIVE` split a day at **noon (12:00)**, the same boundary the prebuilt 上午/下午 time groups start from. A full free day means the same day has no lesson in either half; two free half-days on different days do not count. All three accept a blank teacher target (= every teacher) and can be set to 必须 or 尽量.
- `V56` dropped the `constraint_template` table and cleared the legacy rules. Visiting `/rules/advanced` redirects to `/rules` in the router.
- Saving rules checks `baseVersion`. If another session saves in between, `PUT /api/constraints` returns `409`.
- Deleting a saved card with unsaved local edits (`cardChanged`) stops at an `ElMessage.warning` before `POST /api/rules/impact` or confirmation (`deleteRuleCard.ts`). Clean saved cards run `POST /api/rules/impact` and wait for confirmation, then call `DELETE /api/rules/{id}` and reload the whole rule list (discarding unsaved edits on other cards). Unsaved new cards are removed locally without dirtying `rule-save`.
- Auto-synced homeroom groups (`班主任` and `<gradeName>班主任`, `V65`, widening `rule_group.name` to 103 characters) return `autoFilled: true` from the API, whereas `RuleGroupSection` does not render a `预建` tag like `RuleTimeGroupSection` does.
- **AI 帮填** depends on `GET /api/constraint-proposals/availability` (both the natural-language setting and a bound provider/model), not provider configuration alone. When unavailable, the button stays hidden with no `constraint-ai-unavailable` notice.
- Element Plus multi-select day pickers (`rule-days`) stay open after checkbox clicks. Press `Escape` and wait for `.el-select-dropdown:visible` to close before clicking period buttons underneath.
- `drive rules-and-groups` does not test leaving `/rules` while `rule-unsaved-indicator` is shown. Cover `useUnsavedGuard` with `RuleBuilderView.spec.ts` or an ad-hoc navigation check.
