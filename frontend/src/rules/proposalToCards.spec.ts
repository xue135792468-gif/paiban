import { describe, expect, it } from 'vitest'
import { cardsFromProposal } from './proposalToCards'
import {
  cardsFromState,
  configsFromCards,
  describeSentence,
  type RuleNames,
} from './compiler'
import type { ConstraintConfigDto } from '@/components/constraints/types'
import type { ConstraintProposal, ProposalEntry } from '@/components/constraints/useConstraintAi'

const names: RuleNames = {
  teacher: (id) => ({ 7: '王老师', 8: '李老师' } as Record<number, string>)[id] ?? `教师${id}`,
  course: (id) => ({ 9: '数学', 10: '班会' } as Record<number, string>)[id] ?? `课程${id}`,
  klass: (id) => ({ 1: '九（1）班', 2: '九（2）班', 3: '九（3）班' } as Record<number, string>)[id]
    ?? `班级${id}`,
  grade: (id) => ({ 2: '九年级' } as Record<number, string>)[id] ?? `年级${id}`,
  teacherGroup: (id) => ({ 10: '行政' } as Record<number, string>)[id] ?? `教师组${id}`,
  courseGroup: (id) => ({ 21: '音体美' } as Record<number, string>)[id] ?? `课程组${id}`,
  timeGroup: (id) => ({ 3: '上午', 31: '周一第7节' } as Record<number, string>)[id] ?? `时间组${id}`,
}

function proposal(overrides: Partial<ConstraintProposal>): ConstraintProposal {
  return {
    proposalId: 'p1',
    sourceText: '王老师周三下午不排课',
    type: 'TEACHER_UNAVAILABLE',
    typeName: '教师禁排时段',
    strength: 'HARD',
    effectiveHard: true,
    effectiveWeight: null,
    status: 'READY',
    explanation: '',
    reason: '',
    params: {},
    entries: [],
    candidates: [],
    ...overrides,
  }
}

function slot(extra: Record<string, unknown>, day: number, period: number): ProposalEntry {
  return { params: { ...extra, dayOfWeek: day, periodNo: period } }
}

