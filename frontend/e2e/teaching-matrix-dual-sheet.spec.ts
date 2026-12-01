import { expect, test } from '@playwright/test'
import { apiCall, apiLogin, newContext, SUPER_ADMIN, trackBrowserErrors, uiLogin } from './helpers'
import { buildWorkbookXlsx } from './xlsx'

test('双工作表任课表预演支持占位教师双路径与批量替换闭环', async ({ page }, testInfo) => {
  const api = await newContext()
  const errors = trackBrowserErrors(page)
  const suffix = Math.random().toString(36).slice(2, 8)
  const grade1Name = `七年级${suffix}`
  const grade2Name = `八年级${suffix}`
  const realTeacher1 = `张真实${suffix}`
  const realTeacher2 = `王信息${suffix}`
  const course1 = `语文${suffix}`
  const course2 = `信息科技${suffix}`

  const record = async (step: string) => {
    await testInfo.attach(`${step}.png`, {
      body: await page.screenshot({ animations: 'disabled', fullPage: true }),
      contentType: 'image/png',
    })
  }

  const dualSheetBuffer = () =>
    buildWorkbookXlsx([
      {
        name: '各科课时统计',
        merges: ['A1:D1'],
        rows: [
          ['2026学年第一学期 各科周课时统计（单位：节/周）'],
          ['班级', course1, course2, '每周总节数'],
          ['1', '5', '2', '7'],
          ['合计', '5', '2', '7'],
        ],
      },
      {
        name: '各班级教师任课表',
        rows: [
          ['班级', '人数', '班主任', course1, course2],
          ['1', '42', realTeacher1, realTeacher1, '信息技术'],
        ],
      },
    ])

  try {
    const token = await apiLogin(api)
    const semester = await apiCall(api, token, 'post', '/semesters', {
      name: `双表验收${suffix}`,
      startDate: '2031-09-01',
      endDate: '2032-01-20',
    })
    const semesterId: number = semester.id
    await apiCall(api, token, 'post', `/semesters/${semesterId}/set-current`)
    await apiCall(api, token, 'post', `/semesters/${semesterId}/periods/default`, {
      morningCount: 4,
      afternoonCount: 4,
      eveningCount: 0,
    })
    const grade1 = await apiCall(api, token, 'post', '/grades', { name: grade1Name, sortOrder: 1 }, { semesterId })
    const grade2 = await apiCall(api, token, 'post', '/grades', { name: grade2Name, sortOrder: 2 }, { semesterId })
    await apiCall(api, token, 'post', '/teachers', { name: realTeacher1, employeeNo: `DS1-${suffix}` })
    await apiCall(api, token, 'post', '/teachers', { name: realTeacher2, employeeNo: `DS2-${suffix}` })

    await uiLogin(page, SUPER_ADMIN.username, SUPER_ADMIN.password)
    await page.getByRole('menuitem', { name: '数据管理', exact: true }).click()
    await page.getByRole('navigation', { name: '排课输入' }).getByRole('link', { name: '任课表' }).click()
    const matrix = page.getByRole('region', { name: '任课表', exact: true })
    await expect(matrix.getByText('这个年级还没有行政班')).toBeVisible()

    // 路径 1：上传双 Sheet → 预演识别「信息技术」→ 当场替换为已有真实教师 → 更新预演 → 确认导入
    await matrix.getByRole('button', { name: '导入', exact: true }).click()
    const upload = page.getByRole('dialog', { name: '导入任课表 Excel' })
    await upload.getByLabel('选择 Excel 文件').setInputFiles({
      name: '双工作表任课表.xlsx',
      mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
      buffer: dualSheetBuffer(),
    })
    await upload.getByRole('button', { name: '预演', exact: true }).click()

    const placeholderCard = upload.getByTestId('placeholder-item-信息技术')
    await expect(placeholderCard).toBeVisible()
    await expect(upload.getByText('待填写周课时数')).toHaveCount(0)
    await expect(upload.getByRole('row', { name: new RegExp(`${grade1Name}（1）班`) })).toContainText(`${course2} · 信息技术 · 2 节`)
    await expect(upload.getByRole('button', { name: '确认导入' })).toBeDisabled()

    await placeholderCard.locator('.el-select').click()
    const existingTeacherDropdown = page.locator('.el-select-dropdown:visible').last()
    const targetOption = existingTeacherDropdown.getByText(realTeacher2, { exact: true }).first()
    await expect(targetOption).toBeVisible()
    await targetOption.evaluate((el) => (el as HTMLElement).click())
    await expect(existingTeacherDropdown).toBeHidden()

    await upload.getByRole('button', { name: '更新预演' }).click()
    await expect(upload.getByRole('button', { name: '确认导入' })).toBeEnabled()
    await record('01-path1-resolved-preview')
    await upload.getByRole('button', { name: '确认导入' }).click()
    await expect(upload).toBeHidden()

    const class1Name = `${grade1Name}（1）班`
    await expect(matrix.getByRole('button', { name: `${class1Name} · ${course2} · ${realTeacher2}` })).toBeVisible()
    await expect(matrix.getByRole('button', { name: '批量替换占位教师' })).toHaveCount(0)

    // 路径 2：切换至八年级 → 上传双 Sheet → 选择按占位教师先导入 → 核对黄标与提示条 → 一键批量替换为真实教师
    await matrix.locator('label', { hasText: '年级' }).locator('.el-select').click()
    const gradeDropdown = page.locator('.el-select-dropdown:visible').last()
    const grade2Option = gradeDropdown.getByText(grade2Name, { exact: true }).first()
    await expect(grade2Option).toBeVisible()
    await grade2Option.evaluate((el) => (el as HTMLElement).click())
    await expect(gradeDropdown).toBeHidden()
    await expect(matrix.getByText('这个年级还没有行政班')).toBeVisible()

    await matrix.getByRole('button', { name: '导入', exact: true }).click()
    await upload.getByLabel('选择 Excel 文件').setInputFiles({
      name: '双工作表任课表-八年级.xlsx',
      mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
      buffer: dualSheetBuffer(),
    })
    await upload.getByRole('button', { name: '预演', exact: true }).click()
    await expect(placeholderCard).toBeVisible()
    await placeholderCard.getByText('按占位教师先导入', { exact: false }).click()
    await upload.getByRole('button', { name: '更新预演' }).click()
    await expect(upload.getByRole('button', { name: '确认导入' })).toBeEnabled()
    await upload.getByRole('button', { name: '确认导入' }).click()
    await expect(upload).toBeHidden()

    const class2Name = `${grade2Name}（1）班`
    const placeholderCell = matrix.getByRole('button', { name: `${class2Name} · ${course2} · 信息技术` })
    await expect(placeholderCell).toBeVisible()
    await expect(placeholderCell).toContainText('占位')
    await expect(matrix.getByRole('button', { name: '批量替换占位教师' })).toBeVisible()
    await record('02-path2-placeholder-imported')

    // 验证 ?semesterId=&gradeId=&highlightTeacherId= 深链接高亮占位教师单元格
    const teachersList: { id: number; name: string; placeholder?: boolean }[] = await apiCall(
      api,
      token,
      'get',
      '/teachers/options',
    )
    const placeholderTeacher = teachersList.find((item) => item.name === '信息技术')
    expect(placeholderTeacher?.placeholder).toBe(true)
    await page.goto(`/data/teaching-matrix?semesterId=${semesterId}&gradeId=${grade2.id}&highlightTeacherId=${placeholderTeacher!.id}`)
    await expect(matrix.locator('button.is-highlighted-cell')).toContainText('信息技术')

    await matrix.getByRole('button', { name: '批量替换占位教师' }).click()
    const replaceDialog = page.getByRole('dialog', { name: '批量替换占位教师' })
    await expect(replaceDialog).toBeVisible()
    await replaceDialog.locator('.el-select').nth(1).click()
    const replaceDropdown = page.locator('.el-select-dropdown:visible').last()
    const replaceTarget = replaceDropdown.getByText(realTeacher2, { exact: true }).first()
    await expect(replaceTarget).toBeVisible()
    await replaceTarget.evaluate((el) => (el as HTMLElement).click())
    await expect(replaceDropdown).toBeHidden()
    await replaceDialog.getByRole('button', { name: '确认替换' }).click()
    await expect(replaceDialog).toBeHidden()

    await expect(async () => {
      await expect(matrix.getByRole('button', { name: '批量替换占位教师' })).toHaveCount(0)
      await expect(matrix.getByRole('button', { name: `${class2Name} · ${course2} · ${realTeacher2}` })).toBeVisible()
    }).toPass()
    await record('03-path2-replaced')

    // 深链接参数定位校验：直接带 semesterId & gradeId & classId 进入任课表
    const classesInSemester: { id: number; name: string; gradeId: number }[] = await apiCall(
      api,
      token,
      'get',
      '/classes',
      undefined,
      { semesterId },
    )
    const grade2Class = classesInSemester.find((item) => item.gradeId === grade2.id && item.name === class2Name)
    expect(grade2Class).toBeDefined()
    await page.goto(`/data/teaching-matrix?semesterId=${semesterId}&gradeId=${grade1.id}&classId=${classesInSemester.find((c) => c.gradeId === grade1.id)?.id}`)
    await expect(matrix.locator('tr.is-highlighted-row')).toContainText(class1Name)

    expect(errors).toEqual([])
  } finally {
    await api.dispose()
  }
})
