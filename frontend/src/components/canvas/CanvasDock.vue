<template>
  <div class="dock" :class="{ 'has-selection': selectedCount > 0 }">
    <button type="button" class="primary" :class="{ active: addOpen }" title="添加节点" @click="$emit('toggle-add', $event)">
      <el-icon :size="15"><Plus /></el-icon>
      <span>添加节点</span>
    </button>

    <div class="group">
      <div class="tool-wrap">
        <button
          type="button"
          class="tool"
          :class="{ active: toolOpen }"
          title="切换工具"
          @click="toggleToolFlyout"
        >
          <span class="tool-icon">
            <el-icon v-if="toolMode === 'box-select'" :size="15"><Pointer /></el-icon>
            <svg v-else viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M18 11V6a2 2 0 0 0-4 0v5" />
              <path d="M14 10V4a2 2 0 0 0-4 0v2" />
              <path d="M10 10.5V6a2 2 0 0 0-4 0v8" />
              <path d="M18 8a2 2 0 1 1 4 0v6a8 8 0 0 1-8 8h-2c-2.8 0-4.5-.86-5.99-2.34l-3.6-3.6a2 2 0 0 1 2.83-2.82L7 15" />
            </svg>
          </span>
        </button>
        <!-- 工具弹出菜单（对齐 libTV）：只有移动 / 抓手工具两种 -->
        <transition name="tool-fly">
          <div v-if="toolOpen" class="tool-flyout">
            <button
              type="button"
              class="fly-item"
              :class="{ active: toolMode === 'box-select' }"
              @click="pickTool('box-select')"
            >
              <el-icon :size="16"><Pointer /></el-icon>
              <span>移动</span>
              <kbd>V</kbd>
            </button>
            <button
              type="button"
              class="fly-item"
              :class="{ active: toolMode === 'move' }"
              @click="pickTool('move')"
            >
              <svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <path d="M18 11V6a2 2 0 0 0-4 0v5" />
                <path d="M14 10V4a2 2 0 0 0-4 0v2" />
                <path d="M10 10.5V6a2 2 0 0 0-4 0v8" />
                <path d="M18 8a2 2 0 1 1 4 0v6a8 8 0 0 1-8 8h-2c-2.8 0-4.5-.86-5.99-2.34l-3.6-3.6a2 2 0 0 1 2.83-2.82L7 15" />
              </svg>
              <span>抓手工具</span>
              <kbd>H</kbd>
            </button>
          </div>
        </transition>
      </div>
      <button type="button" class="tool" :disabled="!canUndo" title="撤销（⌘Z）" @click="$emit('undo')">
        <el-icon :size="15"><RefreshLeft /></el-icon>
      </button>
      <button type="button" class="tool" :disabled="!canRedo" title="重做（⇧⌘Z）" @click="$emit('redo')">
        <el-icon :size="15"><RefreshRight /></el-icon>
      </button>
    </div>

    <span class="sep" />

    <div class="group">
      <button type="button" class="tool" title="素材库" @click="$emit('assets')">
        <el-icon :size="15"><FolderOpened /></el-icon>
      </button>
      <button type="button" class="tool" :class="{ active: appearanceOpen }" title="画布外观" @click="$emit('toggle-appearance', $event)">
        <el-icon :size="15"><Brush /></el-icon>
      </button>
      <button type="button" class="tool" title="画布快捷键" @click="$emit('shortcuts')">
        <el-icon :size="15"><QuestionFilled /></el-icon>
      </button>
    </div>

    <span class="sep" />

    <div class="group">
      <button type="button" class="tool" title="适应画布（⌘0）" @click="$emit('fit')">
        <el-icon :size="15"><FullScreen /></el-icon>
      </button>
      <button
        type="button"
        class="tool"
        :class="{ active: minimapVisible }"
        :title="minimapVisible ? '隐藏小地图' : '显示小地图'"
        @click="$emit('toggle-minimap')"
      >
        <el-icon :size="15"><Grid /></el-icon>
      </button>
    </div>

    <template v-if="selectedCount > 0">
      <span class="sep" />
      <div class="group">
        <span class="count">{{ selectedCount }} 个选中</span>
        <button type="button" class="tool" title="复制选中（⌘D）" @click="$emit('duplicate-selection')">
          <el-icon :size="15"><CopyDocument /></el-icon>
        </button>
        <button type="button" class="tool danger" title="删除选中（Delete）" @click="$emit('delete-selection')">
          <el-icon :size="15"><Delete /></el-icon>
        </button>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import {
  Brush,
  Clock,
  CopyDocument,
  Delete,
  FolderOpened,
  FullScreen,
  Grid,
  Plus,
  Pointer,
  QuestionFilled,
  RefreshLeft,
  RefreshRight
} from '@element-plus/icons-vue'
import type { CanvasToolMode } from './toolMode'

