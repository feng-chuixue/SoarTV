<template>
  <div class="page">
    <header class="page-head">
      <div>
        <h1>设置</h1>
        <p class="muted">模型渠道、默认模型与运行诊断都在这里，配一次就能在整个工作台复用。</p>
      </div>
    </header>

    <el-tabs v-model="tab" class="tabs">
      <el-tab-pane label="模型渠道" name="channels">
        <ModelsPage embedded />
      </el-tab-pane>

      <el-tab-pane label="默认模型" name="defaults">
        <p class="hint">
          为每种能力指定一个默认模型。画布上不显式选模型时，任务会自动走这里的默认项；
          未指定时回退到默认渠道下的第一个可用模型。
        </p>

        <div class="default-grid">
          <article v-for="slot in slots" :key="slot.capability" class="default-card surface">
            <header>
              <span class="cap" :class="slot.capability.toLowerCase()">{{ slot.label }}</span>
              <span v-if="slot.current" class="current">{{ slot.current }}</span>
            </header>
            <el-select
              :model-value="defaults[slot.capability] ?? null"
              :placeholder="slot.options.length ? `选择默认模型（${slot.options.length} 个可选）` : '未指定默认模型'"
              clearable
              style="width: 100%"
              :disabled="loadingDefaults"
              @change="(value: any) => changeDefault(slot.capability, value)"
            >
              <el-option-group v-for="group in slot.groups" :key="group.id" :label="group.label">
                <el-option
                  v-for="model in group.options"
                  :key="model.id"
                  :label="model.displayName"
                  :value="model.id"
                />
              </el-option-group>
            </el-select>
            <p v-if="slot.options.length === 0" class="empty">
              还没有 {{ slot.label }} 模型，<router-link :to="{ path: '/settings', query: { tab: 'channels' } }">去「模型渠道」添加</router-link>。
            </p>
          </article>
        </div>

        <section class="surface gen-defaults-card">
          <header class="common-head">
            <div>
              <h3>默认生成参数</h3>
              <p class="hint sm">
                新建画布节点时套用这些参数；节点上仍可单独调整，不影响已保存的节点。
              </p>
            </div>
            <button type="button" class="btn-primary" :disabled="savingGenDefaults" @click="saveGenDefaults">
              {{ savingGenDefaults ? '保存中…' : '保存' }}
            </button>
          </header>
          <div class="gen-grid">
            <label>
              <span>视频比例</span>
              <el-select v-model="genDefaults.size" style="width: 100%">
                <el-option v-for="item in GEN_RATIOS" :key="item.value" :label="item.label" :value="item.value" />
              </el-select>
            </label>
            <label>
              <span>清晰度</span>
              <el-select v-model="genDefaults.quality" style="width: 100%">
                <el-option v-for="item in GEN_QUALITIES" :key="item.value" :label="item.label" :value="item.value" />
              </el-select>
            </label>
            <label>
              <span>时长</span>
              <el-select v-model="genDefaults.duration" style="width: 100%">
                <el-option v-for="item in GEN_DURATIONS" :key="item.value" :label="item.label" :value="item.value" />
              </el-select>
            </label>
            <label>
              <span>数量</span>
              <el-select v-model="genDefaults.count" style="width: 100%">
                <el-option v-for="item in GEN_COUNTS" :key="item.value" :label="item.label" :value="item.value" />
              </el-select>
            </label>
          </div>
        </section>

        <section class="surface common-form">
          <header class="common-head">
            <div>
              <h3>通用提示词</h3>
              <p class="hint sm">
                按能力自由添加，画布节点上「通用提示词」下拉会读取这里的内容；切换另一条时会替换掉正文里上一条通用提示词。
              </p>
            </div>
          </header>

          <div class="common-tabs">
            <button
              v-for="cap in COMMON_PROMPT_CAPABILITIES"
              :key="cap"
              type="button"
              :class="{ on: commonCapability === cap }"
              @click="commonCapability = cap"
            >
              {{ capabilityLabel(cap) }}
            </button>
          </div>

          <div class="common-list">
            <article v-for="(item, index) in commonPrompts[commonCapability]" :key="index" class="common-item">
              <input v-model="item.label" class="common-name" placeholder="显示名称，例如 三视图" />
              <textarea v-model="item.text" class="common-text" rows="3" placeholder="填写完整提示词，点击节点上的通用提示词时会插入到正文最上方" />
              <button type="button" class="common-del" title="删除这条" @click="removeCommonPrompt(index)">删除</button>
            </article>
            <p v-if="!commonPrompts[commonCapability]?.length" class="empty">
              还没有{{ capabilityLabel(commonCapability) }}通用提示词，点下面「添加一条」开始写。
            </p>
          </div>

          <footer class="common-foot">
            <button type="button" class="btn-ghost" @click="addCommonPrompt">＋ 添加一条</button>
            <button type="button" class="btn-primary" :disabled="savingCommon" @click="saveCommonPrompts">
              {{ savingCommon ? '保存中…' : '保存通用提示词' }}
            </button>
          </footer>
        </section>
      </el-tab-pane>

      <el-tab-pane label="参考素材" name="reference">
        <p class="hint">
          参考图 / 视频 / 音频怎么送到模型。默认按接口格式处理；第三方接口要求不同，可以分别调整。
        </p>
        <div class="ref-list">
          <label v-for="kind in mediaKinds" :key="kind.key" class="ref-row surface">
            <span class="ref-name">{{ kind.label }}</span>
            <el-select v-model="transport[kind.key]" style="width: 268px" @change="saveTransport">
              <el-option value="auto" label="自动，按协议处理" />
              <el-option value="inline" label="直接传素材（文件 / Base64）" />
              <el-option value="url" label="上传到我的对象存储" />
              <el-option value="link" label="手动填写 HTTPS 链接" />
            </el-select>
          </label>
        </div>
        <p class="hint sm">
          「直接传素材」用当前协议支持的文件或 Base64，需要服务商支持；选「上传到我的对象存储」时会走「存储」里启用的云存储。
        </p>
      </el-tab-pane>

      <el-tab-pane label="存储" name="storage">
        <div class="store-cards">
          <div class="diag-card surface">
            <span class="diag-label">本地素材</span>
            <strong>{{ diagnostics ? formatBytes(diagnostics.storageBytes) : '—' }}</strong>
            <small>
              {{ diagnostics?.storageFiles ?? 0 }} 个文件 · 单文件上限 {{ diagnostics?.maxFileMb ?? '-' }} MB
            </small>
          </div>
          <div class="diag-card surface">
            <span class="diag-label">本地目录</span>
            <strong class="store-path">{{ diagnostics?.storagePath || '—' }}</strong>
            <small v-if="desktop">桌面版可修改；切换时会把现有素材复制到新目录，旧目录保留不删。</small>
            <small v-else>Web 版固定在后端 uploads/，可在 application.yml 调整</small>
            <div v-if="desktop" class="store-path-form">
              <el-input
                v-model="storageDirDraft"
                size="small"
                placeholder="输入新路径，支持 ~，例如 ~/Movies/SoarTV"
              />
              <button
                type="button"
                class="btn-ghost sm"
                :disabled="savingStorageDir || !storageDirDraft.trim() || storageDirDraft.trim() === diagnostics?.storagePath"
                @click="changeStorageDir"
              >
                {{ savingStorageDir ? '迁移中…' : '修改目录' }}
              </button>
            </div>
          </div>
        </div>

        <section class="surface store-clean">
          <header class="store-head">
            <div>
              <h3>存储清理</h3>
              <p class="hint sm">
                删节点、删素材只删数据库记录，文件会留在素材目录里。这里按「还被谁引用」扫出孤儿文件（已上云素材的本地副本会保留，不参与本地清理）：先移进回收站保留 7 天，之后彻底删除；云端按同样的引用规则处理，前缀之外的对象一概不碰。
              </p>
            </div>
            <button class="btn-ghost sm" :disabled="cleanupLoading" @click="loadCleanup">
              {{ cleanupLoading ? '扫描中…' : '重新扫描' }}
            </button>
          </header>

          <p v-if="cleanupError" class="hint sm clean-error">
            {{ cleanupError }}
            <button type="button" class="link" @click="loadCleanup">重试</button>
          </p>

          <div class="clean-cards" :class="{ 'is-scanning': cleanupLoading }">
            <div class="diag-card surface">
              <span class="diag-label">可回收（本地）</span>
              <strong>{{ cleanupLoading ? '…' : cleanup ? formatBytes(cleanup.eligibleBytes) : '—' }}</strong>
              <small>
                {{ cleanup?.eligibleFiles ?? 0 }} 个可回收 · 宽限期内
                {{ (cleanup?.orphanFiles ?? 0) - (cleanup?.eligibleFiles ?? 0) }} 个
              </small>
            </div>
            <div class="diag-card surface">
              <span class="diag-label">回收站</span>
              <strong>{{ cleanupLoading ? '…' : cleanup ? formatBytes(cleanup.trashBytes) : '—' }}</strong>
              <small>{{ cleanup?.trashFiles ?? 0 }} 个文件 · 保留 7 天</small>
            </div>
            <div class="diag-card surface">
              <span class="diag-label">缩略图缓存</span>
              <strong>{{ cleanupLoading ? '…' : cleanup ? formatBytes(cleanup.thumbBytes) : '—' }}</strong>
              <small>{{ cleanup?.thumbFiles ?? 0 }} 个文件 · 可随时重建</small>
            </div>
            <div class="diag-card surface">
              <span class="diag-label">云端无引用</span>
              <strong>{{ cleanupLoading ? '…' : cleanup?.cloudReady ? `${cleanup?.cloudOrphans.length ?? 0} 个` : '—' }}</strong>
              <small>{{ cleanup?.cloudNote || '云存储未启用' }}</small>
            </div>
          </div>

          <p v-if="cleanupLoading" class="hint sm clean-progress">正在扫描素材目录与云存储…</p>
          <p v-else-if="cleanupRunning" class="hint sm clean-progress">
            {{ runningAction === 'trash' ? '正在清空回收站…' : runningAction === 'thumbs' ? '正在清理缩略图缓存…' : '正在清理，请稍候…' }}
          </p>

          <div v-if="cleanup && cleanup.orphans.length" class="clean-list">
            <div v-for="item in cleanup.orphans.slice(0, 10)" :key="item.relative" class="clean-row">
              <span class="clean-path">{{ item.relative }}</span>
              <span class="clean-size">{{ formatBytes(item.bytes) }}</span>
              <span class="clean-time">
                {{ item.modified.replace('T', ' ') }}<em v-if="!item.eligible"> · 宽限期内</em>
              </span>
            </div>
            <p v-if="cleanup.orphanFiles > 10" class="hint sm">
              只列出前 10 个，共 {{ cleanup.orphanFiles }} 个（{{ formatBytes(cleanup.orphanBytes) }}）。
            </p>
          </div>
          <p v-else-if="cleanup" class="hint sm clean-empty">没有发现无引用文件，素材目录是干净的。</p>

          <footer class="store-foot">
            <span class="hint sm">
              宽限期内的新文件不会被动；云端删除直接生效。
            </span>
            <button
              class="btn-ghost"
              :disabled="cleanupRunning || !cleanup?.eligibleFiles"
              :title="!cleanup ? '点上面「重新扫描」先读取可清理的文件' : !cleanup.eligibleFiles ? '没有可立即回收的文件' : ''"
              @click="runCleanup(false)"
            >
              {{ runningAction === 'local' ? '清理中…' : '清理本地孤儿' }}
            </button>
            <button
              v-if="cleanup && cleanup.orphanFiles > cleanup.eligibleFiles"
              class="btn-ghost"
              :disabled="cleanupRunning"
              title="宽限期内的文件也一起移进回收站（仍可恢复）"
              @click="runCleanup(false, true)"
            >
              {{ runningAction === 'grace' ? '清理中…' : `立即清理（含宽限期内 ${cleanup.orphanFiles - cleanup.eligibleFiles} 个）` }}
            </button>
            <button
              class="btn-ghost"
              :disabled="cleanupRunning || !cleanup?.cloudReady || !cleanup?.cloudOrphans.length"
              @click="runCleanup(true)"
            >
              {{ runningAction === 'cloud' ? '清理中…' : '同时清理云端' }}
            </button>
            <button
              class="btn-ghost"
              :disabled="cleanupRunning || !cleanup?.trashFiles"
              :title="cleanup?.trashFiles ? '' : '回收站是空的'"
              @click="emptyTrash"
            >
              {{ runningAction === 'trash' ? '清空中…' : '清空回收站' }}
            </button>
            <button
              class="btn-ghost"
              :disabled="cleanupRunning || !cleanup?.thumbFiles"
              :title="cleanup?.thumbFiles ? '' : '没有缩略图缓存'"
              @click="clearThumbs"
            >
              {{ runningAction === 'thumbs' ? '清空中…' : '清空缩略图' }}
            </button>
          </footer>
        </section>

        <section class="surface store-form">
          <header class="store-head">
            <div>
              <h3>云存储</h3>
              <p class="hint sm">
                配置后素材默认仍只存本机；只有三种情况会上传云存储：云端协同桥接在线时的新素材（协作者直接从云存储拉取）、你在共享面板手动点「素材上云」、以及模型要求公网地址时自动转传。本地副本始终保留，上传失败会当场报错，不会静默丢图。之前已经上传、还没上云的旧素材，在共享面板点一次「素材上云」即可补传，画布节点里写死的本地地址会一起换成云端地址，协作者重新打开项目后就能看到。
              </p>
            </div>
            <el-switch v-model="cloud.enabled" />
          </header>

          <div class="store-grid">
            <label>
              <span>服务商</span>
              <el-select v-model="cloud.provider" style="width: 100%" @change="applyCloudProvider">
                <el-option v-for="item in CLOUD_PROVIDERS" :key="item.value" :value="item.value" :label="item.label" />
              </el-select>
            </label>
            <label>
              <span>{{ cloudPreset.endpointLabel }}</span>
              <el-input v-model="cloud.endpoint" :placeholder="cloudPreset.endpointPlaceholder" />
            </label>
            <label>
              <span>{{ cloudPreset.regionLabel }}</span>
              <el-select
                v-if="cloud.provider === 'qiniu'"
                v-model="cloud.region"
                filterable
                allow-create
                style="width: 100%"
                placeholder="z0"
              >
                <el-option value="z0" label="z0 · 华东" />
                <el-option value="z1" label="z1 · 华北" />
                <el-option value="z2" label="z2 · 华南" />
                <el-option value="na0" label="na0 · 北美" />
                <el-option value="as0" label="as0 · 东南亚" />
              </el-select>
              <el-input v-else v-model="cloud.region" :placeholder="cloudPreset.regionPlaceholder" />
            </label>
            <label>
              <span>Bucket</span>
              <el-input v-model="cloud.bucket" placeholder="soartv-media" />
            </label>
            <label>
              <span>Access Key</span>
              <el-input v-model="cloud.accessKey" :placeholder="cloud.provider === 'qiniu' ? 'Qiniu AccessKey' : 'AKIA…'" />
            </label>
            <label>
              <span>Secret Key</span>
              <el-input v-model="cloud.secretKey" type="password" show-password placeholder="••••••••" />
            </label>
            <label class="wide">
              <span>公开访问域名（可选）</span>
              <el-input v-model="cloud.publicBaseUrl" placeholder="https://cdn.example.com" />
            </label>
            <label>
              <span>路径前缀</span>
              <el-input v-model="cloud.prefix" placeholder="soartv/" />
            </label>
          </div>
          <p v-if="cloud.provider === 'qiniu'" class="store-note">
            七牛云 Kodo：Access Key / Secret Key 在密钥管理里获取。存储区域与上传域名都可以留空——服务端会按 Bucket 所在区域自动探测；只有想手动指定时才需要填（z0 华东、z1 华北、z2 华南、na0 北美、as0 东南亚）。
          </p>

          <footer class="store-foot">
            <span v-if="storageState" class="store-state">{{ storageState }}</span>
            <button class="btn-ghost" @click="checkStorage">检查配置</button>
            <button class="btn-primary" :disabled="savingStorage" @click="saveStorage">
              {{ savingStorage ? '保存中…' : '保存' }}
            </button>
          </footer>
        </section>
      </el-tab-pane>

      <el-tab-pane v-if="desktop" label="共享" name="share">
        <DesktopSharePanel />
      </el-tab-pane>

      <el-tab-pane label="诊断" name="diagnostics">
        <div v-if="!diagnostics" class="loading-line">加载中…</div>
        <template v-else>
          <div class="diag-grid">
            <div class="diag-card surface">
              <span class="diag-label">服务</span>
              <strong>{{ diagnostics.appName }}</strong>
              <small>Java {{ diagnostics.javaVersion }}</small>
            </div>
            <div class="diag-card surface">
              <span class="diag-label">数据库</span>
              <strong>{{ diagnostics.database }}</strong>
              <small>MySQL {{ diagnostics.databaseVersion }}</small>
            </div>
            <div class="diag-card surface">
              <span class="diag-label">存储占用</span>
              <strong>{{ formatBytes(diagnostics.storageBytes) }}</strong>
              <small>{{ diagnostics.storageFiles }} 个文件 · 单文件上限 {{ diagnostics.maxFileMb }} MB</small>
            </div>
            <div class="diag-card surface">
              <span class="diag-label">任务</span>
              <strong>{{ diagnostics.jobsRunning }} 进行中</strong>
              <small>成功 {{ diagnostics.jobsSucceeded }} · 失败 {{ diagnostics.jobsFailed }}</small>
            </div>
            <div class="diag-card surface">
              <span class="diag-label">渠道</span>
              <strong>{{ diagnostics.channelsEnabled }} / {{ diagnostics.channels }}</strong>
              <small>已启用 / 全部</small>
            </div>
            <div class="diag-card surface">
              <span class="diag-label">已启用技能</span>
              <strong>{{ diagnostics.skills }}</strong>
              <small><router-link to="/skills" class="link">去技能市场</router-link></small>
            </div>
          </div>

          <section class="diag-detail surface">
            <h3>连接与路径</h3>
            <dl>
              <dt>JDBC</dt>
              <dd>{{ diagnostics.jdbcUrl }}</dd>
              <dt>存储目录</dt>
              <dd>{{ diagnostics.storagePath }}</dd>
            </dl>
          </section>

          <section class="diag-detail surface">
            <h3>渠道连通性</h3>
            <p class="hint sm">逐个拉一次 <code>/models</code> 并计时，能快速定位 Base URL 或 Key 填错。</p>
            <div class="probe-list">
              <div v-for="channel in channels" :key="channel.id" class="probe-row">
                <span class="dot" :class="channel.enabled ? 'on' : 'off'" />
                <span class="probe-name">{{ channel.name }}</span>
                <span class="probe-proto">{{ channel.protocol }}</span>
                <span
                  v-if="probes[channel.id]"
                  class="probe-result"
                  :class="probes[channel.id].ok ? 'ok' : 'fail'"
                >
                  {{ probes[channel.id].text }}
                </span>
                <button class="btn-ghost sm" :disabled="probing === channel.id" @click="runProbe(channel)">
                  {{ probing === channel.id ? '测试中…' : '测试' }}
                </button>
              </div>
              <p v-if="channels.length === 0" class="empty">还没有渠道。</p>
            </div>
          </section>

          <div class="diag-foot">
            <button class="btn-ghost" @click="loadDiagnostics">刷新诊断</button>
          </div>
        </template>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { desktopApi, diagnosticsApi, modelApi, settingApi, storageApi } from '@/api'
