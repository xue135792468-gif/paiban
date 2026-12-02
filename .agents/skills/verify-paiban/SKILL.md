---
name: verify-paiban
description: "Run and verify the Paiban (排课系统) Vue 3 web UI and Spring Boot 3 REST API end-to-end against an isolated instance, capturing screenshots, ARIA snapshots, and API or binary output."
---

# Verify Paiban (排课系统)

Use this skill to launch an isolated Paiban instance, confirm it passes health checks, run user flows in Chromium, save proof files, and shut down the test servers without affecting any running developer server or leaving orphan processes.

## Architecture summary

- **Web app.** Vite serves the Vue 3 and Element Plus SPA in `frontend/` and proxies `/api` to a Spring Boot 3.5, Java 21, and Timefold Solver backend in `backend/`.
- **REST API and PDF export.** The backend exposes JSON endpoints under `/api/**` with JWT Bearer authentication via `POST /api/auth/login`, plus PDF downloads under `/api/timetable/**/export/pdf`.
- **Instance isolation.** Multiple verification runs can run side by side. Each `launch` picks a free backend port starting at `28180` (never `8080`), a free frontend port starting at `25273` (never `5173`), an empty in-memory H2 database (`jdbc:h2:mem:paiban_verify_<runId>` in `MODE=PostgreSQL`), and a scratch directory under the OS temp dir. It refuses to bind an occupied port or connect to a developer's `8080` or `5173` server.
- **Feature map.** Before running a feature check, read [`features/README.md`](./features/README.md) and the matching file under [`features/`](./features/).

## Launch

Start an isolated verification instance from the repo root:

```bash
node .agents/skills/verify-paiban/scripts/control-paiban.mjs launch
```

Optional flags:

- `--repo-root <path>`. Target repo or git worktree root. Defaults to `PAIBAN_REPO_ROOT`, then `git rev-parse --show-toplevel` from `cwd`, then the script's own repo root.
- `--run-id <id>`. Custom run identifier. Defaults to `YYYYMMDD-HHMMSS-<4hex>`.
- `--backend-port <port>` and `--frontend-port <port>`. Pin specific ports and exit with an error if either port is occupied.
- `--rebuild`. Force `mvnw -B -DskipTests package` even if `backend/target/paiban-backend-0.1.0-SNAPSHOT.jar` is newer than source files. Without this flag, `launch` still rebuilds when `backend/src/main` or `backend/pom.xml` is newer than the JAR.
- `--timeout <seconds>`. Readiness timeout in seconds, defaulting to `150`.

> **Worktree usage.** `control-paiban.mjs` detects the active git worktree root or accepts `--repo-root <worktree>`, so you can run it from any worktree without copying `.agents/`.

> **Windows runner note.** Tool runners on Windows close their Job Object when a command exits, which terminates detached child PIDs even with `detached: true`. Chain `launch`, `doctor`, `drive`, and `cleanup` inside `try { ... } finally { cleanup }` in one shell invocation so the servers stay alive across steps.

Steps `launch` runs to prepare an empty database:

1. Detects the bundled JDK 21 and Maven repository in `.tools/`, and rebuilds `backend/target/paiban-backend-0.1.0-SNAPSHOT.jar` when missing or stale.
2. Starts `java -jar backend/target/paiban-backend-0.1.0-SNAPSHOT.jar` with `--spring.profiles.active=e2e`, a unique empty H2 database URL, `--server.port=<backendPort>`, and `--paiban.cors.allowed-origins=http://127.0.0.1:<frontendPort>`. On startup, Flyway runs all 67 migrations (`V1` to `V68`, with no `V14`), and `IdentityDataInitializer` seeds 25 permissions, 3 roles (`super_admin`, `admin`, `teacher`), and the bootstrap account `admin` with password `admin123` and role `super_admin`.
3. Deletes `frontend/node_modules/.vite` to prevent stale esbuild errors, then starts Vite via `node frontend/node_modules/vite/bin/vite.js --host 127.0.0.1 --port <frontendPort> --strictPort` with `PAIBAN_API_TARGET=http://127.0.0.1:<backendPort>`.
4. Polls until all three readiness checks pass:
   - `GET http://127.0.0.1:<backendPort>/api/health` returns `200` with `{"status":"UP","application":"paiban"}`.
   - `POST http://127.0.0.1:<backendPort>/api/auth/login` with `admin` and `admin123` returns a valid JWT, confirming migrations and identity seeding finished.
   - `GET http://127.0.0.1:<frontendPort>/` and `GET http://127.0.0.1:<frontendPort>/api/health` return `200`, confirming Vite and its `/api` proxy work.
