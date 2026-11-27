<template>
  <div
    class="prompt-bar"
    :class="{ running }"
    :style="{ left: `${left}px`, top: `${top}px`, width: `${width}px` }"
    @pointerdown.stop
    @wheel.stop
  >
    <!-- 第一排：像 libTV 一样把素材入口全部摊开，不再折叠到右侧面板 -->
    <div class="pb-head">
      <label class="chip up">
        <el-icon :size="13"><Plus /></el-icon>
        <span>上传</span>
        <input type="file" hidden multiple accept="image/*,video/*,audio/*" @change="onUpload" />
      </label>

      <div class="menu-wrap">
        <button type="button" class="chip" :class="{ on: menu === 'canvas' }" @click="toggleMenu('canvas')">
          <el-icon :size="13"><Aim /></el-icon>
          <span>画布参考</span>
          <el-icon :size="10" class="caret"><ArrowDown /></el-icon>
        </button>
        <div v-if="menu === 'canvas'" class="pb-pop canvas-pop">
          <p class="pop-title">把画布上的素材加进参考<em>{{ mediaNodes.length }}</em></p>
          <button v-for="item in mediaNodes" :key="item.id" type="button" class="pop-item" @click="addReference(item)">
            <img v-if="item.type === 'IMAGE'" :src="previewUrl(item.url, 128)" alt="" />
            <span v-else class="pop-ph"><el-icon :size="13"><component :is="item.type === 'VIDEO' ? VideoCamera : Headset" /></el-icon></span>
            <span class="pop-name">{{ item.title || '未命名素材' }}</span>
            <span class="pop-type">{{ mediaLabel(item.type) }}</span>
          </button>
          <p v-if="mediaNodes.length === 0" class="pop-empty">画布上还没有图片 / 视频 / 音频</p>
        </div>
      </div>

      <div class="menu-wrap">
        <button type="button" class="chip" :class="{ on: menu === 'preset' }" @click="toggleMenu('preset')">
          <el-icon :size="13"><Tickets /></el-icon>
          <span>预设提示词</span>
          <i class="dot" />
          <el-icon :size="10" class="caret"><ArrowDown /></el-icon>
        </button>
        <div v-if="menu === 'preset'" class="pb-pop preset-pop">
          <p class="pop-title">点一条追加到提示词</p>
          <button v-for="item in PRESETS" :key="item.label" type="button" class="pop-item col" @click="appendPreset(item.text)">
            <strong>{{ item.label }}</strong>
            <small>{{ item.text }}</small>
          </button>
        </div>
      </div>

      <div class="menu-wrap">
        <button type="button" class="chip" :class="{ on: menu === 'common' }" @click="toggleMenu('common')">
          <el-icon :size="13"><MagicStick /></el-icon>
          <span>通用提示词</span>
          <el-icon :size="10" class="caret"><ArrowDown /></el-icon>
        </button>
        <div v-if="menu === 'common'" class="pb-pop common-pop">
          <p class="pop-title">点击插入到现有提示词上方，自动换行</p>
          <button v-for="item in commonPrompts" :key="item.label" type="button" class="pop-item col" @click="prependCommon(item.text)">
            <strong>{{ item.label }}</strong>
            <small>{{ item.text }}</small>
          </button>
          <p v-if="commonPrompts.length === 0" class="pop-empty">设置 → 默认模型里还没有配置通用提示词</p>
        </div>
      </div>

      <button type="button" class="chip" :class="{ on: pickConnect }" title="点选画布上的节点，把它连到当前节点" @click="$emit('toggle-pick')">
        <el-icon :size="13"><Link /></el-icon>
        <span>{{ pickConnect ? '正在点选…' : '点选连线' }}</span>
      </button>

      <div class="head-right">
        <div class="font-ctl" title="提示词字号">
          <button type="button" @click="stepFont(-1)">−</button>
          <b>{{ fontSize }}</b>
          <button type="button" @click="stepFont(1)">+</button>
        </div>
        <button type="button" class="ghost icon" title="放大编辑（弹窗）" @click="openEditor">
          <el-icon :size="13"><FullScreen /></el-icon>
        </button>
        <button type="button" class="ghost icon" title="关闭（Esc）" @click="$emit('close')">
          <el-icon :size="13"><Close /></el-icon>
        </button>
      </div>
    </div>

    <!-- 关联资产：和当前节点连线进来的素材，自动带进生成参考 -->
    <div v-if="linked.length > 0" class="pb-linked">
      <span class="linked-tip">
        <el-icon :size="12"><Link /></el-icon>
        关联资产 <em>{{ linked.length }}</em>
      </span>
      <div class="linked-list">
        <button
          v-for="item in linked"
          :key="item.id"
          type="button"
          class="linked-chip"
          :title="`${item.title || '未命名素材'} · 点击定位节点`"
          @click="actions.focus(item.id)"
        >
          <img v-if="item.type === 'IMAGE'" :src="previewUrl(item.url, 128)" alt="" />
          <video v-else-if="item.type === 'VIDEO'" :src="item.url" preload="metadata" />
          <span v-else class="linked-ph"><el-icon :size="13"><Headset /></el-icon></span>
          <span class="linked-name">{{ item.title || mediaLabel(item.type) }}</span>
        </button>
      </div>
      <button type="button" class="linked-add" title="把这些关联资产复制到参考素材" @click="addLinkedToReferences">
        加入参考
      </button>
    </div>

    <!-- 参考素材条：有参考时才出现，没有连接/引用时不占位 -->
    <div v-if="refs.length > 0" class="pb-refs">
      <article v-for="(item, index) in refs" :key="`${item.id}-${index}`" class="ref-chip" :title="item.name">
        <img v-if="item.type === 'IMAGE'" :src="previewUrl(item.url, 128)" alt="" />
        <video v-else-if="item.type === 'VIDEO'" :src="item.url" preload="metadata" />
        <span v-else class="ref-ph"><el-icon :size="16"><Headset /></el-icon></span>
        <em>{{ index + 1 }}</em>
        <span class="ref-kind">{{ mediaLabel(item.type) }}</span>
        <button type="button" title="移除参考" @click="removeReference(index)"><el-icon :size="10"><Close /></el-icon></button>
      </article>
      <span class="ref-tip">图片 {{ refs.length }} · 提示词里可用 @ 引用</span>
    </div>

    <textarea
      v-model="data.prompt"
      class="pb-input"
      :style="{ fontSize: `${fontSize}px`, height: `${boxHeight}px` }"
      :placeholder="placeholder"
      @change="actions.commit()"
      @keydown.stop
      @keydown.meta.enter.prevent="run"
    />

    <div class="pb-grip" title="上下拖动调整输入框高度" @pointerdown.prevent="startResize"><i /></div>

    <!-- 配置项全部平铺：模型、画幅、清晰度、数量、时长、音色、格式 -->
    <div class="pb-config">
      <div class="cfg-line">
        <label class="cfg model-cfg" title="本次生成使用的模型">
          <el-icon :size="13"><Histogram /></el-icon>
          <select v-model="data.modelKey" :disabled="!models.length" @change="actions.commit()">
            <option value="">{{ models.length ? `默认模型 · ${defaultModelLabel}` : '未配置模型' }}</option>
            <option v-for="item in models" :key="item.id" :value="item.modelKey">{{ modelLabel(item) }}</option>
          </select>
          <el-icon :size="10" class="caret"><ArrowDown /></el-icon>
        </label>

        <label v-if="data.type === 'VIDEO'" class="cfg" title="参考素材的介入方式">
          <el-icon :size="12"><Collection /></el-icon>
          <select v-model="data.referenceMode" @change="actions.commit()">
            <option value="all">全能参考</option>
            <option value="first">仅首帧</option>
            <option value="firstLast">首尾帧</option>
            <option value="subject">主体参考</option>
          </select>
          <el-icon :size="10" class="caret"><ArrowDown /></el-icon>
        </label>

        <label v-if="ratioOptions.length" class="cfg" title="画幅 / 输出尺寸">
          <el-icon :size="12"><Monitor /></el-icon>
          <select :value="sizeValue" @change="setSize($event)">
            <option v-for="item in ratioOptions" :key="item.value" :value="item.value">{{ item.label }}</option>
          </select>
          <el-icon :size="10" class="caret"><ArrowDown /></el-icon>
        </label>

        <label v-if="qualityOptions.length" class="cfg" title="清晰度">
          <span class="cfg-text">清晰</span>
          <select :value="qualityValue" @change="setQuality($event)">
            <option v-for="item in qualityOptions" :key="item.value" :value="item.value">{{ item.label }}</option>
          </select>
          <el-icon :size="10" class="caret"><ArrowDown /></el-icon>
        </label>

        <label v-if="data.type === 'VIDEO' && durationOptions.length" class="cfg" title="时长">
          <el-icon :size="12"><VideoPlay /></el-icon>
          <select :value="durationValue" @change="setDuration($event)">
            <option v-for="item in durationOptions" :key="item.value" :value="item.value">{{ item.label }}</option>
          </select>
          <el-icon :size="10" class="caret"><ArrowDown /></el-icon>
        </label>

        <label v-if="data.type === 'AUDIO'" class="cfg" title="音色">
          <el-icon :size="12"><Microphone /></el-icon>
          <select v-model="data.voice" @change="actions.commit()">
            <option value="alloy">alloy · 中性</option>
            <option value="nova">nova · 明亮女声</option>
            <option value="echo">echo · 沉稳男声</option>
            <option value="shimmer">shimmer · 柔和女声</option>
            <option value="onyx">onyx · 低沉男声</option>
          </select>
          <el-icon :size="10" class="caret"><ArrowDown /></el-icon>
        </label>

        <label v-if="data.type === 'AUDIO'" class="cfg" title="输出格式">
          <el-icon :size="12"><Document /></el-icon>
          <select v-model="data.format" @change="actions.commit()">
            <option value="mp3">MP3</option>
            <option value="wav">WAV</option>
          </select>
          <el-icon :size="10" class="caret"><ArrowDown /></el-icon>
        </label>

        <label class="cfg" title="生成数量">
          <span class="cfg-text">数量</span>
          <select v-model="data.count" @change="actions.commit()">
            <option value="1">1 {{ countUnit }}</option>
            <option value="2">2 {{ countUnit }}</option>
            <option value="4">4 {{ countUnit }}</option>
          </select>
          <el-icon :size="10" class="caret"><ArrowDown /></el-icon>
        </label>

        <button
          type="button"
          class="send"
          :class="{ stop: running }"
          :disabled="!running && !canRun"
          :title="running ? '取消生成' : '生成（⌘↵）'"
          @click="run"
        >
          <el-icon :size="13"><component :is="running ? Close : MagicStick" /></el-icon>
          <span>生成</span>
          <em :title="estimate ? `${estimate.source === 'provider' ? '实时价' : '本地估算'}：${estimate.detail}` : '按当前模型与配置估算'">⚡ {{ costText }}</em>
        </button>
      </div>
    </div>

    <!-- 放大编辑：独立弹窗，避免在小浮条里挤着写长提示词 -->
    <el-dialog
      :model-value="editorOpen ?? false"
      class="prompt-editor-dialog"
      width="min(94vw, 880px)"
      top="6vh"
      :show-close="false"
      append-to-body
      destroy-on-close
      @update:model-value="(v: boolean) => emit('update:editorOpen', v)"
      @opened="focusEditor"
    >
      <template #header>
        <div class="pe-head">
          <span class="pe-title">
            <el-icon :size="14"><EditPen /></el-icon>
            {{ spec.label }} · {{ data.type === 'TEXT' ? '文本内容' : '提示词' }}
          </span>
          <div class="pe-head-right">
            <div class="font-ctl" title="编辑区字号">
              <button type="button" @click="stepFont(-1)">−</button>
              <b>{{ fontSize }}</b>
              <button type="button" @click="stepFont(1)">+</button>
            </div>
            <button type="button" class="ghost icon" title="关闭（Esc）" @click="closeEditor">
              <el-icon :size="14"><Close /></el-icon>
            </button>
          </div>
        </div>
      </template>

      <div class="pe-body">
        <textarea
          ref="editorEl"
          v-model="editorText"
          class="pe-input"
          :style="{ fontSize: `${editorFontSize}px` }"
          :placeholder="placeholder"
          @change="actions.commit()"
          @keydown.stop="onEditorKeydown"
        />

        <!-- 常用提示词：弹窗里也能直接用，不用退出去点浮条 -->
        <div class="pe-quick">
          <span class="pe-quick-label">通用提示词</span>
          <button
            v-for="item in commonPrompts"
            :key="item.label"
            type="button"
            class="pe-chip"
            @click="prependCommon(item.text)"
          >
            {{ item.label }}
          </button>
          <button
            v-for="item in PRESETS"
            :key="item.label"
            type="button"
            class="pe-chip preset"
            @click="appendPreset(item.text)"
          >
            {{ item.label }}
          </button>
        </div>
      </div>

      <template #footer>
        <div class="pe-foot">
          <span class="pe-hint">{{ canGenerate ? '⌘↵ 生成 · Esc 关闭' : 'Esc 关闭' }}</span>
          <button
            v-if="canGenerate"
            type="button"
            class="pe-send"
            :class="{ stop: running }"
            :disabled="!running && !canRun"
            :title="running ? '取消生成' : '生成（⌘↵）'"
            @click="runInEditor"
          >
            <el-icon :size="13"><component :is="running ? Close : MagicStick" /></el-icon>
            <span>{{ running ? '取消' : '生成' }}</span>
            <em>⚡ {{ costText }}</em>
          </button>
          <button v-else type="button" class="pe-send" @click="closeEditor">
            <span>完成</span>
          </button>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, inject, onBeforeUnmount, ref, watch } from 'vue'
