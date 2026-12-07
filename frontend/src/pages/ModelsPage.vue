<template>
  <div class="page" :class="{ embedded: props.embedded }">
    <header v-if="!props.embedded" class="page-head">
      <div>
        <h1>模型配置</h1>
        <p class="muted">按渠道配置 Base URL 与 API Key，密钥加密存库，不会回显明文。</p>
      </div>
      <button class="btn-primary" @click="openChannel()">
        <el-icon><Plus /></el-icon> 添加渠道
      </button>
    </header>
    <div v-else class="inline-head">
      <p class="muted">按渠道配置 Base URL 与 API Key，密钥 AES 加密存库，接口只回掩码。</p>
      <button class="btn-primary" @click="openChannel()">
        <el-icon><Plus /></el-icon> 添加渠道
      </button>
    </div>

    <div v-loading="loading" class="channels">
      <article v-for="channel in channels" :key="channel.id" class="channel surface">
        <header class="channel-head">
          <div class="identity">
            <strong>{{ channel.name }}</strong>
            <span class="proto">{{ channel.protocol }}</span>
            <span v-if="channel.isDefault" class="default">默认</span>
            <span v-if="!channel.enabled" class="disabled">已停用</span>
          </div>
          <div class="ops">
            <button class="btn-ghost" :disabled="testing === channel.id" @click="probe(channel)">
              {{ testing === channel.id ? '测试中…' : '测试连接' }}
            </button>
            <button class="btn-ghost" @click="openChannel(channel)">编辑</button>
            <button class="icon-btn" @click="removeChannel(channel)">
              <el-icon><Delete /></el-icon>
            </button>
          </div>
        </header>

        <p class="base-url">{{ channel.baseUrl }}</p>
        <p v-if="probeResults[channel.id]" class="probe" :class="probeResults[channel.id].ok ? 'ok' : 'fail'">
          <el-icon :size="13"><component :is="probeResults[channel.id].ok ? CircleCheck : WarningFilled" /></el-icon>
          {{ probeResults[channel.id].text }}
        </p>
        <p class="key">
          API Key：
          <code v-if="channel.hasApiKey">{{ channel.keyPreview }}</code>
          <em v-else>未配置（本地无鉴权服务可留空）</em>
        </p>

        <div class="models">
          <div v-for="model in channel.models.filter((item) => item.enabled !== false)" :key="model.id" class="model">
            <span class="cap" :class="model.capability.toLowerCase()">{{ model.capability }}</span>
            <span class="model-key">{{ model.modelKey }}</span>
            <span v-if="model.isDefault" class="model-default">默认</span>
            <button class="model-del" @click="removeModel(model)">
              <el-icon><Close /></el-icon>
            </button>
          </div>
          <p v-if="channel.models.filter((item) => item.enabled !== false).length === 0" class="no-model">
            还没有选中模型。点「编辑」进入第二步勾选，或手动添加。
          </p>
        </div>

        <div class="channel-foot">
          <button class="btn-ghost" @click="openModel(channel)">
            <el-icon><Plus /></el-icon> 手动添加模型
          </button>
        </div>
      </article>

      <div v-if="!loading && channels.length === 0" class="empty-state surface span-all">
        <el-icon :size="32"><Cpu /></el-icon>
        <p>还没有模型渠道。填入任意 OpenAI 兼容服务的 Base URL 即可开始。</p>
        <p class="tip">例如：https://api.openai.com/v1 · https://api.deepseek.com/v1 · http://127.0.0.1:11434/v1</p>
        <button class="btn-primary" @click="openChannel()">添加渠道</button>
      </div>
    </div>

    <!-- BeefTV 式两步向导：连接服务 → 选择模型（含高级模型能力设置） -->
    <el-dialog
      v-model="channelVisible"
      :title="editingChannel ? `管理 ${editingChannel.name}` : '连接你的模型服务'"
      width="min(1240px, 94vw)"
      class="wz-dialog"
      :close-on-click-modal="false"
    >
      <ol class="wz-steps" aria-label="接入步骤">
        <li :class="{ on: step === 0, done: step > 0 }"><span>{{ step > 0 ? '✓' : '1' }}</span>连接服务</li>
        <li :class="{ on: step === 1 }"><span>2</span>选择模型</li>
      </ol>

      <div v-if="step === 0" class="wz-body service-step">
        <div class="svc-layout">
          <aside class="svc-vendors">
            <div class="svc-vendor-scroll">
              <div v-for="group in vendorGroups" :key="group.key" class="svc-group">
                <p class="svc-group-title">{{ group.label }}</p>
                <button
                  v-for="item in group.items"
                  :key="item.id"
                  type="button"
                  class="svc-vendor"
                  :class="{ on: selectedVendor === item.id }"
                  :title="item.baseUrl || item.description"
                  @click="applyVendor(item)"
                >
                  <span class="svc-vendor-icon" :style="{ background: item.color }">{{ item.badge }}</span>
                  <span class="svc-vendor-label">{{ item.label }}</span>
                  <el-icon v-if="selectedVendor === item.id" class="svc-check" :size="13"><Select /></el-icon>
                </button>
              </div>
            </div>
          </aside>

          <div class="svc-form-wrap">
            <div class="svc-form">
              <header class="svc-head">
                <span class="svc-head-icon" :style="{ background: currentVendor.color }">{{ currentVendor.badge }}</span>
                <div>
                  <h3>{{ currentVendor.label }}</h3>
                  <p class="muted">{{ currentVendor.description }}</p>
                </div>
              </header>

              <el-form label-position="top" class="wz-form">
                <el-form-item label="连接名称">
                  <el-input
                    v-model="channelForm.name"
                    placeholder="例如：我的创作账号"
                    maxlength="128"
                    @input="nameTouched = true"
                  />
                  <p class="proto-hint">默认与所选服务商同名，可以直接改成你自己的叫法。</p>
                </el-form-item>

                <el-form-item label="API Key">
                  <el-input
                    v-model="channelForm.apiKey"
                    type="password"
                    show-password
                    :placeholder="editingChannel ? '留空表示不修改，或粘贴新的 API Key' : '粘贴你的 API Key'"
                  >
                    <template #prefix><el-icon :size="14"><Key /></el-icon></template>
                  </el-input>
                </el-form-item>

                <el-form-item label="服务地址">
                  <el-input v-model="channelForm.baseUrl" :placeholder="baseUrlPlaceholder" />
                  <p class="proto-hint">
                    随左侧服务商自动带入，也可以手动修改。版本前缀按「目录接口格式」补齐（OpenAI 兼容补 /v1，Gemini 原生补 /v1beta）；若服务不带版本前缀，可在地址末尾加 #（例如 http://127.0.0.1#）
                  </p>
                </el-form-item>

                <el-form-item label="目录接口格式">
                  <el-select v-model="channelForm.protocol" style="width: 100%">
                    <el-option
                      v-if="!CATALOG_FORMATS.some((item) => item.value === channelForm.protocol)"
                      :label="`${channelForm.protocol}（原渠道协议）`"
                      :value="channelForm.protocol"
                    />
                    <el-option
                      v-for="item in CATALOG_FORMATS"
                      :key="item.value"
                      :label="item.label"
                      :value="item.value"
                    >
                      <div class="plug-opt">
                        <strong>{{ item.label }}</strong>
                        <span class="plug-opt-meta">{{ item.hint }}</span>
                      </div>
                    </el-option>
                  </el-select>
                  <p class="proto-hint">{{ protocolHint }}</p>
                </el-form-item>

                <el-form-item label="接口协议" required>
                  <el-select v-model="advForm.pluginId" style="width: 100%" placeholder="必选">
                    <el-option
                      v-for="item in INTERFACE_AGREEMENTS"
                      :key="item.value"
                      :label="item.label"
                      :value="item.value"
                    >
                      <div class="plug-opt">
                        <strong>{{ item.label }}</strong>
                        <span class="plug-opt-meta">{{ item.hint }}</span>
                      </div>
                    </el-option>
                  </el-select>
                  <p class="proto-hint">{{ interfaceAgreementHint }}</p>
                </el-form-item>

                <div v-if="selectedChannelPlugin" class="plug-detail">
                  <div class="plug-detail-head">
                    <strong>{{ selectedChannelPlugin.name }}</strong>
                    <em v-if="selectedChannelPlugin.builtin">内置 · 不可删除</em>
                    <span v-if="selectedChannelPlugin.baseUrl">{{ selectedChannelPlugin.baseUrl }}</span>
                  </div>
                  <p>{{ selectedChannelPlugin.description || '该插件没有附加说明。' }}</p>
                  <ul v-if="channelProtocolScope.length">
                    <li v-for="p in channelProtocolScope" :key="p.value">
                      <code>{{ p.value }}</code>
                      <span>{{ p.label }}</span>
                      <em>{{ p.request }}</em>
                    </li>
                  </ul>
                </div>

                <div class="switch-row">
                  <el-switch v-model="channelForm.enabled" /> <span>启用</span>
                  <el-switch v-model="channelForm.isDefault" style="margin-left: 18px" /> <span>设为默认</span>
                </div>
                <p class="adv-note">
                  接口格式来自<router-link to="/plugins" class="inline-link">插件中心</router-link>：内置接口与已启用的接口插件都可选。
                  这里定一份渠道级默认，模型层面还能在第二步「配置使用」里单独调整。
                </p>

                <p class="svc-key-note">
                  <el-icon :size="13"><Lock /></el-icon>
                  密钥保存在这台设备上。生成费用由服务商结算。
                </p>
              </el-form>
            </div>
          </div>
        </div>
      </div>

      <div v-else v-loading="catalogLoading" class="wz-body wz-split-body">
        <header class="wz-catalog-head">
          <div>
            <h3>选择你要使用的模型</h3>
            <p>{{ channelForm.name || '我的模型服务' }} · {{ catalogStatus }}</p>
            <p v-if="selectedChannelPlugin" class="wz-plugin-note">
              插件：{{ selectedChannelPlugin.name }} · {{ channelProtocolScope.length }} 个协议，可逐个模型切换
            </p>
          </div>
          <button class="btn-ghost" :disabled="catalogLoading || catalogQuietLoading" @click="readCatalog()">读取模型</button>
        </header>

        <div class="wz-split">
          <section class="wz-pane wz-pane-list">
            <div class="wz-filter">
              <el-input v-model="query" placeholder="搜索模型名称" clearable style="width: 220px" />
              <div class="wz-seg">
                <button v-for="item in CAPS_FILTER" :key="item.value" type="button" :class="{ on: filter === item.value }" @click="filter = item.value">
                  {{ item.label }}
                </button>
              </div>
              <span class="wz-count">已选 {{ selectedIds.length }} 个 · 共 {{ allRows.length }} 个</span>
            </div>

            <div class="wz-catalog">
              <label v-for="row in visibleRows" :key="row.id" class="wz-row">
                <input type="checkbox" :checked="selectedIds.includes(row.id)" @change="toggleModel(row.id, ($event.target as HTMLInputElement).checked)" />
                <span class="wz-name">
                  <strong>{{ row.displayName || row.id }}<em v-if="row.featured" class="wz-star" title="文档对接时点名的模型">★</em></strong>
                  <small v-if="row.displayName && row.displayName !== row.id">原名：{{ row.id }}</small>
                  <small v-if="row.interfaceType" class="wz-iface" :title="row.interfaceType">
                    接口类型：{{ pluginInterfaceLabel(row.interfaceType) }}<span v-if="row.providerName"> · {{ row.providerName }}</span>
                  </small>
                </span>
                <select
                  class="wz-cap"
                  :value="capabilities[row.id] ?? row.capability"
                  @click.stop
                  @change="setModelCapability(row.id, ($event.target as HTMLSelectElement).value)"
                >
                  <option v-for="cap in CAPS" :key="cap.value" :value="cap.value">{{ cap.label }}</option>
                </select>
                <!-- 同一个渠道里每个模型可以走不同端点：文本 chat、图片 images、视频 videos -->
                <select
                  class="wz-ifmt"
                  :value="modelPluginOf(row.id)"
                  :title="`接口格式：${modelPluginOf(row.id) || '跟随渠道默认'}`"
                  @click.stop
                  @change="setModelPlugin(row.id, ($event.target as HTMLSelectElement).value)"
                >
                  <option value="">跟随渠道默认</option>
                  <option v-for="opt in pluginOptionsFor(row.id)" :key="opt.value" :value="opt.value">
                    {{ opt.label }}
                  </option>
                </select>
                <small class="wz-test" :class="{ pass: profileOf(row.id)?.tested }">
                  {{ profileOf(row.id)?.tested ? '测试通过' : '未测试' }}
                </small>
                <button
                  v-if="editingChannel && modelIdOf(row.id)"
                  type="button"
                  class="wz-mini"
                  title="编辑模型：展示名称 / 能力（模型标识是原名，不改）"
                  @click.stop.prevent="openEditModel(row)"
                >
                  <el-icon :size="13"><EditPen /></el-icon>
                </button>
                <button
                  v-if="selectedIds.includes(row.id)"
                  type="button"
                  class="wz-mini"
                  title="配置使用：模型能力、参考素材传输、生成测试"
                  @click.stop.prevent="openProfile(row.id)"
                >
                  <el-icon :size="13"><Setting /></el-icon>
                </button>
                <button v-if="row.manual" type="button" class="wz-mini danger" title="删除手动添加的模型" @click.stop.prevent="removeManual(row.id)">×</button>
              </label>
              <div v-if="visibleRows.length === 0" class="wz-empty">
                {{ query ? '没有找到匹配的模型，换个关键词或在下方手动添加。' : '点「读取模型」拉取目录，或在下方手动输入模型 ID。' }}
              </div>
            </div>

            <div class="wz-manual">
              <el-input v-model="manualName" placeholder="手动输入模型 ID" @keyup.enter="addManual" />
              <el-select v-model="manualCapability" placeholder="选择类型" style="width: 120px">
                <el-option v-for="cap in CAPS" :key="cap.value" :label="cap.label" :value="cap.value" />
              </el-select>
              <button class="btn-ghost" :disabled="!manualName.trim()" @click="addManual">添加</button>
            </div>
          </section>
        </div>
      </div>

      <template #footer>
        <div class="wz-foot">
          <span v-if="step === 1">保存后，可在创作页选择这些模型</span>
          <div v-else class="foot-left">
            <button type="button" class="foot-link" @click="channelVisible = false">取消</button>
            <button v-if="editingChannel" type="button" class="foot-link" :disabled="saving" @click="saveChannel">只保存连接信息</button>
          </div>
          <div>
            <button v-if="step === 1" class="btn-ghost" @click="step = 0">← 连接信息</button>
            <button v-if="step === 1" class="btn-ghost" @click="channelVisible = false">取消</button>
            <template v-if="step === 0">
              <button class="btn-ghost" @click="manualAddModels">手动添加模型</button>
              <button class="btn-primary" :disabled="catalogLoading" @click="readModelsAndNext">读取模型</button>
            </template>
            <button v-else class="btn-primary" :disabled="saving || selectedIds.length === 0" @click="saveWizard">
              {{ saving ? '保存中…' : '✓ 保存并使用' }}
            </button>
          </div>
        </div>
      </template>
    </el-dialog>

    <!-- 单个模型的「配置使用」：能力、参考素材传输、接口格式、连接测试 -->
    <el-dialog v-model="profileVisible" :title="`编辑模型使用配置 · ${profileModel}`" width="700px" append-to-body>
      <div class="pf-tabs">
        <button type="button" :class="{ on: profileTab === 'base' }" @click="profileTab = 'base'">基本信息</button>
        <button type="button" :class="{ on: profileTab === 'params' }" @click="profileTab = 'params'">能力与参数</button>
      </div>

      <div v-if="currentProfile" class="pf-body">
        <template v-if="profileTab === 'base'">
          <section>
            <h4>模型能力</h4>
            <div class="pf-seg">
              <button v-for="cap in CAPS" :key="cap.value" type="button" :class="{ on: currentProfile.capability === cap.value }" @click="setProfileCapability(cap.value)">
                {{ cap.label }}
              </button>
            </div>
          </section>
          <section>
            <h4>接口格式</h4>
            <p class="pf-hint">服务商文档里写的请求方式。列表来自插件中心，留空则跟随渠道级默认；也可以直接输入自定义接口 ID。</p>
            <el-select
              v-model="currentProfile.plugin"
              filterable
              clearable
              allow-create
              default-first-option
              style="width: 100%"
              placeholder="跟随渠道级默认"
              @change="(value: any) => setProfileProtocol(String(value || ''))"
            >
              <el-option label="跟随渠道级默认" value="" />
              <el-option
                v-for="item in profileProtocols"
                :key="item.value"
                :label="`${item.label} · ${item.request}`"
                :value="item.value"
              />
            </el-select>
            <p class="pf-hint mono">请求地址：{{ fullRequestUrl(currentProfile) }}</p>
            <p class="pf-hint">{{ interfaceLabel(currentProfile) }}</p>
          </section>
        </template>

        <template v-else>
          <section>
            <h4>模型能力</h4>
            <div class="pf-seg">
              <button v-for="cap in CAPS" :key="cap.value" type="button" :class="{ on: currentProfile.capability === cap.value }" @click="setProfileCapability(cap.value)">
                {{ cap.label }}
              </button>
            </div>
          </section>
          <section>
            <h4>参考素材传输</h4>
            <p class="pf-hint">默认按接口格式处理。第三方接口要求不同，可分别调整图片、视频和音频的传输方式。</p>
            <label v-for="kind in MEDIA_KINDS" :key="kind.key" class="pf-row">
              <span>{{ kind.label }}</span>
              <el-select v-model="currentProfile.transport[kind.key]" style="flex: 1">
                <el-option v-for="opt in TRANSPORTS" :key="opt.value" :label="opt.label" :value="opt.value" />
              </el-select>
            </label>
            <p class="pf-hint">直接传素材使用当前协议的文件或 Base64 格式，需服务商支持。需要链接时，自动使用已启用的对象存储；未配置时可手动填写。</p>
          </section>
          <section>
            <h4>接口格式</h4>
            <p class="pf-hint mono">{{ interfaceLabel(currentProfile) }}</p>
          </section>
        </template>
      </div>

      <template #footer>
        <div class="wz-foot">
          <span>{{ editingChannel ? '更改会保存到当前工作区' : '保存渠道后即可生成测试' }}</span>
          <div>
            <button class="btn-ghost" :disabled="testingModel" @click="testModel">{{ testingModel ? '测试中…' : '生成测试' }}</button>
            <button class="btn-primary" @click="profileVisible = false">完成</button>
          </div>
        </div>
      </template>
    </el-dialog>

    <el-dialog v-model="modelVisible" :title="editingModelId ? '编辑模型' : '添加模型'" width="420px" append-to-body>
      <el-form label-position="top">
        <el-form-item label="能力">
          <el-select v-model="modelForm.capability" style="width: 100%">
            <el-option label="文本 TEXT" value="TEXT" />
            <el-option label="图片 IMAGE" value="IMAGE" />
            <el-option label="视频 VIDEO" value="VIDEO" />
            <el-option label="音频 AUDIO" value="AUDIO" />
          </el-select>
        </el-form-item>
        <el-form-item label="模型标识（请求时传给渠道的 model 字段，原名不可改）">
          <el-input v-model="modelForm.modelKey" placeholder="gpt-4o-mini / dall-e-3" maxlength="160" :disabled="!!editingModelId" />
        </el-form-item>
        <el-form-item label="展示名称（可选）">
          <el-input v-model="modelForm.displayName" maxlength="160" />
        </el-form-item>
      </el-form>
      <template #footer>
        <button class="btn-ghost" @click="modelVisible = false">取消</button>
        <button class="btn-primary" @click="saveModel">{{ editingModelId ? '保存' : '添加' }}</button>
      </template>
    </el-dialog>

  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown, CircleCheck, Close, Cpu, Delete, EditPen, Key, Lock, Plus, Select, Setting, WarningFilled } from '@element-plus/icons-vue'
