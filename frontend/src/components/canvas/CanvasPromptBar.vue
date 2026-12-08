<template>
  <div v-if="editorOpen" class="pb-backdrop" @click="closeEditor" />
  <div
    class="prompt-bar"
    :class="{ running, 'as-dialog': editorOpen }"
    :style="editorOpen ? undefined : { left: `${left}px`, top: `${top}px`, width: `${width}px` }"
    @pointerdown.stop
    @wheel.stop
    @keydown.esc.stop="onEditorEscape"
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
          <p class="pop-title">插入到光标所在位置，前后自动换行</p>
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
        <button
          type="button"
          class="ghost icon"
          :title="editorOpen ? '收起为浮条' : '放大编辑'"
          @click="toggleEditor"
        >
          <el-icon :size="13"><FullScreen /></el-icon>
        </button>
        <button
          type="button"
          class="ghost icon"
          :title="editorOpen ? '关闭（Esc）' : '关闭（Esc）'"
          @click="editorOpen ? closeEditor() : $emit('close')"
        >
          <el-icon :size="13"><Close /></el-icon>
        </button>
      </div>
    </div>

    <!-- 参考素材条：有参考时才出现，没有连接/引用时不占位 -->
    <div v-if="displayRefs.length > 0" class="pb-refs">
      <article
        v-for="(item, index) in displayRefs"
        :key="`${item.id}-${index}`"
        class="ref-chip"
        :class="{ 'ref-hot': hoverChipUrl && item.url === hoverChipUrl }"
        :title="item.name || (item.type === 'IMAGE' ? '点击放大查看' : '点击播放')"
      >
        <img
          v-if="item.type === 'IMAGE'"
          :src="previewUrl(item.url, 128)"
          alt=""
          class="zoomable"
          @click.stop="emit('preview', item)"
        />
        <video
          v-else-if="item.type === 'VIDEO'"
          :src="item.url"
          preload="metadata"
          @click.stop="emit('preview', item)"
        />
        <span v-else class="ref-ph" @click.stop="emit('preview', item)">
          <el-icon :size="16"><Headset /></el-icon>
        </span>
        <em>{{ index + 1 }}</em>
        <span v-if="item.linked" class="ref-linked-tag">关联</span>
        <span class="ref-kind">{{ mediaLabel(item.type) }}</span>
        <button
          v-if="!item.linked"
          type="button"
          title="移除参考"
          @click.stop="removeReference(item.refIndex)"
        >
          <el-icon :size="10"><Close /></el-icon>
        </button>
      </article>
      <span class="ref-tip">共 {{ displayRefs.length }} 个 · 提示词里可用 @ 引用</span>
    </div>

    <div class="pb-input-wrap">
    <div
      ref="editorBoxRef"
      class="pb-input rich-input"
      contenteditable="true"
      spellcheck="false"
      :data-placeholder="placeholder"
      :style="
        editorOpen
          ? { fontSize: `${editorFontSize}px`, height: '64vh' }
          : { fontSize: `${fontSize}px`, height: `${boxHeight}px` }
      "
      @input="onRichInput"
      @pointerover="onEditorPointerOver"
      @pointerout="onEditorPointerOut"
      @blur="onPromptBlur"
      @keydown="onRichKeydown"
      @keydown.esc.stop="onEditorEscape"
      @keydown.stop
      @paste.prevent="onRichPaste"
    />

    <!-- @ 引用：优先列已连接的资产，没有连接时列画布上的节点 -->
    <div
      v-if="mentionOpen && mentionWhere === 'bar'"
      class="pb-mention"
      :style="editorOpen && mentionPos ? { left: `${mentionPos.left}px`, top: `${mentionPos.top}px`, maxHeight: `${mentionPos.maxHeight}px` } : undefined"
      @pointerdown.stop.prevent
      @wheel.stop
    >
      <div class="pm-search">
        <el-icon :size="13"><Search /></el-icon>
        <input v-model="mentionQuery" placeholder="搜索节点、素材" @input="mentionIndex = 0" />
      </div>
      <div class="pm-list">
        <template v-for="group in mentionGroups" :key="group.label">
          <p class="pm-group">{{ group.label }} <em>{{ group.items.length }}</em></p>
          <button
            v-for="item in group.items"
            :key="item.id"
            type="button"
            class="pm-item"
            :class="{ on: mentionFlat.indexOf(item) === mentionIndex }"
            @click="pickMention(item)"
          >
            <img v-if="item.type === 'IMAGE'" :src="previewUrl(item.url, 128)" alt="" />
            <span v-else class="pm-ph">
              <el-icon :size="13"><component :is="item.type === 'VIDEO' ? VideoCamera : Headset" /></el-icon>
            </span>
            <span class="pm-name">{{ item.title || '未命名素材' }}</span>
            <span v-if="group.label === '已连接'" class="pm-tag">已连接</span>
          </button>
        </template>
        <p v-if="!mentionFlat.length" class="pm-empty">没有匹配的素材</p>
      </div>
    </div>
    </div>

    <div class="pb-grip" title="上下拖动调整输入框高度" @pointerdown.prevent="startResize"><i /></div>

    <!-- 配置项全部平铺：模型、画幅、清晰度、数量、时长、音色、格式 -->
    <div class="pb-config">
      <div class="cfg-line">
        <div class="model-pick">
          <button
            type="button"
            class="cfg model-btn"
            :class="{ open: modelOpen }"
            :disabled="!models.length"
            title="本次生成使用的模型"
            @click.stop="toggleModelPanel"
          >
            <el-icon :size="13"><Histogram /></el-icon>
            <span class="model-name">
              <span v-if="modelButtonBadge" class="model-badge" :title="modelButtonGroup">{{ modelButtonBadge }}</span>
              {{ modelButtonName }}
            </span>
            <el-icon :size="10" class="caret"><ArrowDown /></el-icon>
          </button>

          <div v-if="modelOpen" class="model-pop" @pointerdown.stop>
            <button type="button" class="mp-head" @click="modelGroupMode = !modelGroupMode">
              <span>{{ modelGroupMode ? '默认供应商' : '供应商' }}</span>
              <span class="mp-head-right">
                {{ modelGroupMode ? '' : activeGroupName }}
                <el-icon :size="11"><ArrowRight /></el-icon>
              </span>
            </button>

            <div v-if="modelGroupMode" class="mp-list">
              <button
                v-for="group in modelGroups"
                :key="group.name"
                type="button"
                :class="{ on: group.name === activeGroupName }"
                @click="pickGroup(group.name)"
              >
                <span>{{ group.name }}</span>
                <span class="mp-count">{{ group.items.length }}</span>
              </button>
            </div>
            <div v-else class="mp-list">
              <button
                v-for="item in activeGroupModels"
                :key="item.id"
                type="button"
                :class="{ on: item.modelKey === data.modelKey }"
                @click="pickModel(item)"
              >
                <span class="mp-name">{{ splitModel(item).name }}</span>
                <el-icon v-if="item.modelKey === data.modelKey" :size="12"><Check /></el-icon>
              </button>
              <p v-if="!activeGroupModels.length" class="mp-empty">这个供应商下还没有可用模型</p>
            </div>
          </div>
        </div>

        <label v-if="data.type === 'VIDEO'" class="cfg" :title="`参考素材的介入方式（该模型最多 ${maxImagesHint} 张参考图）`">
          <el-icon :size="12"><Collection /></el-icon>
          <select v-model="data.referenceMode" @change="actions.commit()">
            <option v-for="item in modeOptions" :key="item.value" :value="item.value">{{ item.label }}</option>
          </select>
          <el-icon :size="10" class="caret"><ArrowDown /></el-icon>
        </label>

        <div class="cfg-pill-wrap">
          <button
            type="button"
            class="cfg-pill"
            :class="{ open: cfgOpen }"
            title="生成参数"
            @click.stop="cfgOpen = !cfgOpen"
          >
            <span class="pill-shape" :style="shapeStyle(ratioLabel, String(data.size || ''), 14)" />
            <span>{{ ratioLabel }}</span>
            <i class="pill-sep" />
            <span>{{ qualityLabel }}</span>
            <template v-if="data.type === 'VIDEO'">
              <i class="pill-sep" />
              <span>{{ durationNumber }}s</span>
            </template>
            <i class="pill-sep" />
            <span>{{ countLabel }}</span>
            <el-icon :size="10" class="caret"><ArrowDown /></el-icon>
          </button>

          <div v-if="cfgOpen" class="cfg-pop" @pointerdown.stop>
            <p class="cfp-label">比例</p>
            <div class="cfp-ratios">
              <button
                v-for="item in ratioOptions"
                :key="item.value"
                type="button"
                :class="{ on: sizeValue === item.value }"
                @click="pickRatio(item.value)"
              >
                <span class="cfp-shape-box">
                  <span class="cfp-shape" :style="shapeStyle(item.label, item.value)" />
                </span>
                <em>{{ item.label }}</em>
              </button>
            </div>

            <p class="cfp-label">清晰度</p>
            <div class="cfp-grid two">
              <button
                v-for="item in qualityOptions"
                :key="item.value"
                type="button"
                :class="{ on: qualityValue === item.value }"
                @click="pickQuality(item.value)"
              >
                {{ item.label }}
              </button>
            </div>

            <template v-if="data.type === 'VIDEO'">
              <p class="cfp-label">视频时长 <em>{{ durationNumber }}s</em></p>
              <input
                class="cfp-range"
                type="range"
                :min="durationRange.min"
                :max="durationRange.max"
                step="1"
                :value="durationNumber"
                @input="setDurationNumber"
              />

              <p class="cfp-label">生成音频</p>
              <div class="cfp-grid two">
                <button type="button" :class="{ on: data.generateAudio !== 'off' }" @click="setGenerateAudio('on')">开启</button>
                <button type="button" :class="{ on: data.generateAudio === 'off' }" @click="setGenerateAudio('off')">关闭</button>
              </div>
            </template>

            <p class="cfp-label">生成数量</p>
            <div class="cfp-grid three">
              <button
                v-for="item in [1, 2, 4]"
                :key="item"
                type="button"
                :class="{ on: Number(data.count || 1) === item }"
                @click="setCount(item)"
              >
                {{ item }}{{ countUnit }}
              </button>
            </div>
          </div>
        </div>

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

  </div>