import { apiErrorMessage } from '@/api/http'
import ModelsPage from '@/pages/ModelsPage.vue'
import DesktopSharePanel from '@/components/settings/DesktopSharePanel.vue'
import {
  COMMON_PROMPT_CAPABILITIES,
  DEFAULT_COMMON_PROMPTS,
  type CommonPromptMap
} from '@/components/canvas/commonPrompts'
import type { ChannelView, Diagnostics, ModelView, StorageCleanupPreview } from '@/api/types'

const route = useRoute()
const TAB_KEYS = ['channels', 'defaults', 'reference', 'storage', 'share', 'diagnostics'] as const
type TabKey = (typeof TAB_KEYS)[number]

function readTab(): TabKey {
  const raw = typeof route.query.tab === 'string' ? route.query.tab : ''
  return (TAB_KEYS as readonly string[]).includes(raw) ? (raw as TabKey) : 'channels'
}

const tab = ref<TabKey>(readTab())
watch(
  () => route.query.tab,
  () => {
    tab.value = readTab()
  }
)

/** 桌面端（本地库 + 随包后端）才有局域网共享与中继；浏览器里的普通服务端不显示这个页签。 */
const desktop = ref(false)

const channels = ref<ChannelView[]>([])
const models = ref<ModelView[]>([])
const defaults = reactive<Record<string, number | null>>({})
const loadingDefaults = ref(true)

