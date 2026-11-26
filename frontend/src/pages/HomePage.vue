<template>
  <div class="home">
    <section class="hero">
      <div class="hero-copy">
        <span class="eyebrow">工作台</span>
        <h1>把灵感的下一步，直接交给画布</h1>
        <p>提示词、参考图、镜头与配音落在同一张无限画布上，节点与连线就是可复用的创作流程。</p>
        <div class="hero-actions">
          <button class="btn-primary lg" :disabled="creating" @click="start('')">
            <el-icon><MagicStick /></el-icon>
            {{ creating ? '正在准备画布…' : '新建画布创作' }}
          </button>
          <button class="btn-ghost lg" :disabled="importing" @click="pickImportFile">
            <el-icon><Upload /></el-icon>
            {{ importing ? '导入中…' : '导入画布' }}
          </button>
          <button class="btn-ghost lg" :disabled="importing" @click="pickImportBundle">
            <el-icon><FolderOpened /></el-icon>
            {{ importing ? '导入中…' : '导入画布包' }}
          </button>
          <router-link to="/projects" class="btn-ghost lg">打开项目库</router-link>
          <input
            ref="importInput"
            type="file"
            accept=".json,.zip,application/json,application/zip"
            class="hidden-file"
            @change="onImportFile"
          />
          <input
            ref="bundleInput"
            type="file"
            webkitdirectory
            directory
            class="hidden-file"
            @change="onImportBundle"
          />
        </div>
      </div>
      <div class="hero-art" aria-hidden="true">
        <span class="orb orb-a" />
        <span class="orb orb-b" />
        <span class="orb orb-c" />
        <span class="mesh" />
      </div>
    </section>

    <section class="capabilities">
      <button
        v-for="cap in capabilities"
        :key="cap.id"
        class="cap"
        :class="{ 'is-link': !!cap.to }"
        :title="cap.detail"
        @click="cap.to ? router.push(cap.to) : start(cap.type || '')"
      >
        <span class="cap-icon" :style="{ background: cap.tint }">
          <el-icon :size="18"><component :is="cap.icon" /></el-icon>
        </span>
        <span class="cap-copy">
          <strong>{{ cap.label }}</strong>
          <small>{{ cap.detail }}</small>
        </span>
      </button>
    </section>

    <div class="lower">
      <section class="recent">
        <header class="section-head">
          <h2>最近项目</h2>
          <router-link to="/projects" class="more-link">查看全部</router-link>
        </header>

        <div v-if="loading" class="recent-grid">
          <div v-for="i in 3" :key="i" class="skeleton" />
        </div>

        <div v-else-if="projects.length === 0" class="recent-grid">
          <button class="recent-card is-empty" @click="start('')">
            <span class="empty-plus"><el-icon :size="20"><Plus /></el-icon></span>
            <span>
              <strong>创建第一个画布</strong>
              <small>让灵感有一个开始的地方</small>
            </span>
          </button>
        </div>

        <div v-else class="recent-grid">
          <article
            v-for="project in projects"
            :key="project.id"
            class="recent-card"
            @click="openProject(project)"
          >
            <div class="thumb" :style="thumbStyle(project)">
              <span class="thumb-badge">{{ project.canvasCount }} 张画板</span>
            </div>
            <div class="recent-body">
              <strong>{{ project.name }}</strong>
              <small>{{ project.description || '继续这张画布' }}</small>
              <span class="recent-meta">{{ fromNow(project.updatedAt) }}</span>
            </div>
          </article>
        </div>
      </section>

      <aside class="side">
        <div class="panel">
          <header><h3>模型渠道</h3><router-link to="/settings" class="mini-link">配置</router-link></header>
          <p v-if="channels.length === 0" class="panel-empty">
            还没有渠道。先填一个 Base URL 与 Key，才能生成内容。
          </p>
          <ul v-else class="channel-list">
            <li v-for="channel in channels.slice(0, 3)" :key="channel.id">
              <span class="dot" :class="channel.enabled ? 'on' : 'off'" />
              <span class="ch-name">{{ channel.name }}</span>
              <span class="ch-proto">{{ protocolLabel(channel.protocol) }}</span>
            </li>
          </ul>
        </div>

        <div class="panel">
          <header><h3>我的技能</h3><router-link to="/skills" class="mini-link">技能市场</router-link></header>
          <p v-if="skills.length === 0" class="panel-empty">还没安装技能。技能是可复用的创作方法。</p>
          <ul v-else class="skill-list">
            <li v-for="skill in skills.slice(0, 3)" :key="skill.skillId">
              <span class="skill-dot" />
              <span class="sk-name">{{ skill.name }}</span>
              <span class="sk-ver">v{{ skill.version }}</span>
            </li>
          </ul>
        </div>

        <div class="panel stat-panel">
          <div class="stat"><strong>{{ assetTotal }}</strong><span>素材</span></div>
          <div class="stat"><strong>{{ projectTotal }}</strong><span>项目</span></div>
          <div class="stat"><strong>{{ skills.length }}</strong><span>已装技能</span></div>
        </div>
      </aside>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, type Component } from 'vue'
