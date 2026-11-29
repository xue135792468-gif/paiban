import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import TimetableView from './TimetableView.vue'
import { useAuthStore } from '@/stores/auth'

const httpMock = vi.hoisted(() => ({ get: vi.fn(), post: vi.fn(), put: vi.fn(), delete: vi.fn() }))
vi.mock('@/api/http', () => ({ http: httpMock }))

async function mountView(
  permissions: string[] = ['timetable:view', 'timetable:view:class', 'scheduling:run', 'export:timetable'],
  user: { teacherId?: number | null; roles?: string[] } = {},
  initialPath = '/workbench/timetable',
) {
  const pinia = createPinia()
  setActivePinia(pinia)
  useAuthStore(pinia).user = {
    id: 1,
    username: 'admin',
    displayName: '管理员',
    enabled: true,
    teacherId: user.teacherId ?? null,
    roles: user.roles ?? [],
    permissions,
  }
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/:pathMatch(.*)*', component: { template: '<div />' } }],
  })
  await router.push(initialPath)
  await router.isReady()
  const wrapper = mount(TimetableView, { global: { plugins: [pinia, router, ElementPlus] } })
  await flushPromises()
  return Object.assign(wrapper, { router })
}

describe('TimetableView 无已发布基线', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/semesters/current') {
        return Promise.resolve({ status: 200, data: { id: 1, name: '测试学期' } })
      }
      if (url === '/timetable/publish-info') {
        return Promise.resolve({
          status: 200,
          data: { published: false, status: 'WITHDRAWN', withdrawnAt: '2026-01-01T00:00:00Z' },
        })
      }
      return Promise.resolve({ status: 200, data: [] })
    })
  })

  it('撤回后显示空态并引导去课表工作台，而不是报错', async () => {
    const wrapper = await mountView()

    expect(wrapper.text()).toContain('当前学期还没有发布课表，可在「课表工作台」发布后再查看。')
    const guide = wrapper.get('[data-testid="empty-state-guide"]')
    expect(guide.text()).toContain('当前学期还没有发布课表，可在「课表工作台」发布后再查看')
    expect(guide.text()).toContain('去课表工作台')
  })

  it('导出属于课表标题行，副标题不重复调代说明', async () => {
    const wrapper = await mountView()
    expect(wrapper.get('[data-testid="timetable-title-actions"]').text()).toContain('导出')
    expect(wrapper.get('[data-testid="timetable-filters"]').text()).not.toContain('导出')
    expect(wrapper.get('.subtitle').text()).toContain('按行政班、教师或全校查看已发布课表')
    expect(wrapper.find('.subtitle').text()).not.toContain('调代生效')
  })

  it('没有当前学期（204）时不请求 /classes，且不抛未捕获异常', async () => {
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/semesters/current') {
        return Promise.resolve({ status: 204, data: '' })
      }
      return Promise.resolve({ status: 200, data: [] })
    })

    const wrapper = await mountView()

    const urls = httpMock.get.mock.calls.map((call) => call[0])
    expect(urls).toContain('/semesters/current')
    expect(urls).not.toContain('/classes')
    expect(wrapper.find('[data-testid="empty-state-guide"]').exists()).toBe(true)
  })
})

describe('TimetableView 老师默认看自己的课表', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/classes') {
        return Promise.resolve({ status: 200, data: [{ id: 3, name: '高一1班' }] })
      }
      if (url === '/teachers/options') {
        return Promise.resolve({
          status: 200,
          data: [
            { id: 7, name: '张老师' },
            { id: 9, name: '李老师' },
          ],
        })
      }
      if (url === '/semesters/current') {
        return Promise.resolve({ status: 200, data: { id: 1, name: '测试学期' } })
      }
      if (url === '/timetable/publish-info') {
        return Promise.resolve({ status: 200, data: { published: true, publishedAt: '2026-01-01' } })
      }
      if (url === '/timetable/school') {
        return Promise.resolve({ status: 200, data: { entries: [] } })
      }
      return Promise.resolve({ status: 200, data: [] })
    })
  })

  it('拿到全校只读权限后仍先落到自己的教师课表，并保留切到全校的入口', async () => {
    const wrapper = await mountView(['timetable:view', 'timetable:view:own', 'substitution:submit'], {
      teacherId: 7,
      roles: ['teacher'],
    })

    const urls = httpMock.get.mock.calls.map((call) => String(call[0]))
    expect(urls).toContain('/timetable/teacher/7')
    expect(urls).not.toContain('/timetable/class/3')
    expect(wrapper.text()).toContain('全校')
    wrapper.unmount()
  })

  it('教务管理员仍然默认进行政班视图', async () => {
    const wrapper = await mountView(
      ['timetable:view', 'timetable:view:class', 'scheduling:run', 'timetable:edit'],
      { teacherId: null, roles: ['admin'] },
    )

    const urls = httpMock.get.mock.calls.map((call) => String(call[0]))
    expect(urls).toContain('/timetable/class/3')
    wrapper.unmount()
  })
})

