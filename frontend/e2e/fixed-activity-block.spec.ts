import { expect, test, type APIRequestContext } from '@playwright/test'
import {
  apiCall,
  apiLogin,
  dragCardToCell,
  gridCell,
  newContext,
  pickOption,
  publishDraft,
  seedSchool,
  solveDraft,
  trackBrowserErrors,
  uiLogin,
  type SeedResult,
} from './helpers'

test.describe('固定活动占位（FixedActivityBlock）端到端流程', () => {
  let api: APIRequestContext
  let token: string
  let seed: SeedResult
  let fridayP7Id: number

  test.beforeAll(async () => {
    api = await newContext()
    token = await apiLogin(api)
    seed = await seedSchool(api)
    const periods = (await apiCall(
      api,
      token,
      'get',
      `/semesters/${seed.semesterId}/periods`,
    )) as Array<{ id: number; dayOfWeek: number; periodNo: number }>
    const target = periods.find((p) => p.dayOfWeek === 5 && p.periodNo === 7)
    if (!target) throw new Error('missing Friday period 7')
    fridayP7Id = target.id
  })

  test.afterAll(async () => {
    await api.dispose()
  })

  test('新建固定活动占位 → 草稿展示与拖放拦截 → 发布后三视角课表印出活动名称', async ({ page }) => {
    const errors = trackBrowserErrors(page)
    await uiLogin(page, 'admin', 'admin123')
    await page.goto('/rules')
    await expect(page.getByTestId('rule-builder')).toBeVisible()

    // 1. Create a whole-school fixed activity block via the manual rule builder.
    await page.getByTestId('rule-new').click()
    const editor = page.getByTestId('rule-form')
    await pickOption(editor, 'rule-subject', '全校')
    await pickOption(editor, 'rule-type', '不上课')

    const daySelect = editor.getByTestId('rule-days')
    await daySelect.click()
    const dropdown = page.locator('.el-select-dropdown:visible').last()
    await dropdown.getByText('周五', { exact: true }).first().click()
    await page.keyboard.press('Escape')
    await expect(dropdown).toBeHidden()

    await editor.getByTestId('rule-period-7').click()
    await editor.getByTestId('rule-activity-label').fill('全体教师会议')
    await expect(editor.getByTestId('rule-preview')).toContainText('全校 周五第 7 节 不上课（全体教师会议）')
    await editor.getByTestId('rule-submit').click()

    const saved = page.waitForResponse(
      (res) =>
        res.url().includes('/api/constraints') &&
        res.request().method() === 'PUT' &&
        res.status() === 200,
    )
    await page.getByTestId('rule-save').click()
    await saved
    await expect(page.getByTestId('rule-save')).toBeDisabled()

    await page.reload()
    await expect(page.getByTestId('rule-card').first()).toContainText('全体教师会议')

    // 2. Solve a draft and verify the draft grid shows the activity label & blocks drag-drop.
    const draftId = await solveDraft(api, seed.semesterId)
    await page.goto(`/workbench/drafts/${draftId}`)
    const blockedCell = gridCell(page, fridayP7Id)
    await expect(blockedCell).toBeVisible()
    await expect(blockedCell).toContainText('全体教师会议')
    await expect(blockedCell).not.toContainText('不上课')
    await expect(blockedCell).toHaveAttribute('aria-disabled', 'true')

    const firstLesson = page.locator('.grid-card .lesson').first()
    await expect(firstLesson).toBeVisible()
    await dragCardToCell(page, firstLesson, blockedCell)
    await expect(blockedCell.locator('.lesson')).toHaveCount(0)

    // 3. Publish and verify class, teacher, and school views all render the activity label.
    await publishDraft(api, draftId)
    await page.goto('/workbench/timetable')
    await expect(page.getByTestId('timetable-activity-block').first()).toContainText('全体教师会议')

    await page.getByRole('radio', { name: '教师' }).click({ force: true })
    await expect(page.getByTestId('timetable-activity-block').first()).toContainText('全体教师会议')

    await page.getByRole('radio', { name: '全校' }).click({ force: true })
    await expect(page.locator('.el-table-v2')).toContainText('全体教师会议')

    expect(errors).toEqual([])
  })
})
