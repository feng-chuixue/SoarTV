<template>
  <div class="page plugin-page">
    <header class="page-head">
      <div>
        <h1>插件</h1>
        <p class="muted">插件分类 · 管理随应用发布的接口格式、你安装的接口插件，以及它们的启用状态。</p>
      </div>
      <div class="head-actions">
        <button class="btn-ghost" @click="protocolOpen = true">
          接口格式目录 ({{ protocols.length }})
        </button>
        <button class="btn-ghost" :disabled="loading" @click="reload">
          <el-icon><Refresh /></el-icon> 刷新插件
        </button>
        <button class="btn-primary" @click="openInstall">
          <el-icon><Plus /></el-icon> 安装
        </button>
      </div>
    </header>

    <div class="toolbar">
      <div class="group-tabs">
        <button
          v-for="tabItem in groupTabs"
          :key="tabItem.key"
          class="group-tab"
          :class="{ on: tab === tabItem.key }"
          @click="tab = tabItem.key"
        >
          {{ tabItem.label }} <span>{{ tabItem.count }}</span>
        </button>
      </div>
      <div class="filters">
        <el-input v-model="query" placeholder="搜索插件名称、描述或作者" clearable style="width: 250px">
          <template #prefix><el-icon><Search /></el-icon></template>
        </el-input>
        <el-select v-model="statusFilter" style="width: 130px">
          <el-option label="全部状态" value="all" />
          <el-option label="已启用" value="enabled" />
          <el-option label="已停用" value="disabled" />
        </el-select>
        <el-select v-model="originFilter" style="width: 130px">
          <el-option label="全部来源" value="all" />
          <el-option v-for="item in originOptions" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
      </div>
    </div>

    <div v-loading="loading" class="groups">
      <section v-for="group in grouped" :key="group.key" class="group">
        <header class="group-head">
          <div>
            <h2>{{ group.label }} <span class="count">{{ group.items.length }}</span></h2>
            <p class="muted">{{ group.description }}</p>
          </div>
        </header>
        <div v-if="group.items.length" class="grid">
          <article v-for="item in group.items" :key="item.pluginId" class="plugin-card surface">
            <div class="card-top">
              <span class="plug-icon"><el-icon :size="18"><Connection /></el-icon></span>
              <div class="badges">
                <span class="badge origin" :class="item.origin">{{ originLabel(item.origin) }}</span>
                <span v-if="item.builtin" class="badge builtin">内置</span>
                <span v-if="hasModule(item)" class="badge module">插件提供</span>
                <span class="badge status" :class="item.enabled ? 'on' : 'off'">
                  {{ item.enabled ? '已启用' : '已停用' }}
                </span>
              </div>
            </div>

            <h3 class="card-title" :title="item.name">{{ item.name }}</h3>
            <p class="desc">{{ item.description || '这个插件没有写描述。' }}</p>

            <div class="cap-row">
              <span v-for="cap in item.capabilities" :key="cap" class="cap-tag" :class="cap.toLowerCase()">
                {{ capLabel(cap) }}
              </span>
              <span v-if="item.capabilities.length === 0" class="cap-tag">应用扩展</span>
            </div>

            <div class="meta-row">
              <span>v{{ item.version }}</span>
              <span>{{ item.providerIds.length }} 个接口</span>
              <span v-if="item.presetCount">{{ item.presetCount }} 个服务商预设</span>
              <span v-if="item.author">· {{ item.author }}</span>
            </div>
            <p v-if="item.loadError" class="load-error">{{ item.loadError }}</p>

            <div class="card-foot">
              <el-switch
                :model-value="item.enabled"
                size="small"
                :aria-label="`${item.name}，当前${item.enabled ? '已启用' : '已停用'}，点击切换`"
                @change="(val: any) => toggle(item, Boolean(val))"
              />
              <div class="card-actions">
                <button v-if="item.hasConfig" class="btn-ghost sm" @click="openConfig(item)">设置</button>
                <button class="btn-ghost sm" @click="openDetail(item)">详情</button>
                <button v-if="!item.builtin" class="btn-ghost sm danger" @click="removePlugin(item)">卸载</button>
              </div>
            </div>
          </article>
        </div>
        <p v-else class="group-empty muted">暂无该类型的插件</p>
      </section>

      <div v-if="!loading && filtered.length === 0" class="empty-state surface">
        <el-icon :size="30"><Connection /></el-icon>
        <p>没有匹配的插件</p>
        <p class="tip">试试清空搜索词，或放宽筛选条件。</p>
        <button class="btn-ghost" @click="clearFilters">清除筛选</button>
      </div>
    </div>

    <p class="safety muted">
      接口插件只声明请求格式，不携带代码；内置接口由应用随版本发布。第三方插件可以读取你填写的密钥并向服务商发起付费生成，请只安装你信任的插件。
    </p>

    <!-- 安装插件 -->
    <el-dialog v-model="installOpen" title="安装插件" width="760px" :close-on-click-modal="false">
      <div class="install-grid">
        <div class="guide">
          <h4>接口插件怎么工作</h4>
          <p>一个插件用一份 <code>manifest.json</code> 描述「怎么发请求」：请求路径、请求头、请求体表达式、轮询与响应解析。</p>
          <p>安装后，它提供的接口格式会出现在「模型配置 → 高级设置 → 接口格式」里。密钥仍然保存在你自己的渠道里。</p>
          <p class="muted">支持 <code>.beeftv-plugin</code>、<code>.zip</code>、<code>.json</code>；包根目录需要有 manifest.json。</p>
          <div class="guide-sample">示例清单字段：id / name / version / contributes.providers[].create / response</div>
        </div>
        <div class="install-form">
          <div class="mode-tabs">
            <button :class="{ on: installMode === 'file' }" @click="installMode = 'file'">上传插件包</button>
            <button :class="{ on: installMode === 'text' }" @click="installMode = 'text'">粘贴清单</button>
          </div>

          <label
            v-if="installMode === 'file'"
            class="dropzone"
            :class="{ over: dragging, picked: !!installFile }"
            @dragover.prevent="dragging = true"
            @dragleave.prevent="dragging = false"
            @drop.prevent="onDrop"
          >
            <input type="file" accept=".json,.zip,.beeftv-plugin" @change="onFileChange" />
            <el-icon :size="26"><UploadFilled /></el-icon>
            <strong>{{ installFile ? installFile.name : (dragging ? '释放文件以上传插件' : '点击选择插件文件，也可拖拽到此处') }}</strong>
            <span>支持 .beeftv-plugin / .zip / .json · 不超过 48 MiB</span>
          </label>

          <el-input
            v-else
            v-model="manifestText"
            type="textarea"
            :rows="10"
            placeholder='粘贴 manifest.json，例如 {"id":"my-interface","name":"我的接口",...}'
            class="mono-input"
          />

          <div class="risk">
            <strong>安装风险</strong>
            <p>这是第三方插件，应用没有审核过它的内容。它会使用你在模型渠道里保存的 API Key 向服务商发起请求，费用由服务商结算。请只安装你信任的插件。</p>
            <label class="risk-check">
              <input v-model="riskAccepted" type="checkbox" /> 我了解风险，确认安装
            </label>
          </div>
        </div>
      </div>
      <template #footer>
        <button class="btn-ghost" @click="installOpen = false">取消</button>
        <button class="btn-primary" :disabled="installing || !canInstall" @click="doInstall">
          {{ installing ? '安装中…' : '确认安装' }}
        </button>
      </template>
    </el-dialog>

    <!-- 插件详情 -->
    <el-dialog v-model="detailOpen" :title="detail ? detail.plugin.name + ' · 插件详情' : '插件详情'" width="900px">
      <div v-if="detail" class="detail">
        <div class="detail-head">
          <div>
            <p class="muted">v{{ detail.plugin.version }} · {{ detail.plugin.author || '未署名' }} · {{ originLabel(detail.plugin.origin) }} · {{ detail.plugin.pluginId }}</p>
            <p class="muted">能力：{{ detail.plugin.capabilities.map(capLabel).join(' / ') || '应用扩展' }}</p>
          </div>
          <div class="detail-actions">
            <button class="btn-ghost sm" @click="exportPlugin(detail.plugin)">导出清单</button>
            <button v-if="detail.plugin.hasConfig" class="btn-ghost sm" @click="openConfig(detail.plugin)">设置</button>
          </div>
        </div>

        <div class="detail-block">
          <strong>接入位置</strong>
          <p class="muted">{{ detail.plugin.builtin ? '随应用发布的接口格式：在「模型配置」的接口格式里选择，不在插件中心管理安装。' : '用户安装的接口插件：出现在「模型配置」的接口格式列表里。' }}</p>
          <div class="addr-list">
            <code v-for="addr in detail.requestAddresses" :key="addr">{{ addr }}</code>
          </div>
          <p class="muted">提供的接口格式：{{ detail.plugin.providerIds.join(' / ') || '—' }}</p>
        </div>

        <div class="detail-block">
          <strong>权限与能力</strong>
          <div class="cap-row">
            <span v-for="p in detail.permissions" :key="p" class="cap-tag">{{ permissionLabel(p) }}</span>
            <span v-for="cap in detail.plugin.capabilities" :key="cap" class="cap-tag" :class="cap.toLowerCase()">{{ capLabel(cap) }}</span>
          </div>
          <p class="muted">启停范围：当前用户 · 信任依据：{{ detail.plugin.builtin ? '随应用发布' : '用户自行安装' }}</p>
        </div>

        <details class="doc-block" open>
          <summary>使用说明</summary>
          <pre class="doc">{{ detail.documentation || '这个插件没有附带使用说明。' }}</pre>
        </details>

        <details class="doc-block">
          <summary>原始清单</summary>
          <pre class="doc mono">{{ JSON.stringify(detail.manifest, null, 2) }}</pre>
        </details>

        <div class="detail-block try-block">
          <strong>离线试跑</strong>
          <p class="muted">按清单拼出将要发出的请求，用来核对字段位置；不会真的调用服务商，不产生费用。</p>
          <div class="try-grid">
            <el-select v-model="tryForm.protocol" placeholder="接口格式" style="width: 100%">
              <el-option
                v-for="p in detailProtocols"
                :key="p.value"
                :label="`${p.label} (${p.value})`"
                :value="p.value"
              />
            </el-select>
            <el-input v-model="tryForm.baseUrl" placeholder="服务地址" />
            <el-input v-model="tryForm.apiKey" placeholder="API Key（仅用于预览）" />
            <el-input v-model="tryForm.model" placeholder="模型 ID" />
            <el-input v-model="tryForm.prompt" placeholder="提示词" />
            <button class="btn-primary" :disabled="trying || !tryForm.protocol" @click="runTry">
              {{ trying ? '拼装中…' : '试跑' }}
            </button>
          </div>
          <div v-if="tryResult" class="try-result">
            <p><code>{{ tryResult.method }} {{ tryResult.url }}</code></p>
            <p class="muted">Content-Type：{{ tryResult.contentType }}</p>
            <div class="try-cols">
              <pre class="mono">{{ JSON.stringify(tryResult.headers, null, 2) }}</pre>
              <pre class="mono">{{ JSON.stringify(tryResult.body, null, 2) }}</pre>
            </div>
            <p v-for="note in tryResult.notes" :key="note" class="muted">· {{ note }}</p>
          </div>
        </div>
      </div>
    </el-dialog>

    <!-- 插件设置 -->
    <el-dialog v-model="configOpen" :title="configTarget ? configTarget.name + ' 设置' : '插件设置'" width="520px">
      <p class="muted">只展示这个插件实际支持的配置项。</p>
      <el-form label-position="top" class="config-form">
        <el-form-item v-for="field in configFields" :key="field.name" :label="field.label + (field.required ? ' *' : '')">
          <el-select v-if="field.options.length" v-model="configValues[field.name]" style="width: 100%">
            <el-option v-for="opt in field.options" :key="opt" :label="opt" :value="opt" />
          </el-select>
          <el-input
            v-else
            v-model="configValues[field.name]"
            :type="field.secret ? 'password' : field.type === 'number' ? 'number' : 'text'"
            :show-password="field.secret"
            :placeholder="field.type === 'url' ? 'https://...' : field.label"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <button class="btn-ghost" @click="configOpen = false">取消</button>
        <button class="btn-primary" :disabled="savingConfig" @click="saveConfig">保存配置</button>
      </template>
    </el-dialog>

    <!-- 接口格式目录 -->
    <el-dialog v-model="protocolOpen" title="接口格式目录" width="1000px">
      <div class="catalog-toolbar">
        <el-input v-model="protocolQuery" placeholder="搜索接口名称、插件 ID 或请求路径" clearable style="width: 280px">
          <template #prefix><el-icon><Search /></el-icon></template>
        </el-input>
        <el-select v-model="protocolCap" style="width: 130px">
          <el-option label="全部能力" value="all" />
          <el-option v-for="cap in caps" :key="cap.value" :label="cap.label" :value="cap.value" />
        </el-select>
        <span class="muted">已启用接口 {{ protocols.length }} 个</span>
      </div>
      <div class="protocol-list">
        <div v-for="row in visibleProtocols" :key="row.value" class="protocol-row">
          <div class="p-main">
            <strong>{{ row.label }}</strong>
            <code>{{ row.value }}</code>
            <span v-for="cap in row.capabilities" :key="cap" class="cap-tag" :class="cap.toLowerCase()">{{ capLabel(cap) }}</span>
            <span class="muted">{{ row.request }}</span>
          </div>
          <div class="p-side">
            <span class="muted">{{ row.builtin ? '内置接口' : '插件提供' }}</span>
            <button class="btn-ghost sm" @click="tryFromCatalog(row)">试跑</button>
          </div>
        </div>
        <p v-if="visibleProtocols.length === 0" class="muted catalog-empty">没有匹配的接口格式</p>
      </div>
      <div class="preset-block">
        <strong>更多服务商预设 ({{ presets.length }})</strong>
        <p class="muted">协议里声明的服务商，新建模型服务时选一个就会自动带出名称、地址和接口格式。</p>
        <div class="preset-row">
          <button v-for="preset in presets" :key="preset.id" class="preset-chip" :title="preset.baseUrl" @click="copyPreset(preset)">
            {{ preset.label }}
          </button>
        </div>
      </div>
      <div v-if="catalogTryResult" class="try-result">
        <p><code>{{ catalogTryResult.method }} {{ catalogTryResult.url }}</code></p>
        <pre class="mono">{{ JSON.stringify(catalogTryResult.body, null, 2) }}</pre>
      </div>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Connection, Plus, Refresh, Search, UploadFilled } from '@element-plus/icons-vue'