describe('TimetableView 学校还没有当前学期', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/semesters/current') {
        // 引导期允许存在 Teacher 却没有任何当前学期，后端返回 204。
        return Promise.resolve({ status: 204, data: null })
      }
      if (url === '/teachers/options') {
        return Promise.resolve({
          status: 200,
          data: [
            { id: 7, name: '张老师' },
            { id: 9, name: '李老师' },
          ],
        })
      }
      if (url === '/courses') {
        return Promise.resolve({ status: 200, data: [] })
      }
      // 没有当前学期时，任何依赖学期的接口（班级、作息、课表）都会 400。
      return Promise.reject({
        response: { status: 400, data: { status: 400, message: '没有当前学期' } },
      })
    })
  })

  it('老师没有当前学期时显示空态而不是抛错，切全校也不再请求依赖学期的接口', async () => {
    const wrapper = await mountView(['timetable:view', 'timetable:view:own', 'substitution:submit'], {
      teacherId: 7,
      roles: ['teacher'],
    })

    const urlsAfterMount = httpMock.get.mock.calls.map((call) => String(call[0]))
    expect(urlsAfterMount).toContain('/semesters/current')
    expect(urlsAfterMount).toContain('/teachers/options')
    expect(urlsAfterMount).not.toContain('/classes')
    expect(urlsAfterMount.filter((url) => url.startsWith('/timetable/'))).toEqual([])

    expect(wrapper.text()).toContain('学校尚未设置当前学期，请联系教务处')
    expect(wrapper.text()).toContain('张老师')

    const schoolRadio = wrapper
      .findAll('input[type="radio"]')
      .find((input) => (input.element as HTMLInputElement).value === 'school')
    expect(schoolRadio).toBeTruthy()
    await schoolRadio!.setValue(true)
    await flushPromises()

    const urlsAfterSchool = httpMock.get.mock.calls.map((call) => String(call[0]))
    expect(urlsAfterSchool.filter((url) => url.startsWith('/timetable/'))).toEqual([])
    expect(urlsAfterSchool).not.toContain('/classes')
    expect(wrapper.text()).toContain('学校尚未设置当前学期，请联系教务处')

    wrapper.unmount()
  })
})