import { modelApi, pluginApi, settingApi } from '@/api'
import { apiErrorMessage } from '@/api/http'
import type { ChannelView, ModelView, PluginInterfaceItem, PluginProtocolView, PluginPresetView, PluginView } from '@/api/types'

const props = withDefaults(defineProps<{ embedded?: boolean }>(), { embedded: false })

const channels = ref<ChannelView[]>([])
const loading = ref(true)
const testing = ref<number | null>(null)
const probeResults = reactive<Record<number, { ok: boolean; text: string }>>({})

const channelVisible = ref(false)
const editingChannel = ref<ChannelView | null>(null)
const saving = ref(false)
const channelForm = reactive({
  name: '',
  protocol: 'OPENAI',
  baseUrl: '',
  apiKey: '',
  enabled: true,
  isDefault: false
})

const advanced = ref(false)
const advForm = reactive({ apiFormat: 'openai', plugin: '', protocol: '', pluginId: '' })
const pluginConfig = ref<Record<string, { apiFormat?: string; plugin?: string }>>({})
const protocolOptions = ref<PluginProtocolView[]>([])
/** 插件中心里的接口插件：第一步选一个，第二步就只列它的协议。 */
const channelPlugins = ref<PluginView[]>([])
const channelPluginGroups = computed(() => {
  const usable = channelPlugins.value.filter((item) => item.enabled && item.group !== 'app')
  const official = usable.filter((item) => item.builtin || item.group === 'builtin')
  const third = usable.filter((item) => !(item.builtin || item.group === 'builtin'))
  const shape = (items: PluginView[]) => items
    .map((item) => {
      const protocols = protocolOptions.value.filter((p) => p.pluginId === item.pluginId)
      const baseUrl = protocols.find((p) => p.baseUrl)?.baseUrl || ''
      return {
        pluginId: item.pluginId,
        name: item.name,
        builtin: item.builtin || item.group === 'builtin',
        description: item.description || '',
        baseUrl,
        protocolCount: protocols.length || item.providerIds?.length || 0,
        capabilities: item.capabilities ?? [],
        label: `${item.name}${protocols.length ? ` · ${protocols.length} 个协议` : ''}`
      }
    })
    .sort((a, b) => a.name.localeCompare(b.name, 'zh'))
  return [
    { name: '内置接口（不可删除）', items: shape(official) },
    { name: '已安装插件', items: shape(third) }
  ].filter((group) => group.items.length > 0)
})

