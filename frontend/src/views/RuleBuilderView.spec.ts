import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus, { ElMessageBox } from 'element-plus'
import { createPinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import RuleBuilderView from './RuleBuilderView.vue'
import type { RuleImpact } from '@/api/rules'

const httpMock = vi.hoisted(() => ({ get: vi.fn(), put: vi.fn(), post: vi.fn(), delete: vi.fn() }))
const impactMock = vi.hoisted(() => ({ fetchRuleImpact: vi.fn(), copyRules: vi.fn() }))

vi.mock('@/api/http', () => ({ http: httpMock }))
vi.mock('@/api/rules', () => impactMock)

const impact: RuleImpact = {
  classes: [{ id: 1, name: '九（1）班' }],
  teachers: [{ id: 7, name: '王老师' }],
  slots: [{ dayOfWeek: 1, periodNo: 1 }],
  lessonCount: 1,
  conflicts: [{ lessonId: 1, type: 'CLASS_UNAVAILABLE', message: '九（1）班 周一第1节 不上课' }],
  errors: [],
  warnings: [],
}

const semesters = [{ id: 1, name: '2025 秋', current: true }]
const teachers = [
  { id: 7, name: '王老师' },
  { id: 8, name: '李老师' },
]
const classes = [
  { id: 1, name: '九（1）班' },
  { id: 2, name: '九（2）班' },
]
const courses = [{ id: 9, name: '数学', active: true }]
const periodRows = [1, 2, 3].flatMap((day) =>
  [1, 2, 3].map((periodNo) => ({
    dayOfWeek: day,
    periodNo,
    section: periodNo <= 2 ? 'MORNING' : 'AFTERNOON',
  })),
)

const stateConfigs = [
  {
    type: 'CLASS_UNAVAILABLE',
    params: {},
    weight: 100,
    hard: true,
    enabled: true,
    entries: [
      {
        id: 1,
        params: { dayOfWeek: 2, periodNo: 2 },
        enabled: true,
        hard: true,
        weight: null,
        groupKey: 'pt-school',
      },
      {
        id: 2,
        params: { classId: 2, dayOfWeek: 3, periodNo: 1 },
        enabled: true,
        hard: true,
        weight: null,
        groupKey: 'pt-class',
      },
    ],
  },
  {
    type: 'TEACHER_UNAVAILABLE',
    params: {},
    weight: 100,
    hard: true,
    enabled: true,
    entries: [
      {
        id: 3,
        params: { teacherId: 7, dayOfWeek: 1, periodNo: 1 },
        enabled: true,
        hard: true,
        weight: null,
        groupKey: 'pt-teacher',
      },
    ],
  },
  {
    type: 'COURSE_MAX_PER_DAY',
    params: {},
    weight: 50,
    hard: false,
    enabled: true,
    entries: [
      {
        id: 4,
        params: { courseId: 9, maxPerDay: 1 },
        enabled: true,
        hard: null,
        weight: null,
        groupKey: 'pt-course',
      },
    ],
  },
  { type: 'TEACHER_CONFLICT', params: {}, weight: 100, hard: true, enabled: true, entries: [] },
]

beforeEach(() => {
  httpMock.get.mockReset()
  httpMock.put.mockReset()
  httpMock.post.mockReset()
  httpMock.delete.mockReset()
  impactMock.fetchRuleImpact.mockReset()
  impactMock.fetchRuleImpact.mockResolvedValue(impact)
  impactMock.copyRules.mockReset()
  httpMock.put.mockResolvedValue({ data: [] })
  httpMock.get.mockImplementation((url: string) => {
    if (url === '/semesters') return Promise.resolve({ status: 200, data: semesters })
    if (url === '/semesters/current') return Promise.resolve({ status: 200, data: semesters[0] })
    if (url === '/teachers/options') return Promise.resolve({ data: teachers })
    if (url === '/courses') return Promise.resolve({ data: courses })
    if (url === '/constraint-types') return Promise.resolve({ data: [] })
    if (url === '/constraint-proposals/availability') {
      return Promise.resolve({ data: { available: false, message: '测试关闭' } })
    }
    if (url === '/classes') return Promise.resolve({ data: classes })
    if (url === '/constraints/state') {
      return Promise.resolve({ data: { version: 3, configs: stateConfigs } })
    }
    if (url === '/semesters/1/periods') return Promise.resolve({ data: periodRows })
    return Promise.resolve({ data: [] })
  })
})

async function mountViewWithRouter(): Promise<{
  wrapper: VueWrapper
  router: ReturnType<typeof createRouter>
}> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/rules', component: RuleBuilderView },
      { path: '/other', component: { template: '<div />' } },
      { path: '/:pathMatch(.*)*', component: { template: '<div />' } },
    ],
  })
  await router.push('/rules')
  await router.isReady()
  const wrapper = mount(
    { template: '<router-view />' },
    {
      attachTo: document.body,
      global: { plugins: [router, ElementPlus, createPinia()] },
    },
  )
  await flushPromises()
  return { wrapper, router }
}

