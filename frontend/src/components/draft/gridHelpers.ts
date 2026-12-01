import type { DraftLesson, DraftPeriod, SwapTargetState } from './types'

const SWAP_PRIORITY = ['swappable', 'checking', 'blocked', 'source', 'foreign'] as const

export function dayName(day: number): string {
  return ['', '周一', '周二', '周三', '周四', '周五', '周六', '周日'][day] ?? `周${day}`
}

export function buildPeriodRows(periods: DraftPeriod[]): Array<{ periodNo: number; time: string }> {
  const map = new Map<number, { periodNo: number; time: string }>()
  periods.forEach((period) => {
    if (!map.has(period.periodNo)) {
      const start = period.startTime?.slice(0, 5) ?? ''
      const end = period.endTime?.slice(0, 5) ?? ''
      map.set(period.periodNo, {
        periodNo: period.periodNo,
        time: start && end ? `${start}-${end}` : '',
      })
    }
  })
  return [...map.values()].sort((a, b) => a.periodNo - b.periodNo)
}

export function buildPeriodIdByCell(periods: DraftPeriod[]): Record<string, number> {
  const map: Record<string, number> = {}
  periods.forEach((period) => {
    map[`${period.dayOfWeek}-${period.periodNo}`] = period.id
  })
  return map
}

export function buildLessonsByCell(lessons: DraftLesson[]): Record<string, DraftLesson[]> {
  const map: Record<string, DraftLesson[]> = {}
  lessons.forEach((lesson) => {
    if (lesson.dayOfWeek != null && lesson.periodNo != null) {
      const key = `${lesson.dayOfWeek}-${lesson.periodNo}`
      ;(map[key] ??= []).push(lesson)
    }
  })
  return map
}

export function swapStateAtCell(
  swapTargets: Record<number, SwapTargetState> | null | undefined,
  lessons: DraftLesson[],
): SwapTargetState | null {
  if (swapTargets == null) return null
  if (lessons.length === 0) return { status: 'blocked', reason: '没有可换的课' }
  const states: SwapTargetState[] = []
  lessons.forEach((lesson) => {
    const state = swapTargets[lesson.id]
    if (state) states.push(state)
  })
  for (const status of SWAP_PRIORITY) {
    const found = states.find((state) => state.status === status)
    if (found) return found
  }
  return { status: 'blocked', reason: '没有可换的课' }
}

export function formatLessonAria(
  lesson: DraftLesson,
  day: number,
  periodNo: number,
  locked: boolean,
  showClassName: boolean,
  swapReason?: string,
): string {
  const when = `${dayName(day)}第${periodNo}节`
  const lockedText = locked ? '，已锁定' : ''
  const className = showClassName && lesson.className ? `，${lesson.className}` : ''
  const swapText = swapReason ? `，${swapReason}` : ''
  return `${lesson.courseName ?? '课程'}，${lesson.teacherName ?? '教师'}${className}，${when}${lockedText}${swapText}`
}

export function formatLessonMeta(lesson: DraftLesson, showClassName: boolean): string {
  if (!showClassName || !lesson.className) return lesson.teacherName ?? ''
  return `${lesson.className} · ${lesson.teacherName ?? ''}`
}