5. Writes PIDs, ports, git HEAD, JAR mtime, scratch log paths, and the evidence directory path to `<os.tmpdir()>/paiban-verify-<runId>/state.json` and prints the JSON state to stdout. If startup fails, `launch` kills any spawned child processes before exiting non-zero.

> **Differences from production.** The `e2e` profile runs H2 in `MODE=PostgreSQL`, sets `paiban.integration.dingtalk.fake=true` and `paiban.scheduling.max-solve-seconds=10`, and skips nginx TLS termination. It does not prove PostgreSQL SQL dialect behavior, Docker Compose wiring, nginx HTTPS headers, or live DingTalk and AI provider calls. Run `cd backend && ./mvnw -B verify -Dtestcontainers=true` for PostgreSQL migration checks, and run `bash scripts/verify-deploy.sh` for deployment config checks.

## Doctor

Run this read-only check before driving any feature and after any unexpected failure:

```bash
node .agents/skills/verify-paiban/scripts/control-paiban.mjs doctor
```

Pass `--json` for JSON output or `--run-id <id>` to inspect a specific run. `doctor` exits `0` only when all seven checks pass:

- `backend_process` and `frontend_process`. Both tracked PIDs are alive. `control-paiban.mjs` refuses to drive an instance it did not start.
- `backend_health` and `frontend_proxy_health`. Both direct backend `/api/health` and Vite-proxied `/api/health` return `status: "UP"`.
- `auth_bootstrap`. `POST /api/auth/login` with `admin` and `admin123` succeeds, and `GET /api/auth/me` returns admin permissions.
- `git_revision`. The running instance matches `git rev-parse --short HEAD`.
- `backend_build_fresh`. No file under `backend/src/main` is newer than the running JAR.

## Drive

### Built-in end-to-end journeys

```bash
node .agents/skills/verify-paiban/scripts/control-paiban.mjs drive <feature> [--run-id <id>] [--headed]
```

Built-in `<feature>` journeys:

- `scheduling-and-publish`. Seeds a solvable school, logs in at `/login`, clicks `开始排课` on `/workbench`, opens the draft, checks for zero blockers, clicks `发布课表`, verifies class and school views on `/workbench/timetable`, checks the `%PDF-` binary export, and clicks `撤回为草稿`.
- `rules-and-groups`. Seeds a semester and teacher, opens `/rules`, confirms `rule-system-baseline` is visible, creates a school unavailable rule and a multi-day teacher rule, clicks `rule-save`, reloads the page, and checks `GET /api/constraints/state`.
- `substitution-workbench`. Seeds a published future-week timetable, opens `/substitution`, completes the three-step wizard (teacher and future date, lesson selection, free cover substitute, cross-subject checkbox, `personal-confirm`), verifies `已生效`, and checks `GET /api/timetable/class/{id}?view=latest&date=...`.
- `manual-import-and-recipes`. Seeds a semester and entities, opens `/data/import/manual`, uploads a CSV, previews parsed rows, commits a draft (`写入 3 节`), saves an import recipe, uploads the CSV again, and verifies `已套用配方` with zero AI requests.
- `smoke-all`. Runs all four built-in journeys in order and writes `summary.json`.

### Running existing Playwright specs in `frontend/e2e/`

The repository includes 52 Playwright specs covering drag swaps, locks, cycle plans, grade-scoped scheduling, teaching matrix, substitution approval, account audit, recycle bin, and DingTalk sync. Run any spec on isolated ports via:

```bash
node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/draft-drag.spec.ts
node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/draft-locks.spec.ts
node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/admin-swap.spec.ts
```

### Selector conventions in Paiban

