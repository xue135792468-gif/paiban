import type {
  DiagnosticSeverity,
  PipelineDiagnosticDto,
  PipelineStageDto,
  StageStatus,
} from '@/stores/pipeline'

export const VALID_STAGE_KEYS = ['foundation', 'rules', 'scheduling', 'publish'] as const
export type StageKey = (typeof VALID_STAGE_KEYS)[number]

export type ElTagType = 'success' | 'warning' | 'danger' | 'info' | 'primary'
export type ToneKind = 'green' | 'amber' | 'red' | 'grey'

export interface StatusMeta {
  label: string
  overallLabel: string
  tagType: ElTagType
  tone: ToneKind
}

export const STAGE_STATUS_META: Record<StageStatus, StatusMeta> = {
  DONE: { label: '已完成', overallLabel: '全部就绪', tagType: 'success', tone: 'green' },
  READY: { label: '可进行', overallLabel: '前置就绪', tagType: 'primary', tone: 'amber' },
  WARNING: { label: '需留意', overallLabel: '存在提醒', tagType: 'warning', tone: 'amber' },
  ERROR: { label: '有阻断', overallLabel: '存在阻断', tagType: 'danger', tone: 'red' },
  BLOCKED: { label: '已阻断', overallLabel: '已阻断', tagType: 'danger', tone: 'red' },
  RUNNING: { label: '排课中', overallLabel: '排课中', tagType: 'primary', tone: 'amber' },
  PENDING: { label: '待前置', overallLabel: '待配置', tagType: 'info', tone: 'grey' },
}

export function statusMeta(status: StageStatus): StatusMeta {
  return STAGE_STATUS_META[status] ?? STAGE_STATUS_META.PENDING
}

export function isValidStageKey(raw: unknown): raw is StageKey {
  const value = Array.isArray(raw) ? raw[0] : raw
  return typeof value === 'string' && (VALID_STAGE_KEYS as readonly string[]).includes(value)
}

export function normalizeStageQuery(raw: unknown): StageKey | undefined {
  const value = Array.isArray(raw) ? raw[0] : raw
  return isValidStageKey(value) ? value : undefined
}

/**
 * Selects the focused stage key from explicit URL query, otherwise prioritizing
 * the first ERROR stage, then WARNING, then READY/RUNNING, else `foundation`.
 */
export function pickDefaultStageKey(stages: PipelineStageDto[], queryStage?: unknown): string {
  const requested = normalizeStageQuery(queryStage)
  if (requested && stages.some((stage) => stage.key === requested)) {
    return requested
  }
  const byStatus = (targets: StageStatus[]) =>
    stages.find((stage) => targets.includes(stage.status))?.key
  return (
    byStatus(['ERROR']) ??
    byStatus(['WARNING']) ??
    byStatus(['READY', 'RUNNING']) ??
    stages[0]?.key ??
    'foundation'
  )
}

export interface DiagnosticGroup {
  severity: DiagnosticSeverity
  title: string
  badge: string
  tagType: ElTagType
  testId: string
  items: PipelineDiagnosticDto[]
}

const SEVERITY_ORDER: Array<{
  severity: DiagnosticSeverity
  title: string
  badge: string
  tagType: ElTagType
  testId: string
}> = [
  {
    severity: 'ERROR',
    title: '阻断报错',
    badge: '🔴',
    tagType: 'danger',
    testId: 'diagnostics-group-error',
  },
  {
    severity: 'WARNING',
    title: '温和提醒',
    badge: '🟡',
    tagType: 'warning',
    testId: 'diagnostics-group-warning',
  },
  {
    severity: 'OK',
    title: '已就绪明细',
    badge: '🟢',
    tagType: 'success',
    testId: 'diagnostics-group-ok',
  },
]

export function groupDiagnosticsBySeverity(diagnostics: PipelineDiagnosticDto[]): DiagnosticGroup[] {
  return SEVERITY_ORDER.map((group) => ({
    ...group,
    items: diagnostics.filter((item) => item.severity === group.severity),
  })).filter((group) => group.items.length > 0)
}
