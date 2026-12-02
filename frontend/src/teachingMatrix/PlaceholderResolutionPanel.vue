<template>
  <section v-if="placeholders.length" class="placeholder-panel" aria-label="疑似占位教师处理">
    <el-alert
      type="warning"
      :closable="false"
      show-icon
      title="检测到疑似占位教师，请先指定真实教师或确认按占位教师导入"
    />
    <div
      v-for="item in placeholders"
      :key="item.rawName"
      class="placeholder-card"
      :data-testid="`placeholder-item-${item.rawName}`"
    >
      <div class="placeholder-head">
        <div>
          <strong>{{ item.rawName }}</strong>
          <span class="meta">
            涉及课程：{{ item.courses.join('、') || '—' }} · 涉及 {{ item.classCount }} 个班级 · {{ item.reason }}
          </span>
        </div>
        <el-tag
          v-if="isItemResolved(item)"
          :key="`resolved-${item.rawName}`"
          type="success"
          size="small"
          disable-transitions
        >
          已处理
        </el-tag>
        <el-tag
          v-else
          :key="`pending-${item.rawName}`"
          type="warning"
          size="small"
          disable-transitions
        >
          待处理
        </el-tag>
      </div>

      <el-radio-group
        :model-value="modes[item.rawName]"
        :disabled="disabled"
        class="mode-group"
        @update:model-value="(val: unknown) => onModeChange(item.rawName, val as ResolutionAction)"
      >
        <el-radio value="REPLACE_EXISTING">替换为已有真实教师</el-radio>
        <el-radio value="REPLACE_NEW">新建真实教师替换</el-radio>
        <el-radio value="KEEP_AS_PLACEHOLDER">按占位教师先导入（后续在任课表替换）</el-radio>
      </el-radio-group>

      <div v-if="modes[item.rawName] === 'REPLACE_EXISTING'" class="resolution-input">
        <el-select
          :model-value="selectedIds[item.rawName]"
          :data-testid="`placeholder-select-${item.rawName}`"
          filterable
          clearable
          :disabled="disabled || !realTeachers.length"
          :aria-label="`选择${item.rawName}的替换教师`"
          :placeholder="realTeachers.length ? '选择已有真实教师' : '暂无已有真实教师，请新建或按占位导入'"
          @update:model-value="(val: unknown) => onSelectTeacher(item.rawName, typeof val === 'number' ? val : undefined)"
        >
          <el-option
            v-for="teacher in realTeachers"
            :key="teacher.id"
            :label="teacher.name"
            :value="teacher.id"
          />
        </el-select>
      </div>

      <div v-else-if="modes[item.rawName] === 'REPLACE_NEW'" class="resolution-input">
        <el-input
          :model-value="newNames[item.rawName] ?? ''"
          :disabled="disabled"
          :aria-label="`${item.rawName}的新真实教师姓名`"
          placeholder="输入新真实教师姓名"
          @update:model-value="(val: string) => onNewNameChange(item.rawName, val)"
        />
        <small v-if="!(newNames[item.rawName] ?? '').trim()" class="field-hint">
          请输入新真实教师姓名
        </small>
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, reactive, watch } from 'vue'
import type { ResolutionAction, SuspectedPlaceholder, TeacherResolution } from './importApi'
import type { TeacherOption } from './matrix'

const props = withDefaults(
  defineProps<{
    placeholders: SuspectedPlaceholder[]
    teachers?: TeacherOption[]
    modelValue: Record<string, TeacherResolution>
    disabled?: boolean
  }>(),
  { teachers: () => [], disabled: false },
)

const emit = defineEmits<{
  'update:modelValue': [value: Record<string, TeacherResolution>]
}>()

const modes = reactive<Record<string, ResolutionAction>>({})
const selectedIds = reactive<Record<string, number | undefined>>({})
const newNames = reactive<Record<string, string>>({})

const realTeachers = computed(() => props.teachers.filter((teacher) => !teacher.placeholder))

watch(
  () => props.placeholders,
  (list) => {
    for (const item of list) {
      const existing = props.modelValue[item.rawName]
      if (existing) {
        modes[item.rawName] = existing.action
        if (existing.action === 'REPLACE_EXISTING') {
          selectedIds[item.rawName] = existing.teacherId ?? undefined
        } else if (existing.action === 'REPLACE_NEW') {
          newNames[item.rawName] = existing.teacherName ?? ''
        }
      } else if (!modes[item.rawName]) {
        if (item.resolved && item.resolutionAction) {
          modes[item.rawName] = item.resolutionAction
          if (item.resolutionAction === 'REPLACE_EXISTING') {
            selectedIds[item.rawName] = item.resolvedTeacherId ?? undefined
          } else if (item.resolutionAction === 'REPLACE_NEW') {
            newNames[item.rawName] = item.resolvedTeacherName ?? ''
          }
        } else {
          modes[item.rawName] = realTeachers.value.length > 0 ? 'REPLACE_EXISTING' : 'REPLACE_NEW'
        }
      }
    }
  },
  { immediate: true },
)

function isItemResolved(item: SuspectedPlaceholder): boolean {
  const local = props.modelValue[item.rawName]
  if (local) return true
  return item.resolved && !modes[item.rawName]
}

function updateResolution(rawName: string, resolution: TeacherResolution | undefined) {
  const next: Record<string, TeacherResolution> = { ...props.modelValue }
  if (resolution) {
    next[rawName] = resolution
  } else {
    delete next[rawName]
  }
  emit('update:modelValue', next)
}

function onModeChange(rawName: string, action: ResolutionAction) {
  modes[rawName] = action
  if (action === 'KEEP_AS_PLACEHOLDER') {
    updateResolution(rawName, { action })
    return
  }
  if (action === 'REPLACE_EXISTING') {
    const id = selectedIds[rawName]
    updateResolution(rawName, id != null ? { action, teacherId: id } : undefined)
    return
  }
  const trimmed = (newNames[rawName] ?? '').trim()
  updateResolution(rawName, trimmed ? { action, teacherName: trimmed } : undefined)
}

function onSelectTeacher(rawName: string, teacherId: number | undefined) {
  selectedIds[rawName] = teacherId
  updateResolution(
    rawName,
    teacherId != null ? { action: 'REPLACE_EXISTING', teacherId } : undefined,
  )
}

function onNewNameChange(rawName: string, value: string) {
  newNames[rawName] = value
  const trimmed = value.trim()
  updateResolution(
    rawName,
    trimmed ? { action: 'REPLACE_NEW', teacherName: trimmed } : undefined,
  )
}
</script>

<style scoped>
.placeholder-panel {
  margin-top: 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.placeholder-card {
  border: 1px solid var(--el-color-warning-light-5);
  background: var(--el-color-warning-light-9);
  border-radius: 6px;
  padding: 10px 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.placeholder-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 12px;
}
.meta {
  display: block;
  margin-top: 2px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.mode-group {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 16px;
}
.resolution-input {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.resolution-input .el-select,
.resolution-input .el-input {
  width: 240px;
}
.field-hint {
  color: var(--el-color-warning-dark-2);
  font-size: 12px;
}
</style>
