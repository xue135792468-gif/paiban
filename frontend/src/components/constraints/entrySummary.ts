import { allTargetLabel, headParams } from './entryModel'
import { dayLabel, hasValue } from './paramValues'
import { isWeeklyNoClass, weeklyClasses } from './weeklyScope'
import type { EntryDraft, ParamDef, TypeDraft } from './types'

export interface SummaryContext {
  teacherNames: Map<number, string>
  courseNames: Map<number, string>
  classNames?: Map<number, string>
  gradeNames?: Map<number, string>
  teacherGroupNames?: Map<number, string>
  courseGroupNames?: Map<number, string>
  timeGroupNames?: Map<number, string>
}

/** `周一第1节` — the compact form used inside a preference slot set. */
export function formatSlot(dayOfWeek: unknown, periodNo: unknown): string {
  const day = hasValue(dayOfWeek) ? dayLabel(dayOfWeek) : '未选星期'
  const period = hasValue(periodNo) ? `第${periodNo}节` : '未选节次'
  return `${day}${period}`
}

function paramText(param: ParamDef, value: unknown, ctx: SummaryContext): string {
  switch (param.name) {
    case 'teacherId':
      return ctx.teacherNames.get(Number(value)) ?? `教师#${value}`
    case 'courseId':
      return ctx.courseNames.get(Number(value)) ?? `课程#${value}`
    case 'classId':
      return ctx.classNames?.get(Number(value)) ?? `行政班#${value}`
    case 'gradeId':
      return ctx.gradeNames?.get(Number(value)) ?? `年级#${value}`
    case 'dayOfWeek':
      return dayLabel(value)
    case 'periodNo':
      return `第${value}节`
    case 'minConsecutive':
      return `连排${value}节`
    case 'minFreeHalfDays':
      return `至少${value}个半天无课`
    case 'minFreeFullDays':
      return `至少${value}天完整无课`
    case 'beforePeriodNo':
      return `上午截止第${value}节`
    default:
      break
  }
  if (param.type === 'INT' || param.type === 'PERIOD') {
    return `${param.label}${value}`
  }
  return String(value)
}

function missingText(param: ParamDef): string {
  if (param.type === 'DAY') {
    return '未选星期'
  }
  if (param.type === 'PERIOD') {
    return '未选节次'
  }
  return `未选${param.label}`
}

/**
 * One-line card title built from the catalogue, e.g.
 * `张伟 · 周三 第2节`, `数学 · 实验室`, `数学 · 连排2节`, `全部课程`, `体育类`.
 * A blank optional target is never rendered as an empty string: it says what the
 * entry actually means (every course / every subject / the sport class).
 */
export function formatEntrySummary(
  params: ParamDef[],
  values: Record<string, unknown>,
  ctx: SummaryContext,
): string {
  const hasCourseParam = params.some((param) => param.name === 'courseId')
  const parts: string[] = []
  params.forEach((param, index) => {
    const value = values[param.name]
    if (!hasValue(value) && hasCourseParam && (param.name === 'gradeId' || param.name === 'classId')) {
      return
    }
    if (param.name === 'activityLabel') {
      if (hasValue(value) && String(value).trim() !== '') {
        parts.push(`活动：${String(value).trim()}`)
      }
      return
    }
    if (param.name === 'periodNo' && !hasValue(value) && hasValue(values.timeGroupId)) {
      return
    }
    let text: string
    if (param.name === 'teacherId' && !hasValue(value) && hasValue(values.teacherGroupId)) {
      text = ctx.teacherGroupNames?.get(Number(values.teacherGroupId)) ?? `教师组#${values.teacherGroupId}`
    } else if (param.name === 'courseId' && !hasValue(value) && hasValue(values.courseGroupId)) {
      text = ctx.courseGroupNames?.get(Number(values.courseGroupId)) ?? `课程组#${values.courseGroupId}`
    } else if (param.name === 'dayOfWeek' && !hasValue(value) && hasValue(values.timeGroupId)) {
      text = ctx.timeGroupNames?.get(Number(values.timeGroupId)) ?? `时间组#${values.timeGroupId}`
    } else {
      text = hasValue(value)
        ? paramText(param, value, ctx)
        : !param.required
          ? allTargetLabel(param)
          : missingText(param)
    }
    // 星期 and 第几节 read as one phrase: `周三 第2节`.
    const previous = params[index - 1]
    if (param.type === 'PERIOD' && previous?.type === 'DAY' && parts.length > 0) {
      parts[parts.length - 1] = `${parts[parts.length - 1]} ${text}`
      return
    }
    parts.push(text)
  })
  return parts.join(' · ')
}

/**
 * A slot-grouped card: the head object(s) plus every slot as an alternative or as a
 * forbidden set. The server keeps one row per slot and ties them with `groupKey`, so
 * the summary says how the card is managed instead of looking like several rules.
 */
export function slotCardSummary(
  row: TypeDraft,
  entry: EntryDraft,
  ctx: SummaryContext,
): string {
  const heads = headParams(row)
  const classes = weeklyClasses(entry)
  const headText = isWeeklyNoClass(row)
    ? (classes === null
      ? '全校（含以后新增班级）'
      : classes.map((id) => ctx.classNames?.get(id) ?? `班级#${id}`).join('、') || '尚未选择班级')
    : heads.length > 0
    ? formatEntrySummary(heads, entry.values, ctx)
    : row.name
  const slots = entry.slots ?? []
  if (slots.length === 0) {
    return `${headText} · 还没有时段`
  }
  const texts = slots.map((slot) => formatSlot(slot.dayOfWeek, slot.periodNo))
  if (texts.length === 1) {
    return `${headText} · ${texts[0]}`
  }
  const joiner = row.code === 'TEACHER_PREFERRED_SLOT' ? ' 或 ' : '、'
  const suffix = row.code === 'TEACHER_PREFERRED_SLOT' ? '（命中任一即满足）' : ''
  return `${headText} · ${texts.join(joiner)}${suffix}`
}