/** DMC 没装插件时才走后端内置实现（OpenAI 兼容）；BeefTV 已有内置插件 beeftv，按插件走。 */
const EMBEDDED_AGREEMENTS = new Set(['ll2-dmc'])
/**
 * 内置实现能走的 OpenAI 兼容协议：只列 openai 插件贡献的 5 个 provider
 * （chat-completion / openai-response / openai-image / newapi / openai-audio），
 * 聚创 / AWS / Ollama 等别家端点不混进下拉。
 */
const EMBEDDED_PROTOCOL_PLUGINS = new Set(['openai'])

/** 当前选中插件的完整说明：渠道地址、介绍、协议清单。 */
const selectedChannelPlugin = computed(() => {
  const pluginId = advForm.pluginId
  if (!pluginId || EMBEDDED_AGREEMENTS.has(pluginId)) {
    return null
  }
  return channelPluginGroups.value.flatMap((group) => group.items)
    .find((item) => item.pluginId === pluginId) ?? null
})
/**
 * 这个渠道能选的接口格式：
 * - 插件渠道（聚创 / 已安装接口插件）只列该插件自己的协议；
 * - 内置接口（BeefTV / DMC）列 OpenAI 兼容系。
 * 不再回落到全量协议，避免 DMC 的模型下拉里出现聚创、AWS Bedrock、Ollama 这些别家端点。
 */
const channelProtocolScope = computed(() => {
  const pluginId = advForm.pluginId?.trim() ?? ''
  if (!pluginId) return []
  if (EMBEDDED_AGREEMENTS.has(pluginId)) {
    return protocolOptions.value.filter((item) => EMBEDDED_PROTOCOL_PLUGINS.has(item.pluginId))
  }
  return protocolOptions.value.filter((item) => item.pluginId === pluginId)
})

const interfaceAgreementHint = computed(() => {
  const hit = INTERFACE_AGREEMENTS.value.find((item) => item.value === advForm.pluginId)
  return hit ? hit.hint : '必须选择一个接口协议'
})
const vendorPresets = ref<PluginPresetView[]>([])
/** 插件自带的接口类型目录，用于在模型行里显示可读的接口名称。 */
const pluginInterfaces = ref<PluginInterfaceItem[]>([])
function pluginInterfaceLabel(id?: string) {
  if (!id) return ''
  const hit = pluginInterfaces.value.find((item) => item.providerId === id)
  return hit ? hit.name.replace(/^聚创 · /, '') : id
}
const selectedVendor = ref('third-party')
/** 连接名称随服务商自动带入，但用户手动改过之后就不再被切换服务商覆盖。 */
const nameTouched = ref(false)
const autoName = ref('')

interface VendorItem {
  id: string
  label: string
  badge: string
  color: string
  description: string
  name?: string
  baseUrl?: string
  protocol?: string
  apiFormat?: string
  /** 该服务商默认绑定的接口插件；留空时按 baseUrl 推断。 */
  pluginId?: string
  external?: boolean
}

/** 左栏的合作伙伴与直连项，跟 BeefTV 的「连接你的模型服务」一致。 */
/** 地址取自 BeefTV 官方网关；接口格式来自内置 beeftv 插件（文本 Chat Completions + 统一媒体接口）。 */
const PARTNER_VENDORS: VendorItem[] = [
  { id: 'beeftv', label: 'BeefTV', name: 'BeefTV 官方算力', badge: 'B', color: '#e8452f', external: true,
    baseUrl: 'https://beeftv.app/v1', protocol: 'OPENAI', apiFormat: 'beeftv-chat',
    description: 'BeefTV 官方算力：文本走 Chat Completions，图片/视频/音频走统一媒体接口（视频支持首尾帧与多图参考）。填入 API Key 后点「读取模型」即可列出可用模型。' },
  { id: 'tokengo', label: '聚创引擎', name: '聚创引擎 (TokenGo)', badge: '聚', color: '#e0603a', external: true,
    baseUrl: 'https://nexhub.token6688.com/v1', protocol: 'OPENAI', apiFormat: 'tokengo-media-generate',
    description: '聚创引擎 Agent 合作伙伴，网关就是文档站域名（等价域名 api.tokengo.love/v1）。插件内置 7 种接口类型与 155 个模型目录（图片 31 / 视频 42，含字节跳动 Seedance 全系、MiniMax H3、MU Video），点「读取模型」即可列出全部模型与各自的接口类型。' },
  { id: 'll2-dmc', label: 'LL2 (DMC)', name: 'LL2 (DMC)', badge: 'D', color: '#d9483b', external: true,
    baseUrl: 'https://api.ll2.cn', protocol: 'OPENAI', apiFormat: 'dmc-chat',
    description: 'LL2 合作伙伴渠道，预置文本与视频模型。地址与接口格式已自动带入，可自行修改。' },
]

/**
 * 通用与直连：官方直连与任意 OpenAI 兼容服务，地址与协议按各家默认带入，仍可手改。
 * OpenAI / 方舟 / DeepSeek 都走 openai 插件的 Chat Completions，Gemini 走原生 generateContent。
 */
const DIRECT_VENDORS: VendorItem[] = [
  { id: 'third-party', label: '第三方模型服务', badge: '转', color: '#5a6270',
    baseUrl: '', protocol: 'OPENAI', apiFormat: 'chat-completion', pluginId: 'openai',
    description: '任意 OpenAI 兼容接口（中转站、本地 LiteLLM / vLLM / Ollama）。填服务地址与 API Key 后点「读取模型」，模型能力可逐条调整。' },
  { id: 'openai', label: 'OpenAI', name: 'OpenAI', badge: 'O', color: '#10a37f',
    baseUrl: 'https://api.openai.com/v1', protocol: 'OPENAI', apiFormat: 'chat-completion', pluginId: 'openai',
    description: 'OpenAI 官方接口：Chat Completions / Responses / Images / Audio；视频走 /v1/videos，官方 Sora 已停用，仅第三方中转可用。' },
  { id: 'gemini', label: 'Google Gemini', name: 'Google Gemini', badge: 'G', color: '#4285f4',
    baseUrl: 'https://generativelanguage.googleapis.com', protocol: 'GEMINI',
    apiFormat: 'gemini-generate-content', pluginId: 'google-gemini-generate-content',
    description: 'Gemini 原生接口：模型目录走 /v1beta/models、鉴权用 x-goog-api-key；图片与 Veo 视频在第二步按能力选接口格式。' },
  { id: 'ark', label: '火山方舟', name: '火山方舟', badge: '火', color: '#3370ff',
    baseUrl: 'https://ark.cn-beijing.volces.com/api/v3', protocol: 'OPENAI', apiFormat: 'chat-completion', pluginId: 'openai',
    description: '火山方舟：文本走 OpenAI 兼容 /chat/completions；Seedream 图片、Seedance 视频在第二步按能力选对应接口格式。' },
  { id: 'deepseek', label: 'DeepSeek', name: 'DeepSeek', badge: '深', color: '#4d6bfe',
    baseUrl: 'https://api.deepseek.com', protocol: 'OPENAI', apiFormat: 'chat-completion', pluginId: 'openai',
    description: 'DeepSeek 官方接口：OpenAI 兼容 /chat/completions，填 API Key 后点「读取模型」列出可用模型。' }
]

/**
 * 内置实现兜底：BeefTV 恒有，聚创走自己的插件。
 * DMC 只在没装 dmc-channel 插件时出现——装了插件就由插件提供，避免下拉里出现两个 DMC。
 */
const BUILTIN_AGREEMENTS = computed(() => {
  const list = [
    { value: 'beeftv', label: 'BeefTV 官方网关', hint: '插件协议：文本走 Chat Completions，图片/视频/音频走统一媒体接口' },
    { value: 'openai', label: 'OpenAI', hint: 'OpenAI 官方协议：Chat Completions / Responses / Images / Videos / Audio' },
    { value: 'google-gemini-generate-content', label: 'Google Gemini', hint: 'Gemini 原生协议：generateContent，图片与 Veo 按模型能力细分' },
    { value: 'tokengo-engine', label: '聚创引擎', hint: '插件协议：7 种接口，按模型在第二步细分' }
  ]
  const hasDmcPlugin = channelPlugins.value.some((item) => item.pluginId === 'dmc-channel' && item.enabled)
  if (!hasDmcPlugin) {
    list.push({
      value: 'll2-dmc',
      label: 'DMC',
      hint: '内置接口：LL2 渠道，OpenAI 兼容（装上 DMC 插件后由插件提供）'
    })
  }
  return list
})

/** 接口协议 = 两个内置 + 聚创 + 插件中心里已安装并启用的插件（装了就必须能选到）。 */
const INTERFACE_AGREEMENTS = computed(() => {
  const installed = channelPlugins.value
    .filter((item) => item.enabled
      && (item.group === 'interface'
        // 内置插件也提供接口协议：带服务商预设的内置插件（如 IOOAI）此前被过滤掉，
        // 导致模型渠道的「接口协议」里根本选不到它
        || (item.group === 'builtin' && (item.presetCount ?? 0) > 0)))
    .map((item) => ({
      value: item.pluginId,
      label: item.name,
      hint: `${item.group === 'builtin' ? '内置接口' : '已安装插件'} · ${(item.capabilities ?? []).join('/') || '多模态'}`
    }))
  const existing = new Set(BUILTIN_AGREEMENTS.value.map((item) => item.value))
  return [...BUILTIN_AGREEMENTS.value, ...installed.filter((item) => !existing.has(item.value))]
})

const PRESET_COLORS = ['#3f6ff5', '#2f9e7c', '#a35ad8', '#d98324', '#4f7ad8', '#c05a8a']
/** 已在左栏单列的服务商，不再重复出现在「更多服务商」里。 */
const SKIP_PRESETS = new Set(['gemini', 'tokengo', 'beeftv'])
const TOKENGO_PLUGIN = 'tokengo-engine'
/** 选中聚创合作伙伴，或地址指向其网关时，「读取模型」走插件自带的公开模型目录。 */
const isTokengoChannel = computed(() => selectedVendor.value === 'tokengo'
  || /tokengo\.love|token6688\.com/i.test(channelForm.baseUrl))
/** IOOAI 也走插件目录：模型与价格实时从源站拉（源站上下线/调价不用等发版）。 */
const isIooaiChannel = computed(() => advForm.pluginId === 'iooai')
/** 自带模型目录的插件（IOOAI / MAGI）：读取模型直接走插件目录，不打上游 /v1/models。 */
const PLUGIN_CATALOG_PLUGINS = new Set(['iooai', 'magi'])
const isPluginCatalogChannel = computed(() => PLUGIN_CATALOG_PLUGINS.has(advForm.pluginId))

/** 服务商：直接提供模型的平台（当前 MAGI 官网）。单独一组，不和合作伙伴混在一起。 */
const SERVICE_VENDORS: VendorItem[] = [
  { id: 'magi', label: 'MAGI 官网', name: 'MAGI 官网', badge: 'M', color: '#5b5bd6', external: true,
    baseUrl: 'https://api.sandai.cn', protocol: 'OPENAI', pluginId: 'magi',
    description: 'MAGI（SandAI）官网接口：magi-2 视频生成，1080p、0.5 元/秒、4–30 秒，支持参考图片/视频/音频。填入 API Key 后点「读取模型」即可列出模型。' },
]

