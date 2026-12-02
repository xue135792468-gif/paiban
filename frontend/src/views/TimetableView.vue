<template>
  <div class="timetable-page">
    <div class="page-heading" data-testid="timetable-title-actions">
      <div>
        <h2>课表</h2>
        <p class="subtitle">
          按行政班、教师或全校查看已发布课表
          <InfoTooltip field="timetable.substitutionMark" />
        </p>
      </div>
      <el-dropdown v-if="canExport" @command="exportFile">
        <el-button type="primary" data-testid="timetable-export">
          <el-icon><Download /></el-icon>
          <span>导出</span>
        </el-button>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item command="pdf">导出 PDF</el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
    </div>
    <div class="toolbar" data-testid="timetable-filters">
      <div class="actions">
        <el-radio-group v-if="canViewAll || canViewClassScope" v-model="mode" @change="onModeChange">
          <el-radio-button v-if="canViewAll || headClasses.length > 0" value="class">行政班</el-radio-button>
          <el-radio-button value="teacher">教师</el-radio-button>
          <el-radio-button v-if="canViewAll" value="school">全校</el-radio-button>
        </el-radio-group>
        <el-tag v-else effect="plain">我的课表</el-tag>
        <el-select
          v-if="(canViewAll || canViewClassScope) && mode !== 'school'"
          v-model="targetId"
          filterable
          style="width: 200px"
          @change="onFilterChange"
        >
          <el-option v-for="option in targets" :key="option.id" :label="option.name" :value="option.id" />
        </el-select>
        <el-date-picker
          v-model="date"
          type="date"
          value-format="YYYY-MM-DD"
          placeholder="选择日期"
          style="width: 160px"
          @change="onFilterChange"
        />
        <el-radio-group v-model="view" @change="onFilterChange">
          <el-radio-button value="latest">最新</el-radio-button>
          <el-radio-button value="baseline">原始</el-radio-button>
        </el-radio-group>
        <InfoTooltip field="timetable.view" />
      </div>
    </div>

    <el-alert
      v-if="published === null"
      title="当前学期还没有发布课表，可在「课表工作台」发布后再查看。"
      type="warning"
      :closable="false"
      show-icon
      class="notice"
    />

    <el-card v-loading="loading" shadow="never">
      <EmptyStateGuide
        v-if="!hasData"
        title="暂无课表数据"
        :description="emptyDescription"
        :button-text="showSchedulingGuide ? '去课表工作台' : undefined"
        :button-to="showSchedulingGuide ? '/workbench' : undefined"
        help-slug="timetable"
        help-anchor="views"
      />

      <template v-else-if="mode === 'school'">
        <el-table-v2
          :columns="schoolColumns"
          :data="schoolRows"
          :width="1180"
          :height="620"
          :row-height="46"
          fixed
        />
      </template>

      <template v-else>
        <TimetableWeekGrid
          :days="days"
          :period-rows="periodRows"
          :entries="entries"
          :courses="courses"
          :activity-at="activityAt"
        />
      </template>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Download } from '@element-plus/icons-vue'
import { http } from '@/api/http'
import EmptyStateGuide from '@/components/EmptyStateGuide.vue'
import TimetableWeekGrid from '@/components/timetable/TimetableWeekGrid.vue'
import { canManageDrafts } from '@/constants/permissions'
import { useAuthStore } from '@/stores/auth'
import InfoTooltip from '@/components/InfoTooltip.vue'
import { serverMessage } from '@/api/errors'
import { today } from '@/components/substitution/types'
import { buildTimetableQuery, resolveTimetableFilters } from '@/components/timetable/timetableQuery'
import {
  activityLabelAt,
  buildClassActivityMap,
  buildTeacherActivityMap,
  emptyActivityBlocks,
  formatSchoolCellText,
  normalizeActivityBlocks,
  slotKey,
  type ActivityBlocksResponse,
} from '@/components/timetable/activityBlocks'

interface Entry {
  id: number
  classId: number
  className?: string
  courseId: number
  courseName?: string
  teacherId: number
  teacherName?: string
  periodId: number
  dayOfWeek: number
  periodNo: number
  substituted: boolean
  substitutionType?: 'SWAP' | 'COVER'
  substituteTeacherName?: string
  originalTeacherName?: string
  substitutionReason?: string
  note?: string
}

interface Period {
  id: number
  dayOfWeek: number
  periodNo: number
  label: string
  startTime: string
  endTime: string
}

interface Option {
  id: number
  name: string
  headTeacherId?: number | null
}

interface Course {
  id: number
  color?: string
}

interface PublishInfo {
  published: boolean
  draftId?: number | null
  draftName?: string | null
  publishedAt?: string | null
  withdrawnAt?: string | null
  status?: string | null
}

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const canExport = computed(() => auth.hasPermission('export:timetable'))
const canViewAll = computed(() => auth.hasPermission('timetable:view'))
const canViewClassScope = computed(() => auth.hasPermission('timetable:view:class'))
// 票 01：老师新增的「查看全部课表」只是只读扩权，不是排课/编辑能力。
const canManageSchedule = computed(() => canManageDrafts((permission) => auth.hasPermission(permission)))
const headClasses = computed(() =>
  classes.value.filter((item) => item.headTeacherId != null && item.headTeacherId === auth.user?.teacherId),
)

