<template>
  <div
    ref="rootEl"
    class="cv-node"
    :class="[
      `k-${typeKey}`,
      `st-${statusKey}`,
      { selected, dragging, flat: hasMedia, 'head-out': headOutside, 'is-readonly': !actions.canEdit }
    ]"
    :style="{ '--node-accent': spec.color }"
    @mouseenter="onRootPointerEnter"
    @pointermove="onRootPointerMove"
    @mouseleave="hovered = false"
  >
    <!-- 本地处理进度：截帧 / 提取音频 / 截取 -->
    <div v-if="busy" class="node-busy">
      <span class="node-busy-label">{{ busy.label }} {{ Math.round(busy.percent) }}%</span>
      <div class="node-busy-track"><i :style="{ width: `${busy.percent}%` }" /></div>
    </div>

    <!-- 打组背板：极简样式，标题可编辑，成员随背板整体拖动 -->
    <div v-if="type === 'FRAME'" class="group-plate">
      <input
        v-model="data.title"
        class="group-title nodrag"
        placeholder="Group"
        maxlength="60"
        @change="actions.commit()"
        @keydown.stop
      />
    </div>

    <div v-if="showTools && type !== 'FRAME'" class="node-tools-anchor" :style="toolsAnchorStyle">
      <div
        ref="toolsEl"
        class="node-tools nodrag"
        :class="{ 'in-card': toolsPlacement === 'inside' }"
        :style="toolsStyle"
      >
        <template v-for="tool in tools" :key="tool.id">
          <span v-if="tool.divider" class="node-tool-divider" />
          <el-dropdown
            v-else-if="tool.dropdown"
            trigger="click"
            :teleported="false"
            @command="(command: string | number | object) => onMenuCommand(tool.dropdown!, command)"
          >
            <button type="button" class="node-tool" :title="tool.label" @click.stop>
              <el-icon :size="14"><component :is="tool.icon" /></el-icon>
              <span>{{ tool.label }}</span>
              <el-icon class="tool-arrow" :size="10"><ArrowDown /></el-icon>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item
                  v-for="item in menuItems(tool.dropdown!)"
                  :key="item.command"
                  :command="item.command"
                >
                  {{ item.label }}
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <button
            v-else
            type="button"
            class="node-tool"
            :class="{ danger: tool.danger }"
            :title="tool.label"
            @click.stop="tool.run()"
          >
            <el-icon :size="14"><component :is="tool.icon" /></el-icon>
            <span>{{ tool.label }}</span>
          </button>
        </template>
      </div>
    </div>

    <header
      v-if="type !== 'FRAME'"
      class="node-head"
      :class="{ outside: headOutside }"
      @click.stop="actions.selectOnly(id)"
      @dblclick.stop
    >
      <span class="kind">
        <el-icon :size="12"><component :is="spec.icon" /></el-icon>
        <em>{{ spec.label }}</em>
      </span>
      <input
        v-if="titleEditing"
        ref="titleInput"
        v-model="data.title"
        class="node-title editing nodrag"
        placeholder="未命名"
        maxlength="60"
        @blur="finishTitleEdit"
        @keydown.stop
        @keydown.enter.prevent="finishTitleEdit"
        @keydown.esc.prevent="cancelTitleEdit"
      />
      <span
        v-else
        class="node-title static"
        :title="data.title || '未命名'"
        @dblclick.stop="startTitleEdit"
      >
        {{ data.title || '未命名' }}
      </span>
      <div
        v-if="showVersionBadge"
        class="version-badge nodrag"
        :title="`共 ${versions.length} 个版本，当前第 ${versionIndex + 1} 个 · 点箭头切换`"
        @mousedown.stop
        @dblclick.stop
      >
        <button type="button" class="vb-arrow" title="上一版" @click.stop="cycleVersion(-1)">
          <el-icon :size="10"><ArrowLeft /></el-icon>
        </button>
        <span class="vb-count">
          <el-icon :size="11"><Files /></el-icon>
          <em>{{ versionText }}</em>
        </span>
        <button type="button" class="vb-arrow" title="下一版" @click.stop="cycleVersion(1)">
          <el-icon :size="10"><ArrowRight /></el-icon>
        </button>
      </div>
      <span
        v-if="creator"
        class="creator-badge nodrag"
        :style="{ '--creator-color': creator.color }"
        :title="`${creator.name} 创建`"
        @mousedown.stop
        @dblclick.stop
      >
        {{ creator.initial }}
      </span>
      <span class="status-dot" :class="statusKey" :title="statusText" />
    </header>

    <div v-if="type !== 'FRAME'" class="node-body" :class="{ 'no-pad': type === 'SCRIPT' || type === 'IMAGE' }">
      <!-- 文本：白膜计划卡显示预演清单 -->
      <div v-if="type === 'TEXT'" class="text-icon">
        <div v-if="data.studioRole === 'whitemodel'" class="white-plan">
          <el-icon :size="26"><Document /></el-icon>
          <p class="wm-title">{{ data.title || '白膜计划' }}</p>
          <p class="wm-text">{{ whiteModelSummary }}</p>
        </div>
        <el-icon v-else :size="42"><Document /></el-icon>
      </div>

      <!-- 图片：素材本体就是卡片，空态按 libTV 给「尝试」入口 -->
      <div v-else-if="type === 'IMAGE'" class="media">
        <!-- 双击图片不下载、也不放大画布；下载请走悬浮工具条或右键菜单 -->
        <img
          v-if="data.url && imageVisible && imageSrc"
          :src="imageSrc"
          alt=""
          draggable="false"
          @error="onImageError"
          @dblclick="swallowImageDblClick"
        />
        <div v-else-if="data.url && !imageVisible" class="media-offscreen">
          <el-icon :size="30"><Picture /></el-icon>
        </div>
        <div v-else-if="(data.prompt || '').trim()" class="media-empty">
          <el-icon :size="24"><Picture /></el-icon>
          <p>待生成图片</p>
        </div>
        <div v-else class="media-try">
          <el-icon class="try-ph" :size="42"><Picture /></el-icon>
          <div class="try-list">
            <p>尝试：</p>
            <button type="button" class="try-item nodrag" @click.stop="actions.upload(id)">
              <el-icon :size="13"><Upload /></el-icon>
              <span>图生图</span>
            </button>
            <button type="button" class="try-item nodrag" @click.stop="upscaleHint">
              <el-icon :size="13"><PictureFilled /></el-icon>
              <span>图片高清</span>
            </button>
          </div>
        </div>
      </div>

      <!-- 视频：节点里不放播放器，点中间的播放键直接放大播放 -->
      <div v-else-if="type === 'VIDEO'" class="media">
        <div v-if="data.url" class="video-cover">
          <img v-if="posterUrl" :src="posterUrl" alt="" class="video-poster" draggable="false" @error="onCloudPosterError(String(data.url || ''))" />
          <video
            v-else
            :src="`${data.url}#t=0.1`"
            class="video-poster"
            muted
            playsinline
            preload="metadata"
          />
          <button
            type="button"
            class="video-play-btn nodrag"
            title="放大播放"
            aria-label="放大播放"
            @click.stop="openVideoPreview"
          >
            <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M8.4 5.6v12.8L19 12z" /></svg>
          </button>
        </div>
        <!-- 白膜计划：还没录时显示预演清单；录完走正常视频封面 -->
        <div v-else-if="data.studioRole === 'whitemodel'" class="white-plan">
          <el-icon :size="26"><Document /></el-icon>
          <p class="wm-title">{{ data.title || '白膜计划' }}</p>
          <p class="wm-text">{{ whiteModelSummary }}</p>
        </div>
        <div v-else class="media-try">
          <el-icon class="try-ph" :size="42"><VideoCamera /></el-icon>
          <div class="try-list">
            <p>尝试：</p>
            <button type="button" class="try-item nodrag" @click.stop="actions.upload(id)">
              <el-icon :size="13"><Picture /></el-icon>
              <span>参考生视频</span>
            </button>
          </div>
        </div>
      </div>

      <!-- 音频：原生控件在 21:9 的小节点里会挤成一条，改成点播放按钮才播放 -->
      <!-- 超分：没有提示词，只有配置（分辨率 + 开始超分） -->
      <div v-else-if="type === 'UPSCALE'" class="media upscale-body">
        <div v-if="data.url" class="video-cover">
          <img v-if="posterUrl" :src="posterUrl" alt="" class="video-poster" draggable="false" @error="onCloudPosterError(String(data.url || ''))" />
          <video v-else :src="`${data.url}#t=0.1`" class="video-poster" muted playsinline preload="metadata" />
          <button
            type="button"
            class="video-play-btn nodrag"
            title="放大播放"
            aria-label="放大播放"
            @click.stop="actions.preview(id)"
          >
            <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M8.4 5.6v12.8L19 12z" /></svg>
          </button>
        </div>
        <div v-else class="media-empty">
          <el-icon :size="24"><MagicStick /></el-icon>
          <p>{{ running ? '超分中…' : '等待超分' }}</p>
          <span>选择目标清晰度后点「开始超分」</span>
        </div>
        <p v-if="data.error" class="upscale-error">{{ data.error }}</p>
      </div>

      <div v-else-if="type === 'AUDIO'" class="audio-body">
        <div class="wave" :class="{ active: running || audioPlaying }">
          <i v-for="n in 28" :key="n" :style="{ height: `${12 + ((n * 37) % 26)}%` }" />
        </div>
        <template v-if="data.url && mediaInViewport">
          <button
            type="button"
            class="audio-play nodrag"
            :title="audioPlaying ? '暂停' : '播放'"
            :aria-label="audioPlaying ? '暂停' : '播放'"
            @click.stop="toggleAudioPlay"
          >
            <svg v-if="!audioPlaying" viewBox="0 0 24 24" aria-hidden="true"><path d="M8.4 5.6v12.8L19 12z" /></svg>
            <svg v-else viewBox="0 0 24 24" aria-hidden="true"><path d="M8 5.5h3.2v13H8zM12.8 5.5H17v13h-4.2z" /></svg>
          </button>
          <audio
            ref="audioEl"
            :src="data.url"
            preload="metadata"
            @play="audioPlaying = true"
            @pause="audioPlaying = false"
            @ended="audioPlaying = false"
            @loadedmetadata="syncAudioTime"
            @durationchange="syncAudioTime"
            @timeupdate="onAudioTimeUpdate"
          />
          <!-- 播放时间：没在播只给总长，播起来显示「已播 / 总长」 -->
          <span v-if="audioTimeText" class="audio-time nodrag">{{ audioTimeText }}</span>
        </template>
        <div v-else-if="data.url && !mediaInViewport" class="media-offscreen">
          <el-icon :size="24"><VideoCamera /></el-icon>
        </div>
        <p v-else class="audio-hint">填写台词后生成配音</p>
        <div v-if="running" class="audio-progress">
          <i :style="{ width: `${Math.max(data.progress || 8, 5)}%` }" />
        </div>
      </div>

      <!-- 分镜脚本 -->
      <div v-else-if="type === 'SCRIPT'" class="script">
        <div class="script-head">
          <span>#</span>
          <span>时长</span>
          <span>景别</span>
          <span>画面</span>
          <span>台词 / 音效</span>
          <span>运镜</span>
          <span />
        </div>
        <div class="script-body nowheel">
          <div v-for="(shot, index) in shots" :key="shot.id" class="script-row">
            <span class="no">{{ String(shot.no).padStart(2, '0') }}</span>
            <input v-model.number="shot.duration" class="cell nodrag" type="number" min="1" max="60" @change="actions.commit()" />
            <input v-model="shot.shotSize" class="cell nodrag" placeholder="中景" @change="actions.commit()" />
            <textarea v-model="shot.description" class="cell wide nodrag nowheel" rows="2" placeholder="画面描述" @change="actions.commit()" />
            <textarea v-model="shot.dialogue" class="cell wide nodrag nowheel" rows="2" placeholder="台词 / 环境声" @change="actions.commit()" />
            <input v-model="shot.camera" class="cell nodrag" placeholder="缓推" @change="actions.commit()" />
            <div class="row-actions nodrag">
              <button type="button" title="派生分镜图" @click.stop="actions.spawnFromShot(id, index, 'IMAGE')">
                <el-icon :size="12"><Picture /></el-icon>
              </button>
              <button type="button" title="派生镜头视频" @click.stop="actions.spawnFromShot(id, index, 'VIDEO')">
                <el-icon :size="12"><VideoCamera /></el-icon>
              </button>
              <button type="button" class="danger" title="删除这一镜" @click.stop="actions.removeShot(id, index)">
                <el-icon :size="12"><Close /></el-icon>
              </button>
            </div>
          </div>
          <p v-if="shots.length === 0" class="script-empty">还没有镜头。点下方「新增镜头」开始拆解。</p>
        </div>
        <div class="script-tools nodrag">
          <button type="button" class="st" title="分镜 → 导演台 → 自动录白膜 → 批量派生" @click.stop="actions.runWorkflow(id)">
            工作流
          </button>
          <button type="button" class="st" title="按镜头批量建视频节点（建完不自动提交）" @click.stop="actions.spawnBatch(id)">
            批量派生
          </button>
          <button type="button" class="st" title="把下游视频节点按并发 2 提交生成" @click.stop="actions.batchGenerate(id)">
            批量生成
          </button>
          <button type="button" class="st" title="导入 txt / md / Word / PDF 剧本" @click.stop="actions.importTextFile(id)">
            导入文件
          </button>
          <span class="st-meta">{{ storyboardSummary }}</span>
        </div>
        <button
          v-if="data.file"
          type="button"
          class="file-chip nodrag"
          :title="`${data.file.name} · ${data.file.chars} 字，点击查看全文`"
          @click.stop="actions.viewNodeFile(id)"
        >
          <el-icon :size="12"><Document /></el-icon>{{ data.file.name }}
        </button>
        <button type="button" class="script-add nodrag" @click.stop="actions.addShot(id)">
          <el-icon :size="12"><Plus /></el-icon> 新增镜头
        </button>
      </div>

      <!-- 导演台：双击或点按钮打开 3D 编辑 -->
      <div
        v-else-if="type === 'STAGE3D'"
        class="stage3d-card"
        title="双击打开 3D 导演台"
        @dblclick.stop="actions.openStage3D(id)"
      >
        <div class="s3d-orb">
          <el-icon :size="26"><Collection /></el-icon>
        </div>
        <p class="s3d-title">{{ data.title || '3D 导演台' }}</p>
        <p class="s3d-meta">{{ stage3dSummary }}</p>
        <button type="button" class="s3d-open nodrag" @click.stop="actions.openStage3D(id)">打开编辑</button>
      </div>

      <!-- 技能 -->
      <div v-else-if="type === 'SKILL'" class="skill-node">
        <!-- 工作流节点用官方流程技能，技能本身锁死，只能改正文 -->
        <p v-if="data.studioRole" class="skill-locked" :title="`工作流固定使用官方技能 ${studioSkillName}`">
          <el-icon :size="12"><Lock /></el-icon>
          <span>{{ studioSkillName }}</span>
          <em class="skill-lock-tag">工作流固定</em>
        </p>
        <el-select
          v-else
          v-model="data.skillId"
          class="nodrag"
          size="small"
          placeholder="选择技能"
          clearable
          style="width: 100%"
          @change="actions.commit()"
        >
          <el-option
            v-for="item in actions.skills"
            :key="item.skillId"
            :label="`${item.name} · v${item.version}`"
            :value="item.skillId"
          />
        </el-select>
        <textarea
          v-model="data.text"
          class="text-area small nodrag nowheel"
          :placeholder="data.studioRole ? '把这一集剧本整段贴进来，不用排版' : '补充本次任务要求，技能指令会排在提示词之前'"
          @change="actions.commit()"
        />
        <div class="skill-file nodrag">
          <input ref="skillFileInput" type="file" accept=".md,text/markdown" @change="onSkillFilePicked" />
          <button
            v-if="!data.studioRole"
            type="button"
            class="skill-upload"
            :disabled="skillUploading"
            @click.stop="pickSkillFile"
          >
            <el-icon :size="12"><Upload /></el-icon>
            {{ skillUploading ? '上传中…' : '上传技能' }}
          </button>
          <button
            v-if="!data.studioRole"
            type="button"
            class="skill-upload"
            title="导入本地文档，正文写进这个节点"
            @click.stop="actions.importTextFile(id)"
          >
            <el-icon :size="12"><FolderAdd /></el-icon>
            {{ data.file ? '换一个文件' : '导入文件' }}
          </button>
        </div>
        <button
          v-if="data.file"
          type="button"
          class="file-chip nodrag"
          :title="`${data.file.name} · ${data.file.chars} 字，点击查看全文`"
          @click.stop="actions.viewNodeFile(id)"
        >
          <el-icon :size="12"><Document /></el-icon>{{ data.file.name }}
        </button>
        <p class="skill-hint">
          {{
            data.studioRole
              ? '工作流固定使用官方流程技能，生成时按它拆场'
              : data.skillId
                ? '已接入下游生成节点，生成时按技能方法执行'
                : '未选择技能，可先到技能市场安装'
          }}
        </p>
      </div>

      <!-- 生成配置 -->
      <div v-else-if="type === 'CONFIG'" class="config-node">
        <label>
          <span>画幅</span>
          <select v-model="config.size" class="nodrag" @change="actions.commit()">
            <option value="1024x1024">1:1 方形 1024</option>
            <option value="1024x1792">9:16 竖版 1024×1792</option>
            <option value="1792x1024">16:9 横版 1792×1024</option>
            <option value="1280x720">16:9 视频 1280×720</option>
            <option value="720x1280">9:16 视频 720×1280</option>
          </select>
        </label>
        <label class="col">
          <span>统一前缀</span>
          <textarea v-model="config.prefix" class="nodrag nowheel" rows="2" placeholder="会加到下游每个提示词最前面" @change="actions.commit()" />
        </label>
        <label class="col">
          <span>负面提示词</span>
          <textarea v-model="config.negativePrompt" class="nodrag nowheel" rows="2" placeholder="例如：低清晰度、畸形手指" @change="actions.commit()" />
        </label>
        <label class="col">
          <span>统一后缀</span>
          <textarea v-model="config.suffix" class="nodrag nowheel" rows="2" placeholder="会追加到下游每个提示词末尾" @change="actions.commit()" />
        </label>
      </div>
    </div>

    <!-- 生成中：环形进度 + 已用秒数 + 取消（对齐 libTV 的节点态） -->
    <div v-if="running && (isMediaType || type === 'TEXT')" class="run-overlay">
      <div class="run-ring">
        <svg viewBox="0 0 44 44" aria-hidden="true">
          <circle class="run-track" cx="22" cy="22" r="18" />
          <circle
            class="run-bar"
            cx="22"
            cy="22"
            r="18"
            :stroke-dasharray="RUN_RING"
            :stroke-dashoffset="RUN_RING * (1 - runPercent / 100)"
          />
        </svg>
        <b>{{ runPercent }}%</b>
      </div>
      <span class="run-title">生成中</span>
      <span class="run-elapsed">已用 {{ runElapsed }} 秒</span>
      <div class="run-steps">
        <span class="run-step now">{{ stageLabel }}</span>
      </div>
      <span v-if="uploading" class="run-sub">上传到云存储，协作者需要公网地址</span>
      <div class="run-actions">
        <button type="button" class="run-cancel nodrag" @click.stop="actions.info(id)">详情</button>
        <button type="button" class="run-cancel nodrag" @click.stop="actions.cancel(id)">取消</button>
      </div>
    </div>

    <div v-if="running" class="run-progress"><i :style="{ width: `${Math.max(data.progress || 6, 4)}%` }" /></div>

    <Handle
      v-if="actions.canEdit"
      type="target"
      :position="Position.Left"
      class="cv-port left"
      :class="{ on: portsActive || selected, aside: portSide !== 'left' }"
      :style="portStyle"
      title="拖出连线，或接收上游"
    >
      <svg viewBox="0 0 20 20" aria-hidden="true">
        <circle class="port-face" cx="10" cy="10" r="9" />
        <path class="port-plus" d="M10 6.4v7.2M6.4 10h7.2" />
      </svg>
    </Handle>
    <Handle
      v-if="actions.canEdit"
      type="source"
      :position="Position.Right"
      class="cv-port right"
      :class="{ on: portsActive || selected, aside: portSide !== 'right' }"
      :style="portStyle"
      title="拖出连线到图片、视频或生成节点"
    >
      <svg viewBox="0 0 20 20" aria-hidden="true">
        <circle class="port-face" cx="10" cy="10" r="9" />
        <path class="port-plus" d="M10 6.4v7.2M6.4 10h7.2" />
      </svg>
    </Handle>
  </div>