import {
  Aim,
  ArrowDown,
  Close,
  Collection,
  Document,
  EditPen,
  FullScreen,
  Headset,
  Histogram,
  Link,
  MagicStick,
  Microphone,
  Monitor,
  Plus,
  Tickets,
  VideoCamera,
  VideoPlay
} from '@element-plus/icons-vue'
import { assetApi, modelApi, settingApi } from '@/api'
import type { ModelOptionItem, ModelOptions } from '@/api/types'
import { DEFAULT_COMMON_PROMPTS, promptsForCapability, type CommonPromptItem, type CommonPromptMap } from '@/components/canvas/commonPrompts'
import { previewUrl } from './mediaThumb'
import { CANVAS_ACTIONS, ratioForPixels, type CanvasNodeData } from './actions'
import { specOf } from './nodeRegistry'

export interface MediaOption {
  id: string
  type: string
  url: string
  title: string
}

export interface ReferenceItem {
  id: string
  type: string
  url: string
  name: string
}

const props = defineProps<{
  nodeKey: string
  data: CanvasNodeData
  left: number
  top: number
  width: number
  /** 放大编辑弹窗是否打开（由画布统一管理，便于暂停画布快捷键） */
  editorOpen?: boolean
  pickConnect?: boolean
  mediaNodes?: MediaOption[]
  /** 连线连接到当前节点的上游媒体，展示为「关联资产」 */
  linkedAssets?: MediaOption[]
}>()

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'toggle-pick'): void
  (e: 'update:editorOpen', value: boolean): void
}>()

