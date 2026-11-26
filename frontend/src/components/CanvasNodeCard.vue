<template>
  <div class="node" :class="[`type-${data.type?.toLowerCase()}`, data.status?.toLowerCase(), { selected }]">
    <Handle type="target" :position="Position.Left" class="handle" />

    <header class="node-head">
      <span class="chip">{{ typeLabel }}</span>
      <span class="title">{{ data.title || defaultTitle }}</span>
      <span class="dot" :class="data.status?.toLowerCase()" />
    </header>

    <div class="node-body">
      <template v-if="data.type === 'TEXT' || data.type === 'PROMPT'">
        <p v-if="data.text" class="text">{{ data.text }}</p>
        <p v-else class="placeholder">{{ data.prompt || '在右侧填写提示词，点击生成' }}</p>
      </template>

      <template v-else-if="data.type === 'IMAGE' || data.type === 'CHARACTER'">
        <img v-if="data.url" :src="data.url" alt="" />
        <div v-else class="ph">
          <el-icon :size="22"><Picture /></el-icon>
          <span>{{ data.prompt ? data.prompt.slice(0, 40) : data.type === 'CHARACTER' ? '角色参考图待生成' : '待生成图片' }}</span>
        </div>
      </template>

      <template v-else-if="data.type === 'VIDEO'">
        <video v-if="data.url" :src="data.url" controls preload="metadata" />
        <div v-else class="ph">
          <el-icon :size="22"><VideoCamera /></el-icon>
          <span>{{ data.prompt ? data.prompt.slice(0, 40) : '待生成视频' }}</span>
        </div>
      </template>

      <template v-else-if="data.type === 'AUDIO'">
        <audio v-if="data.url" :src="data.url" controls />
        <div v-else class="ph">
          <el-icon :size="22"><Headset /></el-icon>
          <span>{{ data.prompt ? data.prompt.slice(0, 40) : '待生成音频' }}</span>
        </div>
      </template>

      <template v-else>
        <div class="shots">
          <div v-for="i in 3" :key="i" class="shot">
            <span>{{ String(i).padStart(2, '0') }}</span>
            <i />
          </div>
        </div>
      </template>
    </div>

    <footer v-if="data.status === 'RUNNING'" class="node-foot">
      <div class="bar"><i :style="{ width: `${data.progress ?? 30}%` }" /></div>
      <span>生成中…</span>
    </footer>

    <footer v-else-if="data.status === 'ERROR'" class="node-foot error">
      {{ data.error || '生成失败' }}
    </footer>

    <Handle type="source" :position="Position.Right" class="handle" />
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { Handle, Position } from '@vue-flow/core'
import { Headset, Picture, VideoCamera } from '@element-plus/icons-vue'

const props = defineProps<{ data: Record<string, any>; selected?: boolean }>()

const labels: Record<string, string> = {
  TEXT: '文本',
  PROMPT: '提示词',
  IMAGE: '图片',
  VIDEO: '视频',
  AUDIO: '音频',
  CHARACTER: '角色',
  STORYBOARD: '分镜'
}

const typeLabel = computed(() => labels[props.data.type] ?? '节点')
const defaultTitle = computed(() => `${typeLabel.value}节点`)
</script>

<style scoped>
.node {
  width: 262px;
  overflow: hidden;
  border: 1px solid var(--border);
  border-radius: 13px;
  background: #15171d;
  box-shadow: 0 10px 26px rgba(0, 0, 0, 0.35);
  transition: border-color 0.15s ease, box-shadow 0.15s ease;
}

.node.selected {
  border-color: var(--accent);
  box-shadow: 0 0 0 1px var(--accent), 0 14px 34px rgba(139, 92, 246, 0.22);
}

.node.running {
  border-color: #7c5cff;
  box-shadow: 0 0 0 1px rgba(139, 92, 246, 0.8), 0 0 24px rgba(139, 92, 246, 0.28);
}

.node.error {
  border-color: rgba(255, 107, 107, 0.8);
}

.node-head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 9px 11px;
  border-bottom: 1px solid #20232b;
  background: #191c23;
}

.chip {
  padding: 2px 7px;
  border-radius: 5px;
  background: rgba(139, 92, 246, 0.16);
  color: #c3b0ff;
  font-size: 10.5px;
  letter-spacing: 0.04em;
}

.type-image .chip {
  background: rgba(61, 220, 151, 0.14);
  color: #7fe7ba;
}

.type-video .chip {
  background: rgba(245, 181, 68, 0.15);
  color: #f3c877;
}

.type-audio .chip {
  background: rgba(90, 170, 255, 0.15);
  color: #8cc4ff;
}

.type-storyboard .chip {
  background: rgba(214, 255, 63, 0.14);
  color: #d6ff3f;
}

.type-character .chip {
  background: rgba(255, 122, 210, 0.14);
  color: #f2a6dd;
}

.type-prompt .chip {
  background: rgba(160, 174, 255, 0.15);
  color: #b7c1ff;
}

.title {
  flex: 1;
  overflow: hidden;
  font-size: 12.5px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #3a404d;
}

.dot.running {
  background: var(--accent);
  box-shadow: 0 0 8px var(--accent);
}

.dot.done {
  background: var(--ok);
}

.dot.error {
  background: var(--danger);
}

.node-body {
  min-height: 86px;
  padding: 10px 11px;
  font-size: 12px;
  color: #b9bfca;
}

.text {
  display: -webkit-box;
  overflow: hidden;
  max-height: 148px;
  line-height: 1.66;
  white-space: pre-wrap;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 8;
}

.placeholder,
.ph span {
  color: #6f7684;
  line-height: 1.6;
}

.ph {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 12px 6px;
  border: 1px dashed #2b303a;
  border-radius: 9px;
  text-align: center;
}

img,
video {
  display: block;
  width: 100%;
  border-radius: 8px;
}

audio {
  width: 100%;
}

.shots {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.shot {
  display: flex;
  align-items: center;
  gap: 8px;
  color: #6f7684;
  font-size: 11px;
}

.shot i {
  flex: 1;
  height: 6px;
  border-radius: 3px;
  background: #242832;
}

.node-foot {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 11px 9px;
  color: #9aa0ad;
  font-size: 11px;
}

.node-foot.error {
  color: #ff9b9b;
  line-height: 1.5;
}

.bar {
  flex: 1;
  height: 3px;
  overflow: hidden;
  border-radius: 2px;
  background: #242832;
}

.bar i {
  display: block;
  height: 100%;
  border-radius: 2px;
  background: linear-gradient(90deg, #8b5cf6, #d6ff3f);
  transition: width 0.4s ease;
}

:deep(.handle) {
  width: 9px;
  height: 9px;
  border: 2px solid #0b0c0f;
  background: #4b5160;
}

:deep(.handle:hover) {
  background: var(--accent);
}
</style>
