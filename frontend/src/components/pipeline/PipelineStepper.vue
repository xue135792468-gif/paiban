<template>
  <section class="stepper" aria-label="横向流水线步进视图" data-testid="pipeline-stepper">
    <div
      v-for="(stage, index) in stages"
      :key="stage.key"
      class="step-item"
      :class="[`tone-${statusMeta(stage.status).tone}`, { 'is-selected': selectedKey === stage.key }]"
      role="button"
      tabindex="0"
      :data-testid="`pipeline-stage-${stage.key}`"
      :data-status="stage.status"
      :data-selected="selectedKey === stage.key ? 'true' : 'false'"
      @click="$emit('select', stage.key)"
      @keydown.enter.prevent="$emit('select', stage.key)"
      @keydown.space.prevent="$emit('select', stage.key)"
    >
      <div class="step-track">
        <span class="step-circle">
          <template v-if="stage.status === 'DONE'">✓</template>
          <template v-else-if="stage.status === 'ERROR' || stage.status === 'BLOCKED'">!</template>
          <template v-else>{{ index + 1 }}</template>
        </span>
        <span v-if="index < stages.length - 1" class="step-line" />
      </div>

      <div class="step-card">
        <div class="step-head">
          <span class="step-title">{{ stage.title }}</span>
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
        <div class="step-summary">{{ stage.summary }}</div>
        <div v-if="stage.status === 'BLOCKED'" class="step-blocked">前置阻断 · 暂不可排课</div>
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
import type { PipelineStageDto } from '@/stores/pipeline'
import { statusMeta } from './pipelineUi'

defineProps<{
  stages: PipelineStageDto[]
  selectedKey: string
}>()

defineEmits<{
  select: [key: string]
  navigate: [route: string]
}>()
</script>

<style scoped>
.stepper {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  width: 100%;
  max-width: 100%;
}
.step-item {
  min-width: 0;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.step-track {
  display: flex;
  align-items: center;
  gap: 8px;
}
.step-circle {
  width: 28px;
  height: 28px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  font-size: 13px;
  font-weight: 700;
  flex-shrink: 0;
  background: #e5e7eb;
  color: #4b5563;
}
.tone-green .step-circle {
  background: #16a34a;
  color: #ffffff;
}
.tone-amber .step-circle {
  background: #f59e0b;
  color: #ffffff;
}
.tone-red .step-circle {
  background: #dc2626;
  color: #ffffff;
}
.step-line {
  flex: 1;
  height: 2px;
  background: #e5e7eb;
}
.tone-green .step-line {
  background: #86efac;
}
.tone-red .step-line {
  background: #fca5a5;
}
.tone-amber .step-line {
  background: #fde68a;
}
.step-card {
  flex: 1;
  background: #ffffff;
  border: 1.5px solid #e5e7eb;
  border-radius: 10px;
  padding: 12px;
  transition: border-color 0.15s ease, box-shadow 0.15s ease;
}
.step-item.is-selected .step-card {
  border-color: #4f6ef7;
  box-shadow: 0 0 0 3px rgba(79, 110, 247, 0.16);
}
.tone-red .step-card {
  border-color: #fecaca;
}
.tone-green .step-card {
  border-color: #bbf7d0;
}
.tone-amber .step-card {
  border-color: #fde68a;
}
.step-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.step-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--paiban-ink);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.step-summary {
  margin-top: 6px;
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--paiban-muted);
}
.step-blocked {
  margin-top: 8px;
  font-size: 12px;
  font-weight: 600;
  color: #b91c1c;
}

@media (max-width: 960px) {
  .stepper {
    grid-template-columns: 1fr;
  }
  .step-line {
    display: none;
  }
}
</style>