const actions = inject(CANVAS_ACTIONS)!

const FONT_KEY = 'soartv.prompt.fontSize'
const HEIGHT_KEY = 'soartv.prompt.height'
const fontSize = ref(Number(localStorage.getItem(FONT_KEY)) || 13)
const boxHeight = ref(Number(localStorage.getItem(HEIGHT_KEY)) || 84)
watch(fontSize, (value) => localStorage.setItem(FONT_KEY, String(value)))
watch(boxHeight, (value) => localStorage.setItem(HEIGHT_KEY, String(value)))

const menu = ref<'canvas' | 'preset' | 'common' | null>(null)
const mediaNodes = computed(() => props.mediaNodes ?? [])
const linked = computed(() => props.linkedAssets ?? [])

/** 放大编辑弹窗：独立大输入区，不再把画布上的小浮条撑高。 */
const editorEl = ref<HTMLTextAreaElement | null>(null)
/** 弹窗里字大一点更好读，跟浮条字号联动但放大 3px。 */
const editorFontSize = computed(() => Math.min(24, fontSize.value + 3))
/**
 * 弹窗编辑的字段随节点类型走：TEXT 节点编辑正文（data.text），
 * 其余节点编辑提示词（data.prompt）。两者共用同一个弹窗。
 */
const editorText = computed({
  get: () =>
    props.data.type === 'TEXT'
      ? props.data.text ?? ''
      : props.data.prompt ?? '',
  set: (value: string) => {
    if (props.data.type === 'TEXT') {
      props.data.text = value
    } else {
      props.data.prompt = value
    }
  }
})

function openEditor() {
  emit('update:editorOpen', true)
}

function closeEditor() {
  emit('update:editorOpen', false)
}