const mode = ref<'class' | 'teacher' | 'school'>('class')
const view = ref<'latest' | 'baseline'>('latest')
const date = ref<string>(today())
const targetId = ref<number | null>(null)
const entries = ref<Entry[]>([])
const periods = ref<Period[]>([])
const classes = ref<Option[]>([])
const teachers = ref<Option[]>([])
const courses = ref<Course[]>([])
const published = ref<PublishInfo | null | undefined>(undefined)
const activityBlocks = ref<ActivityBlocksResponse>(emptyActivityBlocks())
const loading = ref(false)
// 引导期允许学校还没有当前学期；没有它时任何依赖学期的接口都会 400。
const currentSemesterId = ref<number | null>(null)

const days = computed(() => {
  const set = new Set<number>()
  periods.value.forEach((period) => set.add(period.dayOfWeek))
  return [...set].sort((a, b) => a - b)
})

const periodRows = computed(() => {
  const map = new Map<number, { periodNo: number; time: string }>()
  periods.value.forEach((period) => {
    if (!map.has(period.periodNo)) {
      map.set(period.periodNo, {
        periodNo: period.periodNo,
        time: `${period.startTime.slice(0, 5)}-${period.endTime.slice(0, 5)}`,
      })
    }
  })
  return [...map.values()].sort((a, b) => a.periodNo - b.periodNo)
})

const targets = computed(() => {
  if (mode.value === 'class') return canViewAll.value ? classes.value : headClasses.value
  return teachers.value
})

const classActivityMap = computed(() => buildClassActivityMap(activityBlocks.value.classBlocks))
const teacherActivityMap = computed(() => buildTeacherActivityMap(activityBlocks.value.teacherBlocks))

const hasVisibleActivity = computed(() => {
  if (!published.value) return false
  if (mode.value === 'teacher') return Object.keys(teacherActivityMap.value).length > 0
  if (mode.value === 'class' && targetId.value != null) {
    return Object.keys(classActivityMap.value.get(targetId.value) ?? {}).length > 0
  }
  return false
})

const hasData = computed(() =>
  Boolean(published.value) && (
    mode.value === 'school'
      ? schoolGroups.value.length > 0
      : entries.value.length > 0 || hasVisibleActivity.value
  ),
)

// Without a published timetable the empty grid is a dead end, so point the
// reader at the place that produces one (scheduling). Teachers cannot run
// scheduling, hence the permission check rather than a bare route push.
const showSchedulingGuide = computed(() => !published.value && auth.hasPermission('scheduling:run'))

const emptyDescription = computed(() => {
  if (currentSemesterId.value == null) {
    return '学校尚未设置当前学期，请联系教务处。'
  }
  if (!published.value) {
    return '当前学期还没有发布课表，可在「课表工作台」发布后再查看；如基础数据尚未录入，可从初始化向导开始。'
  }
  return '当前查看对象在所选日期没有课节，试试切换查看对象或日期。'
})

const schoolGroups = computed(() => {
  const map = new Map<number, { classId: number; className: string; cells: Record<string, Entry> }>()
  classes.value.forEach((item) => map.set(item.id, { classId: item.id, className: item.name, cells: {} }))
  entries.value.forEach((entry) => {
    const group = map.get(entry.classId)
    if (group) {
      group.cells[slotKey(entry.dayOfWeek, entry.periodNo)] = entry
    }
  })
  return [...map.values()].filter((group) =>
    Object.keys(group.cells).length > 0 ||
    Object.keys(classActivityMap.value.get(group.classId) ?? {}).length > 0,
  )
})

function dayName(day: number) {
  return ['', '周一', '周二', '周三', '周四', '周五', '周六', '周日'][day] ?? `周${day}`
}

function schoolCell(group: { classId: number; cells: Record<string, Entry> }, day: number, periodNo: number) {
  const key = slotKey(day, periodNo)
  const entry = group.cells[key]
  const activity = classActivityMap.value.get(group.classId)?.[key] ?? ''
  return formatSchoolCellText(entry, activity)
}

// ADR-0017: the school-wide table is virtualised instead of rendering every class at once.
const schoolRows = computed(() => {
  const rows: Array<Record<string, string | number>> = []
  let id = 0
  schoolGroups.value.forEach((group) => {
    periodRows.value.forEach((row) => {
      const record: Record<string, string | number> = {
        id: id++,
        className: group.className,
        period: `第${row.periodNo}节 ${row.time}`,
      }
      days.value.forEach((day) => {
        record[`d${day}`] = schoolCell(group, day, row.periodNo)
      })
      rows.push(record)
    })
  })
  return rows
})

const schoolColumns = computed(() => [
  { key: 'className', dataKey: 'className', title: '行政班', width: 140, fixed: true },
  { key: 'period', dataKey: 'period', title: '节次', width: 150, fixed: true },
  ...days.value.map((day) => ({
    key: `d${day}`,
    dataKey: `d${day}`,
    title: dayName(day),
    width: 160,
  })),
])

