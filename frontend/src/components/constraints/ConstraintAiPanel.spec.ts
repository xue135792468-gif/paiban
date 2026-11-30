import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'

const httpMock = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
}))

vi.mock('@/api/http', () => ({ http: httpMock }))

import ConstraintAiPanel from './ConstraintAiPanel.vue'
import type { ParamDef, TypeDraft } from './types'

const PARAMS: ParamDef[] = [
  { name: 'teacherId', label: '教师', type: 'ID', required: true },
  { name: 'dayOfWeek', label: '星期', type: 'DAY', required: true },
  { name: 'periodNo', label: '第几节', type: 'PERIOD', required: true },
]

function row(): TypeDraft {
  return {
    code: 'TEACHER_UNAVAILABLE',
    name: '教师禁排时段',
    description: '',
    category: 'PREFERENCE',
    categoryLabel: '教师偏好',
    params: PARAMS,
    entries: [],
    enabled: true,
    hard: true,
    weight: 100,
  }
}

function mountPanel() {
  return mount(ConstraintAiPanel, {
    props: {
      semesterId: 1,
      types: [row()],
      teachers: [{ id: 1, name: '王明' }],
      courses: [],
      canReadAll: true,
      canManage: true,
    },
    global: { plugins: [ElementPlus] },
  })
}

function proposal(status: 'READY' | 'NEEDS_INPUT' = 'READY') {
  return {
    proposalId: 'p1',
    sourceText: '王老师周三下午不排课',
    type: 'TEACHER_UNAVAILABLE',
    typeName: '教师禁排时段',
    strength: 'HARD',
    effectiveHard: true,
    effectiveWeight: null,
    status,
    explanation: '周三下午全部禁排',
    reason: status === 'READY' ? '' : '同名教师需要选择',
    params: {},
    entries:
      status === 'READY'
        ? [
            { params: { teacherId: 1, dayOfWeek: 3, periodNo: 5 }, groupKey: 'g' },
            { params: { teacherId: 1, dayOfWeek: 3, periodNo: 6 }, groupKey: 'g' },
          ]
        : [],
    candidates:
      status === 'READY'
        ? []
        : [{ field: 'teacherId', label: '教师', options: [{ id: 1, name: '张伟' }, { id: 2, name: '张伟' }] }],
  }
}

