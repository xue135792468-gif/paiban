import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import SchedulingPipelineView from './SchedulingPipelineView.vue'
import { usePipelineStore, type PipelineDto } from '@/stores/pipeline'

const httpMock = vi.hoisted(() => ({ get: vi.fn() }))
vi.mock('@/api/http', () => ({ http: httpMock }))

const emptySemesterPipeline: PipelineDto = {
  semesterId: null,
  semesterName: null,
  semesters: [],
  overallStatus: 'ERROR',
  stages: [
    {
      key: 'foundation',
      title: '初始数据准备',
      description: '配置学期作息、年级班级、教师课程与任课表',
      status: 'ERROR',
      summary: '尚未创建学期，请先完成基础开局',
      metrics: {},
      subNodes: [
        {
          key: 'semester-schedule',
          title: '学期与作息',
          status: 'ERROR',
          summary: '未创建学期',
          actionLabel: '去创建学期',
          actionRoute: '/data/semesters',
        },
        {
          key: 'org-teachers',
          title: '组织与教师',
          status: 'ERROR',
          summary: '0 位教师 · 需先创建学期',
          actionLabel: '去录入教师',
          actionRoute: '/data/teachers',
        },
        {
          key: 'courses-matrix',
          title: '课程与任课表',
          status: 'ERROR',
          summary: '0 门课程 · 需先创建学期',
          actionLabel: '去录入课程',
          actionRoute: '/data/courses',
        },
      ],
      diagnostics: [
        {
          code: 'SEMESTER_MISSING',
          severity: 'ERROR',
          title: '尚未创建学期',
          message: '当前系统还没有有效学期，请先创建学期并设为当前学期',
          actionLabel: '去创建学期',
          actionRoute: '/data/semesters',
        },
      ],
      primaryAction: { label: '去创建学期', route: '/data/semesters', disabled: false },
    },
    {
      key: 'rules',
      title: '排课规则设置',
      description: '设置不上课时段、课程固排、教师禁排与教学偏好',
      status: 'PENDING',
      summary: '需先在阶段 1 创建学期',
      metrics: {},
      subNodes: [],
      diagnostics: [],
      primaryAction: { label: '配置排课规则', route: '/rules', disabled: true, disabledReason: '请先创建学期' },
    },
    {
      key: 'scheduling',
      title: '自动排课',
      description: '运行智能求解器生成无冲突课表草稿',
      status: 'BLOCKED',
      summary: '前置阶段存在 1 项阻断错误，请先修复后再自动排课',
      metrics: { upstreamErrors: 1 },
      subNodes: [],
      diagnostics: [],
      primaryAction: {
        label: '开始自动排课',
        route: '/workbench',
        disabled: true,
        disabledReason: '前置阶段存在 1 项阻断错误，请先修复后再自动排课',
      },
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
      primaryAction: {
        label: '前往课表工作台',
        route: '/workbench',
        disabled: true,
        disabledReason: '请先修复前置阻断问题并运行自动排课',
      },
    },
  ],
  nextAction: { label: '去创建学期', route: '/data/semesters', disabled: false },
}

