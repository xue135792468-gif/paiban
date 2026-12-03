# Substitution workbench

The substitution module provides both the coordinator three-step workbench (`/substitution`) for immediate teacher cover or verified `2` to `10` lesson same-class swap cycles (default `6`), and the `/substitution/requests` portal for teacher cover submissions, coordinator approvals and rejections, and record exports, leaving the weekly baseline unchanged.

## Sub-features

- `future-date-guard` restricts selection via server `deadlineAt` checks (returning HTTP `409` on past/already-started lessons), while Step 1 UI `is-past` marks days where `dateIso < today()` (same-day already-started lessons stay clickable in Step 1 and fail on API submit). Weeks with only past lessons (`week-no-adjustable-callout`) or no lessons (`no-week-lessons`) offer **跳到下周** (`jump-next-week`), while teachers with zero baseline lessons see `no-semester-lessons`.
- `admin-cover` picks a teacher and future lesson, sorts candidates free-before-busy and same-subject-before-cross-subject (`available-candidates` visible first, busy teachers folded under `toggle-busy-candidates`), requires `cross-subject-ack` when subjects differ, and applies immediately on `personal-confirm`.
- `admin-swap-cycle` picks a target slot by chip click or drag-and-drop inside the seven-day window that starts on the source date (weekends are disabled), searches verified same-class swap cycles, previews the affected weeks, and applies all changes atomically. Every moved lesson keeps the identity of its own baseline instance `(entryId, originDate)`, so a move that lands in another week arrives as its own entry and never overwrites the target week's baseline lesson.
- `self-service-approval` lets teachers with `substitution:submit` submit and withdraw cover requests (`SUBMITTED`) on **我的调代**, lets coordinators with `substitution:submit` and `substitution:approve` approve (with optional substitute reassignment) or reject with a reason on **待审批** (`V63`), and lets users with `substitution:submit` and `substitution:view` browse and export **调代记录** (preset roles retired `substitution:view:class`).
- `date-overlay-view` overlays active substitutions onto `/workbench/timetable` (`view=latest&date=YYYY-MM-DD`). The date selects its Monday-to-Sunday week: every day of that week shows its own effective substitution, a same-day in-place move (`originDate` = `originalLessonDate ?? lessonDate` equals `landingDate` = `targetLessonDate ?? lessonDate`) shifts the lesson cleanly on that date even across multi-hop adjustments, and a lesson moved in from another week appears as its own entry. `view=baseline`, and any date before the semester start, return the untouched baseline.
- `role-boundary` gates the `/substitution` route on `substitution:submit` OR `substitution:approve` (`permissionAny`), but the workbench content requires all three `WORKBENCH_MANAGER_PERMISSIONS` (`timetable:view`, `substitution:submit`, and `substitution:approve`); anyone missing even one sees `workbench-forbidden` (an approve-only user with `timetable:view` still sees it because `substitution:submit` is missing). Sidebar **调代课** shows only for `substitution:submit` or `substitution:approve` and rewrites `/substitution` to `/substitution/requests` when `substitution:submit && !WORKBENCH_MANAGER_PERMISSIONS.every(...)`. Users lacking both `substitution:submit` and `substitution:approve` hit `/403` in the router guard before `workbench-forbidden` mounts. `/substitution/requests` enforces route meta `substitution:submit`; missing a current semester there shows `data-testid="substitution-no-semester"` with zero `400` requests, and `teacher` accounts see only **我的调代**.

## How to reach it

- Click **调代课** under **排课主流程** in the left navigation bar (`/substitution` when holding all three `WORKBENCH_MANAGER_PERMISSIONS`; `/substitution/requests` when holding `substitution:submit` without all three workbench permissions).
- Switch to **我的申请** (`/substitution/requests`, requires `substitution:submit`) for **我的调代**, **待审批** (`substitution:approve`), and **调代记录** (`substitution:view`).
- Open **课表工作台** then **课表** (`/workbench/timetable`) and select **最新** view with the target date to see overlaid substitutions.

## Driving it with control-paiban

Preconditions:

- `node .agents/skills/verify-paiban/scripts/control-paiban.mjs doctor` exits `0`.
- A published semester anchored on next Monday or later exists so server-side `deadlineAt` allows edits (`drive substitution-workbench` seeds this).

- **Run the three-step admin cover flow.** Execute `node .agents/skills/verify-paiban/scripts/control-paiban.mjs drive substitution-workbench`. The command logs in as `admin`, opens `/substitution`, picks the seeded teacher and future Wednesday date, selects `workbench-cell-<YYYY-MM-DD>-1`, clicks `wizard-next-1`, clicks **换老师上（代课）** (`choose-cover`), picks the free substitute from `available-candidates`, fills `preview-reason`, clicks `wizard-next-2`, checks `cross-subject-ack`, and clicks `personal-confirm`.
- **Check immediate result and date overlay.** Confirm `04-effective-result.png` shows `已生效` and `课表已更新`, and `proof.json` records that `GET /api/timetable/class/{classId}?view=latest&date=<lessonDate>` returns `substituted: true`, `substitutionType: "COVER"`, and `teacherName` (saved as `effectiveTeacherName` in `proof.json`) equal to the substitute teacher. That endpoint returns the whole week around `lessonDate`, so assert on the `dayOfWeek` and `periodNo` of the covered lesson instead of on the array length.
- **Run extended Playwright specs.** Execute:
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/substitution-approval.spec.ts`
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/workbench-wizard.spec.ts`
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/workbench-confirm.spec.ts`
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/substitution.spec.ts`
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/admin-swap.spec.ts`
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/admin-swap-drag.spec.ts`
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/admin-reschedule.spec.ts`
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/admin-substitute.spec.ts`

## Gotchas

- **Past-date clock check.** `DeadlineChecker` compares against the server clock. Any seeded lesson in the past fails with HTTP `409`, disables the UI cell, and triggers `week-no-adjustable-callout`. Anchor test semesters at `nextMonday()` or later.
- **Folded busy candidates.** Step 2 hides `busyAtPeriod === true` teachers behind `data-testid="toggle-busy-candidates"`. Click that toggle before checking disabled busy rows.
- **Cross-subject checkbox.** When the substitute teacher's `subject` is empty or differs from the course subject, `personal-confirm` stays disabled until `data-testid="cross-subject-ack"` is checked.
- **Local date formatting.** Do not format dates with `Date.prototype.toISOString().slice(0, 10)`, which shifts dates around midnight in UTC. Build `YYYY-MM-DD` from local year, month, and day values.
- **Stubbed DingTalk.** Under the `e2e` profile, DingTalk calls are disabled. This flow verifies substitution persistence and delivery log records, not live DingTalk message delivery.
- **Retire only the moved instance.** `SubstitutionPlanService.confirmPlan` retires the effective row of each instance it moves (`entryId` plus the row's current landing date) before writing the new rows, so adjusting one week never cancels the same `entryId` substitution in another week.
- **Immutable original lesson date (`V67`).** `substitution.original_lesson_date` keeps the first baseline date an instance left. Consecutive cover, consecutive swap, and mixed adjustments inherit it from the retired row so the original slot does not reappear, and `PlanSnapshot.snapshotHash()` hashes it, so a preview voucher taken before another adjustment is rejected with `409`.
