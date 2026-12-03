import { DINGTALK_SYNC_TIMEOUT_MS, http } from '@/api/http'

/** Result of an organisation sync (`/integrations/{platform}/sync`). */
export interface SyncResult {
  success: boolean
  created: number
  updated: number
  deactivated: number
  accountDisabled?: number
  skipped: number
  suspected: number
  departmentsScanned: number
  usersScanned: number
  elapsedMs: number
  message: string
}

export interface DingTalkConfig {
  enabled: boolean
  appKey: string
  appSecret?: string
  hasSecret: boolean
  agentId: string
  corpId?: string
  syncStrategy: string
}

export interface SyncFieldChange {
  field: string
  label: string
  localValue: string | null
  remoteValue: string | null
}

export interface SyncCandidate {
  id: number
  name: string
  employeeNo: string | null
  phone: string | null
}

export type SyncCategory = 'CREATE' | 'MERGE' | 'SUSPECTED' | 'SKIP'
export type MatchBasis = 'DINGTALK_USER_ID' | 'EMPLOYEE_NO' | 'PHONE'

export interface SyncDepartmentRef {
  id: number | null
  name: string | null
}

export interface SyncItem {
  userId: string
  name: string
  employeeNo: string | null
  phone: string | null
  position?: string | null
  staffType?: 'TEACHER' | 'ADMIN' | null
  departments: string[]
  departmentIds?: number[]
  departmentRefs?: SyncDepartmentRef[]
  active: boolean
  category: SyncCategory
  reason: string
  matchedTeacherId: number | null
  matchedTeacherName: string | null
  fills: SyncFieldChange[]
  conflicts: SyncFieldChange[]
  candidates: SyncCandidate[]
  matchBasis?: MatchBasis | null
  matchBasisLabel?: string | null
}

export interface SyncDepartmentGroup {
  departmentId?: number | null
  department: string
  items: SyncItem[]
}

export interface SyncSummary {
  create: number
  merge: number
  suspected: number
  skip: number
}

export interface DeactivationCandidate {
  accountId: number
  accountName: string
  displayName: string
  teacherId: number
  teacherName: string
  dingtalkUserId: string
}

export interface DeactivationSelection {
  accountId: number
  teacherId: number
  dingtalkUserId: string
}

export interface SyncPreview {
  success: boolean
  message: string
  departmentsScanned: number
  usersScanned: number
  skippedDepartments: number
  failedDepartments: number
  elapsedMs: number
  skippedDepartmentNames: string[]
  summary: SyncSummary
  departments: SyncDepartmentGroup[]
  scanComplete: boolean
  deactivationWarning: string | null
  deactivations: DeactivationCandidate[]
}

export type SuspectedAction = 'MERGE' | 'CREATE' | 'SKIP'

export interface SuspectedDecision {
  userId: string
  action: SuspectedAction
  teacherId?: number
}

export interface SyncConfirmRequest {
  excludedDepartments: string[]
  excludedDepartmentIds: number[]
  excludedUserIds: string[]
  suspectedDecisions: SuspectedDecision[]
  deactivationSelections?: DeactivationSelection[]
}

export interface DingTalkTestNotificationResult {
  success: boolean
  message: string
}

/** Verifies AgentId + the app's work-notification permission end to end. */
export function sendDingTalkTestNotification() {
  return http.post<DingTalkTestNotificationResult>('/integrations/dingtalk/test-notification')
}

export type HomeSchoolAction = 'CREATE' | 'UPDATE' | 'UNCHANGED' | 'SKIP'

export interface HomeSchoolClassPreview {
  classDeptId: number
  className: string
  classAction: HomeSchoolAction
  studentCount: number
  headTeacherUserId: string | null
  headTeacherName: string | null
  warning: string | null
  warningMessage: string | null
}

export interface HomeSchoolGradePreview {
  gradeDeptId: number | null
  gradeName: string
  gradeAction: HomeSchoolAction
  importable: boolean
  classes: HomeSchoolClassPreview[]
}

export interface HomeSchoolSyncPreview {
  success: boolean
  message: string
  gradesScanned: number
  classesScanned: number
  elapsedMs: number
  grades: HomeSchoolGradePreview[]
}

export interface HomeSchoolSyncResult {
  success: boolean
  message: string
  gradesCreated: number
  gradesUpdated: number
  classesCreated: number
  classesUpdated: number
  skipped: number
  elapsedMs: number
}

/** Read-only home-school preview for the target semester. */
export function previewHomeSchoolSync(semesterId: number) {
  return http.post<HomeSchoolSyncPreview>(
    '/integrations/dingtalk/home-school/sync/preview',
    { semesterId },
    { timeout: DINGTALK_SYNC_TIMEOUT_MS },
  )
}

/** Writes the selected home-school classes into the target semester. */
export function confirmHomeSchoolSync(semesterId: number, selectedClassDeptIds: number[]) {
  return http.post<HomeSchoolSyncResult>(
    '/integrations/dingtalk/home-school/sync/confirm',
    { semesterId, selectedClassDeptIds },
    { timeout: DINGTALK_SYNC_TIMEOUT_MS },
  )
}

/**
 * Mirrors the backend exclusion rule: a user is dropped only when every department
 * they belong to is excluded (by stable id when present, otherwise by name) or when
 * the user is explicitly excluded.
 */
export function isUserIncluded(
  item: Pick<SyncItem, 'userId' | 'departments' | 'departmentIds' | 'departmentRefs'>,
  excludedDepartments: string[],
  excludedUserIds: string[],
  excludedDepartmentIds: number[] = [],
): boolean {
  if (excludedUserIds.includes(item.userId)) {
    return false
  }
  const refs = item.departmentRefs ?? []
  if (refs.length > 0) {
    return !refs.every(
      (ref) =>
        (ref.id != null && excludedDepartmentIds.includes(ref.id)) ||
        (ref.name != null && excludedDepartments.includes(ref.name)),
    )
  }
  const departmentIds = item.departmentIds ?? []
  if (departmentIds.length > 0) {
    return !departmentIds.every((id) => excludedDepartmentIds.includes(id))
  }
  if (item.departments.length === 0) {
    return true
  }
  return !item.departments.every((department) => excludedDepartments.includes(department))
}
