import { describe, expect, it } from 'vitest'
import { isUserIncluded } from './integration'

describe('isUserIncluded', () => {
  const shared = { userId: 'dd-1', departments: ['全校教职工', '食堂'] }

  it('keeps a multi-department user when only one of their departments is excluded', () => {
    expect(isUserIncluded(shared, ['食堂'], [])).toBe(true)
  })

  it('excludes a user only when every department they belong to is excluded', () => {
    expect(isUserIncluded({ userId: 'dd-2', departments: ['食堂'] }, ['食堂'], [])).toBe(false)
    expect(isUserIncluded(shared, ['全校教职工', '食堂'], [])).toBe(false)
  })

  it('excludes an explicitly excluded user', () => {
    expect(isUserIncluded(shared, [], ['dd-1'])).toBe(false)
  })

  it('keeps a user when only one of their department refs is excluded by id', () => {
    const user = {
      userId: 'dd-3',
      departments: ['食堂', '保安'],
      departmentRefs: [
        { id: 11, name: '食堂' },
        { id: 12, name: '保安' },
      ],
    }
    expect(isUserIncluded(user, [], [], [11])).toBe(true)
  })

  it('excludes a user when every department ref is excluded by id', () => {
    const user = {
      userId: 'dd-3',
      departments: ['食堂', '保安'],
      departmentRefs: [
        { id: 11, name: '食堂' },
        { id: 12, name: '保安' },
      ],
    }
    expect(isUserIncluded(user, [], [], [11, 12])).toBe(false)
  })

  it('excludes a user when every department ref is excluded by name', () => {
    const user = {
      userId: 'dd-3',
      departments: ['食堂', '保安'],
      departmentRefs: [
        { id: 11, name: '食堂' },
        { id: 12, name: '保安' },
      ],
    }
    expect(isUserIncluded(user, ['食堂', '保安'], [], [])).toBe(false)
  })

  it('falls back to departmentIds when refs are absent: all excluded vs partially excluded', () => {
    const user = {
      userId: 'dd-4',
      departments: ['食堂', '保安'],
      departmentIds: [11, 12],
    }
    expect(isUserIncluded(user, [], [], [11, 12])).toBe(false)
    expect(isUserIncluded(user, [], [], [11])).toBe(true)
  })
})
