<template>
  <el-card shadow="never" data-testid="pipeline-layout-card">
    <template #header><span class="card-title">排课流程展示样式</span></template>
    <el-form label-width="110px" class="form">
      <el-form-item label="首页展示模式">
        <el-radio-group v-model="selectedLayout">
          <el-radio value="flowchart" data-testid="pipeline-layout-flowchart">
            节点连线流程图（默认）
          </el-radio>
          <el-radio value="stepper" data-testid="pipeline-layout-stepper">
            横向流水线步进
          </el-radio>
        </el-radio-group>
        <div class="hint">决定管理员进入首页「排课流程」时默认呈现的流程视图。</div>
      </el-form-item>
      <el-button
        type="primary"
        :loading="saving"
        data-testid="pipeline-layout-save"
        @click="saveLayout"
      >
        保存展示样式
      </el-button>
    </el-form>
  </el-card>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { usePipelineStore, type PipelineLayout } from '@/stores/pipeline'
import { useSettingsSection } from './useSettingsSection'

const form = defineModel<Record<string, string>>({ required: true })
const pipelineStore = usePipelineStore()
const { saving, save } = useSettingsSection(form, ['ui.pipeline.layout'])

const selectedLayout = computed<PipelineLayout>({
  get: () => (form.value['ui.pipeline.layout'] === 'stepper' ? 'stepper' : 'flowchart'),
  set: (value) => {
    form.value['ui.pipeline.layout'] = value
  },
})

async function saveLayout() {
  if (!form.value['ui.pipeline.layout']) {
    form.value['ui.pipeline.layout'] = selectedLayout.value
  }
  const ok = await save('排课流程展示样式已保存')
  if (ok) {
    pipelineStore.setLayout(selectedLayout.value)
  }
}
</script>

<style scoped>
.card-title {
  font-weight: 600;
}
.form {
  max-width: 720px;
}
.hint {
  color: var(--paiban-muted);
  font-size: 12px;
  margin-top: 6px;
}
</style>