/** 弹窗输入区：Esc 关闭、⌘↵ 生成。父级画布有全局快捷键，这里必须自己拦。 */
function onEditorKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape') {
    event.preventDefault()
    event.stopPropagation()
    closeEditor()
    return
  }
  if (event.key === 'Enter' && (event.metaKey || event.ctrlKey)) {
    if (!canGenerate.value) return
    event.preventDefault()
    event.stopPropagation()
    runInEditor()
  }
}

function focusEditor() {
  editorEl.value?.focus()
  const len = editorEl.value?.value.length ?? 0
  editorEl.value?.setSelectionRange(len, len)
}

/** 弹窗里点生成：先落库再触发生成，然后关掉弹窗看画布。 */
function runInEditor() {
  actions.commit()
  if (!running.value) {
    closeEditor()
  }
  run()
}

const PRESETS = [
  { label: '电影感', text: '电影级光影，浅景深，35mm 镜头，细腻胶片颗粒' },
  { label: '古风', text: '中国古典美学，柔和自然光，留白构图，衣料质感清晰' },
  { label: '分镜推进', text: '远景起幅，缓慢推至中景，最后定格人物特写，节奏克制' },
  { label: '角色一致', text: '严格保持人物造型、服装、发型与光线一致，不改变场景布局' },
  { label: '场景参考', text: '只参考空间布局、建筑结构与光线，不采用参考图中的人物' }
]

const commonPrompts = ref<CommonPromptItem[]>([])

async function loadCommonPrompts() {
  let saved: CommonPromptMap | null = null
  try {
    saved = await settingApi.read<CommonPromptMap>('common-prompts')
  } catch {
    // 没配过就用内置默认
  }
  commonPrompts.value = promptsForCapability(saved, props.data.type)
}

watch(() => props.data.type, () => void loadCommonPrompts(), { immediate: true })

function toggleMenu(next: 'canvas' | 'preset' | 'common') {
  menu.value = menu.value === next ? null : next
}

function stepFont(delta: number) {
  fontSize.value = Math.min(20, Math.max(11, fontSize.value + delta))
}

function startResize(event: PointerEvent) {
  const startY = event.clientY
  const startHeight = boxHeight.value
  const onMove = (move: PointerEvent) => {
    boxHeight.value = Math.min(340, Math.max(52, startHeight + (move.clientY - startY)))
  }
  const onUp = () => {
    window.removeEventListener('pointermove', onMove)
    window.removeEventListener('pointerup', onUp)
  }
  window.addEventListener('pointermove', onMove)
  window.addEventListener('pointerup', onUp)
}

const spec = computed(() => specOf(props.data.type))
const models = computed(() => actions.modelsFor(props.data.type))
/** 下拉第一项「默认模型」背后真正生效的模型：节点指定 > 能力默认 > 第一个。 */
const defaultModel = computed(() => models.value.find((item) => item.isDefault) ?? models.value[0] ?? null)

/** 模型下拉展示名：带渠道前缀，同渠道内只显示模型名，避免不同渠道同名模型混淆。 */
function modelLabel(item: { displayName: string; channelName?: string | null }) {
  return item.channelName ? `${item.channelName} · ${item.displayName}` : item.displayName
}

const defaultModelLabel = computed(() => (defaultModel.value ? modelLabel(defaultModel.value) : ''))
const effectiveModelKey = computed(() =>
  props.data.modelKey?.trim() || defaultModel.value?.modelKey || '')
const running = computed(() => props.data.status === 'RUNNING')
const canRun = computed(() => !!props.data.prompt.trim() || !!props.data.text?.trim())
/** 纯文本节点没有生成动作，弹窗里只做编辑保存。 */
const canGenerate = computed(() => props.data.type !== 'TEXT')
/** 参考素材条：数据挂在节点上，随画布一起保存。 */
const refs = computed<ReferenceItem[]>(() => {
  if (!Array.isArray(props.data.references)) {
    props.data.references = []
  }
  return props.data.references as ReferenceItem[]
})

function mediaLabel(type: string) {
  return type === 'VIDEO' ? '视频' : type === 'AUDIO' ? '音频' : '图片'
}

function addReference(item: MediaOption) {
  if (refs.value.some((ref) => ref.url === item.url)) {
    menu.value = null
    return
  }
  refs.value.push({ id: item.id, type: item.type, url: item.url, name: item.title || '画布素材' })
  menu.value = null
  actions.commit()
  actions.notify('已加入参考素材', 'success')
}

function removeReference(index: number) {
  refs.value.splice(index, 1)
  actions.commit()
}

/** 把连线带来的关联资产一次性塞进参考素材，方便手动调顺序 / 删除。 */
function addLinkedToReferences() {
  let added = 0
  linked.value.forEach((item) => {
    if (refs.value.some((ref) => ref.url === item.url)) {
      return
    }
    refs.value.push({ id: item.id, type: item.type, url: item.url, name: item.title || '关联素材' })
    added++
  })
  if (added > 0) {
    actions.commit()
    actions.notify(`已加入 ${added} 个关联资产`, 'success')
  } else {
    actions.notify('关联资产都已在参考里', 'info')
  }
}

async function onUpload(event: Event) {
  const input = event.target as HTMLInputElement
  const files = Array.from(input.files ?? [])
  input.value = ''
  for (const file of files) {
    try {
      const asset = await assetApi.upload(file)
      refs.value.push({ id: String(asset.id), type: asset.type, url: asset.url, name: asset.name })
    } catch {
      actions.notify(`${file.name} 上传失败`, 'error')
    }
  }
  if (files.length > 0) {
    actions.commit()
  }
}

function appendPreset(text: string) {
  const current = props.data.prompt.trim()
  props.data.prompt = current ? `${current}\n${text}` : text
  menu.value = null
  actions.commit()
}