const commonPrompts = reactive<CommonPromptMap>({})
const commonCapability = ref<string>('IMAGE')
const savingCommon = ref(false)

const diagnostics = ref<Diagnostics | null>(null)
/** 存储清理：孤儿文件预览与执行状态。 */
const cleanup = ref<StorageCleanupPreview | null>(null)
const cleanupLoading = ref(false)
const cleanupError = ref('')
const cleanupRunning = ref(false)
/** 当前正在执行的清理动作：用来把对应按钮文案切成「清理中…」，避免点了像没反应 */
const runningAction = ref<'' | 'local' | 'grace' | 'cloud' | 'trash' | 'thumbs'>('')
const storageDirDraft = ref('')
const savingStorageDir = ref(false)
const probes = reactive<Record<number, { ok: boolean; text: string }>>({})
const probing = ref<number | null>(null)

const slotDefs = [
  { capability: 'TEXT', label: '文本' },
  { capability: 'IMAGE', label: '图片' },
  { capability: 'VIDEO', label: '视频' },
  { capability: 'AUDIO', label: '音频' }
]

const channelName = (id: number) => channels.value.find((c) => c.id === id)?.name || `#${id}`
const capabilityLabel = (cap: string) => slotDefs.find((item) => item.capability === cap)?.label ?? cap

