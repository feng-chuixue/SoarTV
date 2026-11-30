<template>
  <aside class="history">
    <header>
      <strong>生成历史</strong>
      <span class="count">{{ jobs.length }} 条</span>
      <button type="button" class="icon" title="刷新" @click="$emit('refresh')">
        <el-icon :size="13"><Refresh /></el-icon>
      </button>
      <button type="button" class="icon" title="关闭" @click="$emit('close')">
        <el-icon :size="13"><Close /></el-icon>
      </button>
    </header>

    <div class="filters">
      <button
        v-for="item in FILTERS"
        :key="item.value"
        type="button"
        :class="{ on: filter === item.value }"
        @click="filter = item.value"
      >
        {{ item.label }}
      </button>
    </div>

    <div class="list">
      <article v-for="job in visibleJobs" :key="job.id" class="item">
        <div class="thumb">
          <img v-if="job.capability === 'IMAGE' && job.resultAssetUrl" :src="job.resultAssetUrl" alt="" />
          <video v-else-if="job.capability === 'VIDEO' && job.resultAssetUrl" :src="job.resultAssetUrl" muted preload="metadata" />
          <div v-else class="thumb-ph">
            <el-icon :size="16"><component :is="capabilityIcon(job.capability)" /></el-icon>
          </div>
        </div>
        <div class="info">
          <p class="prompt">{{ job.prompt || '（无提示词）' }}</p>
          <p class="meta">
            <span>{{ capabilityLabel(job.capability) }}</span>
            <span>{{ statusLabel(job.status) }}</span>
            <span v-if="job.remote">协作者</span>
            <span>{{ formatTime(job.createdAt) }}</span>
          </p>
          <p v-if="job.errorMessage" class="error">{{ job.errorMessage }}</p>
        </div>
        <button
          v-if="job.status === 'SUCCEEDED'"
          type="button"
          class="insert"
          title="插入画布"
          @click="$emit('insert', job)"
        >
          <el-icon :size="12"><Plus /></el-icon>
        </button>
      </article>

      <p v-if="visibleJobs.length === 0" class="empty">这个画布还没有生成记录</p>
    </div>
  </aside>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { Close, EditPen, Headset, Picture, Plus, Refresh, VideoCamera } from '@element-plus/icons-vue'
import dayjs from 'dayjs'
import type { JobView } from '@/api/types'

const props = defineProps<{ jobs: JobView[] }>()
defineEmits<{ (e: 'close'): void; (e: 'refresh'): void; (e: 'insert', job: JobView): void }>()

type Filter = 'ALL' | 'IMAGE' | 'VIDEO' | 'AUDIO' | 'TEXT'

const FILTERS: Array<{ value: Filter; label: string }> = [
  { value: 'ALL', label: '全部' },
  { value: 'IMAGE', label: '图片' },
  { value: 'VIDEO', label: '视频' },
  { value: 'AUDIO', label: '音频' },
  { value: 'TEXT', label: '文本' }
]

const filter = ref<Filter>('ALL')

const visibleJobs = computed(() =>
  filter.value === 'ALL' ? props.jobs : props.jobs.filter((job) => job.capability === filter.value)
)

const ICONS: Record<string, unknown> = {
  IMAGE: Picture,
  VIDEO: VideoCamera,
  AUDIO: Headset,
  TEXT: EditPen
}

function capabilityIcon(capability: string) {
  return ICONS[capability] ?? Picture
}

function capabilityLabel(capability: string) {
  return { IMAGE: '图片', VIDEO: '视频', AUDIO: '音频', TEXT: '文本' }[capability] ?? capability
}

function statusLabel(status: string) {
  return {
    QUEUED: '排队中',
    RUNNING: '生成中',
    SUCCEEDED: '已完成',
    FAILED: '失败',
    CANCELED: '已取消'
  }[status] ?? status
}

function formatTime(value: string) {
  return dayjs(value).format('MM-DD HH:mm')
}
</script>

<style scoped>
.history {
  position: absolute;
  top: 58px;
  right: 14px;
  max-height: calc(100% - 150px);
  z-index: 14;
  display: flex;
  width: 330px;
  flex-direction: column;
  border: 1px solid var(--cv-node-border);
  border-radius: 14px;
  background: var(--cv-popover);
  box-shadow: 0 18px 44px rgba(0, 0, 0, 0.44);
  backdrop-filter: blur(18px);
  color: var(--cv-text);
}

header {
  display: flex;
  align-items: center;
  gap: 7px;
  height: 38px;
  padding: 0 10px;
  border-bottom: 1px solid var(--cv-divider);
}

header strong {
  font-size: 12px;
}

.count {
  flex: 1;
  color: var(--cv-faint);
  font-size: 10.5px;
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

.filters {
  display: flex;
  gap: 4px;
  padding: 8px 10px;
}

.filters button {
  height: 24px;
  padding: 0 9px;
  border: 1px solid transparent;
  border-radius: 6px;
  background: transparent;
  color: var(--cv-muted);
  font-size: 11px;
  cursor: pointer;
}

.filters button.on {
  border-color: var(--cv-node-border);
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.list {
  flex: 1;
  overflow-y: auto;
  padding: 0 10px 10px;
}

.item {
  display: flex;
  gap: 8px;
  padding: 8px;
  border: 1px solid var(--cv-node-border);
  border-radius: 9px;
  margin-bottom: 7px;
  background: var(--cv-surface);
}

.thumb {
  flex: none;
  width: 52px;
  height: 52px;
  overflow: hidden;
  border-radius: 6px;
  background: var(--cv-canvas-deep);
}

.thumb img,
.thumb video {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.thumb-ph {
  display: grid;
  width: 100%;
  height: 100%;
  place-items: center;
  color: var(--cv-faint);
}

.info {
  flex: 1;
  min-width: 0;
}

.prompt {
  display: -webkit-box;
  overflow: hidden;
  color: var(--cv-text);
  font-size: 11px;
  line-height: 1.5;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
}

.meta {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 4px;
  color: var(--cv-faint);
  font-size: 9.5px;
}

.error {
  margin-top: 3px;
  color: #ff9b9b;
  font-size: 9.5px;
}

.insert {
  display: grid;
  flex: none;
  align-self: center;
  width: 24px;
  height: 24px;
  place-items: center;
  border: 1px solid var(--cv-node-border);
  border-radius: 6px;
  background: transparent;
  color: var(--cv-muted);
  cursor: pointer;
}

.insert:hover {
  border-color: var(--cv-accent-line);
  color: var(--cv-text);
}

.empty {
  padding: 24px 8px;
  color: var(--cv-faint);
  font-size: 11px;
  text-align: center;
}
</style>