async function mountView(): Promise<VueWrapper> {
  const { wrapper } = await mountViewWithRouter()
  return wrapper
}

describe('RuleBuilderView: AI 入口按服务端可用状态显示', () => {
  it('服务端不可用时隐藏 AI 帮填', async () => {
    const wrapper = await mountView()
    expect(wrapper.find('[data-testid="rule-ai-toggle"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="rule-ai-notice"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('服务端可用时显示 AI 帮填并保留原交互', async () => {
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/constraint-proposals/availability') {
        return Promise.resolve({ data: { available: true } })
      }
      if (url === '/semesters') return Promise.resolve({ status: 200, data: semesters })
      if (url === '/semesters/current') return Promise.resolve({ status: 200, data: semesters[0] })
      if (url === '/teachers/options') return Promise.resolve({ data: teachers })
      if (url === '/courses') return Promise.resolve({ data: courses })
      if (url === '/constraint-types') return Promise.resolve({ data: [] })
      if (url === '/classes') return Promise.resolve({ data: classes })
      if (url === '/constraints/state')
        return Promise.resolve({ data: { version: 3, configs: stateConfigs } })
      if (url === '/semesters/1/periods') return Promise.resolve({ data: periodRows })
      return Promise.resolve({ data: [] })
    })
    const wrapper = await mountView()
    expect(wrapper.find('[data-testid="rule-ai-toggle"]').exists()).toBe(true)
    await wrapper.get('[data-testid="rule-ai-toggle"]').trigger('click')
    expect(wrapper.findComponent({ name: 'ConstraintAiPanel' }).exists()).toBe(true)
    wrapper.unmount()
  })

  it('可用性探测失败时安静隐藏入口，不影响规则列表', async () => {
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/constraint-proposals/availability') return Promise.reject(new Error('offline'))
      if (url === '/semesters') return Promise.resolve({ status: 200, data: semesters })
      if (url === '/semesters/current') return Promise.resolve({ status: 200, data: semesters[0] })
      if (url === '/teachers/options') return Promise.resolve({ data: teachers })
      if (url === '/courses') return Promise.resolve({ data: courses })
      if (url === '/constraint-types') return Promise.resolve({ data: [] })
      if (url === '/classes') return Promise.resolve({ data: classes })
      if (url === '/constraints/state')
        return Promise.resolve({ data: { version: 3, configs: stateConfigs } })
      if (url === '/semesters/1/periods') return Promise.resolve({ data: periodRows })
      return Promise.resolve({ data: [] })
    })
    const wrapper = await mountView()
    expect(wrapper.find('[data-testid="rule-ai-toggle"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="rule-builder"]').exists()).toBe(true)
    wrapper.unmount()
  })
})
describe('RuleBuilderView: grouped list, search and impact', () => {
  it('groups cards by 对谁 and keeps the system bottom lines on top', async () => {
    const wrapper = await mountView()
    expect(wrapper.find('[data-testid="rule-group-SCHOOL"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="rule-group-CLASS"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="rule-group-TEACHER"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="rule-group-COURSE"]').exists()).toBe(true)
    expect(wrapper.findAll('[data-testid="rule-card"]')).toHaveLength(4)

    const baseline = wrapper.find('[data-testid="rule-system-baseline"]')
    expect(baseline.exists()).toBe(true)
    expect(baseline.text()).toContain('系统自带，不能关')
    expect(baseline.text()).toContain('一个老师同一节只能在一个班上课')
    expect(baseline.text()).toContain('一个班同一节只能上一门课')
    // 底线是固定文案，不能关闭、删除或编辑。
    expect(baseline.findAll('button')).toHaveLength(0)
    expect(baseline.html()).not.toContain('rule-delete')
    expect(baseline.html()).not.toContain('rule-toggle')
    wrapper.unmount()
  })

  it('filters by teacher name and shows an empty search state', async () => {
    const wrapper = await mountView()
    const search = wrapper.find('[data-testid="rule-search"]')
    await search.setValue('王老师')
    await flushPromises()
    expect(wrapper.findAll('[data-testid="rule-card"]')).toHaveLength(1)
    expect(wrapper.find('[data-testid="rule-group-TEACHER"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="rule-group-SCHOOL"]').exists()).toBe(false)

    await search.setValue('不存在的规则')
    await flushPromises()
    expect(wrapper.findAll('[data-testid="rule-card"]')).toHaveLength(0)
    expect(wrapper.find('[data-testid="rule-search-empty"]').exists()).toBe(true)
    wrapper.unmount()
  })

  it('calls the impact endpoint when previewing a card', async () => {
    const wrapper = await mountView()
    await wrapper.findAll('[data-testid="rule-impact"]')[0].trigger('click')
    await flushPromises()
    expect(impactMock.fetchRuleImpact).toHaveBeenCalledTimes(1)
    expect(wrapper.find('[data-testid="rule-impact-summary"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="rule-impact-counts"]').text()).toContain('影响 1 个班')
    expect(wrapper.find('[data-testid="rule-impact-conflicts"]').text()).toContain('周一第1节')
    wrapper.unmount()
  })

  it('previews before saving and then PUTs the merged configuration', async () => {
    const wrapper = await mountView()
    await wrapper.findAll('[data-testid="rule-toggle"]')[0].trigger('click')
    await flushPromises()
    const save = wrapper.find('[data-testid="rule-save"]')
    expect(save.attributes('disabled')).toBeUndefined()
    await save.trigger('click')
    await flushPromises()
    expect(impactMock.fetchRuleImpact).toHaveBeenCalledTimes(1)
    expect(httpMock.put).toHaveBeenCalledTimes(1)
    const payload = httpMock.put.mock.calls[0][1] as { configs: unknown[] }
    expect(payload.configs.length).toBeGreaterThan(0)
    wrapper.unmount()
  })

  it('warns about hard rules that block each other and still saves on confirm', async () => {
    const conflictConfigs = [
      {
        type: 'CLASS_UNAVAILABLE',
        params: {},
        weight: 100,
        hard: true,
        enabled: true,
        entries: [
          {
            id: 1,
            params: { dayOfWeek: 2, periodNo: 2 },
            enabled: true,
            hard: true,
            weight: null,
            groupKey: 'pt-extra',
          },
        ],
      },
      {
        type: 'TEACHER_UNAVAILABLE',
        params: {},
        weight: 100,
        hard: true,
        enabled: true,
        entries: [
          {
            id: 2,
            params: { teacherId: 7, dayOfWeek: 1, periodNo: 1 },
            enabled: true,
            hard: true,
            weight: null,
            groupKey: 'pt-block',
          },
        ],
      },
      {
        type: 'TEACHER_PREFERRED_SLOT',
        params: {},
        weight: 40,
        hard: true,
        enabled: true,
        entries: [
          {
            id: 3,
            params: { teacherId: 7, dayOfWeek: 1, periodNo: 1 },
            enabled: true,
            hard: true,
            weight: null,
            groupKey: 'pt-prefer',
          },
        ],
      },
    ]
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/semesters') return Promise.resolve({ status: 200, data: semesters })
      if (url === '/semesters/current') return Promise.resolve({ status: 200, data: semesters[0] })
      if (url === '/teachers/options') return Promise.resolve({ data: teachers })
      if (url === '/courses') return Promise.resolve({ data: courses })
      if (url === '/constraint-types') return Promise.resolve({ data: [] })
      if (url === '/classes') return Promise.resolve({ data: classes })
      if (url === '/constraints/state') {
        return Promise.resolve({ data: { version: 5, configs: conflictConfigs } })
      }
      if (url === '/semesters/1/periods') return Promise.resolve({ data: periodRows })
      return Promise.resolve({ data: [] })
    })
    const confirm = vi.spyOn(ElMessageBox, 'confirm').mockRejectedValue(new Error('cancel') as never)
    const wrapper = await mountView()

    // Pause an unrelated card so the page counts as edited.
    await wrapper.findAll('[data-testid="rule-toggle"]')[0].trigger('click')
    await flushPromises()
    await wrapper.find('[data-testid="rule-save"]').trigger('click')
    await flushPromises()

    expect(confirm).toHaveBeenCalledTimes(1)
    expect(String(confirm.mock.calls[0][0])).toContain('「王老师 周一第 1 节 不上课」')
    expect(String(confirm.mock.calls[0][0])).toContain('「王老师 偏好 周一第 1 节」')
    expect(String(confirm.mock.calls[0][0])).toContain('受影响：王老师')
    expect(confirm.mock.calls[0][1]).toBe('规则互相卡住')
    // 返回修改: nothing was written.
    expect(httpMock.put).not.toHaveBeenCalled()

    confirm.mockResolvedValue('confirm' as never)
    await wrapper.find('[data-testid="rule-save"]').trigger('click')
    await flushPromises()
    expect(httpMock.put).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('shows the impact before deleting and removes the card on confirm', async () => {
    const confirm = vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    const wrapper = await mountView()
    await wrapper.findAll('[data-testid="rule-delete"]')[0].trigger('click')
    await flushPromises()
    expect(impactMock.fetchRuleImpact).toHaveBeenCalledTimes(1)
    expect(confirm).toHaveBeenCalledTimes(1)
    expect(String(confirm.mock.calls[0][0])).toContain('影响 1 个班')
    // This fixture carries no config ids, so the card was never saved and is only
    // dropped from the page; the saved path is covered by the next test.
    expect(String(confirm.mock.calls[0][0])).toContain('还没有保存')
    expect(wrapper.findAll('[data-testid="rule-card"]')).toHaveLength(3)
    wrapper.unmount()
  })

  it('deletes a saved card through the recycle-bin endpoint and reloads the state', async () => {
    let configs = stateConfigs.map((config, index) => ({ ...config, id: index + 1 }))
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/semesters') return Promise.resolve({ status: 200, data: semesters })
      if (url === '/semesters/current') return Promise.resolve({ status: 200, data: semesters[0] })
      if (url === '/teachers/options') return Promise.resolve({ data: teachers })
      if (url === '/courses') return Promise.resolve({ data: courses })
      if (url === '/constraint-types') return Promise.resolve({ data: [] })
      if (url === '/classes') return Promise.resolve({ data: classes })
      if (url === '/constraints/state') {
        return Promise.resolve({ data: { version: 4, configs } })
      }
      if (url === '/semesters/1/periods') return Promise.resolve({ data: periodRows })
      return Promise.resolve({ data: [] })
    })
    httpMock.delete.mockImplementation(() => {
      configs = configs.filter((config) => config.type !== 'TEACHER_UNAVAILABLE')
      return Promise.resolve({ data: {} })
    })
    const confirm = vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    const wrapper = await mountView()

    const teacherCard = wrapper
      .findAll('[data-testid="rule-card"]')
      .find((card) => card.text().includes('王老师'))
    expect(teacherCard).toBeTruthy()
    await teacherCard!.find('[data-testid="rule-delete"]').trigger('click')
    await flushPromises()

    expect(confirm).toHaveBeenCalledTimes(1)
    expect(String(confirm.mock.calls[0][0])).toContain('最近删除')
    expect(httpMock.delete).toHaveBeenCalledWith('/rules/2', {
      // The card's own row ids travel too, so a legacy card without a group key works.
      params: { cardKey: 'pt-teacher', entryIds: '3' },
    })
    expect(wrapper.findAll('[data-testid="rule-card"]')).toHaveLength(3)
    wrapper.unmount()
  })

  it('refuses to delete a saved card with its own unsaved edits before asking', async () => {
    const configs = stateConfigs.map((config, index) => ({ ...config, id: index + 1 }))
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/semesters') return Promise.resolve({ status: 200, data: semesters })
      if (url === '/semesters/current') return Promise.resolve({ status: 200, data: semesters[0] })
      if (url === '/teachers/options') return Promise.resolve({ data: teachers })
      if (url === '/courses') return Promise.resolve({ data: courses })
      if (url === '/constraint-types') return Promise.resolve({ data: [] })
      if (url === '/classes') return Promise.resolve({ data: classes })
      if (url === '/constraints/state') {
        return Promise.resolve({ data: { version: 4, configs } })
      }
      if (url === '/semesters/1/periods') return Promise.resolve({ data: periodRows })
      return Promise.resolve({ data: [] })
    })
    const confirm = vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    const wrapper = await mountView()

    const teacherCard = wrapper
      .findAll('[data-testid="rule-card"]')
      .find((card) => card.text().includes('王老师'))
    expect(teacherCard).toBeTruthy()
    // Pause the card: that is an unsaved edit of this card, so delete is refused up
    // front instead of after the confirmation.
    await teacherCard!.find('[data-testid="rule-toggle"]').trigger('click')
    await flushPromises()
    await teacherCard!.find('[data-testid="rule-delete"]').trigger('click')
    await flushPromises()

    expect(confirm).not.toHaveBeenCalled()
    expect(impactMock.fetchRuleImpact).not.toHaveBeenCalled()
    expect(httpMock.delete).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('blocks the save when the impact reports hard errors', async () => {
    impactMock.fetchRuleImpact.mockResolvedValue({ ...impact, errors: ['课程参数缺失'] })
    const wrapper = await mountView()
    await wrapper.findAll('[data-testid="rule-toggle"]')[0].trigger('click')
    await flushPromises()
    await wrapper.find('[data-testid="rule-save"]').trigger('click')
    await flushPromises()
    expect(httpMock.put).not.toHaveBeenCalled()
    expect(wrapper.find('[data-testid="rule-impact-errors"]').text()).toContain('课程参数缺失')
    wrapper.unmount()
  })

  it('可用时展示 AI 输入面板，可再次收起', async () => {
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/constraint-proposals/availability') {
        return Promise.resolve({ data: { available: true, message: '测试关闭' } })
      }
      if (url === '/semesters') return Promise.resolve({ status: 200, data: semesters })
      if (url === '/semesters/current') return Promise.resolve({ status: 200, data: semesters[0] })
      if (url === '/teachers/options') return Promise.resolve({ data: teachers })
      if (url === '/courses') return Promise.resolve({ data: courses })
      if (url === '/constraint-types') return Promise.resolve({ data: [] })
      if (url === '/classes') return Promise.resolve({ data: classes })
      if (url === '/constraints/state')
        return Promise.resolve({ data: { version: 3, configs: stateConfigs } })
      if (url === '/semesters/1/periods') return Promise.resolve({ data: periodRows })
      return Promise.resolve({ data: [] })
    })
    const wrapper = await mountView()
    expect(wrapper.find('[data-testid="constraint-ai-panel"]').exists()).toBe(false)

    await wrapper.find('[data-testid="rule-ai-toggle"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="constraint-ai-panel"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="constraint-ai-input"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="constraint-ai-unavailable"]').exists()).toBe(false)

    await wrapper.find('[data-testid="rule-ai-toggle"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="constraint-ai-panel"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('keeps copied rules with broken references in 本学期用不上, not in the main list', async () => {
    const copiedConfig = {
      type: 'TEACHER_UNAVAILABLE',
      params: {},
      weight: 100,
      hard: true,
      enabled: true,
      entries: [
        {
          id: 9,
          params: { teacherId: 99, dayOfWeek: 1, periodNo: 1 },
          enabled: false,
          hard: true,
          weight: null,
          groupKey: 'pt-copied',
          invalidReferences: ['教师已删除：#99'],
        },
      ],
    }
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/semesters') return Promise.resolve({ status: 200, data: semesters })
      if (url === '/semesters/current') return Promise.resolve({ status: 200, data: semesters[0] })
      if (url === '/teachers/options') return Promise.resolve({ data: teachers })
      if (url === '/courses') return Promise.resolve({ data: courses })
      if (url === '/constraint-types') return Promise.resolve({ data: [] })
      if (url === '/classes') return Promise.resolve({ data: classes })
      if (url === '/constraints/state') {
        return Promise.resolve({ data: { version: 6, configs: [...stateConfigs, copiedConfig] } })
      }
      if (url === '/semesters/1/periods') return Promise.resolve({ data: periodRows })
      return Promise.resolve({ data: [] })
    })
    const wrapper = await mountView()

    expect(wrapper.get('[data-testid="rule-unusable-panel"]').text()).toContain('本学期用不上（1）')
    expect(wrapper.get('[data-testid="rule-unusable-panel"]').text()).toContain('教师已删除：#99')
    expect(wrapper.findAll('[data-testid="rule-card"]')).toHaveLength(4)
    expect(wrapper.get('[data-testid="rule-cards"]').text()).not.toContain('教师已删除')
    wrapper.unmount()
  })

  it('opens the copy dialog from the toolbar', async () => {
    const wrapper = await mountView()
    await wrapper.get('[data-testid="rule-copy-open"]').trigger('click')
    await flushPromises()

    expect(wrapper.get('[data-testid="rule-copy-dialog"]').text()).toContain('从以前的学期复制规则')
    expect(wrapper.get('[data-testid="rule-copy-confirm"]').attributes('disabled')).toBeDefined()
    wrapper.unmount()
  })

  it('shows sticky unsaved indicator and guards route leave & beforeunload when dirty', async () => {
    const confirm = vi.spyOn(ElMessageBox, 'confirm')
    const { wrapper, router } = await mountViewWithRouter()

    // 未修改时：保存栏显示已保存，路由离开不拦截，beforeunload 不阻止
    expect(wrapper.find('[data-testid="rule-unsaved-indicator"]').exists()).toBe(false)
    expect(wrapper.get('[data-testid="rule-saved-indicator"]').text()).toContain('当前规则已保存')
    const cleanUnload = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(cleanUnload)
    expect(cleanUnload.defaultPrevented).toBe(false)

    // 修改一条规则使页面进入 dirty 状态
    await wrapper.findAll('[data-testid="rule-toggle"]')[0].trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="rule-unsaved-indicator"]').text()).toContain('有未保存的修改')

    // beforeunload 拦截
    const dirtyUnload = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(dirtyUnload)
    expect(dirtyUnload.defaultPrevented).toBe(true)

    // 路由离开：取消则留在 /rules
    confirm.mockRejectedValueOnce(new Error('cancel') as never)
    await router.push('/other')
    await flushPromises()
    expect(confirm).toHaveBeenCalledTimes(1)
    expect(router.currentRoute.value.path).toBe('/rules')

    // 路由离开：确认则允许离开
    confirm.mockResolvedValueOnce('confirm' as never)
    await router.push('/other')
    await flushPromises()
    expect(confirm).toHaveBeenCalledTimes(2)
    expect(router.currentRoute.value.path).toBe('/other')

    // 卸载后移除 beforeunload 监听
    wrapper.unmount()
    const afterUnmount = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(afterUnmount)
    expect(afterUnmount.defaultPrevented).toBe(false)
  })

  it('does not block leaving or beforeunload when there is no semester', async () => {
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/semesters') return Promise.resolve({ status: 200, data: [] })
      if (url === '/semesters/current') return Promise.resolve({ status: 404, data: null })
      if (url === '/teachers/options') return Promise.resolve({ data: [] })
      if (url === '/courses') return Promise.resolve({ data: [] })
      if (url === '/constraint-types') return Promise.resolve({ data: [] })
      return Promise.resolve({ data: [] })
    })
    const confirm = vi.spyOn(ElMessageBox, 'confirm')
    try {
      const { wrapper, router } = await mountViewWithRouter()
      const unloadEvent = new Event('beforeunload', { cancelable: true })
      window.dispatchEvent(unloadEvent)
      expect(unloadEvent.defaultPrevented).toBe(false)

    await router.push('/data/semesters')
      await flushPromises()
      expect(confirm).not.toHaveBeenCalled()
      expect(router.currentRoute.value.path).toBe('/data/semesters')
      wrapper.unmount()
    } finally {
      confirm.mockRestore()
    }
  })

  it('loads grades and round-trips a grade-scoped MAIN_SUBJECT_MORNING rule', async () => {
    const gradeList = [{ id: 2, name: '九年级', sortOrder: 1, active: true }]
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/semesters') return Promise.resolve({ status: 200, data: semesters })
      if (url === '/semesters/current') return Promise.resolve({ status: 200, data: semesters[0] })
      if (url === '/teachers/options') return Promise.resolve({ data: teachers })
      if (url === '/courses') return Promise.resolve({ data: courses })
      if (url === '/grades') return Promise.resolve({ data: gradeList })
      if (url === '/constraint-types') return Promise.resolve({ data: [] })
      if (url === '/constraint-proposals/availability') {
        return Promise.resolve({ data: { available: false } })
      }
      if (url === '/classes') return Promise.resolve({ data: classes })
      if (url === '/constraints/state') {
        return Promise.resolve({
          data: {
            version: 4,
            configs: [{
              type: 'MAIN_SUBJECT_MORNING',
              params: {},
              weight: 55,
              hard: false,
              enabled: true,
              entries: [{
                id: 99,
                params: { courseId: 9, gradeId: 2, beforePeriodNo: 4 },
                enabled: true,
                hard: false,
                weight: null,
                groupKey: 'pt-grade-morning:0',
              }],
            }],
          },
        })
      }
      if (url === '/semesters/1/periods') return Promise.resolve({ data: periodRows })
      return Promise.resolve({ data: [] })
    })

    const wrapper = await mountView()
    expect(wrapper.get('[data-testid="rule-sentence"]').text()).toContain('九年级 数学 排在上午（前 4 节）')
    await wrapper.get('[data-testid="rule-edit"]').trigger('click')
    await flushPromises()
    const scopeSelect = wrapper
      .findAllComponents({ name: 'ElSelect' })
      .find((component) => component.attributes('data-testid') === 'rule-course-scope')
    expect(scopeSelect).toBeTruthy()
    expect(scopeSelect?.props('modelValue')).toBe('grade:2')
    wrapper.unmount()
  })
})