</template>

<script setup lang="ts">
import { computed, inject, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import type { Component } from 'vue'
import { Handle, Position, useVueFlow } from '@vue-flow/core'
import {
  ArrowDown,
  ArrowLeft,
  ArrowRight,
  Camera,
  Close,
  CopyDocument,
  Box,
  Collection,
  Crop,
  Delete,
  Document,
  Download,
  Files,
  FolderAdd,
  FolderChecked,
  InfoFilled,
  Lock,
  MagicStick,
  Picture,
  PictureFilled,
  Plus,
  Scissor,
  Upload,
  VideoCamera,
  ZoomIn
} from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { skillApi } from '@/api'
import { apiErrorMessage } from '@/api/http'
import { specOf } from './nodeRegistry'
import { previewStepFor, previewUrl } from './mediaThumb'
import { CANVAS_ACTIONS, CANVAS_BUSY, stepVersion, VERSIONED_TYPES, type CanvasBusyState, type CanvasNodeData } from './actions'

const props = defineProps<{
  id: string
  data: CanvasNodeData
  selected?: boolean
  dragging?: boolean
  /** Vue Flow 透传：节点在画布里的位置（拖动时是响应式的） */
  position?: { x: number; y: number }
  /** Vue Flow 透传：节点尺寸（缩放/拖拽调整时是响应式的） */
  dimensions?: { width: number; height: number }
}>()

const actions = inject(CANVAS_ACTIONS)!
/** 本地处理（截帧/提取音频/截取）的进度：由画布页 provide，不写节点数据 */
const busyOps = inject<Record<string, CanvasBusyState> | null>(CANVAS_BUSY, null)
const busy = computed(() => busyOps?.[props.id] ?? null)
const hovered = ref(false)
const titleEditing = ref(false)
const titleDraft = ref('')
const titleInput = ref<HTMLInputElement | null>(null)

/** 标题默认只读文字，双击才进入编辑（hover 不做任何视觉提示）。 */
function startTitleEdit() {
  if (rootEl.value?.classList.contains('is-readonly')) {
    return
  }
  titleDraft.value = props.data.title ?? ''
  titleEditing.value = true
  nextTick(() => {
    titleInput.value?.focus()
    titleInput.value?.select()
  })
}

function finishTitleEdit() {
  if (!titleEditing.value) {
    return
  }
  const before = (titleDraft.value ?? '').trim()
  const after = (props.data.title ?? '').trim()
  titleEditing.value = false
  // 改名后同步引用：参考素材列表里的名字、提示词里的 @[ref:旧名] 都换成新名，
  // 否则引用会因为找不到旧标题而失效。
  if (after && before && after !== before) {
    actions.renameReferences(props.id, before, after)
  }
  actions.commit()
}

function cancelTitleEdit() {
  if (!titleEditing.value) {
    return
  }
  props.data.title = titleDraft.value
  titleEditing.value = false
}
const audioEl = ref<HTMLAudioElement | null>(null)
const audioPlaying = ref(false)
const audioDuration = ref(0)
const audioCurrent = ref(0)

/** 读 audio 元素的元数据：总时长在 loadedmetadata/durationchange 后才可靠。 */
function syncAudioTime() {
  const el = audioEl.value
  const d = el?.duration
  audioDuration.value = typeof d === 'number' && Number.isFinite(d) && d > 0 ? d : 0
  audioCurrent.value = el?.currentTime ?? 0
}

function onAudioTimeUpdate() {
  audioCurrent.value = audioEl.value?.currentTime ?? 0
}

function formatAudioTime(seconds: number) {
  const s = Math.max(0, Math.floor(seconds))
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`
}

/** 卡片右下角的播放时间：暂停时显示总长，播放中显示 0:03 / 0:12。 */
const audioTimeText = computed(() => {
  if (!audioDuration.value) {
    return ''
  }
  const total = formatAudioTime(audioDuration.value)
  return audioPlaying.value ? `${formatAudioTime(audioCurrent.value)} / ${total}` : total
})

/** 换素材后旧的时长不能留着，否则新音频显示上一段的长度。 */
watch(
  () => [props.data.url, props.data.type],
  () => {
    audioDuration.value = 0
    audioCurrent.value = 0
  }
)

/** 音频节点：点播放按钮才开始播，再点暂停（原生 audio 控件在 21:9 小节点里挤不下）。 */
function toggleAudioPlay() {
  const el = audioEl.value
  if (!el) {
    return
  }
  if (el.paused) {
    void el.play().catch(() => {
      audioPlaying.value = false
    })
  } else {
    el.pause()
  }
}

/**
 * 双击图片：进入产物预览（预览里还能滚轮继续放大）。
 * 同时吞掉事件，不让 Vue Flow 顺势放大画布、也不触发下载。
 */
function swallowImageDblClick(event: MouseEvent) {
  event.stopPropagation()
  event.preventDefault()
  actions.preview(props.id)
}

const type = computed(() => props.data.type)
/** 工作流节点绑定的官方技能名（锁定后只读展示）。 */
const studioSkillName = computed(() => {
  const row = actions.skills?.find((item) => item.skillId === props.data.skillId)
  return row ? `${row.name} · v${row.version}` : '官方流程技能'
})
const spec = computed(() => specOf(props.data.type))
const typeKey = computed(() => props.data.type.toLowerCase())
const statusKey = computed(() => (props.data.status || 'IDLE').toLowerCase())
const running = computed(() => props.data.status === 'RUNNING')
/** 图片/视频/音频节点才盖生成遮罩；文本与脚本节点没有产物进度可看。 */
const isMediaType = computed(() => ['IMAGE', 'VIDEO', 'AUDIO'].includes(String(props.data.type)))
/** 环形进度的周长（r=18）。 */
const RUN_RING = 2 * Math.PI * 18
const runPercent = computed(() => Math.min(100, Math.max(3, Math.round(Number(props.data.progress) || 8))))
/** 生成流程的四个阶段，节点遮罩里按顺序展示。 */
const GEN_STEPS = [
  { key: 'assets', label: '提取资产' },
  { key: 'fields', label: '核对字段' },
  { key: 'submit', label: '提交模型' },
  { key: 'waiting', label: '等待结果' }
] as const
/** 旧节点/刷新恢复的 RUNNING 没有阶段标记，按「已在等待结果」展示。 */
const stageIndex = computed(() => {
  const key = String(props.data.genStage || 'waiting')
  const index = GEN_STEPS.findIndex((step) => step.key === key)
  return index < 0 ? GEN_STEPS.length - 1 : index
})
/** 后端把产物转传云存储时置位：这一步要单独显示，否则用户以为卡在「等待结果」。 */
const uploading = computed(() => Boolean(props.data.uploading))
const stageLabel = computed(() => (uploading.value ? '上传素材' : GEN_STEPS[stageIndex.value].label))
/** 已用时间：从这次进入 RUNNING 开始算，节点卸载或状态变化即停。 */
const runElapsed = ref(0)
let runTimer: ReturnType<typeof setInterval> | null = null
let runStartedAt = 0
watch(
  running,
  (on) => {
    if (runTimer) {
      clearInterval(runTimer)
      runTimer = null
    }
    if (!on) {
      runElapsed.value = 0
      return
    }
    runStartedAt = Date.now()
    runElapsed.value = 0
    runTimer = setInterval(() => {
      runElapsed.value = Math.floor((Date.now() - runStartedAt) / 1000)
    }, 1000)
  },
  { immediate: true }
)
/** 有画面的图片 / 视频节点按 libTV 的形态渲染：标题浮在上方，素材本体当卡片。 */
/**
 * 连接端口跟随鼠标（对齐 libTV）：
 * - 鼠标在节点上移动时，左右两个「+」贴在鼠标同一高度；
 * - 鼠标离开节点后还留出 PORT_KEEP_DISTANCE 的感应区，超出去才隐藏，
 *   这样想点端口时不必精确回到节点里。
 */
const portsActive = ref(false)
const portFollowY = ref<number | null>(null)
/** 鼠标在节点的哪一半：只有这一侧的「+」会显示（左半区→左端口，右半区→右端口）。 */
const portSide = ref<'left' | 'right'>('right')
/** 节点外的感应距离（屏幕 px）：端口热区现在铺到边缘外 56px，跟着放宽。 */
const PORT_KEEP_DISTANCE = 56
/** 端口只在中段活动：上下各留 22% 给圆角和右下角缩放手柄，不贴到上下角落。 */
const PORT_EDGE_RATIO = 0.22

const portStyle = computed(() =>
  portFollowY.value == null ? undefined : { top: `${portFollowY.value.toFixed(1)}px` }
)

/** 鼠标高度换算成节点局部坐标（节点会被画布缩放，所以要除以 zoom）。 */
function updatePortFollow(event: PointerEvent, el: HTMLElement) {
  const rect = el.getBoundingClientRect()
  const zoom = zoomLevel.value || 1
  const height = rect.height / zoom
  const y = (event.clientY - rect.top) / zoom
  // 控制点落在一个「区域」里而不是贴着边线跑：上下各留一段，鼠标到角落时端口停在中段边界
  const pad = Math.max(14, height * PORT_EDGE_RATIO)
  portFollowY.value = Math.min(Math.max(y, pad), Math.max(pad, height - pad))
  // 以节点垂直中线分左右半圆：鼠标在哪半边就只出哪一侧的「+」
  portSide.value = event.clientX < rect.left + rect.width / 2 ? 'left' : 'right'
}

function outsideDistance(rect: DOMRect, x: number, y: number): number {
  const dx = Math.max(rect.left - x, 0, x - rect.right)
  const dy = Math.max(rect.top - y, 0, y - rect.bottom)
  return Math.hypot(dx, dy)
}

function onWindowPointerMove(event: PointerEvent) {
  const el = rootEl.value
  if (!el) {
    return
  }
  const rect = el.getBoundingClientRect()
  if (outsideDistance(rect, event.clientX, event.clientY) > PORT_KEEP_DISTANCE) {
    portsActive.value = false
    portFollowY.value = null
    window.removeEventListener('pointermove', onWindowPointerMove)
    return
  }
  updatePortFollow(event, el)
}

function onRootPointerEnter(event: MouseEvent) {
  hovered.value = true
  const el = rootEl.value
  if (!el) {
    return
  }
  portsActive.value = true
  updatePortFollow(event as PointerEvent, el)
  window.addEventListener('pointermove', onWindowPointerMove, { passive: true })
}

function onRootPointerMove(event: PointerEvent) {
  if (!portsActive.value) {
    portsActive.value = true
  }
  const el = rootEl.value
  if (el) {
    updatePortFollow(event, el)
  }
}

onBeforeUnmount(() => {
  window.removeEventListener('pointermove', onWindowPointerMove)
  if (runTimer) {
    clearInterval(runTimer)
    runTimer = null
  }
})

const hasMedia = computed(() => !!props.data.url && (props.data.type === 'IMAGE' || props.data.type === 'VIDEO'))
/**
 * 标题栏浮到卡片外侧，不占节点高度：
 * - 有产物的图片/视频：图片区域 = 整个节点，比例严格等于生成画幅，contain 才不会留黑边；
 * - 全新空图片节点：跟 libTV 一样标题也在外侧；一旦写了提示词还没产物，回到卡内显示提示词；
 * - 音频节点：卡片里只有波形，标题一律放外侧，和图片 / 视频保持一致，卡内全留给波形。
 */
const headOutside = computed(
  () =>
    type.value === 'AUDIO' ||
    ((type.value === 'IMAGE' || type.value === 'VIDEO') && !!props.data.url) ||
    (type.value === 'IMAGE' && !(props.data.prompt || '').trim())
)

/**
 * 胶囊工具条：只在选中（点节点）后才出现，不再跟着 hover 走。
 * - 按 1/zoom 反向缩放：画布滚轮缩放时，屏幕上尺寸与间距恒定；
 * - 上方空间不够（节点顶到画布上沿 / 被顶部浮条压住）时，压到卡片上沿内侧，
 *   保证整条胶囊永远落在可视区内，不被 .vue-flow__viewport 的 overflow 裁掉。
 */
const GAP = 6 // 胶囊与节点 / 标题之间的间距（屏幕 px）
const EDGE = 8 // 距画布可视区的最小留白（屏幕 px）
const TITLE_OUTSIDE_H = 30 // 标题浮到卡片外时的占位：24px 高 + 6px 间距（局部 px）
const CAPSULE_FALLBACK_H = 36

const { viewport: canvasViewport } = useVueFlow()
/** 不同版本里 viewport 可能是 ref，也可能是被 reactive 解包后的对象，两种都兜一下。 */
const viewportState = computed(() => {
  const raw = canvasViewport as unknown as {
    value?: { x?: number; y?: number; zoom?: number }
    x?: number
    y?: number
    zoom?: number
  }
  const value = raw.value ?? raw
  const zoom = Number(value?.zoom)
  return {
    x: Number(value?.x) || 0,
    y: Number(value?.y) || 0,
    zoom: zoom > 0 ? zoom : 1
  }
})
const zoomLevel = computed(() => viewportState.value.zoom)
const toolsScale = computed(() => 1 / zoomLevel.value)

/**
 * 媒体本体是否挂载真实 <img>/<video>。
 *
 * 不用 IntersectionObserver：它自身在缩放时要在主线程跑 computeIntersections
 * （实测占 36ms）。也不用每帧几何计算：几百个节点每帧一次扛不住。
 * 改为「视口停稳后算一次」——viewportBusy 落下沿时用一次几何判断刷新，
 * 缩放过程中沿用上一次结果，主线程零负担。
 *
 * 图片不设缩放门槛：缩多小都显示，与 libTV 一致。视频见 videoVisible。
 */
/** 视口外多大范围仍保留媒体（屏幕 px）。 */
const MEDIA_BUFFER = 220

const mediaInViewport = ref(true)

/** 停稳后按当前视口刷新一次媒体可见性。 */
function refreshMediaVisibility() {
  const r = cardRect.value
  const f = frame
  const right = r.left + r.width
  const bottom = r.top + r.height
  mediaInViewport.value =
    right + MEDIA_BUFFER >= f.left &&
    r.left - MEDIA_BUFFER <= f.right &&
    bottom + MEDIA_BUFFER >= f.top &&
    r.top - MEDIA_BUFFER <= f.bottom
}

watch(
  () => actions.viewportBusy.value,
  (busy) => {
    if (!busy) refreshMediaVisibility()
  }
)

const imageVisible = computed(() => mediaInViewport.value)

/* ---------- 视频封面：按产物 url 缓存首帧，切版本时跟着换 ---------- */
/**
 * 以前只截一次首帧（posterTried 全局锁）：翻到第 2 个版本后 posterUrl 还是旧视频的画面，
 * 看起来就像「切了没反应」。改成按 url 缓存，当前 url 没有封面时回退到 <video> 首帧，
 * 切到哪一版就显示哪一版。
 */
/** 每个产物 url 的首帧 dataURL，翻回老版本时不用重新解码。 */
const posterFrames = ref<Record<string, string>>({})
/** 正在截帧的 url：同一版本不重复解码。 */
const posterPending = new Set<string>()
/** 跨域污染 canvas 等失败过的 url：不再反复重试，交给 <video> 当封面。 */
const posterFailed = new Set<string>()
/** 一个节点最多缓存 8 帧，翻过几十版也不会一直吃内存。 */
const POSTER_CACHE_LIMIT = 8

/** 云端视频封面直接用七牛转码接口截首帧（约 30KB 图片），避免下载整段视频再解码截帧。 */
const cloudPosterFailed = ref<Set<string>>(new Set())

function cloudPosterFor(url: string): string {
  if (!/^https?:\/\//i.test(url)) {
    return ''
  }
  if (cloudPosterFailed.value.has(url)) {
    return ''
  }
  return url + (url.includes('?') ? '&' : '?') + 'vframe/jpeg/offset/0'
}

const posterUrl = computed(() => {
  const url = String(props.data.url || '')
  if (!url) {
    return ''
  }
  const cached = posterFrames.value[url]
  if (cached) {
    return cached
  }
  return cloudPosterFor(url)
})

/** 七牛截图失败（比如本地/外部链接）：清掉该地址，回退到 <video> 截帧。 */
function onCloudPosterError(url: string) {
  if (!url) {
    return
  }
  const next = new Set(cloudPosterFailed.value)
  next.add(url)
  cloudPosterFailed.value = next
}

function rememberPoster(url: string, dataUrl: string) {
  const frames: Record<string, string> = { ...posterFrames.value, [url]: dataUrl }
  const keys = Object.keys(frames)
  while (keys.length > POSTER_CACHE_LIMIT) {
    delete frames[keys.shift()!]
  }
  posterFrames.value = frames
}

function capturePoster(url: string) {
  const video = document.createElement('video')
  video.muted = true
  video.playsInline = true
  // 要拿到首帧必须真正加载数据，metadata 模式不会触发 loadeddata
  video.preload = 'auto'
  video.crossOrigin = 'anonymous'
  let captured = false
  const cleanup = () => {
    video.onloadeddata = null
    video.onseeked = null
    video.onerror = null
    video.removeAttribute('src')
    video.load()
    posterPending.delete(url)
  }
  const grab = () => {
    if (captured) {
      return
    }
    captured = true
    try {
      const canvas = document.createElement('canvas')
      canvas.width = video.videoWidth
      canvas.height = video.videoHeight
      if (!canvas.width || !canvas.height) {
        throw new Error('empty frame')
      }
      canvas.getContext('2d')?.drawImage(video, 0, 0, canvas.width, canvas.height)
      rememberPoster(url, canvas.toDataURL('image/jpeg', 0.72))
    } catch {
      // 跨域视频会污染 canvas，拿不到就继续用静音 video 当封面
      posterFailed.add(url)
    } finally {
      cleanup()
    }
  }
  video.onloadeddata = () => {
    // 0.1s 处比第 0 帧更稳，避免开头黑场；seek 不来也要在 800ms 后硬截
    try {
      video.currentTime = 0.1
    } catch {
      grab()
      return
    }
    window.setTimeout(grab, 800)
  }
  video.onseeked = grab
  video.onerror = () => {
    captured = true
    posterFailed.add(url)
    cleanup()
    // 视频帧取不到：多半是素材没上云（对端只有 /files 路径），请求素材方自动上云
    actions.requestPublish?.(props.id)
  }
  video.src = url
}

watch(
  [() => props.data.url, () => props.data.type, () => mediaInViewport.value],
  ([url, type, visible]) => {
    const key = String(url ?? '')
    if (type !== 'VIDEO' || !key || !visible) {
      return
    }
    if (posterFrames.value[key] || posterPending.has(key) || posterFailed.has(key)) {
      return
    }
    // 云端视频有七牛截图封面：不再下载视频解码截帧
    if (cloudPosterFor(key)) {
      return
    }
    posterPending.add(key)
    // 错开一点，避免刚进视口时几十个节点同时解码
    window.setTimeout(() => {
      if (posterPending.has(key)) {
        capturePoster(key)
      }
    }, 260)
  },
  { immediate: true }
)

/** 卸载后清掉排队标记：延时回调会先查集合，不再给已销毁的节点截帧。 */
onBeforeUnmount(() => {
  posterPending.clear()
})
/**
 * 节点里显示的图片不是原图，而是降采样后的预览图（见 mediaThumb.ts）。
 *
 * 产物多为 3840×2160、4~6MB：33MB 解码位图塞进 352px 的卡片后，缩放到 16%
 * 全览时几十张 4K 纹理同时重采样，主线程闲着也掉帧。预览图长边 1024，
 * 最大 2.6× 缩放下仍不糊；下载 / 打开大图 / 导出继续用原图。
 */
/** 缩略图不可用（旧后端 / 外链下不下来）时回退原图，保证不会出现空白卡片。 */
const thumbFailed = ref(false)
/** 当前预览档位：随缩放停稳后的屏显宽度变化，全览时只取 128 档。
 *  初值保守取 256（画布打开瞬间通常是很小的适配缩放），停稳后按实际宽度调整。 */
const previewStep = ref(256)
const imageSrc = ref('')
let imageSeq = 0

function nodeScreenWidth() {
  return (Number(props.dimensions?.width) || 352) * zoomLevel.value
}

function syncPreviewStep() {
  if (thumbFailed.value) {
    return
  }
  const next = previewStepFor(nodeScreenWidth(), window.devicePixelRatio || 1)
  if (next !== previewStep.value) {
    previewStep.value = next
    loadImage()
  }
}

/** 预加载新档位，加载完再替换 src：切换过程中旧图留着，不会闪一下空白。 */
function loadImage() {
  const url = props.data.url
  if (!url || props.data.type !== 'IMAGE') {
    imageSeq++
    imageSrc.value = ''
    return
  }
  if (thumbFailed.value) {
    imageSrc.value = String(url)
    return
  }
  const src = previewUrl(String(url), previewStep.value)
  if (src === imageSrc.value) {
    return
  }
  const seq = ++imageSeq
  const probe = new Image()
  probe.decoding = 'async'
  probe.onload = () => {
    if (seq === imageSeq) {
      imageSrc.value = src
    }
  }
  probe.onerror = () => {
    if (seq !== imageSeq) {
      return
    }
    // 缩略图接口不可用：回退原图（外链就是直连原地址）
    thumbFailed.value = true
    imageSrc.value = String(url)
  }
  probe.src = src
}

/** <img> 自身报错（预览图也打不开）时回退原图，避免卡片一直空着。 */
function onImageError() {
  if (thumbFailed.value) {
    return
  }
  thumbFailed.value = true
  imageSrc.value = String(props.data.url || '')
  // 图片加载失败：如果是本机路径或对端拿不到，请求素材方上云
  actions.requestPublish?.(props.id)
}

watch(
  [() => props.data.url, () => props.data.type],
  () => {
    thumbFailed.value = false
    imageSeq++
    imageSrc.value = ''
    loadImage()
  },
  { immediate: true }
)

// 缩放/平移停稳后再换档位：过程中沿用当前图，滚轮不会因为换图反复请求
watch(
  () => actions.viewportBusy.value,
  (busy) => {
    if (!busy) {
      syncPreviewStep()
    }
  }
)

// 手动拉大节点后也该换成更清晰的档位
watch(
  () => props.dimensions?.width,
  () => syncPreviewStep()
)

/**
 * 视频比图片重得多：每个 <video> 都有解码器和合成层，实测 150 个视频节点缩放时
 * P95 66ms（同数量纯图片只要 16.7ms）。所以视频只在真正要看的场景才挂载：
 * 悬停或选中。其余情况用静态占位——这样常规浏览（全览、缩放、平移）完全无视频
 * 开销，需要看时鼠标移上去即播，和剪辑软件"点开才解码"的思路一致。
 *
 * hovered 直接驱动工具条不能加延迟，这里单独用一个延迟的 hover：
 * 鼠标快速划过一排节点时不会反复挂载/卸载 <video>。
 */
const videoHover = ref(false)
let videoHoverTimer: ReturnType<typeof setTimeout> | null = null
watch(hovered, (on) => {
  if (videoHoverTimer) {
    clearTimeout(videoHoverTimer)
    videoHoverTimer = null
  }
  if (on) {
    videoHoverTimer = setTimeout(() => {
      videoHover.value = true
      videoHoverTimer = null
    }, 120)
  } else {
    videoHover.value = false
  }
})
onBeforeUnmount(() => {
  if (videoHoverTimer) clearTimeout(videoHoverTimer)
})

/** 视频节点不内嵌播放器：点中间的播放键走产物大预览，在弹窗里放大播放。 */
function openVideoPreview() {
  actions.preview(props.id)
}

const rootEl = ref<HTMLElement | null>(null)
const toolsEl = ref<HTMLElement | null>(null)
const toolsSize = reactive({ width: 0, height: CAPSULE_FALLBACK_H })
/** 画布可视区（屏幕坐标）：胶囊只能活在这块区域里，越界就会被 overflow 裁掉。 */
const frame = reactive({ top: 0, left: 0, right: 0, bottom: 0, topInset: EDGE })

function measureFrame() {
  const el = rootEl.value
  const pane = el?.closest('.vue-flow__pane') as HTMLElement | null
  if (!pane) return
  const rect = pane.getBoundingClientRect()
  frame.top = rect.top
  frame.left = rect.left
  frame.right = rect.right
  frame.bottom = rect.bottom
  // 顶部浮条（面包屑 / Agent / 导出…）压在画布上，胶囊别钻到它底下
  const bar = (el?.closest('.canvas-root') as HTMLElement | null)?.querySelector('.topbar')
  const barBottom = bar ? bar.getBoundingClientRect().bottom : 0
  frame.topInset = Math.max(EDGE, barBottom - rect.top + GAP)
}

/** 节点卡片在屏幕上的位置与尺寸（跟着拖动、缩放一起走）。 */
const cardRect = computed(() => {
  const { x, y, zoom } = viewportState.value
  const position = props.position ?? { x: 0, y: 0 }
  const size = props.dimensions ?? { width: 0, height: 0 }
  return {
    top: frame.top + y + (Number(position.y) || 0) * zoom,
    left: frame.left + x + (Number(position.x) || 0) * zoom,
    width: (Number(size.width) || 0) * zoom,
    height: (Number(size.height) || 0) * zoom
  }
})

/** 上方（含标题）放得下就浮在节点上方，放不下就压到卡片上沿内侧。 */
const toolsPlacement = computed<'above' | 'inside'>(() => {
  const { zoom } = viewportState.value
  const above = headOutside.value ? TITLE_OUTSIDE_H * zoom + GAP : GAP
  return cardRect.value.top - above - toolsSize.height >= frame.top + frame.topInset ? 'above' : 'inside'
})

const toolsAnchorStyle = computed(() => {
  const { zoom } = viewportState.value
  const rect = cardRect.value
  if (toolsPlacement.value === 'above') {
    const above = headOutside.value ? TITLE_OUTSIDE_H * zoom + GAP : GAP
    return { top: 'auto', bottom: `calc(100% + ${(above / zoom).toFixed(2)}px)` }
  }
  // 贴住卡片上沿内侧；卡片本身已经顶出画布时，至少落在浮条下方，不跟着跑出屏幕
  const safeTop = frame.top + frame.topInset
  const top = Math.max(rect.top, safeTop) + EDGE
  return { top: `${((top - rect.top) / zoom).toFixed(2)}px`, bottom: 'auto' }
})

const toolsStyle = computed(() => {
  const { zoom } = viewportState.value
  const rect = cardRect.value
  const width = toolsSize.width
  const centerX = rect.left + rect.width / 2
  // 胶囊比节点宽时，靠边的节点会把两端顶出画布：整体挪回来
  let shift = 0
  if (width > 0) {
    const min = frame.left + EDGE + width / 2
    const max = frame.right - EDGE - width / 2
    if (max >= min) {
      shift = (Math.min(Math.max(centerX, min), max) - centerX) / zoom
    }
  }
  return {
    transform: `translateX(calc(-50% + ${shift.toFixed(2)}px)) scale(${toolsScale.value.toFixed(4)})`,
    transformOrigin: toolsPlacement.value === 'above' ? 'bottom center' : 'top center'
  }
})

/** 单选才浮出胶囊：框选一堆节点时不该满屏工具条；节点整块滑出画布时也收起来。 */
const showTools = computed(() => {
  // 只读成员不显示胶囊：上面的按钮点了也不会保存，反而误导
  if (!actions.canEdit) return false
  // 按下/拖动过程中不显示胶囊，松手后才出现（拖动结束由 dragStop 重新选中）
  if (props.dragging) return false
  if (!props.selected || actions.selectionCount !== 1) return false
  const rect = cardRect.value
  return (
    rect.top + rect.height > frame.top &&
    rect.top < frame.bottom &&
    rect.left + rect.width > frame.left &&
    rect.left < frame.right
  )
})

function upscaleHint() {
  actions.notify('AI 超分通道尚未接入，先用「图生图」重新生成更高清的版本', 'info')
}
const promptShort = computed(() => (props.data.prompt || '').replace(/\s+/g, ' ').trim().slice(0, 54))
/** 创建者徽标：协同画布上按人区分节点；旧数据没有 createdBy 就不显示 */
const creator = computed(() => {
  const raw = props.data.createdBy as { name?: string; color?: string } | null | undefined
  const name = (raw?.name || '').trim()
  if (!name) {
    return null
  }
  return { name, color: raw?.color || '#6ea8ff', initial: (Array.from(name)[0] ?? '?').toUpperCase() }
})

/**
 * 状态点的悬浮文案：失败时直接给错误原文。
 * 卡片上不再挂错误条——长文本会把媒体节点撑开、溢到卡片下方压住画布；
 * 完整报错留在检查器面板，鼠标停在红点上也能看到。
 */
const statusText = computed(() => {
  if (statusKey.value === 'error') {
    return (props.data.error || '').trim() || '生成失败'
  }
  return ({ idle: '就绪', running: '生成中', done: '已完成' })[statusKey.value] ?? ''
})

/** 同一节点保留多个产物版本时的翻页徽章（图片/视频/音频）。 */
const versions = computed(() => props.data.versions ?? [])
const versionIndex = computed(() => {
  const index = props.data.versionIndex
  return Number.isInteger(index) && (index as number) >= 0 && (index as number) < versions.value.length
    ? (index as number)
    : Math.max(versions.value.length - 1, 0)
})
const showVersionBadge = computed(() => VERSIONED_TYPES.has(props.data.type) && versions.value.length > 1)
const versionText = computed(() => `${versionIndex.value + 1}/${versions.value.length}`)

/** 循环切换产物版本：左箭头上一版、右箭头下一版，切换后跟随持久化。 */
function cycleVersion(offset: -1 | 1) {
  stepVersion(props.data, offset)
  actions.fitMedia(props.id)
  actions.commit()
}

const shots = computed(() => props.data.shots ?? [])

/** 分镜卡片底部的状态小标：镜头数 + 白膜首帧数（都来自分镜节点的 v2 数据）。 */
const storyboardSummary = computed(() => {
  const stills = props.data.whiteModel?.stills?.length ?? 0
  if (!stills) {
    return `${shots.value.length} 镜`
  }
  return `${shots.value.length} 镜 · 白膜首帧 ${stills}`
})
/** 技能节点上传：选一份 .md，直接导入成私有技能并设为本节点的技能。 */
const skillFileInput = ref<HTMLInputElement | null>(null)
const skillUploading = ref(false)

function pickSkillFile() {
  skillFileInput.value?.click()
}

async function onSkillFilePicked(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file || skillUploading.value) {
    return
  }
  skillUploading.value = true
  try {
    const contentMd = await file.text()
    if (!contentMd.trim()) {
      ElMessage.warning('文件是空的')
      return
    }
    if (contentMd.length > 60 * 1024) {
      ElMessage.warning('技能正文超过 60KB：生成任务提示词上限 64KB，请先精简')
      return
    }
    const view = await skillApi.importSkill({
      name: file.name.replace(/\.md$/i, '') || '上传的技能',
      contentMd,
      category: 'GENERAL',
      updateIfExists: true
    })
    await actions.reloadSkills()
    props.data.skillId = view.id
    actions.commit()
    ElMessage.success(`已导入并选用「${view.name}」v${view.latestVersion}`)
  } catch (e) {
    ElMessage.error(apiErrorMessage(e) || '导入失败')
  } finally {
    skillUploading.value = false
  }
}

const config = computed(() => {
  if (!props.data.config) {
    props.data.config = { size: '1024x1024', negativePrompt: '', suffix: '', prefix: '' }
  }
  // 旧数据没有统一前缀：补一个空串，避免 v-model 绑到 undefined
  if (props.data.config.prefix === undefined) {
    props.data.config.prefix = ''
  }
  return props.data.config
})

interface NodeTool {
  id: string
  label: string
  icon: Component
  danger?: boolean
  divider?: boolean
  dropdown?: 'frames' | 'processing'
  run: () => void
}

type MenuKind = 'frames' | 'processing'
type FrameMode = 'CURRENT' | 'FIRST' | 'LAST'

const FRAME_MENU = [
  { command: 'FRAME:CURRENT', label: '截取当前帧' },
  { command: 'FRAME:FIRST', label: '截取首帧' },
  { command: 'FRAME:LAST', label: '截取尾帧' }
]

function menuItems(kind: MenuKind) {
  return kind === 'frames' ? FRAME_MENU : []
}

/** 菜单项：关键帧三项走 ffmpeg 截取。音视频分离已拆成独立按钮，不再走下拉。 */
function onMenuCommand(kind: MenuKind, command: string | number | object) {
  if (kind === 'frames') {
    const mode = String(command).replace('FRAME:', '') as FrameMode
    actions.extractFrame(props.id, mode)
  }
}

/** 白膜计划卡摘要：列出预演段（组号-镜号），空计划写「本场不录」。 */
const whiteModelSummary = computed(() => {
  const plans =
    (props.data.whiteModelPlans as
      | Array<{ storyboard?: number; shots?: number[]; purpose?: string; prompt?: string }>
      | undefined) ?? []
  if (!plans.length) {
    return '本场不录：全部镜头用导演台站位图'
  }
  return plans
    .map((plan) => {
      const body = String(plan.prompt ?? '').trim() || plan.purpose || ''
      return `${plan.storyboard}-${(plan.shots ?? []).join('/')}${body ? ` ${body}` : ''}`
    })
    .join('；')
})

/** 导演台节点的一行摘要：物体数 / 机位数。 */
const stage3dSummary = computed(() => {
  const stage = props.data.stage3d
  if (!stage) {
    return '还未编辑：双击打开，摆站位 / 调机位 / 截图'
  }
  const states = stage.states?.length ?? 0
  return `物体 ${stage.objects?.length ?? 0} · 机位 ${stage.shots?.length ?? 0}${states ? ` · 站位 ${states}` : ''}`
})

const tools = computed<NodeTool[]>(() => {
  const list: NodeTool[] = []
  const hasMedia = !!props.data.url
  // 导演台只给分镜节点（用它的第一行分镜摆机位）与导演台节点自己；
  // 图片/视频/技能/文本上没有场景可摆，这个按钮只会多一个空壳入口。
  const stageTool: NodeTool = { id: 'stage3d', label: '导演台', icon: Box, run: () => actions.openStage3D(props.id) }
  const isClip = props.data.type === 'VIDEO' || props.data.type === 'AUDIO'
  // 左侧是查看与加工：信息 / 下载 / 音视频截取；「预览」按参考图放到右侧。
  if (hasMedia) {
    list.push({ id: 'info', label: '信息', icon: InfoFilled, run: () => actions.info(props.id) })
    if (props.data.type === 'VIDEO') {
      // 对齐参考产品：关键帧截取 / 视频处理都做成下拉胶囊。
      list.push({ id: 'frames', label: '关键帧截取', icon: Camera, dropdown: 'frames', run: () => {} })
      list.push({ id: 'extract-audio', label: '音频分离', icon: Scissor, run: () => actions.extractAudio(props.id) })
      // 视频截取紧跟在音频分离右边
      list.push({ id: 'trim', label: '视频截取', icon: Crop, run: () => actions.openTrim(props.id) })
      list.push({ id: 'upscale', label: '超分', icon: MagicStick, run: () => actions.upscale(props.id) })
    }
    list.push({ id: 'download', label: '下载', icon: Download, run: () => actions.download(props.id) })
    if (props.data.type === 'AUDIO') {
      // 音频节点：按时间区间截取，替代「存素材」。
      list.push({ id: 'trim', label: '截取', icon: Crop, run: () => actions.openTrim(props.id) })
    } else if (!isClip) {
      list.push({
        id: 'save',
        label: props.data.assetId ? '已入库' : '存素材',
        icon: props.data.assetId ? FolderChecked : FolderAdd,
        run: () => actions.saveToAssets(props.id)
      })
    }
    list.push({ id: 'divider', label: '', icon: Delete, divider: true, run: () => {} })
  }
  // 预览按参考图放到最右侧。
  if (hasMedia) {
    list.push({ id: 'preview', label: '预览', icon: ZoomIn, run: () => actions.preview(props.id) })
  }
  if (props.data.type === 'SCRIPT' || props.data.type === 'STAGE3D') {
    list.push(stageTool)
  }
  return list
})

/** 画布可视区会随窗口 / 侧栏变化，量一次不够；胶囊尺寸也要跟内容变化。 */
let frameObserver: ResizeObserver | null = null
let toolsObserver: ResizeObserver | null = null

onMounted(() => {
  if (spec.value.capability) {
    actions.ensureModels(type.value)
  }
  measureFrame()
  const pane = rootEl.value?.closest('.vue-flow__pane')
  if (pane && typeof ResizeObserver !== 'undefined') {
    frameObserver = new ResizeObserver(measureFrame)
    frameObserver.observe(pane)
  }
  // 媒体可见性延迟到首帧后再算一次（此时 frame / dimensions 才有值）
  requestAnimationFrame(refreshMediaVisibility)
})

onBeforeUnmount(() => {
  frameObserver?.disconnect()
  toolsObserver?.disconnect()
})

/** 胶囊的宽高（布局尺寸 = 屏幕尺寸，因为 1/zoom 与画布缩放正好抵消）。 */
watch(toolsEl, (el) => {
  toolsObserver?.disconnect()
  if (!el) {
    toolsSize.width = 0
    toolsSize.height = CAPSULE_FALLBACK_H
    return
  }
  const sync = () => {
    toolsSize.width = el.offsetWidth
    toolsSize.height = el.offsetHeight || CAPSULE_FALLBACK_H
  }
  sync()
  if (typeof ResizeObserver !== 'undefined') {
    toolsObserver = new ResizeObserver(sync)
    toolsObserver.observe(el)
  }
})
</script>

<style scoped>
.cv-node {
  --head-h: 30px;
  position: relative;
  display: flex;
  box-sizing: border-box;
  width: 100%;
  height: 100%;
  flex-direction: column;
  border: 1px solid var(--cv-node-border);
  border-radius: 12px;
  background: var(--cv-node);
  box-shadow: var(--cv-node-shadow);
  color: var(--cv-text);
  font-size: 12px;
  transition: border-color 0.14s ease, box-shadow 0.14s ease;
}

/** 打组背板（Group）：整块浅色圆角板 + 左上角组名，成员卡片浮在其上。 */
.cv-node.k-frame {
  border: 1px solid var(--cv-node-border);
  border-radius: 18px;
  background: rgba(255, 255, 255, 0.045);
  box-shadow: none;
  padding: 34px 14px 14px;
}

.cv-node.k-frame.selected {
  border-color: var(--cv-accent-line);
  box-shadow: 0 0 0 1px var(--cv-accent-line);
}

.group-plate {
  position: absolute;
  top: 9px;
  left: 14px;
  right: 14px;
  pointer-events: none;
}

.group-title {
  width: 160px;
  padding: 2px 6px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--cv-muted);
  font-size: 13px;
  font-weight: 500;
  pointer-events: auto;
}

.group-title:hover,
.group-title:focus {
  background: rgba(255, 255, 255, 0.06);
  outline: none;
}

.cv-node:hover {
  border-color: var(--cv-node-border-hover);
  box-shadow: var(--cv-node-shadow-hover);
}

.cv-node.selected {
  border-color: var(--cv-accent-line);
  box-shadow: 0 0 0 1px var(--cv-accent-line), var(--cv-node-shadow-hover);
}

.cv-node.st-error {
  border-color: rgba(248, 113, 113, 0.6);
}

.node-head {
  display: flex;
  flex: none;
  align-items: center;
  gap: 6px;
  height: var(--head-h);
  padding: 0 8px;
  border-bottom: 1px solid var(--cv-divider);
}

.kind {
  display: inline-flex;
  flex: none;
  align-items: center;
  gap: 4px;
  color: var(--node-accent, var(--cv-muted));
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.01em;
}

.node-title {
  flex: 1;
  min-width: 0;
  height: 22px;
  padding: 0 4px;
  border: 1px solid transparent;
  border-radius: 5px;
  background: transparent;
  color: var(--cv-text);
  font-size: 12px;
  font-weight: 600;
}

.node-title::placeholder {
  color: var(--cv-faint);
  font-weight: 500;
}

/* 只读态：普通文字，hover 不出现边框/底色，双击才变输入框 */
.node-title.static {
  display: flex;
  align-items: center;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
  cursor: default;
}

.node-title.editing,
.node-title.editing:focus {
  border-color: var(--cv-node-border);
  background: var(--cv-surface);
  outline: none;
}

/* 多版本产物翻页徽章：‹ [图层] n/m ›，浅色胶囊对齐参考控件。 */
.version-badge {
  display: inline-flex;
  flex: none;
  align-items: center;
  gap: 0;
  height: 19px;
  padding: 0 1px;
  border: 1px solid var(--cv-divider);
  border-radius: 999px;
  background: var(--cv-tools);
  color: var(--cv-text);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.vb-arrow,
.vb-count {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 15px;
  border: 0;
  border-radius: 999px;
  background: transparent;
  color: inherit;
  cursor: pointer;
}

.vb-arrow {
  width: 15px;
  padding: 0;
}

.vb-arrow:hover {
  background: var(--cv-hover, rgba(127, 127, 127, 0.14));
}

.vb-count {
  gap: 2px;
  padding: 0 2px;
  font-size: 10px;
  line-height: 1;
  cursor: default;
}

.vb-count em {
  font-style: normal;
  font-weight: 600;
}

.status-dot {
  flex: none;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--cv-faint);
}

/* 创建者徽标：协同画布上区分节点是谁建的，颜色跟着人走 */
.creator-badge {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 17px;
  height: 17px;
  border-radius: 50%;
  background: var(--creator-color, #6ea8ff);
  color: #fff;
  font-size: 10px;
  font-weight: 700;
  line-height: 1;
  letter-spacing: 0;
  user-select: none;
  box-shadow: 0 0 0 1.5px rgba(0, 0, 0, 0.22);
}

.status-dot.running {
  background: #a78bfa;
  box-shadow: 0 0 7px rgba(167, 139, 250, 0.8);
  animation: cv-pulse 1.1s ease-in-out infinite;
}

.status-dot.done {
  background: #3ddc97;
}

.status-dot.error {
  background: #f87171;
}

@keyframes cv-pulse {
  50% {
    opacity: 0.35;
  }
}

.node-body {
  position: relative;
  flex: 1;
  min-height: 0;
  padding: 8px;
}

.node-body.no-pad {
  padding: 0;
}

.text-area {
  width: 100%;
  height: 100%;
  min-height: 60px;
  resize: none;
  border: 0;
  background: transparent;
  color: var(--cv-text);
  font-family: inherit;
  font-size: 12.5px;
  line-height: 1.7;
  outline: none;
}

/* 文本节点卡片只显示图标，正文在底部提示词条 / 检查器里编辑 */
.text-icon {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 100%;
  color: var(--cv-faint);
}

.text-area::placeholder {
  color: var(--cv-faint);
}

.text-area.small {
  min-height: 52px;
  height: 52px;
  margin-top: 8px;
  padding: 6px 7px;
  border: 1px solid var(--cv-node-border);
  border-radius: 7px;
  background: var(--cv-surface);
  font-size: 11.5px;
}

.media {
  position: relative;
  display: flex;
  width: 100%;
  height: 100%;
  align-items: center;
  justify-content: center;
  border-radius: 8px;
  /* overflow:hidden 会给每个媒体节点强制建一个裁剪合成层，几百个节点缩放时
     Layerize 开销成倍放大（实测 500 媒体节点 238-814ms，纯文本节点仅 82ms）。
     改由 img/video 自身的圆角裁剪，container 不再建层。 */
  contain: paint;
}

.media img,
.media video {
  width: 100%;
  height: 100%;
  /* 铺满卡片：contain 会在比例不一致时留出空白缝（拖拽改过尺寸尤其明显） */
  object-fit: cover;
  display: block;
  border-radius: 8px;
  background: var(--cv-canvas-deep);
}

/* 视口外的媒体占位：不创建 <video>/<img>，避免几百个解码器拖垮合成 */
.media-offscreen {
  display: flex;
  width: 100%;
  height: 100%;
  align-items: center;
  justify-content: center;
  border-radius: 8px;
  background: var(--cv-canvas-deep);
  color: var(--cv-text-faint, var(--cv-dashed));
  opacity: 0.5;
}

/* 视频封面：节点里不放播放器，只留首帧 + 中间的播放键 */
.video-cover {
  position: relative;
  width: 100%;
  height: 100%;
  overflow: hidden;
  border-radius: 8px;
  background: var(--cv-canvas-deep);
}

.video-cover .video-poster {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

/* 播放键：屏幕尺寸恒定（除掉画布缩放），缩到 50% 也点得到 */
.video-play-btn {
  position: absolute;
  top: 50%;
  left: 50%;
  display: grid;
  width: 46px;
  height: 46px;
  place-items: center;
  padding: 0;
  border: 0;
  border-radius: 50%;
  background: rgba(10, 11, 14, 0.52);
  color: #fff;
  cursor: pointer;
  /* 跟着节点/画布一起缩放：不再抵消画布缩放，缩小视图时不会显得又大又挡画面 */
  transform: translate(-50%, -50%);
  transition: background 0.16s ease, transform 0.16s ease;
}

.video-play-btn svg {
  width: 22px;
  height: 22px;
  fill: currentColor;
}

.video-play-btn:hover {
  background: var(--node-accent, #a78bfa);
  transform: translate(-50%, -50%) scale(1.08);
}

.media-empty {
  display: flex;
  width: 100%;
  height: 100%;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  border: 1px dashed var(--cv-dashed);
  border-radius: 8px;
  color: var(--cv-faint);
  text-align: center;
}

/* 图片已有提示词但还没生成：虚线框里居中显示提示词（对齐 libTV） */
.media-ghost {
  position: absolute;
  inset: 10px;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 12px 16px;
  border: 1px dashed var(--cv-dashed);
  border-radius: 8px;
  color: var(--cv-muted);
  text-align: center;
}

.media-ghost span {
  display: -webkit-box;
  overflow: hidden;
  font-size: 12px;
  line-height: 1.7;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 5;
}

/* 图片空态（对齐 libTV）：中间大占位图，左下「尝试」两种起步方式 */
.media-try {
  position: relative;
  width: 100%;
  height: 100%;
}

.try-ph {
  position: absolute;
  top: 34%;
  left: 50%;
  color: var(--cv-muted);
  opacity: 0.4;
  transform: translate(-50%, -50%);
}

.try-list {
  position: absolute;
  bottom: 20%;
  left: 13px;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
}

.try-list p {
  margin: 0 0 4px;
  color: var(--cv-faint);
  font-size: 10.5px;
}

.try-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 22px;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--cv-text);
  font-family: inherit;
  font-size: 11.5px;
  opacity: 0.82;
  cursor: pointer;
}

.try-item:hover {
  opacity: 1;
}

.try-item .el-icon {
  color: var(--cv-faint);
}

.try-item:hover .el-icon {
  color: var(--cv-text);
}

.media-empty p {
  color: var(--cv-muted);
  font-size: 11.5px;
}

.media-empty span {
  max-width: 90%;
  line-height: 1.5;
  font-size: 10.5px;
}

/* 生成中的整卡遮罩：环形进度 + 已用秒数 + 取消 */
.run-overlay {
  position: absolute;
  inset: 0;
  z-index: 6;
  pointer-events: none;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 5px;
  border-radius: inherit;
  background: rgba(10, 11, 14, 0.72);
  backdrop-filter: blur(2px);
}

.run-ring {
  position: relative;
  width: 44px;
  height: 44px;
}

.run-ring svg {
  width: 44px;
  height: 44px;
  transform: rotate(-90deg);
}

.run-ring .run-track {
  fill: none;
  stroke: rgba(167, 139, 250, 0.18);
  stroke-width: 3.5;
}

.run-ring .run-bar {
  fill: none;
  stroke: var(--cv-accent, #a78bfa);
  stroke-width: 3.5;
  stroke-linecap: round;
  transition: stroke-dashoffset 0.4s ease;
}

.run-ring b {
  position: absolute;
  inset: 0;
  display: grid;
  place-items: center;
  color: var(--cv-text);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
}

.run-title {
  color: var(--cv-text);
  font-size: 12px;
}

.run-elapsed {
  color: var(--cv-muted);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
}

/* 生成流程：已完成的步骤变淡打底，当前步骤高亮，串成一条可读的短句 */
.run-steps {
  display: flex;
  align-items: center;
  gap: 4px;
  color: var(--cv-muted);
  font-size: 10.5px;
  line-height: 1;
}

.run-step {
  white-space: nowrap;
  opacity: 0.45;
}

.run-step:not(:last-child)::after {
  content: '→';
  margin-left: 4px;
  opacity: 0.5;
}

.run-step.done {
  opacity: 0.8;
}

.run-step.now {
  color: var(--cv-accent, #4c8dff);
  font-weight: 600;
  opacity: 1;
}

.run-sub {
  color: var(--cv-muted);
  font-size: 10px;
  opacity: 0.75;
}

.run-actions {
  display: flex;
  gap: 6px;
  pointer-events: auto;
}

.run-cancel {
  margin-top: 1px;
  padding: 2px 12px;
  border: 1px solid var(--cv-node-border);
  border-radius: 7px;
  background: var(--cv-surface-2);
  color: var(--cv-text);
  font-size: 11px;
  cursor: pointer;
}

.run-cancel:hover {
  border-color: var(--cv-accent-line);
}

.media-mask {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  border-radius: 8px;
  background: rgba(10, 11, 14, 0.62);
  color: #ded7ff;
  font-size: 11.5px;
  backdrop-filter: blur(2px);
}

.spinner {
  width: 14px;
  height: 14px;
  border: 2px solid rgba(167, 139, 250, 0.28);
  border-top-color: #a78bfa;
  border-radius: 50%;
  animation: cv-spin 0.75s linear infinite;
}

@keyframes cv-spin {
  to {
    transform: rotate(360deg);
  }
}

.audio-body {
  display: flex;
  height: 100%;
  flex-direction: column;
  justify-content: center;
  gap: 8px;
}

.wave {
  display: flex;
  height: 40px;
  align-items: center;
  gap: 3px;
  padding: 0 2px;
}

.wave i {
  flex: 1;
  border-radius: 2px;
  background: var(--cv-dashed);
}

.wave.active i {
  background: linear-gradient(180deg, #7f9dff, #3f5bd0);
  animation: cv-wave 1.1s ease-in-out infinite alternate;
}

.wave.active i:nth-child(3n) {
  animation-delay: 0.2s;
}

.wave.active i:nth-child(4n) {
  animation-delay: 0.4s;
}

@keyframes cv-wave {
  to {
    opacity: 0.45;
    transform: scaleY(0.7);
  }
}

.upscale-body {
  position: relative;
}

.upscale-error {
  position: absolute;
  top: 6px;
  right: 8px;
  left: 8px;
  margin: 0;
  overflow: hidden;
  color: #ff9b9b;
  font-size: 10px;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.audio-body {
  position: relative;
}

.audio-body audio {
  display: none;
}

.audio-play {
  position: absolute;
  top: 50%;
  left: 50%;
  display: grid;
  width: 34px;
  height: 34px;
  place-items: center;
  padding: 0;
  border: 0;
  border-radius: 50%;
  background: rgba(10, 11, 14, 0.55);
  color: #fff;
  cursor: pointer;
  transform: translate(-50%, -50%);
  transition: background 0.16s ease, transform 0.16s ease;
}

.audio-play:hover {
  background: var(--node-accent, #a78bfa);
  transform: translate(-50%, -50%) scale(1.08);
}

.audio-play svg {
  width: 16px;
  height: 16px;
  fill: currentColor;
}

.audio-hint {
  color: var(--cv-faint);
  font-size: 11px;
  text-align: center;
}

/* 播放时间贴在卡片右下角：不压波形，也不跟中间的播放键抢位置 */
.audio-time {
  position: absolute;
  right: 4px;
  bottom: 2px;
  color: var(--cv-muted);
  font-size: 10px;
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.01em;
  pointer-events: none;
  opacity: 0.9;
}

.audio-progress {
  height: 3px;
  overflow: hidden;
  border-radius: 2px;
  background: var(--cv-divider);
}

.audio-progress i {
  display: block;
  height: 100%;
  background: linear-gradient(90deg, #7f9dff, #d6ff3f);
  transition: width 0.4s ease;
}

.script {
  display: flex;
  height: 100%;
  flex-direction: column;
}

.script-head,
.script-row {
  display: grid;
  grid-template-columns: 30px 46px 62px minmax(90px, 1fr) minmax(90px, 1fr) 66px 62px;
  gap: 4px;
  align-items: center;
  padding: 0 8px;
}

.script-row > * {
  min-width: 0;
}

.script-head {
  height: 26px;
  border-bottom: 1px solid var(--cv-divider);
  color: var(--cv-faint);
  font-size: 10.5px;
  letter-spacing: 0.02em;
}

.script-body {
  flex: 1;
  overflow-y: auto;
  padding: 4px 0;
}

.script-row {
  padding-top: 3px;
  padding-bottom: 3px;
}

.script-row .no {
  color: var(--cv-faint);
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
}

.cell {
  width: 100%;
  border: 1px solid transparent;
  border-radius: 5px;
  background: transparent;
  color: var(--cv-text);
  font-family: inherit;
  font-size: 11px;
  line-height: 1.5;
  outline: none;
  padding: 3px 4px;
  resize: none;
}

.cell:hover,
.cell:focus {
  border-color: var(--cv-node-border);
  background: var(--cv-surface);
}

.cell::placeholder {
  color: var(--cv-faint);
}

.row-actions {
  display: flex;
  gap: 2px;
  justify-content: flex-end;
}

.row-actions button,
.script-add,
.node-tool {
  display: inline-grid;
  place-items: center;
  border: 1px solid transparent;
  border-radius: 5px;
  background: transparent;
  color: var(--cv-muted);
  cursor: pointer;
}

.row-actions button {
  width: 19px;
  height: 19px;
}

.row-actions button:hover {
  background: var(--cv-surface-2);
  color: var(--cv-text);
}

.row-actions button.danger:hover {
  color: #f87171;
}

.script-empty {
  padding: 16px 12px;
  color: var(--cv-faint);
  font-size: 11px;
  text-align: center;
}

/* 分镜卡片工作流工具条：工作流 / 批量派生 / 批量生成 + 状态小标 */
.script-tools {
  display: flex;
  flex: none;
  align-items: center;
  gap: 6px;
  padding: 0 8px 6px;
}

.script-tools .st {
  height: 24px;
  padding: 0 8px;
  border: 1px solid var(--cv-node-border);
  border-radius: 5px;
  background: transparent;
  color: var(--cv-muted);
  font-size: 11px;
  cursor: pointer;
}

.script-tools .st:hover {
  background: var(--cv-surface-2);
  color: var(--cv-text);
}

.script-tools .st-meta {
  margin-left: auto;
  color: var(--cv-faint);
  font-size: 10.5px;
  white-space: nowrap;
}

.script-add {
  display: inline-flex;
  flex: none;
  align-items: center;
  gap: 4px;
  height: 28px;
  margin: 0 8px 8px;
  padding: 0 8px;
  border-color: var(--cv-node-border);
  color: var(--cv-muted);
  font-size: 11px;
}

.script-add:hover {
  border-color: var(--cv-accent-line);
  color: var(--cv-text);
}

.skill-node,
.config-node {
  display: flex;
  height: 100%;
  flex-direction: column;
  gap: 6px;
  overflow-y: auto;
}

.config-node label {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  color: var(--cv-muted);
  font-size: 11px;
}

.config-node label.col {
  flex-direction: column;
  align-items: stretch;
  gap: 4px;
}

.config-node select,
.config-node input[type='number'],
.config-node textarea {
  border: 1px solid var(--cv-node-border);
  border-radius: 6px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font-family: inherit;
  font-size: 11px;
  padding: 4px 6px;
  outline: none;
}

.config-node input[type='number'] {
  width: 92px;
  text-align: right;
}

.config-node textarea {
  resize: none;
  line-height: 1.55;
}

.skill-hint {
  color: var(--cv-faint);
  font-size: 10.5px;
  line-height: 1.5;
}

.skill-file {
  display: flex;
  align-items: center;
  gap: 8px;
}

.skill-file input {
  display: none;
}

/* 工作流锁定的官方技能：只读一行，不给下拉也不给上传 */
.skill-locked {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  padding: 6px 8px;
  border: 1px solid var(--cv-node-border);
  border-radius: 6px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font-size: 11.5px;
  white-space: nowrap;
  overflow: hidden;
}

.skill-locked span {
  overflow: hidden;
  text-overflow: ellipsis;
}

.skill-lock-tag {
  flex: none;
  margin-left: auto;
  padding: 1px 6px;
  border-radius: 5px;
  background: var(--cv-accent-soft);
  color: var(--cv-accent);
  font-size: 10.5px;
  font-style: normal;
}

.skill-upload {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  gap: 5px;
  height: 27px;
  padding: 0 10px;
  border: 1px solid var(--cv-node-border);
  border-radius: 6px;
  background: var(--cv-surface-2);
  color: var(--cv-text);
  font-size: 11.5px;
  cursor: pointer;
}

/* 工作流节点只剩一个按钮：撑满一行，点起来不吃力 */
.skill-upload.wide {
  flex: 1;
}

.skill-upload:hover:not(:disabled) {
  border-color: var(--cv-node-border-hover);
  background: var(--cv-surface-3);
}

.skill-upload:disabled {
  opacity: 0.6;
  cursor: default;
}

.skill-file-hint {
  color: var(--cv-faint);
  font-size: 10.5px;
}

/* 已导入文档的署名：点击查看全文 */
.file-chip {
  display: inline-flex;
  flex: none;
  align-items: center;
  gap: 5px;
  max-width: calc(100% - 16px);
  height: 24px;
  margin: 0 8px 6px;
  padding: 0 8px;
  overflow: hidden;
  border: 1px solid var(--cv-node-border);
  border-radius: 5px;
  background: transparent;
  color: var(--cv-text);
  font-size: 11px;
  white-space: nowrap;
  text-overflow: ellipsis;
  cursor: pointer;
}

.file-chip:hover {
  background: var(--cv-surface-2);
}

.run-progress {
  position: absolute;
  right: 1px;
  bottom: 1px;
  left: 1px;
  height: 2px;
  overflow: hidden;
  border-radius: 0 0 11px 11px;
  background: var(--cv-divider);
}

.run-progress i {
  display: block;
  height: 100%;
  background: linear-gradient(90deg, #a78bfa, #d6ff3f);
  transition: width 0.5s ease;
}

/* 节点悬浮工具条：参考产品的白色胶囊，图标 + 文字，分隔线分组。
   锚点是节点顶部中点上的零尺寸盒子，胶囊反向缩放后贴在它上面。 */
.node-tools-anchor {
  position: absolute;
  left: 50%;
  width: 0;
  height: 0;
  /* 必须高于连接端口（.cv-port z-index 8），否则端口会盖住胶囊里的按钮，
     点「音频分离」之类的动作会被当成拖线（视频节点上下空间大，端口跟随鼠标正好压到工具条） */
  z-index: 30;
}

.node-tools {
  position: absolute;
  bottom: 0;
  left: 0;
  display: flex;
  align-items: center;
  transform: translateX(-50%);
  transform-origin: bottom center;
  gap: 2px;
  padding: 4px 6px;
  border: 1px solid var(--cv-node-border);
  border-radius: 999px;
  background: var(--cv-tools);
  box-shadow: 0 8px 24px rgba(0, 0, 0, 0.22);
  backdrop-filter: blur(12px);
  white-space: nowrap;
  z-index: 30;
}

/* 上方放不下时压在卡片上沿内侧：改成从锚点往下排，缩放原点也跟着换到上边 */
.node-tools.in-card {
  top: 0;
  bottom: auto;
}

.node-tool {
  display: inline-flex;
  height: 26px;
  align-items: center;
  gap: 5px;
  padding: 0 9px;
  border: 0;
  border-radius: 999px;
  background: transparent;
  color: var(--cv-text);
  font-size: 12px;
  cursor: pointer;
  transition: background 0.14s ease, color 0.14s ease;
}

.node-tools :deep(.el-dropdown) {
  display: inline-flex;
}

.node-tool .tool-arrow {
  margin-left: -1px;
  opacity: 0.65;
}

.node-tool:hover {
  background: var(--cv-surface-3);
}

.node-tool.danger:hover {
  background: rgba(248, 113, 113, 0.16);
  color: #ff9b9b;
}

.node-tool-divider {
  width: 1px;
  height: 16px;
  margin: 0 3px;
  background: var(--cv-divider);
}

/* 左右两端的加号端口：贴边居中，悬停 / 选中时浮出 */
:deep(.cv-port) {
  display: grid;
  width: 24px;
  height: 24px;
  place-items: center;
  border: 0;
  border-radius: 50%;
  background: transparent;
  opacity: 0;
  cursor: default;
  /* top 跟随鼠标高度，短过渡避免一格一格跳动 */
  transition: opacity 0.14s ease, top 0.08s linear;
  z-index: 8;
}

/* 连接端口与连线区域统一用「+」光标：提示这里可以拉起/接上一条连线。 */
:deep(.vue-flow__handle.cv-port),
:deep(.vue-flow__handle.cv-port.connectable) {
  cursor: crosshair;
}

:deep(.vue-flow__handle.cv-port:active) {
  cursor: crosshair;
}

/* 端口中心必须正好落在节点边框上：Vue Flow 用它算连线端点，
   偏出去 12px 就会在线和卡片之间留下一条肉眼可见的缝。
   注意它取的是 Left/Right 端口的**盒边缘**而不是中心：盒若用 translate(-50%) 居中在边框上，
   连线就停在卡片外半个图标的位置。所以盒留在边框内侧，图标再用 translate 回到边框中心。
   末尾乘 --cv-inv-zoom（1/画布缩放），图标在屏幕上始终是 24px，和 libTV 一致。 */
:deep(.cv-port.left) {
  left: 0;
  transform: translate(0, -50%);
}

:deep(.cv-port.right) {
  right: 0;
  transform: translate(0, -50%);
}

:deep(.cv-port.left svg) {
  display: block;
  transform: translate(-50%, 0) scale(var(--cv-inv-zoom, 1));
}

:deep(.cv-port.right svg) {
  display: block;
  transform: translate(50%, 0) scale(var(--cv-inv-zoom, 1));
}

:deep(.cv-port.on),
:deep(.cv-port:hover) {
  opacity: 1;
}

/* 平时别让端口挡住卡片边缘的点击；只有跟随鼠标浮出时才接管 */
:deep(.cv-port) {
  pointer-events: none;
}

:deep(.cv-port.on) {
  pointer-events: auto;
}

/* 热区只在节点外侧：不再向卡片里伸，避免在节点上按住就被当成拖线。
   范围也收小（向外 30px），够鼠标够得着，又不至于一大片都算连线区。 */
:deep(.cv-port::before) {
  content: '';
  position: absolute;
  top: -30px;
  bottom: -30px;
  border-radius: 14px;
}

:deep(.cv-port.left::before) {
  left: -30px;
  right: 0;
}

:deep(.cv-port.right::before) {
  left: 0;
  right: -30px;
}

/* 鼠标在哪半边就只出那一侧的「+」：另一侧彻底让位，避免两个图标同时跟着鼠标跑 */
:deep(.cv-port.aside) {
  opacity: 0;
  pointer-events: none;
}

:deep(.cv-port svg) {
  width: 21px;
  height: 21px;
  overflow: visible;
  filter: drop-shadow(0 2px 6px rgba(0, 0, 0, 0.32));
}

:deep(.cv-port .port-face) {
  fill: var(--cv-node);
  stroke: var(--cv-handle);
  stroke-width: 1.2;
  transition: stroke 0.14s ease, fill 0.14s ease;
}

:deep(.cv-port .port-plus) {
  stroke: var(--cv-muted);
  stroke-width: 1.4;
  stroke-linecap: round;
  transition: stroke 0.14s ease;
}

:deep(.cv-port:hover .port-face) {
  fill: var(--cv-surface-3);
  stroke: var(--node-accent, #a78bfa);
}

:deep(.cv-port:hover .port-plus) {
  stroke: var(--cv-text);
}

:deep(.cv-port.left:hover) {
  transform: translate(-50%, -50%) scale(calc(var(--cv-inv-zoom, 1) * 1.12));
}

:deep(.cv-port.right:hover) {
  transform: translate(50%, -50%) scale(calc(var(--cv-inv-zoom, 1) * 1.12));
}

/* 有画面的图片 / 视频：素材本体就是卡片，标题浮在它上方（对齐 libTV） */
.cv-node.flat,
.cv-node.flat:hover {
  border-color: transparent;
  background: transparent;
  box-shadow: none;
}

/* 标题浮在卡片上方时，胶囊的抬高由锚点的内联 bottom 计算，这里不再固定 top。 */

.cv-node.flat .node-head {
  height: 24px;
  padding: 0 2px;
  border-bottom: 0;
}

.cv-node.flat .kind {
  color: var(--cv-muted);
}

.cv-node.flat .kind em {
  display: none;
}

.cv-node.flat .node-title {
  font-weight: 500;
}

.cv-node.flat .node-body {
  padding: 0;
}

.cv-node.flat .media img,
.cv-node.flat .media video {
  border: 1px solid var(--cv-node-border);
  border-radius: 12px;
  background: var(--cv-canvas-deep);
  /* 填满卡片：素材比例与卡片不一致时裁切边缘，不再留深色空边 */
  object-fit: cover;
  box-shadow: 0 12px 34px rgba(0, 0, 0, 0.34);
}

.cv-node.flat.selected .media img,
.cv-node.flat.selected .media video {
  border-color: var(--cv-accent-line);
  box-shadow: 0 0 0 1.5px var(--cv-accent-line), 0 12px 34px rgba(0, 0, 0, 0.34);
}

/* 图片节点（对齐 libTV）：标题整行挪到卡片外侧上方，卡内只留画面 / 空态 */
.cv-node .node-head.outside,
.cv-node.flat .node-head.outside {
  position: absolute;
  right: 0;
  bottom: calc(100% + 6px);
  left: 0;
  height: 24px;
  padding: 0 1px;
  border-bottom: 0;
  background: transparent;
}

.cv-node .node-head.outside .kind {
  color: var(--cv-muted);
}

.cv-node .node-head.outside .kind em {
  display: none;
}

.cv-node .node-head.outside .node-title {
  height: 24px;
  font-size: 13px;
}

.cv-node .node-head.outside .node-title.editing,
.cv-node .node-head.outside .node-title.editing:focus {
  background: var(--cv-tools);
}

/* 只读成员：卡片里所有能改内容的控件都不给点，避免“改了却没保存”的错觉 */
.cv-node.is-readonly .text-area,
.cv-node.is-readonly .cell,
.cv-node.is-readonly .script-add,
.cv-node.is-readonly .row-actions,
.cv-node.is-readonly select,
.cv-node.is-readonly input {
  pointer-events: none;
}
.node-busy {
  position: absolute;
  left: 10px;
  right: 10px;
  bottom: 8px;
  z-index: 6;
  padding: 6px 8px 7px;
  border-radius: 8px;
  background: rgba(10, 10, 18, 0.72);
  backdrop-filter: blur(6px);
  pointer-events: none;
}

.node-busy-label {
  display: block;
  margin-bottom: 5px;
  font-size: 11px;
  color: #cfd3ff;
}

.node-busy-track {
  height: 3px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.14);
  overflow: hidden;
}

.node-busy-track i {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #8b5cf6, #d6ff3f);
  transition: width 0.24s ease;
}
.stage3d-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  width: 100%;
  height: 100%;
  padding: 16px;
  text-align: center;
}

.s3d-orb {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 54px;
  height: 54px;
  border: 1px solid rgba(91, 91, 214, 0.5);
  border-radius: 14px;
  background: radial-gradient(circle at 30% 30%, rgba(91, 91, 214, 0.45), rgba(30, 32, 48, 0.6));
  color: #cfd3ff;
}

.s3d-title {
  margin: 2px 0 0;
  font-size: 13px;
  font-weight: 600;
}

.s3d-meta {
  margin: 0;
  color: #8d93a1;
  font-size: 11.5px;
}

.s3d-open {
  margin-top: 2px;
  padding: 5px 12px;
  border: 1px solid rgba(91, 91, 214, 0.6);
  border-radius: 8px;
  background: rgba(91, 91, 214, 0.18);
  color: #dfe2ff;
  font-size: 12px;
  cursor: pointer;
}

.s3d-open:hover {
  background: rgba(91, 91, 214, 0.32);
}

/* 白膜计划卡：未录制时只显示预演清单，不出现「参考生视频」空态 */
.white-plan {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  width: 100%;
  height: 100%;
  padding: 14px 18px;
  text-align: center;
  color: #9aa0ae;
}

.wm-title {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  color: #e8eaf0;
}

.wm-text {
  display: -webkit-box;
  margin: 0;
  overflow: hidden;
  color: #8d93a1;
  font-size: 11px;
  line-height: 1.5;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 3;
}
</style>
