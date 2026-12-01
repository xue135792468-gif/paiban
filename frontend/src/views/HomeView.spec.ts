import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import HomeView from './HomeView.vue'
import { useAuthStore } from '@/stores/auth'

const httpMock = vi.hoisted(() => ({ get: vi.fn(), post: vi.fn(), put: vi.fn(), delete: vi.fn() }))

vi.mock('@/api/http', () => ({ http: httpMock }))

const readyPipeline = {
  semesterId: 1,
  semesterName: '2026 秋季学期',
  semesters: [{ id: 1, name: '2026 秋季学期', current: true }],
  overallStatus: 'READY',
  stages: [
    {
      key: 'foundation',
      title: '初始数据准备',
      description: '配置学期作息、年级班级、教师课程与任课表',
      status: 'DONE',
      summary: '2 班 · 10 条任课',
      metrics: {},
      subNodes: [
        {
          key: 'semester-schedule',
          title: '学期与作息',
          status: 'DONE',
          summary: '2026 秋季学期 · 40 节/周',
          actionLabel: '查看作息',
          actionRoute: '/data/semesters/1/schedule',
        },
        {
          key: 'org-teachers',
          title: '组织与教师',
          status: 'DONE',
          summary: '1 年级 · 2 班 · 5 教师',
          actionLabel: '查看档案',
          actionRoute: '/data/classes',
        },
        {
          key: 'courses-matrix',
          title: '课程与任课表',
          status: 'DONE',
          summary: '5 门课 · 10 条任课',
          actionLabel: '查看任课表',
          actionRoute: '/data/teaching-matrix?semesterId=1',
        },
      ],
      diagnostics: [
        {
          code: 'FOUNDATION_READY',
          severity: 'OK',
          title: '初始数据已就绪',
          message: '2 个行政班共 30 节周课时，均在净可用课节容量内',
        },
      ],
      primaryAction: { label: '查看任课表', route: '/data/teaching-matrix?semesterId=1', disabled: false },
    },
    {
      key: 'rules',
      title: '排课规则设置',
      description: '设置不上课时段、课程固排、教师禁排与教学偏好',
      status: 'READY',
      summary: '已内置防冲突底线',
      metrics: {},
      subNodes: [],
      diagnostics: [],
      primaryAction: { label: '配置排课规则', route: '/rules', disabled: false },
    },
    {
      key: 'scheduling',
      title: '自动排课',
      description: '运行智能求解器生成无冲突课表草稿',
      status: 'READY',
      summary: '前置检查已通过，可立即开始自动排课',
      metrics: {},
      subNodes: [],
      diagnostics: [],
      primaryAction: { label: '开始自动排课', route: '/workbench', disabled: false },
    },
    {
      key: 'publish',
      title: '手动微调与发布',
      description: '人工微调课表草稿并发布全校正式基线课表',
      status: 'PENDING',
      summary: '等待自动排课生成草稿',
      metrics: {},
      subNodes: [],
      diagnostics: [],
      primaryAction: { label: '前往课表工作台', route: '/workbench', disabled: true, disabledReason: '请先运行自动排课' },
    },
  ],
  nextAction: { label: '开始自动排课', route: '/workbench', disabled: false },
}

async function mountHome(permissions: string[]): Promise<{ wrapper: VueWrapper; router: ReturnType<typeof createRouter> }> {
  const pinia = createPinia()
  setActivePinia(pinia)
  useAuthStore(pinia).user = {
    id: 1,
    username: 'u1',
    displayName: '张老师',
    enabled: true,
    roles: ['teacher'],
    permissions,
    teacherId: 1,
  }
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/:pathMatch(.*)*', component: { template: '<div />' } }],
  })
  await router.push('/')
  await router.isReady()
  const wrapper = mount(HomeView, {
    global: { plugins: [pinia, router, ElementPlus] },
  })
  await flushPromises()
  return { wrapper, router }
}

describe('HomeView 角色分流与减法', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/settings/public') return Promise.resolve({ data: { pipelineLayout: 'flowchart' } })
      if (url === '/onboarding/pipeline') return Promise.resolve({ data: readyPipeline })
      return Promise.resolve({ data: {} })
    })
  })

  it('普通教师展示精简教师工作台，直达课表查看与我的调代，绝不请求管理员体检接口', async () => {
    const { wrapper, router } = await mountHome(['timetable:view:own', 'timetable:view', 'substitution:submit'])

    expect(wrapper.find('[data-testid="teacher-home"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="pipeline-flowchart"]').exists()).toBe(false)
    expect(wrapper.text()).toContain('张老师')
    expect(wrapper.text()).toContain('课表查看')
    expect(wrapper.text()).toContain('我的调代')
    expect(wrapper.text()).not.toContain('还差什么')
    expect(wrapper.text()).not.toContain('后端服务')
    expect(httpMock.get).not.toHaveBeenCalledWith('/onboarding/pipeline', expect.anything())
    expect(httpMock.get).not.toHaveBeenCalledWith('/onboarding/pipeline')

    await wrapper.get('[data-testid="teacher-action-timetable"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/workbench/timetable')

    await wrapper.get('[data-testid="teacher-action-substitution"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/substitution/requests')
    wrapper.unmount()
  })

  it('无代课提交权限的教师不显示我的调代卡片', async () => {
    const { wrapper } = await mountHome(['timetable:view:own'])

    expect(wrapper.find('[data-testid="teacher-action-timetable"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="teacher-action-substitution"]').exists()).toBe(false)
    expect(httpMock.get).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('具备排课管理权限的管理员展示排课流程总控台，不出现旧版文案与多余切换开关', async () => {
    const { wrapper } = await mountHome(['assignment:manage', 'scheduling:run'])

    expect(wrapper.find('[data-testid="teacher-home"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="scheduling-pipeline-view"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="pipeline-flowchart"]').exists()).toBe(true)
    expect(wrapper.text()).not.toContain('还差什么')
    expect(wrapper.text()).not.toContain('后端服务')
    expect(wrapper.find('[data-testid="pipeline-layout-toggle"]').exists()).toBe(false)
    expect(httpMock.get).toHaveBeenCalledWith('/onboarding/pipeline', undefined)
    wrapper.unmount()
  })
})