defineProps<{
  toolMode: CanvasToolMode
  canUndo: boolean
  canRedo: boolean
  addOpen: boolean
  appearanceOpen: boolean
  minimapVisible: boolean
  selectedCount: number
}>()

const emit = defineEmits<{
  (e: 'toggle-add', event: MouseEvent): void
  (e: 'set-tool', mode: CanvasToolMode): void
  (e: 'toggle-appearance', event: MouseEvent): void
  (e: 'undo'): void
  (e: 'redo'): void
  (e: 'assets'): void
  (e: 'shortcuts'): void
  (e: 'fit'): void
  (e: 'toggle-minimap'): void
  (e: 'duplicate-selection'): void
  (e: 'delete-selection'): void
}>()

/* ---------- 工具弹出菜单 ---------- */
const toolOpen = ref(false)

function toggleToolFlyout() {
  toolOpen.value = !toolOpen.value
}

function pickTool(mode: CanvasToolMode) {
  toolOpen.value = false
  emit('set-tool', mode)
}

function onDocClick(event: MouseEvent) {
  if (toolOpen.value && !(event.target as HTMLElement | null)?.closest('.tool-wrap')) {
    toolOpen.value = false
  }
}

function onKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape') {
    toolOpen.value = false
  }
}

onMounted(() => {
  document.addEventListener('click', onDocClick)
  document.addEventListener('keydown', onKeydown)
})

onBeforeUnmount(() => {
  document.removeEventListener('click', onDocClick)
  document.removeEventListener('keydown', onKeydown)
})
</script>

<style scoped>
.dock {
  display: flex;
  align-items: center;
  gap: 4px;
  height: 44px;
  padding: 0 6px;
  border: 1px solid var(--cv-node-border);
  border-radius: 14px;
  background: var(--cv-dock);
  box-shadow: 0 12px 32px rgba(0, 0, 0, 0.4);
  backdrop-filter: blur(18px);
}

.primary {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 32px;
  padding: 0 11px;
  border: 1px solid transparent;
  border-radius: 9px;
  background: var(--cv-primary);
  color: var(--cv-primary-text);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}

.primary:hover {
  filter: brightness(1.08);
}

.primary.active {
  box-shadow: 0 0 0 2px var(--cv-accent-line);
}

.group {
  display: flex;
  align-items: center;
  gap: 2px;
}

.tool {
  display: grid;
  width: 30px;
  height: 30px;
  place-items: center;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--cv-muted);
  cursor: pointer;
}

/* ---------- 工具弹出菜单（对齐 libTV） ---------- */
.tool-wrap {
  position: relative;
}

.tool-icon {
  display: grid;
  place-items: center;
}

.tool-flyout {
  position: absolute;
  bottom: calc(100% + 14px);
  left: 50%;
  transform: translateX(-50%);
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 172px;
  padding: 6px;
  border: 1px solid var(--cv-node-border);
  border-radius: 14px;
  background: var(--cv-dock);
  box-shadow: 0 14px 36px rgba(0, 0, 0, 0.45);
  backdrop-filter: blur(18px);
  z-index: 60;
}

/* 底部小箭头 */
.tool-flyout::after {
  content: '';
  position: absolute;
  top: 100%;
  left: 50%;
  margin-left: -5px;
  border: 5px solid transparent;
  border-top-color: var(--cv-dock);
}

.fly-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 12px;
  border: 0;
  border-radius: 10px;
  background: transparent;
  color: var(--cv-text);
  font-size: 13px;
  cursor: pointer;
  white-space: nowrap;
}

.fly-item svg,
.fly-item .el-icon {
  color: var(--cv-muted);
  flex: none;
}

.fly-item span {
  flex: 1;
  text-align: left;
}

.fly-item kbd {
  font-family: inherit;
  font-size: 11px;
  color: var(--cv-muted);
}

.fly-item:hover,
.fly-item.active {
  background: var(--cv-surface-3);
}

.fly-item:hover svg,
.fly-item.active svg,
.fly-item:hover .el-icon,
.fly-item.active .el-icon {
  color: var(--cv-text);
}

.tool-fly-enter-active,
.tool-fly-leave-active {
  transition: opacity 0.14s ease, transform 0.14s ease;
}

.tool-fly-enter-from,
.tool-fly-leave-to {
  opacity: 0;
  transform: translateX(-50%) translateY(4px);
}

.tool:hover:not(:disabled) {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.tool.active {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.tool:disabled {
  opacity: 0.32;
  cursor: not-allowed;
}

.tool.danger:hover {
  background: rgba(248, 113, 113, 0.16);
  color: #ff9b9b;
}

.sep {
  width: 1px;
  height: 20px;
  margin: 0 3px;
  background: var(--cv-divider);
}

.count {
  padding: 0 4px;
  color: var(--cv-muted);
  font-size: 11px;
  white-space: nowrap;
}
</style>
