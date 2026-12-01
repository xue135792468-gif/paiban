<template>
  <div class="teacher-home" data-testid="teacher-home">
    <el-card shadow="never" class="welcome-card">
      <div class="welcome-row">
        <div>
          <h1>{{ greeting }}，{{ auth.displayName || '老师' }}</h1>
          <p class="subtitle">{{ today }} · {{ roleLabel || '任课教师' }}</p>
        </div>
        <el-tag :key="'teacher-scope'" type="info" effect="plain" disable-transitions>个人教学工作台</el-tag>
      </div>
    </el-card>

    <div class="action-grid">
      <button
        type="button"
        class="action-card"
        data-testid="teacher-action-timetable"
        @click="router.push('/workbench/timetable')"
      >
        <div class="action-icon is-blue">
          <el-icon><Calendar /></el-icon>
        </div>
        <div class="action-body">
          <div class="action-title">课表查看</div>
          <div class="action-desc">查看个人、班级或全校已发布课表及调代标记</div>
        </div>
      </button>

      <button
        v-if="canSubmitSubstitution"
        type="button"
        class="action-card"
        data-testid="teacher-action-substitution"
        @click="router.push('/substitution/requests')"
      >
        <div class="action-icon is-indigo">
          <el-icon><ChatDotRound /></el-icon>
        </div>
        <div class="action-body">
          <div class="action-title">我的调代</div>
          <div class="action-desc">提交代课申请并查看教务审批进度</div>
        </div>
      </button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { Calendar, ChatDotRound } from '@element-plus/icons-vue'
import { primaryRoleLabel } from '@/constants/roles'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const router = useRouter()

const canSubmitSubstitution = computed(() => auth.hasPermission('substitution:submit'))
const roleLabel = computed(() => primaryRoleLabel(auth.roles))

const greeting = computed(() => {
  const hour = new Date().getHours()
  if (hour < 6) return '夜深了'
  if (hour < 12) return '早上好'
  if (hour < 18) return '下午好'
  return '晚上好'
})

const today = computed(() =>
  new Date().toLocaleDateString('zh-CN', { year: 'numeric', month: 'long', day: 'numeric', weekday: 'long' }),
)
</script>

<style scoped>
.teacher-home {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.welcome-card {
  border: 1px solid #e7eaf3;
  border-radius: 12px;
}
.welcome-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
}
h1 {
  margin: 0 0 6px;
  font-size: 22px;
  color: var(--paiban-ink);
}
.subtitle {
  margin: 0;
  color: var(--paiban-muted);
  font-size: 13px;
}
.action-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(260px, 1fr));
  gap: 14px;
}
.action-card {
  display: flex;
  align-items: flex-start;
  gap: 14px;
  padding: 20px;
  background: #ffffff;
  border: 1px solid #e7eaf3;
  border-radius: 12px;
  text-align: left;
  cursor: pointer;
  transition: border-color 0.15s ease, box-shadow 0.15s ease, transform 0.15s ease;
}
.action-card:hover {
  border-color: #c7d2fe;
  box-shadow: 0 6px 18px rgba(79, 110, 247, 0.08);
  transform: translateY(-1px);
}
.action-icon {
  width: 42px;
  height: 42px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  font-size: 20px;
  flex-shrink: 0;
}
.action-icon.is-blue {
  background: #eff6ff;
  color: #2563eb;
}
.action-icon.is-indigo {
  background: #eef2ff;
  color: #4f46e5;
}
.action-body {
  min-width: 0;
}
.action-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--paiban-ink);
}
.action-desc {
  margin-top: 4px;
  font-size: 13px;
  line-height: 1.5;
  color: var(--paiban-muted);
}
</style>