const vendorGroups = computed(() => [
  { key: 'service', label: '服务商', items: SERVICE_VENDORS },
  { key: 'partner', label: '合作伙伴', items: PARTNER_VENDORS },
  { key: 'direct', label: '通用与直连', items: DIRECT_VENDORS }
])
const allVendors = computed(() => vendorGroups.value.flatMap((group) => group.items))
const currentVendor = computed(() =>
  allVendors.value.find((item) => item.id === selectedVendor.value) ?? SERVICE_VENDORS[0])

function applyVendor(item: VendorItem) {
  selectedVendor.value = item.id
  // 连接名称与所选服务商保持一致，默认是自动带入值，输入框仍可自由修改。
  const nextName = item.id === 'third-party' ? '' : (item.name ?? item.label)
  if (!nameTouched.value || !channelForm.name.trim() || channelForm.name === autoName.value) {
    channelForm.name = nextName
    autoName.value = nextName
    nameTouched.value = false
  }
  // 跟 BeefTV choosePreset 一样：换服务商就重建连接信息，地址/协议/接口协议一起切。
  channelForm.baseUrl = item.baseUrl ?? ''
  advForm.pluginId = item.pluginId ?? inferAgreement(channelForm.baseUrl)
  // 上一家的模型目录作废，否则点「读取模型」前列表里还挂着旧服务商的模型
  catalog.value = []
  catalogRead.value = false
  catalogQuietFailed.value = false
  channelForm.protocol = item.protocol ?? 'OPENAI'
  if (item.apiFormat) {
    advForm.protocol = item.apiFormat
    advForm.plugin = ''
  } else {
    advForm.protocol = ''
  }
  // 预设协议属于别家插件时（例如 DMC 装了插件后预设的是 dmc-chat、内置实现时预的是 chat-completion），
  // 落到当前插件能用的第一条协议；目录还没加载时保持原值，等用户自己选。
  const scope = channelProtocolScope.value
  if (advForm.protocol && scope.length && !scope.some((p) => p.value === advForm.protocol)) {
    advForm.protocol = scope[0]?.value ?? ''
  }
  advanced.value = true
}

const selectedProtocol = computed(() => protocolOptions.value.find((item) => item.value === advForm.protocol))
/** 当前服务商关联的协议置顶，并标成推荐，避免在 76 个接口里自己找。 */
const orderedProtocolOptions = computed(() => {
  const preferred = currentVendor.value.apiFormat
  if (!preferred) return protocolOptions.value.map((item) => ({ ...item, recommended: false }))
  const hit = protocolOptions.value.find((item) => item.value === preferred)
  const rest = protocolOptions.value.filter((item) => item.value !== preferred)
    .map((item) => ({ ...item, recommended: false }))
  return hit ? [{ ...hit, recommended: true }, ...rest] : rest
})
/** 76 个接口按厂商分组，避免在一长串里找；当前服务商的接口单独置顶。 */
const protocolGroups = computed(() => {
  const recommended = orderedProtocolOptions.value.filter((item) => item.recommended)
  const groups = new Map<string, typeof orderedProtocolOptions.value>()
  for (const item of orderedProtocolOptions.value) {
    if (item.recommended) {
      continue
    }
    const key = (item.label.split(/[\s·\-]/)[0] || '其它').trim()
    const list = groups.get(key) ?? []
    list.push(item)
    groups.set(key, list)
  }
  const out = [...groups.entries()]
    .sort((a, b) => a[0].localeCompare(b[0], 'zh-Hans-CN'))
    .map(([name, items]) => ({ name, items }))
  if (recommended.length) {
    out.unshift({ name: '当前服务商推荐', items: recommended })
  }
  return out
})

const selectedProtocolHint = computed(() => {
  const base = selectedProtocol.value
    ? `${selectedProtocol.value.label} · ${selectedProtocol.value.request} · ${selectedProtocol.value.builtin ? '内置接口' : '插件中心安装'}；生成时按这份清单拼装请求。`
    : '默认按渠道协议调用内置实现。选一个接口格式后，请求路径、请求体与响应解析都按插件清单执行。'
  return currentVendor.value.apiFormat
    ? `${base} 已按「${currentVendor.value.label}」自动切换到关联接口格式。`
    : base
})
/** 渠道级最终写入的接口插件：下拉选择优先，其次手填的插件 ID。 */
function channelPluginValue() {
  // 内置实现（目前只剩 DMC 兜底）没有协议插件：渠道级留空，后端按模型能力走 chat / images / videos / audio。
  // 若把渠道级的文本协议存下来，视频模型会跟着请求 /chat/completions。
  if (EMBEDDED_AGREEMENTS.has(advForm.pluginId)) {
    return { apiFormat: 'openai', plugin: '' }
  }
  const plugin = advForm.protocol.trim() || advForm.plugin.trim()
  return { apiFormat: plugin ? 'plugin' : (advForm.apiFormat || 'openai'), plugin }
}
/**
 * 这个模型默认该用哪个接口格式：
 * 1) 插件渠道 → 用该插件里匹配模型能力的协议；
 * 2) 插件目录给该模型声明了 interfaceType → 用它（本身就是合法的 provider id）；
 * 3) 内置实现（DMC 兜底）→ 跟随渠道默认，按能力走 chat / images / videos / audio。
 *    不能把渠道级的文本协议套到视频、图片模型上，否则视频会去请求 /chat/completions。
 */
function defaultPluginFor(id: string) {
  const capability = String(capabilities[id] ?? 'TEXT').toUpperCase()
  const interfaceType = allRows.value.find((item) => item.id === id)?.interfaceType
  if (EMBEDDED_AGREEMENTS.has(advForm.pluginId)) {
    return interfaceType
      ? { apiFormat: 'plugin', plugin: interfaceType }
      : { apiFormat: 'openai', plugin: '' }
  }
  const fromChannelPlugin = channelProtocolScope.value.find((item) =>
    (item.capabilities ?? []).map((value) => String(value).toUpperCase()).includes(capability))
  if (fromChannelPlugin) return { apiFormat: 'plugin', plugin: fromChannelPlugin.value }
  if (interfaceType) return { apiFormat: 'plugin', plugin: interfaceType }
  return channelPluginValue()
}
async function loadProtocols() {
  try {
    const [catalog, presets, plugins] = await Promise.all([
      pluginApi.catalog(),
      pluginApi.presets(),
      pluginApi.list().catch(() => [] as PluginView[])
    ])
    protocolOptions.value = catalog
    vendorPresets.value = presets
    channelPlugins.value = plugins
  } catch {
    // 插件中心暂时不可用时，向导仍能按渠道协议自动执行
  }
  try {
    pluginInterfaces.value = await pluginApi.interfaces(TOKENGO_PLUGIN)
  } catch {
    // 接口类型目录缺失时退回显示 provider id
  }
}
const modelVisible = ref(false)
const modelChannelId = ref<number | null>(null)
const modelForm = reactive({ capability: 'TEXT', modelKey: '', displayName: '' })
/** 非空 = 正在编辑已挂模型（只改展示名称/能力，模型标识不动） */
const editingModelId = ref<number | null>(null)

/** 「目录接口格式」：只决定读模型目录走哪套协议，生成仍按模型级接口格式走插件。 */
const CATALOG_FORMATS = [
  { value: 'OPENAI', label: 'OpenAI 兼容', hint: 'GET /v1/models · Authorization: Bearer' },
  { value: 'GEMINI', label: 'Gemini 原生', hint: 'GET /v1beta/models · x-goog-api-key' }
]

const BASE_URL_HINTS: Record<string, { placeholder: string; hint: string }> = {
  OPENAI: {
    placeholder: 'https://api.openai.com/v1',
    hint: '文本走 /chat/completions，图片走 /images/generations，视频走 /videos，语音走 /audio/speech'
  },
  VOLC: {
    placeholder: 'https://ark.cn-beijing.volces.com/api/v3',
    hint: '火山方舟内容生成任务接口，视频模型例如 doubao-seedance-1-0-pro'
  },
  KLING: {
    placeholder: 'https://api-beijing.klingai.com/v1',
    hint: '可灵文生视频，API Key 直接填入下方；模型例如 kling-v2'
  },
  ANTHROPIC: {
    placeholder: 'https://api.anthropic.com/v1',
    hint: '当前仅文本生成走 OpenAI 兼容路径，接入前请确认网关已做协议转换'
  },
  GEMINI: {
    placeholder: 'https://generativelanguage.googleapis.com',
    hint: 'Gemini 原生：目录读 /v1beta/models，文本走 /v1beta/models/{model}:generateContent（x-goog-api-key 鉴权）'
  },
  CUSTOM: {
    placeholder: 'http://127.0.0.1:11434/v1',
    hint: '任何 OpenAI 兼容网关（one-api、Ollama、vLLM、LM Studio 等）'
  }
}

const protocolHint = computed(() => BASE_URL_HINTS[channelForm.protocol]?.hint ?? '')
/** 地址为空时给通用示例；有预设的服务商会直接把真实地址写进输入框。 */
const baseUrlPlaceholder = computed(() => 'https://api.example.com/v1')

/* ---------- BeefTV 式「连接服务 → 选择模型」向导 ---------- */

const CAPS = [
  { value: 'TEXT', label: '文本' },
  { value: 'IMAGE', label: '图片' },
  { value: 'VIDEO', label: '视频' },
  { value: 'AUDIO', label: '音频' }
]
const CAPS_FILTER = [{ value: 'all', label: '全部' }, ...CAPS]
const MEDIA_KINDS = [
  { key: 'image', label: '图片' },
  { key: 'video', label: '视频' },
  { key: 'audio', label: '音频' }
]
const TRANSPORTS = [
  { value: 'auto', label: '自动，按协议处理' },
  { value: 'inline', label: '直接传素材' },
  { value: 'url', label: '上传到我的对象存储' },
  { value: 'link', label: '手动填写 HTTPS 链接' }
]

interface CatalogRow {
  id: string
  displayName?: string
  capability: string
  /** 插件模型目录带来的推荐接口类型（provider id）。 */
  interfaceType?: string
  providerName?: string
  featured?: boolean
  manual?: boolean
}

interface ModelProfile {
  capability: string
  apiFormat: string
  plugin: string
  transport: Record<string, string>
  tested?: boolean
}

const step = ref<0 | 1>(0)
const catalog = ref<CatalogRow[]>([])
const manualItems = ref<CatalogRow[]>([])
const catalogLoading = ref(false)
/** 编辑渠道时的静默读取：只更新标题栏文案，不用遮罩挡住整个第二步。 */
const catalogQuietLoading = ref(false)
/** 目录请求序号：关掉弹窗又换渠道时，丢弃上一次还没回来的响应。 */
let catalogRequestId = 0
const catalogRead = ref(false)
/** 编辑渠道时静默读取目录是否失败：标题栏据此提示「点读取模型重试」，不再重复弹错。 */
const catalogQuietFailed = ref(false)
const query = ref('')
const filter = ref('all')
const manualName = ref('')
const manualCapability = ref('TEXT')
const selectedIds = ref<string[]>([])
const capabilities = reactive<Record<string, string>>({})
const advancedModels = ref(false)
const profiles = ref<Record<string, ModelProfile>>({})
const globalTransport = ref<Record<string, string>>({ image: 'auto', video: 'auto', audio: 'auto' })
const profileVisible = ref(false)
const profileModel = ref('')
const profileTab = ref<'base' | 'params'>('base')
const testingModel = ref(false)