</template>

<script setup lang="ts">
import { computed, inject, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  Aim,
  ArrowDown,
  ArrowRight,
  Check,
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
  Search,
  Tickets,
  VideoCamera,
  VideoPlay
} from '@element-plus/icons-vue'
import { assetApi, modelApi, settingApi } from '@/api'
import type { ModelOptionItem, ModelOptions, ModelView } from '@/api/types'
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
  /** 素材 url → 被引用次数：@ 面板按「常用」优先排序 */
  usageCounts?: Record<string, number>
  /** 连线连接到当前节点的上游媒体，展示为「关联资产」 */
  linkedAssets?: MediaOption[]
}>()

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'toggle-pick'): void
  (e: 'update:editorOpen', value: boolean): void
  (e: 'preview', item: { id: string; type: string; url: string; name?: string }): void
  /** 文本里某张图的所有 @ 引用都删掉了，父组件才能断开它的连线 */
  (e: 'release-ref', name: string): void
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
const usageCounts = computed(() => props.usageCounts ?? {})
function usageOf(item: MediaOption) {
  return usageCounts.value[item.url] ?? 0
}
const linked = computed(() => props.linkedAssets ?? [])

// 一处引用删除不断线；同一张图的 @ 引用全部删掉才通知父组件断开
watch(
  () => String(props.data?.prompt ?? ''),
  (text, prev) => {
    const before = String(prev ?? '')
    for (const item of linked.value) {
      const name = String(item.title ?? '').replace(/^[^·]*·\\s*/, '').trim()
      if (!name) {
        continue
      }
      const count = (value: string) => value.split(`@${name}`).length - 1
      if (count(before) > 0 && count(text) === 0) {
        emit('release-ref', name)
      }
    }
  }
)

/** 放大编辑弹窗：独立大输入区，不再把画布上的小浮条撑高。 */
/** 弹窗里字大一点更好读，跟浮条字号联动但放大 3px。 */
const editorFontSize = computed(() => Math.min(24, fontSize.value + 3))
/**
 * 弹窗编辑的字段随节点类型走：分镜结果编辑分镜提示词（data.prompt），
 * 普通 TEXT 节点编辑正文（data.text），其余节点编辑提示词（data.prompt）。
 */
const storyboardNode = computed(() => String(props.data.studioRole ?? '') === 'storyboard')
const editorText = computed({
  get: () =>
    storyboardNode.value
      ? props.data.prompt ?? ''
      : props.data.type === 'TEXT'
        ? props.data.text ?? ''
        : props.data.prompt ?? '',
  set: (value: string) => {
    if (storyboardNode.value) {
      props.data.prompt = value
    } else if (props.data.type === 'TEXT') {
      props.data.text = value
    } else {
      props.data.prompt = value
    }
  }
})

function openEditor() {
  // 放大后不再需要浮条上的下拉状态
  menu.value = null
  emit('update:editorOpen', true)
  nextTick(() => focusEditor())
}

function toggleEditor() {
  if (props.editorOpen) {
    closeEditor()
  } else {
    openEditor()
  }
}

/** 放大态按 Esc 收回浮条，不冒泡到画布（否则会顺手清掉选区）。 */
function onEditorEscape(event: KeyboardEvent) {
  if (!props.editorOpen) {
    return
  }
  event.preventDefault()
  event.stopPropagation()
  closeEditor()
}

function closeEditor() {
  emit('update:editorOpen', false)
}