import { pluginApi } from '@/api'
import { apiErrorMessage } from '@/api/http'
import type {
  PluginConfigField,
  PluginDetail,
  PluginPresetView,
  PluginProtocolView,
  PluginTryResult,
  PluginView
} from '@/api/types'

type GroupKey = 'all' | 'builtin' | 'interface' | 'app'

const loading = ref(true)
const plugins = ref<PluginView[]>([])
const protocols = ref<PluginProtocolView[]>([])
const presets = ref<PluginPresetView[]>([])
const query = ref('')
const statusFilter = ref('all')
const originFilter = ref('all')
const tab = ref<GroupKey>('all')

const originOptions = [
  { value: 'official', label: '官方' },
  { value: 'custom', label: '自定义' },
  { value: 'thirdParty', label: '第三方' }
]
const caps = [
  { value: 'TEXT', label: '文本' },
  { value: 'IMAGE', label: '图片' },
  { value: 'VIDEO', label: '视频' },
  { value: 'AUDIO', label: '音频' }
]
const groupMeta = [
  {
    key: 'builtin' as const,
    label: '内置接口',
    description: '随应用发布的接口格式，在模型服务的「接口格式」中选择；停用后会移到「接口插件」，方便随时恢复。'
  },
  {
    key: 'interface' as const,
    label: '接口插件',
    description: '提供模型接口的插件，安装后会出现在模型服务的接口格式列表里。'
  },
  {
    key: 'app' as const,
    label: '应用插件',
    description: '画布、素材与工作流扩展，不直接提供生成接口。'
  }
]

