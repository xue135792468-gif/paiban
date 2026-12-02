import { expect, test } from '@playwright/test'
import { uiLogin } from './helpers'

/**
 * 第 1 期验收：清空首次自动弹窗新手教程与设置页重开入口。
 * `uiLogin(..., { tour: true })` 不写 localStorage 标记，验证新用户登录不再弹出遮罩教程。
 */
test('首次登录首页与进入工作台均不再自动弹出新手教程，设置页无重开卡片', async ({ page }) => {
  await uiLogin(page, 'admin', 'admin123', { tour: true })
  await expect(page).toHaveURL(/\/$/)
  await page.waitForTimeout(900)
  await expect(page.locator('.driver-popover')).toHaveCount(0)

  await page.getByRole('menuitem', { name: '课表工作台', exact: true }).click()
  await expect(page).toHaveURL(/\/workbench/)
  await page.waitForTimeout(900)
  await expect(page.locator('.driver-popover')).toHaveCount(0)

  await page.getByRole('menuitem', { name: '设置', exact: true }).click()
  await expect(page).toHaveURL(/\/settings\/general/)
  await expect(page.locator('#tour-reopen')).toHaveCount(0)
})
