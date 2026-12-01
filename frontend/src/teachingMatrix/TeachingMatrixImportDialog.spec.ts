import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { expect, it, vi } from 'vitest'
import TeachingMatrixImportDialog from './TeachingMatrixImportDialog.vue'
import type { MatrixReport } from './importApi'

const http = vi.hoisted(() => ({ post: vi.fn() }))
vi.mock('@/api/http', () => ({ http }))

it('requires a preview of the completed hours before permitting commit', async () => {
  const counts = { created: 1, updated: 0, unchanged: 0 }
  const initial: MatrixReport = {
    summary: { classes: counts, assignments: counts, teachers: counts, courses: counts },
    courses: [{ name: '数学', action: 'CREATE', defaultHours: null, effectiveHours: null, missingHours: true }],
    teachers: [{ name: '张老师', action: 'CREATE' }],
    rows: [], errors: [], warnings: [],
  }
  const updated = { ...initial, previewKey: 'verified-plan', courses: [{ ...initial.courses[0], effectiveHours: 5, missingHours: false }] }
  http.post.mockResolvedValueOnce({ status: 200, data: initial })
    .mockResolvedValueOnce({ status: 200, data: updated })
    .mockResolvedValueOnce({ status: 409, data: { message: '请重新预演' } })
    .mockResolvedValueOnce({ status: 200, data: { ...updated, previewKey: 'rechecked-plan' } })
    .mockResolvedValueOnce({ status: 200, data: updated })
  const dialog = mount(TeachingMatrixImportDialog, {
    global: { plugins: [ElementPlus] },
    props: { context: { semesterId: 1, gradeId: 2 }, target: '春季 · 八年级' },
  })
  await flushPromises()
  const file = dialog.get('input[type=file]')
  Object.defineProperty(file.element, 'files', { value: [new File(['data'], '任课表.xlsx')] })
  await file.trigger('change')
  const button = (name: string) => {
    const match = dialog.findAll('button').find((item) => item.text() === name)
    if (!match) throw new Error(`找不到按钮 ${name}`)
    return match
  }
  await button('预演').trigger('click')
  await flushPromises()
  expect(dialog.text()).toContain('待填写周课时数')
  expect(button('确认导入').attributes('disabled')).toBeDefined()
  await dialog.get('input[inputmode=numeric]').setValue('5')
  expect(button('确认导入').attributes('disabled')).toBeDefined()
  await button('更新预演').trigger('click')
  await flushPromises()
  expect(button('确认导入').attributes('disabled')).toBeUndefined()
  await button('确认导入').trigger('click')
  await flushPromises()
  expect(dialog.text()).toContain('请重新预演')
  expect(dialog.emitted('imported')).toBeUndefined()
  expect(button('确认导入').attributes('disabled')).toBeDefined()
  await button('更新预演').trigger('click')
  await flushPromises()
  await button('确认导入').trigger('click')
  await flushPromises()
  expect(http.post.mock.calls
    .filter(([url]) => url === '/assignments/matrix/import/commit')
    .map(([, form]) => (form as FormData).get('previewKey')))
    .toEqual(['verified-plan', 'rechecked-plan'])
  expect(dialog.emitted('imported')).toHaveLength(1)
  dialog.unmount()
})

it('blocks commit until suspected placeholders are resolved and re-previewed', async () => {
  http.post.mockReset()
  const counts = { created: 1, updated: 0, unchanged: 0 }
  const initial: MatrixReport = {
    summary: { classes: counts, teachers: counts, courses: counts, assignments: counts },
    teachers: [{ name: '信息技术', action: 'CREATE', placeholder: false }],
    courses: [{ name: '信息科技', action: 'CREATE', defaultHours: null, effectiveHours: 2, missingHours: false }],
    rows: [
      {
        row: 2,
        className: '八（1）班',
        studentCount: 40,
        headTeacher: null,
        action: 'CREATE',
        assignments: [{ course: '信息科技', teacher: '信息技术', weeklyLessons: 2, action: 'CREATE' }],
      },
    ],
    errors: [],
    warnings: [],
    suspectedPlaceholders: [
      {
        rawName: '信息技术',
        courses: ['信息科技'],
        classCount: 1,
        reason: '与课程「信息科技」高度重合',
        resolved: false,
        resolutionAction: null,
        resolvedTeacherId: null,
        resolvedTeacherName: null,
      },
    ],
    previewKey: null,
  }
  const resolvedReport: MatrixReport = {
    ...initial,
    previewKey: 'placeholder-resolved-key',
    teachers: [{ name: '王信息', action: 'CREATE', placeholder: false }],
    suspectedPlaceholders: [
      {
        ...initial.suspectedPlaceholders![0],
        resolved: true,
        resolutionAction: 'REPLACE_NEW',
        resolvedTeacherName: '王信息',
      },
    ],
  }

  http.post
    .mockResolvedValueOnce({ status: 200, data: initial })
    .mockResolvedValueOnce({ status: 200, data: resolvedReport })
    .mockResolvedValueOnce({ status: 200, data: resolvedReport })

  const dialog = mount(TeachingMatrixImportDialog, {
    global: { plugins: [ElementPlus] },
    props: {
      context: { semesterId: 1, gradeId: 2 },
      target: '春季 · 八年级',
      teachers: [{ id: 8, name: '张真实', placeholder: false }],
    },
  })
  await flushPromises()
  expect(dialog.text()).toContain('双工作表')

  const file = dialog.get('input[type=file]')
  Object.defineProperty(file.element, 'files', { value: [new File(['data'], '双表.xlsx')] })
  await file.trigger('change')

  const button = (name: string) => {
    const match = dialog.findAll('button').find((item) => item.text() === name)
    if (!match) throw new Error(`找不到按钮 ${name}`)
    return match
  }

  await button('预演').trigger('click')
  await flushPromises()
  expect(dialog.text()).toContain('疑似占位教师')
  expect(dialog.text()).toContain('信息技术')
  expect(button('确认导入').attributes('disabled')).toBeDefined()
  expect(button('更新预演').attributes('disabled')).toBeDefined()

  await dialog.get('input[type="radio"][value="REPLACE_NEW"]').setValue(true)
  await flushPromises()
  await dialog.get('input[placeholder="输入新真实教师姓名"]').setValue('王信息')
  await flushPromises()

  expect(button('更新预演').attributes('disabled')).toBeUndefined()
  expect(button('确认导入').attributes('disabled')).toBeDefined()

  await button('更新预演').trigger('click')
  await flushPromises()

  const previewForm = http.post.mock.calls[1][1] as FormData
  const sentOptions = JSON.parse(await (previewForm.get('options') as Blob).text())
  expect(sentOptions.teacherResolutions).toEqual({
    信息技术: { action: 'REPLACE_NEW', teacherName: '王信息' },
  })
  expect(button('确认导入').attributes('disabled')).toBeUndefined()

  // Changing resolution after preview makes it dirty and blocks commit again
  await dialog.get('input[type="radio"][value="KEEP_AS_PLACEHOLDER"]').setValue(true)
  await flushPromises()
  expect(button('确认导入').attributes('disabled')).toBeDefined()

  // Switch back to the previewed resolution -> no longer dirty, can commit
  await dialog.get('input[type="radio"][value="REPLACE_NEW"]').setValue(true)
  await flushPromises()
  expect(button('确认导入').attributes('disabled')).toBeUndefined()

  await button('确认导入').trigger('click')
  await flushPromises()
  expect(dialog.emitted('imported')).toHaveLength(1)
  dialog.unmount()
})
