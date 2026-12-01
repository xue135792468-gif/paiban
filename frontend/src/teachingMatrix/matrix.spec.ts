import { expect, it } from 'vitest'
import { buildTeachingMatrix, extractPlaceholderTeachers } from './matrix'

it('indexes assignments by class and course and keeps classes in numeric order', () => {
  const classes = [
    { id: 1, gradeId: 8, name: '八（10）班', studentCount: 41, headTeacherName: '陈老师' },
    { id: 2, gradeId: 8, name: '八（2）班', studentCount: 42, headTeacherName: null },
    { id: 3, gradeId: 9, name: '九（1）班', studentCount: 40, headTeacherName: null },
  ]
  const courses = [
    { id: 6, name: '语文', weeklyHours: 5, active: true },
    { id: 7, name: '数学', weeklyHours: null, active: true },
  ]
  const assignment = { id: 1, classId: 2, courseId: 6, teacherId: 2, teacherName: '张老师', weeklyLessons: 4, active: true }
  const matrix = buildTeachingMatrix(8, classes, courses, [assignment])
  expect(matrix.rows.map((row) => row.name)).toEqual(['八（2）班', '八（10）班'])
  expect(matrix.rows[0].cells.map((cell) => cell.assignment)).toEqual([assignment, undefined])
  expect(matrix.rows[1].cells.map((cell) => cell.assignment)).toEqual([undefined, undefined])
})

it('extracts unique placeholder teachers assigned in the current grade matrix', () => {
  const classes = [{ id: 2, gradeId: 8, name: '八（2）班', studentCount: 42, headTeacherName: null }]
  const courses = [
    { id: 6, name: '语文', weeklyHours: 5, active: true },
    { id: 7, name: '信息科技', weeklyHours: 2, active: true },
  ]
  const assignments = [
    { id: 1, classId: 2, courseId: 6, teacherId: 2, teacherName: '张老师', weeklyLessons: 5, active: true },
    { id: 2, classId: 2, courseId: 7, teacherId: 9, teacherName: '信息技术', weeklyLessons: 2, active: true },
  ]
  const teachers = [
    { id: 2, name: '张老师', placeholder: false },
    { id: 9, name: '信息技术', placeholder: true },
    { id: 10, name: '未使用的占位', placeholder: true },
  ]
  const matrix = buildTeachingMatrix(8, classes, courses, assignments)
  expect(extractPlaceholderTeachers(matrix.rows, teachers)).toEqual([
    { id: 9, name: '信息技术', placeholder: true },
  ])
})
