<template>
  <SchedulingPipelineView v-if="isPipelineManager" />
  <TeacherHomeView v-else />
</template>

<script setup lang="ts">
import { computed } from 'vue'
import TeacherHomeView from '@/components/home/TeacherHomeView.vue'
import SchedulingPipelineView from '@/components/pipeline/SchedulingPipelineView.vue'
import { canAccessSchedulingPipeline } from '@/constants/permissions'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()

const isPipelineManager = computed(() =>
  canAccessSchedulingPipeline((permission) => auth.hasPermission(permission)),
)
</script>
