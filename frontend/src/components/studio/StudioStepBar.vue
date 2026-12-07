<template>
  <nav class="studio-steps" aria-label="工作台步骤">
    <button
      v-for="(step, index) in steps"
      :key="step.id"
      type="button"
      class="ss-item"
      :class="{ done: done[index], current: index === current }"
      :title="step.hint"
      @click="$emit('jump', index)"
    >
      <span class="ss-dot">
        <svg v-if="done[index]" viewBox="0 0 16 16" width="11" height="11" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
          <path d="M3 8.5 6.5 12 13 4.5" />
        </svg>
        <template v-else>{{ index + 1 }}</template>
      </span>
      <span class="ss-name">{{ step.title }}</span>
    </button>
  </nav>
</template>

<script setup lang="ts">
import type { StudioStep } from './steps'

defineProps<{
  steps: StudioStep[]
  done: boolean[]
  current: number
}>()

defineEmits<{ (e: 'jump', index: number): void }>()
</script>

<style scoped>
.studio-steps {
  position: absolute;
  top: 60px;
  right: 332px;
  left: 12px;
  z-index: 18;
  display: flex;
  gap: 4px;
  width: auto;
  max-width: none;
  padding: 4px;
  overflow-x: auto;
  /* 必须和画布拉开：实色底 + 亮一档边框，不能靠半透明浮在画布上 */
  border: 1px solid var(--cv-node-border-hover);
  border-radius: 12px;
  background: var(--cv-popover-solid);
  box-shadow: 0 10px 28px rgba(0, 0, 0, 0.5);
}

.ss-item {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 9px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--cv-muted);
  font-size: 12px;
  white-space: nowrap;
  cursor: pointer;
}

.ss-item:hover {
  background: var(--cv-surface-2);
  color: var(--cv-text);
}

.ss-item.current {
  background: var(--cv-surface-3);
  box-shadow: inset 0 0 0 1px var(--cv-accent-line);
  color: var(--cv-text);
}

.ss-dot {
  display: grid;
  width: 18px;
  height: 18px;
  place-items: center;
  border: 1px solid var(--cv-node-border);
  border-radius: 50%;
  font-size: 10px;
}

.ss-item.done .ss-dot {
  border-color: #3ddc97;
  background: rgba(61, 220, 151, 0.16);
  color: #3ddc97;
}

.ss-item.current .ss-dot {
  border-color: var(--cv-accent-line);
  color: var(--cv-accent);
}

@media (max-width: 1180px) {
  .studio-steps {
    right: 272px;
  }
}
</style>
