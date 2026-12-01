<template>
  <nav v-if="visible" class="pipeline-context-bar" aria-label="排课流程返航条" data-testid="pipeline-context-bar">
    <el-button
      link
      type="primary"
      class="return-btn"
      data-testid="pipeline-return-home"
      @click="router.push('/')"
    >
      ◀ 返回排课流程
    </el-button>
    <div class="stage-list">
      <button
        v-for="stage in stages"
        :key="stage.key"
        type="button"
        class="stage-pill"
        :data-status="stage.status"
        :title="`${stage.title}：${statusText(stage.status)}`"
        data-testid="pipeline-stage-pill"
        @click="router.push({ path: '/', query: { stage: stage.key } })"
      >
        <span class="status-dot" :class="dotClass(stage.status)" />
        <span>{{ stage.title }}</span>
      </button>
    </div>
  </nav>
</template>

<script setup lang="ts">
import { computed, onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { canAccessSchedulingPipeline } from '@/constants/permissions'
import { useAuthStore } from '@/stores/auth'
import { usePipelineStore, type StageStatus } from '@/stores/pipeline'

const DEFAULT_STAGES: Array<{ key: string; title: string }> = [
  { key: 'foundation', title: '初始数据' },
  { key: 'rules', title: '排课规则' },
  { key: 'scheduling', title: '自动排课' },
  { key: 'publish', title: '微调发布' },
]

const STATUS_LABELS: Record<StageStatus, string> = {
  DONE: '已完成',
  READY: '就绪',
  WARNING: '需留意',
  ERROR: '有错误',
  BLOCKED: '已阻断',
  RUNNING: '进行中',
  PENDING: '未开始',
}

const auth = useAuthStore()
const pipelineStore = usePipelineStore()
const route = useRoute()
const router = useRouter()

const visible = computed(
  () => canAccessSchedulingPipeline((permission) => auth.hasPermission(permission)) && route.path !== '/',
)

const stages = computed(() => {
  const remoteStages = pipelineStore.data?.stages ?? []
  return DEFAULT_STAGES.map((item) => {
    const matched = remoteStages.find((stage) => stage.key === item.key)
    return {
      key: item.key,
      title: item.title,
      status: matched?.status ?? ('PENDING' as StageStatus),
    }
  })
})

function dotClass(status: StageStatus): string {
  if (status === 'DONE') return 'dot-green'
  if (status === 'ERROR' || status === 'BLOCKED') return 'dot-red'
  if (status === 'READY' || status === 'WARNING' || status === 'RUNNING') return 'dot-amber'
  return 'dot-grey'
}

function statusText(status: StageStatus): string {
  return STATUS_LABELS[status] ?? '未开始'
}

function ensurePipelineLoaded() {
  if (visible.value && pipelineStore.data == null && !pipelineStore.loading) {
    void pipelineStore.fetchPipeline()
  }
}

onMounted(ensurePipelineLoaded)
watch(visible, ensurePipelineLoaded)
</script>

<style scoped>
.pipeline-context-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  padding: 8px 14px;
  margin-bottom: 14px;
  background: #ffffff;
  border: 1px solid #e7eaf3;
  border-radius: 10px;
}
.return-btn {
  font-weight: 600;
  padding-left: 0;
}
.stage-list {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.stage-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border: 1px solid #eef0f6;
  border-radius: 999px;
  background: #f8f9fc;
  color: var(--paiban-ink);
  font-size: 12px;
  cursor: pointer;
  transition: background-color 0.15s ease, border-color 0.15s ease;
}
.stage-pill:hover {
  background: #eef2ff;
  border-color: #c7d2fe;
}
.status-dot {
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
</style>
