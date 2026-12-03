<template>
  <section class="flowchart" aria-label="排课节点连线流程图" data-testid="pipeline-flowchart">
    <template v-for="(stage, index) in stages" :key="stage.key">
      <div
        class="stage-node"
        :class="[
          `tone-${statusMeta(stage.status).tone}`,
          { 'is-selected': selectedKey === stage.key, 'is-foundation': stage.key === 'foundation' },
        ]"
        role="button"
        tabindex="0"
        :data-testid="`pipeline-stage-${stage.key}`"
        :data-status="stage.status"
        :data-selected="selectedKey === stage.key ? 'true' : 'false'"
        @click="$emit('select', stage.key)"
        @keydown.enter.prevent="$emit('select', stage.key)"
        @keydown.space.prevent="$emit('select', stage.key)"
      >
        <div class="node-head">
          <div class="node-title-row">
            <span class="step-badge">{{ String(index + 1).padStart(2, '0') }}</span>
            <span class="node-title">{{ stage.title }}</span>
          </div>
          <el-tag
            :key="`${stage.key}-${stage.status}`"
            :type="statusMeta(stage.status).tagType"
            size="small"
            effect="light"
            disable-transitions
          >
            {{ statusMeta(stage.status).label }}
          </el-tag>
        </div>

        <p class="node-summary">{{ stage.summary }}</p>

        <div v-if="stage.key === 'foundation' && stage.subNodes.length" class="subnodes-area">
          <div class="subnodes-list">
            <div
              v-for="sub in stage.subNodes"
              :key="sub.key"
              class="subnode-card"
              :class="`tone-${statusMeta(sub.status).tone}`"
              :data-testid="`pipeline-subnode-${sub.key}`"
              :data-status="sub.status"
              @click.stop="onSubNodeClick(stage.key)"
            >
              <div class="subnode-top">
                <span class="subnode-dot" :class="`dot-${statusMeta(sub.status).tone}`" />
                <span class="subnode-title">{{ sub.title }}</span>
                <el-button
                  v-if="sub.actionRoute"
                  link
                  type="primary"
                  size="small"
                  class="subnode-link"
                  :data-testid="`pipeline-subaction-${sub.key}`"
                  @click.stop="$emit('navigate', sub.actionRoute)"
                >
                  {{ sub.actionLabel || '前往' }} →
                </el-button>
                <el-button
                  v-if="sub.dingtalkSyncRoute"
                  link
                  type="warning"
                  size="small"
                  class="subnode-link"
                  :data-testid="`pipeline-dingtalk-sync-${sub.key}`"
                  @click.stop="navigateDingtalkSync(sub.dingtalkSyncRoute)"
                >
                  前往钉钉同步 →
                </el-button>
              </div>
              <div class="subnode-summary">{{ sub.summary }}</div>
            </div>
          </div>
          <div class="converge-branch" aria-hidden="true">
            <span class="converge-line" />
            <span class="converge-label">汇总体检</span>
          </div>
        </div>

        <div v-if="stage.status === 'BLOCKED'" class="blocked-pill" data-testid="stage-blocked-badge">
          前置阻断 · 暂不可排课
        </div>
      </div>

      <div
        v-if="index < stages.length - 1"
        class="flow-connector"
        :class="`connector-${statusMeta(stage.status).tone}`"
        aria-hidden="true"
      >
        <span class="connector-shaft" />
        <span class="connector-head">▶</span>
      </div>
    </template>
  </section>
</template>

<script setup lang="ts">
import type { PipelineStageDto } from '@/stores/pipeline'
import { statusMeta } from './pipelineUi'

defineProps<{
  stages: PipelineStageDto[]
  selectedKey: string
}>()

const emit = defineEmits<{
  select: [key: string]
  navigate: [route: string]
}>()

function onSubNodeClick(stageKey: string) {
  emit('select', stageKey)
}

function navigateDingtalkSync(route: string | null | undefined) {
  if (route) emit('navigate', route)
}
</script>

