<template>
  <el-card shadow="never" class="diagnostics-card" data-testid="pipeline-diagnostics">
    <template #header>
      <div class="panel-head">
        <div class="panel-title-block">
          <div class="panel-title-row">
            <h3>{{ stage.title }}</h3>
            <el-tag
              :key="`panel-${stage.key}-${stage.status}`"
              :type="meta.tagType"
              size="small"
              effect="light"
              disable-transitions
            >
              {{ meta.label }}
            </el-tag>
          </div>
          <p class="panel-desc">{{ stage.description || stage.summary }}</p>
        </div>

        <div v-if="stage.primaryAction" class="panel-actions">
          <el-button
            v-if="publishDraftRoute"
            plain
            data-testid="publish-draft-edit-action"
            @click="$emit('navigate', publishDraftRoute)"
          >
            进入草稿微调
          </el-button>
          <el-button
            type="primary"
            :disabled="stage.primaryAction.disabled"
            :title="stage.primaryAction.disabledReason || undefined"
            data-testid="stage-primary-action"
            @click="$emit('navigate', stage.primaryAction.route)"
          >
            {{ stage.primaryAction.label }}
          </el-button>
        </div>
      </div>
    </template>

    <div
      v-if="publishedAtLabel"
      class="publish-meta"
      data-testid="publish-timestamp"
    >
      最近发布时间：{{ publishedAtLabel }}
    </div>

    <div
      v-if="stage.primaryAction?.disabled && stage.primaryAction.disabledReason"
      class="blocked-banner"
      role="status"
      data-testid="stage-blocked-reason"
    >
      <span>{{ stage.primaryAction.disabledReason }}</span>
    </div>

    <div v-if="groups.length === 0" class="empty-diagnostics">
      <div class="empty-summary">{{ stage.summary }}</div>
    </div>

    <div v-else class="groups">
      <section
        v-for="group in groups"
        :key="group.severity"
        class="diag-group"
        :data-testid="`diagnostics-group-${group.severity.toLowerCase()}`"
      >
        <div class="group-header">
          <span class="group-badge" aria-hidden="true">{{ group.badge }}</span>
          <span class="group-title">{{ group.title }}</span>
          <el-tag
            :key="`${stage.key}-${group.severity}-${group.items.length}`"
            :type="group.tagType"
            size="small"
            effect="plain"
            disable-transitions
          >
            {{ group.items.length }} 项
          </el-tag>
        </div>

        <div class="diag-list">
          <div
            v-for="item in group.items"
            :key="`${item.code}-${item.title}-${item.actionRoute ?? ''}`"
            class="diag-row"
            :class="`is-${item.severity.toLowerCase()}`"
            data-testid="diagnostic-item"
            :data-code="item.code"
            :data-severity="item.severity"
          >
            <div class="diag-content">
              <div class="diag-title">{{ item.title }}</div>
              <div class="diag-message">{{ item.message }}</div>
            </div>
            <el-button
              v-if="item.actionRoute"
              :type="item.severity === 'ERROR' ? 'danger' : item.severity === 'WARNING' ? 'warning' : 'primary'"
              plain
              size="small"
              data-testid="diagnostic-action"
              @click="$emit('navigate', item.actionRoute)"
            >
              {{ item.actionLabel || '前往处理' }}
            </el-button>
            <el-button
              v-if="dingtalkSyncRoute(item)"
              type="warning"
              plain
              size="small"
              data-testid="diagnostic-dingtalk-sync"
              @click="navigateDingtalk(item)"
            >
              前往钉钉同步
            </el-button>
          </div>
        </div>
      </section>
    </div>
  </el-card>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { PipelineDiagnosticDto, PipelineStageDto } from '@/stores/pipeline'
import { groupDiagnosticsBySeverity, statusMeta } from './pipelineUi'

const props = defineProps<{
  stage: PipelineStageDto
}>()

const emit = defineEmits<{
  navigate: [route: string]
}>()

function dingtalkSyncRoute(item: PipelineDiagnosticDto): string | null {
  const route = item.metadata?.dingtalkSyncRoute
  return typeof route === 'string' && route.trim() ? route : null
}

function navigateDingtalk(item: PipelineDiagnosticDto) {
  const route = dingtalkSyncRoute(item)
  if (route) emit('navigate', route)
}

const meta = computed(() => statusMeta(props.stage.status))
const groups = computed(() => groupDiagnosticsBySeverity(props.stage.diagnostics))

const publishedAtLabel = computed(() => {
  if (props.stage.key !== 'publish' || props.stage.status !== 'DONE') return ''
  const raw = props.stage.metrics?.publishedAt
  if (typeof raw !== 'string' || !raw.trim()) return ''
  const date = new Date(raw)
  return Number.isNaN(date.getTime())
    ? raw
    : date.toLocaleString('zh-CN', { hour12: false })
})

const publishDraftRoute = computed(() => {
  if (props.stage.key !== 'publish' || props.stage.status !== 'DONE') return ''
  const draftId = props.stage.metrics?.latestDraftId ?? props.stage.metrics?.publishedDraftId
  return typeof draftId === 'number' || typeof draftId === 'string'
    ? `/workbench/drafts/${draftId}`
    : ''
})
</script>

<style scoped>
.diagnostics-card {
  border: 1px solid #e7eaf3;
  border-radius: 12px;
}
.panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
}
.panel-title-block {
  min-width: 0;
  flex: 1;
}
.panel-title-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
h3 {
  margin: 0;
  font-size: 16px;
  color: var(--paiban-ink);
}
.panel-desc {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--paiban-muted);
}
.panel-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}
.publish-meta {
  margin-bottom: 12px;
  padding: 8px 12px;
  border-radius: 8px;
  background: #f0fdf4;
  border: 1px solid #bbf7d0;
  color: #166534;
  font-size: 13px;
}
.blocked-banner {
  margin-bottom: 14px;
  padding: 10px 14px;
  border-radius: 8px;
  background: #fef2f2;
  border: 1px solid #fecaca;
  color: #b91c1c;
  font-size: 13px;
  font-weight: 500;
}
.empty-diagnostics {
  padding: 12px 4px;
  color: var(--paiban-muted);
  font-size: 13.5px;
}
.groups {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.group-header {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}
.group-title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--paiban-ink);
}
.diag-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.diag-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  padding: 12px 14px;
  border-radius: 10px;
  border: 1px solid #eef0f6;
  background: #fafbfe;
}
.diag-row.is-error {
  border-color: #fecaca;
  background: #fef2f2;
}
.diag-row.is-warning {
  border-color: #fde68a;
  background: #fffbeb;
}
.diag-row.is-ok {
  border-color: #bbf7d0;
  background: #f0fdf4;
}
.diag-content {
  flex: 1;
  min-width: 200px;
}
.diag-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--paiban-ink);
}
.diag-message {
  margin-top: 3px;
  font-size: 13px;
  line-height: 1.5;
  color: var(--paiban-muted);
}
</style>
