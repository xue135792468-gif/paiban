import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { describe, expect, it } from 'vitest'
import PlaceholderResolutionPanel from './PlaceholderResolutionPanel.vue'
import type { SuspectedPlaceholder, TeacherResolution } from './importApi'

const samplePlaceholders: SuspectedPlaceholder[] = [
  {
    rawName: '信息技术',
    courses: ['信息科技'],
    classCount: 3,
    reason: '与课程「信息科技」高度重合',
    resolved: false,
    resolutionAction: null,
    resolvedTeacherId: null,
    resolvedTeacherName: null,
  },
]

const sampleTeachers = [
  { id: 10, name: '张真实', subject: '信息科技', placeholder: false },
  { id: 11, name: '李真实', subject: '数学', placeholder: false },
  { id: 99, name: '旧占位', subject: '信息科技', placeholder: true },
]

describe('PlaceholderResolutionPanel', () => {
  it('renders warning details and supports REPLACE_EXISTING, REPLACE_NEW, and KEEP_AS_PLACEHOLDER', async () => {
    let modelValue: Record<string, TeacherResolution> = {}
    const wrapper = mount(PlaceholderResolutionPanel, {
      global: { plugins: [ElementPlus] },
      props: {
        placeholders: samplePlaceholders,
        teachers: sampleTeachers,
        modelValue,
        'onUpdate:modelValue': (next: Record<string, TeacherResolution>) => {
          modelValue = next
          void wrapper.setProps({ modelValue: next })
        },
      },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('信息技术')
    expect(wrapper.text()).toContain('信息科技')
    expect(wrapper.text()).toContain('3 个班级')
    expect(wrapper.text()).toContain('与课程「信息科技」高度重合')
    expect(wrapper.text()).toContain('待处理')

    // Path 1a: replace with existing non-placeholder teacher (placeholder teachers must be excluded)
    const select = wrapper.findComponent({ name: 'ElSelect' })
    const options = wrapper.findAllComponents({ name: 'ElOption' }).map((opt) => opt.props('label'))
    expect(options).toEqual(['张真实', '李真实'])
    select.vm.$emit('update:modelValue', 10)
    await flushPromises()
    expect(modelValue['信息技术']).toEqual({ action: 'REPLACE_EXISTING', teacherId: 10 })

    // Path 1b: replace with new teacher name
    const newRadio = wrapper.get('input[type="radio"][value="REPLACE_NEW"]')
    await newRadio.setValue(true)
    await flushPromises()
    const input = wrapper.get('input[placeholder="输入新真实教师姓名"]')
    await input.setValue('   ')
    await flushPromises()
    expect(modelValue['信息技术']).toBeUndefined()
    expect(wrapper.text()).toContain('请输入新真实教师姓名')

    await input.setValue(' 王信息 ')
    await flushPromises()
    expect(modelValue['信息技术']).toEqual({ action: 'REPLACE_NEW', teacherName: '王信息' })

    // Path 2: keep as placeholder
    const keepRadio = wrapper.get('input[type="radio"][value="KEEP_AS_PLACEHOLDER"]')
    await keepRadio.setValue(true)
    await flushPromises()
    expect(modelValue['信息技术']).toEqual({ action: 'KEEP_AS_PLACEHOLDER' })

    wrapper.unmount()
  })
})
