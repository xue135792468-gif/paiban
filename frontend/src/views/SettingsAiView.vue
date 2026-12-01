<template>
  <div class="settings-ai-page">
    <AiSettingsCard v-model="form" />
    <AiProvidersView />
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { http } from '@/api/http'
import AiSettingsCard from '@/components/settings/AiSettingsCard.vue'
import AiProvidersView from '@/views/AiProvidersView.vue'

const form = ref<Record<string, string>>({})

onMounted(async () => {
  const { data } = await http.get<Record<string, string>>('/settings')
  Object.keys(data).forEach((key) => {
    form.value[key] = data[key]
  })
})
</script>

<style scoped>
.settings-ai-page {
  display: flex;
  flex-direction: column;
  gap: 20px;
}
</style>
