<template>
  <div
    class="upscale-panel"
    :style="{ left: `${left}px`, top: `${top}px`, width: `${width}px` }"
    @pointerdown.stop
    @wheel.stop
  >
    <div class="ub-head">
      <span class="ub-title">
        <el-icon :size="13"><MagicStick /></el-icon>
        超分
      </span>
      <span class="ub-hint">选模型与目标清晰度后开始，不需要提示词</span>
      <button type="button" class="ub-close" title="关闭" @click="$emit('close')">×</button>
    </div>
    <div class="ub-row">
      <label class="ub-field">
        <span>模型</span>
        <select v-model="data.modelKey" @change="actions.commit()">
          <option v-if="!models.length" value="">先配置超分模型</option>
          <option v-for="item in models" :key="item.id" :value="item.modelKey">
            {{ item.displayName || item.modelKey }}
          </option>
        </select>
      </label>
      <label class="ub-field">
        <span>清晰度</span>
        <select v-model="data.quality" @change="actions.commit()">
          <option value="720P">720P</option>
          <option value="1080P">1080P</option>
          <option value="2K">2K</option>
          <option value="4K">4K</option>
        </select>
      </label>
      <button type="button" class="ub-run" :disabled="running" @click="actions.startUpscale(nodeId)">
        {{ running ? '超分中…' : '开始超分' }}
      </button>
    </div>
    <p v-if="data.error" class="ub-error">{{ data.error }}</p>
  </div>
</template>

<script setup lang="ts">
import { computed, inject } from 'vue'
import { MagicStick } from '@element-plus/icons-vue'
import { CANVAS_ACTIONS, type CanvasNodeData } from './actions'

const props = defineProps<{
  nodeId: string
  data: CanvasNodeData
  left: number
  top: number
  width: number
}>()

const emit = defineEmits<{ (e: 'close'): void }>()
const actions = inject(CANVAS_ACTIONS)!
const models = computed(() => actions.upscaleModels?.() ?? [])
const running = computed(() => props.data.status === 'RUNNING')
</script>

<style scoped>
.upscale-panel {
  position: absolute;
  z-index: 240;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px 12px;
  border: 1px solid var(--cv-node-border);
  border-radius: 12px;
  background: var(--cv-tools, #1b1d22);
  box-shadow: 0 12px 30px rgba(0, 0, 0, 0.3);
  backdrop-filter: blur(12px);
}

.ub-head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.ub-title {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--cv-text);
  font-size: 12px;
  font-weight: 600;
}

.ub-hint {
  flex: 1;
  color: var(--cv-muted);
  font-size: 10.5px;
}

.ub-close {
  width: 18px;
  height: 18px;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: var(--cv-muted);
  cursor: pointer;
}

.ub-close:hover {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.ub-row {
  display: flex;
  align-items: center;
  gap: 10px;
}

.ub-field {
  display: flex;
  flex: 1;
  min-width: 0;
  align-items: center;
  gap: 6px;
  color: var(--cv-muted);
  font-size: 11px;
}

.ub-field select {
  flex: 1;
  min-width: 0;
  height: 28px;
  padding: 0 6px;
  border: 1px solid var(--cv-node-border);
  border-radius: 7px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font-size: 11.5px;
}

.ub-run {
  flex: 0 0 auto;
  height: 28px;
  padding: 0 12px;
  border: 0;
  border-radius: 7px;
  background: var(--node-accent, #ff9f45);
  color: #1a1208;
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
}

.ub-run:disabled {
  opacity: 0.6;
  cursor: default;
}

.ub-error {
  margin: 0;
  overflow: hidden;
  color: #ff9b9b;
  font-size: 10.5px;
  white-space: nowrap;
  text-overflow: ellipsis;
}
</style>
