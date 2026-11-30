<template>
  <div class="inline-editor" data-testid="proposal-inline-group-creator">
    <div class="inline-head">
      <span class="inline-title">
        卡片内原地创建{{ groupType === 'COURSE' ? '课程' : '教师' }}分组
      </span>
      <el-input
        v-model="groupName"
        size="small"
        maxlength="40"
        placeholder="输入分组名称"
        class="name-input"
        :disabled="!editable || submitting"
        data-testid="proposal-group-name"
      />
      <el-input
        v-model="search"
        size="small"
        clearable
        placeholder="筛选成员名称..."
        class="search-input"
        :disabled="!editable || submitting"
        data-testid="proposal-group-search"
      />
    </div>

    <p v-if="filteredOptions.length === 0" class="empty-hint">
      没有匹配的{{ groupType === 'COURSE' ? '课程' : '教师' }}选项
    </p>
    <el-checkbox-group
      v-else
      v-model="selectedIds"
      class="member-grid"
      :disabled="!editable || submitting"
      data-testid="proposal-group-members"
    >
      <el-checkbox
        v-for="item in filteredOptions"
        :key="item.id"
        :value="item.id"
        :data-testid="`proposal-group-member-${item.id}`"
      >
        {{ item.name }}
      </el-checkbox>
    </el-checkbox-group>

    <p v-if="errorMessage" class="inline-error" data-testid="proposal-group-error">
      {{ errorMessage }}
    </p>

    <div class="inline-actions">
      <el-button
        type="primary"
        size="small"
        :loading="submitting"
        :disabled="!editable"
        data-testid="proposal-group-submit"
        @click="submit"
      >
        创建「{{ displayName }}」分组并重验
      </el-button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElButton, ElCheckbox, ElCheckboxGroup, ElInput } from 'element-plus'
import type { OptionItem } from './types'
import type {
  CreateRuleGroupOutcome,
  CreateRuleGroupPayload,
  ProposalAction,
} from './useConstraintAi'

const props = defineProps<{
  proposalId: string
  action: ProposalAction
  teachers: OptionItem[]
  courses: OptionItem[]
  editable: boolean
  createGroup: (payload: CreateRuleGroupPayload) => Promise<CreateRuleGroupOutcome>
}>()

const groupType = computed<'TEACHER' | 'COURSE'>(() =>
  props.action.groupType === 'COURSE' ? 'COURSE' : 'TEACHER',
)

const groupName = ref(props.action.suggestedName ?? '')
const selectedIds = ref<number[]>([])
const search = ref('')
const submitting = ref(false)
const errorMessage = ref<string | null>(null)

watch(
  () => props.action.suggestedName,
  (next) => {
    if (!groupName.value && next) {
      groupName.value = next
    }
  },
)

const allOptions = computed(() =>
  groupType.value === 'COURSE' ? props.courses : props.teachers,
)

const filteredOptions = computed(() => {
  const q = search.value.trim().toLowerCase()
  if (!q) {
    return allOptions.value
  }
  return allOptions.value.filter((item) => item.name.toLowerCase().includes(q))
})

const displayName = computed(() =>
  groupName.value.trim() || props.action.suggestedName || '新',
)

async function submit() {
  errorMessage.value = null
  const name = groupName.value.trim()
  if (!name) {
    errorMessage.value = '请填写分组名称'
    return
  }
  if (selectedIds.value.length === 0) {
    errorMessage.value = `请至少勾选 1 个${groupType.value === 'COURSE' ? '课程' : '教师'}成员`
    return
  }
  submitting.value = true
  try {
    const outcome = await props.createGroup({
      proposalId: props.proposalId,
      groupType: groupType.value,
      name,
      memberIds: selectedIds.value,
    })
    if (!outcome.ok) {
      errorMessage.value = outcome.error ?? '创建分组并重验失败'
    }
  } finally {
    submitting.value = false
  }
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

.name-input {
  width: 150px;
}

.search-input {
  width: 160px;
}

.member-grid {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 14px;
  max-height: 150px;
  overflow-y: auto;
  padding: 4px 0;
}

.empty-hint {
  margin: 4px 0;
  font-size: 12px;
  color: var(--paiban-muted);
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
