import type {
  ProposalAction,
  ProposalDiagnosticCategory,
  ResolveOverrides,
} from './useConstraintAi'

export interface DiagnosticMeta {
  key: ProposalDiagnosticCategory
  label: string
  tagType: 'warning' | 'info' | 'danger'
}

const DIAGNOSTIC_META: Record<ProposalDiagnosticCategory, DiagnosticMeta> = {
  MISSING_DATA: {
    key: 'MISSING_DATA',
    label: '① 缺基础数据',
    tagType: 'warning',
  },
  MISSING_DEFINITION_OR_AMBIGUOUS: {
    key: 'MISSING_DEFINITION_OR_AMBIGUOUS',
    label: '② 缺定义 / 重名歧义',
    tagType: 'warning',
  },
  OUT_OF_CAPABILITY: {
    key: 'OUT_OF_CAPABILITY',
    label: '③ 超出系统能力边界',
    tagType: 'info',
  },
  CONFLICT_WITH_SCHEDULE_OR_RULES: {
    key: 'CONFLICT_WITH_SCHEDULE_OR_RULES',
    label: '④ 与作息或已有规则矛盾',
    tagType: 'danger',
  },
}

export function diagnosticMetaOf(
  category: ProposalDiagnosticCategory | null | undefined,
): DiagnosticMeta | null {
  if (!category) {
    return null
  }
  return DIAGNOSTIC_META[category] ?? null
}

/** Extracts the /resolve payload for CONVERT_TO_FIXED_ACTIVITY without mutating drafts. */
export function buildConvertFixedActivityOverrides(action: ProposalAction): ResolveOverrides {
  const payload = action.payload ?? {}
  const overrides: ResolveOverrides = {
    targetType: typeof payload.targetType === 'string' ? payload.targetType : 'CLASS_UNAVAILABLE',
  }
  if (typeof payload.activityLabel === 'string' && payload.activityLabel.trim()) {
    overrides.activityLabel = payload.activityLabel.trim()
  }
  if (typeof payload.timeGroupId === 'number') {
    overrides.timeGroupId = payload.timeGroupId
  }
  if (Array.isArray(payload.days)) {
    overrides.days = payload.days.map(Number).filter(Number.isFinite)
  }
  if (Array.isArray(payload.periods)) {
    overrides.periods = payload.periods.map(Number).filter(Number.isFinite)
  }
  if (typeof payload.gradeId === 'number') {
    overrides.gradeId = payload.gradeId
  }
  if (typeof payload.classId === 'number') {
    overrides.classId = payload.classId
  }
  return overrides
}

export function numberList(value: unknown): number[] {
  if (!Array.isArray(value)) {
    return []
  }
  return Array.from(new Set(value.map(Number).filter(Number.isFinite))).sort((a, b) => a - b)
}