import { useRouter } from 'vue-router'
import { ElLoading, ElMessage } from 'element-plus'
import {
  Collection,
  Cpu,
  FolderOpened,
  MagicStick,
  Microphone,
  Picture,
  Plus,
  Upload,
  VideoCamera
} from '@element-plus/icons-vue'
import dayjs from 'dayjs'
import relativeTime from 'dayjs/plugin/relativeTime'
import 'dayjs/locale/zh-cn'
import { assetApi, modelApi, projectApi, skillApi } from '@/api'
import { apiErrorMessage } from '@/api/http'
import type { ChannelView, MySkillView, ProjectView } from '@/api/types'
import { importCanvasFromFile, importInfiniteCanvasBundle } from '@/utils/canvasFile'

dayjs.extend(relativeTime)
dayjs.locale('zh-cn')

const router = useRouter()
const projects = ref<ProjectView[]>([])
const channels = ref<ChannelView[]>([])
const skills = ref<MySkillView[]>([])
const assetTotal = ref(0)
const projectTotal = ref(0)
const loading = ref(true)
const creating = ref(false)
const importing = ref(false)
const importInput = ref<HTMLInputElement | null>(null)
const bundleInput = ref<HTMLInputElement | null>(null)

interface Capability {
  id: string
  label: string
  detail: string
  type?: string
  to?: string
  icon: Component
  tint: string
}

const capabilities: Capability[] = [
  { id: 'canvas', label: '自由画布', detail: '组织镜头与素材', type: '', icon: MagicStick, tint: 'rgba(139,92,246,0.16)' },
  { id: 'video', label: '视频生成', detail: '在画布中创建视频节点', type: 'VIDEO', icon: VideoCamera, tint: 'rgba(245,181,68,0.16)' },
  { id: 'image', label: '图片生成', detail: '在画布中创建图片节点', type: 'IMAGE', icon: Picture, tint: 'rgba(61,220,151,0.16)' },
  { id: 'audio', label: '音频生成', detail: '配音与声音素材', type: 'AUDIO', icon: Microphone, tint: 'rgba(90,170,255,0.16)' },
  { id: 'skills', label: '技能市场', detail: '安装可复用的创作方法', to: '/skills', icon: Collection, tint: 'rgba(214,255,63,0.14)' },
  { id: 'projects', label: '项目库', detail: '查看已有项目，继续创作', to: '/projects', icon: FolderOpened, tint: 'rgba(255,255,255,0.08)' }
]

const protocolLabel = (protocol: string) =>
  ({ OPENAI: 'OpenAI', ANTHROPIC: 'Anthropic', GEMINI: 'Gemini', VOLC: '火山方舟', KLING: '可灵' } as Record<string, string>)[protocol] || protocol

onMounted(load)

async function load() {
  loading.value = true
  const tasks = [
    projectApi.list({ page: 1, size: 6 }).then((r) => {
      projects.value = r.records
      projectTotal.value = r.total
    }),
    modelApi.channels().then((r) => (channels.value = r)),
    skillApi.mine().then((r) => (skills.value = r)),
    assetApi.list({ page: 1, size: 1 }).then((r) => (assetTotal.value = r.total))
  ]
  const results = await Promise.allSettled(tasks)
  const failed = results.find((r) => r.status === 'rejected')
  if (failed && failed.status === 'rejected') {
    ElMessage.error(apiErrorMessage(failed.reason))
  }
  loading.value = false
}

function thumbStyle(project: ProjectView) {
  if (project.coverUrl) {
    return { backgroundImage: `url(${project.coverUrl})` }
  }
  const hue = (project.id * 47) % 360
  return {
    backgroundImage: `linear-gradient(135deg, hsl(${hue} 58% 24%), hsl(${(hue + 46) % 360} 52% 12%))`
  }
}

const fromNow = (value: string) => dayjs(value).fromNow()

const canvasTitle = computed(() => `未命名创作 · ${dayjs().format('MM-DD HH:mm')}`)

async function start(type: string) {
  if (creating.value) {
    return
  }
  creating.value = true
  try {
    const created = await projectApi.create({ name: canvasTitle.value, folder: '默认' })
    const canvases = await projectApi.canvases(created.id)
    const canvas = canvases.length > 0 ? canvases[0] : await projectApi.createCanvas(created.id)
    const query = type ? `?add=${type}` : ''
    await router.push(`/canvas/${canvas.id}${query}`)
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    creating.value = false
  }
}