function focusEditor() {
  const el = editorBoxRef.value
  if (!el) {
    return
  }
  el.focus()
  const range = document.createRange()
  range.selectNodeContents(el)
  range.collapse(false)
  const sel = window.getSelection()
  sel?.removeAllRanges()
  sel?.addRange(range)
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

/* ---------- @ 引用面板：已连接优先，其次画布节点 ---------- */
const mentionOpen = ref(false)
const mentionQuery = ref('')
const mentionIndex = ref(0)
const mentionWhere = ref<'bar' | 'editor'>('bar')

const mentionGroups = computed(() => {
  const query = mentionQuery.value.trim().toLowerCase()
  const linkedIds = new Set(linked.value.map((item) => item.id))
  const hit = (item: MediaOption) => !query || (item.title || '').toLowerCase().includes(query)
  const connected = linked.value.filter(hit)
  const rest = mediaNodes.value.filter((item) => !linkedIds.has(item.id) && hit(item))
  // 画布节点按类型分组：音频/视频数量少又难找，排在图片前面，
  // 否则搜一个角色名，几十张图片会把那一两条音频压到列表最底部。
  // @ 候选全部来自项目资产，按类型分组展示
  // 常用：按被引用次数从多到少，排在本节点关联之后
  const sorted = [...rest].sort((a, b) => usageOf(b) - usageOf(a))
  const favorite = sorted.filter((item) => usageOf(item) > 0).slice(0, 8)
  const favoriteIds = new Set(favorite.map((item) => item.id))
  const groups = [
    // 本节点已经关联的资产（连线上游 / 已在参考里）优先显示
    { label: '本节点关联', items: connected },
    { label: '常用', items: favorite },
    { label: '画布音频', items: sorted.filter((item) => !favoriteIds.has(item.id) && item.type === 'AUDIO') },
    { label: '画布视频', items: sorted.filter((item) => !favoriteIds.has(item.id) && item.type === 'VIDEO') },
    { label: '画布图片', items: sorted.filter((item) => !favoriteIds.has(item.id) && item.type === 'IMAGE') }
  ]
  return groups.filter((group) => group.items.length > 0)
})

/** 键盘上下移动用的扁平列表（跨分组）。 */
const mentionFlat = computed(() => mentionGroups.value.flatMap((group) => group.items))

/* ---------- 富文本输入：@素材渲染成带缩略图的 chip ---------- */
const editorBoxRef = ref<HTMLElement | null>(null)
/** DOM 内部回写数据时不要再重建一次，否则光标会跳。 */
let internalEdit = false

/** 标题 → 素材，用来把纯文本里的 @标题 还原成 chip。 */
const titleIndex = computed(() => {
  const map = new Map<string, MediaOption>()
  const push = (item: { id: string; type: string; url: string; title?: string; name?: string }) => {
    const title = String(item.title ?? item.name ?? '').trim()
    if (title && item.url) {
      map.set(title, { id: item.id, type: item.type, url: item.url, title })
    }
  }
  refs.value.forEach((item) => push({ id: item.id, type: item.type, url: item.url, name: item.name }))
  linked.value.forEach(push)
  mediaNodes.value.forEach(push)
  return map
})

/**
 * 素材 id → 引用对象：@[ref:<id>] token 靠它还原成 chip。
 * 标题会改名、会重名，id 不会。
 */
const idIndex = computed(() => {
  const map = new Map<string, MediaOption>()
  const push = (item: { id: string; type: string; url: string; title?: string; name?: string }) => {
    const title = String(item.title ?? item.name ?? '').trim()
    if (item.id && item.url) {
      map.set(item.id, { id: item.id, type: item.type, url: item.url, title })
    }
  }
  refs.value.forEach((item) => push({ id: item.id, type: item.type, url: item.url, name: item.name }))
  linked.value.forEach(push)
  mediaNodes.value.forEach(push)
  return map
})

/** 素材标题按长度从长到短：@ 后面优先认最长的那个（「赵宏山办公室」先于「赵宏山」）。 */
/** 素材 url → 素材：引用 token 用 url（改名/同名都不影响）。 */
const urlIndex = computed(() => {
  const map = new Map<string, MediaOption>()
  const push = (item: { id: string; type: string; url: string; title?: string; name?: string }) => {
    const title = String(item.title ?? item.name ?? '').trim()
    if (item.url) {
      map.set(item.url, { id: item.id, type: item.type, url: item.url, title })
    }
  }
  refs.value.forEach((item) => push({ id: item.id, type: item.type, url: item.url, name: item.name }))
  linked.value.forEach(push)
  mediaNodes.value.forEach(push)
  return map
})

const mentionTitles = computed(() => [...titleIndex.value.keys()].sort((a, b) => b.length - a.length))

/**
 * chip 左侧的类型图标。音频 / 视频没有图片缩略图，硬塞 <img> 只会 404 变成破图问号，
 * 所以只有图片才走缩略图，其余拿一个内联 SVG。
 */
function chipIcon(kind: string): HTMLElement {
  const box = document.createElement('span')
  box.className = 'chip-ic'
  const paths =
    kind === 'AUDIO'
      ? '<path d="M4 13v-1a8 8 0 0 1 16 0v1"/><rect x="2" y="13" width="4.5" height="7" rx="2"/><rect x="17.5" y="13" width="4.5" height="7" rx="2"/>'
      : kind === 'VIDEO'
        ? '<rect x="2" y="6" width="14" height="12" rx="2"/><path d="M16 10l6-3v10l-6-3z"/>'
        : '<rect x="3" y="4" width="18" height="16" rx="2"/><circle cx="8.5" cy="9.5" r="1.8"/><path d="M21 15.5l-5-5-5.5 5.5-2.5-2.5L3 19"/>'
  box.innerHTML =
    `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" ` +
    `stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${paths}</svg>`
  return box
}

function makeChip(title: string, url?: string, type?: string, token?: string): HTMLElement {
  const chip = document.createElement('span')
  chip.className = 'mention-chip'
  chip.contentEditable = 'false'
  chip.dataset.mention = title
  // 引用对象 id 的 token：提交生成时据此编译成「图片1 / 音频2」，
  // 只存标题的话，改名/同名素材就没法对应了（对齐 BeefTV 的做法）。
  if (token) {
    chip.dataset.mentionToken = token
  }
  // 记录素材地址：删除 chip / hover 联动时按 url 精确对应，标题重名也不会错
  if (url) {
    chip.dataset.mentionUrl = url
  }
  const kind = (type || 'IMAGE').toUpperCase()
  if (url && kind === 'IMAGE') {
    const img = document.createElement('img')
    img.src = previewUrl(url, 64)
    img.alt = ''
    img.draggable = false
    // 缩略图 404（素材被删 / 云端代下失败）时换成类型图标，别留破图问号
    img.onerror = () => img.replaceWith(chipIcon(kind))
    chip.appendChild(img)
  } else {
    chip.appendChild(chipIcon(kind))
  }
  const label = document.createElement('span')
  label.className = 'mention-label'
  label.textContent = title
  chip.appendChild(label)
  return chip
}

/**
 * 纯文本 → 「文本 + chip」结构。
 * 只有 @ 后面确实是某个素材标题时才做成胶囊；对不上素材的 @（手打正文、
 * 还没选完的半截名字）原样保留成普通文本 —— 以前按「@ 到行尾」整段吞，
 * 会把「@赵宏山 的上半身在画面上部」这种正文也塞进胶囊里。
 */
function renderRich() {
  const el = editorBoxRef.value
  if (!el) {
    return
  }
  // 外部数据重建（切节点/切版本）：chip 集合以新文本为准，不做「消失删除」diff
  previousChips.clear()
  const text = editorText.value
  const titles = mentionTitles.value
  el.innerHTML = ''
  let plain = ''
  const flushPlain = () => {
    if (!plain) {
      return
    }
    el.appendChild(document.createTextNode(plain))
    plain = ''
  }
  let cursor = 0
  while (cursor < text.length) {
    const at = text.indexOf('@', cursor)
    if (at < 0) {
      plain += text.slice(cursor)
      break
    }
    plain += text.slice(cursor, at)
    // 新格式：@[ref:<素材id>]，按 id 精确还原（改名、同名都不会错）
    if (text.startsWith('@[ref:', at)) {
      const end = text.indexOf(']', at)
      const id = end > at ? text.slice(at + 6, end) : ''
      // token 优先存素材 url（改名/同名都不影响）；旧数据里是 id 或标题，三种都认
      const ref = id
        ? (urlIndex.value.get(id) ?? idIndex.value.get(id) ?? titleIndex.value.get(id))
        : undefined
      if (ref) {
        flushPlain()
        el.appendChild(makeChip(ref.title, ref.url, ref.type, `@[ref:${id}]`))
        cursor = end + 1
        continue
      }
      plain += text.slice(at, end > at ? end + 1 : at + 1)
      cursor = end > at ? end + 1 : at + 1
      continue
    }
    const rest = text.slice(at + 1)
    // @ 和标题之间常有空白（手打 @ 、输入法、粘贴都会带出来）：
    // 跳过这段空白再匹配标题，否则「@   魏总」永远还原不成胶囊。
    const gap = /^[ \t\u00a0]*/.exec(rest)?.[0] ?? ''
    const afterGap = rest.slice(gap.length)
    const title = titles.find((item) => afterGap.startsWith(item))
    if (!title) {
      plain += '@'
      cursor = at + 1
      continue
    }
    flushPlain()
    const info = titleIndex.value.get(title)
    // 旧文本里的 @标题 也顺手升级成 token，下次保存后就走精确引用
    const token = info?.url ? `@[ref:${info.url}]` : undefined
    el.appendChild(makeChip(title, info?.url, info?.type, token))
    cursor = at + 1 + gap.length + title.length
  }
  flushPlain()
  // 文本里手打 / 粘贴出来的 @标题 也补进参考，避免「文本有图、参考条没有」
  syncChipReferences()
}

/** DOM → 纯文本：chip 还原成 @标题，<br> 还原成换行。 */
function serializeRich(): string {
  const el = editorBoxRef.value
  if (!el) {
    return ''
  }
  let out = ''
  const walk = (node: Node) => {
    if (node.nodeType === Node.TEXT_NODE) {
      out += node.textContent ?? ''
      return
    }
    if (node.nodeType !== Node.ELEMENT_NODE) {
      return
    }
    const element = node as HTMLElement
    const token = element.dataset.mentionToken
    if (token) {
      out += token
      return
    }
    const mention = element.dataset.mention
    if (mention) {
      out += `@${mention}`
      return
    }
    if (element.tagName === 'BR') {
      out += '\n'
      return
    }
    const block = element.tagName === 'DIV' || element.tagName === 'P'
    if (block && out && !out.endsWith('\n')) {
      out += '\n'
    }
    element.childNodes.forEach(walk)
    if (block && !out.endsWith('\n')) {
      out += '\n'
    }
  }
  el.childNodes.forEach(walk)
  return out.replace(/\u00a0/g, ' ').replace(/\n+$/, '')
}

/** 光标之前的纯文本（@ 检测用）。 */
function textBeforeCaret(): string {
  const el = editorBoxRef.value
  const sel = window.getSelection()
  if (!el || !sel || !sel.rangeCount) {
    return ''
  }
  const range = sel.getRangeAt(0)
  if (!el.contains(range.startContainer)) {
    return ''
  }
  const before = range.cloneRange()
  before.selectNodeContents(el)
  before.setEnd(range.startContainer, range.startOffset)
  return before.toString()
}

function syncFromDom() {
  internalEdit = true
  editorText.value = serializeRich()
  nextTick(() => {
    internalEdit = false
  })
}

/** 放大态下 @ 面板跟随光标：算出光标相对输入框的位置，空间不够就往上翻。 */
const mentionPos = ref<{ left: number; top: number; maxHeight: number } | null>(null)

function updateMentionPos() {
  const el = editorBoxRef.value
  const wrap = el?.parentElement
  const sel = window.getSelection()
  if (!el || !wrap || !sel || !sel.rangeCount) {
    mentionPos.value = null
    return
  }
  const range = sel.getRangeAt(0).cloneRange()
  range.collapse(true)
  const rects = range.getClientRects()
  const caret = rects.length ? rects[0] : range.getBoundingClientRect()
  const box = wrap.getBoundingClientRect()
  if (!caret || (!caret.width && !caret.height && !caret.top)) {
    mentionPos.value = null
    return
  }
  const left = Math.max(8, Math.min(caret.left - box.left, box.width - 320))
  const spaceBelow = box.height - (caret.bottom - box.top) - 12
  const spaceAbove = caret.top - box.top - 12
  const placeAbove = spaceBelow < 200 && spaceAbove > spaceBelow
  const maxHeight = Math.max(120, Math.min(340, placeAbove ? spaceAbove : spaceBelow))
  mentionPos.value = {
    left,
    top: placeAbove ? Math.max(8, caret.top - box.top - maxHeight - 6) : caret.bottom - box.top + 6,
    maxHeight
  }
}

/** 鼠标停在文本里的 @chip 上时，上面参考条对应的高亮。 */
const hoverChipUrl = ref('')

function onEditorPointerOver(event: PointerEvent) {
  const chip = (event.target as HTMLElement | null)?.closest?.('.mention-chip') as HTMLElement | null
  if (!chip) {
    return
  }
  const url = chip.dataset.mentionUrl || ''
  const title = chip.dataset.mention || ''
  const media = url ? mediaByUrl(url) : titleIndex.value.get(title)
  hoverChipUrl.value = media?.url || url
}

function onEditorPointerOut(event: PointerEvent) {
  const chip = (event.target as HTMLElement | null)?.closest?.('.mention-chip')
  if (chip) {
    hoverChipUrl.value = ''
  }
}

/** 上一次 DOM 里的 chip：key 优先用素材 url（标题可能重名）。 */
const previousChips = new Map<string, { url: string; title: string }>()

function mediaByUrl(url: string) {
  if (!url) {
    return null
  }
  return (
    refs.value.find((item) => item.url === url) ??
    linked.value.find((item) => item.url === url) ??
    mediaNodes.value.find((item) => item.url === url) ??
    null
  )
}

/**
 * 文本里的 @chip 与参考列表保持一致（图片/视频/音频都按 url 对齐）：
 * - 文本里自动还原出来的 chip（手打 / 粘贴的 @标题）补进参考并补连线；
 * - chip 被删掉时，同步移除参考、断开连线。
 */
function syncChipReferences() {
  const el = editorBoxRef.value
  if (!el) {
    return
  }
  const current = new Map<string, { url: string; title: string }>()
  el.querySelectorAll('.mention-chip').forEach((chip) => {
    const url = (chip as HTMLElement).dataset.mentionUrl || ''
    const title = (chip as HTMLElement).dataset.mention || ''
    const key = url || `title:${title}`
    if (url || title) {
      current.set(key, { url, title })
    }
  })
  let changed = false
  // 消失的 chip：移除参考 + 断连线（url 优先，标题兜底）
  for (const [key, info] of previousChips) {
    if (current.has(key)) {
      continue
    }
    const media = mediaByUrl(info.url) ?? titleIndex.value.get(info.title)
    const url = media?.url || info.url
    if (!url) {
      continue
    }
    const index = refs.value.findIndex((item) => item.url === url)
    if (index >= 0) {
      refs.value.splice(index, 1)
      changed = true
    }
    const node = mediaNodes.value.find((item) => item.url === url)
    if (node) {
      actions.cutLink(node.id, props.nodeKey)
    }
  }
  // 新增的 chip（文本里自动还原的）：补进参考并补连线
  for (const [key, info] of current) {
    if (previousChips.has(key)) {
      continue
    }
    const media = info.url ? mediaByUrl(info.url) : titleIndex.value.get(info.title)
    const url = media?.url || info.url
    if (!url) {
      continue
    }
    if (!refs.value.some((item) => item.url === url)) {
      const node = mediaNodes.value.find((item) => item.url === url)
      refs.value.push({
        id: media?.id || node?.id || url,
        type: media?.type || node?.type || 'IMAGE',
        url,
        name: (media as { title?: string; name?: string } | null)?.title
          || (media as { name?: string } | null)?.name
          || info.title
          || (node as { title?: string } | null)?.title
          || ''
      })
      if (node) {
        actions.ensureLink(node.id, props.nodeKey)
      }
      changed = true
    }
  }
  previousChips.clear()
  current.forEach((value, key) => previousChips.set(key, value))
  if (changed) {
    actions.commit()
  }
}

function onRichInput() {
  syncFromDom()
  syncChipReferences()
  const before = textBeforeCaret()
  // @ 的边界不能只认空格：中文稿子里「侧面平视，@机组」前面是逗号，
  // 用 (^|\s) 会导致面板根本不弹。改成「前面不是字母/数字/@」即触发，
  // 既能盖住中英文标点与汉字，又不会在邮箱 foo@bar 里误弹。
  const match = /(^|[^\w@])@([^\s@]*)$/.exec(before)
  mentionWhere.value = 'bar'
  if (!match) {
    mentionOpen.value = false
    return
  }
  mentionQuery.value = match[2]
  mentionIndex.value = 0
  mentionOpen.value = true
  nextTick(() => updateMentionPos())
}

/** 点面板按钮已经 preventDefault 阻止失焦；这里是点到别处时的兜底。 */
function onPromptBlur() {
  actions.commit()
  window.setTimeout(() => {
    if (mentionOpen.value) {
      closeMention()
    }
  }, 140)
}

function closeMention() {
  mentionOpen.value = false
  mentionQuery.value = ''
  mentionIndex.value = 0
}

// 外部改数据（切节点 / 切版本 / 程序写入）时重建 chip；自己输入触发的回写不重建
watch(editorText, () => {
  if (internalEdit) {
    return
  }
  nextTick(() => renderRich())
})

onMounted(() => {
  nextTick(() => renderRich())
  window.addEventListener('pointerdown', onDocPointerDown, true)
})

function onDocPointerDown(event: PointerEvent) {
  const target = event.target as HTMLElement | null
  // 点面板外 / 输入框外立刻收起 @ 列表：之前只靠编辑器 blur 的 140ms 计时，
  // 焦点不在编辑器时（点过面板按钮）就关不掉，面板会一直压在画布上。
  if (mentionOpen.value && !target?.closest('.pb-mention') && !target?.closest('.pb-input')) {
    closeMention()
  }
  if (cfgOpen.value && !target?.closest('.cfg-pill-wrap')) {
    cfgOpen.value = false
  }
  if (modelOpen.value && !target?.closest('.model-pick')) {
    modelOpen.value = false
  }
}

function onRichPaste(event: ClipboardEvent) {
  document.execCommand('insertText', false, event.clipboardData?.getData('text/plain') ?? '')
}

/** 删除 chip 时同步移除参考，并断开画布上的关联线。 */
function removeChip(chip: HTMLElement) {
  const title = chip.dataset.mention || ''
  const media = titleIndex.value.get(title)
  chip.remove()
  syncFromDom()
  if (!media) {
    return
  }
  const index = refs.value.findIndex((item) => item.url === media.url)
  if (index >= 0) {
    refs.value.splice(index, 1)
  }
  if (mediaNodes.value.some((node) => node.id === media.id)) {
    actions.cutLink(media.id, props.nodeKey)
  }
  actions.commit()
  actions.notify('已移除参考', 'info')
}

/** 光标紧挨着的 chip（Backspace 看前一个，Delete 看后一个）。 */
function chipNearCaret(backward: boolean): HTMLElement | null {
  const sel = window.getSelection()
  if (!sel || !sel.rangeCount || !sel.isCollapsed) {
    return null
  }
  const range = sel.getRangeAt(0)
  const container = range.startContainer
  if (container.nodeType === Node.TEXT_NODE) {
    const text = container.textContent ?? ''
    const offset = range.startOffset
    if (backward ? offset > 0 : offset < text.length) {
      return null
    }
    const sibling = backward ? container.previousSibling : container.nextSibling
    return sibling instanceof HTMLElement && sibling.dataset.mention ? sibling : null
  }
  if (container instanceof HTMLElement) {
    const children = Array.from(container.childNodes)
    const candidate = backward ? children[range.startOffset - 1] : children[range.startOffset]
    return candidate instanceof HTMLElement && candidate.dataset.mention ? candidate : null
  }
  return null
}

function onRichKeydown(event: KeyboardEvent) {
  if (onMentionKeydown(event)) {
    return
  }
  if (event.key === 'Enter' && (event.metaKey || event.ctrlKey)) {
    event.preventDefault()
    run()
    return
  }
  if ((event.key === 'Backspace' || event.key === 'Delete') && !event.isComposing) {
    const chip = chipNearCaret(event.key === 'Backspace')
    if (chip) {
      event.preventDefault()
      removeChip(chip)
      return
    }
  }
  if (event.key === 'Enter') {
    // 统一换成 <br>，避免浏览器塞进嵌套 div 影响序列化
    event.preventDefault()
    document.execCommand('insertLineBreak')
  }
}

/** 点面板选一条：就地替换 @查询 成 chip，并加入参考。 */
function pickMention(item: MediaOption) {
  const el = editorBoxRef.value
  const title = item.title || '素材'
  const sel = window.getSelection()
  if (el && sel && sel.rangeCount) {
    const range = sel.getRangeAt(0)
    if (el.contains(range.startContainer)) {
      if (range.startContainer.nodeType === Node.TEXT_NODE) {
        const text = range.startContainer.textContent ?? ''
        const before = text.slice(0, range.startOffset)
        const match = /@([^\s@]*)$/.exec(before)
        if (match) {
          range.setStart(range.startContainer, before.length - match[0].length)
        }
      }
      range.deleteContents()
      const chip = makeChip(title, item.url, item.type, item.url ? `@[ref:${item.url}]` : undefined)
      range.insertNode(chip)
      const after = document.createRange()
      after.setStartAfter(chip)
      after.collapse(true)
      sel.removeAllRanges()
      sel.addRange(after)
      syncFromDom()
      addReference(item)
      closeMention()
      return
    }
  }
  // 拿不到光标时退回纯文本追加，至少不会丢操作
  const value = editorText.value
  editorText.value = `${value}${value ? ' ' : ''}@${title}`
  nextTick(() => renderRich())
  addReference(item)
  closeMention()
}

/** 面板打开时接管方向键 / 回车 / Esc；返回 true 表示已处理。 */
function onMentionKeydown(event: KeyboardEvent): boolean {
  if (!mentionOpen.value || event.isComposing) {
    return false
  }
  if (event.key === 'Escape') {
    event.preventDefault()
    closeMention()
    return true
  }
  if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
    const list = mentionFlat.value
    if (!list.length) {
      return false
    }
    const step = event.key === 'ArrowDown' ? 1 : -1
    mentionIndex.value = (mentionIndex.value + step + list.length) % list.length
    event.preventDefault()
    return true
  }
  if (event.key === 'Enter' && !event.shiftKey) {
    const picked = mentionFlat.value[mentionIndex.value]
    if (picked) {
      event.preventDefault()
      pickMention(picked)
      return true
    }
  }
  return false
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

/** 模型面板：按供应商分组（label 是「供应商 · 模型名」，聚创 / BeefTV / DMC 各自一组）。 */
const modelOpen = ref(false)
/** true 显示供应商列表，false 显示当前供应商的模型列表。 */
const modelGroupMode = ref(false)
const modelGroup = ref('')

function splitModel(item: { displayName: string; channelName?: string | null }) {
  const label = modelLabel(item)
  const index = label.indexOf(' · ')
  return index > 0
    ? { group: label.slice(0, index), name: label.slice(index + 3) }
    : { group: '默认', name: label }
}

const modelGroups = computed(() => {
  const map = new Map<string, ModelView[]>()
  for (const item of models.value) {
    const { group } = splitModel(item)
    const list = map.get(group) ?? []
    list.push(item)
    map.set(group, list)
  }
  return [...map.entries()].map(([name, items]) => ({ name, items }))
})

const activeGroupName = computed(() => {
  if (modelGroup.value) {
    return modelGroup.value
  }
  // 与按钮上显示的模型保持同一个分组：节点没指定模型时按钮显示的是默认模型，
  // 弹层也必须打开默认模型所在的分组，而不是列表里的第一个供应商。
  const current = modelButtonModel.value
  return current ? splitModel(current).group : modelGroups.value[0]?.name ?? ''
})

const activeGroupModels = computed(
  () => modelGroups.value.find((group) => group.name === activeGroupName.value)?.items ?? []
)

/** 渠道简称：取渠道名的首字/首字母做图标，避免长渠道名把模型名挤掉。 */
function channelBadge(group: string) {
  const text = (group || '').trim()
  if (!text) {
    return ''
  }
  const first = Array.from(text)[0]
  return /[a-zA-Z]/.test(first) ? first.toUpperCase() : first
}

const modelChosen = computed(() => models.value.some((item) => item.modelKey === props.data.modelKey))

/** 按钮上展示的模型（指定了就显示指定的，否则是默认模型）。 */
const modelButtonModel = computed(() => {
  const current = models.value.find((item) => item.modelKey === props.data.modelKey)
  return current ?? defaultModel.value ?? null
})

const modelButtonGroup = computed(() => (modelButtonModel.value ? splitModel(modelButtonModel.value).group : ''))
const modelButtonBadge = computed(() => channelBadge(modelButtonGroup.value))
const modelButtonName = computed(() => {
  if (!modelButtonModel.value) {
    return models.value.length ? defaultModelLabel.value : '未配置模型'
  }
  return splitModel(modelButtonModel.value).name
})

function toggleModelPanel() {
  modelOpen.value = !modelOpen.value
  if (modelOpen.value) {
    modelGroup.value = ''
    modelGroupMode.value = false
  }
}

function pickGroup(name: string) {
  modelGroup.value = name
  modelGroupMode.value = false
}

function pickModel(item: ModelView) {
  props.data.modelKey = item.modelKey
  actions.commit()
  modelOpen.value = false
}
const effectiveModelKey = computed(() =>
  props.data.modelKey?.trim() || defaultModel.value?.modelKey || '')
const running = computed(() => props.data.status === 'RUNNING')
const canRun = computed(() => !!props.data.prompt.trim() || !!props.data.text?.trim())
/** 纯文本节点没有生成动作，弹窗里只做编辑保存。 */
const canGenerate = computed(() => props.data.type !== 'TEXT')
/** 参考素材条：数据挂在节点上，随画布一起保存。 */
/** 参考列表展示用：手动加的参考在前，连线带来的资产并进同一个列表（标记「关联」）。 */
const displayRefs = computed<Array<ReferenceItem & { linked: boolean; refIndex: number }>>(() => {
  const seen = new Set(refs.value.map((item) => item.url))
  const base = refs.value.map((item, index) => ({ ...item, linked: false, refIndex: index }))
  const extra = linked.value
    .filter((item) => item.url && !seen.has(item.url))
    .map((item) => ({
      id: item.id,
      type: item.type,
      url: item.url,
      name: item.title || '',
      linked: true,
      refIndex: -1
    }))
  return [...base, ...extra]
})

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
  const sameUrl = refs.value.find((ref) => ref.url === item.url)
  if (sameUrl) {
    // 同一素材换了引用 id（例如从旧节点 id 换成项目画布节点 id）：
    // 参考列表里的 id 必须跟 @[ref:...] 同步，否则生成时会报「找不到对应素材」。
    if (item.id && sameUrl.id !== item.id) {
      sameUrl.id = item.id
      actions.commit()
    }
    menu.value = null
    return
  }
  refs.value.push({ id: item.id, type: item.type, url: item.url, name: item.title || '画布素材' })
  // 画布里的素材要补一条上游连线：参考栏和画布上的关联线必须对得上
  if (mediaNodes.value.some((node) => node.id === item.id)) {
    actions.ensureLink(item.id, props.nodeKey)
  }
  menu.value = null
  actions.commit()
  actions.notify('已加入参考素材', 'success')
}

