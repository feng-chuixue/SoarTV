<template>
  <div class="zoom">
    <button type="button" title="缩小" @click="$emit('zoom-out')">
      <el-icon :size="12"><Minus /></el-icon>
    </button>
    <button type="button" class="value" title="恢复 100%" @click="$emit('reset')">{{ Math.round(zoom * 100) }}%</button>
    <button type="button" title="放大" @click="$emit('zoom-in')">
      <el-icon :size="12"><Plus /></el-icon>
    </button>
    <span class="sep" />
    <button type="button" title="适应画布" @click="$emit('fit')">
      <el-icon :size="12"><FullScreen /></el-icon>
    </button>
  </div>
</template>

<script setup lang="ts">
import { FullScreen, Minus, Plus } from '@element-plus/icons-vue'

defineProps<{ zoom: number }>()
defineEmits<{
  (e: 'zoom-in'): void
  (e: 'zoom-out'): void
  (e: 'reset'): void
  (e: 'fit'): void
}>()
</script>

<style scoped>
.zoom {
  display: inline-flex;
  align-items: center;
  gap: 1px;
  height: 30px;
  padding: 0 3px;
  border: 1px solid var(--cv-node-border);
  border-radius: 9px;
  background: var(--cv-dock);
  box-shadow: 0 6px 18px rgba(0, 0, 0, 0.28);
  backdrop-filter: blur(14px);
}

button {
  display: grid;
  min-width: 24px;
  height: 24px;
  place-items: center;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--cv-muted);
  cursor: pointer;
}

button:hover {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.value {
  min-width: 44px;
  color: var(--cv-text);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
}

.sep {
  width: 1px;
  height: 14px;
  margin: 0 2px;
  background: var(--cv-divider);
}
</style>
