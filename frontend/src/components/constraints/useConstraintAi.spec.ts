import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ref } from 'vue'

const httpMock = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
}))

vi.mock('@/api/http', () => ({ http: httpMock }))

import { useConstraintAi, type GenerationRun } from './useConstraintAi'

function run(overrides: Partial<GenerationRun> = {}): GenerationRun {
  return {
    id: 7,
    clientRunId: 'run-1',
    semesterId: 1,
    status: 'SUCCEEDED',
    inputText: '王老师周三下午不排课',
    errorCode: null,
    errorMessage: null,
    providerName: 'stub',
    modelName: 'stub-model',
    inputTokens: 10,
    outputTokens: 20,
    latencyMs: 100,
    startedAt: '2026-10-27T10:00:00Z',
    finishedAt: '2026-10-27T10:00:01Z',
    proposals: [],
    ...overrides,
  }
}

describe('useConstraintAi', () => {
  beforeEach(() => {
    httpMock.get.mockReset()
    httpMock.post.mockReset()
  })

  it('读取不可用原因，不阻止页面继续手动配置', async () => {
    httpMock.get.mockResolvedValue({
      data: {
        available: false,
        reason: 'NOT_CONFIGURED',
        message: '还没有可用的 AI 供应商与模型',
      },
    })
    const ai = useConstraintAi({ semesterId: ref(1) })
    await ai.checkAvailability()
    expect(ai.availability.value.available).toBe(false)
    expect(ai.availability.value.reason).toBe('NOT_CONFIGURED')
    expect(ai.availability.value.message).toContain('AI 供应商')
  })

  it('生成时带上原话和一次点击的稳定标识，并统计三种建议状态', async () => {
    httpMock.get.mockResolvedValue({
      data: { available: true, reason: null, message: null },
    })
    httpMock.post.mockResolvedValue({
      data: run({
        proposals: [
          {
            proposalId: 'p1',
            sourceText: '王老师周三下午不排课',
            type: 'TEACHER_UNAVAILABLE',
            typeName: '教师禁排时段',
            strength: 'HARD',
            effectiveHard: true,
            effectiveWeight: null,
            status: 'READY',
            explanation: '周三下午全部禁排',
            reason: '',
            params: {},
            entries: [],
            candidates: [],
          },
          {
            proposalId: 'p2',
            sourceText: '张老师周三不排',
            type: 'TEACHER_UNAVAILABLE',
            typeName: '教师禁排时段',
            strength: 'HARD',
            effectiveHard: true,
            effectiveWeight: null,
            status: 'NEEDS_INPUT',
            explanation: '',
            reason: '同名教师需要选择',
            params: {},
            entries: [],
            candidates: [],
          },
        ],
      }),
    })
    // The history reload after a run.
    httpMock.get.mockResolvedValue({ data: [] })

    const ai = useConstraintAi({ semesterId: ref(1) })
    ai.text.value = '王老师周三下午不排课'
    await ai.generate()

    expect(httpMock.post).toHaveBeenCalledWith(
      '/constraint-proposals',
      expect.objectContaining({
        clientRunId: expect.any(String),
        text: '王老师周三下午不排课',
      }),
      { params: { semesterId: 1 }, timeout: 65000 },
    )
    expect(ai.run.value?.status).toBe('SUCCEEDED')
    expect(ai.counts.value).toEqual({ total: 2, ready: 1, needsInput: 1, unsupported: 0 })
  })

  it('失败时保留原话并显示服务端原因，不自动重试', async () => {
    httpMock.get.mockResolvedValue({ data: [] })
    httpMock.post.mockResolvedValue({
      data: run({ status: 'TIMEOUT', errorCode: 'TIMEOUT', errorMessage: 'AI 调用超时（60 秒）' }),
    })
    const ai = useConstraintAi({ semesterId: ref(1) })
    ai.text.value = '王老师周三不排课'
    await ai.generate()

    expect(ai.text.value).toBe('王老师周三不排课')
    expect(ai.run.value?.status).toBe('TIMEOUT')
    expect(httpMock.post).toHaveBeenCalledTimes(1)
  })

  it('取消只更新当前运行，晚到的结果不覆盖页面', async () => {
    httpMock.get.mockResolvedValue({ data: [] })
    httpMock.post.mockResolvedValue({
      data: run({ status: 'CANCELLED', proposals: [] }),
    })
    const ai = useConstraintAi({ semesterId: ref(1) })
    ai.run.value = run({ status: 'RUNNING', proposals: [] })
    await ai.cancel()

    expect(httpMock.post).toHaveBeenCalledWith('/constraint-proposals/7/cancel')
    expect(ai.run.value?.status).toBe('CANCELLED')
    expect(ai.proposals.value).toEqual([])
  })

  it('生成请求尚未返回时，用本次点击标识取消', async () => {
    httpMock.get.mockResolvedValue({ data: [] })
    let resolveGenerate: ((value: unknown) => void) | null = null
    httpMock.post.mockImplementation((url: string) => {
      if (url === '/constraint-proposals') {
        return new Promise((resolve) => {
          resolveGenerate = resolve
        })
      }
      return Promise.resolve({ data: run({ status: 'CANCELLED', proposals: [] }) })
    })
    const ai = useConstraintAi({ semesterId: ref(1) })
    ai.text.value = '王老师周三不排课'
    const pending = ai.generate()
    await Promise.resolve()

    await ai.cancel()
    expect(httpMock.post).toHaveBeenCalledWith('/constraint-proposals/cancel', null, {
      params: { clientRunId: expect.any(String) },
    })
    expect(ai.run.value?.status).toBe('CANCELLED')

    ;(resolveGenerate as unknown as (value: unknown) => void)({ data: run() })
    await pending
  })

  it('恢复工作区时载入原话、选中项和补齐结果，不调用模型', async () => {
    httpMock.get.mockResolvedValue({
      data: {
        run: run({
          proposals: [
            {
              proposalId: 'p1',
              sourceText: '张老师周三不排',
              type: 'TEACHER_UNAVAILABLE',
              typeName: '教师禁排时段',
              strength: 'HARD',
              effectiveHard: true,
              effectiveWeight: null,
              status: 'NEEDS_INPUT',
              explanation: '',
              reason: '同名',
              params: {},
              entries: [],
              candidates: [],
            },
          ],
        }),
        rawResponse: '{}',
        modelContent: '{}',
        lateResponse: null,
        contextJson: '{}',
      },
    })
    const ai = useConstraintAi({ semesterId: ref(1) })
    await ai.restoreState({
      text: '改过的原话',
      runId: 7,
      selectedProposalIds: ['p1'],
      resolved: {
        p1: {
          proposalId: 'p1',
          sourceText: '张老师周三不排',
          type: 'TEACHER_UNAVAILABLE',
          typeName: '教师禁排时段',
          strength: 'SOFT',
          effectiveHard: false,
          effectiveWeight: 40,
          status: 'READY',
          explanation: '',
          reason: '',
          params: {},
          entries: [{ params: { teacherId: 3, dayOfWeek: 3, periodNo: 1 } }],
          candidates: [],
        },
      },
    })

    expect(ai.text.value).toBe('改过的原话')
    expect(ai.selectedIds.value).toEqual(['p1'])
    expect(ai.proposals.value[0].status).toBe('READY')
    expect(ai.selectedProposals.value).toHaveLength(1)
    expect(httpMock.post).not.toHaveBeenCalled()
    expect(ai.workspaceState()).toMatchObject({
      text: '改过的原话',
      runId: 7,
      selectedProposalIds: ['p1'],
    })
  })

  it('打开本人记录时载入原始输出，供核对', async () => {
    httpMock.get.mockResolvedValue({
      data: {
        run: run(),
        rawResponse: '{"proposals":[]}',
        lateResponse: null,
        contextJson: '{"teachers":[]}',
      },
    })
    const ai = useConstraintAi({ semesterId: ref(1) })
    await ai.openRun(7)

    expect(httpMock.get).toHaveBeenCalledWith('/constraint-proposals/7')
    expect(ai.detail.value?.rawResponse).toBe('{"proposals":[]}')
    expect(ai.text.value).toBe('王老师周三下午不排课')
  })

  it('原地补齐与双路径转换只调 /resolve，保留同批其余建议和勾选状态', async () => {
    const p1 = {
      proposalId: 'p1',
      sourceText: '每周一第7节固定为班会课',
      type: 'COURSE_FIXED_SLOT',
      typeName: '课程固排',
      strength: 'HARD' as const,
      effectiveHard: true,
      effectiveWeight: null,
      status: 'NEEDS_INPUT' as const,
      explanation: '将每周一第7节固定为班会课',
      reason: '任课表未开设班会',
      params: {},
      entries: [],
      candidates: [],
      diagnosticCategory: 'MISSING_DATA' as const,
    }
    const p2 = {
      proposalId: 'p2',
      sourceText: '音体美尽量排下午',
      type: 'COURSE_UNAVAILABLE',
      typeName: '课程禁排时段',
      strength: 'SOFT' as const,
      effectiveHard: false,
      effectiveWeight: 100,
      status: 'READY' as const,
      explanation: '音体美上午尽量禁排',
      reason: '',
      params: {},
      entries: [{ params: { courseGroupId: 2, timeGroupId: 3 } }],
      candidates: [],
    }
    const resolvedP1 = {
      ...p1,
      type: 'CLASS_UNAVAILABLE',
      typeName: '每周不上课时段',
      status: 'READY' as const,
      diagnosticCategory: null,
      reason: '',
      entries: [{ params: { dayOfWeek: 1, periodNo: 7, activityLabel: '班会' } }],
    }
    httpMock.post.mockResolvedValueOnce({ data: resolvedP1 })

    const ai = useConstraintAi({ semesterId: ref(1) })
    ai.run.value = run({ proposals: [p1, p2] })
    ai.toggleSelected('p2', true)

    const updated = await ai.resolveProposal('p1', {
      targetType: 'CLASS_UNAVAILABLE',
      activityLabel: '班会',
      days: [1],
      periods: [7],
    })

    expect(updated?.status).toBe('READY')
    expect(httpMock.post).toHaveBeenCalledTimes(1)
    expect(httpMock.post).toHaveBeenCalledWith('/constraint-proposals/7/resolve', {
      proposalId: 'p1',
      targetType: 'CLASS_UNAVAILABLE',
      activityLabel: '班会',
      days: [1],
      periods: [7],
    })
    expect(ai.proposals.value[0].type).toBe('CLASS_UNAVAILABLE')
    expect(ai.proposals.value[1]).toEqual(p2)
    expect(ai.selectedIds.value).toEqual(['p2'])
  })

  it('原地创建规则分组先写库并刷新缓存，再调用 /resolve 变绿且不重复调大模型', async () => {
    const refreshRuleGroups = vi.fn().mockResolvedValue(undefined)
    const p1 = {
      proposalId: 'p1',
      sourceText: '所有行政周五上午不安排上课',
      type: 'TEACHER_UNAVAILABLE',
      typeName: '教师禁排时段',
      strength: 'HARD' as const,
      effectiveHard: true,
      effectiveWeight: null,
      status: 'NEEDS_INPUT' as const,
      explanation: '所有行政周五上午不排课',
      reason: '未找到名为「行政」的教师规则分组',
      params: {},
      entries: [],
      candidates: [],
      diagnosticCategory: 'MISSING_DEFINITION_OR_AMBIGUOUS' as const,
    }
    const createdGroup = {
      id: 42,
      type: 'TEACHER',
      name: '行政',
      semesterId: null,
      members: [
        { id: 1, kind: 'TEACHER', objectId: 101, name: '王明', dayOfWeek: null, periodNo: null },
        { id: 2, kind: 'TEACHER', objectId: 102, name: '李华', dayOfWeek: null, periodNo: null },
      ],
    }
    const resolvedP1 = {
      ...p1,
      status: 'READY' as const,
      diagnosticCategory: null,
      reason: '',
      entries: [{ params: { teacherGroupId: 42, dayOfWeek: 5, periodNo: 1 } }],
    }

    httpMock.post.mockImplementation((url: string) => {
      if (url === '/rule-groups') {
        return Promise.resolve({ data: createdGroup })
      }
      if (url === '/constraint-proposals/7/resolve') {
        return Promise.resolve({ data: resolvedP1 })
      }
      return Promise.reject(new Error(`unexpected url ${url}`))
    })

    const ai = useConstraintAi({ semesterId: ref(1), refreshRuleGroups })
    ai.run.value = run({ proposals: [p1] })

    const outcome = await ai.createAndResolveRuleGroup({
      proposalId: 'p1',
      groupType: 'TEACHER',
      name: ' 行政 ',
      memberIds: [101, 102],
    })

    expect(outcome.ok).toBe(true)
    expect(httpMock.post).toHaveBeenNthCalledWith(1, '/rule-groups', {
      type: 'TEACHER',
      name: '行政',
      members: [{ teacherId: 101 }, { teacherId: 102 }],
    })
    expect(refreshRuleGroups).toHaveBeenCalledWith('TEACHER')
    expect(httpMock.post).toHaveBeenNthCalledWith(2, '/constraint-proposals/7/resolve', {
      proposalId: 'p1',
      teacherGroupId: 42,
    })
    expect(httpMock.post).not.toHaveBeenCalledWith('/constraint-proposals', expect.anything(), expect.anything())
    expect(ai.proposals.value[0].status).toBe('READY')
  })

  it('建组失败时返回错误消息并保持原建议待补齐状态', async () => {
    const refreshRuleGroups = vi.fn()
    httpMock.post.mockRejectedValueOnce({ response: { data: { message: '分组名称已存在' } } })

    const ai = useConstraintAi({ semesterId: ref(1), refreshRuleGroups })
    ai.run.value = run({
      proposals: [{
        proposalId: 'p1',
        sourceText: '所有行政周五上午不安排上课',
        type: 'TEACHER_UNAVAILABLE',
        typeName: '教师禁排时段',
        strength: 'HARD',
        effectiveHard: true,
        effectiveWeight: null,
        status: 'NEEDS_INPUT',
        explanation: '',
        reason: '未找到分组',
        params: {},
        entries: [],
        candidates: [],
      }],
    })

    const outcome = await ai.createAndResolveRuleGroup({
      proposalId: 'p1',
      groupType: 'TEACHER',
      name: '行政',
      memberIds: [101],
    })

    expect(outcome.ok).toBe(false)
    expect(outcome.error).toContain('分组名称已存在')
    expect(refreshRuleGroups).not.toHaveBeenCalled()
    expect(ai.proposals.value[0].status).toBe('NEEDS_INPUT')
  })

  it('多轮 /resolve 累加先前的原地修改，不丢失上一轮的强度、分组或数值', async () => {
    const baseProposal = {
      proposalId: 'p1',
      sourceText: '所有行政周五上午尽量不安排上课',
      type: 'TEACHER_UNAVAILABLE',
      typeName: '教师禁排时段',
      strength: 'HARD' as const,
      effectiveHard: true,
      effectiveWeight: null,
      status: 'NEEDS_INPUT' as const,
      explanation: '',
      reason: '缺少教师分组与课节',
      params: {},
      entries: [],
      candidates: [],
    }
    httpMock.post.mockResolvedValue({
      data: { ...baseProposal, strength: 'SOFT', effectiveHard: false, status: 'READY' },
    })

    const ai = useConstraintAi({ semesterId: ref(1) })
    ai.run.value = run({ proposals: [baseProposal] })

    await ai.resolveProposal('p1', { strength: 'SOFT' })
    await ai.resolveProposal('p1', { teacherGroupId: 99 })
    await ai.resolveProposal('p1', { days: [5], periods: [1, 2] })

    expect(httpMock.post).toHaveBeenNthCalledWith(1, '/constraint-proposals/7/resolve', {
      proposalId: 'p1',
      strength: 'SOFT',
    })
    expect(httpMock.post).toHaveBeenNthCalledWith(2, '/constraint-proposals/7/resolve', {
      proposalId: 'p1',
      strength: 'SOFT',
      teacherGroupId: 99,
    })
    expect(httpMock.post).toHaveBeenNthCalledWith(3, '/constraint-proposals/7/resolve', {
      proposalId: 'p1',
      strength: 'SOFT',
      teacherGroupId: 99,
      days: [5],
      periods: [1, 2],
    })
  })

  it('多轮 /resolve 合并嵌套 values 且切换 targetType 时剔除不兼容的课程目标键', async () => {
    const courseProposal = {
      proposalId: 'p1',
      sourceText: '每周一第7节固定为班会课',
      type: 'COURSE_FIXED_SLOT',
      typeName: '课程固排',
      strength: 'HARD' as const,
      effectiveHard: true,
      effectiveWeight: null,
      status: 'NEEDS_INPUT' as const,
      explanation: '',
      reason: '缺少课节',
      params: {},
      entries: [],
      candidates: [],
    }
    httpMock.post.mockResolvedValue({
      data: { ...courseProposal, status: 'READY' },
    })

    const ai = useConstraintAi({ semesterId: ref(1) })
    ai.run.value = run({ proposals: [courseProposal] })

    await ai.resolveProposal('p1', {
      courseId: 21,
      strength: 'SOFT',
      values: { maxPerDay: 2 },
    })
    await ai.resolveProposal('p1', {
      days: [1],
      periods: [7],
      values: { beforePeriodNo: 4 },
    })
    await ai.resolveProposal('p1', {
      targetType: 'CLASS_UNAVAILABLE',
      activityLabel: '班会',
    })

    expect(httpMock.post).toHaveBeenNthCalledWith(2, '/constraint-proposals/7/resolve', {
      proposalId: 'p1',
      courseId: 21,
      strength: 'SOFT',
      days: [1],
      periods: [7],
      values: { maxPerDay: 2, beforePeriodNo: 4 },
    })
    expect(httpMock.post).toHaveBeenNthCalledWith(3, '/constraint-proposals/7/resolve', {
      proposalId: 'p1',
      targetType: 'CLASS_UNAVAILABLE',
      activityLabel: '班会',
      strength: 'SOFT',
      days: [1],
      periods: [7],
      values: { maxPerDay: 2, beforePeriodNo: 4 },
    })

    // Switching runs via generate() or reset() clears resolveHistory.
    httpMock.get.mockResolvedValue({ data: [] })
    httpMock.post.mockResolvedValueOnce({ data: run({ id: 8, proposals: [courseProposal] }) })
    ai.text.value = '新要求'
    await ai.generate()
    httpMock.post.mockResolvedValueOnce({ data: { ...courseProposal, status: 'READY' } })
    await ai.resolveProposal('p1', { days: [2] })
    expect(httpMock.post).toHaveBeenLastCalledWith('/constraint-proposals/8/resolve', {
      proposalId: 'p1',
      days: [2],
    })
  })
})
