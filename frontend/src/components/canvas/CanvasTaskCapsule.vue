<template>
  <div v-if="jobs.length" ref="root" class="task-capsule" @pointerdown.stop>
    <button type="button" class="tc-btn" :class="{ open }" :title="summary" @click="open = !open">
      <el-icon :size="13" :class="{ spin: running > 0 }">
        <Loading v-if="running" />
        <Tickets v-else />
      </el-icon>
      <span class="tc-text">{{ summary }}</span>
      <el-icon :size="10" class="tc-caret" :class="{ open }"><ArrowDown /></el-icon>
    </button>

    <div v-if="open" class="tc-panel" @wheel.stop>
      <header>
        <strong>本画布任务</strong>
        <span class="count">{{ jobs.length }} 条</span>
        <button
          v-if="clearable > 0"
          type="button"
          class="clear-btn"
          :title="`清除 ${clearable} 条已完成/失败任务（生成结果和画布节点不受影响）`"
          @click="$emit('clear')"
        >
          <el-icon :size="11"><Delete /></el-icon>
          清除
        </button>
        <button type="button" class="icon" title="刷新" @click="$emit('refresh')">
          <el-icon :size="12"><Refresh /></el-icon>
        </button>
        <button type="button" class="icon" title="关闭" @click="open = false">
          <el-icon :size="12"><Close /></el-icon>
        </button>
      </header>

      <div class="tc-list nowheel">
        <article
          v-for="job in visible"
          :key="job.id"
          class="tc-item"
          :class="{ clickable: job.status === 'SUCCEEDED' && !!job.resultAssetUrl }"
          @click="onPick(job)"
        >
          <div class="thumb">
            <img v-if="job.capability === 'IMAGE' && job.resultAssetUrl" :src="job.resultAssetUrl" alt="" />
            <video v-else-if="job.capability === 'VIDEO' && job.resultAssetUrl" :src="job.resultAssetUrl" muted preload="metadata" />
            <el-icon v-else :size="15"><component :is="capabilityIcon(job.capability)" /></el-icon>
          </div>
          <div class="info">
            <p v-if="job.nodeTitle" class="node-name">{{ job.nodeTitle }}</p>
            <p class="prompt">{{ job.prompt || '（无提示词）' }}</p>
            <p class="meta">
              <span class="st" :class="statusKey(job.status)">{{ statusLabel(job.status) }}</span>
              <span>{{ capabilityLabel(job.capability) }}</span>
              <span v-if="job.remote" class="remote-tag">协作者</span>
              <span v-if="job.status === 'RUNNING'">{{ job.progress ?? 0 }}%</span>
              <span>{{ formatTime(job.createdAt) }}</span>
            </p>
            <p v-if="job.errorMessage" class="err">{{ job.errorMessage }}</p>
          </div>
          <el-icon v-if="job.status === 'SUCCEEDED' && job.resultAssetUrl" class="add" :size="12"><Plus /></el-icon>
        </article>
        <p v-if="visible.length === 0" class="empty">还没有任务</p>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import {
  ArrowDown,
  Close,
  Delete,
  EditPen,
  Headset,
  Loading,
  Picture,
  Plus,
  Refresh,
  Tickets,
  VideoCamera
} from '@element-plus/icons-vue'
import dayjs from 'dayjs'
import type { JobView } from '@/api/types'

/**
 * 画布右上角的任务胶囊：只显示「本画布提交过任务」时才有。
 * 点开是任务列表，成功且有产物的可以直接插回画布（与生成历史一致）。
 */
const props = defineProps<{ jobs: JobView[] }>()
const emit = defineEmits<{ (e: 'refresh'): void; (e: 'insert', job: JobView): void; (e: 'clear'): void }>()

const root = ref<HTMLElement | null>(null)
const open = ref(false)

const running = computed(() =>
  props.jobs.filter((job) => job.status === 'RUNNING' || job.status === 'QUEUED').length
)
const failed = computed(() => props.jobs.filter((job) => job.status === 'FAILED').length)

const summary = computed(() => {
  if (running.value > 0) return `${running.value} 个生成中 · 共 ${props.jobs.length}`
  if (failed.value > 0) return `${failed.value} 个失败 · 共 ${props.jobs.length}`
  return `${props.jobs.length} 个任务`
})

const visible = computed(() => props.jobs.slice(0, 30))

/** 可以清掉的：已完成 / 失败 / 已取消；排队和生成中的必须保留。 */
const clearable = computed(
  () => props.jobs.filter((job) => ['SUCCEEDED', 'FAILED', 'CANCELED'].includes(job.status)).length
)

function statusKey(status: string) {
  if (status === 'RUNNING' || status === 'QUEUED') return 'run'
  if (status === 'SUCCEEDED') return 'ok'
  if (status === 'FAILED') return 'bad'
  return ''
}

function statusLabel(status: string) {
  const map: Record<string, string> = {
    QUEUED: '排队中',
    RUNNING: '生成中',
    SUCCEEDED: '已完成',
    FAILED: '失败',
    CANCELED: '已取消'
  }
  return map[status] ?? status
}

function capabilityLabel(capability: string) {
  const map: Record<string, string> = { TEXT: '文本', IMAGE: '图片', VIDEO: '视频', AUDIO: '音频' }
  return map[capability] ?? capability
}

