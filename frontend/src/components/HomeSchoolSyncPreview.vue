<template>
  <div v-if="preview" class="home-school-preview">
    <el-alert
      v-if="!preview.success"
      :title="preview.message"
      type="error"
      :closable="false"
      show-icon
    />

    <template v-else>
      <div class="summary-row">
        <el-tag :key="`grades-${renderedGradeCount}`" type="info" size="small" disable-transitions>
          {{ renderedGradeCount }} 个年级分组
        </el-tag>
        <el-tag :key="`classes-${renderedClassCount}`" type="info" size="small" disable-transitions>
          {{ renderedClassCount }} 个班级
        </el-tag>
        <span class="spacer" />
        <el-button
          type="primary"
          size="small"
          :loading="confirming"
          :disabled="confirming || selectedClassDeptIds.length === 0"
          data-testid="home-school-confirm"
          @click="confirm"
        >
          {{ confirming ? '正在同步…' : `确认同步 ${selectedClassDeptIds.length} 个班级` }}
        </el-button>
      </div>

      <el-collapse v-if="preview.grades.length" v-model="expandedGrades" class="grades">
        <el-collapse-item
          v-for="(grade, index) in preview.grades"
          :key="gradeKey(grade, index)"
          :name="gradeKey(grade, index)"
        >
          <template #title>
            <span class="grade-head" @click.stop>
              <el-checkbox
                :model-value="gradeAllSelected(grade)"
                :indeterminate="gradePartiallySelected(grade)"
                :disabled="!grade.importable"
                :data-testid="`home-school-grade-toggle-${grade.gradeDeptId ?? 'ungrouped'}`"
                @change="toggleGrade(grade)"
              />
              <span class="grade-name">{{ grade.gradeName }}</span>
              <el-tag
                :key="`${gradeKey(grade, index)}-${grade.gradeAction}`"
                :type="actionTagType(grade.gradeAction)"
                size="small"
                disable-transitions
              >
                {{ actionLabel(grade.gradeAction) }}
              </el-tag>
              <span class="grade-count">{{ grade.classes.length }} 个班</span>
            </span>
          </template>

          <el-table :data="grade.classes" size="small" border>
            <el-table-column width="44" align="center">
              <template #default="{ row }">
                <el-checkbox
                  :model-value="selected.has(row.classDeptId)"
                  :disabled="!grade.importable || row.classAction === 'SKIP'"
                  :data-testid="`home-school-class-${row.classDeptId}`"
                  @change="toggleClass(row)"
                />
              </template>
            </el-table-column>
            <el-table-column prop="className" label="班级" width="150" />
            <el-table-column label="动作" width="88">
              <template #default="{ row }">
                <el-tag
                  :key="`${row.classDeptId}-${row.classAction}`"
                  :type="actionTagType(row.classAction)"
                  size="small"
                  disable-transitions
                >
                  {{ actionLabel(row.classAction) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="studentCount" label="学生人数" width="88" />
            <el-table-column label="班主任" width="120">
              <template #default="{ row }">{{ row.headTeacherName || '—' }}</template>
            </el-table-column>
            <el-table-column label="提醒">
              <template #default="{ row }">
                <el-tag
                  v-if="row.warning === 'HEAD_TEACHER_NOT_FOUND'"
                  type="warning"
                  size="small"
                  disable-transitions
                  data-testid="home-school-head-teacher-warning"
                >
                  班主任尚未导入本地教师库
                </el-tag>
                <span v-else-if="row.warningMessage" class="warning-text">{{ row.warningMessage }}</span>
              </template>
            </el-table-column>
          </el-table>
        </el-collapse-item>
      </el-collapse>
      <p v-else class="hint">没有可从钉钉同步的年级与班级。</p>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type {
  HomeSchoolAction,
  HomeSchoolClassPreview,
  HomeSchoolGradePreview,
  HomeSchoolSyncPreview,
} from '@/api/integration'

const props = defineProps<{
  preview: HomeSchoolSyncPreview | null
  confirming: boolean
}>()

const emit = defineEmits<{
  confirm: [selectedClassDeptIds: number[]]
}>()

const selected = ref<Set<number>>(new Set())
const expandedGrades = ref<string[]>([])

/** 顶部汇总必须和同屏表格同源，避免虚拟「未分年级」组导致计数不一致。 */
const renderedGradeCount = computed(() => props.preview?.grades.length ?? 0)
const renderedClassCount = computed(
  () => (props.preview?.grades ?? []).reduce((sum, grade) => sum + grade.classes.length, 0),
)

/** Only importable grades whose class is not already SKIP are selected by default. */
function defaultSelection(preview: HomeSchoolSyncPreview | null): Set<number> {
  const ids = new Set<number>()
  for (const grade of preview?.grades ?? []) {
    if (!grade.importable) continue
    for (const item of grade.classes) {
      if (item.classAction !== 'SKIP') ids.add(item.classDeptId)
    }
  }
  return ids
}

function gradeKey(grade: HomeSchoolGradePreview, index: number): string {
  return grade.gradeDeptId == null ? `ungrouped-${index}` : `grade-${grade.gradeDeptId}`
}

watch(
  () => props.preview,
  (preview) => {
    selected.value = defaultSelection(preview)
    expandedGrades.value = (preview?.grades ?? []).map((grade, index) => gradeKey(grade, index))
  },
  { immediate: true },
)

const selectedClassDeptIds = computed(() => {
  const ids: number[] = []
  for (const grade of props.preview?.grades ?? []) {
    for (const item of grade.classes) {
      if (selected.value.has(item.classDeptId)) ids.push(item.classDeptId)
    }
  }
  return ids
})

function selectableClasses(grade: HomeSchoolGradePreview): HomeSchoolClassPreview[] {
  return grade.importable ? grade.classes.filter((item) => item.classAction !== 'SKIP') : []
}

function gradeAllSelected(grade: HomeSchoolGradePreview): boolean {
  const items = selectableClasses(grade)
  return items.length > 0 && items.every((item) => selected.value.has(item.classDeptId))
}

function gradePartiallySelected(grade: HomeSchoolGradePreview): boolean {
  const items = selectableClasses(grade)
  const count = items.filter((item) => selected.value.has(item.classDeptId)).length
  return count > 0 && count < items.length
}

function toggleGrade(grade: HomeSchoolGradePreview) {
  if (!grade.importable) return
  const items = selectableClasses(grade)
  const next = new Set(selected.value)
  if (gradeAllSelected(grade)) {
    items.forEach((item) => next.delete(item.classDeptId))
  } else {
    items.forEach((item) => next.add(item.classDeptId))
  }
  selected.value = next
}

function toggleClass(item: HomeSchoolClassPreview) {
  if (item.classAction === 'SKIP') return
  const next = new Set(selected.value)
  if (next.has(item.classDeptId)) {
    next.delete(item.classDeptId)
  } else {
    next.add(item.classDeptId)
  }
  selected.value = next
}

function confirm() {
  if (props.confirming || selectedClassDeptIds.value.length === 0) return
  emit('confirm', [...selectedClassDeptIds.value])
}

function actionLabel(action: HomeSchoolAction): string {
  return { CREATE: '新增', UPDATE: '更新', UNCHANGED: '无变化', SKIP: '跳过' }[action]
}

function actionTagType(action: HomeSchoolAction): 'success' | 'primary' | 'info' {
  const types = {
    CREATE: 'success',
    UPDATE: 'primary',
    UNCHANGED: 'info',
    SKIP: 'info',
  } as const
  return types[action]
}
</script>

<style scoped>
.home-school-preview {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.summary-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.spacer {
  flex: 1;
}
.grades {
  margin-top: 2px;
}
.grade-head {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding-right: 8px;
}
.grade-name {
  font-weight: 600;
  font-size: 13.5px;
}
.grade-count {
  color: var(--paiban-muted);
  font-size: 12px;
}
.warning-text {
  color: #b45309;
  font-size: 12px;
}
.hint {
  color: var(--paiban-muted);
  font-size: 13px;
}
</style>
