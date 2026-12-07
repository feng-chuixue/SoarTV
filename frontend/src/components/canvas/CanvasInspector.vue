<template>
  <aside class="inspector" :class="{ 'is-empty': !node }">
    <template v-if="node">
      <header class="head">
        <span class="kind" :style="{ color: spec.color }">
          <el-icon :size="13"><component :is="spec.icon" /></el-icon>
          {{ spec.label }}
        </span>
        <button type="button" class="close" title="收起面板" @click="$emit('close')">
          <el-icon :size="14"><Close /></el-icon>
        </button>
      </header>

      <div class="scroll">
        <div class="field">
          <label>标题</label>
          <input v-model="data.title" class="ipt" placeholder="给这个节点起个名字" @change="$emit('change')" />
        </div>

        <template v-if="spec.capability">
          <div class="field">
            <label>提示词</label>
            <textarea
              v-model="data.prompt"
              class="ipt area"
              rows="5"
              :placeholder="spec.placeholder"
              maxlength="8000"
              @change="$emit('change')"
            />
          </div>

          <div class="field">
            <label>模型</label>
            <select v-model="data.modelKey" class="ipt" @change="$emit('change')">
              <option value="">使用默认模型</option>
              <option v-for="model in models" :key="model.id" :value="model.modelKey">
                {{ model.channelName ? `${model.channelName} · ${model.displayName}` : `${model.displayName} · ${model.modelKey}` }}
              </option>
            </select>
            <p v-if="models.length === 0" class="hint">
              还没有可用模型，先去
              <router-link to="/settings?tab=channels" class="link">模型配置</router-link>
              添加渠道。
            </p>
          </div>

          <div v-if="data.type === 'IMAGE'" class="field">
            <label>尺寸</label>
            <select v-model="data.size" class="ipt" @change="$emit('change')">
              <option value="1024x1024">1024 × 1024 方形</option>
              <option value="1024x1792">1024 × 1792 竖版</option>
              <option value="1792x1024">1792 × 1024 横版</option>
            </select>
          </div>

          <div v-if="data.type === 'VIDEO'" class="field">
            <label>画幅与时长</label>
            <div class="row">
              <select v-model="data.size" class="ipt grow" @change="$emit('change')">
                <option value="1280x720">1280 × 720 横屏</option>
                <option value="720x1280">720 × 1280 竖屏</option>
                <option value="1024x1024">1024 × 1024 方形</option>
              </select>
              <select v-model="data.duration" class="ipt narrow" @change="$emit('change')">
                <option value="4">4 秒</option>
                <option value="5">5 秒</option>
                <option value="8">8 秒</option>
                <option value="10">10 秒</option>
              </select>
            </div>
            <p class="hint">渠道差异由后端适配：可灵取 duration + 比例，方舟追加 --ratio/--duration，OpenAI 用 size + seconds。</p>
          </div>

          <template v-if="data.type === 'AUDIO'">
            <div class="field">
              <label>音色</label>
              <select v-model="data.voice" class="ipt" @change="$emit('change')">
                <option value="alloy">alloy · 中性</option>
                <option value="nova">nova · 明亮女声</option>
                <option value="echo">echo · 沉稳男声</option>
                <option value="shimmer">shimmer · 柔和女声</option>
                <option value="onyx">onyx · 低沉男声</option>
              </select>
            </div>
            <div class="field">
              <label>格式</label>
              <select v-model="data.format" class="ipt" @change="$emit('change')">
                <option value="mp3">MP3</option>
                <option value="wav">WAV</option>
              </select>
            </div>
          </template>

          <div class="field">
            <label>套用技能</label>
            <select v-model="data.skillId" class="ipt" :disabled="!!data.studioRole" @change="$emit('change')">
              <option :value="null">不套用技能</option>
              <option v-for="item in skills" :key="item.skillId" :value="item.skillId">
                {{ item.name }} · v{{ item.version }}
              </option>
            </select>
            <p v-if="data.studioRole" class="hint">工作流固定使用官方流程技能，不可更改。</p>
          </div>

          <div class="field">
            <label>节点素材</label>
            <div class="row">
              <label class="upload">
                <input type="file" accept="image/*,video/*,audio/*" hidden @change="$emit('upload', $event)" />
                <el-icon :size="13"><Upload /></el-icon> 上传
              </label>
              <button type="button" class="ghost" :disabled="!data.url" @click="$emit('clear-asset')">清除</button>
            </div>
            <div v-if="data.url" class="preview">
              <img v-if="data.type === 'IMAGE'" :src="data.url" alt="" />
              <video v-else-if="data.type === 'VIDEO'" :src="data.url" controls />
              <audio v-else-if="data.type === 'AUDIO'" :src="data.url" controls />
              <p v-else class="muted">已关联素材</p>
            </div>
          </div>
        </template>

        <template v-else-if="data.type === 'SCRIPT'">
          <div class="field">
            <label>镜头</label>
            <p class="hint">
              共 {{ data.shots?.length ?? 0 }} 镜，直接在节点上的表格里编辑，点每行的图标可派生分镜图或镜头视频。
            </p>
          </div>
          <div class="field">
            <label>整体提示词</label>
            <textarea v-model="data.prompt" class="ipt area" rows="4" placeholder="这部剧的整体风格、人物与光影基调" @change="$emit('change')" />
          </div>
        </template>

        <template v-else-if="data.type === 'SKILL'">
          <div class="field">
            <label>技能</label>
            <select v-model="data.skillId" class="ipt" :disabled="!!data.studioRole" @change="$emit('change')">
              <option :value="null">选择技能</option>
              <option v-for="item in skills" :key="item.skillId" :value="item.skillId">
                {{ item.name }} · v{{ item.version }}
              </option>
            </select>
            <p v-if="data.studioRole" class="hint">工作流固定使用官方流程技能，不可更改。</p>
            <p v-if="skills.length === 0" class="hint">
              还没有启用的技能，去 <router-link to="/skills" class="link">技能市场</router-link> 安装。
            </p>
          </div>
          <div class="field">
            <label>任务补充</label>
            <textarea v-model="data.text" class="ipt area" rows="4" placeholder="技能指令会排在提示词之前" @change="$emit('change')" />
          </div>
        </template>

        <template v-else-if="data.type === 'CONFIG'">
          <div class="field">
            <label>画幅</label>
            <select v-model="config.size" class="ipt" @change="$emit('change')">
              <option value="1024x1024">1:1 方形 1024</option>
              <option value="1024x1792">9:16 竖版 1024×1792</option>
              <option value="1792x1024">16:9 横版 1792×1024</option>
              <option value="1280x720">16:9 视频 1280×720</option>
              <option value="720x1280">9:16 视频 720×1280</option>
            </select>
          </div>
          <div class="field">
            <label>负面提示词</label>
            <textarea v-model="config.negativePrompt" class="ipt area" rows="3" placeholder="低清晰度、畸形手指" @change="$emit('change')" />
          </div>
          <div class="field">
            <label>统一后缀</label>
            <textarea v-model="config.suffix" class="ipt area" rows="3" placeholder="追加到下游每个提示词末尾" @change="$emit('change')" />
          </div>
        </template>

        <div v-if="data.status === 'RUNNING'" class="field">
          <div class="progress"><i :style="{ width: `${Math.max(data.progress || 6, 4)}%` }" /></div>
          <p class="hint">任务 #{{ data.jobId }} 正在生成，可以关掉页面稍后回来。</p>
        </div>

        <p v-if="data.error" class="error">{{ data.error }}</p>

        <div class="meta">
          <span>节点 {{ node.id }}</span>
          <span>{{ positionLabel }}</span>
        </div>
      </div>

      <footer class="actions">
        <button
          v-if="spec.capability"
          type="button"
          class="run"
          :disabled="data.status === 'RUNNING'"
          @click="data.status === 'RUNNING' ? $emit('cancel') : $emit('generate')"
        >
          <el-icon :size="13"><component :is="data.status === 'RUNNING' ? Close : MagicStick" /></el-icon>
          {{ data.status === 'RUNNING' ? '取消生成' : data.status === 'ERROR' ? '重新生成' : '生成' }}
        </button>
        <button type="button" class="ghost icon-only" title="删除节点" @click="$emit('delete')">
          <el-icon :size="13"><Delete /></el-icon>
        </button>
      </footer>
    </template>

    <div v-else class="placeholder">
      <el-icon :size="22"><Pointer /></el-icon>
      <p>选中节点后<br />在这里调参数</p>
      <span>右键画布空白处也可以添加节点</span>
    </div>
  </aside>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { Close, Delete, MagicStick, Pointer, Upload } from '@element-plus/icons-vue'
