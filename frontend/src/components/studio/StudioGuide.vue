<template>
  <aside class="studio-guide">
    <header class="sg-head">
      <span class="sg-step">第 {{ index + 1 }} / {{ total }} 步</span>
      <div class="sg-modes" role="tablist" aria-label="模式">
        <button type="button" class="sg-mode" :class="{ on: mode === 'studio' }" @click="$emit('mode', 'studio')">工作流模式</button>
        <button type="button" class="sg-mode" :class="{ on: mode === 'canvas' }" @click="$emit('mode', 'canvas')">画布模式</button>
      </div>
    </header>

    <h3 class="sg-title">{{ title }}</h3>
    <p class="sg-hint">{{ hint }}</p>
    <p v-if="done" class="sg-ok">这一步已完成，可以继续往下走。</p>

    <!-- 步骤自己的操作区（例如第 1 步的剧本输入与模型选择） -->
    <slot />

    <button type="button" class="sg-primary" @click="$emit('primary')">{{ primary }}</button>

    <div class="sg-nav">
      <button type="button" :disabled="index === 0" @click="$emit('prev')">上一步</button>
      <button
        type="button"
        :disabled="index === total - 1 || (!done && !skippable)"
        :title="!done && !skippable ? '这一步是流程输入，做完才能往下走' : ''"
        @click="$emit('skip')"
      >
        {{ done ? '下一步' : '跳过这步' }}
      </button>
    </div>

    <p class="sg-foot">画布照常可用：拖节点、连线、单独生成都在。</p>
  </aside>
</template>

<script setup lang="ts">
defineProps<{
  index: number
  total: number
  title: string
  hint: string
  primary: string
  done: boolean
  /** 当前步能否跳过（第 1–4 步不能） */
  skippable: boolean
  mode: 'studio' | 'canvas'
}>()

defineEmits<{
  (e: 'primary'): void
  (e: 'prev'): void
  (e: 'skip'): void
  (e: 'mode', mode: 'studio' | 'canvas'): void
}>()
</script>

<style scoped>
.studio-guide {
  position: absolute;
  /* 从顶栏胶囊下方开始：右上角那排按钮保持原来的位置，不被工作台挤走 */
  top: 56px;
  right: 0;
  bottom: 26px;
  z-index: 18;
  display: flex;
  flex-direction: column;
  gap: 10px;
  width: 320px;
  padding: 14px;
  /* 右栏和画布必须一眼分开：亮一档的实色底 + 更亮的左边线 */
  border-left: 1px solid var(--cv-node-border-hover);
  background: var(--cv-popover-solid);
  overflow-y: auto;
}

.sg-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.sg-step {
  color: var(--cv-faint);
  font-size: 11.5px;
}

.sg-modes {
  display: flex;
  gap: 2px;
  padding: 2px;
  border: 1px solid var(--cv-node-border);
  border-radius: 8px;
  background: var(--cv-surface);
}

.sg-mode {
  padding: 3px 8px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--cv-muted);
  font-size: 11px;
  white-space: nowrap;
  cursor: pointer;
}

.sg-mode:hover {
  color: var(--cv-text);
}

.sg-mode.on {
  background: var(--cv-surface-3);
  color: var(--cv-text);
  box-shadow: inset 0 0 0 1px var(--cv-node-border-hover);
}

.sg-title {
  margin: 0;
  color: var(--cv-text);
  font-size: 16px;
  font-weight: 600;
}

.sg-hint {
  margin: 0;
  color: var(--cv-muted);
  font-size: 12.5px;
  line-height: 1.65;
}

.sg-ok {
  margin: 0;
  color: #3ddc97;
  font-size: 12px;
}

.sg-primary {
  padding: 10px 12px;
  border: 0;
  border-radius: 10px;
  background: var(--cv-primary);
  color: var(--cv-primary-text);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
}

.sg-primary:hover {
  opacity: 0.9;
}

.sg-nav {
  display: flex;
  gap: 8px;
}

.sg-nav button {
  flex: 1;
  padding: 7px 8px;
  border: 1px solid var(--cv-node-border);
  border-radius: 9px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font-size: 12px;
  cursor: pointer;
}

.sg-nav button:disabled {
  opacity: 0.4;
  cursor: default;
}

.sg-foot {
  margin: auto 0 0;
  color: var(--cv-faint);
  font-size: 11.5px;
  line-height: 1.6;
}

@media (max-width: 1180px) {
  .studio-guide {
    width: 260px;
  }
}
</style>
