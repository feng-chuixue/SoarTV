<template>
  <div class="appearance">
    <header>画布外观</header>

    <section>
      <p class="label">主题</p>
      <div class="segmented">
        <button type="button" :class="{ on: state.theme === 'dark' }" @click="patch({ theme: 'dark' })">深色</button>
        <button type="button" :class="{ on: state.theme === 'light' }" @click="patch({ theme: 'light' })">浅色</button>
      </div>
    </section>

    <section>
      <p class="label">背景</p>
      <div class="segmented">
        <button type="button" :class="{ on: state.background === 'dots' }" @click="patch({ background: 'dots' })">点阵</button>
        <button type="button" :class="{ on: state.background === 'lines' }" @click="patch({ background: 'lines' })">网格</button>
        <button type="button" :class="{ on: state.background === 'blank' }" @click="patch({ background: 'blank' })">空白</button>
      </div>
    </section>

    <section>
      <p class="label">交互</p>
      <button type="button" class="row" @click="patch({ snapToGrid: !state.snapToGrid })">
        <span>吸附网格
          <em>拖动节点时对齐 16 像素网格</em>
        </span>
        <i class="switch" :class="{ on: state.snapToGrid }"><b /></i>
      </button>
      <button type="button" class="row" @click="patch({ showConnections: !state.showConnections })">
        <span>显示连线
          <em>隐藏后只看节点排布</em>
        </span>
        <i class="switch" :class="{ on: state.showConnections }"><b /></i>
      </button>
      <button type="button" class="row" @click="patch({ wheelZoom: !state.wheelZoom })">
        <span>滚轮直接缩放
          <em>{{ state.wheelZoom ? '滚轮即可缩放（旧习惯）' : '滚轮上下平移，⌘+滚轮缩放（推荐）' }}</em>
        </span>
        <i class="switch" :class="{ on: state.wheelZoom }"><b /></i>
      </button>
    </section>

    <footer>
      <button type="button" class="reset" @click="$emit('reset')">恢复默认</button>
    </footer>
  </div>
</template>

<script setup lang="ts">
import type { AppearanceState } from './appearance'

defineProps<{ state: AppearanceState }>()
const emit = defineEmits<{
  (e: 'change', patch: Partial<AppearanceState>): void
  (e: 'reset'): void
}>()

function patch(next: Partial<AppearanceState>) {
  emit('change', next)
}
</script>

<style scoped>
.appearance {
  width: 250px;
  padding: 10px 12px 12px;
  border: 1px solid var(--cv-node-border);
  border-radius: 14px;
  background: var(--cv-popover);
  box-shadow: 0 18px 44px rgba(0, 0, 0, 0.42);
  backdrop-filter: blur(18px);
  color: var(--cv-text);
}

header {
  padding-bottom: 8px;
  border-bottom: 1px solid var(--cv-divider);
  font-size: 12px;
  font-weight: 600;
}

section {
  padding-top: 10px;
}

.label {
  padding-bottom: 6px;
  color: var(--cv-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.segmented {
  display: flex;
  padding: 2px;
  border-radius: 8px;
  background: var(--cv-surface);
}

.segmented button {
  flex: 1;
  height: 26px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--cv-muted);
  font-size: 11.5px;
  cursor: pointer;
}

.segmented button.on {
  background: var(--cv-surface-3);
  color: var(--cv-text);
  font-weight: 600;
}

.row {
  display: flex;
  width: 100%;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 7px 0;
  border: 0;
  background: transparent;
  color: var(--cv-text);
  cursor: pointer;
  text-align: left;
}

.row span {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 11.5px;
}

.row em {
  color: var(--cv-faint);
  font-size: 10px;
  font-style: normal;
}

.switch {
  position: relative;
  flex: none;
  width: 30px;
  height: 17px;
  border-radius: 9px;
  background: var(--cv-surface-3);
  transition: background 0.15s ease;
}

.switch b {
  position: absolute;
  top: 2px;
  left: 2px;
  width: 13px;
  height: 13px;
  border-radius: 50%;
  background: var(--cv-muted);
  transition: transform 0.15s ease, background 0.15s ease;
}

.switch.on {
  background: var(--cv-accent-soft);
}

.switch.on b {
  background: var(--cv-accent);
  transform: translateX(13px);
}

footer {
  padding-top: 10px;
}

.reset {
  width: 100%;
  height: 28px;
  border: 1px solid var(--cv-node-border);
  border-radius: 7px;
  background: transparent;
  color: var(--cv-muted);
  font-size: 11.5px;
  cursor: pointer;
}

.reset:hover {
  color: var(--cv-text);
}
</style>