- **Login page (`/login`).** Match inputs with `getByPlaceholder('请输入用户名')`, `getByPlaceholder('请输入密码')`, and `getByRole('button', { name: '登录' })`.
- **Home pipeline, redirects, and 404 pages.** Admins land directly on `/` (`SchedulingPipelineView`, default `[data-testid="pipeline-flowchart"]`, switchable to `[data-testid="pipeline-stepper"]` in `/settings/general`), while regular teachers see `TeacherHomeView`. Legacy `/onboarding` redirects to `/` and `/ai` redirects to `/settings/ai`; no auto-popup tour runs on login. Unknown routes render `NotFoundView` (`404`, `页面不存在`, `[data-testid="not-found-back"]`) instead of redirecting to `/`.
- **Feature recipes.** Each file under [`features/`](./features/README.md) holds the current routes, UI labels, `data-testid` attributes, and traps for that feature. Read the matching file before writing selectors.
- **Element Plus selects.** Dropdown menus mount under `<body>` as `.el-select-dropdown:visible`. Type into filterable selects and press `ArrowDown` then `Enter`, or query `.el-select-dropdown:visible` at page scope instead of inside a card.

## Evidence

`drive` writes proof files to:

```text
test-results/verify-paiban/<runId>/<feature>/
```

`test-results/` is listed in `.gitignore`, so runs leave `git status` clean.

Each `drive` run saves:

- `01-*.png`, `02-*.png`, ... Full-page screenshots of the action setup and resulting UI state, plus `99-failure.png` when a step fails.
- `01-*.aria.txt`, `02-*.aria.txt`, ... Playwright accessibility snapshots from `locator('body').ariaSnapshot()`.
- `console-and-network.json`. Captured browser console errors, uncaught page errors, and `/api/` responses with HTTP status `400` or higher.
- `proof.json`. Run ID, git HEAD, feature ID, visited routes, verified API or binary values, step timeline, and `PASSED` or `FAILED` status.

### Proof standards

1. Drive the real UI (the `/login` form, buttons, file inputs, and drag events). Never mutate Pinia stores or call internal test hooks to fake a result.
2. Screenshot both the action and the resulting state, not only a toast.
3. Pair UI assertions with an independent read-only check, such as `GET /api/timetable/class/{id}`, `GET /api/constraints/state`, a full `page.reload()`, or `%PDF-` response bytes.
4. Require zero browser console errors and zero uncaught page errors for passing runs.
5. Do not claim live DingTalk or live LLM behavior from fake-mode runs (`paiban.integration.dingtalk.fake=true`, and `manual-import` verifies zero AI calls on the wire).
6. When verifying layout or visual changes, have a read-only subagent inspect the saved screenshots and return text findings before marking a run PASSED; DOM text or single-element height checks miss fixed-column overlap and transition ghosting.

## Cleanup

Stop the test servers after verification, including after failed runs:

```bash
node .agents/skills/verify-paiban/scripts/control-paiban.mjs cleanup
```

Clean up a specific run or all runs started by `control-paiban.mjs`:

```bash
node .agents/skills/verify-paiban/scripts/control-paiban.mjs cleanup --run-id <id>
node .agents/skills/verify-paiban/scripts/control-paiban.mjs cleanup --all
```

Cleanup rules:

- Kills only the exact `backendPid` and `frontendPid` saved in `<scratchDir>/state.json` (`taskkill /PID <pid> /T /F` on Windows, `SIGTERM` on POSIX). Never kills processes by name such as `java` or `node`.
- Confirms both ports stopped listening and deletes `<scratchDir>` logs and PID metadata.
- Keeps `test-results/verify-paiban/<runId>/` intact. Confirm `evidencePreserved: true` in the cleanup JSON output and check that the proof directory exists on disk.

## Helpers

| Script | Purpose and invocation |
|---|---|
| [`.agents/skills/verify-paiban/scripts/control-paiban.mjs`](./scripts/control-paiban.mjs) | Node.js ESM script for `launch`, `doctor`, `drive`, `spec`, `cleanup`, and `lint-docs`. Uses Node 24 and `frontend/node_modules/playwright-core` directly to avoid Windows PowerShell `npm.ps1` ExecutionPolicy blocks and Git Bash `cygpath` issues. |
| [`scripts/e2e.sh`](../../../scripts/e2e.sh) | Git Bash wrapper that runs one Playwright spec with `PAIBAN_E2E_ISOLATED=1`. |
| [`scripts/verify.sh`](../../../scripts/verify.sh) | Repository verification script supporting `--quick`, default, `--full`, and `--deploy`. |