const slots = computed(() =>
  slotDefs.map((slot) => {
    const options = models.value.filter((m) => m.capability === slot.capability)
    const def = options.find((m) => m.isDefault)
    // 按渠道分组：下拉里直接以渠道名做分组标题，一眼看出模型来自哪个渠道。
    const byChannel = new Map<number, ModelView[]>()
    for (const model of options) {
      const list = byChannel.get(model.channelId) ?? []
      list.push(model)
      byChannel.set(model.channelId, list)
    }
    const groups = [...byChannel.entries()].map(([id, list]) => ({
      id,
      label: channelName(id),
      options: list
    }))
    return {
      ...slot,
      options,
      groups,
      current: def ? def.displayName : ''
    }
  })
)

/* ---------- 参考素材传输 ---------- */
const mediaKinds = [
  { key: 'image', label: '图片' },
  { key: 'video', label: '视频' },
  { key: 'audio', label: '音频' }
] as const
const transport = reactive<Record<string, string>>({ image: 'auto', video: 'auto', audio: 'auto' })

/* ---------- 云存储 ---------- */
interface CloudProviderPreset {
  value: string
  label: string
  endpointLabel: string
  endpointPlaceholder: string
  regionLabel: string
  regionPlaceholder: string
  defaultEndpoint: string
  defaultRegion: string
  endpointRequired: boolean
}

