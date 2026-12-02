import { useRoute, useRouter } from 'vue-router'
import { canManageDrafts } from '@/constants/permissions'
import { workbenchLandingPath } from '@/layouts/navigation'
import { useAuthStore } from '@/stores/auth'

/**
 * Landing rules shared by every way into the app (password and DingTalk login):
 * honour an explicit redirect target; otherwise send own-timetable teachers to
 * their timetable and admins to `/` (SchedulingPipeline).
 */
export function useLoginLanding() {
  const route = useRoute()
  const router = useRouter()
  const auth = useAuthStore()

  async function landAfterLogin(fallback = '/', isCurrent: () => boolean = () => true) {
    const redirect = (route.query.redirect as string) || fallback
    if (redirect === '/') {
      // UserStory19：老师默认看到自己的课表。判据与导航/课表页同一套能力（不看 role 字符串）：
      // 已关联教师档案、能看本人课表、且不是排课/编辑管理者。
      const isOwnTimetableTeacher =
        auth.user?.teacherId != null &&
        auth.hasPermission('timetable:view:own') &&
        !canManageDrafts((permission) => auth.hasPermission(permission))
      if (isOwnTimetableTeacher) {
        if (!isCurrent()) return
        router.replace(workbenchLandingPath((permission) => auth.hasPermission(permission)))
        return
      }
    }
    if (!isCurrent()) return
    router.replace(redirect)
  }

  return { landAfterLogin }
}
