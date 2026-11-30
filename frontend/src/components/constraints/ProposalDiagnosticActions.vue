<template>
  <div v-if="showBox" class="diag-section">
    <div v-if="proposal.status !== 'READY'" class="diag-box">
      <p
        v-if="blockerText"
        class="proposal-reason"
        data-testid="constraint-proposal-reason"
      >
        {{ blockerText }}
      </p>
      <p
        v-if="proposal.alternativeSuggestion"
        class="proposal-alternative"
        data-testid="constraint-proposal-alternative"
      >
        {{ proposal.alternativeSuggestion }}
      </p>
    </div>

    <div v-if="dualPathActions.length > 0" class="dual-path-actions">
      <template v-for="action in dualPathActions" :key="action.kind">
        <el-button
          v-if="action.kind === 'CONVERT_TO_FIXED_ACTIVITY'"
          type="primary"
          size="small"
          :disabled="!editable"
          data-testid="proposal-action-convert"
          @click="emit('resolve', buildConvertFixedActivityOverrides(action))"
        >
          {{ action.label }}
        </el-button>
        <el-button
          v-else-if="action.kind === 'KEEP_GUIDANCE'"
          size="small"
          data-testid="proposal-action-keep-guidance"
          @click="onKeepGuidance(action)"
        >
          {{ action.label }}
        </el-button>
      </template>
    </div>

    <p v-if="keptGuidanceMessage" class="kept-guidance" data-testid="proposal-kept-guidance">
      {{ keptGuidanceMessage }}
    </p>

    <ProposalInlineGroupCreator
      v-for="(action, idx) in groupActions"
      :key="`group-${idx}`"
      :proposal-id="proposal.proposalId"
      :action="action"
      :teachers="teachers"
      :courses="courses"
      :editable="editable"
      :create-group="createGroup"
    />

    <ProposalMissingFieldsEditor
      v-for="(action, idx) in fillActions"
      :key="`fill-${idx}`"
      :proposal="proposal"
      :action="action"
      :types="types"
      :teachers="teachers"
      :courses="courses"
      :classes="classes"
      :grades="grades"
      :periods="periods"
      :teacher-groups="teacherGroups"
      :course-groups="courseGroups"
      :editable="editable"
      @resolve="emit('resolve', $event)"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElButton } from 'element-plus'
import type { RuleGroup } from '@/api/ruleGroups'
import type { PeriodOption } from '@/rules/compiler'
import ProposalInlineGroupCreator from './ProposalInlineGroupCreator.vue'
import ProposalMissingFieldsEditor from './ProposalMissingFieldsEditor.vue'
import { buildConvertFixedActivityOverrides } from './proposalDiagnostics'
import type { OptionItem, TypeDraft } from './types'
import type {
  ConstraintProposal,
  CreateRuleGroupOutcome,
  CreateRuleGroupPayload,
  ProposalAction,
  ResolveOverrides,
} from './useConstraintAi'

const props = defineProps<{
  proposal: ConstraintProposal
  types: TypeDraft[]
  teachers: OptionItem[]
  courses: OptionItem[]
  classes: OptionItem[]
  grades: OptionItem[]
  periods: PeriodOption[]
  teacherGroups: RuleGroup[]
  courseGroups: RuleGroup[]
  editable: boolean
  createGroup: (payload: CreateRuleGroupPayload) => Promise<CreateRuleGroupOutcome>
}>()

const emit = defineEmits<{
  resolve: [overrides: ResolveOverrides]
}>()

const keptGuidanceMessage = ref<string | null>(null)

watch(
  () => props.proposal.status,
  (status) => {
    if (status === 'READY') {
      keptGuidanceMessage.value = null
    }
  },
)

const blockerText = computed(() => props.proposal.blockerDetail || props.proposal.reason)
const actions = computed(() => props.proposal.actions ?? [])
const dualPathActions = computed(() =>
  actions.value.filter(
    (a) => a.kind === 'CONVERT_TO_FIXED_ACTIVITY' || a.kind === 'KEEP_GUIDANCE',
  ),
)
const groupActions = computed(() =>
  actions.value.filter((a) => a.kind === 'CREATE_RULE_GROUP'),
)
const fillActions = computed(() =>
  actions.value.filter((a) => a.kind === 'FILL_MISSING_FIELDS'),
)
const showBox = computed(
  () => props.proposal.status !== 'READY' || actions.value.length > 0,
)

function onKeepGuidance(action: ProposalAction) {
  const courseName = typeof action.payload?.courseName === 'string' && action.payload.courseName.trim()
    ? action.payload.courseName.trim()
    : '该课程'
  keptGuidanceMessage.value = `已保留提示：请前往「任课表」为需要「${courseName}」的行政班补齐授课任务后，再重新生成或手工添加「课程固排」（未写入任何规则草稿）。`
}
</script>

<style scoped>
.diag-section {
  margin-top: 8px;
}

.diag-box {
  padding: 8px 10px;
  border-radius: 6px;
  background: rgba(255, 255, 255, 0.8);
  border: 1px dashed #dcdfe6;
}

.proposal-reason {
  margin: 0;
  font-size: 12px;
  font-weight: 600;
  color: var(--el-color-warning-dark-2, #b88230);
  line-height: 1.6;
}

.proposal-alternative {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--paiban-ink);
  line-height: 1.6;
}

.dual-path-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 8px;
}

.kept-guidance {
  margin: 8px 0 0;
  padding: 8px 10px;
  border-radius: 6px;
  background: #eff6ff;
  border: 1px solid #bfdbfe;
  font-size: 12px;
  color: #1e40af;
  line-height: 1.6;
}
</style>
