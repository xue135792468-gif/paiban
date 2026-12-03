# Manual import and recipes

Manual column-mapping import lets a school upload a CSV or Excel timetable without any AI provider configured, map columns to classes, periods, courses, and teachers, preview parsed slot counts, commit a draft, and save the mapping as a reusable recipe that matches future uploads with the same table layout.

## Sub-features

- `unified-import-entry` mounts `/data/import` with an `import-mode` radio (**手动选列 / 配方** or **AI 智能解析**). It defaults to manual on `/data/import`, switches to AI when `?mode=ai`, `?session=`, or `?target=` is present, initializes `/data/import/manual` in manual mode (ignoring query hints, though switching `import-mode` to AI navigates to `/data/import?mode=ai`), and reads `localStorage['paiban.aiImport.lastSession']` on page load to show a **继续 AI 导入** banner; `import-mode` decides which body renders.
- `manual-upload-preview` uploads CSV or Excel files via `manual-file-upload`, shows `import-file-error` inline when the filename is not `.xlsx`, `.xls`, or `.csv`, maps columns, and displays `stat-slots`, `stat-lessons`, and `stat-empty`.
- `manual-commit-draft` writes parsed lessons into a new timetable draft and renders an **打开草稿** link to `/workbench/drafts/:id`.
- `recipe-save-and-match` saves a named recipe (`open-save-recipe`, then `save-recipe-button`). An `EXACT` fingerprint match shows `已套用配方「…」`, and a `SIMILAR` match shows the `配方相近` tag plus `recipe-differences` (`与当前文件不完全一致`), with both paths running the preview without another click.
- `ai-mode-guide` shows **去 AI 配置** (navigating to `/settings/ai`) and `back-to-manual` (**返回手动导入**) when no AI provider is configured, or the three import targets (workbook, teacher, timetable) when a provider exists.
- `zero-ai-guarantee` finishes upload, preview, draft commit, and recipe reuse with zero browser requests to `/ai-suggest`.

## How to reach it

- Open **数据管理** in the left navigation bar (`/data`), then select **数据导入** under **批量导入** (`/data/import`). The page opens in **手动选列 / 配方**, and `import-mode` switches to **AI 智能解析**. `/data/import/manual` opens the same manual mode directly.
- Click **管理导入配方** (`[data-testid="manage-recipes-button"]`) in the **数据导入** header (or visit `/data/recipes`) to view saved recipes, versions, and regression checks.

## Driving it with control-paiban

Preconditions:

- `node .agents/skills/verify-paiban/scripts/control-paiban.mjs doctor` exits `0`.
- A current semester with periods, classes, teachers, and courses matching the test CSV exists (`drive manual-import-and-recipes` seeds this).

- **Run zero-AI manual import and recipe match.** Execute `node .agents/skills/verify-paiban/scripts/control-paiban.mjs drive manual-import-and-recipes`. The command logs in as `admin`, opens `/data/import/manual`, sets a generated CSV on `manual-file-upload`'s inner `input[type=file]`, previews three lessons, commits a draft, saves a recipe, returns to `/data/import/manual`, and uploads the CSV a second time.
- **Check proof screenshots and AI call count.** Confirm `01-manual-preview.png`, `02-commit-and-recipe-saved.png`, `03-recipe-auto-matched.png`, their `.aria.txt` files, and `proof.json` showing `写入 3 节`, `autoMatchedRecipe`, and `aiCallsCount: 0`.
- **Check mode switching.** Open `/data/import` and verify `import-mode` selects 手动选列 / 配方 with `manual-file-upload` visible. On an instance without an AI provider, select AI 智能解析 and verify `ai-not-configured` with **去 AI 配置** (routing to `/settings/ai`) and `back-to-manual`, then click 返回手动导入 to return to `manual-file-upload`.
- **Check invalid file validation.** Upload a `.txt` file and verify `import-file-error` names the file and `.xlsx / .xls / .csv`.
- **Check similar recipe matching and cleanup.** Save a recipe, upload a file with one header renamed and the same column order, and confirm the `配方相近` tag, `与当前文件不完全一致` in `recipe-match`, `recipe-differences`, and updated `stat-slots`. Delete the recipe (`DELETE /api/import-recipes/{id}`), upload again, and click `manual-preview-button` (**预览**) to see `未找到配方`.
- **Run extended Playwright specs.** Execute:
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/manual-import.spec.ts`
  - `node .agents/skills/verify-paiban/scripts/control-paiban.mjs spec e2e/recipe-management.spec.ts`

## Gotchas

- `已套用配方「…」` renders for `EXACT` matches only. A `SIMILAR` match renders `配方相近` and `与当前文件不完全一致` with `recipe-differences`. Both paths trigger the preview automatically, so do not wait for a preview button click.
- `manual-file-upload` is on the `el-upload` root element, so Playwright must target `input[type=file]` inside it. The older `manual-file` attribute was removed.
- Switching `import-mode` unmounts `ManualImportView` and discards the current file, preview, and commit state.
- `ManualImportView`'s standalone `手动选列导入` heading and **去 AI 导入** link, and the `ImportRouteHint` that lives in `AiDataImportView`, only render when `embedded` is false. `DataImportView` always passes `embedded`, so none of them is reachable through router routes.
- `ImportRecipeService` compares `sheetName`, `headerRow`, `columnCount`, `headers`, `delimiter`, and `layout`. It returns `SIMILAR` whenever `sameLayout` is true and `headerOverlap >= 0.5`, or whenever a non-`CSV` Excel `sheetName` matches `sameSheet` even if `sameLayout` is false, and `ManualImportView.vue` applies any non-`NONE` match. Header overlap divides shared headers by the wider of the two column lists, so adding one column to a four-column table gives `4/5 = 0.8` and renaming one header gives `3/4 = 0.75`, both above the `0.5` gate. Delete earlier recipes (`DELETE /api/import-recipes/{id}`) or rename more than half the headers and the Excel sheet name before testing a clean `未找到配方` upload; the gate is `headerOverlap >= 0.5`, so renaming exactly 2 of 4 headers still counts as `SIMILAR`.
- `GET /api/ai/status` on page load checks whether an AI provider exists. Prove zero-AI execution by asserting no browser request to `/ai-suggest`; `/chat/completions` is called by the backend towards the provider, so a `page.on('request')` listener never sees it.
- Teacher names matching subject placeholders such as `信息技术` trigger `placeholder-pending` and pause commit until resolved. Match seeded teacher names to the CSV on happy-path tests.