describe('cardsFromProposal: suggestions become unsaved rule cards', () => {
  it('turns a teacher slot set into one new card and one sentence', () => {
    const result = cardsFromProposal([
      proposal({ entries: [5, 6, 7, 8].map((period) => slot({ teacherId: 7 }, 3, period)) }),
    ], { allClassIds: [] })

    expect(result.rejected).toEqual([])
    expect(result.decisions).toHaveLength(1)
    expect(result.cards).toHaveLength(1)

    const card = result.cards[0]
    expect(card.cardId).toBeTruthy()
    expect(card.key).toBe(`card:${card.cardId}`)
    expect(card.sentences).toHaveLength(1)

    const sentence = card.sentences[0]
    expect(sentence.type).toBe('TEACHER_UNAVAILABLE')
    expect(sentence.teacherId).toBe(7)
    expect(sentence.days).toEqual([3])
    expect(sentence.periodNos).toEqual([5, 6, 7, 8])
    expect(sentence.entryIds).toEqual({})
    expect(sentence.groupKey).toBe(`${card.cardId}:0`)
    expect(sentence.key).toBe(`group:${card.cardId}:0`)
    expect(describeSentence(sentence, names)).toBe('王老师 周三第 5、6、7、8 节 不上课')
  })

  it('splits two teachers into two cards', () => {
    const result = cardsFromProposal([
      proposal({
        entries: [
          ...[5, 6, 7, 8].map((period) => slot({ teacherId: 7 }, 3, period)),
          ...[5, 6, 7, 8].map((period) => slot({ teacherId: 8 }, 4, period)),
        ],
      }),
    ], { allClassIds: [] })

    expect(result.cards).toHaveLength(2)
    expect(result.cards.map((card) => card.sentences[0].teacherId)).toEqual([7, 8])
    expect(result.decisions).toHaveLength(1)
  })

  it('reads full class coverage as one school-wide rule', () => {
    const result = cardsFromProposal([
      proposal({
        type: 'CLASS_UNAVAILABLE',
        typeName: '班级禁排时段',
        entries: [slot({ classId: 1 }, 1, 1), slot({ classId: 2 }, 1, 1)],
      }),
    ], { allClassIds: [1, 2] })

    expect(result.rejected).toEqual([])
    expect(result.cards).toHaveLength(1)
    const sentence = result.cards[0].sentences[0]
    expect(sentence.classId).toBeNull()
    expect(sentence.exceptionClassIds).toEqual([])
    expect(describeSentence(sentence, names)).toBe('全校 周一第 1 节 不上课')
  })

  it('reads partial class coverage as "every class except"', () => {
    const result = cardsFromProposal([
      proposal({
        type: 'CLASS_UNAVAILABLE',
        typeName: '班级禁排时段',
        entries: [slot({ classId: 1 }, 1, 1), slot({ classId: 2 }, 1, 1)],
      }),
    ], { allClassIds: [1, 2, 3] })

    expect(result.rejected).toEqual([])
    expect(result.cards).toHaveLength(1)
    const sentence = result.cards[0].sentences[0]
    expect(sentence.classId).toBeNull()
    expect(sentence.exceptionClassIds).toEqual([3])
    expect(describeSentence(sentence, names)).toBe('全校 周一第 1 节 不上课，除了 九（3）班')
  })

  it('keeps distinct per-class groupKeys from normalizer as separate class cards instead of whole-school-except', () => {
    const result = cardsFromProposal([
      proposal({
        type: 'CLASS_UNAVAILABLE',
        typeName: '每周不上课时段',
        entries: [
          { params: { classId: 1, dayOfWeek: 1, periodNo: 7, activityLabel: '年级班会' }, groupKey: 'nl-1-p1-c1' },
          { params: { classId: 2, dayOfWeek: 1, periodNo: 7, activityLabel: '年级班会' }, groupKey: 'nl-1-p1-c2' },
        ],
      }),
    ], { allClassIds: [1, 2, 3] })

    expect(result.rejected).toEqual([])
    expect(result.cards).toHaveLength(2)
    expect(result.cards.map((card) => card.sentences[0].classId)).toEqual([1, 2])
    expect(result.cards.every((card) => card.sentences[0].exceptionClassIds.length === 0)).toBe(true)
    expect(describeSentence(result.cards[0].sentences[0], names)).toBe('九（1）班 周一第 7 节 不上课（年级班会）')
    expect(describeSentence(result.cards[1].sentences[0], names)).toBe('九（2）班 周一第 7 节 不上课（年级班会）')
  })

  it('keeps the global teacher scope when the suggestion names no teacher', () => {
    const result = cardsFromProposal([
      proposal({
        type: 'TEACHER_MAX_PER_DAY',
        typeName: '教师每天最多节数',
        entries: [{ params: { maxPerDay: 4 } }],
        effectiveWeight: 60,
      }),
    ], { allClassIds: [] })

    expect(result.rejected).toEqual([])
    expect(result.cards).toHaveLength(1)
    const sentence = result.cards[0].sentences[0]
    expect(sentence.teacherId).toBeNull()
    expect(sentence.amount).toBe(4)
    expect(describeSentence(sentence, names)).toBe('所有教师 每天最多 4 节')
  })

  it('converts a switch suggestion into one card', () => {
    const result = cardsFromProposal([
      proposal({ type: 'CLASS_GAP_MINIMIZED', typeName: '班级不空堂', entries: [] }),
    ], { allClassIds: [] })

    expect(result.rejected).toEqual([])
    expect(result.cards).toHaveLength(1)
    expect(result.cards[0].sentences[0].type).toBe('CLASS_GAP_MINIMIZED')
    expect(describeSentence(result.cards[0].sentences[0], names)).toBe('班级 不空堂')
  })

  it('rejects a type the rule page does not manage', () => {
    const result = cardsFromProposal([
      proposal({ type: 'TEACHER_CONFLICT', typeName: '教师冲突', entries: [{ params: {} }] }),
    ], { allClassIds: [] })

    expect(result.cards).toEqual([])
    expect(result.decisions).toEqual([])
    expect(result.rejected).toHaveLength(1)
    expect(result.rejected[0].typeName).toBe('教师冲突')
    expect(result.rejected[0].reason).toContain('暂不支持在规则页添加')
  })

  it('rejects a non-switch suggestion without any entries', () => {
    const result = cardsFromProposal([
      proposal({ type: 'COURSE_UNAVAILABLE', typeName: '课程禁排时段', entries: [] }),
    ], { allClassIds: [] })

    expect(result.cards).toEqual([])
    expect(result.rejected).toHaveLength(1)
    expect(result.rejected[0].reason).toContain('没有可转换的条件')
  })

  it('rejects an unresolved suggestion with the server reason', () => {
    const result = cardsFromProposal([
      proposal({ status: 'NEEDS_INPUT', reason: '同名教师需要选择' }),
    ], { allClassIds: [] })

    expect(result.cards).toEqual([])
    expect(result.rejected[0].reason).toBe('同名教师需要选择')
  })

  it('records the confirmed rows, type and action in the decision', () => {
    const entries = [5, 6, 7, 8].map((period) => slot({ teacherId: 7 }, 3, period))
    const result = cardsFromProposal([
      proposal({ explanation: '周三下午全部禁排', entries }),
    ], { allClassIds: [] })

    expect(result.decisions).toEqual([{
      proposalId: 'p1',
      action: 'ADDED',
      type: 'TEACHER_UNAVAILABLE',
      reason: '周三下午全部禁排',
      entries: entries.map((entry) => entry.params),
    }])
  })

  it('losslessly converts COURSE_FIXED_SLOT with grade/class/courseGroup/timeGroup and round-trips', () => {
    const result = cardsFromProposal([
      proposal({
        proposalId: 'p1',
        type: 'COURSE_FIXED_SLOT',
        typeName: '课程固排',
        strength: 'HARD',
        effectiveHard: true,
        entries: [slot({ courseId: 9, gradeId: 2 }, 1, 7)],
      }),
      proposal({
        proposalId: 'p2',
        type: 'COURSE_FIXED_SLOT',
        typeName: '课程固排',
        strength: 'SOFT',
        effectiveHard: false,
        effectiveWeight: 100,
        entries: [{ params: { courseGroupId: 21, classId: 3, timeGroupId: 31 } }],
      }),
    ], { allClassIds: [1, 2, 3] })

    expect(result.rejected).toEqual([])
    expect(result.cards).toHaveLength(2)

    const [first, second] = result.cards
    expect(first.sentences[0]).toMatchObject({
      type: 'COURSE_FIXED_SLOT',
      courseId: 9,
      gradeId: 2,
      classId: null,
      days: [1],
      periodNos: [7],
      strength: 'HARD',
    })
    expect(describeSentence(first.sentences[0], names)).toBe('九年级 数学 固定排在 周一第 7 节')

    expect(second.sentences[0]).toMatchObject({
      type: 'COURSE_FIXED_SLOT',
      courseGroupId: 21,
      courseId: null,
      classId: 3,
      gradeId: null,
      timeGroupId: 31,
      strength: 'SOFT',
    })
    expect(describeSentence(second.sentences[0], names)).toBe('九（3）班 音体美 每门固定排在 周一第7节')

    const payload = configsFromCards([], result.cards, { classIds: [1, 2, 3] })
    const reloaded = cardsFromState(payload as unknown as ConstraintConfigDto[], { allClassIds: [1, 2, 3] })
    expect(reloaded).toHaveLength(2)
    expect(reloaded[0].sentences[0]).toMatchObject({ courseId: 9, gradeId: 2, days: [1], periodNos: [7] })
    expect(reloaded[1].sentences[0]).toMatchObject({ courseGroupId: 21, classId: 3, timeGroupId: 31, strength: 'SOFT' })
  })

  it('splits COURSE_FIXED_SLOT entries with different course scopes into separate cards', () => {
    const result = cardsFromProposal([
      proposal({
        type: 'COURSE_FIXED_SLOT',
        typeName: '课程固排',
        entries: [
          slot({ courseId: 9, gradeId: 2 }, 1, 7),
          slot({ courseId: 9, classId: 3 }, 2, 7),
        ],
      }),
    ], { allClassIds: [1, 2, 3] })

    expect(result.rejected).toEqual([])
    expect(result.cards).toHaveLength(2)
    expect(result.cards[0].sentences[0].gradeId).toBe(2)
    expect(result.cards[1].sentences[0].classId).toBe(3)
  })

  it('preserves activityLabel and exceptClassIds (including with timeGroupId) on CLASS_UNAVAILABLE', () => {
    const result = cardsFromProposal([
      proposal({
        proposalId: 'p1',
        type: 'CLASS_UNAVAILABLE',
        typeName: '每周不上课时段',
        entries: [slot({ activityLabel: '全体教师会议' }, 5, 7)],
      }),
      proposal({
        proposalId: 'p2',
        type: 'CLASS_UNAVAILABLE',
        typeName: '每周不上课时段',
        entries: [
          { params: { classId: 1, timeGroupId: 3, activityLabel: '教研' } },
          { params: { classId: 2, timeGroupId: 3, activityLabel: '教研' } },
        ],
      }),
    ], { allClassIds: [1, 2, 3] })

    expect(result.rejected).toEqual([])
    expect(result.cards).toHaveLength(2)
    expect(result.cards[0].sentences[0]).toMatchObject({
      type: 'CLASS_UNAVAILABLE',
      classId: null,
      activityLabel: '全体教师会议',
      days: [5],
      periodNos: [7],
    })
    expect(describeSentence(result.cards[0].sentences[0], names)).toBe('全校 周五第 7 节 不上课（全体教师会议）')

    expect(result.cards[1].sentences[0]).toMatchObject({
      type: 'CLASS_UNAVAILABLE',
      classId: null,
      exceptionClassIds: [3],
      timeGroupId: 3,
      activityLabel: '教研',
    })
    expect(describeSentence(result.cards[1].sentences[0], names)).toBe('全校 上午 不上课（教研），除了 九（3）班')

    const payload = configsFromCards([], result.cards, { classIds: [1, 2, 3] })
    const reloaded = cardsFromState(payload as unknown as ConstraintConfigDto[], { allClassIds: [1, 2, 3] })
    expect(reloaded).toHaveLength(2)
    expect(reloaded[1].sentences[0].exceptionClassIds).toEqual([3])
    expect(reloaded[1].sentences[0].timeGroupId).toBe(3)
    expect(reloaded[1].sentences[0].activityLabel).toBe('教研')
  })

  it('preserves teacherGroupId without collapsing distinct teacher groups', () => {
    const result = cardsFromProposal([
      proposal({
        entries: [
          ...[1, 2, 3, 4].map((p) => slot({ teacherGroupId: 10 }, 5, p)),
          ...[5, 6].map((p) => slot({ teacherGroupId: 11 }, 5, p)),
        ],
      }),
    ], { allClassIds: [] })

    expect(result.rejected).toEqual([])
    expect(result.cards).toHaveLength(2)
    expect(result.cards[0].sentences[0]).toMatchObject({ teacherGroupId: 10, teacherId: null, days: [5], periodNos: [1, 2, 3, 4] })
    expect(result.cards[1].sentences[0]).toMatchObject({ teacherGroupId: 11, teacherId: null, days: [5], periodNos: [5, 6] })
  })

  it('converts COURSE_UNAVAILABLE, MAIN_SUBJECT_MORNING and COURSE_MAX_PER_DAY with group and scope', () => {
    const result = cardsFromProposal([
      proposal({
        proposalId: 'p1',
        type: 'COURSE_UNAVAILABLE',
        typeName: '课程禁排时段',
        strength: 'SOFT',
        effectiveHard: false,
        effectiveWeight: 100,
        entries: [{ params: { courseGroupId: 21, timeGroupId: 3 } }],
      }),
      proposal({
        proposalId: 'p2',
        type: 'MAIN_SUBJECT_MORNING',
        typeName: '主科尽量排上午',
        strength: 'SOFT',
        effectiveHard: false,
        effectiveWeight: 55,
        entries: [{ params: { courseId: 9, gradeId: 2, beforePeriodNo: 4 } }],
      }),
      proposal({
        proposalId: 'p3',
        type: 'COURSE_MAX_PER_DAY',
        typeName: '课程一天最多 N 节',
        strength: 'HARD',
        effectiveHard: true,
        entries: [{ params: { courseId: 9, classId: 1, maxPerDay: 1 } }],
      }),
    ], { allClassIds: [1, 2, 3] })

    expect(result.rejected).toEqual([])
    expect(result.cards).toHaveLength(3)
    expect(result.cards[0].sentences[0]).toMatchObject({ type: 'COURSE_UNAVAILABLE', courseGroupId: 21, timeGroupId: 3, strength: 'SOFT' })
    expect(result.cards[1].sentences[0]).toMatchObject({ type: 'MAIN_SUBJECT_MORNING', courseId: 9, gradeId: 2, amount: 4, strength: 'SOFT' })
    expect(result.cards[2].sentences[0]).toMatchObject({ type: 'COURSE_MAX_PER_DAY', courseId: 9, classId: 1, amount: 1, strength: 'HARD' })
  })
})