const capacityBlockerPipeline: PipelineDto = {
  semesterId: 10,
  semesterName: '2026 秋季学期',
  semesters: [
    { id: 10, name: '2026 秋季学期', current: true },
    { id: 11, name: '2027 春季学期', current: false },
  ],
  overallStatus: 'ERROR',
  stages: [
    {
      key: 'foundation',
      title: '初始数据准备',
      description: '配置学期作息、年级班级、教师课程与任课表',
      status: 'ERROR',
      summary: '存在 1 项前置缺失或超标待修复',
      metrics: {},
      subNodes: [
        {
          key: 'semester-schedule',
          title: '学期与作息',
          status: 'DONE',
          summary: '2026 秋季学期 · 40 节/周',
          actionLabel: '查看作息',
          actionRoute: '/data/semesters/10/schedule',
        },
        {
          key: 'org-teachers',
          title: '组织与教师',
          status: 'DONE',
          summary: '1 年级 · 1 班 · 2 教师',
          actionLabel: '查看档案',
          actionRoute: '/data/classes',
        },
        {
          key: 'courses-matrix',
          title: '课程与任课表',
          status: 'ERROR',
          summary: '1 门课 · 1 条任课（45 节/周）',
          actionLabel: '去修复',
          actionRoute: '/data/teaching-matrix?semesterId=10',
        },
      ],
      diagnostics: [
        {
          code: 'CLASS_CAPACITY_EXCEEDED',
          severity: 'ERROR',
          title: '「高一1班」周课时超标',
          message: '「高一1班」周总课时 45 节，超出净可用课节 40 节（缺 5 节）',
          actionLabel: '去任课表修复',
          actionRoute: '/data/teaching-matrix?semesterId=10&gradeId=2&classId=3',
        },
      ],
      primaryAction: {
        label: '去任课表修复',
        route: '/data/teaching-matrix?semesterId=10&gradeId=2&classId=3',
        disabled: false,
      },
    },
    {
      key: 'rules',
      title: '排课规则设置',
      description: '设置不上课时段、课程固排、教师禁排与教学偏好',
      status: 'ERROR',
      summary: '检测到 1 处硬固排冲突，需修复后才能排课',
      metrics: {},
      subNodes: [],
      diagnostics: [
        {
          code: 'RULE_FIXED_SLOT_CONFLICT',
          severity: 'ERROR',
          title: '同一课节多门课程固排冲突',
          message: '「高一1班」在 周一第1节 同时设置了多门课程硬固排',
          actionLabel: '去规则页修复',
          actionRoute: '/rules',
        },
      ],
      primaryAction: { label: '去规则页修复', route: '/rules', disabled: false },
    },
    {
      key: 'scheduling',
      title: '自动排课',
      description: '运行智能求解器生成无冲突课表草稿',
      status: 'BLOCKED',
      summary: '前置阶段存在 2 项阻断错误，请先修复后再自动排课',
      metrics: { upstreamErrors: 2 },
      subNodes: [],
      diagnostics: [],
      primaryAction: {
        label: '开始自动排课',
        route: '/workbench',
        disabled: true,
        disabledReason: '前置阶段存在 2 项阻断错误，请先修复后再自动排课',
      },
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
      primaryAction: {
        label: '前往课表工作台',
        route: '/workbench',
        disabled: true,
        disabledReason: '请先修复前置阻断问题并运行自动排课',
      },
    },
  ],
  nextAction: {
    label: '去任课表修复',
    route: '/data/teaching-matrix?semesterId=10&gradeId=2&classId=3',
    disabled: false,
  },
}