<style scoped>
.flowchart {
  display: flex;
  align-items: stretch;
  gap: 8px;
  width: 100%;
  max-width: 100%;
}
.stage-node {
  flex: 1 1 0;
  min-width: 0;
  background: #ffffff;
  border: 1.5px solid #e5e7eb;
  border-radius: 12px;
  padding: 14px;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 10px;
  transition: border-color 0.15s ease, box-shadow 0.15s ease, background-color 0.15s ease;
}
.stage-node.is-foundation {
  flex: 1.45 1 0;
}
.stage-node:hover {
  box-shadow: 0 6px 18px rgba(15, 23, 42, 0.06);
}
.stage-node.is-selected {
  box-shadow: 0 0 0 3px rgba(79, 110, 247, 0.18);
  border-color: #4f6ef7;
}
.stage-node.tone-green {
  border-color: #bbf7d0;
  background: linear-gradient(180deg, #f0fdf4 0%, #ffffff 42%);
}
.stage-node.tone-amber {
  border-color: #fde68a;
  background: linear-gradient(180deg, #fffbeb 0%, #ffffff 42%);
}
.stage-node.tone-red {
  border-color: #fecaca;
  background: linear-gradient(180deg, #fef2f2 0%, #ffffff 42%);
}
.stage-node.tone-grey {
  border-color: #e5e7eb;
  background: #f9fafb;
}
.stage-node.is-selected.tone-green {
  border-color: #16a34a;
}
.stage-node.is-selected.tone-amber {
  border-color: #d97706;
}
.stage-node.is-selected.tone-red {
  border-color: #dc2626;
}
.node-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.node-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.step-badge {
  width: 24px;
  height: 24px;
  border-radius: 7px;
  background: #eef2ff;
  color: #4338ca;
  font-size: 12px;
  font-weight: 700;
  display: grid;
  place-items: center;
  flex-shrink: 0;
}
.tone-red .step-badge {
  background: #fee2e2;
  color: #b91c1c;
}
.tone-green .step-badge {
  background: #dcfce7;
  color: #15803d;
}
.tone-amber .step-badge {
  background: #fef3c7;
  color: #b45309;
}
.node-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--paiban-ink);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.node-summary {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--paiban-muted);
}
.subnodes-area {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 2px;
}
.subnodes-list {
  display: flex;
  flex-direction: column;
  gap: 7px;
}
.subnode-card {
  padding: 8px 10px;
  border-radius: 8px;
  border: 1px solid #e5e7eb;
  background: #ffffff;
  transition: border-color 0.15s ease;
}
.subnode-card.tone-red {
  border-color: #fca5a5;
  background: #fffafa;
}
.subnode-card.tone-amber {
  border-color: #fcd34d;
  background: #fffdf5;
}
.subnode-card.tone-green {
  border-color: #bbf7d0;
}
.subnode-top {
  display: flex;
  align-items: center;
  gap: 6px;
}
.subnode-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex-shrink: 0;
}
.dot-green {
  background: #16a34a;
}
.dot-amber {
  background: #d97706;
}
.dot-red {
  background: #dc2626;
}
.dot-grey {
  background: #9ca3af;
}
.subnode-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--paiban-ink);
  flex: 1;
  min-width: 0;
}
.subnode-link {
  padding: 0;
  height: auto;
  font-size: 12px;
}
.subnode-summary {
  margin-top: 3px;
  padding-left: 14px;
  font-size: 12px;
  color: var(--paiban-muted);
}
.converge-branch {
  display: flex;
  align-items: center;
  gap: 6px;
  padding-top: 2px;
}
.converge-line {
  flex: 1;
  height: 2px;
  background: repeating-linear-gradient(90deg, #cbd5e1 0 6px, transparent 6px 10px);
}
.converge-label {
  font-size: 11px;
  color: #64748b;
  white-space: nowrap;
}
.blocked-pill {
  margin-top: auto;
  display: inline-flex;
  align-items: center;
  align-self: flex-start;
  padding: 3px 8px;
  border-radius: 6px;
  background: #fee2e2;
  color: #b91c1c;
  font-size: 12px;
  font-weight: 600;
}
.flow-connector {
  display: flex;
  align-items: center;
  flex-shrink: 0;
  width: 22px;
  color: #9ca3af;
}
.connector-shaft {
  flex: 1;
  height: 2px;
  background: currentColor;
}
.connector-head {
  font-size: 11px;
  line-height: 1;
  margin-left: -2px;
}
.connector-green {
  color: #16a34a;
}
.connector-amber {
  color: #d97706;
}
.connector-red {
  color: #dc2626;
}
.connector-grey {
  color: #cbd5e1;
}

@media (max-width: 1080px) {
  .flowchart {
    flex-direction: column;
    gap: 6px;
  }
  .stage-node,
  .stage-node.is-foundation {
    flex: none;
    width: 100%;
  }
  .flow-connector {
    width: auto;
    height: 20px;
    flex-direction: column;
    justify-content: center;
  }
  .connector-shaft {
    width: 2px;
    height: 10px;
    flex: none;
  }
  .connector-head {
    margin-left: 0;
    margin-top: -3px;
    transform: rotate(90deg);
  }
}
</style>