/** 通用提示词固定插入到正文最上方；切换时替换旧的通用提示词，不和原来的叠加。 */
function prependCommon(text: string) {
  let current = props.data.prompt ?? ''
  const known = [...commonPrompts.value, ...(DEFAULT_COMMON_PROMPTS[props.data.type] ?? [])]
  const previous = known.find((item) => current.startsWith(item.text))
  if (previous) {
    current = current.slice(previous.text.length).replace(/^\r?\n/, '')
  }
  props.data.prompt = current.trim() ? `${text}\n${current}` : text
  menu.value = null
  actions.commit()
}

type SelectOption = { value: string; label: string }

/** 官方目录按当前模型返回的可选项（画幅 / 清晰度 / 时长），拉取失败时为空、回退内置档位。 */
const modelOptions = ref<ModelOptions | null>(null)
let optionsSeq = 0
watch(effectiveModelKey, (key) => {
  const seq = ++optionsSeq
  if (!key) {
    modelOptions.value = null
    return
  }
  modelApi.options(key, props.data.type)
    .then((result) => { if (seq === optionsSeq) modelOptions.value = result })
    .catch(() => { if (seq === optionsSeq) modelOptions.value = null })
}, { immediate: true })

const fromProvider = (list: ModelOptionItem[]): SelectOption[] =>
  list.map((item) => ({ value: item.value, label: item.label || item.value }))

/** 画幅：优先官方 aspect_ratio，缺省回退内置 16:9 / 9:16 / 1:1（值同时作为发给模型的 size）。 */
const ratioOptions = computed<SelectOption[]>(() => {
  const provider = fromProvider(modelOptions.value?.ratios ?? [])
  if (provider.length) {
    // 官方给的是比例（如 16:9），节点 size 仍用像素值，映射常用比例到默认像素。
    return provider.map((item) => ({ value: pixelForRatio(item.value), label: item.label }))
  }
  if (props.data.type === 'VIDEO') {
    return [
      { value: '1280x720', label: '16:9 · 720P' },
      { value: '720x1280', label: '9:16 · 竖屏' },
      { value: '1024x1024', label: '1:1 · 方形' }
    ]
  }
  if (props.data.type === 'IMAGE') {
    return [
      { value: '1792x1024', label: '16:9 · 横版' },
      { value: '1024x1792', label: '9:16 · 竖版' },
      { value: '1024x1024', label: '1:1 · 方形' }
    ]
  }
  return []
})

function pixelForRatio(ratio: string): string {
  const map: Record<string, string> = {
    '16:9': props.data.type === 'VIDEO' ? '1280x720' : '1792x1024',
    '9:16': props.data.type === 'VIDEO' ? '720x1280' : '1024x1792',
    '1:1': '1024x1024',
    '4:3': '1024x768',
    '3:4': '768x1024',
    '21:9': '1792x768'
  }
  return map[ratio] ?? ratio
}

const sizeValue = computed(() => {
  const current = String(props.data.size || '')
  return ratioOptions.value.some((item) => item.value === current) ? current : ratioOptions.value[0]?.value ?? ''
})

function setSize(event: Event) {
  const size = (event.target as HTMLSelectElement).value
  props.data.size = size
  props.data.ratio = ratioForPixels(size)
  actions.syncNodeRatio(props.nodeKey, size)
  actions.commit()
}

/** 清晰度：优先官方 resolution/size 档位，回退内置按类型的固定档。 */
const qualityOptions = computed<SelectOption[]>(() => {
  const provider = fromProvider(modelOptions.value?.qualities ?? [])
  if (provider.length) {
    return provider
  }
  switch (props.data.type) {
    case 'IMAGE':
      return ['1K', '2K', '4K'].map((v) => ({ value: v, label: v }))
    case 'VIDEO':
      return ['480P', '720P', '1080P', '4K'].map((v) => ({ value: v, label: v }))
    case 'AUDIO':
      return ['标准', '高清'].map((v) => ({ value: v, label: v }))
    default:
      return []
  }
})

const qualityValue = computed(() => {
  const list = qualityOptions.value
  const current = String(props.data.quality ?? '')
  return list.some((item) => item.value === current) ? current : list[0]?.value ?? ''
})

function setQuality(event: Event) {
  props.data.quality = (event.target as HTMLSelectElement).value
  actions.commit()
}

/** 时长：优先官方 duration 枚举（4~30s），回退内置常用档。 */
const durationOptions = computed<SelectOption[]>(() => {
  const provider = fromProvider(modelOptions.value?.durations ?? [])
  if (provider.length) {
    return provider.map((item) => ({ value: item.value, label: `${item.value}s` }))
  }
  return ['4', '5', '8', '10', '30'].map((v) => ({ value: v, label: `${v}s` }))
})

const durationValue = computed(() => {
  const list = durationOptions.value
  const current = String(props.data.duration ?? '')
  return list.some((item) => item.value === current) ? current : list[0]?.value ?? ''
})

function setDuration(event: Event) {
  props.data.duration = (event.target as HTMLSelectElement).value
  actions.commit()
}

const countUnit = computed(() =>
  props.data.type === 'IMAGE' ? '张' : props.data.type === 'AUDIO' ? '条' : props.data.type === 'VIDEO' ? '个' : '次'
)

/** 估价按当前模型 + 配置实时计算：服务商给出实时价时优先用它，否则回退本地估算。 */
const estimate = ref<{ amount: number; source: string; detail: string } | null>(null)
const estimating = ref(false)
let estimateTimer: ReturnType<typeof setTimeout> | null = null

const estimateKey = computed(() => JSON.stringify({
  // 模型列表异步加载，加载完成后要重估一次，避免落到「未找到模型所属渠道」的本地估算。
  modelCount: models.value.length,
  type: props.data.type,
  modelKey: props.data.modelKey,
  size: props.data.size,
  quality: props.data.quality,
  count: props.data.count,
  duration: props.data.duration,
  references: (props.data.references ?? []).map((item) => item.url)
}))

