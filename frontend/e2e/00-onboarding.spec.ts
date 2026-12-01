import { expect as baseExpect, test } from '@playwright/test'
import { uiLogin } from './helpers'

// 全量单 worker 长跑下页面首绘/导航偶发超过默认 5s；放宽断言等待（不弱化断言）。
const expect = baseExpect.configure({ timeout: 10_000 })

// 以 00- 前缀保证在其它造数据的 spec 之前运行（空库开局状态）。
test('首次登录直接进入首页排课流程总控台，不再跳转旧版向导', async ({ page }) => {
  await uiLogin(page, 'admin', 'admin123')
  await expect(page).toHaveURL(/\/$/)
  await expect(page.getByTestId('pipeline-flowchart')).toBeVisible()
  await expect(page.getByTestId('pipeline-diagnostics')).toBeVisible()
  await expect(page.getByText('还差什么')).toHaveCount(0)
  await expect(page.getByText('后端服务')).toHaveCount(0)
})

test('旧路由 /onboarding 与 /ai 自动重定向，设置页不再保留旧向导入口', async ({ page }) => {
  await uiLogin(page, 'admin', 'admin123')

  await page.goto('/onboarding')
  await expect(page).toHaveURL(/\/$/)
  await expect(page.getByTestId('pipeline-flowchart')).toBeVisible()

  await page.goto('/ai')
  await expect(page).toHaveURL(/\/settings\/ai/)

  await page.goto('/settings/general')
  await expect(page.getByRole('heading', { name: '设置中心' })).toBeVisible()
  await expect(page.locator('#wizard-reenter')).toHaveCount(0)
  await expect(page.locator('#tour-reopen')).toHaveCount(0)
})