const groupTabs = computed(() => [
  { key: 'all' as GroupKey, label: '全部', count: plugins.value.length },
  ...groupMeta.map((g) => ({
    key: g.key,
    label: g.label,
    count: plugins.value.filter((p) => p.group === g.key).length
  }))
])

const filtered = computed(() => plugins.value.filter((item) => {
  if (tab.value !== 'all' && item.group !== tab.value) return false
  if (statusFilter.value === 'enabled' && !item.enabled) return false
  if (statusFilter.value === 'disabled' && item.enabled) return false
  if (originFilter.value !== 'all' && item.origin !== originFilter.value) return false
  const q = query.value.trim().toLowerCase()
  if (q) {
    const haystack = [item.name, item.pluginId, item.description, item.author, ...item.providerIds]
      .join(' ').toLowerCase()
    if (!haystack.includes(q)) return false
  }
  return true
}))

const grouped = computed(() => groupMeta
  .filter((g) => tab.value === 'all' || tab.value === g.key)
  .map((g) => ({ ...g, items: filtered.value.filter((p) => p.group === g.key) })))

function capLabel(value: string) {
  return caps.find((c) => c.value === value)?.label ?? value
}
function originLabel(value: string) {
  return originOptions.find((o) => o.value === value)?.label ?? value
}
function hasModule(item: PluginView) {
  return protocols.value.some((p) => p.pluginId === item.pluginId && p.module)
}
function permissionLabel(value: string) {
  const map: Record<string, string> = {
    'generation.run': '发起生成', 'media.read': '读取素材', 'media.write': '写入素材',
    'canvas.write': '编辑画布', 'network.outbound': '访问外部接口'
  }
  return map[value] ?? value
}
function err(e: unknown) {
  return apiErrorMessage(e)
}

