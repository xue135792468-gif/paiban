import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, expect, it, vi } from 'vitest'
import TeachingMatrixView from './TeachingMatrixView.vue'

const http = vi.hoisted(() => ({ get: vi.fn(), post: vi.fn(), delete: vi.fn() }))
const mockRoute = vi.hoisted(() => ({ query: {} as Record<string, string> }))
vi.mock('@/api/http', () => ({ http }))
vi.mock('vue-router', async (importOriginal) => {
  const actual = await importOriginal<typeof import('vue-router')>()
  return {
    ...actual,
    useRoute: () => mockRoute,
  }
})

beforeEach(() => {
  http.get.mockReset()
  http.post.mockReset()
  http.delete.mockReset()
  mockRoute.query = {}
})

it('confirms the assignment impact and offers the exact deletion batch for immediate undo', async () => {
  let present = true
  const assignment = {
    id: 30, classId: 3, courseId: 4, teacherId: 5, teacherName: '张老师', weeklyLessons: 4, active: true,
  }
  const responses: Record<string, unknown> = {
    '/semesters': [{ id: 1, name: '春季', active: true, current: true }],
    '/grades': [{ id: 2, name: '八年级', active: true }],
    '/classes': [{ id: 3, name: '八（1）班', gradeId: 2, studentCount: 42, headTeacherName: '李老师' }],
    '/courses': [{ id: 4, name: '语文', weeklyHours: 5, active: true }],
    '/teachers/options': [{ id: 5, name: '张老师' }],
    '/assignments/30/delete-impact': {
      label: '八（1）班 · 语文', canDelete: true, canDisable: false, draftRefs: 2,
      cascadeAssignments: 0, cascadeClasses: 0,
    },
  }
  http.get.mockImplementation(async (url: string) => ({ data: url === '/assignments' ? (present ? [assignment] : []) : responses[url] }))
  http.delete.mockImplementation(async () => {
    present = false
    return { data: { batchId: 'delete-30', deletedCount: 1 } }
  })
  http.post.mockImplementation(async () => {
    present = true
    return { data: { batchId: 'delete-30', restoredCount: 1 } }
  })
  const wrapper = mount(TeachingMatrixView, { global: { plugins: [ElementPlus] } })
  await flushPromises()
  const existing = 'button[aria-label="八（1）班 · 语文 · 张老师"]'
  expect(wrapper.get(existing).text()).toContain('4 节/周')
  await wrapper.get(existing).trigger('click')
  await flushPromises()
  await wrapper.findAll('button').find((button) => button.text() === '删除')?.trigger('click')
  await flushPromises()

  expect(http.get).toHaveBeenCalledWith('/assignments/30/delete-impact')
  expect(http.delete).not.toHaveBeenCalled()
  await wrapper.get('[data-testid="delete-impact-delete"]').trigger('click')
  await flushPromises()
  expect(wrapper.find(existing).exists()).toBe(false)
  const undo = wrapper.get('[role="status"]').findAll('button').find((button) => button.text() === '撤销')
  await undo?.trigger('click')
  await flushPromises()
  expect(http.post).toHaveBeenCalledWith('/recent-deletions/delete-30/restore')
  expect(wrapper.get(existing).text()).toContain('张老师')
  wrapper.unmount()
})