/**
 * 第二步标题栏的状态：只有真拉到了服务商目录才说「已读取」。
 * 编辑渠道时会先列已挂模型、再静默读一次全量目录，目录里没勾选的模型也跟着显示。
 */
const catalogStatus = computed(() => {
  if ((catalogLoading.value || catalogQuietLoading.value) && !catalogRead.value) return '正在读取模型目录…'
  if (catalogRead.value) {
    return isTokengoChannel.value ? '聚创插件模型目录已读取（含各模型接口类型）' : '目录已读取'
  }
  if (catalogQuietFailed.value) return `已挂 ${selectedIds.value.length} 个模型 · 目录读取失败，点「读取模型」重试`
  return '支持手动添加模型'
})

function profileKey(model: string) {
  // 后端 normalizeBaseUrl 会把末尾斜杠去掉；这里不跟着去，模型级协议就会因为 key 对不上而静默失效
  const base = channelForm.baseUrl.trim().replace(/\/+$/, '')
  return `${base}::${model}`
}

/** 这个模型最终会用的接口格式：模型级档案优先，其次目录推荐的 interfaceType，最后渠道级默认。 */
function modelPluginOf(id: string) {
  return profileOf(id)?.plugin?.trim() || defaultPluginFor(id).plugin || ''
}

/** 行内直接给模型换接口格式：同一个渠道下每个模型可以各走各的协议。 */
function setModelPlugin(id: string, plugin: string) {
  const key = profileKey(id)
  const preset = defaultPluginFor(id)
  if (!profiles.value[key]) {
    profiles.value[key] = {
      capability: capabilities[id] ?? 'TEXT',
      apiFormat: preset.apiFormat,
      plugin: preset.plugin,
      transport: { ...globalTransport.value }
    }
  }
  profiles.value[key].plugin = plugin
  profiles.value[key].apiFormat = plugin ? 'plugin' : (channelPluginValue().apiFormat || 'openai')
}

/**
 * 能力与协议对不上时（视频模型挂着文本协议这类）退回「跟随渠道默认」，
 * 否则生成会拿视频去请求 /chat/completions。
 */
function alignProfileProtocol(id: string) {
  const profile = profiles.value[profileKey(id)]
  const chosen = profile?.plugin?.trim()
  if (!profile || !chosen) return
  const hit = protocolOptions.value.find((item) => item.value === chosen)
  const caps = (hit?.capabilities ?? []).map((item) => String(item).toUpperCase())
  const cap = String(capabilities[id] || profile.capability || 'TEXT').toUpperCase()
  if (caps.length && !caps.includes(cap)) {
    profile.plugin = ''
    profile.apiFormat = 'openai'
  }
}

/** 行内改模型能力：档案跟着改，再按新能力校正协议。 */
function setModelCapability(id: string, value: string) {
  capabilities[id] = value
  const profile = profiles.value[profileKey(id)]
  if (profile) profile.capability = value
  alignProfileProtocol(id)
}

/**
 * 行内的接口格式选项：只在这个渠道的可选协议里挑，再按模型能力过滤。
 * 已选值不在范围内（比如换过渠道插件）也补一项「（当前）」，免得下拉显示空白。
 */
function pluginOptionsFor(id: string) {
  const cap = String(capabilities[id] ?? 'TEXT').toUpperCase()
  const wanted = modelPluginOf(id)
  const rows = channelProtocolScope.value
    .filter((item) => {
      const list = (item.capabilities ?? []).map((value) => String(value).toUpperCase())
      return list.length === 0 || list.includes(cap)
    })
    .map((item) => ({ value: item.value, label: item.label || item.value }))
  if (wanted && !rows.some((row) => row.value === wanted)) {
    const hit = protocolOptions.value.find((item) => item.value === wanted)
    rows.unshift({ value: wanted, label: `${hit?.label || wanted}（当前）` })
  }
  return rows.sort((a, b) => {
    if (a.value === wanted) return -1
    if (b.value === wanted) return 1
    return a.label.localeCompare(b.label, 'zh')
  })
}

function profileOf(model: string): ModelProfile | undefined {
  return profiles.value[profileKey(model)]
}

function interfacePath(profile?: ModelProfile) {
  const chosen = profile?.plugin?.trim()
  if (chosen) {
    const row = protocolOptions.value.find((item) => item.value === chosen)
    return row?.path || `/plugins/${chosen}/generate`
  }
  if (profile?.apiFormat === 'gemini') return '/models/generateContent'
  return profile?.capability === 'IMAGE'
    ? '/images/generations'
    : profile?.capability === 'VIDEO'
      ? '/videos'
      : profile?.capability === 'AUDIO'
        ? '/audio/speech'
        : '/chat/completions'
}

