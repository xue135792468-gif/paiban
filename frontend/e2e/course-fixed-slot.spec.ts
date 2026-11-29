import { expect, test, type APIRequestContext, type Page } from '@playwright/test'
import {
  apiCall,
  apiLogin,
  newContext,
  pickOption,
  seedConstraintScenario,
  trackBrowserErrors,
  uiLogin,
  type ConstraintSeed,
} from './helpers'

/**
 * 票 03：COURSE_FIXED_SLOT（指定课程固定在某个节次）手工规则编辑、强度/范围切换、停用与删除闭环。
 */
test.describe('排课规则：课程固定节次 (COURSE_FIXED_SLOT)', () => {
  let api: APIRequestContext
  let token: string
  let seed: ConstraintSeed
  let grade: { id: number; name: string }
  let classA: { id: number; name: string }

  test.beforeAll(async () => {
    api = await newContext()
    token = await apiLogin(api)
    seed = await seedConstraintScenario(api)
    const suffix = Math.random().toString(36).slice(2, 8)
    grade = await apiCall(api, token, 'post', `/grades?semesterId=${seed.semesterId}`, {
      name: `高一${suffix}`,
      sortOrder: 1,
    })
    classA = await apiCall(api, token, 'post', `/classes?semesterId=${seed.semesterId}`, {
      gradeId: grade.id,
      name: `高一1班${suffix}`,
      studentCount: 45,
    })
  })

  test.afterAll(async () => {
    await api.dispose()
  })

  async function fetchState() {
    return apiCall(api, token, 'get', '/constraints/state', undefined, {
      semesterId: seed.semesterId,
    })
  }

  async function clearRules() {
    const current = await fetchState()
    await apiCall(
      api,
      token,
      'put',
      '/constraints',
      { configs: [] },
      { semesterId: seed.semesterId, baseVersion: current.version },
    )
  }

  async function saveChanges(page: Page) {
    const saved = page.waitForResponse(
      (response) =>
        response.url().includes('/api/constraints') &&
        response.request().method() === 'PUT' &&
        response.status() === 200,
    )
    await page.getByTestId('rule-save').click()
    await saved
    await expect(page.getByTestId('rule-save')).toBeDisabled()
  }

  async function selectDays(page: Page, labels: string[]) {
    const select = page.getByTestId('rule-form').getByTestId('rule-days')
    await select.click()
    const dropdown = page.locator('.el-select-dropdown:visible').last()
    for (const label of labels) {
      await dropdown.getByText(label, { exact: true }).first().click()
    }
    await page.keyboard.press('Escape')
    await expect(dropdown).toBeHidden()
  }

  test('新建、编辑、停用与删除 COURSE_FIXED_SLOT 规则卡并保持无损回显', async ({ page }) => {
    const errors = trackBrowserErrors(page)
    await clearRules()
    await uiLogin(page, 'admin', 'admin123')
    await page.goto('/rules')
    await expect(page.getByTestId('rule-builder')).toBeVisible()

    const course = seed.courses[0]
    await page.getByTestId('rule-new').click()
    const editor = page.getByTestId('rule-form')
    await pickOption(editor, 'rule-subject', `课程 · ${course.name}`)
    await pickOption(editor, 'rule-type', '固定排课')
    await pickOption(editor, 'rule-course-scope', `年级 · ${grade.name}`)
    await selectDays(page, ['周一'])
    await editor.getByTestId('rule-period-3').click()

    await expect(editor.getByTestId('rule-preview')).toContainText(`${grade.name} ${course.name} 固定排在 周一第 3 节`)
    await editor.getByTestId('rule-submit').click()

    await expect(page.getByTestId('rule-card')).toHaveCount(1)
    await expect(page.getByTestId('rule-sentence')).toContainText('固定排在 周一第 3 节')
    await saveChanges(page)

    const createdState = await fetchState()
    const createdConfig = createdState.configs.find(
      (item: { type: string }) => item.type === 'COURSE_FIXED_SLOT',
    )
    expect(createdConfig).toBeTruthy()
    expect(createdConfig.entries).toHaveLength(1)
    expect(createdConfig.entries[0].hard).toBe(true)
    expect(createdConfig.entries[0].params).toEqual({
      courseId: course.id,
      gradeId: grade.id,
      dayOfWeek: 1,
      periodNo: 3,
    })

    // 刷新后应无损回显在规则卡列表中
    await page.reload()
    await expect(page.getByTestId('rule-card')).toHaveCount(1)
    await expect(page.getByTestId('rule-sentence')).toContainText(`${grade.name} ${course.name} 固定排在 周一第 3 节`)

    // 编辑：切为指定班级 + 尽量（SOFT）
    await page.getByTestId('rule-edit').click()
    await pickOption(editor, 'rule-course-scope', `班级 · ${classA.name}`)
    await editor.getByTestId('rule-strength').getByText('尽量').click()
    await editor.getByTestId('rule-submit').click()
    await saveChanges(page)

    const updatedState = await fetchState()
    const updatedConfig = updatedState.configs.find(
      (item: { type: string }) => item.type === 'COURSE_FIXED_SLOT',
    )
    expect(updatedConfig.entries).toHaveLength(1)
    expect(updatedConfig.entries[0].hard).toBe(false)
    expect(updatedConfig.entries[0].params).toEqual({
      courseId: course.id,
      classId: classA.id,
      dayOfWeek: 1,
      periodNo: 3,
    })

    // 停用并保存
    await page.getByTestId('rule-toggle').click()
    await expect(page.getByTestId('rule-disabled-tag')).toBeVisible()
    await saveChanges(page)

    const pausedState = await fetchState()
    const pausedConfig = pausedState.configs.find(
      (item: { type: string }) => item.type === 'COURSE_FIXED_SLOT',
    )
    expect(pausedConfig.entries[0].enabled).toBe(false)

    // 删除直接走服务端（「最近删除」），保存按钮保持禁用状态
    const deleted = page.waitForResponse(
      (response) =>
        response.request().method() === 'DELETE' &&
        response.url().includes('/api/rules/') &&
        response.status() === 200,
    )
    await page.getByTestId('rule-delete').click()
    const dialog = page.locator('.el-message-box')
    await expect(dialog).toBeVisible()
    await dialog.locator('.el-message-box__btns .el-button--primary').click()
    await expect(dialog).toBeHidden()
    await deleted
    await expect(page.getByTestId('rule-card')).toHaveCount(0)
    await expect(page.getByTestId('rule-save')).toBeDisabled()

    const finalState = await fetchState()
    const finalConfig = finalState.configs.find(
      (item: { type: string }) => item.type === 'COURSE_FIXED_SLOT',
    )
    expect(finalConfig?.entries ?? []).toHaveLength(0)
    expect(errors).toEqual([])
  })
})
