<template>
  <div
    class="trim-bar"
    :style="{ left: `${left}px`, top: `${top}px`, width: `${width}px` }"
    @pointerdown.stop
    @wheel.stop
  >
    <button type="button" class="tb-close" title="关闭" @click="$emit('close')">
      <el-icon :size="16"><Close /></el-icon>
    </button>
    <span class="tb-label">截取</span>

    <div class="tb-range" :class="{ invalid }">
      <input
        v-model="startText"
        class="tb-time"
        maxlength="8"
        inputmode="numeric"
        placeholder="00:00"
        @keydown.enter="submit"
        @blur="normalize('start')"
      />
      <span class="tb-dash">-</span>
      <input
        v-model="endText"
        class="tb-time"
        maxlength="8"
        inputmode="numeric"
        placeholder="00:00"
        @keydown.enter="submit"
        @blur="normalize('end')"
      />
    </div>

    <button type="button" class="tb-run" :disabled="busy || invalid || !ready" @click="submit">
      {{ busy ? '生成中…' : '生成' }}
    </button>
    <!-- 截取是同步请求，没有真实进度：busy 时显示一条不确定进度条 -->
    <div v-if="busy" class="tb-busy"><i /></div>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { Close } from '@element-plus/icons-vue'

const props = defineProps<{
  nodeKey: string
  url: string
  /** VIDEO / AUDIO，决定隐藏探时长用哪种媒体元素 */
  type: string
  left: number
  top: number
  width: number
  busy?: boolean
}>()

const emit = defineEmits<{
  (event: 'close'): void
  (event: 'submit', start: number, end: number): void
}>()

/** 秒 → mm:ss（超过一小时用 hh:mm:ss）。 */
function formatTime(seconds: number): string {
  const total = Math.max(0, Math.floor(seconds))
  const h = Math.floor(total / 3600)
  const m = Math.floor((total % 3600) / 60)
  const s = total % 60
  const mm = String(m).padStart(2, '0')
  const ss = String(s).padStart(2, '0')
  return h > 0 ? `${h}:${mm}:${ss}` : `${mm}:${ss}`
}

/** mm:ss / hh:mm:ss / 纯秒数 → 秒；无法解析返回 null。 */
function parseTime(text: string): number | null {
  const value = text.trim()
  if (!value) {
    return null
  }
  if (/^\d+(\.\d+)?$/.test(value)) {
    return Number(value)
  }
  const parts = value.split(':').map((part) => part.trim())
  if (parts.length < 2 || parts.length > 3 || parts.some((part) => part === '' || !/^\d+(\.\d+)?$/.test(part))) {
    return null
  }
  return parts.reduce((acc, part) => acc * 60 + Number(part), 0)
}

const duration = ref(0)
const startText = ref('00:00')
const endText = ref('00:00')
const ready = ref(false)

const startSeconds = computed(() => parseTime(startText.value))
const endSeconds = computed(() => parseTime(endText.value))
const invalid = computed(() => {
  const from = startSeconds.value
  const to = endSeconds.value
  if (from == null || to == null) {
    return true
  }
  if (to <= from) {
    return true
  }
  return duration.value > 0 && to > duration.value + 0.05
})

/** 用隐藏媒体元素探真实时长，默认区间给整段，用户再改。 */
let probe: HTMLMediaElement | null = null
function loadDuration() {
  destroyProbe()
  if (!props.url) {
    ready.value = true
    return
  }
  const el = document.createElement(props.type === 'AUDIO' ? 'audio' : 'video')
  el.preload = 'metadata'
  el.src = props.url
  const onLoaded = () => {
    const value = Number(el.duration)
    if (Number.isFinite(value) && value > 0) {
      duration.value = value
      endText.value = formatTime(value)
    }
    ready.value = true
  }
  el.addEventListener('loadedmetadata', onLoaded)
  el.addEventListener('error', () => {
    ready.value = true
  })
  probe = el
  el.load()
}

function destroyProbe() {
  if (probe) {
    probe.removeAttribute('src')
    probe = null
  }
}

function normalize(which: 'start' | 'end') {
  const text = which === 'start' ? startText.value : endText.value
  const seconds = parseTime(text)
  if (seconds == null) {
    return
  }
  const clamped = duration.value > 0 ? Math.min(seconds, duration.value) : seconds
  const formatted = formatTime(clamped)
  if (which === 'start') {
    startText.value = formatted
  } else {
    endText.value = formatted
  }
}

function submit() {
  if (props.busy || invalid.value || !ready.value) {
    return
  }
  const from = startSeconds.value
  const to = endSeconds.value
  if (from == null || to == null) {
    return
  }
  emit('submit', from, to)
}

watch(
  () => [props.nodeKey, props.url],
  () => loadDuration(),
  { immediate: true }
)

/** Esc 关闭浮条，输入框里打字时不拦截。 */
function onKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape') {
    event.stopPropagation()
    emit('close')
  }
}
window.addEventListener('keydown', onKeydown, true)

onBeforeUnmount(() => {
  destroyProbe()
  window.removeEventListener('keydown', onKeydown, true)
})
</script>

<style scoped>
.trim-bar {
  position: fixed;
  z-index: 60;
  display: flex;
  align-items: center;
  gap: 12px;
  height: 52px;
  padding: 0 12px 0 8px;
  border-radius: 14px;
  background: rgba(28, 28, 30, 0.96);
  border: 1px solid rgba(255, 255, 255, 0.08);
  box-shadow: 0 18px 46px rgba(0, 0, 0, 0.5);
  color: #fff;
  backdrop-filter: blur(14px);
}

.tb-close {
  display: grid;
  place-items: center;
  width: 30px;
  height: 30px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: rgba(255, 255, 255, 0.72);
  cursor: pointer;
}
.tb-close:hover {
  background: rgba(255, 255, 255, 0.08);
  color: #fff;
}

.tb-label {
  font-size: 14px;
  font-weight: 600;
  letter-spacing: 0.02em;
  white-space: nowrap;
}

.tb-range {
  display: flex;
  align-items: center;
  gap: 6px;
  height: 34px;
  margin-left: auto;
  padding: 0 10px;
  border-radius: 9px;
  background: rgba(255, 255, 255, 0.08);
}
.tb-range.invalid {
  box-shadow: inset 0 0 0 1px rgba(255, 107, 107, 0.7);
}

.tb-time {
  width: 62px;
  border: 0;
  background: transparent;
  color: #fff;
  font-size: 14px;
  font-variant-numeric: tabular-nums;
  text-align: center;
  outline: none;
}
.tb-time::placeholder {
  color: rgba(255, 255, 255, 0.4);
}

.tb-dash {
  color: rgba(255, 255, 255, 0.5);
}

.tb-run {
  height: 34px;
  padding: 0 22px;
  border: 0;
  border-radius: 9px;
  background: #fff;
  color: #111;
  font-size: 14px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}
.tb-run:hover:not(:disabled) {
  background: #f0f0f0;
}
.tb-run:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}
.tb-busy {
  position: absolute;
  left: 12px;
  right: 12px;
  bottom: 6px;
  height: 3px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.14);
  overflow: hidden;
}

.tb-busy i {
  display: block;
  width: 40%;
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #8b5cf6, #d6ff3f);
  animation: tb-busy-move 1.1s ease-in-out infinite;
}

@keyframes tb-busy-move {
  0% { transform: translateX(-100%); }
  100% { transform: translateX(260%); }
}
</style>
