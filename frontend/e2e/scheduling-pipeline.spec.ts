import { expect as baseExpect, test } from '@playwright/test'
import {
  apiCall,
  apiLogin,
  createAccount,
  newContext,
  SEED_END_ISO,
  SEED_MONDAY_ISO,
  SUPER_ADMIN,
  trackBrowserErrors,
  uiLogin,
} from './helpers'

const expect = baseExpect.configure({ timeout: 10_000 })

test.describe('排课流程总控台', () => {
  test('首页展示默认流程图，从容量超标红灯一键跳全宽任课表修复并返回变绿解锁排课', async ({ page }) => {
    const api = await newContext()
    const errors = trackBrowserErrors(page)
    const suffix = Math.random().toString(36).slice(2, 8)
    const className = `高一1班${suffix}`
    const teacherName = `王老师${suffix}`
    const courseNames = [`语文${suffix}`, `数学${suffix}`, `英语${suffix}`]

    try {
      const token = await apiLogin(api)
      const semester = await apiCall(api, token, 'post', '/semesters', {
        name: `流程总控-${suffix}`,
        startDate: SEED_MONDAY_ISO,
        endDate: SEED_END_ISO,
      })
      const semesterId: number = semester.id
      await apiCall(api, token, 'post', `/semesters/${semesterId}/set-current`)
      await apiCall(api, token, 'post', `/semesters/${semesterId}/periods/default`, {
        morningCount: 4,
        afternoonCount: 4,
        eveningCount: 0,
      })

      const grade = await apiCall(api, token, 'post', '/grades', { name: `高一${suffix}` }, { semesterId })
      const adminClass = await apiCall(
        api,
        token,
        'post',
        '/classes',
        { gradeId: grade.id, name: className, studentCount: 45 },
        { semesterId },
      )
      const teacher = await apiCall(api, token, 'post', '/teachers', {
        name: teacherName,
        employeeNo: `PL-${suffix}`,
      })

      const lessons = [20, 15, 10] // 总计 45 节 > 40 节净可用课节
      for (const [index, name] of courseNames.entries()) {
        const course = await apiCall(api, token, 'post', '/courses', {
          name,
          subject: name,
          allowConsecutive: false,
        })
        await apiCall(
          api,
          token,
          'post',
          '/assignments',
          {
            classId: adminClass.id,
            courseId: course.id,
            teacherId: teacher.id,
            weeklyLessons: lessons[index],
          },
          { semesterId },
        )
      }

      await page.setViewportSize({ width: 1440, height: 900 })
      await uiLogin(page, SUPER_ADMIN.username, SUPER_ADMIN.password)
      await expect(page).toHaveURL(/\/$/)

      const flowchart = page.getByTestId('pipeline-flowchart')
      await expect(flowchart).toBeVisible()
      await expect(page.getByText('还差什么')).toHaveCount(0)
      await expect(page.getByText('后端服务')).toHaveCount(0)
      await expect(page.getByTestId('pipeline-stepper')).toHaveCount(0)
      await expect(page.getByRole('radio', { name: /节点连线流程图|横向流水线步进/ })).toHaveCount(0)

      const noOverflow = await page.evaluate(
        () => document.documentElement.scrollWidth <= window.innerWidth,
      )
      expect(noOverflow).toBe(true)

      const stage1 = page.getByTestId('pipeline-stage-foundation')
      await expect(stage1).toHaveAttribute('data-status', 'ERROR')
      const stage3 = page.getByTestId('pipeline-stage-scheduling')
      await expect(stage3).toHaveAttribute('data-status', 'BLOCKED')

      // 切换看阶段 3 阻断主按钮禁用态
      await stage3.click()
      await expect(page.getByTestId('stage-primary-action')).toBeDisabled()
      await expect(page.getByTestId('stage-blocked-reason')).toContainText('阻断错误')

      // 切回阶段 1 并点击诊断修复入口跳转全宽任课表
      await stage1.click()
      const diagnostics = page.getByTestId('pipeline-diagnostics')
      await expect(diagnostics.getByTestId('diagnostics-group-error')).toContainText(
        `「${className}」周课时超标`,
      )
      await diagnostics.getByTestId('diagnostic-action').first().click()

      await expect(page).toHaveURL(/\/data\/teaching-matrix/)
      await expect(page.getByTestId('pipeline-context-bar')).toBeVisible()

      // 将第 3 门课周课时从 10 调低为 5，使周总课时降至 40 节（<= 40 净可用）
      const cellBtn = page.getByRole('button', {
        name: `${className} · ${courseNames[2]} · ${teacherName}`,
      })
      await expect(cellBtn).toBeVisible()
      await cellBtn.click()

      const dialog = page.getByRole('dialog', { name: `${className} · ${courseNames[2]}` })
      await expect(dialog).toBeVisible()
      await dialog.getByLabel('每周节数').fill('5')

      const updated = page.waitForResponse(
        (res) => res.url().includes('/api/assignments/') && res.request().method() === 'PUT',
      )
      await dialog.getByRole('button', { name: '保存' }).click()
      expect((await updated).ok()).toBeTruthy()
      await expect(dialog).toBeHidden()

      // 通过顶部返航条回到首页，自动刷新体检数据，阶段 1 翻绿、阶段 3 解锁
      await page.getByTestId('pipeline-return-home').click()
      await expect(page).toHaveURL(/\/$/)
      await expect(page.getByTestId('pipeline-stage-foundation')).toHaveAttribute('data-status', 'DONE')
      await expect(page.getByTestId('pipeline-stage-scheduling')).toHaveAttribute('data-status', 'READY')
      await expect(page.getByTestId('pipeline-next-action')).toBeEnabled()
      expect(errors).toEqual([])
    } finally {
      await api.dispose()
    }
  })

  test('可在设置页切换为横向流水线步进并持久化，退出时恢复默认流程图', async ({ page }) => {
    const api = await newContext()
    const errors = trackBrowserErrors(page)
    const token = await apiLogin(api)

    try {
      await uiLogin(page, SUPER_ADMIN.username, SUPER_ADMIN.password)
      await expect(page.getByTestId('pipeline-flowchart')).toBeVisible()

      // 通过可见侧栏进入设置页
      await page.getByTestId('layout-menu').getByRole('menuitem', { name: '设置', exact: true }).click()
      await expect(page).toHaveURL(/\/settings\/general/)

      await page.getByTestId('pipeline-layout-stepper').click()
      const saved = page.waitForResponse(
        (res) => res.url().includes('/api/settings') && res.request().method() === 'PUT',
      )
      await page.getByTestId('pipeline-layout-save').click()
      expect((await saved).ok()).toBeTruthy()

      // 通过可见侧栏返回排课流程首页
      await page.getByTestId('layout-menu').getByRole('menuitem', { name: '排课流程', exact: true }).click()
      await expect(page).toHaveURL(/\/$/)
      await expect(page.getByTestId('pipeline-stepper')).toBeVisible()
      await expect(page.getByTestId('pipeline-flowchart')).toHaveCount(0)

      await page.reload()
      await expect(page.getByTestId('pipeline-stepper')).toBeVisible()

      // 恢复默认流程图样式
      await page.getByTestId('layout-menu').getByRole('menuitem', { name: '设置', exact: true }).click()
      await expect(page).toHaveURL(/\/settings\/general/)
      await page.getByTestId('pipeline-layout-flowchart').click()
      const restored = page.waitForResponse(
        (res) => res.url().includes('/api/settings') && res.request().method() === 'PUT',
      )
      await page.getByTestId('pipeline-layout-save').click()
      expect((await restored).ok()).toBeTruthy()

      expect(errors).toEqual([])
    } finally {
      await apiCall(api, token, 'put', '/settings', { 'ui.pipeline.layout': 'flowchart' })
      await api.dispose()
    }
  })

  test('普通教师访问首页展示教师工作台，无流程总控台、无返航条且无 403 请求', async ({ page }) => {
    const api = await newContext()
    const errors = trackBrowserErrors(page)
    const suffix = Math.random().toString(36).slice(2, 8)
    const forbiddenOrPipelineCalls: string[] = []

    page.on('response', (res) => {
      if (res.status() === 403 || res.url().includes('/api/onboarding/pipeline')) {
        forbiddenOrPipelineCalls.push(`${res.status()} ${res.url()}`)
      }
    })

    try {
      const token = await apiLogin(api)
      const teacher = await apiCall(api, token, 'post', '/teachers', {
        name: `李老师${suffix}`,
        employeeNo: `TH-${suffix}`,
      })
      const username = `teacher_${suffix}`
      await createAccount(api, {
        username,
        displayName: `李老师${suffix}`,
        password: 'teacher123',
        roles: ['teacher'],
        teacherId: teacher.id,
        token,
      })

      await uiLogin(page, username, 'teacher123')
      await expect(page.getByTestId('pipeline-context-bar')).toHaveCount(0)

      // 通过可见侧栏进入「排课流程」（即 `/`）
      await page.getByTestId('layout-menu').getByRole('menuitem', { name: '排课流程', exact: true }).click()
      await expect(page).toHaveURL(/\/$/)

      const teacherHome = page.getByTestId('teacher-home')
      await expect(teacherHome).toBeVisible()
      await expect(teacherHome.getByTestId('teacher-action-timetable')).toBeVisible()
      await expect(teacherHome.getByTestId('teacher-action-substitution')).toBeVisible()
      await expect(page.getByTestId('pipeline-flowchart')).toHaveCount(0)
      await expect(page.getByTestId('pipeline-context-bar')).toHaveCount(0)
      await expect(page.getByText('还差什么')).toHaveCount(0)
      await expect(page.getByText('后端服务')).toHaveCount(0)

      expect(forbiddenOrPipelineCalls).toEqual([])
      expect(errors).toEqual([])
    } finally {
      await api.dispose()
    }
  })
})