import type { ModelView, MySkillView } from '@/api/types'
import { specOf } from './nodeRegistry'
import type { CanvasNodeData } from './actions'

const props = defineProps<{
  node: { id: string; position: { x: number; y: number }; data: CanvasNodeData } | null
  models: ModelView[]
  skills: MySkillView[]
}>()

defineEmits<{
  (e: 'generate'): void
  (e: 'cancel'): void
  (e: 'delete'): void
  (e: 'upload', event: Event): void
  (e: 'clear-asset'): void
  (e: 'change'): void
  (e: 'close'): void
}>()

const data = computed(() => props.node!.data)
const spec = computed(() => specOf(props.node!.data.type))
const positionLabel = computed(() => {
  const pos = props.node?.position
  return pos ? `x ${Math.round(pos.x)} · y ${Math.round(pos.y)}` : ''
})
const config = computed(() => {
  const target = props.node!.data
  if (!target.config) {
    target.config = { size: '1024x1024', negativePrompt: '', suffix: '', prefix: '' }
  }
  return target.config
})
</script>

<style scoped>
.inspector {
  position: absolute;
  top: 58px;
  right: 14px;
  max-height: calc(100% - 150px);
  z-index: 12;
  display: flex;
  width: 306px;
  flex-direction: column;
  border: 1px solid var(--cv-node-border);
  border-radius: 14px;
  background: var(--cv-popover);
  box-shadow: 0 18px 44px rgba(0, 0, 0, 0.44);
  backdrop-filter: blur(18px);
  color: var(--cv-text);
}

