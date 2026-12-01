import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import PipelineContextBar from './PipelineContextBar.vue'
import { useAuthStore } from '@/stores/auth'
import { usePipelineStore } from '@/stores/pipeline'

const httpMock = vi.hoisted(() => ({ get: vi.fn() }))
vi.mock('@/api/http', () => ({ http: httpMock }))

const samplePipeline = {
  semesterId: 1,
  semesterName: '2026 秋',
  semesters: [{ id: 1, name: '2026 秋', current: true }],
  overallStatus: 'ERROR',
  stages: [
    {
      key: 'foundation',
      title: '初始数据',
      description: '',
      status: 'DONE',
      summary: '',
      metrics: {},
      subNodes: [],
      diagnostics: [],
    },
    {
      key: 'rules',
      title: '排课规则',
      description: '',
      status: 'WARNING',
      summary: '',
      metrics: {},
      subNodes: [],
      diagnostics: [],
    },
    {
      key: 'scheduling',
      title: '自动排课',
      description: '',
      status: 'BLOCKED',
      summary: '',
      metrics: {},
      subNodes: [],
      diagnostics: [],
    },
    {
      key: 'publish',
      title: '微调发布',
      description: '',
      status: 'PENDING',
      summary: '',
      metrics: {},
      subNodes: [],
      diagnostics: [],
    },
  ],
}

async function mountBar(path: string, permissions: string[]) {
  const pinia = createPinia()
  setActivePinia(pinia)
  useAuthStore(pinia).user = {
    id: 1,
    username: 'tester',
    displayName: '测试用户',
    enabled: true,
    roles: [],
    permissions,
  }
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', component: { template: '<div />' } },
      { path: '/data/teaching-matrix', component: { template: '<div />' } },
      { path: '/workbench/timetable', component: { template: '<div />' } },
    ],
  })
  await router.push(path)
  await router.isReady()

  const wrapper = mount(PipelineContextBar, {
    global: { plugins: [pinia, router, ElementPlus] },
  })
  await flushPromises()
  return { wrapper, router, pinia }
}

describe('PipelineContextBar', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    httpMock.get.mockResolvedValue({ data: samplePipeline })
  })

  it('普通任课教师在任何页面都不展示返航条且不拉取体检接口', async () => {
    const { wrapper } = await mountBar('/workbench/timetable', [
      'timetable:view:own',
      'timetable:view',
      'substitution:submit',
    ])
    expect(wrapper.find('[data-testid="pipeline-context-bar"]').exists()).toBe(false)
    expect(httpMock.get).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('管理员在首页 / 不展示返航条', async () => {
    const { wrapper } = await mountBar('/', ['scheduling:run'])
    expect(wrapper.find('[data-testid="pipeline-context-bar"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('管理员在非首页展示返航条、4 阶段状态点，并支持返回首页或跳转指定阶段', async () => {
    const { wrapper, router } = await mountBar('/data/teaching-matrix', ['assignment:manage'])

    expect(httpMock.get).toHaveBeenCalledWith('/onboarding/pipeline', undefined)
    const bar = wrapper.get('[data-testid="pipeline-context-bar"]')
    expect(bar.text()).toContain('返回排课流程')

    const stages = bar.findAll('[data-testid="pipeline-stage-pill"]')
    expect(stages.map((s) => s.text().trim())).toEqual([
      '初始数据',
      '排课规则',
      '自动排课',
      '微调发布',
    ])
    expect(stages[0].attributes('data-status')).toBe('DONE')
    expect(stages[0].find('.status-dot').classes()).toContain('dot-green')
    expect(stages[1].attributes('data-status')).toBe('WARNING')
    expect(stages[1].find('.status-dot').classes()).toContain('dot-amber')
    expect(stages[2].attributes('data-status')).toBe('BLOCKED')
    expect(stages[2].find('.status-dot').classes()).toContain('dot-red')
    expect(stages[3].attributes('data-status')).toBe('PENDING')
    expect(stages[3].find('.status-dot').classes()).toContain('dot-grey')

    await stages[1].trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/?stage=rules')

    await router.push('/data/teaching-matrix')
    await flushPromises()

    await wrapper.get('[data-testid="pipeline-return-home"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/')
    wrapper.unmount()
  })

  it('store 已有数据时切页不重复请求 /onboarding/pipeline', async () => {
    const { wrapper, pinia } = await mountBar('/', ['scheduling:run'])
    const store = usePipelineStore(pinia)
    store.data = samplePipeline as never
    httpMock.get.mockClear()

    await wrapper.vm.$router.push('/data/teaching-matrix')
    await flushPromises()

    expect(wrapper.find('[data-testid="pipeline-context-bar"]').exists()).toBe(true)
    expect(httpMock.get).not.toHaveBeenCalled()
    wrapper.unmount()
  })
})
