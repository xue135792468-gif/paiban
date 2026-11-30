import { expect as baseExpect, test, type APIRequestContext, type Page } from '@playwright/test'
import { createServer, type Server } from 'node:http'
import type { AddressInfo } from 'node:net'
import {
  apiCall,
  apiLogin,
  newContext,
  publishDraft,
  seedSchool,
  solveDraft,
  trackBrowserErrors,
  uiLogin,
  type SeedResult,
} from './helpers'

const expect = baseExpect.configure({ timeout: 15_000 })

/**
 * 票 05（AI 约束语义锚定与建议卡片原地补齐）：
 * 1. 「所有行政周五上午不安排上课」→ 卡片内选人建「行政」教师分组 → /resolve 即时变绿 → 加入并统一保存；
 * 2. 「每周一第7节固定为班会课」→ 无课时先点保留提示不落草稿，再一键转固定活动占位 → 保存并发布 → 课表印出「班会」。
 */
test.describe.serial('排课规则：AI 语义锚定与原地补齐', () => {
  const suffix = Math.random().toString(36).slice(2, 8)
  const adminGroupName = `行政${suffix}`

  let server: Server
  let api: APIRequestContext
  let token: string
  let seed: SeedResult
  let reply = ''
  let llmCallCount = 0

  test.beforeAll(async () => {
    server = createServer((request, response) => {
      if (request.method !== 'POST' || !request.url?.includes('/chat/completions')) {
        response.writeHead(404)
        response.end()
        return
      }
      request.resume()
      request.on('end', () => {
        llmCallCount += 1
        response.writeHead(200, { 'Content-Type': 'application/json' })
        response.end(
          JSON.stringify({
            choices: [
              { message: { role: 'assistant', content: reply }, finish_reason: 'stop' },
            ],
            usage: { prompt_tokens: 20, completion_tokens: 40 },
          }),
        )
      })
    })
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve))
    const port = (server.address() as AddressInfo).port

    api = await newContext()
    token = await apiLogin(api)
    seed = await seedSchool(api)

    const provider = await apiCall(api, token, 'post', '/ai-providers', {
      name: `AI锚定替身-${suffix}`,
      type: 'custom',
      protocol: 'openai',
      baseUrl: `http://127.0.0.1:${port}/v1`,
      apiKey: 'stub-key',
      enabled: true,
      models: [{ modelName: 'stub-model', displayName: 'Stub', enabled: true }],
    })
    await apiCall(api, token, 'put', '/ai-task-config', {
      mode: 'unified',
      providerId: provider.id,
      modelId: provider.models[0].id,
    })
    await apiCall(api, token, 'put', '/settings', {
      'ai.features.natural-language-constraints': 'true',
    })
  })

  test.afterAll(async () => {
    await new Promise<void>((resolve) => server.close(() => resolve()))
    await api.dispose()
  })

  async function openAiPanel(page: Page) {
    await page.goto('/rules')
    await expect(page.getByTestId('rule-builder')).toBeVisible()
    await page.getByTestId('rule-ai-toggle').click()
    await expect(page.getByTestId('constraint-ai-panel')).toBeVisible()
    await expect(page.getByTestId('constraint-ai-input')).toBeVisible()
  }

  async function submitPrompt(page: Page, text: string) {
    await page.getByTestId('constraint-ai-input').fill(text)
    await page.getByTestId('constraint-ai-generate').click()
    await expect(page.getByTestId('constraint-ai-run')).toBeVisible()
  }

  async function saveRulesAndWait(page: Page) {
    const saved = page.waitForResponse(
      (res) =>
        res.url().includes('/api/constraints') &&
        res.request().method() === 'PUT' &&
        res.status() === 200,
    )
    await page.getByTestId('rule-save').click()
    await saved
    await expect(page.getByTestId('rule-save')).toBeDisabled()
  }

  test('所有行政周五上午不安排上课：卡片内选人建组并走 /resolve 变绿加入保存', async ({ page }) => {
    const errors = trackBrowserErrors(page)
    llmCallCount = 0
    reply = JSON.stringify({
      proposals: [
        {
          sourceText: `所有${adminGroupName}周五上午不安排上课`,
          type: 'TEACHER_UNAVAILABLE',
          strength: 'HARD',
          status: 'READY',
          explanation: `${adminGroupName}周五上午不排课`,
          teacherGroupName: adminGroupName,
          days: [5],
          halfDay: '上午',
        },
      ],
    })

    await uiLogin(page, 'admin', 'admin123')
    await openAiPanel(page)
    await submitPrompt(page, `所有${adminGroupName}周五上午不安排上课`)

    const card = page.getByTestId('constraint-proposal').first()
    await expect(card).toHaveAttribute('data-status', 'NEEDS_INPUT')
    await expect(card.getByTestId('constraint-proposal-diagnostic-category')).toContainText('缺定义')
    await expect(card.getByTestId('proposal-inline-group-creator')).toBeVisible()
    await expect(card.getByTestId('proposal-group-name')).toHaveValue(adminGroupName)

    const memberBox = card.getByTestId(`proposal-group-member-${seed.teacherId}`)
    await memberBox.click()

    const resolveResp = page.waitForResponse(
      (res) =>
        res.url().includes('/api/constraint-proposals/') &&
        res.url().endsWith('/resolve') &&
        res.status() === 200,
    )
    await card.getByTestId('proposal-group-submit').click()
    await resolveResp

    await expect(card).toHaveAttribute('data-status', 'READY')
    await expect(card.getByTestId('constraint-proposal-status')).toContainText('可加入')
    expect(llmCallCount).toBe(1)

    await card.getByTestId('constraint-proposal-select').click()
    await page.getByTestId('constraint-ai-add').click()

    const ruleCard = page.getByTestId('rule-card').filter({ hasText: adminGroupName })
    await expect(ruleCard).toHaveCount(1)
    await expect(ruleCard).toContainText('不上课')
    await saveRulesAndWait(page)

    await page.reload()
    await expect(page.getByTestId('rule-card').filter({ hasText: adminGroupName })).toHaveCount(1)
    expect(errors).toEqual([])
  })

  test('每周一第7节固定为班会课：无课时一键转固定活动占位并在课表印出「班会」', async ({ page }) => {
    const errors = trackBrowserErrors(page)
    llmCallCount = 0
    reply = JSON.stringify({
      proposals: [
        {
          sourceText: '每周一第7节固定为班会课',
          type: 'COURSE_FIXED_SLOT',
          strength: 'HARD',
          status: 'READY',
          explanation: '每周一第7节固定为班会课',
          courseName: '班会',
          days: [1],
          periods: [7],
        },
      ],
    })

    await uiLogin(page, 'admin', 'admin123')
    await openAiPanel(page)
    await submitPrompt(page, '每周一第7节固定为班会课')

    const card = page.getByTestId('constraint-proposal').first()
    await expect(card).toHaveAttribute('data-status', 'NEEDS_INPUT')
    await expect(card.getByTestId('constraint-proposal-diagnostic-category')).toContainText('缺基础数据')

    // 先测试「保留提示」不落任何草稿规则
    const beforeCards = await page.getByTestId('rule-card').count()
    await card.getByTestId('proposal-action-keep-guidance').click()
    await expect(card.getByTestId('proposal-kept-guidance')).toContainText('任课表')
    await expect(page.getByTestId('rule-card')).toHaveCount(beforeCards)

    // 再点一键转为「固定活动占位」，只走 /resolve，不调第二次大模型
    const resolveResp = page.waitForResponse(
      (res) =>
        res.url().includes('/api/constraint-proposals/') &&
        res.url().endsWith('/resolve') &&
        res.status() === 200,
    )
    await card.getByTestId('proposal-action-convert').click()
    await resolveResp

    await expect(card).toHaveAttribute('data-status', 'READY')
    await expect(card.getByTestId('constraint-proposal-status')).toContainText('可加入')
    expect(llmCallCount).toBe(1)

    await card.getByTestId('constraint-proposal-select').click()
    await page.getByTestId('constraint-ai-add').click()

    const ruleCard = page.getByTestId('rule-card').filter({ hasText: '班会' })
    await expect(ruleCard).toHaveCount(1)
    await expect(ruleCard).toContainText('周一第 7 节')
    await saveRulesAndWait(page)

    const draftId = await solveDraft(api, seed.semesterId)
    await publishDraft(api, draftId)

    await page.goto('/workbench/timetable')
    await expect(page.getByTestId('timetable-activity-block').filter({ hasText: '班会' }).first()).toBeVisible()
    expect(errors).toEqual([])
  })
})