async function reload() {
  loading.value = true
  try {
    const [list, catalog, presetList] = await Promise.all([
      pluginApi.list(), pluginApi.catalog(), pluginApi.presets()
    ])
    plugins.value = list
    protocols.value = catalog
    presets.value = presetList
  } catch (e) {
    ElMessage.error('读取插件失败：' + err(e))
  } finally {
    loading.value = false
  }
}
onMounted(reload)

function clearFilters() {
  query.value = ''
  statusFilter.value = 'all'
  originFilter.value = 'all'
  tab.value = 'all'
}

async function toggle(item: PluginView, enabled: boolean) {
  try {
    const updated = await pluginApi.activation(item.pluginId, enabled)
    Object.assign(item, updated)
    ElMessage.success(`${item.name}${enabled ? '已启用' : '已停用'}`)
    await reload()
  } catch (e) {
    ElMessage.error(err(e))
  }
}

async function removePlugin(item: PluginView) {
  try {
    await ElMessageBox.confirm(
      `卸载「${item.name}」后，正在使用它的模型会报「接口类型未安装」，需要重新选择接口格式。`,
      '卸载插件？', { confirmButtonText: '卸载', cancelButtonText: '取消', type: 'warning' }
    )
  } catch {
    return
  }
  try {
    await pluginApi.remove(item.pluginId)
    ElMessage.success(`已卸载插件「${item.name}」`)
    await reload()
  } catch (e) {
    ElMessage.error('卸载插件失败：' + err(e))
  }
}