function activityAt(day: number, periodNo: number): string {
  if (!published.value) return ''
  return activityLabelAt(
    mode.value,
    targetId.value,
    classActivityMap.value,
    teacherActivityMap.value,
    day,
    periodNo,
  )
}

function syncQuery() {
  const next = buildTimetableQuery({
    mode: mode.value,
    targetId: targetId.value,
    date: date.value,
    view: view.value,
  })
  const current = route.query
  const same =
    current.mode === next.mode &&
    (current.id ?? undefined) === next.id &&
    (current.date ?? undefined) === next.date &&
    current.view === next.view
  if (!same) {
    void router.replace({ query: next })
  }
}

function onFilterChange() {
  syncQuery()
  load()
}

function onModeChange() {
  if (mode.value === 'school') {
    targetId.value = null
  } else {
    targetId.value = targets.value.length > 0 ? targets.value[0].id : null
  }
  onFilterChange()
}

async function load() {
  if (currentSemesterId.value == null) {
    // 没有当前学期时班级/作息/课表接口都会 400，不发这些依赖请求。
    entries.value = []
    activityBlocks.value = emptyActivityBlocks()
    return
  }
  loading.value = true
  try {
    const blocksPromise = published.value
      ? http.get('/timetable/activity-blocks').then((res) => normalizeActivityBlocks(res.data))
      : Promise.resolve(emptyActivityBlocks())
    if (mode.value === 'school') {
      const [{ data }, blocks] = await Promise.all([
        http.get('/timetable/school', { params: { view: view.value, date: date.value } }),
        blocksPromise,
      ])
      entries.value = data.entries
      activityBlocks.value = blocks
    } else if (targetId.value != null) {
      const [{ data }, blocks] = await Promise.all([
        http.get(`/timetable/${mode.value}/${targetId.value}`, {
          params: { view: view.value, date: date.value },
        }),
        blocksPromise,
      ])
      entries.value = data
      activityBlocks.value = blocks
    } else {
      entries.value = []
      activityBlocks.value = await blocksPromise
    }
  } catch (e: any) {
    ElMessage.error(serverMessage(e, '加载课表失败'))
    entries.value = []
    activityBlocks.value = emptyActivityBlocks()
  } finally {
    loading.value = false
  }
}

async function exportFile(format: string) {
  if (mode.value !== 'school' && targetId.value == null) {
    ElMessage.warning('请先选择要导出的对象')
    return
  }
  const path =
    mode.value === 'school'
      ? `/timetable/school/export/${format}`
      : `/timetable/${mode.value}/${targetId.value}/export/${format}`
  try {
    const { data } = await http.get(path, {
      params: { view: view.value, date: date.value },
      responseType: 'blob',
    })
    const url = URL.createObjectURL(data)
    const anchor = document.createElement('a')
    anchor.href = url
    anchor.download = '课表.pdf'
    anchor.click()
    URL.revokeObjectURL(url)
  } catch {
    ElMessage.error('导出失败')
  }
}

onMounted(async () => {
  // 教师/课程选项不依赖学期，可与当前学期查询并行；班级列表依赖学期，稍后再取。
  const [teacherRes, courseRes, currentRes] = await Promise.all([
    http.get('/teachers/options'),
    http.get('/courses'),
    http.get('/semesters/current', { validateStatus: (status) => status < 500 }),
  ])
  teachers.value = teacherRes.data
  courses.value = courseRes.data
  if (currentRes.status !== 204 && currentRes.data) {
    currentSemesterId.value = currentRes.data.id
    const [classRes, periodRes, publishRes] = await Promise.all([
      http.get('/classes'),
      http.get(`/semesters/${currentSemesterId.value}/periods`),
      http.get('/timetable/publish-info'),
    ])
    classes.value = classRes.data
    periods.value = periodRes.data
    published.value = publishRes.data?.published ? publishRes.data : null
  }
  const resolved = resolveTimetableFilters(route.query, {
    canViewAll: canViewAll.value,
    canViewClassScope: canViewClassScope.value,
    canManageSchedule: canManageSchedule.value,
    ownTeacherId: auth.user?.teacherId ?? null,
    classes: classes.value,
    headClasses: headClasses.value,
    teachers: teachers.value,
    defaultDate: today(),
  })
  mode.value = resolved.mode
  targetId.value = resolved.targetId
  date.value = resolved.date
  view.value = resolved.view
  await load()
})
</script>

<style scoped>
.timetable-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.page-heading {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}
.toolbar {
  display: flex;
  justify-content: flex-start;
}
h2 {
  margin: 0 0 4px;
  font-size: 20px;
}
.subtitle {
  margin: 0;
  color: var(--paiban-muted);
  font-size: 13px;
}
.actions {
  display: flex;
  gap: 8px;
  flex-wrap: nowrap;
  justify-content: flex-start;
  align-items: center;
}
.notice {
  margin-bottom: 0;
}
</style>
