<template>
  <section ref="rootEl" v-loading="loading" aria-label="任课表">
    <div class="matrix-toolbar">
      <label>
        学期
        <el-select v-model="semesterId" aria-label="学期">
          <el-option v-for="item in semesters" :key="item.id" :value="item.id" :label="item.name" />
        </el-select>
      </label>
      <label>
        年级
        <el-select v-model="gradeId" data-testid="matrix-grade-select" aria-label="年级">
          <el-option v-for="item in grades" :key="item.id" :value="item.id" :label="item.name" />
        </el-select>
      </label>
      <div class="matrix-actions">
        <el-button plain data-testid="matrix-list-view" @click="router?.push('/data/assignments')">列表视图</el-button>
        <el-button :disabled="!context" @click="openImport">导入</el-button>
        <el-button :disabled="!context" :loading="downloading === 'template'" @click="download('template')">下载模板</el-button>
        <el-button :disabled="!context" :loading="downloading === 'export'" @click="download('export')">导出</el-button>
      </div>
    </div>

    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon />
    <div v-if="gradePlaceholderTeachers.length && !error" class="placeholder-banner" role="alert">
      <span>
        当前年级存在 {{ gradePlaceholderTeachers.length }} 位占位教师（{{ gradePlaceholderNames }}），请尽快替换为真实教师。
      </span>
      <el-button type="warning" size="small" @click="openReplacePlaceholder()">批量替换占位教师</el-button>
    </div>
    <div v-for="batch in pendingDeletions" :key="batch.id" class="undo" role="status">
      <span>已删除 {{ batch.label }}</span>
      <el-button link type="primary" :loading="batch.restoring" @click="undo(batch)">撤销</el-button>
      <el-button link :disabled="batch.restoring" @click="dismiss(batch.id)">关闭</el-button>
    </div>

    <el-table
      v-if="gradeId != null && !error" :data="matrix.rows" row-key="id" border
      :row-class-name="tableRowClassName"
      empty-text="这个年级还没有行政班"
    >
      <el-table-column prop="name" label="班级" fixed width="116" />
      <el-table-column prop="studentCount" label="人数" fixed width="62" />
      <el-table-column label="班主任" fixed width="100">
        <template #default="{ row }">{{ row.headTeacherName ?? '—' }}</template>
      </el-table-column>
      <el-table-column v-for="(course, index) in matrix.columns" :key="course.id" min-width="118">
        <template #header>
          {{ course.name }}
          <small>默认 {{ course.weeklyHours == null ? '—' : `${course.weeklyHours} 节` }}</small>
        </template>
        <template #default="{ row }">
          <button
            class="matrix-cell"
            :class="{ 'is-highlighted-cell': isHighlightedCell(row.cells[index].assignment?.teacherId) }"
            type="button"
            :aria-label="`${row.name} · ${course.name} · ${row.cells[index].assignment?.teacherName ?? '添加任课教师'}`"
            :disabled="loading || (!course.active && !row.cells[index].assignment)"
            @click="openCell(row, row.cells[index])"
          >
            <span class="matrix-cell-teacher">
              <span>{{ row.cells[index].assignment?.teacherName ?? '＋' }}</span>
              <el-tag
                v-if="isPlaceholderTeacher(row.cells[index].assignment?.teacherId)"
                :key="`ph-${row.id}-${course.id}`"
                type="warning"
                size="small"
                disable-transitions
              >
                占位
              </el-tag>
            </span>
            <small v-if="row.cells[index].assignment && row.cells[index].assignment.weeklyLessons !== course.weeklyHours">
              {{ row.cells[index].assignment.weeklyLessons }} 节/周
            </small>
            <small v-if="row.cells[index].assignment?.active === false">已停用</small>
          </button>
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-else-if="!loading && !error" description="请先建立学期和年级" />

    <TeachingMatrixImportDialog
      v-if="importSelection"
      :context="importSelection.context"
      :target="importSelection.label"
      :teachers="teachers"
      @close="importSelection = undefined"
      @imported="afterImport"
    />
    <ReplacePlaceholderDialog
      v-if="replaceDialogOpen && semesterId != null"
      :semester-id="semesterId"
      :grade-id="gradeId"
      :grade-name="currentGradeName"
      :placeholder-teachers="gradePlaceholderTeachers"
      :real-teachers="realTeachers"
      :initial-placeholder-teacher-id="initialPlaceholderId"
      @close="replaceDialogOpen = false"
      @replaced="afterReplacePlaceholder"
    />
    <TeachingMatrixCellDialog
      v-if="editing"
      :selection="editing"
      :teachers="teachers"
      @close="editing = undefined"
      @saved="afterSave"
      @delete="confirmDeletion"
    />
    <DeleteImpactDialog
      v-model="deletionOpen"
      entity-type="assignment"
      :entity-id="deletion?.id ?? null"
      :entity-label="deletion?.label"
      @deleted="offerUndo"
      @updated="reload"
    />
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getActivePinia } from 'pinia'
import { ElMessage } from 'element-plus'
import { http } from '@/api/http'
import { serverMessage } from '@/api/errors'
import { restoreDeletion } from '@/api/lifecycle'
import DeleteImpactDialog from '@/components/lifecycle/DeleteImpactDialog.vue'
import ReplacePlaceholderDialog from '@/teachingMatrix/ReplacePlaceholderDialog.vue'
import TeachingMatrixImportDialog from '@/teachingMatrix/TeachingMatrixImportDialog.vue'
import { downloadMatrix, type MatrixContext } from '@/teachingMatrix/importApi'
import TeachingMatrixCellDialog from '@/teachingMatrix/TeachingMatrixCellDialog.vue'
import {
  buildTeachingMatrix,
  extractPlaceholderTeachers,
  type MatrixAssignment,
  type MatrixCell,
  type MatrixClass,
  type MatrixCourse,
  type TeacherOption,
} from '@/teachingMatrix/matrix'

