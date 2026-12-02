import { describe, expect, it } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import HomeSchoolSyncPreview from './HomeSchoolSyncPreview.vue'
import type { HomeSchoolSyncPreview as HomeSchoolPreview } from '@/api/integration'

function makePreview(overrides: Partial<HomeSchoolPreview> = {}): HomeSchoolPreview {
  return {
    success: true,
    message: '',
    gradesScanned: 99,
    classesScanned: 99,
    elapsedMs: 24,
    grades: [
      {
        gradeDeptId: 100,
        gradeName: '一年级',
        gradeAction: 'CREATE',
        importable: true,
        classes: [
          {
            classDeptId: 101,
            className: '一1班',
            classAction: 'CREATE',
            studentCount: 41,
            headTeacherUserId: 'dd-head-1',
            headTeacherName: '张老师',
            warning: null,
            warningMessage: null,
          },
          {
            classDeptId: 102,
            className: '一2班',
            classAction: 'UPDATE',
            studentCount: 38,
            headTeacherUserId: null,
            headTeacherName: null,
            warning: 'HEAD_TEACHER_NOT_FOUND',
            warningMessage: '班主任在本地教师库中未找到，确认后将暂空班主任',
          },
          {
            classDeptId: 103,
            className: '一3班',
            classAction: 'SKIP',
            studentCount: 0,
            headTeacherUserId: null,
            headTeacherName: null,
            warning: null,
            warningMessage: null,
          },
        ],
      },
      {
        gradeDeptId: null,
        gradeName: '未分年级',
        gradeAction: 'SKIP',
        importable: false,
        classes: [
          {
            classDeptId: 104,
            className: '未分班',
            classAction: 'SKIP',
            studentCount: 12,
            headTeacherUserId: null,
            headTeacherName: null,
            warning: 'GRADE_NOT_FOUND',
            warningMessage: '未在钉钉中找到所属年级',
          },
        ],
      },
    ],
    ...overrides,
  }
}

function mountPreview(preview: HomeSchoolPreview | null) {
  return mount(HomeSchoolSyncPreview, {
    props: { preview, confirming: false },
    global: { plugins: [ElementPlus] },
  })
}

function isChecked(wrapper: ReturnType<typeof mountPreview>, testId: string): boolean {
  return (wrapper.get(`[data-testid="${testId}"] input`).element as HTMLInputElement).checked
}

describe('HomeSchoolSyncPreview: 按年级与班级勾选', () => {
  it('默认只勾选可导入且动作非 SKIP 的班级，确认按钮实时计数', async () => {
    const wrapper = mountPreview(makePreview())
    await flushPromises()

    expect(isChecked(wrapper, 'home-school-class-101')).toBe(true)
    expect(isChecked(wrapper, 'home-school-class-102')).toBe(true)
    expect(isChecked(wrapper, 'home-school-class-103')).toBe(false)
    expect(isChecked(wrapper, 'home-school-class-104')).toBe(false)
    expect(wrapper.get('[data-testid="home-school-confirm"]').text()).toContain('确认同步 2 个班级')
    wrapper.unmount()
  })

  it('年级全选取消与恢复只影响本年级，未分年级分组不可勾选', async () => {
    const wrapper = mountPreview(makePreview())
    await flushPromises()

    const gradeToggle = wrapper.get('[data-testid="home-school-grade-toggle-100"]')
    await gradeToggle.get('input').trigger('change')
    await flushPromises()

    expect(isChecked(wrapper, 'home-school-class-101')).toBe(false)
    expect(isChecked(wrapper, 'home-school-class-102')).toBe(false)
    expect(wrapper.get('[data-testid="home-school-confirm"]').text()).toContain('确认同步 0 个班级')
    expect(
      wrapper.get('[data-testid="home-school-confirm"]').attributes('disabled'),
    ).toBeDefined()

    await gradeToggle.get('input').trigger('change')
    await flushPromises()

    expect(isChecked(wrapper, 'home-school-class-101')).toBe(true)
    expect(isChecked(wrapper, 'home-school-class-102')).toBe(true)
    expect(isChecked(wrapper, 'home-school-class-103')).toBe(false)
    expect(wrapper.get('[data-testid="home-school-confirm"]').text()).toContain('确认同步 2 个班级')

    expect(wrapper.get('[data-testid="home-school-grade-toggle-ungrouped"]').classes()).toContain(
      'is-disabled',
    )
    expect(isChecked(wrapper, 'home-school-class-104')).toBe(false)
    wrapper.unmount()
  })

  it('逐班勾选切换选中状态并按预览顺序 emit 班级 ID 列表', async () => {
    const wrapper = mountPreview(makePreview())
    await flushPromises()

    await wrapper.get('[data-testid="home-school-class-102"] input').trigger('change')
    await wrapper.get('[data-testid="home-school-class-103"] input').trigger('change')
    await flushPromises()

    expect(wrapper.get('[data-testid="home-school-confirm"]').text()).toContain('确认同步 1 个班级')

    await wrapper.get('[data-testid="home-school-confirm"]').trigger('click')
    await flushPromises()

    expect(wrapper.emitted('confirm')).toHaveLength(1)
    expect(wrapper.emitted('confirm')?.[0]?.[0]).toEqual([101])
    wrapper.unmount()
  })

  it('缺失班主任显示黄色提醒，其余警告展示后端说明', async () => {
    const wrapper = mountPreview(makePreview())
    await flushPromises()

    const warning = wrapper.get('[data-testid="home-school-head-teacher-warning"]')
    expect(warning.text()).toBe('班主任尚未导入本地教师库')
    expect(warning.classes()).toContain('el-tag')
    expect(wrapper.text()).toContain('未在钉钉中找到所属年级')
    wrapper.unmount()
  })

  it('成功摘要展示扫描数，无预览不渲染，失败时原样展示权限指引', async () => {
    const empty = mountPreview(null)
    expect(empty.find('[data-testid="home-school-confirm"]').exists()).toBe(false)
    empty.unmount()

    const wrapper = mountPreview(makePreview())
    await flushPromises()
    // 顶部汇总必须来自 grades 渲染数据（2 个分组 / 4 个班级），而不是扫描计数 99。
    expect(wrapper.text()).toContain('2 个年级分组')
    expect(wrapper.text()).toContain('4 个班级')
    expect(wrapper.text()).not.toContain('99')
    wrapper.unmount()

    const failure = mountPreview(
      makePreview({
        success: false,
        message: '钉钉家校通讯录权限未开通，请在钉钉开放平台为当前应用勾选「家校通讯录」读取权限后重试',
        grades: [],
      }),
    )
    await flushPromises()
    expect(failure.get('.el-alert').text()).toContain('钉钉家校通讯录权限未开通')
    expect(failure.find('[data-testid="home-school-confirm"]').exists()).toBe(false)
    failure.unmount()
  })
})
