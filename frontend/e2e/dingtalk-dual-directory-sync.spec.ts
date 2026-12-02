import { expect, test } from '@playwright/test'
import type { APIRequestContext } from '@playwright/test'
import {
  apiCall,
  apiLogin,
  createAccount,
  newContext,
  pickOption,
  pickOptionContaining,
  trackBrowserErrors,
  uiLogin,
} from './helpers'

const NOTIFICATION_TOAST = '测试工作通知已发送至'

/**
 * 票 05 验收：钉钉双通讯录完整闭环。
 *
 * 从默认落地页 `/` 通过左侧可见导航进入设置，依次验证：
 * ① 内部教职工预演展示匹配依据、多候选同名不被「全部合并同名教师」误合并并确认导入；
 * ② 「发送测试通知」得到成功反馈；
 * ③ 选择目标学期预演家校通讯录（正常班主任 + 缺失班主任黄色提醒）并确认，
 *    最后在「数据管理 → 行政班」和首页排课流程总控台核对年级、人数与班主任生效。
 *
 * e2e profile 使用确定性 FakeDingTalkClient；种子端点只在
 * paiban.integration.dingtalk.fake=true 时注册。
 */
test('钉钉双通讯录：内部预演匹配依据、工作通知探针与家校同步验收', async ({ page }) => {
  const api: APIRequestContext = await newContext()
  const token = await apiLogin(api)
  const suffix = Math.random().toString(36).slice(2, 8)
  const browserErrors = trackBrowserErrors(page)
  const username = `e2e_dingtalk_${suffix}`
  const password = 'admin123'
  const classOneName = `E2E一年级1班${suffix}`
  const classTwoName = `E2E一年级2班${suffix}`
  const homeroomTeacherName = `家校班主任${suffix}`
  let targetSemesterId = -1
  let targetSemesterName = ''

  await page.setViewportSize({ width: 1440, height: 900 })

  // ---------- 准备：fake 目录 + 本地教师 ----------
  await apiCall(api, token, 'post', '/e2e/dingtalk/reset')
  // 共享库后续的 dingtalk-sync.spec 仍需要默认张三/李四处于「可新增」状态，
  // 本用例清空默认用户、只播种自己的用户，finally 的 reset 会恢复默认目录。
  await apiCall(api, token, 'post', '/e2e/dingtalk/clear-users')
  await apiCall(api, token, 'put', '/integrations/dingtalk/config', {
    enabled: true,
    appKey: 'e2e-app-key',
    appSecret: 'e2e-app-secret',
    agentId: '1000',
    syncStrategy: 'local',
  })

  const matchingTeacher = await apiCall(api, token, 'post', '/teachers', {
    name: `匹配依据老师${suffix}`,
    employeeNo: `MATCH-${suffix}`,
  })
  for (let index = 0; index < 2; index += 1) {
    await apiCall(api, token, 'post', '/teachers', {
      name: `多候选同名${suffix}`,
    })
  }
  await apiCall(api, token, 'post', '/teachers', {
    name: `单候选同名${suffix}`,
  })
  const notificationTeacher = await apiCall(api, token, 'post', '/teachers', {
    name: `通知老师${suffix}`,
    dingtalkUserId: `dd-notify-${suffix}`,
  })
  await apiCall(api, token, 'post', '/teachers', {
    name: homeroomTeacherName,
    dingtalkUserId: `dd-homeroom-${suffix}`,
  })

  for (const user of [
    {
      userId: `dd-match-${suffix}`,
      name: `匹配依据老师${suffix}`,
      jobNumber: `MATCH-${suffix}`,
    },
    { userId: `dd-multi-${suffix}`, name: `多候选同名${suffix}` },
    { userId: `dd-single-${suffix}`, name: `单候选同名${suffix}` },
    {
      userId: `dd-notify-${suffix}`,
      name: `通知老师${suffix}`,
    },
  ]) {
    await apiCall(api, token, 'post', '/e2e/dingtalk/users', user)
  }

  await createAccount(api, {
    username,
    displayName: `通知老师${suffix}`,
    password,
    roles: ['super_admin'],
    teacherId: notificationTeacher.id,
    token,
  })

  try {
    // ---------- 从默认落地页经可见导航进入设置 ----------
    await uiLogin(page, username, password)
    await expect(page).toHaveURL(/\/$/)
    await expect(page.getByTestId('pipeline-flowchart')).toBeVisible()

    await page.getByTestId('layout-menu').getByRole('menuitem', { name: '设置', exact: true }).click()
    await expect(page).toHaveURL(/\/settings\/general/)

    const card = page.locator('#dingtalk-integration')
    await expect(card).toBeVisible()

    // ---------- 内部通讯录预演 ----------
    const [previewResponse] = await Promise.all([
      page.waitForResponse(
        (response) =>
          response.request().method() === 'POST' &&
          response.url().includes('/api/integrations/dingtalk/sync/preview'),
      ),
      card.getByTestId('dingtalk-preview').click(),
    ])
    expect(previewResponse.status()).toBe(200)
    const previewBody = await previewResponse.json()

    const preview = card.locator('.org-sync-preview')
    await expect(preview).toBeVisible()
    const rows = preview.locator('.groups .el-table__body tr')

    // 工号命中：匹配依据必须显示「匹配工号」。
    const matchRow = rows.filter({ hasText: `匹配依据老师${suffix}` })
    await expect(matchRow).toHaveCount(1)
    await expect(matchRow.getByTestId('dingtalk-match-basis')).toHaveText('匹配工号')

    // 两个本地同名候选 → 默认跳过，且「全部合并同名教师」不得替用户做选择。
    const multiRow = rows.filter({ hasText: `多候选同名${suffix}` })
    await expect(multiRow).toHaveCount(1)
    await expect(multiRow.locator('.decision .el-select').first()).toContainText('本次跳过')

    // 单候选同名 → 默认跳过，允许批量合并。
    const singleRow = rows.filter({ hasText: `单候选同名${suffix}` })
    await expect(singleRow).toHaveCount(1)
    await expect(singleRow.locator('.decision .el-select').first()).toContainText('本次跳过')

    await preview.getByTestId('dingtalk-merge-all').click()
    await expect(singleRow.locator('.decision .el-select').first()).toContainText('合并到同名教师')
    await expect(multiRow.locator('.decision .el-select').first()).toContainText('本次跳过')
    await expect(preview.getByText('多候选同名需逐条选择')).toBeVisible()

    // 共享 E2E 库里可能已有其他用例留下的停用候选；本用例逐个取消，只验证导入路径。
    const deactivationAccountIds: number[] = (previewBody.deactivations ?? []).map(
      (item: { accountId: number }) => item.accountId,
    )
    for (const accountId of deactivationAccountIds) {
      await preview.getByTestId(`dingtalk-deactivate-checkbox-${accountId}`).click()
    }
    await expect(preview.getByTestId('dingtalk-deactivation-tag')).toContainText('将停用 0')

    const [confirmResponse] = await Promise.all([
      page.waitForResponse(
        (response) =>
          response.request().method() === 'POST' &&
          response.url().includes('/api/integrations/dingtalk/sync/confirm'),
      ),
      preview.getByTestId('dingtalk-confirm').click(),
    ])
    expect(confirmResponse.status()).toBe(200)
    await expect(preview).toHaveCount(0)
    await expect(card.locator('.sync-result')).toBeVisible()

    // 工号命中的教师拿到钉钉绑定；单候选同名被合并。
    const teachersAfterImport = await apiCall(api, token, 'get', '/teachers')
    const matchedTeacher = teachersAfterImport.find(
      (teacher: any) => teacher.id === matchingTeacher.id,
    )
    expect(matchedTeacher?.dingtalkUserId).toBe(`dd-match-${suffix}`)

    // ---------- 工作通知探针 ----------
    const [notificationResponse] = await Promise.all([
      page.waitForResponse(
        (response) =>
          response.request().method() === 'POST' &&
          response.url().includes('/api/integrations/dingtalk/test-notification'),
      ),
      card.getByTestId('dingtalk-test-notification').click(),
    ])
    expect(notificationResponse.status()).toBe(200)
    expect((await notificationResponse.json()).success).toBe(true)
    await expect(
      page.locator('.el-message').filter({ hasText: NOTIFICATION_TOAST }),
    ).toBeVisible()

    // ---------- 家校通讯录：专用目标学期 ----------
    // 只新建专用学期，不改全局 current：全量套件并行时其他 spec 会切换 current，
    // 本用例在班级页/家校弹窗/总控台都显式选择目标学期，避免互相污染。
    const createdTargetSemester = await apiCall(api, token, 'post', '/semesters', {
      name: `E2E双通讯录学期${suffix}`,
      startDate: '2025-09-01',
      endDate: '2026-01-20',
    })
    targetSemesterId = createdTargetSemester.id
    targetSemesterName = createdTargetSemester.name

    await apiCall(api, token, 'post', '/e2e/dingtalk/home-school', {
      departments: [
        {
          deptId: 7001,
          name: `E2E小学部${suffix}`,
          deptType: 'PERIOD',
        },
        {
          deptId: 7101,
          name: `E2E一年级${suffix}`,
          deptType: 'GRADE',
          parentDeptId: 7001,
        },
        {
          deptId: 7111,
          name: classOneName,
          deptType: 'CLASS',
          parentDeptId: 7101,
        },
        {
          deptId: 7112,
          name: classTwoName,
          deptType: 'CLASS',
          parentDeptId: 7101,
        },
      ],
      rosters: [
        {
          classDeptId: 7111,
          studentCount: 41,
          headTeacherUserIds: [`dd-homeroom-${suffix}`],
        },
        {
          classDeptId: 7112,
          studentCount: 38,
          headTeacherUserIds: [`dd-missing-${suffix}`],
        },
      ],
    })

    const [homeSchoolPreviewResponse] = await Promise.all([
      page.waitForResponse(
        (response) =>
          response.request().method() === 'POST' &&
          response.url().includes('/api/integrations/dingtalk/home-school/sync/preview'),
      ),
      card.getByTestId('dingtalk-home-school-preview').click(),
    ])
    expect(homeSchoolPreviewResponse.status()).toBe(200)

    const dialog = page.getByTestId('home-school-dialog')
    await expect(dialog).toBeVisible()
    const semesterSelect = dialog.getByTestId('home-school-semester')
    if (!((await dialog.textContent()) ?? '').includes(targetSemesterName)) {
      const [switchResponse] = await Promise.all([
        page.waitForResponse(
          (response) =>
            response.request().method() === 'POST' &&
            response.url().includes('/api/integrations/dingtalk/home-school/sync/preview'),
        ),
        pickOption(dialog, 'home-school-semester', targetSemesterName),
      ])
      expect(switchResponse.status()).toBe(200)
    }
    await expect(semesterSelect).toContainText(targetSemesterName)

    const homeSchoolRows = dialog.locator('.home-school-preview .el-table__body tr')
    const classOneRow = homeSchoolRows.filter({ hasText: classOneName })
    await expect(classOneRow).toHaveCount(1)
    await expect(classOneRow).toContainText('41')
    await expect(classOneRow).toContainText(homeroomTeacherName)

    const classTwoRow = homeSchoolRows.filter({ hasText: classTwoName })
    await expect(classTwoRow).toHaveCount(1)
    await expect(classTwoRow).toContainText('38')
    await expect(classTwoRow.getByTestId('home-school-head-teacher-warning')).toHaveText(
      '班主任尚未导入本地教师库',
    )

    const [homeSchoolConfirmResponse] = await Promise.all([
      page.waitForResponse(
        (response) =>
          response.request().method() === 'POST' &&
          response.url().includes('/api/integrations/dingtalk/home-school/sync/confirm'),
      ),
      dialog.getByTestId('home-school-confirm').click(),
    ])
    expect(homeSchoolConfirmResponse.status()).toBe(200)
    await expect(dialog.getByTestId('home-school-result')).toContainText('同步完成')

    await dialog.locator('.el-dialog__headerbtn').click()
    await expect(dialog).toBeHidden()

    // ---------- 数据管理 → 行政班：人数与班主任落库 ----------
    await page.getByTestId('layout-menu').getByRole('menuitem', { name: '数据管理', exact: true }).click()
    await expect(page).toHaveURL(/\/data\//)
    await page.getByRole('link', { name: '行政班', exact: true }).click()
    await expect(page).toHaveURL(/\/data\/classes/)

    // 共享库的 current 可能被其他 spec 切走；在页内显式选回目标学期。
    // 目标学期若已被自动设为 current，选项文案会带「（当前）」后缀，因此用包含匹配。
    await pickOptionContaining(
      page.locator('body'),
      'classes-semester-select',
      targetSemesterName,
    )

    const classRows = page.locator('.el-card .el-table__body tr')
    const classOne = classRows.filter({ hasText: classOneName })
    await expect(classOne).toHaveCount(1)
    await expect(classOne.locator('td').nth(2)).toContainText(homeroomTeacherName)
    await expect(classOne.locator('td').nth(3)).toContainText('41')

    const classTwo = classRows.filter({ hasText: classTwoName })
    await expect(classTwo).toHaveCount(1)
    await expect(classTwo.locator('td').nth(2)).toContainText('—')
    await expect(classTwo.locator('td').nth(3)).toContainText('38')

    // ---------- 首页排课流程总控台：组织与教师节点反映同步结果 ----------
    await page.getByTestId('layout-menu').getByRole('menuitem', { name: '排课流程', exact: true }).click()
    await expect(page).toHaveURL(/\/$/)

    // 总控台会记住上次选中的学期；显式切回目标学期（含「（当前）」后缀也匹配）。
    await pickOptionContaining(
      page.locator('body'),
      'pipeline-semester-select',
      targetSemesterName,
    )

    const orgNode = page.getByTestId('pipeline-subnode-org-teachers')
    await expect(orgNode).toBeVisible()
    await expect(orgNode).toContainText('1 年级')
    await expect(orgNode).toContainText('2 班')

    // 首页展示之外，再直接核对目标学期落库的人数与班主任外键。
    const semesterClasses = await apiCall(api, token, 'get', '/classes', undefined, {
      semesterId: targetSemesterId,
    })
    const storedClassOne = semesterClasses.find((item: any) => item.name === classOneName)
    const storedClassTwo = semesterClasses.find((item: any) => item.name === classTwoName)
    expect(storedClassOne?.studentCount).toBe(41)
    expect(storedClassOne?.headTeacherId).not.toBeNull()
    expect(storedClassTwo?.studentCount).toBe(38)
    // 后端对空班主任字段按 NON_NULL 序列化时不会出现该键，统一按空值断言。
    expect(storedClassTwo?.headTeacherId ?? null).toBeNull()

    expect(browserErrors).toEqual([])
  } finally {
    await apiCall(api, token, 'put', '/integrations/dingtalk/config', { enabled: false }).catch(
      () => undefined,
    )
    await apiCall(api, token, 'post', '/e2e/dingtalk/reset').catch(() => undefined)
    await api.dispose()
  }
})
