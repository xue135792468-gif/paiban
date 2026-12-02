<template>
  <div class="pipeline-view" data-testid="scheduling-pipeline-view">
    <el-card shadow="never" class="toolbar-card">
      <div class="toolbar">
        <div class="toolbar-title">
          <div class="title-row">
            <h1>排课流程总控台</h1>
            <el-tag
              v-if="pipeline"
              :key="`overall-${pipeline.overallStatus}`"
              :type="overallMeta.tagType"
              effect="light"
              disable-transitions
              data-testid="pipeline-overall-status"
            >
              {{ overallMeta.overallLabel }}
            </el-tag>
          </div>
          <p class="subtitle">实时扫描基础数据、规则冲突与草稿发布状态，点击节点或报错直达修复。</p>
        </div>

        <div class="toolbar-controls">
          <el-select
            v-model="semesterModel"
            placeholder="暂无学期"
            :disabled="!semesters.length || pipelineStore.loading"
            class="semester-select"
            data-testid="pipeline-semester-select"
            @change="onSemesterChange"
          >
            <el-option
              v-for="item in semesters"
              :key="item.id"
              :label="item.current ? `${item.name}（当前）` : item.name"
              :value="item.id"
            />
          </el-select>

          <el-button
            :loading="pipelineStore.loading"
            data-testid="pipeline-refresh"
            @click="refreshAll"
          >
            刷新体检
          </el-button>

          <el-button
            v-if="pipeline?.nextAction"
            type="primary"
            :disabled="pipeline.nextAction.disabled"
            :title="pipeline.nextAction.disabledReason || undefined"
            data-testid="pipeline-next-action"
            @click="navigateTo(pipeline.nextAction.route)"
          >
            {{ pipeline.nextAction.label }}
          </el-button>
        </div>
      </div>

      <div
        v-if="pipeline?.nextAction?.disabled && pipeline.nextAction.disabledReason"
        class="next-action-hint"
      >
        {{ pipeline.nextAction.disabledReason }}
      </div>
    </el-card>

    <el-alert
      v-if="pipelineStore.error"
      :title="pipelineStore.error"
      type="error"
      :closable="false"
      show-icon
    >
      <template #default>
        <el-button link type="primary" @click="refreshAll">重试加载</el-button>
      </template>
    </el-alert>

    <div v-loading="pipelineStore.loading && !pipeline" class="pipeline-body">
      <template v-if="pipeline">
        <PipelineStepper
          v-if="pipelineStore.layout === 'stepper'"
          :stages="pipeline.stages"
          :selected-key="selectedStageKey"
          @select="onSelectStage"
          @navigate="navigateTo"
        />
        <PipelineFlowchart
          v-else
          :stages="pipeline.stages"
          :selected-key="selectedStageKey"
          @select="onSelectStage"
          @navigate="navigateTo"
        />

        <PipelineDiagnosticsPanel
          v-if="selectedStage"
          :stage="selectedStage"
          @navigate="navigateTo"
        />
      </template>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { usePipelineStore } from '@/stores/pipeline'
import PipelineDiagnosticsPanel from './PipelineDiagnosticsPanel.vue'
import PipelineFlowchart from './PipelineFlowchart.vue'
import PipelineStepper from './PipelineStepper.vue'
import { normalizeStageQuery, pickDefaultStageKey, statusMeta } from './pipelineUi'

const route = useRoute()
const router = useRouter()
const pipelineStore = usePipelineStore()

const selectedStageKey = ref('')

const pipeline = computed(() => pipelineStore.data)
const semesters = computed(() => pipeline.value?.semesters ?? [])
const overallMeta = computed(() => statusMeta(pipeline.value?.overallStatus ?? 'PENDING'))

const semesterModel = computed<number | undefined>({
  get: () => pipelineStore.selectedSemesterId ?? pipeline.value?.semesterId ?? undefined,
  set: (value) => {
    pipelineStore.selectedSemesterId = value ?? null
  },
})

const selectedStage = computed(() => {
  const stages = pipeline.value?.stages ?? []
  return stages.find((stage) => stage.key === selectedStageKey.value) ?? stages[0] ?? null
})

function syncSelectedStage(forceAutoPick = false) {
  const stages = pipeline.value?.stages ?? []
  if (!stages.length) return
  const fromQuery = normalizeStageQuery(route.query.stage)
  if (fromQuery && stages.some((stage) => stage.key === fromQuery)) {
    selectedStageKey.value = fromQuery
    return
  }
  if (forceAutoPick || !selectedStageKey.value || !stages.some((s) => s.key === selectedStageKey.value)) {
    selectedStageKey.value = pickDefaultStageKey(stages, route.query.stage)
  }
}

async function loadAll(forceAutoPick = false) {
  await Promise.all([
    pipelineStore.loadLayout(),
    pipelineStore.fetchPipeline(pipelineStore.selectedSemesterId),
  ])
  syncSelectedStage(forceAutoPick)
}

async function refreshAll() {
  await loadAll(false)
}

async function onSemesterChange(semesterId: number) {
  selectedStageKey.value = ''
  await pipelineStore.fetchPipeline(semesterId)
  syncSelectedStage(true)
}

function onSelectStage(key: string) {
  selectedStageKey.value = key
}

function navigateTo(targetRoute: string) {
  if (!targetRoute) return
  void router.push(targetRoute)
}

onMounted(() => {
  void loadAll(true)
})

watch(
  () => route.query.stage,
  (nextStage, prevStage) => {
    if (nextStage === prevStage) return
    const valid = normalizeStageQuery(nextStage)
    if (valid) {
      selectedStageKey.value = valid
    }
    void loadAll(!valid)
  },
)
</script>

<style scoped>
.pipeline-view {
  display: flex;
  flex-direction: column;
  gap: 16px;
  max-width: 100%;
}
.toolbar-card {
  border: 1px solid #e7eaf3;
  border-radius: 12px;
}
.toolbar {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 14px;
}
.toolbar-title {
  min-width: 0;
  flex: 1 1 320px;
}
.title-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
h1 {
  margin: 0;
  font-size: 20px;
  color: var(--paiban-ink);
}
.subtitle {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--paiban-muted);
}
.toolbar-controls {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}
.semester-select {
  width: 210px;
}
.next-action-hint {
  margin-top: 10px;
  font-size: 12.5px;
  color: #b91c1c;
}
.pipeline-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-height: 180px;
}

@media (max-width: 600px) {
  .semester-select {
    width: 100%;
  }
}
</style>