.inspector.is-empty {
  top: auto;
  bottom: 70px;
  width: 236px;
  height: auto;
}

.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  height: 38px;
  padding: 0 12px;
  border-bottom: 1px solid var(--cv-divider);
}

.kind {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 11.5px;
  font-weight: 600;
}

.close {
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

.close:hover {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.scroll {
  flex: 1;
  overflow-y: auto;
  padding: 12px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-bottom: 12px;
}

.field > label {
  color: var(--cv-muted);
  font-size: 11px;
}

.row {
  display: flex;
  gap: 6px;
}

.ipt {
  width: 100%;
  min-width: 0;
  height: 28px;
  padding: 0 8px;
  border: 1px solid var(--cv-node-border);
  border-radius: 7px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font-family: inherit;
  font-size: 11.5px;
  outline: none;
}

.ipt:focus {
  border-color: var(--cv-accent-line);
}

.ipt.area {
  height: auto;
  padding: 7px 8px;
  resize: vertical;
  line-height: 1.6;
}

.ipt.grow {
  flex: 1;
}

.ipt.narrow {
  width: 92px;
  flex: none;
}

select.ipt {
  padding: 0 4px;
  cursor: pointer;
}

.hint {
  color: var(--cv-faint);
  font-size: 10.5px;
  line-height: 1.6;
}

.link {
  color: #b9a3fb;
}

.upload {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 28px;
  padding: 0 10px;
  border: 1px solid var(--cv-node-border);
  border-radius: 7px;
  color: var(--cv-text);
  font-size: 11.5px;
  cursor: pointer;
}

.upload:hover {
  border-color: var(--cv-accent-line);
}

.ghost {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  height: 28px;
  padding: 0 10px;
  border: 1px solid var(--cv-node-border);
  border-radius: 7px;
  background: transparent;
  color: var(--cv-muted);
  font-size: 11.5px;
  cursor: pointer;
}

.ghost:hover:not(:disabled) {
  color: var(--cv-text);
}

.ghost:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.ghost.icon-only {
  width: 34px;
  padding: 0;
  flex: none;
}

.preview img,
.preview video {
  width: 100%;
  border: 1px solid var(--cv-node-border);
  border-radius: 8px;
  background: var(--cv-canvas-deep);
}

.preview audio {
  width: 100%;
}

.muted {
  color: var(--cv-faint);
  font-size: 11px;
}

.progress {
  height: 3px;
  overflow: hidden;
  border-radius: 2px;
  background: var(--cv-divider);
}

.progress i {
  display: block;
  height: 100%;
  background: linear-gradient(90deg, #a78bfa, #d6ff3f);
  transition: width 0.4s ease;
}

.error {
  padding: 7px 9px;
  border: 1px solid rgba(248, 113, 113, 0.3);
  border-radius: 7px;
  background: rgba(248, 113, 113, 0.1);
  color: #ff9b9b;
  font-size: 11px;
  line-height: 1.6;
}

.meta {
  display: flex;
  justify-content: space-between;
  margin-top: 6px;
  color: var(--cv-faint);
  font-size: 10px;
}

.actions {
  display: flex;
  gap: 6px;
  padding: 10px 12px;
  border-top: 1px solid var(--cv-divider);
}

.run {
  display: inline-flex;
  flex: 1;
  align-items: center;
  justify-content: center;
  gap: 5px;
  height: 32px;
  border: 0;
  border-radius: 8px;
  background: var(--cv-primary);
  color: var(--cv-primary-text);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.run:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.placeholder {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 22px 16px;
  color: var(--cv-faint);
  font-size: 11.5px;
  text-align: center;
}

.placeholder span {
  font-size: 10.5px;
}
</style>