const CLOUD_PROVIDERS: CloudProviderPreset[] = [
  {
    value: 's3', label: 'Amazon S3 / S3 兼容',
    endpointLabel: 'Endpoint', endpointPlaceholder: 'https://s3.amazonaws.com',
    regionLabel: 'Region', regionPlaceholder: 'us-east-1',
    defaultEndpoint: 'https://s3.amazonaws.com', defaultRegion: 'us-east-1', endpointRequired: true
  },
  {
    value: 'oss', label: '阿里云 OSS',
    endpointLabel: 'Endpoint', endpointPlaceholder: 'https://oss-cn-hangzhou.aliyuncs.com',
    regionLabel: 'Region', regionPlaceholder: 'oss-cn-hangzhou',
    defaultEndpoint: 'https://oss-cn-hangzhou.aliyuncs.com', defaultRegion: 'oss-cn-hangzhou', endpointRequired: true
  },
  {
    value: 'cos', label: '腾讯云 COS',
    endpointLabel: 'Endpoint', endpointPlaceholder: 'https://cos.ap-guangzhou.myqcloud.com',
    regionLabel: 'Region', regionPlaceholder: 'ap-guangzhou',
    defaultEndpoint: 'https://cos.ap-guangzhou.myqcloud.com', defaultRegion: 'ap-guangzhou', endpointRequired: true
  },
  {
    value: 'qiniu', label: '七牛云 Kodo',
    endpointLabel: '上传域名（可选）', endpointPlaceholder: '留空自动按空间所在区域探测',
    regionLabel: '存储区域', regionPlaceholder: 'z0（留空也自动探测）',
    defaultEndpoint: '', defaultRegion: '', endpointRequired: false
  }
]

const cloud = reactive({
  enabled: false,
  provider: 's3',
  endpoint: '',
  region: '',
  bucket: '',
  accessKey: '',
  secretKey: '',
  publicBaseUrl: '',
  prefix: 'soartv/'
})
const cloudPreset = computed(() =>
  CLOUD_PROVIDERS.find((item) => item.value === cloud.provider) ?? CLOUD_PROVIDERS[0]
)
const savingStorage = ref(false)
const storageState = ref('')

/** 切换服务商时带入该服务商的默认地址与区域，避免留着上一家的参数。 */
function applyCloudProvider() {
  const preset = cloudPreset.value
  cloud.endpoint = preset.defaultEndpoint
  cloud.region = preset.defaultRegion
  storageState.value = ''
}

onMounted(async () => {
  void detectDesktop()
  await Promise.all([loadChannels(), loadDefaults(), loadGenDefaults(), loadTransport(), loadStorage(), loadCommonPrompts()])
  void loadCleanup()
  await loadDiagnostics()
})

async function detectDesktop() {
  try {
    const info = await desktopApi.info()
    desktop.value = Boolean(info.desktop)
    if (!desktop.value && tab.value === 'share') {
      tab.value = 'channels'
    }
  } catch {
    desktop.value = false
  }
}

async function loadTransport() {
  try {
    const saved = await settingApi.read<Record<string, string>>('reference-transport')
    for (const kind of mediaKinds) {
      const value = saved?.[kind.key]
      if (value) {
        transport[kind.key] = value
      }
    }
  } catch {
    // 没存过就是默认值，不用打扰用户
  }
}