describe('ConstraintAiPanel', () => {
  beforeEach(() => {
    httpMock.get.mockReset()
    httpMock.post.mockReset()
  })

  it('AI 不可用时保留入口并说明原因，不显示生成按钮', async () => {
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/constraint-proposals/availability') {
        return Promise.resolve({
          data: {
            available: false,
            reason: 'FEATURE_DISABLED',
            message: '自然语言生成约束未开启，请在设置中开启；手动配置始终可用。',
          },
        })
      }
      return Promise.resolve({ data: [] })
    })
    const wrapper = mountPanel()
    await flushPromises()

    expect(wrapper.get('[data-testid="constraint-ai-unavailable"]').text()).toContain(
      '手动配置始终可用',
    )
    expect(wrapper.find('[data-testid="constraint-ai-generate"]').exists()).toBe(false)
  })

  it('生成后按状态分组展示建议，并明确当前只读', async () => {
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/constraint-proposals/availability') {
        return Promise.resolve({ data: { available: true, reason: null, message: null } })
      }
      return Promise.resolve({ data: [] })
    })
    httpMock.post.mockImplementation((url: string) => {
      if (url === '/constraint-proposals') {
        return Promise.resolve({
          data: {
            id: 7,
            clientRunId: 'run-1',
            semesterId: 1,
            status: 'SUCCEEDED',
            inputText: '王老师周三下午不排课',
            errorCode: null,
            errorMessage: null,
            providerName: 'stub',
            modelName: 'stub',
            inputTokens: 1,
            outputTokens: 1,
            latencyMs: 10,
            startedAt: '2026-10-27T10:00:00Z',
            finishedAt: '2026-10-27T10:00:01Z',
            proposals: [proposal('READY'), proposal('NEEDS_INPUT')],
          },
        })
      }
      return Promise.resolve({ data: {} })
    })
    const wrapper = mountPanel()
    await flushPromises()

    await wrapper.get('textarea').setValue('王老师周三下午不排课')
    await wrapper.get('[data-testid="constraint-ai-generate"]').trigger('click')
    await flushPromises()

    expect(wrapper.get('[data-testid="constraint-ai-counts"]').text()).toContain('2 条独立建议')
    expect(wrapper.get('[data-testid="constraint-ai-counts"]').text()).toContain('1 条可加入')
    const cards = wrapper.findAll('[data-testid="constraint-proposal"]')
    expect(cards).toHaveLength(2)
    expect(cards[0].findAll('[data-testid="constraint-proposal-entries"] li')).toHaveLength(2)
    expect(cards[1].get('[data-testid="constraint-proposal-reason"]').text()).toContain('同名教师')
    expect(cards[1].get('[data-testid="constraint-proposal-candidates"]').text()).toContain(
      '同名对象',
    )
    expect(
      cards[1].findAll('[data-testid="constraint-proposal-candidate"]'),
    ).toHaveLength(1)
    expect(wrapper.get('[data-testid="constraint-ai-note"]').text()).toContain('需要你校对')
    // Adding needs an explicit selection; nothing is written automatically.
    const add = wrapper.get('[data-testid="constraint-ai-add"]')
    expect(add.text()).toContain('添加到规则')
    expect(add.attributes('disabled')).toBeDefined()
  })

  it('生成记录可重新打开并查看完整原始输出', async () => {
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/constraint-proposals/availability') {
        return Promise.resolve({ data: { available: true, reason: null, message: null } })
      }
      if (url === '/constraint-proposals') {
        return Promise.resolve({
          data: [
            {
              id: 7,
              status: 'SUCCEEDED',
              inputText: '王老师周三下午不排课',
              errorCode: null,
              errorMessage: null,
              startedAt: '2026-10-27T10:00:00Z',
              finishedAt: '2026-10-27T10:00:01Z',
              proposalCount: 1,
            },
          ],
        })
      }
      return Promise.resolve({
        data: {
          run: {
            id: 7,
            clientRunId: 'run-1',
            semesterId: 1,
            status: 'SUCCEEDED',
            inputText: '王老师周三下午不排课',
            errorCode: null,
            errorMessage: null,
            providerName: 'stub',
            modelName: 'stub',
            inputTokens: 1,
            outputTokens: 1,
            latencyMs: 10,
            startedAt: '2026-10-27T10:00:00Z',
            finishedAt: '2026-10-27T10:00:01Z',
            proposals: [],
          },
          rawResponse: '{"proposals":[]}',
          lateResponse: null,
          contextJson: '{}',
        },
      })
    })
    const wrapper = mountPanel()
    await flushPromises()

    await wrapper.get('[data-testid="constraint-ai-history"] .el-collapse-item__header').trigger('click')
    await wrapper.get('[data-testid="constraint-ai-history-item"]').trigger('click')
    await flushPromises()

    expect(wrapper.get('[data-testid="constraint-ai-raw"]').text()).toContain('proposals')
  })

  it('区分渲染四类诊断标签、等价展开说明、班会双路径与原地建组/补齐', async () => {
    const refreshRuleGroups = vi.fn().mockResolvedValue(undefined)
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/constraint-proposals/availability') {
        return Promise.resolve({ data: { available: true, reason: null, message: null } })
      }
      return Promise.resolve({ data: [] })
    })
    httpMock.post.mockImplementation((url: string, body?: any) => {
      if (url === '/constraint-proposals') {
        return Promise.resolve({
          data: {
            id: 7,
            clientRunId: 'run-1',
            semesterId: 1,
            status: 'SUCCEEDED',
            inputText: '综合测试',
            errorCode: null,
            errorMessage: null,
            providerName: 'stub',
            modelName: 'stub',
            inputTokens: 1,
            outputTokens: 1,
            latencyMs: 10,
            startedAt: '2026-10-27T10:00:00Z',
            finishedAt: '2026-10-27T10:00:01Z',
            proposals: [
              {
                proposalId: 'p1',
                sourceText: '每周一第7节固定为班会课',
                type: 'COURSE_FIXED_SLOT',
                typeName: '课程固排',
                strength: 'HARD',
                effectiveHard: true,
                effectiveWeight: null,
                status: 'NEEDS_INPUT',
                explanation: '将每周一第7节固定为班会课',
                reason: '任课表未开设班会',
                params: {},
                entries: [],
                candidates: [],
                diagnosticCategory: 'MISSING_DATA',
                blockerDetail: '当前学期任课表中还没有「班会」课程的授课任务',
                alternativeSuggestion: '若不占课时，建议一键转为「固定活动占位」。',
                equivalenceNote: null,
                actions: [
                  {
                    kind: 'CONVERT_TO_FIXED_ACTIVITY',
                    label: '转为「固定活动占位」（课表/PDF 直接印出「班会」）',
                    groupType: null,
                    suggestedName: null,
                    missingFields: [],
                    payload: { targetType: 'CLASS_UNAVAILABLE', activityLabel: '班会', days: [1], periods: [7] },
                  },
                  {
                    kind: 'KEEP_GUIDANCE',
                    label: '保留提示，稍后去任课表先建课',
                    groupType: null,
                    suggestedName: null,
                    missingFields: [],
                    payload: { courseName: '班会' },
                  },
                ],
              },
              {
                proposalId: 'p2',
                sourceText: '所有行政周五上午不安排上课',
                type: 'TEACHER_UNAVAILABLE',
                typeName: '教师禁排时段',
                strength: 'HARD',
                effectiveHard: true,
                effectiveWeight: null,
                status: 'NEEDS_INPUT',
                explanation: '行政教师周五上午不排课',
                reason: '未找到名为「行政」的教师规则分组',
                params: {},
                entries: [],
                candidates: [],
                diagnosticCategory: 'MISSING_DEFINITION_OR_AMBIGUOUS',
                blockerDetail: '未找到名为「行政」的教师规则分组',
                alternativeSuggestion: '可在卡片内直接勾选成员创建「行政」分组。',
                equivalenceNote: null,
                actions: [
                  {
                    kind: 'CREATE_RULE_GROUP',
                    label: '创建「行政」教师分组并重验',
                    groupType: 'TEACHER',
                    suggestedName: '行政',
                    missingFields: [],
                    payload: { groupType: 'TEACHER', suggestedName: '行政' },
                  },
                ],
              },
              {
                proposalId: 'p3',
                sourceText: '体育必须在操场上',
                type: 'UNSUPPORTED',
                typeName: '超出能力边界',
                strength: 'INHERIT',
                effectiveHard: true,
                effectiveWeight: null,
                status: 'UNSUPPORTED',
                explanation: '场地要求',
                reason: '系统当前不维护教室/操场实体',
                params: {},
                entries: [],
                candidates: [],
                diagnosticCategory: 'OUT_OF_CAPABILITY',
                blockerDetail: '系统当前不维护教室/操场实体',
                alternativeSuggestion: '可通过「课程禁排时段」错开。',
                equivalenceNote: null,
                actions: [],
              },
              {
                proposalId: 'p4',
                sourceText: '王老师周一第99节不排',
                type: 'TEACHER_UNAVAILABLE',
                typeName: '教师禁排时段',
                strength: 'HARD',
                effectiveHard: true,
                effectiveWeight: null,
                status: 'INVALID',
                explanation: '王明在周一第99节不排课',
                reason: '周1第99节不在本学期作息内',
                params: {},
                entries: [],
                candidates: [],
                diagnosticCategory: 'CONFLICT_WITH_SCHEDULE_OR_RULES',
                blockerDetail: '周1第99节不在本学期作息内',
                alternativeSuggestion: '请修改为有效课节。',
                equivalenceNote: '等价编译说明示例',
                actions: [
                  {
                    kind: 'FILL_MISSING_FIELDS',
                    label: '原地补齐缺失条件并重验',
                    groupType: null,
                    suggestedName: null,
                    missingFields: ['periods'],
                    payload: { days: [1], availableDays: [1, 2, 3, 4, 5], availablePeriods: [1, 2, 3, 4] },
                  },
                ],
              },
            ],
          },
        })
      }
      if (url === '/rule-groups') {
        return Promise.resolve({
          data: { id: 42, type: 'TEACHER', name: '行政', semesterId: null, members: [] },
        })
      }
      if (url === '/constraint-proposals/7/resolve') {
        if (body.proposalId === 'p1') {
          return Promise.resolve({
            data: {
              proposalId: 'p1',
              sourceText: '每周一第7节固定为班会课',
              type: 'CLASS_UNAVAILABLE',
              typeName: '每周不上课时段',
              strength: 'HARD',
              effectiveHard: true,
              effectiveWeight: null,
              status: 'READY',
              explanation: '全校周一第7节不上课（班会）',
              reason: '',
              params: {},
              entries: [{ params: { dayOfWeek: 1, periodNo: 7, activityLabel: '班会' } }],
              candidates: [],
              diagnosticCategory: null,
              equivalenceNote: '固定活动占位（活动名称：「班会」）',
              actions: [],
            },
          })
        }
        if (body.proposalId === 'p2') {
          return Promise.resolve({
            data: {
              proposalId: 'p2',
              sourceText: '所有行政周五上午不安排上课',
              type: 'TEACHER_UNAVAILABLE',
              typeName: '教师禁排时段',
              strength: 'HARD',
              effectiveHard: true,
              effectiveWeight: null,
              status: 'READY',
              explanation: '教师组「行政」周五上午不排课',
              reason: '',
              params: {},
              entries: [{ params: { teacherGroupId: 42, dayOfWeek: 5, periodNo: 1 } }],
              candidates: [],
              diagnosticCategory: null,
              equivalenceNote: '已关联教师分组「行政」',
              actions: [],
            },
          })
        }
        if (body.proposalId === 'p4') {
          return Promise.resolve({
            data: {
              proposalId: 'p4',
              sourceText: '王老师周一第99节不排',
              type: 'TEACHER_UNAVAILABLE',
              typeName: '教师禁排时段',
              strength: 'HARD',
              effectiveHard: true,
              effectiveWeight: null,
              status: 'READY',
              explanation: '王明在周一第1、2节不排课',
              reason: '',
              params: {},
              entries: [
                { params: { teacherId: 1, dayOfWeek: 1, periodNo: 1 } },
                { params: { teacherId: 1, dayOfWeek: 1, periodNo: 2 } },
              ],
              candidates: [],
              diagnosticCategory: null,
              actions: [],
            },
          })
        }
      }
      return Promise.resolve({ data: {} })
    })

    const wrapper = mount(ConstraintAiPanel, {
      props: {
        semesterId: 1,
        types: [
          row(),
          {
            code: 'CLASS_UNAVAILABLE',
            name: '每周不上课时段',
            description: '',
            category: 'PEDAGOGY',
            categoryLabel: '教学规律',
            hardOnly: true,
            params: [
              { name: 'classId', label: '行政班（留空表示全校）', type: 'ID', required: false },
              { name: 'dayOfWeek', label: '星期', type: 'DAY', required: true },
              { name: 'periodNo', label: '第几节', type: 'PERIOD', required: true },
              { name: 'activityLabel', label: '活动名称（可选）', type: 'TEXT', required: false },
            ],
            entries: [],
            enabled: true,
            hard: true,
            weight: 100,
          },
        ],
        teachers: [{ id: 1, name: '王明' }, { id: 2, name: '李华' }],
        courses: [],
        teacherGroups: [{ id: 42, type: 'TEACHER', name: '行政', semesterId: null, members: [] }],
        periods: [{ dayOfWeek: 1, periodNo: 1 }, { dayOfWeek: 1, periodNo: 2 }],
        refreshRuleGroups,
        canReadAll: true,
        canManage: true,
      },
      global: { plugins: [ElementPlus] },
    })
    await flushPromises()

    await wrapper.get('textarea').setValue('综合测试')
    await wrapper.get('[data-testid="constraint-ai-generate"]').trigger('click')
    await flushPromises()

    const cards = wrapper.findAll('[data-testid="constraint-proposal"]')
    expect(cards).toHaveLength(4)
    expect(cards[0].get('[data-testid="constraint-proposal-diagnostic-category"]').text()).toContain('缺基础数据')
    expect(cards[1].get('[data-testid="constraint-proposal-diagnostic-category"]').text()).toContain('缺定义')
    expect(cards[2].get('[data-testid="constraint-proposal-diagnostic-category"]').text()).toContain('超出系统能力边界')
    expect(cards[3].get('[data-testid="constraint-proposal-diagnostic-category"]').text()).toContain('矛盾')
    expect(cards[3].get('[data-testid="constraint-proposal-equivalence"]').text()).toContain('等价编译说明示例')

    // 1. Homeroom keep guidance does not call resolve or emit add
    await cards[0].get('[data-testid="proposal-action-keep-guidance"]').trigger('click')
    expect(cards[0].get('[data-testid="proposal-kept-guidance"]').text()).toContain('任课表')
    expect(wrapper.emitted('add')).toBeUndefined()

    // 2. Homeroom convert to fixed activity calls /resolve and turns READY
    await cards[0].get('[data-testid="proposal-action-convert"]').trigger('click')
    await flushPromises()
    expect(wrapper.findAll('[data-testid="constraint-proposal"]')[0].attributes('data-status')).toBe('READY')

    // 3. Inline CREATE_RULE_GROUP checks teacher & submits -> POST /rule-groups + refresh + /resolve
    const card1 = wrapper.findAll('[data-testid="constraint-proposal"]')[1]
    await card1.get('[data-testid="proposal-group-member-1"] input').setValue(true)
    await card1.get('[data-testid="proposal-group-submit"]').trigger('click')
    await flushPromises()
    expect(refreshRuleGroups).toHaveBeenCalledWith('TEACHER')
    expect(wrapper.findAll('[data-testid="constraint-proposal"]')[1].attributes('data-status')).toBe('READY')

    // 4. Inline FILL_MISSING_FIELDS picks periods and calls /resolve
    const card3 = wrapper.findAll('[data-testid="constraint-proposal"]')[3]
    await card3.get('[data-testid="proposal-fill-period-1"] input').setValue(true)
    await card3.get('[data-testid="proposal-fill-period-2"] input').setValue(true)
    await card3.get('[data-testid="proposal-fill-submit"]').trigger('click')
    await flushPromises()
    expect(wrapper.findAll('[data-testid="constraint-proposal"]')[3].attributes('data-status')).toBe('READY')
    // Generate was only called once!
    const generateCalls = httpMock.post.mock.calls.filter(([url]) => url === '/constraint-proposals')
    expect(generateCalls).toHaveLength(1)
  })
})