async function loadEstimate() {
  const modelKey = effectiveModelKey.value
  const chosen = models.value.find((item) => item.modelKey === modelKey)
  const size = props.data.size ?? ''
  estimating.value = true
  try {
    estimate.value = await modelApi.estimate({
      channelId: chosen?.channelId,
      modelKey,
      capability: props.data.type,
      params: {
        size,
        quality: props.data.quality,
        count: props.data.count,
        duration: props.data.duration,
        ratio: size === '720x1280' ? '9:16' : size === '1024x1024' ? '1:1' : '16:9',
        references: (props.data.references ?? []).map((item) => item.url)
      }
    })
  } catch {
    estimate.value = null
  } finally {
    estimating.value = false
  }
}

watch(estimateKey, () => {
  if (estimateTimer) clearTimeout(estimateTimer)
  estimateTimer = setTimeout(loadEstimate, 260)
}, { immediate: true })

onBeforeUnmount(() => {
  if (estimateTimer) clearTimeout(estimateTimer)
})

const cost = computed(() => {
  if (estimate.value) return estimate.value.amount
  const count = Number(props.data.count || 1) || 1
  const base = props.data.type === 'VIDEO' ? 600 : props.data.type === 'IMAGE' ? 5 : props.data.type === 'AUDIO' ? 10 : 1
  return base * count
})

const costText = computed(() => {
  const value = cost.value
  return estimating.value ? '…' : Number.isInteger(value) ? String(value) : value.toFixed(2)
})

const placeholder = computed(() => {
  switch (props.data.type) {
    case 'IMAGE':
      return '描述你想要生成的画面，@ 引用素材'
    case 'VIDEO':
      return '描述镜头运动、主体动作与光线氛围，@ 引用素材'
    case 'AUDIO':
      return '写下要配音的台词或旁白'
    case 'SCRIPT':
      return '写整体要求：题材、人物、集数、每镜时长'
    case 'TEXT':
      return spec.value.placeholder || '写下文本内容'
    default:
      return spec.value.placeholder || '描述你想生成的内容'
  }
})

function run() {
  if (running.value) {
    actions.cancel(props.nodeKey)
    return
  }
  if (!canRun.value) {
    actions.notify('先写点提示词再生成', 'info')
    return
  }
  actions.generate(props.nodeKey)
}
</script>

<style scoped>
.prompt-bar {
  position: absolute;
  z-index: 11;
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding: 10px 12px 11px;
  border: 1px solid var(--cv-node-border);
  border-radius: 16px;
  background: var(--cv-popover);
  box-shadow: 0 22px 52px rgba(0, 0, 0, 0.46);
  backdrop-filter: blur(20px);
  color: var(--cv-text);
}

.prompt-bar.running {
  border-color: color-mix(in srgb, var(--cv-accent) 55%, transparent);
}

/* ---------- 第一排：素材入口 ---------- */
.pb-head {
  display: flex;
  align-items: center;
  gap: 6px;
  min-height: 28px;
}

.chip {
  display: inline-flex;
  height: 28px;
  align-items: center;
  gap: 5px;
  padding: 0 9px;
  border: 1px solid var(--cv-node-border);
  border-radius: 8px;
  background: var(--cv-surface);
  color: var(--cv-muted);
  font-family: inherit;
  font-size: 11.5px;
  white-space: nowrap;
  cursor: pointer;
}

.chip:hover,
.chip.on {
  border-color: color-mix(in srgb, var(--cv-accent) 55%, transparent);
  color: var(--cv-text);
}

.chip.up {
  cursor: pointer;
}

.chip .caret {
  opacity: 0.55;
}

.dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--cv-accent);
}

.head-right {
  display: flex;
  align-items: center;
  gap: 2px;
  margin-left: auto;
}

.menu-wrap {
  position: relative;
}

.pb-pop {
  position: absolute;
  z-index: 30;
  top: 34px;
  left: 0;
  width: 268px;
  max-height: 250px;
  overflow: auto;
  padding: 7px;
  border: 1px solid var(--cv-node-border);
  border-radius: 11px;
  background: var(--cv-popover);
  box-shadow: 0 18px 40px rgba(0, 0, 0, 0.5);
}

.preset-pop {
  width: 300px;
}

.common-pop {
  width: 340px;
}

.common-pop .pop-item.col small {
  display: -webkit-box;
  overflow: hidden;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
}

.pop-title {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 3px 6px 7px;
  color: var(--cv-faint);
  font-size: 10.5px;
}

.pop-title em {
  padding: 0 5px;
  border-radius: 5px;
  background: var(--cv-surface-3);
  font-style: normal;
}

.pop-item {
  display: flex;
  width: 100%;
  align-items: center;
  gap: 8px;
  padding: 5px;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: var(--cv-text);
  font-family: inherit;
  font-size: 11.5px;
  text-align: left;
  cursor: pointer;
}

.pop-item:hover {
  background: var(--cv-surface-3);
}

.pop-item.col {
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
}

.pop-item.col small {
  color: var(--cv-faint);
  font-size: 10.5px;
  line-height: 1.5;
}

.pop-item img,
.pop-ph {
  width: 34px;
  height: 34px;
  flex: 0 0 auto;
  border-radius: 5px;
  object-fit: cover;
}

.pop-ph {
  display: grid;
  place-items: center;
  background: var(--cv-surface-3);
  color: var(--cv-muted);
}

