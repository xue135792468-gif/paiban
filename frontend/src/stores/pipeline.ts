import { defineStore } from 'pinia'
import { ref } from 'vue'
import { serverMessage } from '@/api/errors'
import { http } from '@/api/http'

export type PipelineLayout = 'flowchart' | 'stepper'

export type StageStatus =
  | 'DONE'
  | 'READY'
  | 'WARNING'
  | 'ERROR'
  | 'BLOCKED'
  | 'RUNNING'
  | 'PENDING'

export type DiagnosticSeverity = 'OK' | 'WARNING' | 'ERROR'

export interface SemesterOptionDto {
  id: number
  name: string
  current: boolean
}

export interface PipelineActionDto {
  label: string
  route: string
  disabled: boolean
  disabledReason?: string | null
}

export interface PipelineDiagnosticDto {
  code: string
  severity: DiagnosticSeverity
  title: string
  message: string
  actionLabel?: string | null
  actionRoute?: string | null
  metadata?: Record<string, unknown>
}

export interface PipelineSubNodeDto {
  key: string
  title: string
  status: StageStatus
  summary: string
  actionLabel?: string | null
  actionRoute?: string | null
  dingtalkSyncRoute?: string | null
}

export interface PipelineStageDto {
  key: string
  title: string
  description: string
  status: StageStatus
  summary: string
  metrics: Record<string, unknown>
  subNodes: PipelineSubNodeDto[]
  diagnostics: PipelineDiagnosticDto[]
  primaryAction?: PipelineActionDto | null
}

export interface PipelineDto {
  semesterId: number | null
  semesterName: string | null
  semesters: SemesterOptionDto[]
  overallStatus: StageStatus
  stages: PipelineStageDto[]
  nextAction?: PipelineActionDto | null
}

export const usePipelineStore = defineStore('pipeline', () => {
  const layout = ref<PipelineLayout>('flowchart')
  const data = ref<PipelineDto | null>(null)
  const selectedSemesterId = ref<number | null>(null)
  const loading = ref(false)
  const error = ref('')

  function setLayout(next: PipelineLayout) {
    layout.value = next
  }

  async function loadLayout() {
    try {
      const { data: settings } = await http.get<{ pipelineLayout?: string }>('/settings/public')
      layout.value = settings?.pipelineLayout === 'stepper' ? 'stepper' : 'flowchart'
    } catch {
      // Keep current/default layout when public settings fail to load.
    }
  }

  async function fetchPipeline(semesterId?: number | null) {
    loading.value = true
    error.value = ''
    try {
      const config = semesterId != null ? { params: { semesterId } } : undefined
      const { data: payload } = await http.get<PipelineDto>('/onboarding/pipeline', config)
      data.value = payload
      selectedSemesterId.value = payload.semesterId ?? semesterId ?? null
    } catch (err) {
      error.value = serverMessage(err, '加载排课流程失败')
    } finally {
      loading.value = false
    }
  }

  async function refresh() {
    await fetchPipeline(selectedSemesterId.value)
  }

  return {
    layout,
    data,
    selectedSemesterId,
    loading,
    error,
    setLayout,
    loadLayout,
    fetchPipeline,
    refresh,
  }
})