async function saveTransport() {
  try {
    await settingApi.save('reference-transport', { ...transport })
    ElMessage.success('参考素材传输方式已保存')
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

async function loadStorage() {
  try {
    const saved = await settingApi.read<Record<string, unknown>>('storage')
    if (saved && typeof saved === 'object') {
      Object.assign(cloud, saved)
    }
  } catch {
    // 忽略首次读取失败
  }
}

/** 只做本地校验：真正的连通性要等第一次上传才知道，这里不谎报成功。 */
function checkStorage() {
  if (!cloud.enabled) {
    storageState.value = '云存储未启用，素材仍落在本地。'
    return
  }
  const missing: string[] = []
  const preset = cloudPreset.value
  if (preset.endpointRequired && !cloud.endpoint.trim()) missing.push(preset.endpointLabel)
  if (!cloud.region.trim()) missing.push(preset.regionLabel)
  if (!cloud.bucket.trim()) missing.push('Bucket')
  if (!cloud.accessKey.trim()) missing.push('Access Key')
  if (!cloud.secretKey.trim()) missing.push('Secret Key')
  if (missing.length > 0) {
    storageState.value = `还缺 ${missing.join(' / ')}`
    return
  }
  storageState.value = cloud.provider === 'qiniu'
    ? '字段齐全，保存后由第一次上传验证连通性（上传域名留空则按区域自动选择）。'
    : '字段齐全，保存后由第一次上传验证连通性。'
}

async function saveStorage() {
  savingStorage.value = true
  try {
    await settingApi.save('storage', { ...cloud })
    ElMessage.success('存储设置已保存')
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    savingStorage.value = false
  }
}

async function loadChannels() {
  try {
    channels.value = await modelApi.channels()
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

/** 默认生成参数：新建节点时套用（比例/清晰度/时长/数量）。 */
const genDefaults = reactive({ size: '1280x720', quality: '720P', duration: '5', count: '1' })
const savingGenDefaults = ref(false)
const GEN_RATIOS = [
  { value: '1280x720', label: '16:9 横屏' },
  { value: '720x1280', label: '9:16 竖屏' },
  { value: '1024x1024', label: '1:1 方形' },
  { value: '1152x864', label: '4:3' },
  { value: '864x1152', label: '3:4' }
]
const GEN_QUALITIES = ['480P', '720P', '1080P', '2K', '4K'].map((value) => ({ value, label: value }))
const GEN_DURATIONS = ['5', '10', '15'].map((value) => ({ value, label: `${value} 秒` }))
const GEN_COUNTS = ['1', '2', '3', '4'].map((value) => ({ value, label: `${value} 个` }))

async function loadGenDefaults() {
  try {
    const saved = await settingApi.read<Record<string, string>>('gen-defaults')
    if (saved) {
      if (saved.size) genDefaults.size = saved.size
      if (saved.quality) genDefaults.quality = saved.quality
      if (saved.duration) genDefaults.duration = saved.duration
      if (saved.count) genDefaults.count = saved.count
    }
  } catch {
    // 没配置过就用内置默认
  }
}

async function saveGenDefaults() {
  savingGenDefaults.value = true
  try {
    await settingApi.save('gen-defaults', { ...genDefaults })
    ElMessage.success('默认生成参数已保存')
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    savingGenDefaults.value = false
  }
}

async function loadDefaults() {
  loadingDefaults.value = true
  try {
    models.value = await modelApi.models()
    for (const slot of slotDefs) {
      const def = models.value.find((m) => m.capability === slot.capability && m.isDefault)
      defaults[slot.capability] = def ? def.id : null
    }
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    loadingDefaults.value = false
  }
}

async function changeDefault(capability: string, value: number | null) {
  const previous = defaults[capability] ?? null
  try {
    if (value) {
      await modelApi.setModelDefault(value, true)
      ElMessage.success('已设为默认模型')
    } else if (previous) {
      await modelApi.setModelDefault(previous, false)
      ElMessage.success('已取消默认模型')
    }
    await loadDefaults()
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

async function loadCommonPrompts() {
  let saved: CommonPromptMap | null = null
  try {
    saved = await settingApi.read<CommonPromptMap>('common-prompts')
  } catch {
    // 没存过就用内置默认
  }
  for (const cap of COMMON_PROMPT_CAPABILITIES) {
    const list = saved?.[cap]
    commonPrompts[cap] = Array.isArray(list) && list.length
      ? list.map((item) => ({ label: item.label ?? '', text: item.text ?? '' }))
      : (DEFAULT_COMMON_PROMPTS[cap] ?? []).map((item) => ({ ...item }))
  }
}

function addCommonPrompt() {
  const list = commonPrompts[commonCapability.value] ?? []
  list.push({ label: '', text: '' })
  commonPrompts[commonCapability.value] = list
}

function removeCommonPrompt(index: number) {
  commonPrompts[commonCapability.value].splice(index, 1)
}

async function saveCommonPrompts() {
  for (const cap of COMMON_PROMPT_CAPABILITIES) {
    const invalid = (commonPrompts[cap] ?? []).some((item) => !item.label.trim() || !item.text.trim())
    if (invalid) {
      commonCapability.value = cap
      ElMessage.warning('通用提示词的名称和内容都要填写，或删掉空行')
      return
    }
  }
  const payload: CommonPromptMap = {}
  for (const cap of COMMON_PROMPT_CAPABILITIES) {
    payload[cap] = (commonPrompts[cap] ?? []).map((item) => ({ label: item.label.trim(), text: item.text.trim() }))
  }
  savingCommon.value = true
  try {
    await settingApi.save('common-prompts', payload)
    ElMessage.success('通用提示词已保存，画布节点下次打开即可使用')
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    savingCommon.value = false
  }
}

async function loadCleanup() {
  cleanupLoading.value = true
  cleanupError.value = ''
  try {
    cleanup.value = await storageApi.cleanupPreview()
  } catch (e) {
    cleanup.value = null
    const message = apiErrorMessage(e)
    // 非管理员返回 403：把原因写清楚，别让整块面板只剩「—」和禁用按钮
    cleanupError.value = /权限|403/.test(message)
      ? '存储清理需要管理员账号，当前账号没有权限'
      : message || '读取清理数据失败'
  } finally {
    cleanupLoading.value = false
  }
}

/** 清理孤儿文件；带 cloud=true 时连云端无引用对象一起删。 */
async function runCleanup(withCloud: boolean, ignoreGrace = false) {
  const preview = cleanup.value
  if (!preview) {
    return
  }
  const grace = ignoreGrace ? 0 : preview.graceDays
  const count = ignoreGrace ? preview.orphanFiles : preview.eligibleFiles
  const bytes = ignoreGrace ? preview.orphanBytes : preview.eligibleBytes
  const inGrace = preview.orphanFiles - preview.eligibleFiles
  const localText = count
    ? `本地 ${count} 个文件（${formatBytes(bytes)}）会移进回收站${ignoreGrace && inGrace > 0 ? `，其中 ${inGrace} 个还在宽限期内` : ''}`
    : '本地没有可以立即回收的文件'
  const cloudText = withCloud && preview.cloudOrphans.length
    ? `；云端 ${preview.cloudOrphans.length} 个对象会被直接删除`
    : ''
  const graceText = ignoreGrace
    ? `。回收站保留 7 天，期间还能恢复`
    : `。宽限期 ${preview.graceDays} 天内的文件不会被动`
  try {
    await ElMessageBox.confirm(
      `${localText}${cloudText}${graceText}。`,
      ignoreGrace ? '立即清理（忽略宽限期）' : '确认清理存储',
      { type: 'warning', confirmButtonText: '开始清理', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  cleanupRunning.value = true
  runningAction.value = withCloud ? 'cloud' : ignoreGrace ? 'grace' : 'local'
  try {
    const result = await storageApi.cleanupApply({ local: true, cloud: withCloud, graceDays: grace })
    const parts = [`本地回收 ${result.localMoved} 个（${formatBytes(result.localBytes)}）`]
    if (withCloud) {
      parts.push(`云端删除 ${result.cloudDeleted} 个`)
    }
    ElMessage.success(parts.join('，'))
    await Promise.all([loadCleanup(), loadDiagnostics()])
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    cleanupRunning.value = false
    runningAction.value = ''
  }
}

async function emptyTrash() {
  try {
    await ElMessageBox.confirm('回收站里的文件会被彻底删除，无法恢复。', '清空回收站', {
      type: 'warning',
      confirmButtonText: '彻底删除',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  cleanupRunning.value = true
  runningAction.value = 'trash'
  try {
    const result = await storageApi.emptyTrash()
    ElMessage.success(`已释放 ${formatBytes(result.freedBytes)}`)
    await Promise.all([loadCleanup(), loadDiagnostics()])
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    cleanupRunning.value = false
    runningAction.value = ''
  }
}

async function clearThumbs() {
  cleanupRunning.value = true
  runningAction.value = 'thumbs'
  try {
    const result = await storageApi.clearThumbs()
    ElMessage.success(`已清空缩略图缓存，释放 ${formatBytes(result.freedBytes)}；下次打开画布会自动重建`)
    await Promise.all([loadCleanup(), loadDiagnostics()])
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    cleanupRunning.value = false
  }
}

async function loadDiagnostics() {
  try {
    diagnostics.value = await diagnosticsApi.get()
    storageDirDraft.value = diagnostics.value.storagePath || ''
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

async function changeStorageDir() {
  const target = storageDirDraft.value.trim()
  if (!target) {
    ElMessage.warning('请先填写新的本地目录')
    return
  }
  if (target === diagnostics.value?.storagePath) {
    ElMessage.info('目录没有变化')
    return
  }
  try {
    await ElMessageBox.confirm(
      `将现有素材复制到：\n${target}\n\n旧目录会保留不删，复制完成后新素材写入新目录。新目录中的同名文件会被覆盖。`,
      '修改本地目录',
      { type: 'warning', confirmButtonText: '确认迁移', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  savingStorageDir.value = true
  try {
    const result = await desktopApi.setStorageDir(target)
    await loadDiagnostics()
    ElMessage.success(`已切换目录，复制 ${result.filesCopied} 个文件（${formatBytes(result.bytesCopied)}）`)
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    savingStorageDir.value = false
  }
}

async function runProbe(channel: ChannelView) {
  probing.value = channel.id
  try {
    const result = await modelApi.testChannel(channel.id)
    probes[channel.id] = {
      ok: result.reachable,
      text: result.reachable
        ? `${result.latencyMs} ms · ${result.modelCount} 个模型`
        : result.message
    }
  } catch (e) {
    probes[channel.id] = { ok: false, text: apiErrorMessage(e) }
  } finally {
    probing.value = null
  }
}

function formatBytes(bytes: number) {
  if (!bytes) {
    return '0 B'
  }
  const units = ['B', 'KB', 'MB', 'GB']
  let value = bytes
  let unit = 0
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024
    unit++
  }
  return `${value.toFixed(unit === 0 ? 0 : 1)} ${units[unit]}`
}
</script>

<style scoped>
.gen-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: 12px 16px;
  margin-top: 12px;
}

.gen-grid label {
  display: flex;
  flex-direction: column;
  gap: 6px;
  color: var(--muted, #8a8f99);
  font-size: 12px;
}

.gen-grid label > span {
  font-weight: 500;
}

.page {
  padding: 30px 34px 44px;
}

.page-head {
  margin-bottom: 10px;
}

.page-head h1 {
  font-size: 24px;
  letter-spacing: -0.01em;
}

.page-head p {
  margin-top: 6px;
  font-size: 13px;
}

.tabs :deep(.el-tabs__header) {
  margin-bottom: 20px;
}

.hint {
  color: var(--muted);
  font-size: 12.5px;
  line-height: 1.7;
}

.hint.sm {
  margin-top: 4px;
  font-size: 11.5px;
}

.hint code {
  padding: 1px 5px;
  border-radius: 4px;
  background: var(--surface-2);
  font-size: 11.5px;
}

.default-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(250px, 1fr));
  gap: 14px;
  margin-top: 16px;
}

.common-form {
  margin-top: 18px;
  padding: 16px;
  border-radius: 13px;
}

.common-head h3 {
  margin: 0 0 5px;
  font-size: 14px;
}

.common-tabs {
  display: flex;
  gap: 6px;
  margin: 14px 0 12px;
}

.common-tabs button {
  padding: 5px 12px;
  border: 1px solid var(--border);
  border-radius: 7px;
  background: transparent;
  color: var(--muted);
  font-family: inherit;
  font-size: 11.5px;
  cursor: pointer;
}

.common-tabs button.on {
  border-color: var(--accent);
  background: var(--accent);
  color: #fff;
}

.common-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.common-item {
  display: grid;
  grid-template-columns: minmax(140px, 180px) minmax(0, 1fr) auto;
  gap: 10px;
  align-items: start;
}

.common-name,
.common-text {
  width: 100%;
  padding: 7px 9px;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: var(--surface-2);
  color: var(--text);
  font-family: inherit;
  font-size: 11.5px;
  outline: none;
}

.common-name:focus,
.common-text:focus {
  border-color: var(--accent);
}

.common-text {
  min-height: 66px;
  resize: vertical;
  line-height: 1.6;
}

.common-del {
  height: 30px;
  padding: 0 10px;
  border: 1px solid var(--border);
  border-radius: 7px;
  background: transparent;
  color: var(--muted);
  font-family: inherit;
  font-size: 11px;
  cursor: pointer;
}

.common-del:hover {
  border-color: #d9534f;
  color: #ff8f8f;
}

.common-foot {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  margin-top: 12px;
}

.default-card {
  padding: 15px 16px 16px;
  border-radius: 13px;
}

.default-card header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 11px;
}

.cap {
  padding: 2px 7px;
  border-radius: 5px;
  font-size: 10.5px;
}

.cap.text {
  background: rgba(139, 92, 246, 0.16);
  color: #cbb9ff;
}

.cap.image {
  background: rgba(61, 220, 151, 0.16);
  color: var(--ok);
}

.cap.video {
  background: rgba(245, 181, 68, 0.16);
  color: var(--warn);
}

.cap.audio {
  background: rgba(90, 170, 255, 0.16);
  color: #8ac0ff;
}

.current {
  overflow: hidden;
  max-width: 150px;
  color: #6d7380;
  font-size: 10.5px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.empty {
  margin-top: 9px;
  color: #6d7380;
  font-size: 11px;
}

.empty a {
  color: var(--accent);
  cursor: pointer;
  text-decoration: none;
}

.empty a:hover {
  text-decoration: underline;
}

.loading-line {
  color: var(--muted);
  font-size: 12.5px;
}

.diag-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.diag-card {
  display: flex;
  flex-direction: column;
  padding: 14px 15px;
  border-radius: 13px;
}

.diag-label {
  color: #6d7380;
  font-size: 10.5px;
  letter-spacing: 0.04em;
}

.diag-card strong {
  margin-top: 6px;
  font-size: 16px;
  font-weight: 700;
}

.diag-card small {
  margin-top: 4px;
  color: var(--muted);
  font-size: 11px;
}

.link {
  color: #cbb9ff;
}

/* ---------- 参考素材传输 ---------- */
.ref-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin: 14px 0 12px;
}

.ref-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 12px 16px;
  border-radius: 12px;
}

.ref-name {
  font-size: 12.5px;
  font-weight: 600;
}

/* ---------- 云存储 ---------- */
.store-cards {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(280px, 1fr));
  gap: 12px;
}

.store-path {
  overflow: hidden;
  font-size: 11.5px !important;
  word-break: break-all;
}

.store-path-form {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 10px;
}

.store-path-form :deep(.el-input) {
  min-width: 0;
  flex: 1;
}

.store-form {
  margin-top: 14px;
  padding: 16px 17px 14px;
  border-radius: 13px;
}

.store-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--line);
}

.store-head h3 {
  font-size: 13px;
  font-weight: 600;
}

.store-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: 12px 14px;
  padding: 14px 0 4px;
}

.store-grid label {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 5px;
  color: var(--muted);
  font-size: 11.5px;
}

.store-grid label.wide {
  grid-column: span 2;
}

.store-note {
  margin: 4px 0 0;
  color: var(--muted);
  font-size: 11px;
  line-height: 1.7;
}

.store-note code {
  color: var(--text);
  font-size: 10.5px;
}

.store-clean {
  margin-top: 12px;
}

/* 头部右侧的动作按钮不能被长说明挤窄：否则「重新扫描」会竖排 */
.store-head > .btn-ghost,
.store-head > .btn-primary {
  flex: 0 0 auto;
  white-space: nowrap;
}

.clean-cards {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(210px, 1fr));
  gap: 10px;
  margin-bottom: 12px;
}

.clean-cards .diag-card {
  padding: 13px 15px 14px;
}

.clean-cards .diag-card strong {
  margin-top: 3px;
  font-size: 20px;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.01em;
}

.clean-cards .diag-card small {
  margin-top: 3px;
  font-size: 10.5px;
  line-height: 1.5;
}

.clean-error {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 10px 0 0;
  color: #ff9b9b;
}

/* 扫描中：卡片整体压暗一点，数字位显示 … */
.clean-cards.is-scanning .diag-card {
  opacity: 0.7;
}

.clean-progress {
  margin: 10px 0 0;
  color: var(--muted);
}

.clean-error .link {
  border: 0;
  background: transparent;
  padding: 0;
  font-size: inherit;
  cursor: pointer;
}

.clean-list {
  max-height: 220px;
  overflow: auto;
  padding: 8px 10px;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: var(--surface-2, rgba(255, 255, 255, 0.03));
}

.clean-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto auto;
  gap: 10px;
  align-items: center;
  padding: 3px 0;
  font-size: 11.5px;
  color: var(--muted);
}

.clean-path {
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
  font-family: var(--font-mono, monospace);
}

.clean-size,
.clean-time {
  white-space: nowrap;
  color: var(--text-faint, var(--muted));
}

.clean-empty {
  margin: 0 0 4px;
}

/* 底部说明太长时先独占一行，按钮换到下一行右对齐，避免按钮被压到换行/竖排 */
.store-foot {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-end;
  gap: 8px 10px;
  padding-top: 12px;
}

.store-foot .hint {
  flex: 1 1 100%;
  margin: 0;
}

.store-foot .btn-ghost {
  flex: 0 0 auto;
  white-space: nowrap;
}

.store-state {
  margin-right: auto;
  color: var(--muted);
  font-size: 11.5px;
}

.diag-detail {
  margin-top: 14px;
  padding: 16px 17px;
  border-radius: 13px;
}

.diag-detail h3 {
  margin-bottom: 10px;
  font-size: 13px;
  font-weight: 600;
}

.diag-detail dl {
  display: grid;
  grid-template-columns: 74px 1fr;
  gap: 7px 12px;
  margin: 0;
  font-size: 11.5px;
}

.diag-detail dt {
  color: #6d7380;
}

.diag-detail dd {
  margin: 0;
  overflow: hidden;
  color: #9aa1ae;
  font-family: 'SFMono-Regular', Consolas, monospace;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.probe-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 12px;
}

.probe-row {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 8px 10px;
  border: 1px solid var(--border);
  border-radius: 9px;
  background: var(--surface-2);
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
}

.dot.off {
  background: #4b505c;
}

.probe-name {
  min-width: 0;
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.probe-proto {
  color: #6d7380;
  font-size: 10.5px;
}

.probe-result {
  font-size: 11px;
}

.probe-result.ok {
  color: var(--ok);
}

.probe-result.fail {
  color: var(--danger);
}

.btn-ghost.sm {
  height: 24px;
  padding: 0 9px;
  font-size: 11px;
}

.diag-foot {
  margin-top: 14px;
}
</style>