import { usePipelineStore } from '@/stores/pipeline'

interface Option { id: number; name: string }
interface Semester extends Option { current: boolean; active: boolean }
interface Grade extends Option { active: boolean }
interface CellSelection extends MatrixCell { semesterId: number; adminClass: MatrixClass }
interface Deletion { id: number; label: string }
interface PendingDeletion { id: string; label: string; restoring: boolean }

function parseQueryId(raw: unknown): number | undefined {
  const text = Array.isArray(raw) ? raw[0] : raw
  if (typeof text !== 'string' || !/^[1-9][0-9]*$/.test(text)) return undefined
  return Number(text)
}

const route = useRoute()
const router = useRouter()
const rootEl = ref<HTMLElement>()
function refreshPipelineSummary() {
  if (getActivePinia()) {
    void usePipelineStore().refresh()
  }
}
const semesters = ref<Semester[]>([])
const grades = ref<Grade[]>([])
const teachers = ref<TeacherOption[]>([])
const classes = ref<MatrixClass[]>([])
const courses = ref<MatrixCourse[]>([])
const assignments = ref<MatrixAssignment[]>([])
const semesterId = ref<number>()
const gradeId = ref<number>()
const pendingQueryGradeId = ref<number | undefined>(parseQueryId(route?.query?.gradeId))
const loading = ref(false)
const error = ref('')
const editing = ref<CellSelection>()
const deletionOpen = ref(false)
const deletion = ref<Deletion>()
const pendingDeletions = ref<PendingDeletion[]>([])
const importSelection = ref<{ context: MatrixContext; label: string }>()
const replaceDialogOpen = ref(false)
const initialPlaceholderId = ref<number | undefined>()
const downloading = ref<'template' | 'export'>()
const context = computed(() => loading.value || error.value || semesterId.value == null || gradeId.value == null
  ? undefined : { semesterId: semesterId.value, gradeId: gradeId.value })