it('shows placeholder badge and banner, and opens ReplacePlaceholderDialog to batch replace', async () => {
  let replaced = false
  const responses: Record<string, unknown> = {
    '/semesters': [{ id: 1, name: '春季', active: true, current: true }],
    '/grades': [{ id: 2, name: '八年级', active: true }],
    '/classes': [{ id: 3, name: '八（1）班', gradeId: 2, studentCount: 42, headTeacherName: '张老师' }],
    '/courses': [{ id: 4, name: '信息科技', weeklyHours: 2, active: true }],
    '/teachers/options': [
      { id: 5, name: '张老师', subject: '语文', placeholder: false },
      { id: 9, name: '信息技术', subject: null, placeholder: true },
    ],
  }
  http.get.mockImplementation(async (url: string) => ({
    data:
      url === '/assignments'
        ? [
            {
              id: 31,
              classId: 3,
              courseId: 4,
              teacherId: replaced ? 5 : 9,
              teacherName: replaced ? '张老师' : '信息技术',
              weeklyLessons: 2,
              active: true,
            },
          ]
        : responses[url],
  }))
  http.post.mockImplementation(async (url: string) => {
    if (url === '/teaching-matrix/replace-placeholder') {
      replaced = true
      return {
        data: {
          updatedCount: 1,
          placeholderTeacherId: 9,
          placeholderTeacherName: '信息技术',
          targetTeacherId: 5,
          targetTeacherName: '张老师',
        },
      }
    }
    return { data: {} }
  })

  const wrapper = mount(TeachingMatrixView, { global: { plugins: [ElementPlus] } })
  await flushPromises()

  const cellBtn = wrapper.get('button[aria-label="八（1）班 · 信息科技 · 信息技术"]')
  expect(cellBtn.text()).toContain('占位')
  expect(wrapper.text()).toContain('批量替换占位教师')

  await wrapper.findAll('button').find((b) => b.text() === '批量替换占位教师')!.trigger('click')
  await flushPromises()

  const dialog = wrapper.getComponent({ name: 'ReplacePlaceholderDialog' })
  const selects = dialog.findAllComponents({ name: 'ElSelect' })
  selects[1].vm.$emit('update:modelValue', 5)
  await flushPromises()
  await dialog.findAll('button').find((b) => b.text() === '确认替换')!.trigger('click')
  await flushPromises()

  expect(http.post).toHaveBeenCalledWith('/teaching-matrix/replace-placeholder', {
    semesterId: 1,
    gradeId: 2,
    placeholderTeacherId: 9,
    targetTeacherId: 5,
  })
  expect(wrapper.get('button[aria-label="八（1）班 · 信息科技 · 张老师"]').text()).not.toContain('占位')
  expect(wrapper.text()).not.toContain('批量替换占位教师')
  wrapper.unmount()
})

it('applies semesterId, gradeId, classId, and highlightTeacherId from route query', async () => {
  mockRoute.query = { semesterId: '2', gradeId: '20', classId: '31', highlightTeacherId: '9' }
  http.get.mockImplementation(async (url: string, config?: { params?: { semesterId?: number } }) => {
    if (url === '/semesters') {
      return {
        data: [
          { id: 1, name: '秋季', active: true, current: true },
          { id: 2, name: '春季', active: true, current: false },
        ],
      }
    }
    if (url === '/grades') {
      expect(config?.params?.semesterId).toBe(2)
      return {
        data: [
          { id: 10, name: '七年级', active: true },
          { id: 20, name: '八年级', active: true },
        ],
      }
    }
    if (url === '/classes') {
      return {
        data: [
          { id: 30, name: '八（1）班', gradeId: 20, studentCount: 40, headTeacherName: null },
          { id: 31, name: '八（2）班', gradeId: 20, studentCount: 41, headTeacherName: null },
        ],
      }
    }
    if (url === '/courses') {
      return { data: [{ id: 4, name: '信息科技', weeklyHours: 2, active: true }] }
    }
    if (url === '/teachers/options') {
      return { data: [{ id: 9, name: '信息技术', placeholder: true }] }
    }
    if (url === '/assignments') {
      return {
        data: [
          { id: 101, classId: 31, courseId: 4, teacherId: 9, teacherName: '信息技术', weeklyLessons: 2, active: true },
        ],
      }
    }
    return { data: [] }
  })

  const wrapper = mount(TeachingMatrixView, { global: { plugins: [ElementPlus] } })
  await flushPromises()

  const highlightedRows = wrapper.findAll('tr.is-highlighted-row')
  expect(highlightedRows).toHaveLength(1)
  expect(highlightedRows[0].text()).toContain('八（2）班')
  const highlightedCell = wrapper.get('button.is-highlighted-cell')
  expect(highlightedCell.attributes('aria-label')).toBe('八（2）班 · 信息科技 · 信息技术')
  wrapper.unmount()
})

it('provides a list-view button routing to /data/assignments', async () => {
  http.get.mockImplementation(async (url: string) => {
    if (url === '/semesters') return { data: [{ id: 1, name: '春季', active: true, current: true }] }
    if (url === '/grades') return { data: [{ id: 2, name: '八年级', active: true }] }
    return { data: [] }
  })
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/data/teaching-matrix', component: TeachingMatrixView },
      { path: '/data/assignments', component: { template: '<div />' } },
    ],
  })
  await router.push('/data/teaching-matrix')
  await router.isReady()

  const wrapper = mount(TeachingMatrixView, { global: { plugins: [router, ElementPlus] } })
  await flushPromises()

  const listBtn = wrapper
    .find('.matrix-actions')
    .findAll('button')
    .find((btn) => btn.text().includes('列表视图'))
  expect(listBtn).toBeTruthy()
  await listBtn!.trigger('click')
  await flushPromises()

  expect(router.currentRoute.value.path).toBe('/data/assignments')
  wrapper.unmount()
})
