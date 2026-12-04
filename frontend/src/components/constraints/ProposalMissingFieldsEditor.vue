<template>
  <div class="inline-editor" data-testid="proposal-missing-fields">
    <div class="inline-head">
      <span class="inline-title">原地补齐缺失条件</span>
      <span v-if="!needsDays && initialDaysLabel" class="day-context">
        已指定：{{ initialDaysLabel }}
      </span>
    </div>

    <div v-if="needsDays" class="field-row">
      <span class="field-label">星期</span>
      <el-checkbox-group
        v-model="days"
        class="check-wrap"
        :disabled="!editable"
        data-testid="proposal-fill-days"
      >
        <el-checkbox
          v-for="day in availableDays"
          :key="day"
          :value="day"
          :data-testid="`proposal-fill-day-${day}`"
        >
          {{ weekdayLabel(day) }}
        </el-checkbox>
      </el-checkbox-group>
    </div>

    <div v-if="needsPeriods" class="field-row">
      <span class="field-label">课节</span>
      <el-checkbox-group
        v-model="selectedPeriods"
        class="check-wrap"
        :disabled="!editable"
        data-testid="proposal-fill-periods"
      >
        <el-checkbox
          v-for="no in availablePeriods"
          :key="no"
          :value="no"
          :data-testid="`proposal-fill-period-${no}`"
        >
          第 {{ no }} 节
        </el-checkbox>
      </el-checkbox-group>
    </div>

    <div v-for="field in numericFields" :key="field" class="field-row">
      <span class="field-label">{{ paramMeta(field).label }}</span>
      <el-input-number
        v-model="numberValues[field]"
        size="small"
        :min="paramMeta(field).min"
        :max="paramMeta(field).max"
        :step="1"
        step-strictly
        :disabled="!editable"
        :data-testid="`proposal-fill-${field}`"
      />
    </div>

    <div v-for="field in objectFields" :key="field" class="field-row">
      <span class="field-label">{{ objectLabel(field) }}</span>
      <el-select
        v-model="selectedIds[field]"
        size="small"
        filterable
        :placeholder="`请选择${objectLabel(field)}`"
        class="object-select"
        :disabled="!editable"
        :data-testid="`proposal-fill-${field}`"
      >
        <el-option
          v-for="opt in optionsFor(field)"
          :key="opt.id"
          :label="opt.name"
          :value="opt.id"
        />
      </el-select>
    </div>

    <div v-if="needsExceptClasses" class="field-row">
      <span class="field-label">排除班级</span>
      <el-select
        v-model="exceptClassIds"
        size="small"
        multiple
        filterable
        placeholder="选择排除行政班"
        class="object-select"
        :disabled="!editable"
        data-testid="proposal-fill-exceptClassIds"
      >
        <el-option
          v-for="cls in classes"
          :key="cls.id"
          :label="cls.name"
          :value="cls.id"
        />
      </el-select>
    </div>

    <div v-if="needsActivityLabel" class="field-row">
      <span class="field-label">活动名称</span>
      <el-input
        v-model="activityLabel"
        size="small"
        maxlength="30"
        show-word-limit
        placeholder="输入不超过 30 字的活动名称"
        class="object-select"
        :disabled="!editable"
        data-testid="proposal-fill-activityLabel"
      />
    </div>

    <p v-if="validationError" class="inline-error" data-testid="proposal-fill-error">
      {{ validationError }}
    </p>

    <div class="inline-actions">
      <el-button
        type="primary"
        size="small"
        :disabled="!editable"
        data-testid="proposal-fill-submit"
        @click="submit"
      >
        补齐并重验
      </el-button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import {
  ElButton,
  ElCheckbox,
  ElCheckboxGroup,
  ElInput,
  ElInputNumber,
  ElOption,
  ElSelect,
} from 'element-plus'
import type { RuleGroup } from '@/api/ruleGroups'
import { weekdayLabel, type PeriodOption } from '@/rules/compiler'
import { numberList } from './proposalDiagnostics'
import type { OptionItem, TypeDraft } from './types'
import type { ConstraintProposal, ProposalAction, ResolveOverrides } from './useConstraintAi'

const NUMERIC_FIELDS = new Set([
  'maxPerDay',
  'maxConsecutive',
  'minConsecutive',
  'beforePeriodNo',
  'minFreeHalfDays',
  'minFreeFullDays',
])
const OBJECT_FIELDS = new Set([
  'teacherId',
  'courseId',
  'classId',
  'gradeId',
  'teacherGroupId',
  'courseGroupId',
])

const props = defineProps<{
  proposal: ConstraintProposal
  action: ProposalAction
  types: TypeDraft[]
  teachers: OptionItem[]
  courses: OptionItem[]
  classes: OptionItem[]
  grades: OptionItem[]
  periods: PeriodOption[]
  teacherGroups: RuleGroup[]
  courseGroups: RuleGroup[]
  editable: boolean
}>()

const emit = defineEmits<{
  resolve: [overrides: ResolveOverrides]
}>()