async function exportPlugin(item: PluginView) {
  try {
    const res = await pluginApi.downloadPackage(item.pluginId)
    const blob = new Blob([res.data], { type: 'application/json' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `${item.pluginId}.json`
    a.click()
    URL.revokeObjectURL(url)
  } catch (e) {
    ElMessage.error('导出清单失败：' + err(e))
  }
}

/* ---------- 安装 ---------- */
const installOpen = ref(false)
const installMode = ref<'file' | 'text'>('file')
const installFile = ref<File | null>(null)
const manifestText = ref('')
const riskAccepted = ref(false)
const dragging = ref(false)
const installing = ref(false)
const canInstall = computed(() => riskAccepted.value &&
  (installMode.value === 'file' ? !!installFile.value : manifestText.value.trim().length > 10))

function openInstall() {
  installMode.value = 'file'
  installFile.value = null
  manifestText.value = ''
  riskAccepted.value = false
  dragging.value = false
  installOpen.value = true
}
function onFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  installFile.value = input.files?.[0] ?? null
}
function onDrop(event: DragEvent) {
  dragging.value = false
  installFile.value = event.dataTransfer?.files?.[0] ?? null
}
async function doInstall() {
  installing.value = true
  try {
    const result = installMode.value === 'file' && installFile.value
      ? await pluginApi.upload(installFile.value)
      : await pluginApi.install({
          manifestText: manifestText.value.trim(), source: 'manual', origin: 'custom'
        })
    ElMessage.success(`已安装插件「${result.name}」`)
    installOpen.value = false
    await reload()
  } catch (e) {
    ElMessage.error('安装插件失败：' + err(e))
  } finally {
    installing.value = false
  }
}

/* ---------- 详情与离线试跑 ---------- */
const detailOpen = ref(false)
const detail = ref<PluginDetail | null>(null)
const detailProtocols = computed(() => protocols.value.filter((p) =>
  detail.value?.plugin.providerIds.includes(p.value) ||
  detail.value?.plugin.pluginId === p.pluginId))
const trying = ref(false)
const tryResult = ref<PluginTryResult | null>(null)
const tryForm = reactive({
  protocol: '', baseUrl: '', apiKey: '', model: 'my-model', prompt: '一只在茶馆里的狐狸',
  capability: 'TEXT'
})

async function openDetail(item: PluginView) {
  try {
    detail.value = await pluginApi.detail(item.pluginId)
    tryResult.value = null
    const first = detailProtocols.value[0]
    tryForm.protocol = first?.value ?? item.providerIds[0] ?? ''
    tryForm.baseUrl = first?.baseUrl ?? 'http://127.0.0.1:9099/v1'
    tryForm.capability = first?.capability ?? 'TEXT'
    detailOpen.value = true
  } catch (e) {
    ElMessage.error('读取插件详情失败：' + err(e))
  }
}
async function runTry() {
  trying.value = true
  try {
    tryResult.value = await pluginApi.tryProtocol({
      protocol: tryForm.protocol,
      baseUrl: tryForm.baseUrl,
      apiKey: tryForm.apiKey,
      model: tryForm.model,
      prompt: tryForm.prompt,
      capability: tryForm.capability,
      options: {}
    })
  } catch (e) {
    ElMessage.error('试跑失败：' + err(e))
  } finally {
    trying.value = false
  }
}

/* ---------- 设置 ---------- */
const configOpen = ref(false)
const configTarget = ref<PluginView | null>(null)
const configFields = ref<PluginConfigField[]>([])
const configValues = reactive<Record<string, any>>({})
const savingConfig = ref(false)

async function openConfig(item: PluginView) {
  try {
    const data = await pluginApi.detail(item.pluginId)
    configTarget.value = item
    configFields.value = data.configFields
    for (const key of Object.keys(configValues)) delete configValues[key]
    for (const field of data.configFields) {
      configValues[field.name] = data.config?.[field.name] ?? field.defaultValue ?? ''
    }
    configOpen.value = true
  } catch (e) {
    ElMessage.error('读取插件配置失败：' + err(e))
  }
}
async function saveConfig() {
  if (!configTarget.value) return
  savingConfig.value = true
  try {
    await pluginApi.saveConfig(configTarget.value.pluginId, { ...configValues })
    ElMessage.success(`${configTarget.value.name}配置已保存`)
    configOpen.value = false
  } catch (e) {
    ElMessage.error('保存配置失败：' + err(e))
  } finally {
    savingConfig.value = false
  }
}

/* ---------- 接口格式目录 ---------- */
const protocolOpen = ref(false)
const protocolQuery = ref('')
const protocolCap = ref('all')
const catalogTryResult = ref<PluginTryResult | null>(null)
const visibleProtocols = computed(() => protocols.value.filter((p) => {
  if (protocolCap.value !== 'all' && !p.capabilities.includes(protocolCap.value)) return false
  const q = protocolQuery.value.trim().toLowerCase()
  return !q || [p.label, p.value, p.pluginId, p.request].join(' ').toLowerCase().includes(q)
}))

async function tryFromCatalog(row: PluginProtocolView) {
  try {
    catalogTryResult.value = await pluginApi.tryProtocol({
      protocol: row.value,
      baseUrl: row.baseUrl || 'http://127.0.0.1:9099/v1',
      apiKey: 'sk-preview',
      model: 'my-model',
      prompt: '一只在茶馆里的狐狸',
      capability: row.capability,
      options: {}
    })
  } catch (e) {
    ElMessage.error('试跑失败：' + err(e))
  }
}
async function copyPreset(preset: PluginPresetView) {
  const text = `${preset.label} · ${preset.baseUrl} · ${preset.protocol}`
  try {
    await navigator.clipboard.writeText(preset.baseUrl)
    ElMessage.success(`已复制 ${preset.label} 的服务地址：${preset.baseUrl}`)
  } catch {
    ElMessage.info(text)
  }
}
</script>

<style scoped>
.plugin-page {
  padding: 30px 34px 40px;
  overflow-y: auto;
  height: 100%;
}
.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20px;
  margin-bottom: 22px;
}
.page-head h1 {
  font-size: 26px;
  letter-spacing: -0.02em;
  margin-bottom: 7px;
}
.page-head p { font-size: 13px; }
.head-actions { display: flex; gap: 10px; flex-wrap: wrap; }
.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  padding-bottom: 16px;
  border-bottom: 1px solid var(--border);
  margin-bottom: 22px;
}
.group-tabs { display: flex; gap: 6px; flex-wrap: wrap; }
.group-tab {
  height: 34px;
  padding: 0 14px;
  border: 1px solid transparent;
  border-radius: 9px;
  background: transparent;
  color: var(--muted);
  font-size: 13px;
  cursor: pointer;
}
.group-tab span { opacity: 0.7; margin-left: 4px; }
.group-tab:hover { color: var(--text); background: var(--surface-2); }
.group-tab.on {
  background: var(--accent-soft);
  border-color: rgba(139, 92, 246, 0.35);
  color: var(--text);
}
.filters { display: flex; gap: 10px; flex-wrap: wrap; }
.group { margin-bottom: 28px; }
.group-head { margin-bottom: 14px; }
.group-head h2 { font-size: 16px; display: flex; align-items: center; gap: 8px; }
.group-head p { font-size: 12px; margin-top: 5px; }
.count {
  font-size: 11px;
  font-weight: 600;
  color: var(--muted);
  background: var(--surface-2);
  border-radius: 20px;
  padding: 2px 8px;
}
.grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(268px, 1fr));
  gap: 14px;
}
.plugin-card {
  padding: 16px;
  display: flex;
  flex-direction: column;
  gap: 9px;
  min-height: 226px;
  transition: border-color 0.15s ease;
}
.plugin-card:hover { border-color: var(--border-strong); }
.card-top { display: flex; align-items: flex-start; justify-content: space-between; gap: 8px; }
.plug-icon {
  width: 32px;
  height: 32px;
  display: grid;
  place-items: center;
  border-radius: 9px;
  background: var(--accent-soft);
  color: var(--accent);
  flex: none;
}
.badges { display: flex; gap: 5px; flex-wrap: wrap; justify-content: flex-end; }
.badge {
  font-size: 10px;
  line-height: 18px;
  padding: 0 7px;
  border-radius: 5px;
  background: var(--surface-3);
  color: var(--muted);
  white-space: nowrap;
}
.badge.origin.official { color: var(--lime); }
.badge.origin.thirdParty { color: var(--warn); }
.badge.builtin { color: var(--accent); background: var(--accent-soft); }
.badge.status.on { color: var(--ok); }
.badge.status.off { color: var(--danger); }
.card-title { font-size: 15px; line-height: 1.35; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.desc { font-size: 12px; color: var(--muted); line-height: 1.55; min-height: 36px; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.cap-row { display: flex; gap: 5px; flex-wrap: wrap; }
.cap-tag {
  font-size: 10px;
  padding: 2px 7px;
  border-radius: 5px;
  background: var(--surface-3);
  color: var(--muted);
}
.cap-tag.text { color: #a9b6ff; }
.cap-tag.image { color: var(--lime); }
.cap-tag.video { color: #ff9d7a; }
.cap-tag.audio { color: #7dd3fc; }
.meta-row { display: flex; gap: 10px; flex-wrap: wrap; font-size: 11px; color: var(--muted); }
.load-error { font-size: 11px; color: var(--warn); line-height: 1.4; }
.card-foot { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-top: auto; padding-top: 8px; border-top: 1px solid var(--border); }
.card-actions { display: flex; gap: 5px; }
.btn-ghost.sm { height: 27px; padding: 0 9px; font-size: 11px; }
.btn-ghost.danger { color: var(--danger); }
.group-empty { font-size: 12px; padding: 16px 2px; }
.safety { font-size: 11px; line-height: 1.6; margin-top: 8px; }
.install-grid { display: grid; grid-template-columns: 0.85fr 1.15fr; gap: 20px; }
.guide { background: var(--surface-2); border: 1px solid var(--border); border-radius: 12px; padding: 16px; font-size: 12px; line-height: 1.65; color: var(--text); }
.guide h4 { font-size: 13px; margin-bottom: 10px; }
.guide p { margin-bottom: 10px; }
.guide code, .addr-list code, .try-result code { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 11px; color: var(--lime); }
.guide-sample { margin-top: 14px; padding: 10px; border-radius: 8px; background: var(--surface-3); font-size: 11px; color: var(--muted); }
.mode-tabs { display: flex; gap: 6px; margin-bottom: 12px; }
.mode-tabs button { height: 30px; padding: 0 12px; border: 1px solid var(--border); border-radius: 8px; background: transparent; color: var(--muted); font-size: 12px; cursor: pointer; }
.mode-tabs button.on { color: var(--text); border-color: var(--accent); background: var(--accent-soft); }
.dropzone {
  display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 8px;
  height: 168px; padding: 12px; text-align: center; cursor: pointer;
  border: 1px dashed var(--border-strong); border-radius: 12px; background: var(--surface-2);
}
.dropzone.over, .dropzone.picked { border-color: var(--accent); background: var(--accent-soft); }
.dropzone input { display: none; }
.dropzone strong { font-size: 12px; font-weight: 500; }
.dropzone span { font-size: 11px; color: var(--muted); }
.mono-input :deep(textarea) { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 11px; }
.risk { margin-top: 14px; padding: 12px; border-radius: 10px; background: rgba(245, 181, 68, 0.08); border: 1px solid rgba(245, 181, 68, 0.25); font-size: 11px; line-height: 1.6; }
.risk strong { color: var(--warn); font-size: 12px; }
.risk p { margin: 6px 0 10px; color: var(--muted); }
.risk-check { display: flex; align-items: center; gap: 7px; cursor: pointer; }
.detail { display: flex; flex-direction: column; gap: 16px; max-height: 68vh; overflow-y: auto; padding-right: 4px; }
.detail-head { display: flex; justify-content: space-between; gap: 12px; font-size: 12px; }
.detail-actions { display: flex; gap: 6px; }
.detail-block { border: 1px solid var(--border); border-radius: 11px; padding: 14px; font-size: 12px; line-height: 1.6; }
.detail-block strong { display: block; font-size: 13px; margin-bottom: 7px; }
.addr-list { display: flex; flex-wrap: wrap; gap: 6px; margin: 8px 0; }
.addr-list code { display: block; padding: 4px 8px; background: var(--surface-2); border-radius: 6px; color: var(--text); }
.doc-block { border: 1px solid var(--border); border-radius: 11px; padding: 0 14px; font-size: 12px; }
.doc-block summary { cursor: pointer; padding: 11px 0; font-weight: 600; }
.doc { white-space: pre-wrap; word-break: break-word; max-height: 260px; overflow-y: auto; font-family: inherit; font-size: 11px; line-height: 1.6; color: var(--muted); padding-bottom: 12px; margin: 0; }
.mono { font-family: ui-monospace, SFMono-Regular, Menlo, monospace !important; }
.try-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; margin-top: 10px; }
.try-result { margin-top: 12px; padding: 12px; border-radius: 10px; background: var(--surface-2); font-size: 12px; }
.try-cols { display: grid; grid-template-columns: 1fr 2fr; gap: 8px; margin: 8px 0; }
.try-cols pre { white-space: pre-wrap; word-break: break-word; max-height: 180px; overflow-y: auto; font-size: 11px; margin: 0; color: var(--text); }
.config-form { margin-top: 12px; }
.catalog-toolbar { display: flex; align-items: center; gap: 10px; margin-bottom: 12px; font-size: 12px; }
.protocol-list { max-height: 380px; overflow-y: auto; border: 1px solid var(--border); border-radius: 11px; }
.protocol-row { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 10px 12px; border-bottom: 1px solid var(--border); font-size: 12px; }
.protocol-row:last-child { border-bottom: none; }
.p-main { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.p-main code { font-size: 11px; color: var(--lime); }
.p-side { display: flex; align-items: center; gap: 8px; white-space: nowrap; font-size: 11px; }
.catalog-empty { padding: 20px; text-align: center; }
.preset-block { margin-top: 16px; font-size: 12px; }
.preset-block p { margin: 5px 0 10px; }
.preset-row { display: flex; flex-wrap: wrap; gap: 6px; }
.preset-chip { height: 26px; padding: 0 10px; border: 1px solid var(--border); border-radius: 14px; background: var(--surface-2); color: var(--text); font-size: 11px; cursor: pointer; }
.preset-chip:hover { border-color: var(--accent); }
</style>
