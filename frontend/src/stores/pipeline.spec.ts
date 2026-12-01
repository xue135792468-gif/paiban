import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { usePipelineStore } from './pipeline'

const httpMock = vi.hoisted(() => ({ get: vi.fn() }))
vi.mock('@/api/http', () => ({ http: httpMock }))

const samplePipeline = {
  semesterId: 10,
  semesterName: '2026 秋季学期',
  semesters: [{ id: 10, name: '2026 秋季学期', current: true }],
  overallStatus: 'WARNING',
  stages: [
    {
      key: 'foundation',
      title: '初始数据',
      description: '',
      status: 'DONE',
      summary: '已就绪',
      metrics: {},
      subNodes: [],
      diagnostics: [],
      primaryAction: null,
    },
    {
      key: 'rules',
      title: '排课规则',
      description: '',
      status: 'READY',
      summary: '待配置',
      metrics: {},
      subNodes: [],
      diagnostics: [],
      primaryAction: null,
    },
    {
      key: 'scheduling',
      title: '自动排课',
      description: '',
      status: 'BLOCKED',
      summary: '被阻断',
      metrics: {},
      subNodes: [],
      diagnostics: [],
      primaryAction: null,
    },
    {
      key: 'publish',
      title: '微调发布',
      description: '',
      status: 'PENDING',
      summary: '未开始',
      metrics: {},
      subNodes: [],
      diagnostics: [],
      primaryAction: null,
    },
  ],
  nextAction: null,
}

describe('usePipelineStore', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
  })

  it('defaults layout to flowchart and loads stepper from /settings/public', async () => {
    const store = usePipelineStore()
    expect(store.layout).toBe('flowchart')

    httpMock.get.mockResolvedValueOnce({ data: { schoolName: '测试中学', pipelineLayout: 'stepper' } })
    await store.loadLayout()
    expect(httpMock.get).toHaveBeenCalledWith('/settings/public')
    expect(store.layout).toBe('stepper')

    httpMock.get.mockResolvedValueOnce({ data: { schoolName: '测试中学', pipelineLayout: 'unknown' } })
    await store.loadLayout()
    expect(store.layout).toBe('flowchart')

    store.setLayout('stepper')
    expect(store.layout).toBe('stepper')
  })

  it('fetches pipeline diagnostics with optional semesterId and refreshes using selectedSemesterId', async () => {
    const store = usePipelineStore()
    httpMock.get.mockResolvedValueOnce({ data: samplePipeline })

    await store.fetchPipeline()
    expect(httpMock.get).toHaveBeenCalledWith('/onboarding/pipeline', undefined)
    expect(store.data?.semesterId).toBe(10)
    expect(store.selectedSemesterId).toBe(10)
    expect(store.error).toBe('')

    httpMock.get.mockResolvedValueOnce({ data: { ...samplePipeline, semesterId: 22 } })
    await store.fetchPipeline(22)
    expect(httpMock.get).toHaveBeenCalledWith('/onboarding/pipeline', { params: { semesterId: 22 } })
    expect(store.selectedSemesterId).toBe(22)

    httpMock.get.mockResolvedValueOnce({ data: { ...samplePipeline, semesterId: 22 } })
    await store.refresh()
    expect(httpMock.get).toHaveBeenLastCalledWith('/onboarding/pipeline', { params: { semesterId: 22 } })
  })

  it('records readable error message when fetchPipeline fails', async () => {
    const store = usePipelineStore()
    httpMock.get.mockRejectedValueOnce({ response: { data: { message: '体检服务暂不可用' } } })

    await store.fetchPipeline()
    expect(store.error).toBe('体检服务暂不可用')
    expect(store.loading).toBe(false)
  })
})
