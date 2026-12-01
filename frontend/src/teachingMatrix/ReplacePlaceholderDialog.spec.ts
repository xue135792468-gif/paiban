import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { describe, expect, it, vi } from 'vitest'
import ReplacePlaceholderDialog from './ReplacePlaceholderDialog.vue'

const http = vi.hoisted(() => ({ post: vi.fn() }))
vi.mock('@/api/http', () => ({ http }))

describe('ReplacePlaceholderDialog', () => {
  it('submits replace-placeholder request for current grade or whole semester', async () => {
    http.post.mockResolvedValueOnce({
      data: {
        updatedCount: 3,
        placeholderTeacherId: 9,
        placeholderTeacherName: '信息技术',
        targetTeacherId: 12,
        targetTeacherName: '王信息',
      },
    })

    const dialog = mount(ReplacePlaceholderDialog, {
      global: { plugins: [ElementPlus] },
      props: {
        semesterId: 1,
        gradeId: 2,
        gradeName: '八年级',
        placeholderTeachers: [{ id: 9, name: '信息技术', placeholder: true }],
        realTeachers: [
          { id: 12, name: '王信息', placeholder: false },
          { id: 13, name: '赵老师', placeholder: false },
        ],
      },
    })
    await flushPromises()

    const selects = dialog.findAllComponents({ name: 'ElSelect' })
    expect(selects).toHaveLength(2)
    selects[1].vm.$emit('update:modelValue', 12)
    await flushPromises()

    // Switch scope to whole semester and submit
    await dialog.get('input[type="radio"][value="semester"]').setValue(true)
    await flushPromises()

    const submitBtn = dialog.findAll('button').find((b) => b.text() === '确认替换')
    expect(submitBtn).toBeDefined()
    await submitBtn!.trigger('click')
    await flushPromises()

    expect(http.post).toHaveBeenCalledWith('/teaching-matrix/replace-placeholder', {
      semesterId: 1,
      gradeId: undefined,
      placeholderTeacherId: 9,
      targetTeacherId: 12,
    })
    expect(dialog.emitted('replaced')).toHaveLength(1)
    dialog.unmount()
  })
})