function removeReference(index: number) {
  const item = refs.value[index]
  refs.value.splice(index, 1)
  // 移除参考要连带断开画布上的关联线，否则画布和参考栏对不上
  if (item) {
    const linkedNode = mediaNodes.value.find((node) => node.id === item.id)
    if (linkedNode) {
      actions.cutLink(linkedNode.id, props.nodeKey)
    }
  }
  actions.commit()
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

/** 通用提示词：插到当前光标所在位置（换行包住）；拿不到光标才退回到正文最上方。 */
function prependCommon(text: string) {
  const el = editorBoxRef.value
  const sel = window.getSelection()
  if (el && sel && sel.rangeCount && el.contains(sel.anchorNode)) {
    const range = sel.getRangeAt(0)
    range.deleteContents()
    const block = document.createTextNode(`\n${text}\n`)
    range.insertNode(block)
    const after = document.createRange()
    after.setStartAfter(block)
    after.collapse(true)
    sel.removeAllRanges()
    sel.addRange(after)
    syncFromDom()
    props.data.prompt = serializeRich()
    syncChipReferences()
    actions.commit()
    menu.value = null
    return
  }
  // 没有光标（刚打开提示条就点）：沿用「放最上方」的行为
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
    // 官方给的是比例（如 16:9，label 常写成「横屏 16:9」），节点 size 仍用像素值，
    // 映射常用比例到默认像素；label 解析不出比例时才退回 value。
    return provider.map((item) => {
      const ratio = looksLikePixels(item.value) ? item.value : ratioText(item.label) || item.value
      return { value: pixelForRatio(ratio), label: item.label || ratio }
    })
  }
  if (props.data.type === 'VIDEO' || props.data.type === 'IMAGE') {
    // 对齐 libTV 的七档比例：Auto 表示交给模型自己定（仍带一个默认像素尺寸兜底）
    return [
      { value: 'auto', label: 'Auto' },
      { value: pixelForRatio('16:9'), label: '16:9' },
      { value: pixelForRatio('9:16'), label: '9:16' },
      { value: pixelForRatio('4:3'), label: '4:3' },
      { value: pixelForRatio('1:1'), label: '1:1' },
      { value: pixelForRatio('3:4'), label: '3:4' },
      { value: pixelForRatio('21:9'), label: '21:9' }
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
    '3:2': props.data.type === 'VIDEO' ? '1280x854' : '1536x1024',
    '2:3': props.data.type === 'VIDEO' ? '854x1280' : '1024x1536',
    '21:9': '1792x768'
  }
  return map[ratio] ?? ratio
}

const sizeValue = computed(() => {
  if (String(props.data.ratio || '') === 'auto') {
    return 'auto'
  }
  const current = String(props.data.size || '')
  return ratioOptions.value.some((item) => item.value === current) ? current : ratioOptions.value[0]?.value ?? ''
})

function setSizeValue(size: string) {
  if (size === 'auto') {
    // Auto：比例交给模型，像素尺寸用一个安全的默认值兜底
    props.data.size = props.data.type === 'VIDEO' ? '1280x720' : '1792x1024'
    props.data.ratio = 'auto'
    actions.syncNodeRatio(props.nodeKey, props.data.size)
    actions.commit()
    return
  }
  props.data.size = size
  props.data.ratio = ratioForPixels(size)
  actions.syncNodeRatio(props.nodeKey, size)
  actions.commit()
}

/** BeefTV 各模型真实档位（来自 beeftv.cn/console/pricing）。 */
const BEEFTV_VIDEO_QUALITIES: Record<string, string[]> = {
  'seedance-2.0-fast': ['480P', '720P'],
  'seedance-2.0-mini': ['480P', '720P'],
  'seedance-2.0': ['480P', '720P', '1080P', '4K'],
  'seedance-2.5': ['480P', '720P', '1080P'],
  // 聚创 Seedance 2.5 两档特价（按官方目录 param_schema）：按次只有 480/720/1080，按秒多一档 4K
  'seedance-2-5-special': ['720P'],
  'seedance-2-5-promo': ['480P', '720P', '1080P', '4K'],
  'minimax-h3': ['480P', '768P', '2K', '4K'],
  'minimax-h3-beeftv': ['480P', '768P'],
  'kling-video-v3': ['720P'],
  'wan3.0-video': ['480P', '720P', '1080P']
}
const BEEFTV_IMAGE_QUALITIES: Record<string, string[]> = {
  'dola-seedream-5-0-flash-260915': ['1K', '1.5K', '2K'],
  'seedream-5-0-260128': ['2K', '3K', '4K'],
  'dola-seedream-5-5-261028': ['1K', '2K'],
  'dola-seedream-5-0-pro-260628': ['1K', '2K'],
  'gpt-image-2.5': ['1K', '2K', '4K'],
  'gpt-image-2.5-flare': ['1K', '2K', '4K'],
  'gpt-image-2.5-sunburst': ['1K', '2K', '4K'],
  'gpt-image-2.6': ['1K', '2K', '4K'],
  'gpt-image-2.6-flare': ['1K', '2K', '4K'],
  'gpt-image-2.6-sunburst': ['1K', '2K', '4K'],
  'midjourney-v8.2': ['1K', '2K']
}

/** 清晰度：官方档位在前，内置的通用档（2K/4K 等）也保留，合并展示不丢选项。 */
const qualityOptions = computed<SelectOption[]>(() => {
  // BeefTV 模型：按价格页的真实档位（H3 是 480P/768P 这类），不被目录/内置档覆盖
  const key = effectiveModelKey.value.toLowerCase()
  const table = props.data.type === 'VIDEO' ? BEEFTV_VIDEO_QUALITIES : BEEFTV_IMAGE_QUALITIES
  if (table[key]) {
    return table[key].map((v) => ({ value: v, label: v }))
  }
  const provider = fromProvider(modelOptions.value?.qualities ?? [])
  const builtin = (() => {
    switch (props.data.type) {
      case 'IMAGE':
        return ['1K', '2K', '4K'].map((v) => ({ value: v, label: v }))
      case 'VIDEO': {
        // Beeftv 的 MiniMax H3 清晰度是 480P / 768P（不是 720P），按模型单独给档位
        const key = effectiveModelKey.value.toLowerCase()
        if (key.includes('h3')) {
          return ['480P', '768P', '1080P', '2K', '4K'].map((v) => ({ value: v, label: v }))
        }
        return ['480P', '720P', '1080P', '2K', '4K'].map((v) => ({ value: v, label: v }))
      }
      case 'AUDIO':
        return ['标准', '高清'].map((v) => ({ value: v, label: v }))
      default:
        return []
    }
  })()
  if (!provider.length) {
    return builtin
  }
  const merged = [...provider]
  for (const item of builtin) {
    if (!merged.some((p) => p.value === item.value || p.label === item.label)) {
      merged.push(item)
    }
  }
  return merged
})

function setDurationNumber(event: Event) {
  const raw = Number((event.target as HTMLInputElement).value)
  if (!Number.isFinite(raw)) {
    return
  }
  const values = durationOptions.value
    .map((item) => Number(item.value))
    .filter((value) => Number.isFinite(value) && value > 0)
  const value = values.length
    ? values.reduce((best, item) => (Math.abs(item - raw) < Math.abs(best - raw) ? item : best), values[0])
    : Math.round(raw)
  props.data.duration = String(value)
  actions.commit()
}

/** 配置胶囊：一个按钮汇总比例 / 清晰度 / 时长 / 数量，点开才是 libTV 那种面板。 */
const cfgOpen = ref(false)

const ratioLabel = computed(
  () => ratioOptions.value.find((item) => item.value === sizeValue.value)?.label ?? 'Auto'
)

const qualityLabel = computed(
  () => qualityOptions.value.find((item) => item.value === qualityValue.value)?.label ?? '—'
)

const countLabel = computed(() => `${Number(props.data.count || 1)}${countUnit.value}`)

/** 从标签／像素串里取出比例数字，兼容「横屏 16:9」「16:9」「1280x720」这几种写法。 */
function ratioPair(text: string): [number, number] | null {
  const source = String(text ?? '')
  const match =
    source.match(/(\d+(?:\.\d+)?)\s*[:：]\s*(\d+(?:\.\d+)?)/) ??
    source.match(/(\d+(?:\.\d+)?)\s*[x×*]\s*(\d+(?:\.\d+)?)/i)
  if (!match) {
    return null
  }
  const w = Number(match[1])
  const h = Number(match[2])
  return w > 0 && h > 0 ? [w, h] : null
}

/** 只认「w:h」的比例写法，像素串（1280x720）不动，免得把像素归一成 1280:720。 */
function ratioText(text: string): string {
  const match = String(text ?? '').match(/(\d+(?:\.\d+)?)\s*[:：]\s*(\d+(?:\.\d+)?)/)
  if (!match) {
    return ''
  }
  const w = Number(match[1])
  const h = Number(match[2])
  return w > 0 && h > 0 ? `${w}:${h}` : ''
}

/** 像素串（1280x720）原样保留，官方给的尺寸优先于我们自己的默认档位。 */
function looksLikePixels(text: string): boolean {
  return /^\d+(?:\.\d+)?\s*[x×*]\s*\d+(?:\.\d+)?$/i.test(String(text ?? '').trim())
}

/**
 * 按比例画一个小框，九宫格里一眼能认。
 * 官方目录给的标签是「横屏 16:9」这种带方向的口语写法，不能直接 split(':')，
 * 否则前缀吃掉了数字，所有档位都退回同一个占位框。
 */
function shapeStyle(label: string, fallback = '', maxSide = 16): Record<string, string> {
  const pair = ratioPair(label) ?? ratioPair(fallback)
  if (!pair) {
    return { width: '16px', height: '12px' }
  }
  const [w, h] = pair
  const scale = maxSide / Math.max(w, h)
  return {
    width: `${Math.max(6, Math.round(w * scale))}px`,
    height: `${Math.max(6, Math.round(h * scale))}px`
  }
}

function pickRatio(value: string) {
  setSizeValue(value)
}

function pickQuality(value: string) {
  props.data.quality = value
  actions.commit()
}

function setCount(value: number) {
  props.data.count = String(value)
  actions.commit()
}

function setGenerateAudio(value: 'on' | 'off') {
  props.data.generateAudio = value
  actions.commit()
}

/** 参考模式选项：优先用服务商目录里该模型的 mode 枚举，没有才回退到「全能参考」。 */
const modeOptions = computed<SelectOption[]>(() => {
  const provider = fromProvider(modelOptions.value?.modes ?? [])
  return provider.length ? provider : [{ value: 'all', label: '全能参考' }]
})

const maxImagesHint = computed(() => {
  const max = modelOptions.value?.maxImages
  return max && max > 0 ? String(max) : '不限'
})

/** 节点里存的参考模式如果不在当前模型的可选值里，纠正到模型的默认/第一项。 */
watch(
  [modeOptions, () => props.data.referenceMode],
  () => {
    const list = modeOptions.value
    if (!list.length) {
      return
    }
    const current = String(props.data.referenceMode ?? '')
    if (current && list.some((item) => item.value === current)) {
      return
    }
    const next = list[0].value
    if (next === current) {
      return
    }
    props.data.referenceMode = next
    actions.commit()
  },
  { immediate: true }
)

const qualityValue = computed(() => {
  const list = qualityOptions.value
  const current = String(props.data.quality ?? '')
  return list.some((item) => item.value === current) ? current : list[0]?.value ?? ''
})

/**
 * 面板显示与实际提交的档位必须一致。
 *
 * 节点里存的 quality 可能是新建时的默认值（720P），而当前模型只提供 1080p：
 * 面板会回退显示第一项（看起来是 1080P），但 data.quality 没改，
 * 生成时提交的仍是 720p —— 上游直接报「720p 不在支持的档位内」。
 * 这里在档位列表或节点值变化时，把无效值纠正成当前接口支持的档位。
 */
watch(
  [qualityOptions, () => props.data.quality],
  () => {
    const list = qualityOptions.value
    if (!list.length) {
      return
    }
    const current = String(props.data.quality ?? '')
    if (current && list.some((item) => item.value === current)) {
      return
    }
    const next = list[0].value
    if (next === current) {
      return
    }
    props.data.quality = next
    actions.commit()
  },
  { immediate: true }
)

function setQuality(event: Event) {
  props.data.quality = (event.target as HTMLSelectElement).value
  actions.commit()
}

/** 固定时长的模型（官方目录只给一档，不跟着官方目录加载状态走，避免回退成 15s）。 */
const FIXED_VIDEO_DURATIONS: Record<string, string[]> = {
  'seedance-2-5-special': ['30']
}

/** 时长：优先官方 duration 枚举（4~30s），回退内置常用档。 */
const durationOptions = computed<SelectOption[]>(() => {
  const fixed = FIXED_VIDEO_DURATIONS[effectiveModelKey.value.toLowerCase()]
  if (fixed) {
    return fixed.map((v) => ({ value: v, label: `${v}s` }))
  }
  const provider = fromProvider(modelOptions.value?.durations ?? [])
  if (provider.length) {
    return provider.map((item) => ({ value: item.value, label: `${item.value}s` }))
  }
  // 下界 5：聚创 H3 实测 4 秒会被网关拒绝
  return Array.from({ length: 11 }, (_, index) => String(5 + index)).map((v) => ({ value: v, label: `${v}s` }))
})

/** 时长滑块：官方给了档位就吸附到最近的合法值，否则 1~15s 任选。 */
const durationNumber = computed(() => {
  const value = Number(props.data.duration)
  const range = durationRange.value
  // 旧数据可能是 30，但当前模型只到 15：显示时夹到模型允许的区间
  if (!Number.isFinite(value) || value <= 0) {
    return range.min
  }
  return Math.min(range.max, Math.max(range.min, value))
})

const durationRange = computed(() => {
  const values = durationOptions.value
    .map((item) => Number(item.value))
    .filter((value) => Number.isFinite(value) && value > 0)
  if (values.length) {
    return { min: Math.min(...values), max: Math.max(...values) }
  }
  return { min: 1, max: 15 }
})

// 模型档位加载完（或旧数据超范围）后把节点上的时长收敛回合法值
watch(durationNumber, (value) => {
  const raw = Number(props.data.duration)
  if (Number.isFinite(raw) && Math.abs(raw - value) > 0.001) {
    props.data.duration = String(value)
    actions.commit()
  }
})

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
/* 放大编辑：同一个浮条撑成居中大面板，内容与浮条完全一致 */
.pb-backdrop {
  position: fixed;
  inset: 0;
  z-index: 40;
  background: rgba(0, 0, 0, 0.52);
}

.prompt-bar.as-dialog .pb-mention {
  /* 放大态浮在输入框内部左上角：贴着 @ 的位置，不会跑出面板底部 */
  bottom: auto;
  top: 10px;
  left: 10px;
  right: auto;
  width: min(420px, calc(100% - 20px));
  max-height: calc(100% - 20px);
}

.prompt-bar.as-dialog {
  position: fixed;
  z-index: 41;
  left: 50%;
  top: 50%;
  width: min(94vw, 1100px);
  max-height: 92vh;
  /* 配置面板向上弹出，不能被滚动容器裁掉 */
  overflow: visible;
  padding: 14px 16px 16px;
  transform: translate(-50%, -50%);
  box-shadow: 0 32px 80px rgba(0, 0, 0, 0.6);
}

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

.ref-chip img.zoomable {
  cursor: zoom-in;
}

.ref-linked-tag {
  position: absolute;
  top: 2px;
  left: 2px;
  padding: 0 4px;
  border-radius: 4px;
  background: var(--cv-accent-soft, rgba(167, 139, 250, 0.22));
  color: var(--cv-accent);
  font-size: 9px;
  line-height: 14px;
}

.ref-chip.ref-hot {
  border-color: var(--cv-accent, #b39bff);
  box-shadow: 0 0 0 2px var(--cv-accent-soft, rgba(167, 139, 250, 0.35));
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

/* @ 引用面板 */
.pb-input-wrap {
  position: relative;
}

.pb-mention {
  position: absolute;
  z-index: 40;
  left: 0;
  right: 0;
  bottom: calc(100% + 6px);
  display: flex;
  flex-direction: column;
  max-height: 340px;
  overflow: hidden;
  border: 1px solid var(--cv-node-border-hover);
  border-radius: 12px;
  /* @ 引用清单同样是清单类弹层，用实色避免背后文字透出 */
  background: var(--cv-popover-solid, var(--cv-popover));
  box-shadow: 0 18px 40px rgba(0, 0, 0, 0.58);
}

.pm-search {
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 8px 10px;
  border-bottom: 1px solid var(--cv-divider);
  color: var(--cv-muted);
}

.pm-search input {
  flex: 1;
  border: 0;
  background: transparent;
  color: var(--cv-text);
  font-size: 12px;
  outline: none;
}

.pm-list {
  flex: 1 1 auto;
  min-height: 0;
  max-height: none;
  overflow: auto;
  overscroll-behavior: contain;
  padding: 4px 6px 8px;
}

.pm-group {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 6px 0 4px;
  padding: 0 6px;
  color: var(--cv-faint);
  font-size: 10.5px;
  letter-spacing: 0.02em;
}

.pm-group em {
  padding: 0 5px;
  border-radius: 5px;
  background: var(--cv-surface-3);
  font-style: normal;
}

.pm-item {
  display: flex;
  width: 100%;
  align-items: center;
  gap: 9px;
  padding: 5px 6px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--cv-text);
  font-size: 12px;
  text-align: left;
  cursor: pointer;
}

.pm-item:hover,
.pm-item.on {
  background: var(--cv-surface-3);
}

.pm-item img,
.pm-ph {
  width: 30px;
  height: 30px;
  flex: 0 0 auto;
  border-radius: 6px;
  object-fit: cover;
}

.pm-ph {
  display: grid;
  place-items: center;
  background: var(--cv-surface-3);
  color: var(--cv-muted);
}

.pm-name {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.pm-tag {
  padding: 1px 6px;
  border-radius: 999px;
  background: var(--cv-accent-soft, rgba(167, 139, 250, 0.18));
  color: var(--cv-accent);
  font-size: 10px;
}

.pm-empty {
  padding: 18px 8px;
  color: var(--cv-faint);
  font-size: 11.5px;
  text-align: center;
}

/* 富文本输入：@素材显示成带缩略图的 chip，整块作为一个字符删除 */
.rich-input {
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  cursor: text;
}

.rich-input:empty::before {
  content: attr(data-placeholder);
  color: var(--cv-faint);
  pointer-events: none;
}

/* chip 是 JS 动态创建的，没有 scoped 的 data-v 属性，必须用 :deep 才能命中 ——》
   之前一直写在普通选择器里，所以样式从来没生效过。 */
:deep(.mention-chip) {
  display: inline-flex;
  max-width: 260px;
  align-items: center;
  gap: 6px;
  margin: 0 2px;
  padding: 2px 8px 2px 3px;
  border: 1px solid transparent;
  border-radius: 7px;
  background: var(--cv-surface-3);
  color: var(--cv-text);
  font-size: 0.92em;
  line-height: 1.5;
  vertical-align: baseline;
  user-select: none;
}

:deep(.mention-chip img) {
  width: 20px;
  height: 20px;
  flex: 0 0 auto;
  border: 0;
  border-radius: 5px;
  object-fit: cover;
}

/* 音频 / 视频 chip 的类型图标：占位尺寸和图片缩略图一致，chip 高度不变 */
:deep(.mention-chip .chip-ic) {
  display: inline-grid;
  width: 20px;
  height: 20px;
  flex: 0 0 auto;
  place-items: center;
  border-radius: 5px;
  background: var(--cv-surface-2, rgba(127, 127, 127, 0.18));
  color: var(--cv-muted);
}

:deep(.mention-chip .chip-ic svg) {
  width: 13px;
  height: 13px;
}

:deep(.mention-label) {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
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

/* 时长滑块（libTV 的 1~15s） */
.duration-cfg {
  gap: 7px;
}

.duration-range {
  width: 84px;
  height: 4px;
  accent-color: var(--cv-accent);
  cursor: pointer;
}

.duration-val {
  min-width: 28px;
  color: var(--cv-text-dim, var(--cv-text));
  font-size: 11.5px;
  font-variant-numeric: tabular-nums;
}

/* 分段按钮组：数量 1/2/4、生成音频 开/关 */
.seg {
  display: inline-flex;
  padding: 1px;
  border-radius: 7px;
  background: var(--cv-surface-3);
}

.seg button {
  min-width: 26px;
  padding: 1px 7px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--cv-muted);
  font-size: 11px;
  cursor: pointer;
}

.seg button.on {
  background: var(--cv-surface);
  color: var(--cv-text);
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.25);
}

/* 模型选择：按供应商分组的弹层（替代原生 select） */
.model-pick {
  position: relative;
}

.model-btn {
  max-width: 240px;
}

.model-name {
  display: inline-flex;
  min-width: 0;
  align-items: center;
  gap: 4px;
  overflow: hidden;
  white-space: nowrap;
}

.model-name em,
.model-name {
  text-overflow: ellipsis;
}

/* 渠道用一个字的图标表示，省出空间给模型名 */
.model-badge {
  display: inline-grid;
  width: 14px;
  height: 14px;
  flex: none;
  place-items: center;
  border-radius: 4px;
  background: var(--cv-accent-soft, rgba(139, 108, 255, 0.28));
  color: var(--cv-accent, #b39bff);
  font-size: 9px;
  font-weight: 700;
  line-height: 1;
}

.model-btn.open {
  border-color: var(--cv-accent-line);
}

.model-pop {
  position: absolute;
  z-index: 62;
  bottom: calc(100% + 8px);
  left: 0;
  width: 312px;
  max-height: 56vh;
  overflow: auto;
  padding: 6px;
  border: 1px solid var(--cv-node-border-hover);
  border-radius: 12px;
  /* 实色背景：半透明会让背后的提示词透出轮廓，模型名几乎无法辨认 */
  background: var(--cv-popover-solid, var(--cv-popover));
  box-shadow: 0 18px 44px rgba(0, 0, 0, 0.58), 0 0 0 1px rgba(0, 0, 0, 0.28);
}

.mp-head {
  display: flex;
  width: 100%;
  align-items: center;
  justify-content: space-between;
  padding: 8px 10px;
  border: 0;
  border-bottom: 1px solid var(--cv-divider);
  background: transparent;
  color: var(--cv-muted);
  font-size: 12px;
  cursor: pointer;
}

.mp-head-right {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.mp-list {
  display: flex;
  flex-direction: column;
  padding-top: 4px;
}

.mp-list button {
  display: flex;
  width: 100%;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 10px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--cv-text);
  font-size: 12px;
  text-align: left;
  cursor: pointer;
}

.mp-list button:hover {
  background: var(--cv-surface-3);
}

.mp-list button.on {
  background: var(--cv-surface-3);
}

.mp-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.mp-count {
  color: var(--cv-faint);
  font-size: 10.5px;
}

.mp-empty {
  padding: 14px 10px;
  color: var(--cv-faint);
  font-size: 11.5px;
  text-align: center;
}

/* 配置胶囊：9:16 | 480P | 5s | 1个 ⌄ */
.cfg-pill-wrap {
  position: relative;
}

.cfg-pill {
  display: inline-flex;
  height: 28px;
  align-items: center;
  gap: 7px;
  padding: 0 11px;
  border: 1px solid var(--cv-node-border);
  border-radius: 999px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font-size: 11.5px;
  cursor: pointer;
}

.cfg-pill:hover,
.cfg-pill.open {
  border-color: var(--cv-accent-line);
}

.cfg-pill .caret {
  margin-left: 1px;
  opacity: 0.6;
}

.pill-sep {
  width: 1px;
  height: 11px;
  background: var(--cv-divider);
}

.pill-shape,
.cfp-shape {
  display: inline-block;
  flex: 0 0 auto;
  box-sizing: border-box;
  border: 1.2px solid currentColor;
  border-radius: 2px;
  opacity: 0.85;
}

/* 图标区固定高度：7 档比例的小框高度不一样，没有这层的话文字会被顶得忽高忽低 */
.cfp-shape-box {
  display: flex;
  width: 100%;
  height: 18px;
  align-items: center;
  justify-content: center;
}

/* 配置面板：向上弹出 */
.cfg-pop {
  position: absolute;
  z-index: 60;
  bottom: calc(100% + 8px);
  left: 0;
  width: 304px;
  max-height: 60vh;
  overflow: auto;
  padding: 10px 12px 12px;
  border: 1px solid var(--cv-node-border-hover);
  border-radius: 12px;
  /* 实色背景：半透明会让背后的提示词透出轮廓，模型名几乎无法辨认 */
  background: var(--cv-popover-solid, var(--cv-popover));
  box-shadow: 0 18px 44px rgba(0, 0, 0, 0.58), 0 0 0 1px rgba(0, 0, 0, 0.28);
}

.cfp-label {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: 9px 2px 6px;
  color: var(--cv-muted);
  font-size: 11px;
}

.cfp-label:first-child {
  margin-top: 0;
}

.cfp-label em {
  color: var(--cv-text);
  font-style: normal;
  font-variant-numeric: tabular-nums;
}

.cfp-ratios {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 6px;
}

.cfp-ratios button {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 5px;
  padding: 7px 2px 5px;
  border: 1px solid var(--cv-node-border);
  border-radius: 8px;
  background: transparent;
  color: var(--cv-muted);
  font-size: 10.5px;
  cursor: pointer;
}

.cfp-ratios button em {
  font-style: normal;
}

.cfp-ratios button.on {
  border-color: var(--cv-accent-line);
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.cfp-grid {
  display: grid;
  gap: 6px;
}

.cfp-grid.two {
  grid-template-columns: repeat(2, 1fr);
}

.cfp-grid.three {
  grid-template-columns: repeat(3, 1fr);
}

.cfp-grid button {
  height: 28px;
  border: 1px solid var(--cv-node-border);
  border-radius: 8px;
  background: transparent;
  color: var(--cv-muted);
  font-size: 11px;
  cursor: pointer;
}

.cfp-grid button.on {
  border-color: var(--cv-accent-line);
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.cfp-range {
  width: 100%;
  accent-color: var(--cv-accent);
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

/* @ 引用面板（弹窗内，append-to-body 所以单独写一份） */
.prompt-editor-dialog .pe-input-wrap {
  position: relative;
}

.prompt-editor-dialog .pe-mention {
  position: absolute;
  z-index: 70;
  left: 0;
  right: 0;
  top: calc(100% + 6px);
  max-height: 340px;
  overflow: hidden;
  border: 1px solid var(--cv-node-border-hover);
  border-radius: 12px;
  /* @ 引用清单同样是清单类弹层，用实色避免背后文字透出 */
  background: var(--cv-popover-solid, var(--cv-popover));
  box-shadow: 0 18px 40px rgba(0, 0, 0, 0.58);
}

.prompt-editor-dialog .pe-mention .pm-list {
  max-height: 280px;
}

/* 弹窗里的素材入口：和浮条 pb-head 同一排功能（上传 / 画布参考 / 预设 / 通用 / 点选连线） */
.prompt-editor-dialog .pe-tools {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 7px;
  margin-bottom: 10px;
}

.prompt-editor-dialog .pe-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.prompt-editor-dialog .pe-chip.up {
  cursor: pointer;
}

.prompt-editor-dialog .pe-chip.on {
  border-color: color-mix(in srgb, var(--cv-accent) 55%, transparent);
  color: var(--cv-text);
}

.prompt-editor-dialog .pe-chip .caret {
  opacity: 0.55;
}

.prompt-editor-dialog .pe-chip .dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--cv-accent);
}

.prompt-editor-dialog .pe-menu {
  position: relative;
}

.prompt-editor-dialog .pe-pop {
  position: absolute;
  z-index: 60;
  top: calc(100% + 6px);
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

.prompt-editor-dialog .pe-pop.preset-pop {
  width: 300px;
}

.prompt-editor-dialog .pe-pop.common-pop {
  width: 340px;
}

.prompt-editor-dialog .pe-pop.common-pop .pop-item.col small {
  display: -webkit-box;
  overflow: hidden;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
}

.prompt-editor-dialog .pe-pop .pop-title {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 3px 6px 7px;
  color: var(--cv-faint);
  font-size: 10.5px;
}

.prompt-editor-dialog .pe-pop .pop-title em {
  padding: 0 5px;
  border-radius: 5px;
  background: var(--cv-surface-3);
  font-style: normal;
}

.prompt-editor-dialog .pe-pop .pop-item {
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

.prompt-editor-dialog .pe-pop .pop-item:hover {
  background: var(--cv-surface-3);
}

.prompt-editor-dialog .pe-pop .pop-item.col {
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
}

.prompt-editor-dialog .pe-pop .pop-item.col small {
  color: var(--cv-faint);
  font-size: 10.5px;
  line-height: 1.5;
}

.prompt-editor-dialog .pe-pop .pop-item img,
.prompt-editor-dialog .pe-pop .pop-ph {
  width: 34px;
  height: 34px;
  flex: 0 0 auto;
  border-radius: 5px;
  object-fit: cover;
}

.prompt-editor-dialog .pe-pop .pop-ph {
  display: grid;
  place-items: center;
  background: var(--cv-surface-3);
  color: var(--cv-muted);
}

.prompt-editor-dialog .pe-pop .pop-name {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.prompt-editor-dialog .pe-pop .pop-type,
.prompt-editor-dialog .pe-pop .pop-empty {
  color: var(--cv-faint);
  font-size: 10.5px;
}

.prompt-editor-dialog .pe-pop .pop-empty {
  padding: 12px 6px;
  text-align: center;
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