function pickImportFile() {
  importInput.value?.click()
}

async function onImportFile(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file || importing.value) {
    return
  }
  importing.value = true
  const loading = ElLoading.service({ text: '正在导入画布…', background: 'rgba(10,10,20,0.72)' })
  try {
    const result = await importCanvasFromFile(file, (p) => {
      loading.setText(p.detail || '正在导入…')
    })
    const extra = result.assetCount ? ` · ${result.assetCount} 个素材` : ''
    const missing = result.missingAssets ? `（${result.missingAssets} 个素材缺失，已留空）` : ''
    ElMessage.success(`已导入「${result.canvasName}」${extra}${missing}`)
    await router.push(`/canvas/${result.canvasId}`)
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    loading.close()
    importing.value = false
  }
}

function pickImportBundle() {
  bundleInput.value?.click()
}

async function onImportBundle(event: Event) {
  const input = event.target as HTMLInputElement
  const files = Array.from(input.files ?? [])
  input.value = ''
  if (files.length === 0 || importing.value) {
    return
  }
  importing.value = true
  const loading = ElLoading.service({ text: '正在读取画布包…', background: 'rgba(10,10,20,0.72)' })
  try {
    const result = await importInfiniteCanvasBundle(files, (p) => {
      loading.setText(p.detail || '正在导入…')
    })
    ElMessage.success(
      `已导入「${result.projectName}」· ${result.canvasCount} 张画布 · ${result.imageCount} 张图片` +
        (result.failedImages ? `（${result.failedImages} 张未找到，已留空）` : '')
    )
    await router.push(`/canvas/${result.canvasId}`)
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    loading.close()
    importing.value = false
  }
}