const missingFields = computed(() => props.action.missingFields ?? [])
const needsDays = computed(() => missingFields.value.includes('days'))
const needsPeriods = computed(() => missingFields.value.includes('periods'))
const needsExceptClasses = computed(() => missingFields.value.includes('exceptClassIds'))
const needsActivityLabel = computed(() => missingFields.value.includes('activityLabel'))
const numericFields = computed(() => missingFields.value.filter((f) => NUMERIC_FIELDS.has(f)))
const objectFields = computed(() => missingFields.value.filter((f) => OBJECT_FIELDS.has(f)))

const availableDays = computed(() => {
  const fromPayload = numberList(props.action.payload?.availableDays)
  if (fromPayload.length > 0) return fromPayload
  const fromPeriods = numberList(props.periods.map((p) => p.dayOfWeek))
  return fromPeriods.length > 0 ? fromPeriods : [1, 2, 3, 4, 5]
})

const availablePeriods = computed(() => {
  const fromPayload = numberList(props.action.payload?.availablePeriods)
  if (fromPayload.length > 0) return fromPayload
  const fromPeriods = numberList(props.periods.map((p) => p.periodNo))
  return fromPeriods.length > 0 ? fromPeriods : [1, 2, 3, 4, 5, 6, 7, 8]
})

const initialDays = computed(() => numberList(props.action.payload?.days))
const initialDaysLabel = computed(() => initialDays.value.map(weekdayLabel).join('、'))

const days = ref<number[]>([...initialDays.value])
const selectedPeriods = ref<number[]>([])
const numberValues = ref<Record<string, number | undefined>>({})
const selectedIds = ref<Record<string, number | undefined>>({})
const exceptClassIds = ref<number[]>([])
const activityLabel = ref('')
const validationError = ref<string | null>(null)

function paramMeta(field: string): { label: string; min: number; max: number; defaultValue: number } {
  const param = props.types
    .find((t) => t.code === props.proposal.type)
    ?.params.find((p) => p.name === field)
  const min = param?.min ?? 1
  const max = param?.max ?? 20
  const fallback = typeof param?.defaultValue === 'number' ? param.defaultValue : min
  return { label: param?.label ?? field, min, max, defaultValue: fallback }
}

watch(
  numericFields,
  (fields) => {
    for (const field of fields) {
      if (numberValues.value[field] === undefined) {
        numberValues.value[field] = paramMeta(field).defaultValue
      }
    }
  },
  { immediate: true },
)

function objectLabel(field: string): string {
  switch (field) {
    case 'teacherId':
      return '教师'
    case 'courseId':
      return '课程'
    case 'classId':
      return '行政班'
    case 'gradeId':
      return '年级'
    case 'teacherGroupId':
      return '教师分组'
    case 'courseGroupId':
      return '课程分组'
    default:
      return field
  }
}

function optionsFor(field: string): Array<{ id: number; name: string }> {
  switch (field) {
    case 'teacherId':
      return props.teachers
    case 'courseId':
      return props.courses
    case 'classId':
      return props.classes
    case 'gradeId':
      return props.grades
    case 'teacherGroupId':
      return props.teacherGroups
    case 'courseGroupId':
      return props.courseGroups
    default:
      return []
  }
}

function submit() {
  validationError.value = null
  const overrides: ResolveOverrides = {}
  if (needsDays.value) {
    if (days.value.length === 0) {
      validationError.value = '请至少选择 1 个星期'
      return
    }
    overrides.days = [...days.value].sort((a, b) => a - b)
  }
  if (needsPeriods.value) {
    if (selectedPeriods.value.length === 0) {
      validationError.value = '请至少选择 1 个课节'
      return
    }
    overrides.periods = [...selectedPeriods.value].sort((a, b) => a - b)
  }
  if (numericFields.value.length > 0) {
    const values: Record<string, unknown> = {}
    for (const field of numericFields.value) {
      const val = numberValues.value[field]
      if (val === undefined || val === null || !Number.isFinite(val)) {
        validationError.value = `请填写${paramMeta(field).label}`
        return
      }
      values[field] = Math.trunc(val)
    }
    overrides.values = values
  }
  for (const field of objectFields.value) {
    const id = selectedIds.value[field]
    if (id === undefined || id === null) {
      validationError.value = `请选择${objectLabel(field)}`
      return
    }
    ;(overrides as Record<string, unknown>)[field] = id
  }
  if (needsExceptClasses.value) {
    overrides.exceptClassIds = [...exceptClassIds.value]
  }
  if (needsActivityLabel.value) {
    const trimmed = activityLabel.value.trim()
    if (!trimmed) {
      validationError.value = '请填写活动名称'
      return
    }
    overrides.activityLabel = trimmed
  }
  emit('resolve', overrides)
}
</script>

<style scoped>
.inline-editor {
  margin-top: 8px;
  padding: 10px 12px;
  border-radius: 6px;
  background: #ffffff;
  border: 1px solid #e4e7ed;
}

.inline-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}

.inline-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--paiban-ink);
}

.day-context {
  font-size: 12px;
  color: var(--paiban-muted);
}

.field-row {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 6px;
  flex-wrap: wrap;
}

.field-label {
  min-width: 68px;
  font-size: 12px;
  color: var(--paiban-muted);
}

.check-wrap {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 12px;
}

.object-select {
  width: 210px;
}

.inline-error {
  margin: 6px 0 0;
  font-size: 12px;
  color: var(--el-color-danger, #f56c6c);
}

.inline-actions {
  margin-top: 8px;
}
</style>