let loadVersion = 0
const matrix = computed(() => buildTeachingMatrix(gradeId.value, classes.value, courses.value, assignments.value))
const teachersById = computed(() => new Map(teachers.value.map((teacher) => [teacher.id, teacher])))
const gradePlaceholderTeachers = computed(() => extractPlaceholderTeachers(matrix.value.rows, teachers.value))
const gradePlaceholderNames = computed(() => gradePlaceholderTeachers.value.map((item) => item.name).join('、'))
const realTeachers = computed(() => teachers.value.filter((teacher) => !teacher.placeholder))
const currentGradeName = computed(() => grades.value.find((item) => item.id === gradeId.value)?.name)
const highlightedClassId = computed(() => parseQueryId(route?.query?.classId))
const highlightedTeacherId = computed(() => parseQueryId(route?.query?.highlightTeacherId))

function isPlaceholderTeacher(teacherId?: number) {
  return teacherId != null && Boolean(teachersById.value.get(teacherId)?.placeholder)
}

function isHighlightedCell(teacherId?: number) {
  return highlightedTeacherId.value != null && teacherId === highlightedTeacherId.value
}

function tableRowClassName({ row }: { row: { id: number } }) {
  return highlightedClassId.value != null && row.id === highlightedClassId.value ? 'is-highlighted-row' : ''
}

async function scrollToHighlighted() {
  if (highlightedClassId.value == null && highlightedTeacherId.value == null) return
  await nextTick()
  const target = rootEl.value?.querySelector('.is-highlighted-cell, .is-highlighted-row')
  target?.scrollIntoView?.({ block: 'center', behavior: 'smooth' })
}

async function reload() {
  const selectedSemester = semesterId.value
  if (selectedSemester == null) return
  const version = ++loadVersion
  loading.value = true
  error.value = ''
  const params = { semesterId: selectedSemester }
  try {
    const [gradeList, classList, courseList, teacherList, assignmentList] = await Promise.all([
      http.get<Grade[]>('/grades', { params }),
      http.get<MatrixClass[]>('/classes', { params }),
      http.get<MatrixCourse[]>('/courses'),
      http.get<TeacherOption[]>('/teachers/options'),
      http.get<MatrixAssignment[]>('/assignments', { params }),
    ])
    if (version !== loadVersion) return
    grades.value = gradeList.data.filter((item) => item.active !== false)
    if (pendingQueryGradeId.value != null && grades.value.some((item) => item.id === pendingQueryGradeId.value)) {
      gradeId.value = pendingQueryGradeId.value
    } else if (!grades.value.some((item) => item.id === gradeId.value)) {
      gradeId.value = grades.value[0]?.id
    }
    pendingQueryGradeId.value = undefined
    classes.value = classList.data
    courses.value = courseList.data
    teachers.value = teacherList.data
    assignments.value = assignmentList.data
  } catch (cause) {
    if (version === loadVersion) error.value = serverMessage(cause, '加载任课表失败')
  } finally {
    if (version === loadVersion) {
      loading.value = false
      void scrollToHighlighted()
    }
  }
}

watch(semesterId, () => {
  gradeId.value = undefined
  grades.value = []
  void reload()
})

watch(
  () => route?.query,
  (query) => {
    if (!query || !semesters.value.length) return
    const qSemesterId = parseQueryId(query.semesterId)
    const qGradeId = parseQueryId(query.gradeId)
    if (qGradeId != null) pendingQueryGradeId.value = qGradeId
    if (qSemesterId != null && qSemesterId !== semesterId.value && semesters.value.some((item) => item.id === qSemesterId)) {
      semesterId.value = qSemesterId
    } else if (qGradeId != null && grades.value.some((item) => item.id === qGradeId)) {
      gradeId.value = qGradeId
      pendingQueryGradeId.value = undefined
      void scrollToHighlighted()
    } else {
      void scrollToHighlighted()
    }
  },
)

onMounted(async () => {
  loading.value = true
  try {
    const { data } = await http.get<Semester[]>('/semesters')
    semesters.value = data.filter((item) => item.active !== false)
    const qSemesterId = parseQueryId(route?.query?.semesterId)
    semesterId.value =
      (qSemesterId != null && semesters.value.some((item) => item.id === qSemesterId) ? qSemesterId : undefined) ??
      semesters.value.find((item) => item.current)?.id ??
      semesters.value[0]?.id
  } catch (cause) {
    error.value = serverMessage(cause, '加载学期失败')
  } finally {
    if (semesterId.value == null) loading.value = false
  }
})