describe('TimetableView URL query 同步', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/classes') {
        return Promise.resolve({
          status: 200,
          data: [
            { id: 3, name: '高一(1)班' },
            { id: 5, name: '高一(3)班' },
          ],
        })
      }
      if (url === '/teachers/options') {
        return Promise.resolve({
          status: 200,
          data: [
            { id: 7, name: '张老师' },
            { id: 9, name: '李老师' },
          ],
        })
      }
      if (url === '/semesters/current') {
        return Promise.resolve({ status: 200, data: { id: 1, name: '测试学期' } })
      }
      if (url === '/timetable/publish-info') {
        return Promise.resolve({ status: 200, data: { published: true, publishedAt: '2026-01-01' } })
      }
      if (url === '/timetable/school') {
        return Promise.resolve({ status: 200, data: { entries: [] } })
      }
      return Promise.resolve({ status: 200, data: [] })
    })
  })

  it('从 URL query 恢复视角、对象、日期与最新/原始筛选', async () => {
    const wrapper = await mountView(
      ['timetable:view', 'timetable:view:class', 'scheduling:run', 'timetable:edit'],
      { teacherId: null, roles: ['admin'] },
      '/workbench/timetable?mode=class&id=5&date=2026-12-01&view=baseline',
    )

    expect(httpMock.get).toHaveBeenCalledWith('/timetable/class/5', {
      params: { view: 'baseline', date: '2026-12-01' },
    })
    wrapper.unmount()
  })

  it('切换视角与版本时同步更新 URL query，全校模式不保留 id', async () => {
    const wrapper = await mountView(
      ['timetable:view', 'timetable:view:class', 'scheduling:run', 'timetable:edit'],
      { teacherId: null, roles: ['admin'] },
    )

    const baselineRadio = wrapper
      .findAll('input[type="radio"]')
      .find((input) => (input.element as HTMLInputElement).value === 'baseline')
    expect(baselineRadio).toBeTruthy()
    await baselineRadio!.setValue(true)
    await flushPromises()

    expect(wrapper.router.currentRoute.value.query).toMatchObject({
      mode: 'class',
      id: '3',
      view: 'baseline',
    })

    const schoolRadio = wrapper
      .findAll('input[type="radio"]')
      .find((input) => (input.element as HTMLInputElement).value === 'school')
    expect(schoolRadio).toBeTruthy()
    await schoolRadio!.setValue(true)
    await flushPromises()

    expect(wrapper.router.currentRoute.value.query.mode).toBe('school')
    expect(wrapper.router.currentRoute.value.query.id).toBeUndefined()
    wrapper.unmount()
  })

  it('非法 id 与无权视角 query 安全回退到有权限的默认对象', async () => {
    const wrapper = await mountView(
      ['timetable:view:own', 'substitution:submit'],
      { teacherId: 7, roles: ['teacher'] },
      '/workbench/timetable?mode=school&id=999',
    )

    const urls = httpMock.get.mock.calls.map((call) => String(call[0]))
    expect(urls).toContain('/timetable/teacher/7')
    expect(urls).not.toContain('/timetable/school')
    wrapper.unmount()
  })
})

