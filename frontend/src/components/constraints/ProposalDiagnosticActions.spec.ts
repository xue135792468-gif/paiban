import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import ProposalDiagnosticActions from './ProposalDiagnosticActions.vue'
import type { ConstraintProposal } from './useConstraintAi'
import type { TypeDraft } from './types'

const TYPES: TypeDraft[] = [
  {
    code: 'MAIN_SUBJECT_MORNING',
    name: '主科尽量排上午',
    description: '',
    category: 'PEDAGOGY',
    categoryLabel: '教学规律',
    params: [
      { name: 'courseId', label: '课程', type: 'ID', required: true },
      { name: 'gradeId', label: '年级', type: 'ID', required: false },
      { name: 'classId', label: '行政班', type: 'ID', required: false },
      { name: 'beforePeriodNo', label: '上午截止节次', type: 'INT', required: true, min: 2, max: 8, defaultValue: 4 },
    ],
    entries: [],
    enabled: true,
    hard: false,
    weight: 55,
  },
  {
    code: 'TEACHER_DAY_OFF',
    name: '教师固定无课日',
    description: '',
    category: 'PREFERENCE',
    categoryLabel: '教师偏好',
    params: [
      { name: 'teacherId', label: '教师', type: 'ID', required: true },
      { name: 'dayOfWeek', label: '星期', type: 'DAY', required: true },
    ],
    entries: [],
    enabled: true,
    hard: false,
    weight: 30,
  },
]

function mountActions(proposal: ConstraintProposal) {
  return mount(ProposalDiagnosticActions, {
    props: {
      proposal,
      types: TYPES,
      teachers: [{ id: 1, name: '王明' }],
      courses: [{ id: 9, name: '数学' }],
      classes: [{ id: 10, name: '九（1）班' }],
      grades: [{ id: 2, name: '九年级' }],
      periods: [
        { dayOfWeek: 1, periodNo: 1 },
        { dayOfWeek: 3, periodNo: 1 },
        { dayOfWeek: 5, periodNo: 1 },
      ],
      teacherGroups: [],
      courseGroups: [],
      editable: true,
      createGroup: vi.fn().mockResolvedValue({ ok: true }),
    },
    global: { plugins: [ElementPlus] },
  })
}

describe('ProposalDiagnosticActions', () => {
  it('补齐缺少的数值参数（beforePeriodNo）并发送 values', async () => {
    const wrapper = mountActions({
      proposalId: 'p1',
      sourceText: '数学尽量排上午',
      type: 'MAIN_SUBJECT_MORNING',
      typeName: '主科尽量排上午',
      strength: 'SOFT',
      effectiveHard: false,
      effectiveWeight: 55,
      status: 'NEEDS_INPUT',
      explanation: '数学尽量上午排',
      reason: '请补充「上午截止节次」',
      params: {},
      entries: [],
      candidates: [],
      diagnosticCategory: 'MISSING_DATA',
      blockerDetail: '请补充「上午截止节次」',
      alternativeSuggestion: '请填写上午截止节次。',
      actions: [
        {
          kind: 'FILL_MISSING_FIELDS',
          label: '原地补齐缺失条件并重验',
          groupType: null,
          suggestedName: null,
          missingFields: ['beforePeriodNo'],
          payload: {},
        },
      ],
    })

    const input = wrapper.get('[data-testid="proposal-fill-beforePeriodNo"] input')
    await input.setValue('5')
    await wrapper.get('[data-testid="proposal-fill-submit"]').trigger('click')

    expect(wrapper.emitted('resolve')?.[0]).toEqual([{ values: { beforePeriodNo: 5 } }])
  })

  it('补齐缺少的星期（days）并发送有序数组', async () => {
    const wrapper = mountActions({
      proposalId: 'p2',
      sourceText: '王明每周休息一天',
      type: 'TEACHER_DAY_OFF',
      typeName: '教师固定无课日',
      strength: 'SOFT',
      effectiveHard: false,
      effectiveWeight: 30,
      status: 'NEEDS_INPUT',
      explanation: '王明固定无课日',
      reason: '缺少星期',
      params: {},
      entries: [],
      candidates: [],
      diagnosticCategory: 'MISSING_DATA',
      actions: [
        {
          kind: 'FILL_MISSING_FIELDS',
          label: '原地补齐缺失条件并重验',
          groupType: null,
          suggestedName: null,
          missingFields: ['days'],
          payload: { availableDays: [1, 2, 3, 4, 5] },
        },
      ],
    })

    await wrapper.get('[data-testid="proposal-fill-day-5"] input').setValue(true)
    await wrapper.get('[data-testid="proposal-fill-day-1"] input').setValue(true)
    await wrapper.get('[data-testid="proposal-fill-submit"]').trigger('click')

    expect(wrapper.emitted('resolve')?.[0]).toEqual([{ days: [1, 5] }])
  })

  it('原地建组未选成员时给出明确提示，不发请求', async () => {
    const createGroup = vi.fn()
    const wrapper = mount(ProposalDiagnosticActions, {
      props: {
        proposal: {
          proposalId: 'p3',
          sourceText: '所有行政周五上午不排课',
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
          diagnosticCategory: 'MISSING_DEFINITION_OR_AMBIGUOUS',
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
        types: TYPES,
        teachers: [{ id: 1, name: '王明' }],
        courses: [],
        classes: [],
        grades: [],
        periods: [],
        teacherGroups: [],
        courseGroups: [],
        editable: true,
        createGroup,
      },
      global: { plugins: [ElementPlus] },
    })

    await wrapper.get('[data-testid="proposal-group-submit"]').trigger('click')
    await flushPromises()

    expect(createGroup).not.toHaveBeenCalled()
    expect(wrapper.get('[data-testid="proposal-group-error"]').text()).toContain('教师成员')
  })
})