function openImport() {
  if (!context.value) return
  const semester = semesters.value.find((item) => item.id === semesterId.value)?.name
  const grade = grades.value.find((item) => item.id === gradeId.value)?.name
  importSelection.value = { context: context.value, label: `${semester} · ${grade}` }
}

function afterImport() {
  importSelection.value = undefined
  void reload()
  refreshPipelineSummary()
}

function openReplacePlaceholder(teacherId?: number) {
  initialPlaceholderId.value = teacherId ?? highlightedTeacherId.value ?? gradePlaceholderTeachers.value[0]?.id
  replaceDialogOpen.value = true
}

function afterReplacePlaceholder() {
  replaceDialogOpen.value = false
  void reload()
  refreshPipelineSummary()
}

async function download(mode: 'template' | 'export') {
  if (!context.value || downloading.value) return
  downloading.value = mode
  try {
    await downloadMatrix(mode, context.value)
  } catch (cause) {
    ElMessage.error(serverMessage(cause, '下载任课表失败'))
  } finally {
    downloading.value = undefined
  }
}

function openCell(adminClass: MatrixClass, cell: MatrixCell) {
  if (semesterId.value != null) editing.value = { ...cell, adminClass, semesterId: semesterId.value }
}

function afterSave() {
  editing.value = undefined
  void reload()
  refreshPipelineSummary()
}

function confirmDeletion() {
  const cell = editing.value
  if (!cell?.assignment) return
  deletion.value = { id: cell.assignment.id, label: `${cell.adminClass.name} · ${cell.course.name}` }
  editing.value = undefined
  deletionOpen.value = true
}

function offerUndo(id: string) {
  if (!deletion.value) return
  pendingDeletions.value.push({ id, label: deletion.value.label, restoring: false })
  assignments.value = assignments.value.filter((item) => item.id !== deletion.value?.id)
}

function dismiss(id: string) {
  pendingDeletions.value = pendingDeletions.value.filter((item) => item.id !== id)
}

async function undo(batch: PendingDeletion) {
  batch.restoring = true
  try {
    await restoreDeletion(batch.id)
    dismiss(batch.id)
    await reload()
    refreshPipelineSummary()
  } catch (cause) {
    ElMessage.error(serverMessage(cause, '撤销失败'))
  } finally {
    batch.restoring = false
  }
}
</script>

<style scoped>
.matrix-toolbar, .undo { display: flex; gap: 12px; align-items: center; flex-wrap: wrap; margin-bottom: 12px; }
.matrix-toolbar label { display: flex; align-items: center; gap: 8px; }
.matrix-actions { margin-left: auto; display: flex; flex-wrap: wrap; row-gap: 8px; }
.matrix-toolbar .el-select { width: 180px; }
.undo { padding: 8px 12px; background: var(--el-color-success-light-9); }
.placeholder-banner {
  display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap;
  padding: 8px 12px; margin-bottom: 12px; border-radius: 6px;
  border: 1px solid var(--el-color-warning-light-5);
  background: var(--el-color-warning-light-9); color: var(--el-color-warning-dark-2);
}
small { display: block; color: var(--el-text-color-secondary); }
.matrix-cell { border: 0; border-radius: 4px; width: 100%; padding: 4px; background: transparent; color: inherit; cursor: pointer; }
.matrix-cell:enabled:hover, .matrix-cell:focus-visible { background: var(--el-color-primary-light-9); }
.matrix-cell:disabled { cursor: default; }
.matrix-cell small { color: var(--el-color-warning-dark-2); }
.matrix-cell-teacher { display: inline-flex; align-items: center; justify-content: center; gap: 4px; flex-wrap: wrap; }
.matrix-cell.is-highlighted-cell { background: var(--el-color-warning-light-8); outline: 2px solid var(--el-color-warning); }
:deep(.is-highlighted-row > td.el-table__cell) { background: var(--el-color-warning-light-9); }
</style>
