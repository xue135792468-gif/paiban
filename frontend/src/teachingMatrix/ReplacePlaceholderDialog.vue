<template>
  <el-dialog
    :model-value="true"
    title="批量替换占位教师"
    width="min(480px, 94vw)"
    :show-close="!saving"
    :close-on-click-modal="false"
    :close-on-press-escape="!saving"
    @close="$emit('close')"
  >
    <el-form label-position="top" @submit.prevent="submit">
      <el-form-item label="占位教师">
        <el-select
          v-model="placeholderTeacherId"
          filterable
          :disabled="saving"
          aria-label="选择占位教师"
          placeholder="请选择需要替换的占位教师"
        >
          <el-option
            v-for="teacher in placeholderTeachers"
            :key="teacher.id"
            :label="teacher.name"
            :value="teacher.id"
          />
        </el-select>
      </el-form-item>

      <el-form-item label="替换为真实教师">
        <el-select
          v-model="targetTeacherId"
          data-testid="replace-target-teacher"
          filterable
          :disabled="saving || !realTeachers.length"
          aria-label="选择目标真实教师"
          :placeholder="realTeachers.length ? '请选择真实教师' : '暂无可用真实教师，请先在教师管理添加'"
        >
          <el-option
            v-for="teacher in realTeachers"
            :key="teacher.id"
            :label="teacher.name"
            :value="teacher.id"
          />
        </el-select>
      </el-form-item>

      <el-form-item v-if="gradeId != null" label="替换范围">
        <el-radio-group v-model="scope" :disabled="saving">
          <el-radio value="grade">仅当前年级（{{ gradeName || '当前年级' }}）</el-radio>
          <el-radio value="semester">整个学期所有年级</el-radio>
        </el-radio-group>
      </el-form-item>
    </el-form>

    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon />

    <template #footer>
      <el-button :disabled="saving" @click="$emit('close')">取消</el-button>
      <el-button type="primary" :loading="saving" :disabled="!canSubmit" @click="submit">
        确认替换
      </el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { serverMessage } from '@/api/errors'
import { replacePlaceholderTeacher, type ReplacePlaceholderResult } from './importApi'
import type { TeacherOption } from './matrix'

const props = defineProps<{
  semesterId: number
  gradeId?: number
  gradeName?: string
  placeholderTeachers: TeacherOption[]
  realTeachers: TeacherOption[]
  initialPlaceholderTeacherId?: number
}>()

const emit = defineEmits<{
  close: []
  replaced: [result: ReplacePlaceholderResult]
}>()

const placeholderTeacherId = ref<number | undefined>(
  props.initialPlaceholderTeacherId ?? props.placeholderTeachers[0]?.id,
)
const targetTeacherId = ref<number | undefined>()
const scope = ref<'grade' | 'semester'>(props.gradeId != null ? 'grade' : 'semester')
const saving = ref(false)
const error = ref('')

const canSubmit = computed(
  () =>
    placeholderTeacherId.value != null &&
    targetTeacherId.value != null &&
    props.realTeachers.length > 0 &&
    !saving.value,
)

async function submit() {
  if (!canSubmit.value || placeholderTeacherId.value == null || targetTeacherId.value == null) return
  saving.value = true
  error.value = ''
  try {
    const result = await replacePlaceholderTeacher({
      semesterId: props.semesterId,
      gradeId: scope.value === 'grade' ? props.gradeId : undefined,
      placeholderTeacherId: placeholderTeacherId.value,
      targetTeacherId: targetTeacherId.value,
    })
    ElMessage.success(
      `已将 ${result.updatedCount} 条授课任务从「${result.placeholderTeacherName}」替换为「${result.targetTeacherName}」`,
    )
    emit('replaced', result)
  } catch (cause) {
    error.value = serverMessage(cause, '批量替换占位教师失败')
  } finally {
    saving.value = false
  }
}
</script>

<style scoped>
.el-select {
  width: 100%;
}
</style>