.pop-name {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.pop-type,
.pop-empty {
  color: var(--cv-faint);
  font-size: 10.5px;
}

.pop-empty {
  padding: 12px 6px;
  text-align: center;
}

.ghost {
  display: grid;
  width: 26px;
  height: 26px;
  place-items: center;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: var(--cv-muted);
  cursor: pointer;
}

.ghost:hover {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.font-ctl {
  display: inline-flex;
  align-items: center;
  gap: 1px;
  height: 26px;
  padding: 0 3px;
  border-radius: 7px;
  color: var(--cv-faint);
}

.font-ctl b {
  width: 16px;
  color: var(--cv-muted);
  font-size: 11px;
  font-weight: 500;
  text-align: center;
}

.font-ctl button {
  width: 18px;
  height: 18px;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--cv-muted);
  font-size: 12px;
  line-height: 1;
  cursor: pointer;
}

.font-ctl button:hover {
  background: var(--cv-surface-3);
}

/* ---------- 关联资产条 ---------- */
.pb-linked {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  padding: 5px 6px 5px 8px;
  border: 1px dashed var(--cv-node-border);
  border-radius: 9px;
  background: var(--cv-surface);
}

.linked-tip {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  flex: 0 0 auto;
  color: var(--cv-muted);
  font-size: 10.5px;
  white-space: nowrap;
}

.linked-tip em {
  min-width: 14px;
  padding: 0 3px;
  border-radius: 5px;
  background: var(--cv-surface-3);
  color: var(--cv-text);
  font-size: 9.5px;
  font-style: normal;
  line-height: 14px;
  text-align: center;
}

.linked-list {
  display: flex;
  flex: 1;
  min-width: 0;
  align-items: center;
  gap: 6px;
  overflow-x: auto;
}

.linked-chip {
  display: inline-flex;
  height: 30px;
  max-width: 148px;
  flex: 0 0 auto;
  align-items: center;
  gap: 5px;
  padding: 2px 8px 2px 2px;
  border: 1px solid var(--cv-node-border);
  border-radius: 7px;
  background: var(--cv-node);
  color: var(--cv-text);
  font-family: inherit;
  font-size: 10.5px;
  cursor: pointer;
}

.linked-chip:hover {
  border-color: var(--cv-accent);
}

.linked-chip img,
.linked-chip video,
.linked-ph {
  width: 29px;
  height: 24px;
  flex: 0 0 auto;
  border-radius: 5px;
  object-fit: cover;
  background: var(--cv-surface-3);
}

.linked-ph {
  display: grid;
  place-items: center;
  color: var(--cv-muted);
}

.linked-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.linked-add {
  flex: 0 0 auto;
  height: 24px;
  padding: 0 8px;
  border: 1px solid var(--cv-node-border);
  border-radius: 6px;
  background: transparent;
  color: var(--cv-muted);
  font-family: inherit;
  font-size: 10.5px;
  cursor: pointer;
}

.linked-add:hover {
  border-color: var(--cv-accent);
  color: var(--cv-text);
}

/* ---------- 参考素材条 ---------- */
.pb-refs {
  display: flex;
  min-height: 50px;
  align-items: center;
  gap: 7px;
  overflow-x: auto;
  padding-bottom: 2px;
}

.ref-chip {
  position: relative;
  width: 56px;
  height: 48px;
  flex: 0 0 auto;
  overflow: hidden;
  border: 1px solid var(--cv-node-border);
  border-radius: 8px;
  background: var(--cv-surface);
}

.ref-chip img,
.ref-chip video,
.ref-ph {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.ref-ph {
  display: grid;
  place-items: center;
  color: var(--cv-muted);
}

.ref-chip em {
  position: absolute;
  top: 2px;
  left: 3px;
  min-width: 13px;
  padding: 0 2px;
  border-radius: 4px;
  background: rgba(0, 0, 0, 0.62);
  color: #fff;
  font-size: 10px;
  font-style: normal;
  line-height: 14px;
  text-align: center;
}

.ref-kind {
  position: absolute;
  right: 2px;
  bottom: 2px;
  padding: 0 3px;
  border-radius: 3px;
  background: rgba(0, 0, 0, 0.6);
  color: #e8ecf4;
  font-size: 9px;
  line-height: 13px;
}

.ref-chip button {
  position: absolute;
  top: 2px;
  right: 2px;
  display: none;
  width: 15px;
  height: 15px;
  place-items: center;
  border: 0;
  border-radius: 4px;
  background: rgba(0, 0, 0, 0.72);
  color: #fff;
  cursor: pointer;
}

.ref-chip:hover button {
  display: grid;
}

.ref-add {
  display: flex;
  background: var(--cv-surface);
  width: 74px;
  height: 48px;
  flex: 0 0 auto;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 2px;
  border: 1px dashed var(--cv-node-border);
  border-radius: 8px;
  background: transparent;
  color: var(--cv-muted);
  font-family: inherit;
  font-size: 10px;
  cursor: pointer;
}

.ref-add:hover {
  border-color: var(--cv-accent);
  color: var(--cv-text);
}

.ref-tip {
  color: var(--cv-faint);
  font-size: 10.5px;
  white-space: nowrap;
}

/* ---------- 提示词 ---------- */
.pb-input {
  width: 100%;
  padding: 8px 10px;
  border: 0;
  border-radius: 10px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font-family: inherit;
  line-height: 1.6;
  resize: none;
  outline: none;
}

.pb-input::placeholder {
  color: var(--cv-faint);
}

.pb-input:focus {
  background: var(--cv-surface-2);
}

.pb-grip {
  display: grid;
  height: 9px;
  place-items: center;
  cursor: ns-resize;
}

.pb-grip i {
  width: 44px;
  height: 3px;
  border-radius: 2px;
  background: var(--cv-node-border);
}

/* ---------- 配置项：不再藏在右侧面板 ---------- */
.pb-config {
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding-top: 7px;
  border-top: 1px solid var(--cv-divider);
}

.cfg-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px;
}

.cfg {
  display: inline-flex;
  height: 28px;
  max-width: 190px;
  align-items: center;
  gap: 4px;
  padding: 0 7px;
  border: 1px solid var(--cv-node-border);
  border-radius: 8px;
  background: var(--cv-surface);
  color: var(--cv-muted);
  font-size: 11px;
}

.cfg:hover {
  border-color: color-mix(in srgb, var(--cv-accent) 45%, transparent);
}

.cfg select {
  min-width: 0;
  max-width: 150px;
  height: 26px;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--cv-text);
  font-family: inherit;
  font-size: 11px;
  outline: none;
  appearance: none;
  cursor: pointer;
  text-overflow: ellipsis;
}

