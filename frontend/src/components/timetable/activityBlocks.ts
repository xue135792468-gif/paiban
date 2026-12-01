export interface ClassActivityBlock {
  classId: number
  periodId: number
  dayOfWeek: number
  periodNo: number
  activityLabel: string
}

export interface TeacherActivityBlock {
  periodId: number
  dayOfWeek: number
  periodNo: number
  activityLabel: string
}

export interface ActivityBlocksResponse {
  classBlocks: ClassActivityBlock[]
  teacherBlocks: TeacherActivityBlock[]
}

export interface TimetableLessonCell {
  courseName?: string
  teacherName?: string
  substituted: boolean
  substitutionType?: 'SWAP' | 'COVER'
}

export function emptyActivityBlocks(): ActivityBlocksResponse {
  return { classBlocks: [], teacherBlocks: [] }
}

export function normalizeActivityBlocks(payload: unknown): ActivityBlocksResponse {
  if (!payload || typeof payload !== 'object' || Array.isArray(payload)) {
    return emptyActivityBlocks()
  }
  const obj = payload as Partial<ActivityBlocksResponse>
  return {
    classBlocks: Array.isArray(obj.classBlocks) ? obj.classBlocks : [],
    teacherBlocks: Array.isArray(obj.teacherBlocks) ? obj.teacherBlocks : [],
  }
}

export function slotKey(dayOfWeek: number, periodNo: number): string {
  return `${dayOfWeek}-${periodNo}`
}

export function buildClassActivityMap(blocks: ClassActivityBlock[]): Map<number, Record<string, string>> {
  const map = new Map<number, Record<string, string>>()
  blocks.forEach((block) => {
    const label = block.activityLabel?.trim()
    if (!label) return
    const cells = map.get(block.classId) ?? {}
    cells[slotKey(block.dayOfWeek, block.periodNo)] = label
    map.set(block.classId, cells)
  })
  return map
}

export function buildTeacherActivityMap(blocks: TeacherActivityBlock[]): Record<string, string> {
  const map: Record<string, string> = {}
  blocks.forEach((block) => {
    const label = block.activityLabel?.trim()
    if (!label) return
    map[slotKey(block.dayOfWeek, block.periodNo)] = label
  })
  return map
}

export function activityLabelAt(
  mode: 'class' | 'teacher' | 'school',
  targetId: number | null,
  classMap: Map<number, Record<string, string>>,
  teacherMap: Record<string, string>,
  dayOfWeek: number,
  periodNo: number,
): string {
  const key = slotKey(dayOfWeek, periodNo)
  if (mode === 'teacher') {
    return teacherMap[key] ?? ''
  }
  if (mode === 'class' && targetId != null) {
    return classMap.get(targetId)?.[key] ?? ''
  }
  return ''
}

export function formatSchoolCellText(
  entry: TimetableLessonCell | undefined,
  activityLabel: string,
): string {
  if (!entry) {
    return activityLabel
  }
  const sub = entry.substituted ? (entry.substitutionType === 'SWAP' ? '（调）' : '（代）') : ''
  const base = `${entry.courseName} · ${entry.teacherName}${sub}`
  return activityLabel ? `${base}（占位冲突：${activityLabel}）` : base
}
