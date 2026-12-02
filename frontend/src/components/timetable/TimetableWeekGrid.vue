<template>
  <div class="grid" :style="{ gridTemplateColumns: `96px repeat(${days.length}, minmax(150px, 1fr))` }">
    <div class="corner">节次</div>
    <div v-for="day in days" :key="`h-${day}`" class="day-head">{{ dayName(day) }}</div>
    <template v-for="row in periodRows" :key="`r-${row.periodNo}`">
      <div class="row-head">
        <div class="row-title">第{{ row.periodNo }}节</div>
        <div class="row-time">{{ row.time }}</div>
      </div>
      <div v-for="day in days" :key="`c-${day}-${row.periodNo}`" class="cell">
        <el-tooltip
          v-if="cellAt(day, row.periodNo)"
          :content="tooltip(cellAt(day, row.periodNo)!, activityAt(day, row.periodNo))"
          placement="top"
        >
          <div class="lesson" :style="{ background: courseColor(cellAt(day, row.periodNo)!.courseId) }">
            <div class="lesson-course">
              {{ cellAt(day, row.periodNo)!.courseName }}
              <el-tag
                v-if="cellAt(day, row.periodNo)!.substituted"
                size="small"
                :type="cellAt(day, row.periodNo)!.substitutionType === 'SWAP' ? 'warning' : 'info'"
              >
                {{ cellAt(day, row.periodNo)!.substitutionType === 'SWAP' ? '调' : '代' }}
              </el-tag>
            </div>
            <div class="lesson-meta">{{ cellAt(day, row.periodNo)!.teacherName }}</div>
            <div v-if="activityAt(day, row.periodNo)" class="activity-conflict">
              占位冲突：{{ activityAt(day, row.periodNo) }}
            </div>
          </div>
        </el-tooltip>
        <div
          v-else-if="activityAt(day, row.periodNo)"
          class="activity-block"
          data-testid="timetable-activity-block"
          :title="`固定活动占位：${activityAt(day, row.periodNo)}`"
        >
          {{ activityAt(day, row.periodNo) }}
        </div>
        <div v-else class="empty-cell">—</div>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
export interface TimetableGridEntry {
  id: number
  courseId: number
  courseName?: string
  teacherName?: string
  dayOfWeek: number
  periodNo: number
  substituted: boolean
  substitutionType?: 'SWAP' | 'COVER'
  originalTeacherName?: string
  substitutionReason?: string
  note?: string
}

const props = defineProps<{
  days: number[]
  periodRows: Array<{ periodNo: number; time: string }>
  entries: TimetableGridEntry[]
  courses: Array<{ id: number; color?: string }>
  activityAt: (day: number, periodNo: number) => string
}>()

const palette = ['#AEC6CF', '#FFD1DC', '#B5EAD7', '#FFDAC1', '#C7CEEA', '#E2F0CB', '#F1C0E8', '#FDFD96']

function dayName(day: number) {
  return ['', '周一', '周二', '周三', '周四', '周五', '周六', '周日'][day] ?? `周${day}`
}

function courseColor(courseId: number) {
  const course = props.courses.find((item) => item.id === courseId)
  return course?.color || palette[courseId % palette.length]
}

function cellAt(day: number, periodNo: number) {
  return props.entries.find((entry) => entry.dayOfWeek === day && entry.periodNo === periodNo)
}

function tooltip(entry: TimetableGridEntry, activityLabel = '') {
  const base = `${entry.courseName} · ${entry.teacherName}`
  const conflictSuffix = activityLabel ? `；占用固定活动：${activityLabel}` : ''
  if (!entry.substituted) return `${base}${conflictSuffix}`
  const reason = entry.substitutionReason ? `；原因：${entry.substitutionReason}` : ''
  const kind = entry.substitutionType === 'SWAP' ? '调课' : '代课'
  return `${base}（${kind}）；原教师：${entry.originalTeacherName ?? '—'}${reason}；${entry.note ?? ''}${conflictSuffix}`
}
</script>

<style scoped>
.grid {
  display: grid;
  border-top: 1px solid #eef0f5;
  border-left: 1px solid #eef0f5;
  min-width: 860px;
}
.corner,
.day-head,
.row-head,
.cell {
  border-right: 1px solid #eef0f5;
  border-bottom: 1px solid #eef0f5;
}
.corner,
.day-head {
  background: #f8fafc;
  padding: 10px 8px;
  font-weight: 600;
  text-align: center;
  font-size: 13px;
}
.row-head {
  padding: 8px;
  background: #fbfcfe;
  display: flex;
  flex-direction: column;
  gap: 2px;
  justify-content: center;
}
.row-title {
  font-weight: 600;
  font-size: 13px;
}
.row-time {
  font-size: 11px;
  color: var(--paiban-muted);
}
.cell {
  min-height: 68px;
  padding: 4px;
  display: flex;
  align-items: stretch;
}
.empty-cell {
  color: #cbd2e0;
  margin: auto;
  font-size: 12px;
}
.activity-block {
  flex: 1;
  border-radius: 8px;
  padding: 6px 8px;
  background: #f1f3f5;
  border: 1px solid #e2e6ed;
  color: #303133;
  font-size: 12px;
  font-weight: 600;
  display: flex;
  align-items: center;
  justify-content: center;
  text-align: center;
}
.activity-conflict {
  font-size: 11px;
  margin-top: 2px;
  color: #b42318;
}
.lesson {
  flex: 1;
  border-radius: 8px;
  padding: 6px 8px;
  border: 1px solid rgba(0, 0, 0, 0.06);
  color: #2b3245;
  overflow: hidden;
}
.lesson-course {
  font-weight: 600;
  font-size: 13px;
  display: flex;
  align-items: center;
  gap: 4px;
}
.lesson-meta {
  font-size: 11px;
  margin-top: 3px;
  color: #4b5563;
}
</style>