/** 展示完整请求地址：跟后端一致的版本前缀去重，避免出现 /v1/v1/xxx。 */
function fullRequestUrl(profile?: ModelProfile) {
  const raw = (channelForm.baseUrl || 'https://api.example.com/v1').trim()
  const base = raw.replace(/\/+$/, '').replace(/#$/, '')
  const path = interfacePath(profile)
  const prefixes = ['/api/v1', '/v1beta', '/v1', '/v2', '/v3', '/v4']
  const basePrefix = prefixes.find((p) => base.toLowerCase().endsWith(p))
  if (basePrefix) {
    // /api/v1 与 /v1 是不同命名空间，回到域名根拼完整路径。
    if (path.toLowerCase().startsWith('/api/')) {
      try { return new URL(base).origin + path } catch { return base + path }
    }
    const hit = prefixes.find((p) => path.toLowerCase() === p || path.toLowerCase().startsWith(p + '/'))
    if (hit) return base + path.slice(hit.length)
  }
  return base + path
}

function interfaceLabel(profile?: ModelProfile) {
  const chosen = profile?.plugin?.trim()
  if (chosen) {
    const row = protocolOptions.value.find((item) => item.value === chosen)
    return row ? `${row.label} · ${row.value}` : `自定义接口 · ${chosen}`
  }
  if (!profile) return '按渠道协议自动'
  return profile.apiFormat === 'gemini' ? 'Gemini generateContent' : '按渠道协议自动（内置实现）'
}

const currentProfile = computed(() => profiles.value[profileKey(profileModel.value)])

const profileProtocols = computed(() => {
  const cap = currentProfile.value?.capability
  return channelProtocolScope.value.filter((item) => !cap || item.capabilities.includes(cap))
})
function setProfileProtocol(value: string) {
  const profile = currentProfile.value
  if (!profile) return
  profile.plugin = value || ''
  profile.apiFormat = value ? 'plugin' : 'openai'
}

const allRows = computed<CatalogRow[]>(() => {
  const map = new Map<string, CatalogRow>()
  for (const model of editingChannel.value?.models ?? []) {
    map.set(model.modelKey, { id: model.modelKey, displayName: model.displayName, capability: model.capability })
  }
  for (const item of catalog.value) {
    if (!map.has(item.id)) map.set(item.id, { ...item })
  }
  for (const item of manualItems.value) {
    if (!map.has(item.id)) map.set(item.id, item)
  }
  return [...map.values()]
})

const visibleRows = computed(() =>
  allRows.value.filter((row) => {
    if (filter.value !== 'all' && (capabilities[row.id] ?? row.capability) !== filter.value) return false
    return !query.value.trim() || row.id.toLowerCase().includes(query.value.trim().toLowerCase())
  })
)

function toggleModel(id: string, checked: boolean) {
  if (checked && !selectedIds.value.includes(id)) selectedIds.value.push(id)
  if (!checked) selectedIds.value = selectedIds.value.filter((item) => item !== id)
}

function addManual() {
  const id = manualName.value.trim()
  if (!id) return
  if (!allRows.value.some((row) => row.id === id)) {
    manualItems.value.push({ id, capability: manualCapability.value, manual: true })
  }
  capabilities[id] = manualCapability.value
  if (!selectedIds.value.includes(id)) selectedIds.value.push(id)
  manualName.value = ''
}

function removeManual(id: string) {
  manualItems.value = manualItems.value.filter((item) => item.id !== id)
  selectedIds.value = selectedIds.value.filter((item) => item !== id)
}

/**
 * 拉服务商 /models 目录。
 * silent = true 时用于编辑渠道自动补全目录：不弹成功提示，失败只记在标题栏，不打断编辑。
 */
async function readCatalog(silent = false) {
  if (!channelForm.baseUrl.trim()) {
    if (!silent) ElMessage.warning('先填服务地址，再读取模型目录')
    return
  }
  const requestId = ++catalogRequestId
  if (silent) {
    catalogQuietLoading.value = true
  } else {
    catalogLoading.value = true
    // 手动读取先清掉上一次的目录：请求失败时列表是空的，不会让人以为拿到了旧数据
    catalog.value = []
    catalogRead.value = false
  }
  catalogQuietFailed.value = false
  try {
    // 聚创的 /v1/models 需要密钥，但 /v1/logical-models 是公开目录且带能力与接口类型，
    // 快照随「聚创引擎」插件发布；走插件目录可以免密钥列出全部图片 / 视频模型。
    const pluginCatalogId = isPluginCatalogChannel.value
      ? advForm.pluginId
      : (isTokengoChannel.value ? TOKENGO_PLUGIN : '')
    const rows = pluginCatalogId
      ? (await pluginApi.models(pluginCatalogId, undefined, isPluginCatalogChannel.value)).map((item) => ({
          id: item.id,
          displayName: item.name,
          capability: item.capability,
          interfaceType: item.interfaceType,
          providerName: item.providerName,
          featured: item.featured
        }))
      : (await modelApi.catalog({
          baseUrl: channelForm.baseUrl.trim(),
          apiKey: channelForm.apiKey.trim() || undefined,
          protocol: channelForm.protocol,
          // 编辑已有渠道时输入框是空的（接口只回掩码），让后端按 ID 取库里那把密钥
          channelId: editingChannel.value?.id
        })).models
    if (requestId !== catalogRequestId) return
    catalog.value = rows
    catalogRead.value = true
    for (const item of rows) {
      if (!capabilities[item.id]) capabilities[item.id] = item.capability
    }
    if (!silent) {
      const images = rows.filter((item) => item.capability === 'IMAGE').length
      const videos = rows.filter((item) => item.capability === 'VIDEO').length
      ElMessage.success(pluginCatalogId
        ? `${pluginCatalogId === TOKENGO_PLUGIN ? '聚创' : pluginCatalogId.toUpperCase()}插件目录：${rows.length} 个模型（图片 ${images} / 视频 ${videos}）`
        : `读取到 ${rows.length} 个模型`)
    }
  } catch (e) {
    if (requestId !== catalogRequestId) return
    if (silent) catalogQuietFailed.value = true
    else ElMessage.error(apiErrorMessage(e))
  } finally {
    if (requestId === catalogRequestId) {
      catalogLoading.value = false
      catalogQuietLoading.value = false
    }
  }
}

function validateConnection() {
  if (!channelForm.name.trim() || !channelForm.baseUrl.trim()) {
    ElMessage.warning('请填写连接名称与服务地址')
    return false
  }
  return true
}

/** 底部「读取模型」：进入第二步并现场拉服务商 /models 目录，每次点都重新请求，不复用上一次的列表。 */
function readModelsAndNext() {
  if (!validateConnection()) return
  step.value = 1
  void readCatalog()
}

/** 底部「手动添加模型」：直接进入第二步，不自动拉目录。 */
function manualAddModels() {
  if (!validateConnection()) return
  step.value = 1
}

function nextStep() {
  readModelsAndNext()
}

function openProfile(model: string) {
  profileModel.value = model
  for (const id of selectedIds.value) {
    const key = profileKey(id)
    if (!profiles.value[key]) {
      const preset = defaultPluginFor(id)
      profiles.value[key] = {
        capability: capabilities[id] ?? 'TEXT',
        apiFormat: preset.apiFormat,
        plugin: preset.plugin,
        transport: { ...globalTransport.value }
      }
    }
  }
  profileTab.value = 'base'
  profileVisible.value = true
}

function setProfileCapability(value: string) {
  const profile = currentProfile.value
  if (!profile) return
  profile.capability = value
  capabilities[profileModel.value] = value
}

async function testModel() {
  if (!editingChannel.value) {
    ElMessage.info('先「保存并使用」，再对这个模型发起生成测试')
    return
  }
  testingModel.value = true
  try {
    const result = await modelApi.testChannel(editingChannel.value.id)
    const profile = currentProfile.value
    if (profile) profile.tested = result.reachable
    if (result.reachable) ElMessage.success(`连接成功（${result.latencyMs} ms）`)
    else ElMessage.error(`连接失败：${result.message}`)
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    testingModel.value = false
  }
}

async function saveWizard() {
  if (!channelForm.name.trim() || !channelForm.baseUrl.trim()) {
    step.value = 0
    ElMessage.warning('请填写渠道名称与 Base URL')
    return
  }
  if (!advForm.pluginId) {
    step.value = 0
    advanced.value = true
    ElMessage.warning('先选择接口协议')
    return
  }
  saving.value = true
  try {
    const payload = {
      name: channelForm.name.trim(),
      protocol: channelForm.protocol,
      baseUrl: channelForm.baseUrl.trim(),
      apiKey: channelForm.apiKey.trim() || undefined,
      enabled: channelForm.enabled,
      isDefault: channelForm.isDefault
    }
    const channel = editingChannel.value
      ? await modelApi.updateChannel(editingChannel.value.id, payload)
      : await modelApi.createChannel(payload)
    for (const id of selectedIds.value) {
      const prev = editingChannel.value?.models.find((item) => item.modelKey === id)
      const nextCap = String(capabilities[id] ?? prev?.capability ?? 'TEXT').toUpperCase()
      if (!prev) {
        await modelApi.addModel({
          channelId: channel.id,
          modelKey: id,
          capability: nextCap,
          displayName: allRows.value.find((item) => item.id === id)?.displayName || id
        })
        continue
      }
      // 已有模型改了能力（例如 magi-2 从文本改成视频）也要落库：
      // 以前这里只处理新增，改完能力点保存什么都不会发生。
      if (nextCap !== String(prev.capability ?? '').toUpperCase()) {
        await modelApi.updateModel(prev.id, { capability: nextCap })
      }
    }
    // 取消勾选的模型要真的删掉，否则保存后重进又是全选状态
    const keep = new Set(selectedIds.value)
    for (const model of editingChannel.value?.models ?? []) {
      if (!keep.has(model.modelKey)) {
        await modelApi.removeModel(model.id).catch(() => undefined)
      }
    }
    // 没点开「配置使用」的模型也留一份默认能力档案，下次进来能直接改。
    for (const id of selectedIds.value) {
      const key = profileKey(id)
      if (!profiles.value[key]) {
        const preset = defaultPluginFor(id)
        profiles.value[key] = {
          capability: capabilities[id] || 'TEXT',
          apiFormat: preset.apiFormat,
          plugin: preset.plugin,
          transport: { ...globalTransport.value }
        }
      }
      // 按模型能力校正协议：旧档案把文本协议挂到视频 / 图片模型上的一律退回默认（插件渠道同样适用，
      // 否则 BeefTV 视频模型会继续用 chat-completion 请求 /chat/completions）
      alignProfileProtocol(id)
      // 「跟随渠道默认」在聚合网关上是危险的：渠道级只存了一条协议（通常是文本），
      // 视频/图片模型继承过去就会发错路径。能力与渠道默认协议对不上时，给模型写一条显式协议。
      const current = profiles.value[profileKey(id)]
      if (current && !current.plugin && !EMBEDDED_AGREEMENTS.has(advForm.pluginId)) {
        const channelPlugin = channelPluginValue().plugin
        const hit = protocolOptions.value.find((item) => item.value === channelPlugin)
        const caps = (hit?.capabilities ?? []).map((value) => String(value).toUpperCase())
        const cap = String(capabilities[id] || current.capability || 'TEXT').toUpperCase()
        const fallback = defaultPluginFor(id)
        if (caps.length && !caps.includes(cap) && fallback.plugin) {
          current.plugin = fallback.plugin
          current.apiFormat = 'plugin'
        }
      }
    }
    pluginConfig.value[payload.name] = channelPluginValue()
    await settingApi.save('channel-plugins', pluginConfig.value)
    await settingApi.save('model-profiles', profiles.value)
    channelVisible.value = false
    ElMessage.success('已保存，可在创作页选择这些模型')
    reload()
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    saving.value = false
  }
}

onMounted(async () => {
  await reload()
  await loadProtocols()
  await loadPluginConfig()
  try {
    profiles.value = (await settingApi.read<Record<string, ModelProfile>>('model-profiles')) ?? {}
    for (const [key, profile] of Object.entries(profiles.value)) {
      if (!profile.transport) profile.transport = {}
      // 旧档案：BeefTV 记在内置实现里，按模型能力迁到 beeftv 插件的对应协议
      if (profile.plugin === 'beef-tv') {
        const cap = String(profile.capability ?? 'TEXT').toUpperCase()
        profile.plugin = cap === 'IMAGE' ? 'beeftv-image'
          : cap === 'VIDEO' ? 'beeftv-video'
            : cap === 'AUDIO' ? 'beeftv-audio' : 'beeftv-chat'
      }
      // 再校正一次能力与协议不匹配的旧档案（典型：视频模型被记成 chat-completion）。
      // 这里不能走 alignProfileProtocol：它按当前表单地址拼 profileKey， mounted 时表单还是空的。
      if (profile.plugin) {
        const hit = protocolOptions.value.find((item) => item.value === profile.plugin)
        const caps = (hit?.capabilities ?? []).map((value) => String(value).toUpperCase())
        const cap = String(profile.capability ?? 'TEXT').toUpperCase()
        if (caps.length && !caps.includes(cap)) {
          profile.plugin = ''
        }
      }
    }
    const saved = await settingApi.read<Record<string, string>>('reference-transport')
    globalTransport.value = {
      image: saved?.image || 'auto',
      video: saved?.video || 'auto',
      audio: saved?.audio || 'auto'
    }
  } catch {
    // 没配过就用自动
  }
})

/** 渠道地址决定默认接口协议：聚创 → tokengo-engine，LL2 → dmc-channel（没装才退回内置），BeefTV → beeftv 插件。 */
function inferAgreement(baseUrl: string) {
  const url = (baseUrl || '').toLowerCase()
  if (/token6688\.com|tokengo\.love/.test(url)) return 'tokengo-engine'
  if (/ll2\.cn/.test(url)) {
    const hasDmcPlugin = channelPlugins.value.some((item) => item.pluginId === 'dmc-channel' && item.enabled)
    return hasDmcPlugin ? 'dmc-channel' : 'll2-dmc'
  }
  if (/generativelanguage\.googleapis\.com/.test(url)) return 'google-gemini-generate-content'
  // BeefTV 官方网关（含国内直连站 beeftv.cn）走内置 beeftv 插件
  if (/beeftv\.app|beeftv\.cn/.test(url)) return 'beeftv'
  // OpenAI 官方、火山方舟、DeepSeek、OpenRouter 这类都走同一套 Chat Completions 协议
  if (/api\.openai\.com|ark\.cn-beijing\.volces\.com|api\.deepseek\.com|openrouter\.ai/.test(url)) return 'openai'
  return 'beeftv'
}

async function loadPluginConfig() {
  try {
    pluginConfig.value = (await settingApi.read<Record<string, { apiFormat?: string; plugin?: string }>>(
      'channel-plugins'
    )) ?? {}
    // 旧配置把 BeefTV 记在内置实现里（beef-tv），现在改成插件协议；打开设置页时就地迁移
    for (const value of Object.values(pluginConfig.value)) {
      if (value?.plugin === 'beef-tv') value.plugin = 'beeftv-chat'
    }
  } catch {
    // 没配过就用默认
  }
}

async function probe(channel: ChannelView) {
  testing.value = channel.id
  try {
    const result = await modelApi.testChannel(channel.id)
    probeResults[channel.id] = {
      ok: result.reachable,
      text: result.reachable
        ? `${result.message}（${result.latencyMs} ms，${result.modelCount} 个模型）`
        : `连接失败：${result.message}`
    }
  } catch (e) {
    probeResults[channel.id] = { ok: false, text: apiErrorMessage(e) }
  } finally {
    testing.value = null
  }
}

async function reload() {
  loading.value = true
  try {
    channels.value = await modelApi.channels()
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    loading.value = false
  }
}

function openChannel(channel?: ChannelView) {
  step.value = 0
  catalog.value = []
  manualItems.value = []
  catalogRead.value = false
  catalogQuietFailed.value = false
  catalogLoading.value = false
  catalogQuietLoading.value = false
  catalogRequestId += 1
  query.value = ''
  filter.value = 'all'
  advancedModels.value = false
  selectedIds.value = channel?.models.map((item) => item.modelKey) ?? []
  for (const [key] of Object.entries(capabilities)) delete capabilities[key]
  for (const model of channel?.models ?? []) capabilities[model.modelKey] = model.capability
  editingChannel.value = channel ?? null
  channelForm.name = channel?.name ?? ''
  channelForm.protocol = channel?.protocol ?? 'OPENAI'
  channelForm.baseUrl = channel?.baseUrl ?? ''
  channelForm.apiKey = ''
  channelForm.enabled = channel?.enabled ?? true
  channelForm.isDefault = channel?.isDefault ?? false
  const saved = channel ? pluginConfig.value[channel.name] : undefined
  const savedPlugin = saved?.plugin?.trim() ?? ''
  const known = protocolOptions.value.some((item) => item.value === savedPlugin)
  advForm.protocol = known ? savedPlugin : ''
  advForm.plugin = known ? '' : savedPlugin
  advForm.apiFormat = savedPlugin ? 'plugin' : (saved?.apiFormat ?? 'openai')
  // 预设地址可能不带 /v1，而库里存的是带 /v1 的规范地址；按去掉版本前缀后的主机名+路径匹配。
  const baseUrlKey = (url?: string) => (url ?? '').trim().replace(/\/+$/, '')
    .replace(/\/v\d+(?:beta)?$/i, '').toLowerCase()
  const matched = allVendors.value.find((item) => item.baseUrl
    && baseUrlKey(item.baseUrl) === baseUrlKey(channelForm.baseUrl))
  selectedVendor.value = channel ? (matched?.id ?? 'third-party') : 'third-party'
  nameTouched.value = !!channel?.name
  autoName.value = ''
  advanced.value = !!savedPlugin || advForm.apiFormat !== 'openai' || !!matched?.apiFormat
  // 编辑已有渠道：直接进第二步（协议按模型逐个调），并按地址/已存档案推断接口协议
  advForm.pluginId = inferAgreement(channelForm.baseUrl)
  if (channel) {
    const used = new Map<string, number>()
    for (const model of channel.models ?? []) {
      const plugin = profiles.value[profileKey(model.modelKey)]?.plugin?.trim()
      if (!plugin) continue
      const hit = protocolOptions.value.find((item) => item.value === plugin)
      if (hit) used.set(hit.pluginId, (used.get(hit.pluginId) ?? 0) + 1)
    }
    // 内置接口按地址定（DMC / BeefTV）；第三方地址才用模型档案反推插件，
    // 否则 DMC 渠道会被模型里的 OpenAI 协议反向覆盖成「OpenAI Chat Completions」。
    const embeddedByUrl = /ll2\.cn|beeftv\.app/i.test(channelForm.baseUrl)
    if (!embeddedByUrl) {
      advForm.pluginId = [...used.entries()].sort((a, b) => b[1] - a[1])[0]?.[0] ?? advForm.pluginId
    }
    // 已挂的模型要能在第二步列表里看到，否则一进来是空表
    const knownRows = channel.models ?? []
    if (knownRows.length) {
      catalog.value = knownRows.map((model) => ({
        id: model.modelKey,
        displayName: model.displayName || model.modelKey,
        capability: model.capability
      })) as CatalogRow[]
    }
    step.value = 1
  }
  channelVisible.value = true
  // 编辑已有渠道：先列出已挂模型，再静默拉一次服务商全量目录，
  // 目录里没勾选的模型也显示在列表里，可以直接补勾。
  if (channel) void readCatalog(true)
}

async function saveChannel() {
  if (!channelForm.name.trim() || !channelForm.baseUrl.trim()) {
    ElMessage.warning('请填写渠道名称与 Base URL')
    return
  }
  if (!advForm.pluginId) {
    ElMessage.warning('先选择接口协议')
    advanced.value = true
    return
  }
  saving.value = true
  try {
    const payload = {
      name: channelForm.name.trim(),
      protocol: channelForm.protocol,
      baseUrl: channelForm.baseUrl.trim(),
      apiKey: channelForm.apiKey.trim() || undefined,
      enabled: channelForm.enabled,
      isDefault: channelForm.isDefault
    }
    if (editingChannel.value) {
      await modelApi.updateChannel(editingChannel.value.id, payload)
    } else {
      await modelApi.createChannel(payload)
    }
    // 接口格式是渠道级偏好，跟渠道名绑定存一份
    pluginConfig.value[payload.name] = channelPluginValue()
    await settingApi.save('channel-plugins', pluginConfig.value)
    channelVisible.value = false
    ElMessage.success('已保存')
    reload()
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    saving.value = false
  }
}

async function sync(channel: ChannelView) {
  try {
    const result = await modelApi.sync(channel.id)
    ElMessage.success(`拉取到 ${result.total} 个模型，新增 ${result.added} 个`)
    reload()
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

async function removeChannel(channel: ChannelView) {
  try {
    await ElMessageBox.confirm(`删除渠道「${channel.name}」及其下所有模型？`, '确认删除', { type: 'warning' })
  } catch {
    return
  }
  try {
    await modelApi.removeChannel(channel.id)
    ElMessage.success('已删除')
    reload()
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

function openModel(channel: ChannelView) {
  modelChannelId.value = channel.id
  editingModelId.value = null
  modelForm.capability = 'TEXT'
  modelForm.modelKey = ''
  modelForm.displayName = ''
  modelVisible.value = true
}

/** 已挂模型在 channel.models 里的数据库 id（目录行没有，不能编辑）。 */
function modelIdOf(modelKey: string): number | null {
  return editingChannel.value?.models?.find((model) => model.modelKey === modelKey)?.id ?? null
}

function openEditModel(row: CatalogRow) {
  const id = modelIdOf(row.id)
  if (!id) {
    return
  }
  // 编辑走 PATCH /models/{id}，但仍记下渠道 id，供其他逻辑（如能力下拉）使用
  modelChannelId.value = editingChannel.value?.id ?? modelChannelId.value
  editingModelId.value = id
  modelForm.modelKey = row.id
  modelForm.displayName = row.displayName && row.displayName !== row.id ? row.displayName : ''
  modelForm.capability = row.capability
  modelVisible.value = true
}

async function saveModel() {
  // 编辑：模型标识是只读原名，不需要再校验 channelId/modelKey
  if (editingModelId.value) {
    try {
      await modelApi.updateModel(editingModelId.value, {
        displayName: modelForm.displayName.trim() || undefined,
        capability: modelForm.capability
      })
      modelVisible.value = false
      editingModelId.value = null
      ElMessage.success('已保存')
      await reload()
      // 弹窗里的列表读的是 editingChannel.models 快照：不替换成刚拉下来的渠道，
      // 改完名字会一直显示旧值（看起来像没刷新）
      const fresh = channels.value.find((item) => item.id === editingChannel.value?.id)
      if (fresh) {
        editingChannel.value = fresh
      }
    } catch (e) {
      ElMessage.error(apiErrorMessage(e))
    }
    return
  }
  if (!modelChannelId.value || !modelForm.modelKey.trim()) {
    ElMessage.warning('请填写模型标识')
    return
  }
  try {
    await modelApi.addModel({
      channelId: modelChannelId.value,
      modelKey: modelForm.modelKey.trim(),
      displayName: modelForm.displayName.trim() || undefined,
      capability: modelForm.capability
    })
    modelVisible.value = false
    ElMessage.success('已添加')
    reload()
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

async function removeModel(model: ModelView) {
  try {
    await modelApi.removeModel(model.id)
    reload()
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}
</script>

<style scoped>
.page {
  padding: 30px 34px 40px;
}

.page.embedded {
  padding: 0;
}

.inline-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 16px;
}

.inline-head p {
  flex: 1;
  font-size: 12.5px;
}

.probe {
  display: flex;
  align-items: center;
  gap: 5px;
  margin-top: 8px;
  font-size: 11.5px;
}

.probe.ok {
  color: var(--ok);
}

.probe.fail {
  color: var(--danger);
}

.model-default {
  padding: 1px 5px;
  border-radius: 4px;
  background: rgba(214, 255, 63, 0.12);
  color: #cbdf7d;
  font-size: 10px;
}

.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  margin-bottom: 24px;
}

.page-head h1 {
  font-size: 24px;
}

.page-head p {
  margin-top: 6px;
  font-size: 13px;
}

.channels {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(420px, 1fr));
  gap: 18px;
}

.channel {
  display: flex;
  flex-direction: column;
  padding: 16px 18px 14px;
}

.channel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.identity {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.identity strong {
  font-size: 15px;
}

.proto {
  padding: 2px 7px;
  border-radius: 5px;
  background: var(--surface-3);
  color: #a9b0bd;
  font-size: 10.5px;
}

.default {
  padding: 2px 7px;
  border-radius: 5px;
  background: rgba(214, 255, 63, 0.14);
  color: #cfe86b;
  font-size: 10.5px;
}

.disabled {
  padding: 2px 7px;
  border-radius: 5px;
  background: rgba(255, 107, 107, 0.12);
  color: #ff9b9b;
  font-size: 10.5px;
}

.ops {
  display: flex;
  flex: none;
  align-items: center;
  gap: 6px;
  flex-wrap: nowrap;
}

.ops > button {
  flex: 0 0 auto;
  white-space: nowrap;
}

.icon-btn {
  display: grid;
  width: 32px;
  height: 32px;
  place-items: center;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  color: var(--muted);
  cursor: pointer;
}

.icon-btn:hover {
  background: rgba(255, 107, 107, 0.14);
  color: var(--danger);
}

.base-url {
  margin-top: 10px;
  color: #9aa0ad;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12px;
  word-break: break-all;
}

.key {
  margin-top: 4px;
  color: #6d7380;
  font-size: 12px;
}

.key code {
  padding: 1px 5px;
  border-radius: 4px;
  background: var(--surface-3);
  color: #b9bfca;
}

.key em {
  color: #6d7380;
  font-style: normal;
}

.models {
  display: flex;
  flex-wrap: wrap;
  gap: 7px;
  margin-top: 14px;
}

.model {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 6px 4px 4px;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: #101216;
}

.cap {
  padding: 1px 6px;
  border-radius: 4px;
  background: rgba(139, 92, 246, 0.16);
  color: #c3b0ff;
  font-size: 9.5px;
}

.cap.image {
  background: rgba(61, 220, 151, 0.14);
  color: #7fe7ba;
}

.cap.video {
  background: rgba(245, 181, 68, 0.15);
  color: #f3c877;
}

.cap.audio {
  background: rgba(90, 170, 255, 0.15);
  color: #8cc4ff;
}

.model-key {
  color: #b9bfca;
  font-size: 11.5px;
}

.model-del {
  display: grid;
  width: 18px;
  height: 18px;
  place-items: center;
  border: none;
  border-radius: 4px;
  background: transparent;
  color: #6d7380;
  cursor: pointer;
}

.model-del:hover {
  background: rgba(255, 107, 107, 0.16);
  color: var(--danger);
}

.no-model {
  color: #6d7380;
  font-size: 12px;
}

.channel-foot {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid var(--border);
}

.span-all {
  grid-column: 1 / -1;
}

.tip {
  font-size: 12px;
  color: #6d7380;
}

.proto-hint {
  margin-top: 6px;
  color: #6d7380;
  font-size: 11.5px;
  line-height: 1.6;
}

.switch-row {
  display: flex;
  align-items: center;
  gap: 8px;
  color: #b9bfca;
  font-size: 13px;
}

/* 高级配置：默认收起，展开后是接口格式与插件标识 */
.adv-toggle {
  display: flex;
  width: 100%;
  align-items: center;
  gap: 6px;
  margin: 2px 0 6px;
  padding: 7px 2px;
  border: 0;
  border-top: 1px solid var(--border);
  background: transparent;
  color: var(--muted);
  font-size: 12.5px;
  cursor: pointer;
}

.adv-toggle:hover {
  color: var(--text);
}

.adv-chev {
  margin-left: auto;
  transition: transform 0.16s ease;
}

.adv-chev.open {
  transform: rotate(180deg);
}

.adv-body {
  padding: 4px 0 2px;
}

.adv-note {
  color: var(--muted);
  font-size: 11px;
  line-height: 1.6;
}

.inline-link {
  color: var(--accent);
  margin: 0 2px;
}

.vendor-presets {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  padding: 2px 0 10px;
}

.vendor-presets button {
  height: 26px;
  padding: 0 10px;
  border: 1px solid var(--border);
  border-radius: 14px;
  background: var(--surface-2);
  color: var(--text);
  font-size: 11px;
  cursor: pointer;
}

.vendor-presets button:hover {
  border-color: var(--accent);
  background: var(--accent-soft);
}

/* ---------- 连接服务 → 选择模型 ---------- */
.wz-steps {
  display: flex;
  gap: 8px;
  margin: 0 0 14px;
  padding: 0 0 13px;
  border-bottom: 1px solid var(--border);
  list-style: none;
}

.wz-steps li {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 4px 22px 4px 0;
  color: var(--muted);
  font-size: 13px;
}

.wz-steps li span {
  display: grid;
  width: 19px;
  height: 19px;
  place-items: center;
  border-radius: 50%;
  background: var(--surface-3);
  font-size: 11px;
}

.wz-steps li.on {
  color: var(--text);
  font-weight: 600;
}

.wz-steps li.on span,
.wz-steps li.done span {
  background: var(--accent);
  color: #0b0c10;
}

.wz-body {
  min-height: 260px;
  max-height: 60vh;
  overflow: auto;
  padding: 2px 4px;
}

.wz-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0 14px;
}

/* ---------- 第一步：左侧服务商 + 右侧连接表单 ---------- */
.wz-body.service-step {
  max-height: 62vh;
  padding: 0;
  overflow: hidden;
}

.svc-layout {
  display: grid;
  grid-template-columns: 236px minmax(0, 1fr);
  height: 62vh;
  min-height: 410px;
  overflow: hidden;
  border: 1px solid var(--border);
  border-radius: 12px;
  background: var(--surface);
}

.svc-vendors {
  overflow: hidden;
  border-right: 1px solid var(--border);
  background: var(--surface-2);
}

.svc-vendor-scroll {
  height: 100%;
  overflow-y: auto;
  padding: 14px 10px 20px;
}

.svc-group {
  margin-bottom: 14px;
}

.svc-group-title {
  margin: 6px 0 8px;
  padding: 0 10px;
  color: var(--muted);
  font-size: 11px;
}

.svc-vendor {
  display: flex;
  width: 100%;
  height: 40px;
  align-items: center;
  gap: 9px;
  padding: 0 10px;
  border: 0;
  border-radius: 9px;
  background: transparent;
  color: var(--text);
  font-size: 13px;
  text-align: left;
  cursor: pointer;
}

.svc-vendor:hover {
  background: rgba(255, 255, 255, 0.04);
}

.svc-vendor.on {
  background: var(--surface-3);
  font-weight: 600;
}

.svc-vendor-icon,
.svc-head-icon {
  display: grid;
  flex: none;
  place-items: center;
  border-radius: 7px;
  color: #fff;
  font-weight: 700;
}

.svc-vendor-icon {
  width: 22px;
  height: 22px;
  font-size: 12px;
}

.svc-vendor-label {
  flex: 1;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.svc-check {
  color: var(--accent);
}

.svc-form-wrap {
  display: flex;
  overflow-y: auto;
  padding: 26px 30px 22px;
}

.svc-form {
  display: flex;
  width: 100%;
  max-width: 660px;
  flex: 1;
  flex-direction: column;
  margin: 0 auto;
}

.svc-form :deep(.el-form) {
  display: flex;
  flex: 1;
  flex-direction: column;
}

.wz-dialog :deep(.el-dialog__title) {
  font-size: 20px;
  font-weight: 600;
}

.svc-head {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  margin-bottom: 30px;
}

.svc-head-icon {
  width: 30px;
  height: 30px;
  font-size: 16px;
}

.svc-head h3 {
  margin-bottom: 5px;
  font-size: 16px;
}

.svc-head p {
  font-size: 12px;
  line-height: 1.6;
}

.svc-form .el-form-item {
  margin-bottom: 26px;
}

.svc-adv-toggle {
  border-top: 1px solid var(--border);
  margin-top: 4px;
}

.svc-adv-body {
  padding: 6px 0 4px;
}

.svc-adv-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0 14px;
}

.svc-adv-body .switch-row {
  margin: 4px 0 10px;
}

.svc-key-note {
  display: flex;
  align-items: center;
  gap: 7px;
  margin-top: auto;
  padding-top: 22px;
  color: var(--muted);
  font-size: 11.5px;
}

.foot-left {
  display: flex;
  align-items: center;
  gap: 12px;
}

.foot-link {
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--muted);
  font-size: 12px;
  cursor: pointer;
}

.foot-link:hover {
  color: var(--text);
}

.wz-catalog-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}

.wz-catalog-head h3 {
  font-size: 14px;
}

.wz-catalog-head p {
  margin-top: 3px;
  color: var(--muted);
  font-size: 11.5px;
}

.wz-filter {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}

.wz-seg {
  display: inline-flex;
  padding: 2px;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: var(--surface-2);
}

.wz-seg button,
.pf-seg button {
  padding: 5px 12px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--muted);
  font-family: inherit;
  font-size: 11.5px;
  cursor: pointer;
}

.wz-seg button.on,
.pf-seg button.on {
  background: var(--surface-3);
  color: var(--text);
}

.wz-count {
  margin-left: auto;
  color: var(--muted);
  font-size: 11.5px;
}

.wz-catalog {
  max-height: 240px;
  overflow: auto;
  border: 1px solid var(--border);
  border-radius: 9px;
}

.wz-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 11px;
  border-bottom: 1px solid var(--border);
  cursor: pointer;
}

.wz-row:last-child {
  border-bottom: 0;
}

.wz-row:hover {
  background: var(--surface-2);
}

.wz-row input[type='checkbox'] {
  width: 14px;
  height: 14px;
  accent-color: var(--accent);
}

.wz-name {
  display: flex;
  min-width: 0;
  flex: 2 1 0;
  flex-direction: column;
}

.wz-name strong {
  overflow: hidden;
  font-size: 12.5px;
  font-weight: 500;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.wz-name small {
  color: var(--muted);
  font-size: 10.5px;
}

.wz-name small.wz-iface {
  overflow: hidden;
  color: var(--accent);
  font-size: 10px;
  opacity: 0.85;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.wz-star {
  margin-left: 5px;
  color: #e0a13a;
  font-size: 11px;
  font-style: normal;
}

.wz-cap {
  flex: 1 1 0;
  min-width: 66px;
  height: 26px;
  padding: 0 6px;
  border: 1px solid var(--border);
  border-radius: 6px;
  background: var(--surface-2);
  color: var(--text);
  font-family: inherit;
  font-size: 11px;
}

.wz-split-body {
  display: flex;
  flex-direction: column;
}

/* 模型列表占满整行：能力、接口格式、配置使用都在行内，不再另开右侧栏重复一遍 */
.wz-split {
  display: flex;
  min-height: 0;
  flex-direction: column;
}

.wz-pane-list {
  display: flex;
  min-width: 0;
  flex-direction: column;
}

.wz-plugin-note {
  margin-top: 2px;
  color: var(--accent);
  font-size: 10.5px;
}

.plug-opt {
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.plug-opt strong {
  font-size: 12.5px;
  font-weight: 500;
}

.plug-opt-meta {
  color: var(--muted);
  font-size: 10.5px;
}

.plug-opt-meta em {
  margin-left: 6px;
  padding: 0 5px;
  border-radius: 4px;
  background: rgba(167, 139, 250, 0.16);
  color: var(--accent);
  font-style: normal;
  font-size: 9.5px;
}

.plug-detail {
  margin: 8px 0 4px;
  padding: 10px 12px;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: var(--surface-2);
}

.plug-detail-head {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
}

.plug-detail-head em {
  padding: 1px 6px;
  border-radius: 4px;
  background: rgba(167, 139, 250, 0.16);
  color: var(--accent);
  font-style: normal;
  font-size: 10px;
}

.plug-detail-head span {
  margin-left: auto;
  color: var(--muted);
  font-size: 10.5px;
}

.plug-detail p {
  margin: 6px 0 8px;
  color: var(--muted);
  font-size: 11px;
  line-height: 1.55;
}

.plug-detail ul {
  display: flex;
  max-height: 168px;
  flex-direction: column;
  gap: 3px;
  margin: 0;
  padding: 0;
  overflow: auto;
  list-style: none;
}

.plug-detail li {
  display: flex;
  align-items: baseline;
  gap: 8px;
  font-size: 10.5px;
  color: var(--muted);
}

.plug-detail li code {
  color: var(--accent);
}

.plug-detail li em {
  margin-left: auto;
  font-style: normal;
  opacity: 0.75;
}

.wz-ifmt {
  flex: 1 1 0;
  min-width: 0;
  height: 26px;
  padding: 0 4px;
  overflow: hidden;
  border: 1px solid var(--border);
  border-radius: 6px;
  background: var(--surface-2);
  color: var(--text);
  font-family: inherit;
  font-size: 10.5px;
  text-overflow: ellipsis;
}

.wz-test {
  width: 58px;
  color: var(--muted);
  font-size: 10.5px;
  text-align: right;
}

.wz-test.pass {
  color: var(--ok);
}

.wz-mini {
  width: 20px;
  height: 20px;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--muted);
  cursor: pointer;
}

.wz-mini.danger:hover {
  background: rgba(255, 107, 107, 0.16);
  color: var(--danger);
}

.wz-empty {
  padding: 26px 12px;
  color: var(--muted);
  font-size: 12px;
  text-align: center;
}

.wz-manual {
  display: flex;
  gap: 8px;
  margin-top: 12px;
}

.wz-manual .el-input {
  flex: 1;
}

.wz-foot {
  display: flex;
  width: 100%;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.wz-foot > span {
  color: var(--muted);
  font-size: 11.5px;
}

.wz-foot > div {
  display: flex;
  gap: 8px;
}

.pf-tabs {
  display: flex;
  gap: 18px;
  margin-bottom: 14px;
  border-bottom: 1px solid var(--border);
}

.pf-tabs button {
  padding: 0 0 9px;
  border: 0;
  border-bottom: 2px solid transparent;
  background: transparent;
  color: var(--muted);
  font-family: inherit;
  font-size: 12.5px;
  cursor: pointer;
}

.pf-tabs button.on {
  border-bottom-color: var(--accent);
  color: var(--text);
}

.pf-body section {
  margin-bottom: 18px;
}

.pf-body h4 {
  margin-bottom: 8px;
  font-size: 12.5px;
}

.pf-hint {
  margin: 6px 0;
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.7;
}

.pf-hint.mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 11px;
  word-break: break-all;
}

.pf-seg {
  display: flex;
  gap: 4px;
  padding: 3px;
  border: 1px solid var(--border);
  border-radius: 9px;
  background: var(--surface-2);
}

.pf-seg button {
  flex: 1;
}

.pf-row {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 8px;
  font-size: 12px;
}

.pf-row > span {
  width: 48px;
  flex: none;
}
</style>