.cfg select option {
  background: #1b1e25;
  color: #e8ecf4;
}

.cfg select:disabled {
  color: var(--cv-faint);
  cursor: not-allowed;
}

.cfg .caret {
  flex: 0 0 auto;
  opacity: 0.5;
  pointer-events: none;
}

.cfg-text {
  color: var(--cv-faint);
  font-size: 10px;
  white-space: nowrap;
}

.model-cfg {
  border-color: color-mix(in srgb, var(--cv-accent) 32%, var(--cv-node-border));
  color: var(--cv-accent);
  font-weight: 600;
}

.cfg-line .send {
  margin-left: auto;
}

.send {
  display: inline-flex;
  height: 30px;
  align-items: center;
  gap: 5px;
  padding: 0 11px;
  border: 0;
  border-radius: 9px;
  background: var(--cv-accent);
  color: #fff;
  font-family: inherit;
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
}

.send em {
  padding-left: 5px;
  border-left: 1px solid rgba(255, 255, 255, 0.28);
  font-size: 10.5px;
  font-style: normal;
}

.send:hover:not(:disabled) {
  filter: brightness(1.08);
}

.send:disabled {
  background: var(--cv-surface-3);
  color: var(--cv-faint);
  cursor: not-allowed;
}

.send.stop {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}
</style>

<style>
/* 提示词放大编辑弹窗：挂到 body 上，不能用 scoped。 */
.prompt-editor-dialog {
  border-radius: 14px;
}

.prompt-editor-dialog .el-dialog__header {
  margin: 0;
  padding: 14px 18px 10px;
  border-bottom: 1px solid var(--cv-divider);
}

.prompt-editor-dialog .el-dialog__body {
  padding: 14px 18px 6px;
}

.prompt-editor-dialog .el-dialog__footer {
  padding: 0 18px 14px;
}

.pe-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.pe-title {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--cv-text);
}

.pe-head-right {
  display: inline-flex;
  align-items: center;
  gap: 10px;
}

.pe-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.pe-input {
  width: 100%;
  min-height: 46vh;
  padding: 14px 16px;
  border: 1px solid var(--cv-node-border);
  border-radius: 10px;
  background: var(--cv-surface-2);
  color: var(--cv-text);
  line-height: 1.7;
  font-family: inherit;
  resize: vertical;
  outline: none;
  transition: border-color 0.15s ease, box-shadow 0.15s ease;
}

.pe-input:focus {
  border-color: var(--cv-accent);
  box-shadow: 0 0 0 3px var(--cv-accent-soft, rgba(139, 124, 246, 0.16));
}

.pe-input::placeholder {
  color: var(--cv-faint);
}

.pe-quick {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 7px;
}

.pe-quick-label {
  font-size: 11.5px;
  color: var(--cv-faint);
  margin-right: 2px;
}

.pe-chip {
  padding: 4px 10px;
  border: 1px solid var(--cv-node-border);
  border-radius: 999px;
  background: var(--cv-surface-2);
  color: var(--cv-text-dim, var(--cv-text));
  font-size: 11.5px;
  cursor: pointer;
  transition: border-color 0.12s ease, background 0.12s ease, color 0.12s ease;
}

.pe-chip:hover {
  border-color: var(--cv-accent-line);
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.pe-chip.preset {
  opacity: 0.82;
}

.pe-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.pe-hint {
  font-size: 11.5px;
  color: var(--cv-faint);
}

.pe-send {
  display: inline-flex;
  height: 34px;
  align-items: center;
  gap: 6px;
  padding: 0 14px;
  border: 0;
  border-radius: 9px;
  background: var(--cv-accent);
  color: #fff;
  font-family: inherit;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
}

.pe-send em {
  padding-left: 6px;
  border-left: 1px solid rgba(255, 255, 255, 0.28);
  font-size: 11px;
  font-style: normal;
}

.pe-send:hover:not(:disabled) {
  filter: brightness(1.08);
}

.pe-send:disabled {
  background: var(--cv-surface-3);
  color: var(--cv-faint);
  cursor: not-allowed;
}

.pe-send.stop {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

/* 弹窗 header 里的字号控件沿用浮条样式（同在 body 上，需补一份） */
.prompt-editor-dialog .font-ctl {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  height: 26px;
  padding: 0 4px;
  border: 1px solid var(--cv-node-border);
  border-radius: 7px;
  background: var(--cv-surface-2);
}

.prompt-editor-dialog .font-ctl button {
  width: 18px;
  height: 20px;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--cv-text-dim, var(--cv-text));
  font-size: 12px;
  line-height: 1;
  cursor: pointer;
}

.prompt-editor-dialog .font-ctl button:hover {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.prompt-editor-dialog .font-ctl b {
  min-width: 18px;
  color: var(--cv-text-dim, var(--cv-text));
  font-size: 11px;
  font-weight: 600;
  text-align: center;
}

.prompt-editor-dialog .ghost.icon {
  display: inline-grid;
  width: 26px;
  height: 26px;
  place-items: center;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: var(--cv-text-dim, var(--cv-text));
  cursor: pointer;
}

.prompt-editor-dialog .ghost.icon:hover {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}
</style>