const placeholderWarningPipeline: PipelineDto = {
  semesterId: 10,
  semesterName: '2026 秋季学期',
  semesters: [{ id: 10, name: '2026 秋季学期', current: true }],
  overallStatus: 'WARNING',
  stages: [
    {
      key: 'foundation',
      title: '初始数据准备',
      description: '配置学期作息、年级班级、教师课程与任课表',
      status: 'WARNING',
      summary: '基础数据已连通，含 1 项提醒待确认',
      metrics: {},
      subNodes: [
        { key: 'semester-schedule', title: '学期与作息', status: 'DONE', summary: '40 节/周', actionLabel: '查看作息', actionRoute: '/data/semesters/10/schedule' },
        { key: 'org-teachers', title: '组织与教师', status: 'WARNING', summary: '含 1 占位', actionLabel: '查看档案', actionRoute: '/data/classes' },
        { key: 'courses-matrix', title: '课程与任课表', status: 'WARNING', summary: '1 条任课', actionLabel: '查看任课表', actionRoute: '/data/teaching-matrix?semesterId=10' },
      ],
      diagnostics: [
        {
          code: 'PLACEHOLDER_TEACHER_ASSIGNED',
          severity: 'WARNING',
          title: '存在占位教师「信息技术」',
          message: '占位教师「信息技术」仍承担 2 个班级的信息科技授课任务，建议替换为真实教师',
          actionLabel: '处理占位教师',
          actionRoute: '/data/teaching-matrix?semesterId=10&gradeId=2&highlightTeacherId=9',
        },
      ],
      primaryAction: {
        label: '处理占位教师',
        route: '/data/teaching-matrix?semesterId=10&gradeId=2&highlightTeacherId=9',
        disabled: false,
      },
    },
    {
      key: 'rules',
      title: '排课规则设置',
      description: '',
      status: 'READY',
      summary: '已内置防冲突底线，可直接排课或按需添加规则',
      metrics: {},
      subNodes: [],
      diagnostics: [
        {
          code: 'RULES_BASELINE_READY',
          severity: 'OK',
          title: '已内置防冲突底线',
          message: '已内置防冲突底线（教师不冲突、班级不冲突）',
        },
      ],
      primaryAction: { label: '配置排课规则', route: '/rules', disabled: false },
    },
    {
      key: 'scheduling',
      title: '自动排课',
      description: '',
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
      description: '',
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

const publishedPipeline: PipelineDto = {
  semesterId: 10,
  semesterName: '2026 秋季学期',
  semesters: [{ id: 10, name: '2026 秋季学期', current: true }],
  overallStatus: 'DONE',
  stages: [
    {
      key: 'foundation',
      title: '初始数据准备',
      description: '',
      status: 'DONE',
      summary: '2 班 · 10 条任课',
      metrics: {},
      subNodes: [
        { key: 'semester-schedule', title: '学期与作息', status: 'DONE', summary: '40 节/周', actionLabel: '查看作息', actionRoute: '/data/semesters/10/schedule' },
        { key: 'org-teachers', title: '组织与教师', status: 'DONE', summary: '2 班 · 5 教师', actionLabel: '查看档案', actionRoute: '/data/classes' },
        { key: 'courses-matrix', title: '课程与任课表', status: 'DONE', summary: '10 条任课', actionLabel: '查看任课表', actionRoute: '/data/teaching-matrix?semesterId=10' },
      ],
      diagnostics: [
        { code: 'FOUNDATION_READY', severity: 'OK', title: '初始数据已就绪', message: '均在净可用课节容量内' },
      ],
      primaryAction: { label: '查看任课表', route: '/data/teaching-matrix?semesterId=10', disabled: false },
    },
    {
      key: 'rules',
      title: '排课规则设置',
      description: '',
      status: 'DONE',
      summary: '已启用 2 条自定义规则',
      metrics: {},
      subNodes: [],
      diagnostics: [
        { code: 'RULES_CONFIGURED', severity: 'OK', title: '排课规则已配置', message: '硬固排预检无冲突' },
      ],
      primaryAction: { label: '管理排课规则', route: '/rules', disabled: false },
    },
    {
      key: 'scheduling',
      title: '自动排课',
      description: '',
      status: 'DONE',
      summary: '已完成自动排课并发布基线课表',
      metrics: {},
      subNodes: [],
      diagnostics: [
        { code: 'SCHEDULING_DONE', severity: 'OK', title: '排课草稿已就绪', message: '已完成自动排课并发布基线课表' },
      ],
      primaryAction: { label: '查看排课草稿', route: '/workbench/drafts/5', disabled: false },
    },
    {
      key: 'publish',
      title: '手动微调与发布',
      description: '',
      status: 'DONE',
      summary: '已发布全校基线课表',
      metrics: { publishedAt: '2026-12-01T12:00:00Z', publishedDraftId: 5, latestDraftId: 5 },
      subNodes: [],
      diagnostics: [
        { code: 'TIMETABLE_PUBLISHED', severity: 'OK', title: '基线课表已发布', message: '全校基线课表已发布，教师与班级可查看课表或发起调代课' },
      ],
      primaryAction: { label: '查看已发布课表', route: '/workbench/timetable', disabled: false },
    },
  ],
  nextAction: { label: '查看已发布课表', route: '/workbench/timetable', disabled: false },
}

async function mountPipeline(options: {
  pipeline?: PipelineDto
  layout?: 'flowchart' | 'stepper'
  initialUrl?: string
} = {}) {
  const pinia = createPinia()
  setActivePinia(pinia)
  const layout = options.layout ?? 'flowchart'
  const pipeline = options.pipeline ?? publishedPipeline

  httpMock.get.mockImplementation((url: string) => {
    if (url === '/settings/public') return Promise.resolve({ data: { pipelineLayout: layout } })
    if (url === '/onboarding/pipeline') return Promise.resolve({ data: pipeline })
    return Promise.resolve({ data: {} })
  })

  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/:pathMatch(.*)*', component: { template: '<div />' } }],
  })
  await router.push(options.initialUrl ?? '/')
  await router.isReady()

  const wrapper = mount(SchedulingPipelineView, {
    global: { plugins: [pinia, router, ElementPlus] },
  })
  await flushPromises()
  return { wrapper, router, store: usePipelineStore(pinia) }
}

describe('SchedulingPipelineView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('默认渲染方案 B 节点连线流程图，阶段 1 展开 3 个子节点，且首页无布局切换按钮', async () => {
    const { wrapper } = await mountPipeline({ pipeline: publishedPipeline, layout: 'flowchart' })

    const flowchart = wrapper.get('[data-testid="pipeline-flowchart"]')
    expect(wrapper.find('[data-testid="pipeline-stepper"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="pipeline-layout-toggle"]').exists()).toBe(false)

    expect(flowchart.findAll('[data-testid^="pipeline-subnode-"]')).toHaveLength(3)
    expect(flowchart.find('[data-testid="pipeline-subnode-semester-schedule"]').text()).toContain('学期与作息')
    expect(flowchart.find('[data-testid="pipeline-subnode-org-teachers"]').text()).toContain('组织与教师')
    expect(flowchart.find('[data-testid="pipeline-subnode-courses-matrix"]').text()).toContain('课程与任课表')
    wrapper.unmount()
  })

  it('当设置项为 stepper 时渲染方案 A 横向流水线步进视图', async () => {
    const { wrapper } = await mountPipeline({ pipeline: publishedPipeline, layout: 'stepper' })

    expect(wrapper.find('[data-testid="pipeline-flowchart"]').exists()).toBe(false)
    const stepper = wrapper.get('[data-testid="pipeline-stepper"]')
    expect(stepper.text()).toContain('初始数据准备')
    expect(stepper.text()).toContain('排课规则设置')
    expect(stepper.text()).toContain('自动排课')
    expect(stepper.text()).toContain('手动微调与发布')
    wrapper.unmount()
  })

  it('空学期状态默认聚焦阶段 1 并展示去创建学期修复按钮，阶段 3 呈阻断禁用态', async () => {
    const { wrapper, router } = await mountPipeline({ pipeline: emptySemesterPipeline })

    const stage1 = wrapper.get('[data-testid="pipeline-stage-foundation"]')
    expect(stage1.attributes('data-status')).toBe('ERROR')
    expect(stage1.attributes('data-selected')).toBe('true')

    const panel = wrapper.get('[data-testid="pipeline-diagnostics"]')
    expect(panel.text()).toContain('尚未创建学期')
    await panel.get('[data-testid="diagnostic-action"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/data/semesters')

    await wrapper.get('[data-testid="pipeline-stage-scheduling"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="pipeline-stage-scheduling"]').attributes('data-status')).toBe('BLOCKED')
    const primaryBtn = panel.get('[data-testid="stage-primary-action"]')
    expect((primaryBtn.element as HTMLButtonElement).disabled).toBe(true)
    expect(panel.get('[data-testid="stage-blocked-reason"]').text()).toContain('1 项阻断错误')
    wrapper.unmount()
  })

  it('周课时超标与固排冲突时阶段 3 阻断，点击诊断修复按钮跳转深链接', async () => {
    const { wrapper, router } = await mountPipeline({ pipeline: capacityBlockerPipeline })

    const panel = wrapper.get('[data-testid="pipeline-diagnostics"]')
    expect(panel.find('[data-testid="diagnostics-group-error"]').exists()).toBe(true)
    expect(panel.text()).toContain('「高一1班」周课时超标')
    expect(panel.text()).toContain('去任课表修复')

    await panel.get('[data-testid="diagnostic-action"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/data/teaching-matrix?semesterId=10&gradeId=2&classId=3')

    await wrapper.get('[data-testid="pipeline-stage-rules"]').trigger('click')
    await flushPromises()
    expect(panel.text()).toContain('同一课节多门课程固排冲突')
    await panel.get('[data-testid="diagnostic-action"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/rules')
    wrapper.unmount()
  })

  it('切换学期时携带新 semesterId 重新拉取体检数据', async () => {
    const { wrapper } = await mountPipeline({ pipeline: capacityBlockerPipeline })
    httpMock.get.mockClear()

    const select = wrapper.get('[data-testid="pipeline-semester-select"]')
    await select.get('.el-select__wrapper').trigger('click')
    await flushPromises()
    const options = Array.from(document.body.querySelectorAll('.el-select-dropdown__item'))
    const option = options.find((el) => el.textContent?.includes('2027 春季学期')) as HTMLElement | undefined
    expect(option).toBeTruthy()
    option!.click()
    await flushPromises()

    expect(httpMock.get).toHaveBeenCalledWith('/onboarding/pipeline', { params: { semesterId: 11 } })
    wrapper.unmount()
  })

  it('占位教师警告在无错误时自动聚焦，展示黄灯提醒与处理入口且不阻断阶段 3', async () => {
    const { wrapper } = await mountPipeline({ pipeline: placeholderWarningPipeline })

    const panel = wrapper.get('[data-testid="pipeline-diagnostics"]')
    expect(panel.find('[data-testid="diagnostics-group-warning"]').exists()).toBe(true)
    expect(panel.text()).toContain('存在占位教师「信息技术」')
    expect(panel.text()).toContain('处理占位教师')
    expect(wrapper.get('[data-testid="pipeline-stage-scheduling"]').attributes('data-status')).toBe('READY')
    wrapper.unmount()
  })

  it('钉钉启用时组织子节点与诊断行提供前往钉钉同步入口', async () => {
    const pipeline = JSON.parse(JSON.stringify(placeholderWarningPipeline)) as PipelineDto
    const foundation = pipeline.stages[0]
    foundation.subNodes[1] = {
      ...foundation.subNodes[1],
      status: 'ERROR',
      dingtalkSyncRoute: '/settings/general#dingtalk-integration',
    }
    foundation.diagnostics = [
      {
        code: 'GRADES_MISSING',
        severity: 'ERROR',
        title: '尚未录入年级',
        message: '当前学期还没有启用的年级，请先添加年级',
        actionLabel: '去录入年级',
        actionRoute: '/data/grades',
        metadata: { dingtalkSyncRoute: '/settings/general#dingtalk-integration' },
      },
    ]

    const { wrapper, router } = await mountPipeline({ pipeline })

    await wrapper.get('[data-testid="pipeline-dingtalk-sync-org-teachers"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/settings/general#dingtalk-integration')

    await wrapper.get('[data-testid="diagnostic-dingtalk-sync"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/settings/general#dingtalk-integration')
    wrapper.unmount()
  })

  it('全部就绪已发布状态展示绿灯明细，支持路由 stage 参数聚焦与自动重拉', async () => {
    const { wrapper, router } = await mountPipeline({
      pipeline: publishedPipeline,
      initialUrl: '/?stage=publish',
    })

    expect(wrapper.get('[data-testid="pipeline-stage-publish"]').attributes('data-selected')).toBe('true')
    const panel = wrapper.get('[data-testid="pipeline-diagnostics"]')
    expect(panel.find('[data-testid="diagnostics-group-ok"]').exists()).toBe(true)
    expect(panel.text()).toContain('基线课表已发布')
    expect(panel.get('[data-testid="publish-timestamp"]').text()).toContain('最近发布时间：')
    expect(panel.get('[data-testid="publish-draft-edit-action"]').text()).toContain('进入草稿微调')

    await panel.get('[data-testid="publish-draft-edit-action"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/workbench/drafts/5')

    httpMock.get.mockClear()
    await router.push('/?stage=rules')
    await flushPromises()
    expect(wrapper.get('[data-testid="pipeline-stage-rules"]').attributes('data-selected')).toBe('true')
    expect(httpMock.get).toHaveBeenCalledWith('/onboarding/pipeline', { params: { semesterId: 10 } })
    wrapper.unmount()
  })
})
