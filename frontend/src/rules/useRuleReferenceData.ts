import { ref } from 'vue'
import { http } from '@/api/http'
import type { ConstraintTypeDef, OptionItem } from '@/components/constraints/types'
import { entryBackedTypeCodes } from '@/rules/compiler'
import { activeOnly } from '@/utils/activeOptions'

export interface SemesterOption {
  id: number
  name: string
  current: boolean
  active?: boolean
}

/**
 * Reference-data loader for RuleBuilderView so the page SFC stays focused on state
 * orchestration and well below the 600-line SFC limit.
 */
export function useRuleReferenceData() {
  const semesters = ref<SemesterOption[]>([])
  const semesterId = ref<number | null>(null)
  const teachers = ref<OptionItem[]>([])
  const grades = ref<OptionItem[]>([])
  const classes = ref<OptionItem[]>([])
  const courses = ref<OptionItem[]>([])
  const catalogue = ref<ConstraintTypeDef[]>([])
  const entryBackedTypes = ref<Set<string>>(new Set())
  const aiAvailable = ref(false)

  async function loadSemesters() {
    const [listRes, currentRes] = await Promise.all([
      http.get<SemesterOption[]>('/semesters'),
      http.get<SemesterOption>('/semesters/current', { validateStatus: (status) => status < 500 }),
    ] as const)
    semesters.value = activeOnly(listRes.data ?? [])
    if (currentRes.status === 200 && currentRes.data?.id) {
      semesterId.value = currentRes.data.id
      return
    }
    const currentInList = semesters.value.find((semester) => semester.current)
    semesterId.value = currentInList?.id ?? semesters.value[0]?.id ?? null
  }

  async function loadTeachers() {
    const { data } = await http.get<Array<OptionItem & { active?: boolean }>>('/teachers/options')
    teachers.value = activeOnly(data ?? []).map((teacher) => ({ id: teacher.id, name: teacher.name }))
  }

  async function loadCourses() {
    const { data } = await http.get<Array<{ id: number; name: string; active?: boolean }>>('/courses')
    courses.value = activeOnly(data ?? []).map((course) => ({ id: course.id, name: course.name }))
  }

  async function loadGrades() {
    if (semesterId.value === null) {
      grades.value = []
      return
    }
    const { data } = await http.get<Array<{ id: number; name: string; active?: boolean }>>('/grades', {
      params: { semesterId: semesterId.value },
    })
    grades.value = activeOnly(data ?? []).map((item) => ({ id: item.id, name: item.name }))
  }

  async function loadClasses() {
    if (semesterId.value === null) {
      classes.value = []
      return
    }
    const { data } = await http.get<Array<{ id: number; name: string; active?: boolean }>>('/classes', {
      params: { semesterId: semesterId.value },
    })
    classes.value = activeOnly(data ?? []).map((item) => ({ id: item.id, name: item.name }))
  }

  async function loadCatalogue() {
    const { data } = await http.get<ConstraintTypeDef[]>('/constraint-types')
    const types = data ?? []
    catalogue.value = types
    entryBackedTypes.value = entryBackedTypeCodes(types)
  }

  async function loadAiAvailability() {
    try {
      const { data } = await http.get<{ available?: boolean }>('/constraint-proposals/availability')
      aiAvailable.value = data?.available === true
    } catch {
      // Rules remain fully usable without the optional AI feature.
      aiAvailable.value = false
    }
  }

  return {
    semesters,
    semesterId,
    teachers,
    grades,
    classes,
    courses,
    catalogue,
    entryBackedTypes,
    aiAvailable,
    loadSemesters,
    loadTeachers,
    loadCourses,
    loadGrades,
    loadClasses,
    loadCatalogue,
    loadAiAvailability,
  }
}