describe('TimetableView 固定活动占位渲染', () => {
  const periodsData = [
    { id: 101, dayOfWeek: 1, periodNo: 1, label: '第1节', startTime: '08:00:00', endTime: '08:45:00' },
    { id: 102, dayOfWeek: 1, periodNo: 2, label: '第2节', startTime: '08:55:00', endTime: '09:40:00' },
    { id: 103, dayOfWeek: 1, periodNo: 3, label: '第3节', startTime: '10:00:00', endTime: '10:45:00' },
  ]
  const activityBlocksData = {
    classBlocks: [
      { classId: 3, periodId: 101, dayOfWeek: 1, periodNo: 1, activityLabel: '全体教师会议' },
      { classId: 3, periodId: 102, dayOfWeek: 1, periodNo: 2, activityLabel: '三班班会' },
      { classId: 5, periodId: 101, dayOfWeek: 1, periodNo: 1, activityLabel: '全体教师会议' },
    ],
    teacherBlocks: [
      { periodId: 101, dayOfWeek: 1, periodNo: 1, activityLabel: '全体教师会议' },
    ],
  }

  function setupPublishedMocks() {
    vi.clearAllMocks()
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/classes') {
        return Promise.resolve({
          status: 200,
          data: [
            { id: 3, name: '高一(1)班' },
            { id: 5, name: '高一(2)班' },
          ],
        })
      }
      if (url === '/teachers/options') {
        return Promise.resolve({ status: 200, data: [{ id: 7, name: '张老师' }] })
      }
      if (url === '/courses') {
        return Promise.resolve({ status: 200, data: [{ id: 9, color: '#AEC6CF' }] })
      }
      if (url === '/semesters/current') {
        return Promise.resolve({ status: 200, data: { id: 1, name: '测试学期' } })
      }
      if (url === '/semesters/1/periods') {
        return Promise.resolve({ status: 200, data: periodsData })
      }
      if (url === '/timetable/publish-info') {
        return Promise.resolve({ status: 200, data: { published: true, publishedAt: '2026-01-01' } })
      }
      if (url === '/timetable/activity-blocks') {
        return Promise.resolve({ status: 200, data: activityBlocksData })
      }
      if (url === '/timetable/class/3') {
        return Promise.resolve({
          status: 200,
          data: [{
            id: 1, classId: 3, className: '高一(1)班', courseId: 9, courseName: '语文',
            teacherId: 7, teacherName: '张老师', periodId: 103, dayOfWeek: 1, periodNo: 3,
            substituted: false,
          }],
        })
      }
      if (url === '/timetable/class/5') {
        return Promise.resolve({
          status: 200,
          data: [{
            id: 2, classId: 5, className: '高一(2)班', courseId: 9, courseName: '语文',
            teacherId: 7, teacherName: '张老师', periodId: 103, dayOfWeek: 1, periodNo: 3,
            substituted: false,
          }],
        })
      }
      if (url === '/timetable/teacher/7') {
        return Promise.resolve({
          status: 200,
          data: [{
            id: 1, classId: 3, className: '高一(1)班', courseId: 9, courseName: '语文',
            teacherId: 7, teacherName: '张老师', periodId: 103, dayOfWeek: 1, periodNo: 3,
            substituted: false,
          }],
        })
      }
      if (url === '/timetable/school') {
        return Promise.resolve({
          status: 200,
          data: {
            classIds: [3, 5],
            entries: [
              {
                id: 1, classId: 3, className: '高一(1)班', courseId: 9, courseName: '语文',
                teacherId: 7, teacherName: '张老师', periodId: 103, dayOfWeek: 1, periodNo: 3,
                substituted: false,
              },
              {
                id: 2, classId: 5, className: '高一(2)班', courseId: 9, courseName: '语文',
                teacherId: 7, teacherName: '张老师', periodId: 103, dayOfWeek: 1, periodNo: 3,
                substituted: false,
              },
            ],
          },
        })
      }
      return Promise.resolve({ status: 200, data: [] })
    })
  }

  it('行政班视图渲染全校与本班活动占位，其他班不渲染三班班会', async () => {
    setupPublishedMocks()
    const wrapper = await mountView(
      ['timetable:view', 'scheduling:run'],
      { teacherId: null, roles: ['admin'] },
      '/workbench/timetable?mode=class&id=3',
    )
    expect(wrapper.text()).toContain('全体教师会议')
    expect(wrapper.text()).toContain('三班班会')
    expect(wrapper.text()).toContain('语文')
    wrapper.unmount()

    const wrapper5 = await mountView(
      ['timetable:view', 'scheduling:run'],
      { teacherId: null, roles: ['admin'] },
      '/workbench/timetable?mode=class&id=5',
    )
    expect(wrapper5.text()).toContain('全体教师会议')
    expect(wrapper5.text()).not.toContain('三班班会')
    wrapper5.unmount()
  })

  it('教师视图仅渲染全校活动占位，不被指定班级活动污染', async () => {
    setupPublishedMocks()
    const wrapper = await mountView(
      ['timetable:view', 'timetable:view:own'],
      { teacherId: 7, roles: ['teacher'] },
      '/workbench/timetable?mode=teacher&id=7',
    )
    expect(wrapper.text()).toContain('全体教师会议')
    expect(wrapper.text()).not.toContain('三班班会')
    wrapper.unmount()
  })

  it('全校视图表格行按对应班级填入活动占位', async () => {
    setupPublishedMocks()
    const wrapper = await mountView(
      ['timetable:view', 'scheduling:run'],
      { teacherId: null, roles: ['admin'] },
      '/workbench/timetable?mode=school',
    )
    const table = wrapper.findComponent({ name: 'ElTableV2' })
    const rows = table.props('data') as Array<Record<string, unknown>>
    const class3P2 = rows.find((r) => r.className === '高一(1)班' && String(r.period).startsWith('第2节'))
    const class5P2 = rows.find((r) => r.className === '高一(2)班' && String(r.period).startsWith('第2节'))
    const class3P1 = rows.find((r) => r.className === '高一(1)班' && String(r.period).startsWith('第1节'))
    expect(class3P1?.d1).toBe('全体教师会议')
    expect(class3P2?.d1).toBe('三班班会')
    expect(class5P2?.d1).toBe('')
    wrapper.unmount()
  })
})