async function openProject(project: ProjectView) {
  try {
    const canvases = await projectApi.canvases(project.id)
    const canvas = canvases.length > 0 ? canvases[0] : await projectApi.createCanvas(project.id)
    await router.push(`/canvas/${canvas.id}`)
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}
</script>

<style scoped>
.home {
  padding: 26px 34px 44px;
}

.hero {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: space-between;
  overflow: hidden;
  min-height: 196px;
  padding: 30px 34px;
  border: 1px solid var(--border);
  border-radius: 20px;
  background:
    radial-gradient(circle at 88% 18%, rgba(139, 92, 246, 0.22), transparent 48%),
    linear-gradient(120deg, #15171d 0%, #101216 62%, #16111f 100%);
}

.hero-copy {
  position: relative;
  z-index: 2;
  max-width: 540px;
}

.eyebrow {
  display: inline-block;
  margin-bottom: 12px;
  padding: 3px 9px;
  border: 1px solid rgba(214, 255, 63, 0.28);
  border-radius: 999px;
  color: var(--lime);
  font-size: 11.5px;
  letter-spacing: 0.08em;
}

.hero h1 {
  font-size: 27px;
  font-weight: 700;
  letter-spacing: -0.02em;
  line-height: 1.32;
}

.hero p {
  margin-top: 10px;
  color: var(--muted);
  font-size: 13.5px;
  line-height: 1.7;
}

.hero-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 20px;
}

.hidden-file {
  display: none;
}

.btn-primary.lg,
.btn-ghost.lg {
  height: 40px;
  padding: 0 18px;
  font-size: 13.5px;
}

.hero-art {
  position: relative;
  width: 260px;
  height: 160px;
  flex: none;
}

.orb {
  position: absolute;
  border-radius: 50%;
  filter: blur(2px);
  animation: float 9s ease-in-out infinite;
}

.orb-a {
  top: 8px;
  right: 34px;
  width: 76px;
  height: 76px;
  background: radial-gradient(circle at 32% 28%, #c4a8ff, #6d43d8 58%, #2b1a52);
}

.orb-b {
  right: 118px;
  bottom: 16px;
  width: 52px;
  height: 52px;
  background: radial-gradient(circle at 34% 30%, #eaffa8, #a8cc22 56%, #47570a);
  animation-delay: -3s;
}

.orb-c {
  right: 6px;
  bottom: 34px;
  width: 34px;
  height: 34px;
  background: radial-gradient(circle at 36% 30%, #a8e6ff, #2b8fd8 58%, #12385a);
  animation-delay: -5.5s;
}

.mesh {
  position: absolute;
  inset: 14px 0 0 24px;
  border: 1px dashed rgba(139, 92, 246, 0.24);
  border-radius: 24px;
}

@keyframes float {
  0%,
  100% {
    transform: translateY(0);
  }
  50% {
    transform: translateY(-9px);
  }
}

.capabilities {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin-top: 18px;
}

@media (max-width: 1080px) {
  .capabilities {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.cap {
  display: flex;
  align-items: center;
  gap: 11px;
  padding: 13px 14px;
  border: 1px solid var(--border);
  border-radius: 13px;
  background: var(--surface);
  color: var(--text);
  cursor: pointer;
  text-align: left;
  transition: transform 0.16s ease, border-color 0.16s ease, background 0.16s ease;
}

.cap:hover {
  transform: translateY(-2px);
  border-color: var(--border-strong);
  background: var(--surface-2);
}

.cap-icon {
  display: grid;
  width: 34px;
  height: 34px;
  flex: none;
  place-items: center;
  border-radius: 10px;
}

.cap-copy {
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.cap-copy strong {
  font-size: 13.5px;
  font-weight: 600;
}

.cap-copy small {
  overflow: hidden;
  margin-top: 2px;
  color: var(--muted);
  font-size: 11.5px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.lower {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 268px;
  gap: 18px;
  margin-top: 26px;
}

.section-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  margin-bottom: 12px;
}

.section-head h2 {
  font-size: 16px;
  font-weight: 600;
}

.more-link,
.mini-link {
  color: var(--muted);
  font-size: 12px;
}

.more-link:hover,
.mini-link:hover {
  color: #cbb9ff;
}

.recent-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(210px, 1fr));
  gap: 12px;
}

.recent-card {
  overflow: hidden;
  border: 1px solid var(--border);
  border-radius: 13px;
  background: var(--surface);
  cursor: pointer;
  transition: transform 0.16s ease, border-color 0.16s ease;
}

.recent-card:hover {
  transform: translateY(-2px);
  border-color: var(--border-strong);
}

.recent-card.is-empty {
  display: flex;
  align-items: center;
  gap: 12px;
  min-height: 132px;
  padding: 18px;
  border-style: dashed;
  color: var(--text);
  text-align: left;
}

.empty-plus {
  display: grid;
  width: 36px;
  height: 36px;
  flex: none;
  place-items: center;
  border-radius: 10px;
  background: var(--accent-soft);
  color: #cbb9ff;
}

.recent-card.is-empty strong {
  display: block;
  font-size: 13.5px;
}

.recent-card.is-empty small {
  color: var(--muted);
  font-size: 11.5px;
}

.thumb {
  position: relative;
  height: 92px;
  background-position: center;
  background-size: cover;
}

.thumb-badge {
  position: absolute;
  right: 8px;
  bottom: 8px;
  padding: 2px 7px;
  border-radius: 5px;
  background: rgba(8, 9, 11, 0.72);
  color: #d8dce4;
  font-size: 10.5px;
}

.recent-body {
  padding: 11px 12px 12px;
}

.recent-body strong {
  display: block;
  overflow: hidden;
  font-size: 13px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.recent-body small {
  display: -webkit-box;
  overflow: hidden;
  margin-top: 4px;
  color: var(--muted);
  font-size: 11.5px;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 1;
}

.recent-meta {
  display: block;
  margin-top: 8px;
  color: #6d7380;
  font-size: 11px;
}

.skeleton {
  height: 148px;
  border-radius: 13px;
  background: linear-gradient(100deg, #14161b 30%, #1c1f26 50%, #14161b 70%);
  background-size: 300% 100%;
  animation: shimmer 1.4s infinite;
}

@keyframes shimmer {
  0% {
    background-position: 100% 0;
  }
  100% {
    background-position: 0 0;
  }
}

.side {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.panel {
  padding: 14px 15px 15px;
  border: 1px solid var(--border);
  border-radius: 13px;
  background: var(--surface);
}

.panel header {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  margin-bottom: 10px;
}

.panel h3 {
  font-size: 13px;
  font-weight: 600;
}

.panel-empty {
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.65;
}

.channel-list,
.skill-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.channel-list li,
.skill-list li {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
}

.dot {
  width: 6px;
  height: 6px;
  flex: none;
  border-radius: 50%;
}

.dot.on {
  background: var(--ok);
  box-shadow: 0 0 6px rgba(61, 220, 151, 0.7);
}

.dot.off {
  background: #4b505c;
}

.ch-name,
.sk-name {
  overflow: hidden;
  flex: 1;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ch-proto,
.sk-ver {
  color: #6d7380;
  font-size: 10.5px;
}

.skill-dot {
  width: 5px;
  height: 5px;
  flex: none;
  border-radius: 50%;
  background: var(--lime);
}

.stat-panel {
  display: flex;
  justify-content: space-between;
  gap: 8px;
}

.stat {
  display: flex;
  flex-direction: column;
  align-items: center;
  flex: 1;
}

.stat strong {
  font-size: 17px;
  font-weight: 700;
}

.stat span {
  margin-top: 2px;
  color: var(--muted);
  font-size: 10.5px;
}
</style>