function capabilityIcon(capability: string) {
  if (capability === 'TEXT') return EditPen
  if (capability === 'AUDIO') return Headset
  if (capability === 'VIDEO') return VideoCamera
  return Picture
}

function formatTime(value?: string | null) {
  if (!value) return ''
  const time = dayjs(value)
  return time.isSame(dayjs(), 'day') ? time.format('HH:mm') : time.format('MM-DD HH:mm')
}

function onPick(job: JobView) {
  if (job.status !== 'SUCCEEDED' || !job.resultAssetUrl) {
    return
  }
  emit('insert', job)
  open.value = false
}

/** 点面板外面收起；和画布自己的浮层互不影响。 */
function onDocumentPointerDown(event: PointerEvent) {
  if (!open.value) return
  const target = event.target as HTMLElement | null
  // 清除任务的确认框是 body 层弹窗：点它的按钮不应该把任务面板一起收掉
  if (target?.closest('.el-message-box, .el-overlay')) {
    return
  }
  if (root.value && !root.value.contains(event.target as Node)) {
    open.value = false
  }
}

watch(open, (value) => {
  if (value) document.addEventListener('pointerdown', onDocumentPointerDown, true)
  else document.removeEventListener('pointerdown', onDocumentPointerDown, true)
})

onBeforeUnmount(() => {
  document.removeEventListener('pointerdown', onDocumentPointerDown, true)
})
</script>

<style scoped>
.task-capsule {
  position: absolute;
  top: 58px;
  right: 12px;
  z-index: 17;
  pointer-events: auto;
}

.tc-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 30px;
  padding: 0 10px;
  border: 1px solid var(--cv-node-border);
  border-radius: 10px;
  background: var(--cv-dock);
  box-shadow: 0 8px 24px rgba(0, 0, 0, 0.3);
  backdrop-filter: blur(18px);
  color: var(--cv-text);
  font-size: 11.5px;
  cursor: pointer;
}

.tc-btn:hover,
.tc-btn.open {
  background: var(--cv-surface-3);
}

.tc-text {
  max-width: 190px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tc-caret {
  color: var(--cv-faint);
  transition: transform 0.15s ease;
}

.tc-caret.open {
  transform: rotate(180deg);
}

.spin {
  color: var(--cv-accent, #4fd1d6);
  animation: tc-spin 1s linear infinite;
}

@keyframes tc-spin {
  to {
    transform: rotate(360deg);
  }
}

.tc-panel {
  position: absolute;
  top: 38px;
  right: 0;
  display: flex;
  width: 344px;
  flex-direction: column;
  overflow: hidden;
  border: 1px solid var(--cv-node-border);
  border-radius: 14px;
  background: var(--cv-popover);
  box-shadow: 0 18px 44px rgba(0, 0, 0, 0.46);
  backdrop-filter: blur(18px);
}

.tc-panel header {
  display: flex;
  align-items: center;
  gap: 7px;
  height: 36px;
  padding: 0 10px;
  border-bottom: 1px solid var(--cv-divider);
}

.tc-panel header strong {
  font-size: 12px;
}

.tc-panel .count {
  flex: 1;
  color: var(--cv-faint);
  font-size: 10.5px;
}

/* 清除已完成任务：小号文字按钮，放在条数和刷新之间 */
.clear-btn {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  height: 22px;
  padding: 0 7px;
  border: 1px solid var(--cv-node-border);
  border-radius: 6px;
  background: transparent;
  color: var(--cv-muted);
  font-size: 10.5px;
  cursor: pointer;
}

.clear-btn:hover {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.icon {
  display: grid;
  width: 22px;
  height: 22px;
  place-items: center;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--cv-muted);
  cursor: pointer;
}

.icon:hover {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.tc-list {
  max-height: 380px;
  overflow: auto;
  padding: 4px;
}

.tc-item {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 7px 6px;
  border-radius: 9px;
}

.tc-item.clickable {
  cursor: pointer;
}

.tc-item:hover {
  background: var(--cv-surface-2);
}

.thumb {
  display: grid;
  width: 38px;
  height: 38px;
  flex: none;
  place-items: center;
  overflow: hidden;
  border: 1px solid var(--cv-divider);
  border-radius: 7px;
  background: var(--cv-surface);
  color: var(--cv-muted);
}

.thumb img,
.thumb video {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.info {
  flex: 1;
  min-width: 0;
}

.prompt {
  margin: 0;
  overflow: hidden;
  color: var(--cv-text);
  font-size: 11.5px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.meta {
  display: flex;
  align-items: center;
  gap: 7px;
  margin: 3px 0 0;
  color: var(--cv-faint);
  font-size: 10px;
}

.st.run {
  color: var(--cv-accent, #4fd1d6);
}

.remote-tag {
  padding: 1px 5px;
  border-radius: 4px;
  background: rgba(124, 156, 255, 0.16);
  color: #9fb4ff;
  font-size: 9px;
}

.st.ok {
  color: #6ee7a8;
}

.st.bad {
  color: #ff9b9b;
}

.err {
  margin: 3px 0 0;
  overflow: hidden;
  color: #ff9b9b;
  font-size: 10px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.add {
  flex: none;
  margin-top: 11px;
  color: var(--cv-faint);
}

.empty {
  margin: 8px;
  color: var(--cv-faint);
  font-size: 11px;
}
.node-name {
  margin-bottom: 2px;
  font-size: 11px;
  color: #9fb4ff;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
