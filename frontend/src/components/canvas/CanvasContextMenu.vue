<template>
  <div
    ref="root"
    class="context-menu"
    :style="{ left: `${pos.x}px`, top: `${pos.y}px`, zIndex }"
    @click.stop
    @contextmenu.prevent
  >
    <template v-for="item in items" :key="item.id ?? item.label ?? item.section">
      <span v-if="item.section" class="section">{{ item.section }}</span>
      <p v-else-if="item.heading" class="heading">{{ item.label }}</p>
      <span v-else-if="item.divider" class="divider" />
      <button
        v-else
        type="button"
        class="entry"
        :class="{ danger: item.danger }"
        :disabled="item.disabled"
        @click="$emit('run', item.id ?? '')"
      >
        <el-icon v-if="item.icon" class="ico" :size="15"><component :is="item.icon" /></el-icon>
        <span class="label">{{ item.label }}</span>
        <span v-if="item.badge" class="badge" :class="item.badgeTone ?? 'muted'">{{ item.badge }}</span>
        <el-icon v-if="item.chevron" class="chev" :size="12"><ArrowRight /></el-icon>
        <kbd v-if="item.shortcut">{{ item.shortcut }}</kbd>
      </button>
    </template>
  </div>
</template>

<script setup lang="ts">
import { nextTick, onMounted, ref, watch } from 'vue'
import { ArrowRight } from '@element-plus/icons-vue'
import type { ContextItem } from './contextMenu'

const props = withDefaults(defineProps<{ x: number; y: number; items: ContextItem[]; zIndex?: number }>(), {
  zIndex: 60
})
defineEmits<{ (e: 'run', id: string): void }>()

const root = ref<HTMLElement | null>(null)
const pos = ref({ x: props.x, y: props.y })

/** 菜单可能贴着窗口边缘弹出，量完尺寸后把它拉回可视区，避免被裁掉；底部留出 Dock 的高度。 */
function clamp() {
  const el = root.value
  if (!el) {
    return
  }
  const rect = el.getBoundingClientRect()
  const maxX = Math.max(8, window.innerWidth - rect.width - 8)
  const maxY = Math.max(8, window.innerHeight - rect.height - 92)
  pos.value = {
    x: Math.min(Math.max(8, props.x), maxX),
    y: Math.min(Math.max(8, props.y), maxY)
  }
}

onMounted(async () => {
  await nextTick()
  clamp()
})

watch(
  () => [props.x, props.y, props.items],
  async () => {
    pos.value = { x: props.x, y: props.y }
    await nextTick()
    clamp()
  }
)
</script>

<style scoped>
.context-menu {
  position: fixed;
  width: 226px;
  max-height: calc(100vh - 16px);
  overflow-y: auto;
  padding: 6px;
  border: 1px solid var(--cv-node-border);
  border-radius: 12px;
  background: var(--cv-popover);
  box-shadow: 0 18px 44px rgba(0, 0, 0, 0.46);
  backdrop-filter: blur(18px);
  color: var(--cv-text);
}

.section {
  display: block;
  padding: 8px 8px 4px;
  color: var(--cv-faint);
  font-size: 10.5px;
  font-weight: 600;
  letter-spacing: 0.02em;
}

.section:first-child {
  padding-top: 4px;
}

/* 「引用该节点生成」这类弹层标题：比分组标题大一号，下面压一条分隔线 */
.heading {
  margin: 0;
  padding: 6px 8px 10px;
  border-bottom: 1px solid var(--cv-divider);
  color: var(--cv-muted);
  font-size: 13.5px;
  font-weight: 500;
}

.entry {
  display: flex;
  width: 100%;
  align-items: center;
  gap: 8px;
  min-height: 33px;
  padding: 0 8px;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: var(--cv-text);
  font-size: 13px;
  text-align: left;
  cursor: pointer;
}

.entry:hover:not(:disabled) {
  background: var(--cv-surface-3);
}

.entry:disabled {
  color: var(--cv-muted);
  cursor: not-allowed;
}

.entry:disabled .ico {
  opacity: 0.55;
}

.entry:disabled .badge {
  opacity: 0.7;
}

/* libTV 里「逐帧拉片 / 参考节点」这一类是整体压暗的入口 */
.entry:disabled.muted-all {
  opacity: 0.5;
}

.entry.danger {
  color: #ff9b9b;
}

.entry.danger:hover {
  background: rgba(248, 113, 113, 0.14);
}

.ico {
  flex: 0 0 auto;
  color: var(--cv-muted);
}

.label {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.badge {
  flex: 0 0 auto;
  padding: 1px 6px;
  border-radius: 5px;
  background: rgba(255, 255, 255, 0.09);
  color: var(--cv-muted);
  font-size: 10px;
  font-weight: 600;
  line-height: 15px;
}

.badge.new,
.badge.model {
  background: rgba(56, 189, 193, 0.16);
  color: #4fd1d6;
}

.chev {
  flex: 0 0 auto;
  color: var(--cv-faint);
}

kbd {
  flex: 0 0 auto;
  color: var(--cv-faint);
  font-family: inherit;
  font-size: 10px;
}

.divider {
  display: block;
  height: 1px;
  margin: 5px 6px;
  background: var(--cv-divider);
}
</style>
