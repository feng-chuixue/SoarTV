/**
 * 聚创引擎 (TokenGo) 插件资源同步脚本。
 *
 * 数据来源（均为公开只读接口，不需要 API Key）：
 *   https://api.tokengo.love/v1/skills/guide       -> 7 种接口类型
 *   https://api.tokengo.love/v1/logical-models     -> 155 个模型的实时目录
 *   文档站 https://nexhub.token6688.com/zh-CN/api-docs
 *
 * 产出：
 *   backend/src/main/resources/plugins/builtin/tokengo-engine/interfaces.json
 *   backend/src/main/resources/plugins/builtin/tokengo-engine/models.json
 *   backend/src/main/resources/plugins/builtin/tokengo-engine/manifest.json
 *   backend/src/main/resources/plugins/builtin-index.json（追加本插件）
 *
 * 用法：node tools/sync-tokengo-catalog.mjs
 *   可选 --models <file> / --guide <file>：用本地快照代替联网（离线复现）。
 */
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const PLUGIN_ROOT = path.join(ROOT, 'backend/src/main/resources/plugins')
const DIR = path.join(PLUGIN_ROOT, 'builtin/tokengo-engine')
const INDEX = path.join(PLUGIN_ROOT, 'builtin-index.json')

const arg = (name) => {
  const i = process.argv.indexOf(name)
  return i >= 0 ? process.argv[i + 1] : null
}
const readArg = (name) => {
  const file = arg(name)
  return file ? JSON.parse(fs.readFileSync(file, 'utf8')) : null
}
const fetchJson = async (url) => {
  const res = await fetch(url)
  if (!res.ok) throw new Error(`${url} -> HTTP ${res.status}`)
  return res.json()
}

/** 文档站域名即 API 网关；官方文档「3 步接入」里的 api.tokengo.love 是等价别名。 */
const GATEWAY = 'https://nexhub.token6688.com'
const BASE_URL = `${GATEWAY}/v1`
const DOCS_GATEWAY = 'https://api.tokengo.love'
const MODELS_URL = `${GATEWAY}/v1/logical-models`
const GUIDE_URL = `${GATEWAY}/v1/skills/guide`
const modelsSource = readArg('--models') ?? await fetchJson(MODELS_URL)
const guide = readArg('--guide') ?? await fetchJson(GUIDE_URL)

const PROVIDER_NAMES = {
  BYT: '字节跳动', OPE: 'OpenAI / GT', GOO: 'Google / GM', ALI: '阿里 / 通义',
  ANT: 'Anthropic / CL', XAI: 'xAI / GK', MMX: 'MiniMax', KUA: '快手可灵',
  DEE: 'DeepSeek', ZHI: '智谱', BFL: 'Black Forest Labs', MET: 'MU / Meta',
  MOO: 'Moonshot', VID: '生数 Vidu', PIX: 'PixVerse', XIA: '小米',
  TEN: '腾讯', MID: 'Midjourney', BAI: '百度', TIA: '其它'
}

/** 文档里点名的图片模型；视频里的字节全系 / MiniMax H3 / MU Video 单独成组。 */
const FEATURED_IMAGES = new Set([
  'gpt-image-2.6-sunburst', 'gpt-image-2.6-flare',
  'gpt-image-2.5-sunburst', 'gpt-image-2.5-flare',
  'gemini-nano-banana-2.1-image'
])
const FEATURED_VIDEOS = new Set(['seedance-2-5', 'minimax-h3', 'muse-video'])

/** 接口类型 -> 插件 provider：模型目录里的 interfaceType 就是这里的 provider id。 */
const INTERFACE_PROVIDER = {
  chat: 'tokengo-chat',
  responses: 'tokengo-responses',
  messages: 'tokengo-messages',
  media: 'tokengo-media-generate',
  video_flat: 'tokengo-video-flat',
  image_sync: 'tokengo-image-sync',
  image_async: 'tokengo-image-async'
}

function capabilityOf(category) {
  return ({ chat: 'TEXT', image: 'IMAGE', video: 'VIDEO', audio: 'AUDIO' })[category] ?? 'TEXT'
}
function interfaceFor(category) {
  return ({
    chat: 'tokengo-chat',
    image: 'tokengo-image-async',   // 文档明确推荐：图片走真异步，不受 40~50s 超时影响
    video: 'tokengo-video-flat',    // 所有视频模型统一扁平入口
    audio: 'tokengo-media-generate'
  })[category] ?? 'tokengo-chat'
}
function alternatesFor(category) {
  return ({
    chat: ['tokengo-responses', 'tokengo-messages'],
    image: ['tokengo-image-sync', 'tokengo-media-generate'],
    video: ['tokengo-media-generate'],
    audio: []
  })[category] ?? []
}

/* ---------------- 接口类型目录 ---------------- */
/** 文档把部分轮询地址写在描述里而不是 poll 字段，这里按原文补齐。 */
const EXTRA_POLL = {
  image_async: {
    method: 'GET',
    endpoint: `${GATEWAY}/api/v1/model-runtime/tasks/{task_id}`,
    terminal_states: ['completed', 'failed'],
    result_field: 'is_final=true 时产物 URL 在 result_url；status 为 completed / failed。',
    description: 'POST /api/v1/model-runtime/invoke 立即返回 task_id，再轮询本端点。'
  }
}
const cleanPath = (url) => decodeURIComponent(new URL(url).pathname)
  .replace(/\{task_id\}/gi, '{{taskId}}')
const pollOf = (mode) => {
  const poll = mode.poll?.endpoint ? mode.poll : EXTRA_POLL[mode.id]
  if (!poll?.endpoint) return null
  return {
    method: poll.method ?? 'GET',
    endpoint: poll.endpoint.replace(DOCS_GATEWAY, GATEWAY),
    docsEndpoint: poll.endpoint,
    path: cleanPath(poll.endpoint),
    terminalFlag: poll.terminal_flag ?? null,
    terminalStates: poll.terminal ?? poll.terminal_states ?? [],
    resultField: poll.result_field ?? null,
    intervalSec: poll.interval_sec ?? null,
    maxWaitMin: poll.max_wait_min ?? null
  }
}
const interfaces = guide.call_modes.map((mode) => ({
  id: mode.id,
  providerId: INTERFACE_PROVIDER[mode.id],
  name: mode.name,
  format: mode.format,
  method: mode.method,
  endpoint: mode.endpoint.replace(DOCS_GATEWAY, GATEWAY),
  docsEndpoint: mode.endpoint,
  path: cleanPath(mode.endpoint),
  appliesTo: mode.applies_to,
  description: mode.description,
  requestExample: mode.request_example?.body ?? null,
  poll: pollOf(mode)
}))

/* ---------------- 模型目录 ---------------- */
const models = modelsSource.models.map((m) => ({
  id: m.id,
  name: m.display_name_zh || m.display_name || m.id,
  displayName: m.display_name || m.id,
  provider: m.provider,
  providerName: PROVIDER_NAMES[m.provider] ?? m.provider,
  category: m.category,
  capability: capabilityOf(m.category),
  interfaceType: interfaceFor(m.category),
  alternates: alternatesFor(m.category),
  params: Object.keys(m.param_schema ?? {}),
  tags: m.tags ?? [],
  featured: FEATURED_IMAGES.has(m.id) || FEATURED_VIDEOS.has(m.id),
  description: (m.description_zh || m.description || '').replace(/\s+/g, ' ').slice(0, 180)
}))

const counts = models.reduce((acc, m) => {
  acc[m.category] = (acc[m.category] ?? 0) + 1
  return acc
}, {})
const catalog = {
  source: MODELS_URL,
  guide: GUIDE_URL,
  docs: 'https://nexhub.token6688.com/zh-CN/api-docs',
  generatedAt: new Date().toISOString(),
  total: models.length,
  counts,
  models
}

/* ---------------- 插件 manifest ---------------- */
const ref = (p) => ({ $ref: p })
const omit = (p) => ({ $omitEmpty: ref(p) })
const coalesce = (...args) => ({ $coalesce: args })

const asyncResponse = (mediaKey) => ({
  taskId: coalesce(ref('response.task_id'), ref('response.id'), ref('response.data.task_id'), ref('taskId')),
  // 聚创 status 为 pending / processing / completed / failed，运行时会归一成 PENDING / SUCCEEDED / FAILED。
  status: coalesce(ref('response.status'), ref('response.state'), 'pending'),
  message: coalesce(ref('response.error.message'), ref('response.message'), ref('response.fail_reason')),
  [mediaKey]: coalesce(
    ref('response.result_url'), ref('response.output_url'),
    ref('response.result.url'), ref('response.data.0.url'),
    ref('response.result.videos.0.url'), ref('response.result.images.0.url'),
    ref('response.data.output_url'), ref('response.data.url')
  ),
  errorPaths: ['error.code'],
  messagePaths: ['error.message', 'message']
})

const commonParameters = [
  { name: 'model', type: 'string', required: true, mapping: 'model', description: '模型 ID，见 models.json。' },
  { name: 'prompt', type: 'string', required: true, mapping: 'prompt', description: '提示词。' },
  { name: 'aspectRatio', type: 'string', required: false, mapping: 'aspect_ratio / size', description: '画幅比例。' },
  { name: 'resolution', type: 'string', required: false, mapping: 'resolution', description: '分辨率档位。' },
  { name: 'duration', type: 'string', required: false, mapping: 'duration', description: '视频时长（秒）。' },
  { name: 'quality', type: 'string', required: false, mapping: 'quality', description: '质量档位。' },
  { name: 'imageCount', type: 'integer', required: false, mapping: 'n / count', description: '输出数量。' },
  { name: 'images', type: 'media[]', required: false, mapping: 'params.images', description: '参考图公网链接。' }
]
const scopes = ['admin.system-channel', 'user.custom-channel', 'canvas', 'creation', 'agent']
const baseProvider = (id, label, capabilities) => ({
  id, label, capabilities, scopes,
  baseUrl: BASE_URL,
  requiresPublicMediaUrls: true,
  auth: { type: 'bearer', field: 'apiKey' },
  parameters: commonParameters
})

const providers = [
  {
    ...baseProvider('tokengo-chat', '聚创 · 语言模型 Chat Completions', ['text']),
    legacyAliases: ['tokengo-openai-chat'],
    create: {
      method: 'POST', path: '/v1/chat/completions', contentType: 'application/json',
      body: {
        model: ref('request.model'),
        messages: ref('request.messages'),
        stream: { $literal: false }
      }
    },
    response: {
      status: { $literal: 'succeeded' },
      text: coalesce(ref('response.choices.0.message.content'), ref('response.choices.0.delta.content')),
      errorPaths: ['error.code'], messagePaths: ['error.message']
    }
  },
  {
    ...baseProvider('tokengo-responses', '聚创 · GT Responses 原生入口', ['text']),
    create: {
      method: 'POST', path: '/v1/responses', contentType: 'application/json',
      body: { model: ref('request.model'), input: ref('request.prompt'), stream: { $literal: false } }
    },
    response: {
      status: { $literal: 'succeeded' },
      text: coalesce(ref('response.output_text'), ref('response.output.0.content.0.text')),
      errorPaths: ['error.code'], messagePaths: ['error.message']
    }
  },
  {
    ...baseProvider('tokengo-messages', '聚创 · CL Messages 原生入口', ['text']),
    create: {
      method: 'POST', path: '/v1/messages', contentType: 'application/json',
      body: {
        model: ref('request.model'), max_tokens: { $literal: 1024 },
        messages: ref('request.messages'), stream: { $literal: false }
      }
    },
    response: {
      status: { $literal: 'succeeded' },
      text: coalesce(ref('response.content.0.text'), ref('response.choices.0.message.content')),
      errorPaths: ['error.code'], messagePaths: ['error.message']
    }
  },
  {
    ...baseProvider('tokengo-media-generate', '聚创 · 媒体统一入口（图片/视频异步）', ['image', 'video', 'audio']),
    presets: [{ id: 'tokengo', label: '聚创引擎 (TokenGo)', baseUrl: BASE_URL }],
    create: {
      method: 'POST', path: '/v1/media/generate', contentType: 'application/json',
      body: {
        model: ref('request.model'),
        prompt: ref('request.prompt'),
        params: {
          aspect_ratio: omit('request.aspectRatio'),
          resolution: omit('request.resolution'),
          duration: omit('request.duration'),
          quality: omit('request.quality'),
          count: omit('request.imageCount'),
          images: omit('request.images')
        }
      }
    },
    poll: { method: 'GET', path: '/v1/tasks/{{taskId}}' },
    response: asyncResponse('videos')
  },
  {
    ...baseProvider('tokengo-video-flat', '聚创 · 视频扁平入口（所有视频模型）', ['video']),
    create: {
      method: 'POST', path: '/v1/videos/generations', contentType: 'application/json',
      body: {
        model: ref('request.model'),
        prompt: ref('request.prompt'),
        mode: { $literal: 'text-to-video' },
        aspect_ratio: omit('request.aspectRatio'),
        resolution: omit('request.resolution'),
        duration: omit('request.duration'),
        quality: omit('request.quality'),
        images: omit('request.images')
      }
    },
    poll: { method: 'GET', path: '/v1/tasks/{{taskId}}' },
    response: asyncResponse('videos')
  },
  {
    ...baseProvider('tokengo-image-sync', '聚创 · 图片同步入口（GT Images 兼容）', ['image']),
    create: {
      method: 'POST', path: '/v1/images/generations', contentType: 'application/json',
      body: {
        model: ref('request.model'), prompt: ref('request.prompt'),
        n: { $omitEmpty: coalesce(ref('request.imageCount'), { $literal: 1 }) },
        size: omit('request.aspectRatio'), quality: omit('request.quality')
      }
    },
    response: {
      status: { $literal: 'succeeded' },
      images: {
        $map: {
          from: ref('response.data'), as: 'item',
          in: {
            url: omit('item.url'),
            dataUrl: {
              $if: {
                condition: ref('item.b64_json'),
                then: { $concat: ['data:image/png;base64,', ref('item.b64_json')] },
                else: { $literal: null }
              }
            }
          }
        }
      },
      errorPaths: ['error.code'], messagePaths: ['error.message']
    }
  },
  {
    ...baseProvider('tokengo-image-async', '聚创 · 图片真异步入口（推荐）', ['image']),
    create: {
      method: 'POST', path: '/api/v1/model-runtime/invoke', contentType: 'application/json',
      body: {
        modality: { $literal: 'image' },
        model_id: ref('request.model'),
        operation: { $literal: 'generate' },
        params: {
          prompt: ref('request.prompt'),
          mode: { $literal: 'text-to-image' },
          aspect_ratio: omit('request.aspectRatio'),
          resolution: omit('request.resolution'),
          quality: omit('request.quality'),
          count: omit('request.imageCount'),
          images: omit('request.images')
        }
      }
    },
    poll: { method: 'GET', path: '/api/v1/model-runtime/tasks/{{taskId}}' },
    response: asyncResponse('images')
  }
]

/* ---------------- 插件说明文档（由模型目录自动生成） ---------------- */
const md = (rows) => rows.join('\n')
const table = (head, rows) => md([`| ${head.join(' | ')} |`, `|${head.map(() => ' --- |').join('')}`, ...rows])
const featureFlag = (m) => m.featured ? ' ★' : ''
const imageRows = models.filter((m) => m.category === 'image')
  .map((m) => `| ${m.name}${featureFlag(m)} | \`${m.id}\` | ${m.providerName} | \`${m.interfaceType}\` | ${m.params.slice(0, 6).join(', ') || '—'} |`)
const bytedanceRows = models.filter((m) => m.category === 'video' && m.provider === 'BYT')
  .map((m) => `| ${m.name}${featureFlag(m)} | \`${m.id}\` | \`${m.interfaceType}\` | ${m.params.slice(0, 6).join(', ') || '—'} |`)
const otherVideoRows = models.filter((m) => m.category === 'video' && m.provider !== 'BYT')
  .map((m) => `| ${m.name}${featureFlag(m)} | \`${m.id}\` | ${m.providerName} | \`${m.interfaceType}\` |`)

const documentation = md([
  '# 聚创引擎 Agent (TokenGo) 接口插件',
  '',
  `来源：[API 文档](https://nexhub.token6688.com/zh-CN/api-docs) · [模型与价格](https://nexhub.token6688.com/zh-CN/api-docs/models/) · 网关 \`${GATEWAY}\`（官方文档里的等价域名 \`${DOCS_GATEWAY}\`）· 指南版本 ${guide.version}。`,
  '本插件按官方文档整理，仅声明请求格式，不含密钥与代码；与服务商不存在隶属或授权关系。',
  '',
  '## 鉴权与地址',
  '',
  `- Base URL：\`${BASE_URL}\`（文档站域名就是 API 网关，与 \`${DOCS_GATEWAY}/v1\` 指向同一服务，任选其一）。`,
  `- 协议路径自带 /v1 或 /api/v1 前缀；地址已带 /v1 时运行时自动去重，\`/api/v1/...\` 这类路径会回到域名根拼接。`,
  `- 鉴权：\`Authorization: Bearer sk-xxx\`，在「管理密钥」页创建。`,
  `- 模型目录：公开只读 \`GET /v1/logical-models\`，快照见 \`models.json\`（${models.length} 个模型）。`,
  '',
  '## 接口类型（' + interfaces.length + ' 种）',
  '',
  table(['文档 ID', '接口格式 / Provider', '方法', '路径', '适用范围', '任务生命周期'],
    interfaces.map((i) => `| ${i.id} | \`${i.providerId}\` (${i.format}) | ${i.method} | \`${i.path}\` | ${i.appliesTo.replace(/\|/g, '\\|').slice(0, 90)} | ${i.poll ? `异步 → \`${i.poll.path}\`` : '同步'} |`)),
  '',
  '> 图片官方推荐 `image_async`：`/v1/images/generations` 与 `/v1/media/generate` 对图片都是同步、需挂 40~50 秒，经 CDN/网关易被断连；真异步立即返回 task_id 再轮询。',
  '> 视频两种写法等价但请求体形状不可混用：`video_flat` 参数放顶层，`media` 参数放 `params` 信封。',
  '> 终态判断用 `status`（pending / processing / completed / failed），不要只看 HTTP 200；错误体统一 `{"error":{"code","message"}}`。',
  '',
  `## 图片模型（${counts.image ?? 0} 个）`,
  '',
  '★ 为文档对接时点名的 5 个：`GT Image 2.6 Sunb`、`GT Image 2.6 Flare`、`GT Image 2.5 Sunb`、`GT Image 2.5 Flare`、`GM NB 2.1 Image`。',
  '',
  table(['名称', '模型 ID', '厂商', '推荐接口类型', '关键参数'], imageRows),
  '',
  `## 字节跳动视频模型（${bytedanceRows.length} 个）`,
  '',
  'Seedance 2.5 / 2.0 全系列官方直连、特价按次、特价按秒、漫剧 / 九图 / 电商特价，以及自研视频编辑，接口类型统一为 `tokengo-video-flat`。',
  '',
  table(['名称', '模型 ID', '推荐接口类型', '关键参数'], bytedanceRows),
  '',
  `## 其它视频模型（${otherVideoRows.length} 个）`,
  '',
  '★ 为文档对接时点名的 MiniMax H3、MU Video (muse-video)；其余含可灵、VO、GK Imagine、Wan、Vidu、FX、PixVerse 等。',
  '',
  table(['名称', '模型 ID', '厂商', '推荐接口类型'], otherVideoRows),
  '',
  `## 其它能力`,
  '',
  `- 语言模型 ${counts.chat ?? 0} 个、音频模型 ${counts.audio ?? 0} 个，同样收录在 \`models.json\`，接口类型分别为 \`tokengo-chat\` 与 \`tokengo-media-generate\`。`,
  '- 每个模型条目的 `params` 来自目录 `param_schema`；可选值与默认值以服务商实时目录为准。',
  '- 参考素材需公网 URL；本地文件先 `POST /v1/files` 换链接。',
  '',
  '## 参考模型文档',
  '',
  '- https://nexhub.token6688.com/zh-CN/api-docs/models/gpt-image-2.6-sunburst',
  '- https://nexhub.token6688.com/zh-CN/api-docs/models/seedance-2-5',
  '- https://nexhub.token6688.com/zh-CN/api-docs/models/minimax-h3',
  '- https://nexhub.token6688.com/zh-CN/api-docs/models/muse-video'
])

const manifest = {
  apiVersion: 'beeftv.plugin/v2',
  id: 'tokengo-engine',
  name: '聚创引擎 (TokenGo)',
  version: '1.1.0',
  author: 'SoarTV · 依据聚创 API 文档整理',
  description: `聚创引擎 Agent 接口插件：7 种接口类型、${counts.image ?? 0} 个图片模型、${counts.video ?? 0} 个视频模型（含字节跳动全系、MiniMax H3、MU Video），并内置公开模型目录。`,
  documentation,
  permissions: ['generation.run', 'media.read'],
  configuration: {
    fields: [{ name: 'apiKey', type: 'secret', label: 'API Key (sk-)', required: true }]
  },
  contributes: { providers },
  'x-tokengo': {
    vendor: '聚创引擎Agent / TokenGo',
    docs: 'https://nexhub.token6688.com/zh-CN/api-docs',
    baseUrl: BASE_URL,
    alternateBaseUrls: [`${DOCS_GATEWAY}/v1`],
    docsGateway: DOCS_GATEWAY,
    auth: guide.auth,
    guideVersion: guide.version,
    interfaceCatalog: 'interfaces.json',
    modelCatalog: 'models.json',
    modelCounts: counts,
    featuredImageModels: [...FEATURED_IMAGES],
    featuredVideoModels: [...FEATURED_VIDEOS],
    bytedanceVideoModels: models.filter((m) => m.category === 'video' && m.provider === 'BYT').map((m) => m.id),
    interfaceTypes: interfaces.map((i) => ({ id: i.id, providerId: i.providerId, format: i.format, path: i.path }))
  }
}

/* ---------------- 写入 ---------------- */
fs.mkdirSync(DIR, { recursive: true })
const write = (file, value) => fs.writeFileSync(path.join(DIR, file), JSON.stringify(value, null, 2) + '\n')
write('interfaces.json', interfaces)
write('models.json', catalog)
write('manifest.json', manifest)

const index = JSON.parse(fs.readFileSync(INDEX, 'utf8'))
const entry = {
  dir: 'tokengo-engine',
  id: 'tokengo-engine',
  name: manifest.name,
  version: manifest.version,
  author: manifest.author,
  description: manifest.description,
  apiVersion: manifest.apiVersion,
  providers: providers.map((p) => ({
    id: p.id, label: p.label, capabilities: p.capabilities,
    presets: (p.presets ?? []).length,
    create: `${p.create.method} ${p.create.path}`,
    authType: p.auth.type, baseUrl: p.baseUrl
  })),
  capabilities: [...new Set(providers.flatMap((p) => p.capabilities.map((c) => c.toUpperCase())))],
  presets: providers.reduce((s, p) => s + (p.presets?.length ?? 0), 0),
  hasDocumentation: true,
  permissions: manifest.permissions,
  configFields: manifest.configuration.fields.length
}
const at = index.findIndex((row) => row.id === entry.id)
if (at >= 0) index[at] = entry
else index.push(entry)
index.sort((a, b) => a.id.localeCompare(b.id))
fs.writeFileSync(INDEX, JSON.stringify(index, null, 2) + '\n')

console.log('聚创插件已同步')
console.log('  接口类型:', interfaces.length, interfaces.map((i) => i.id).join(', '))
console.log('  模型:', models.length, JSON.stringify(counts))
console.log('  点名图片模型:', [...FEATURED_IMAGES].length, '字节视频模型:', bytedanceRows.length)
console.log('  索引条目:', index.length, '文档字符:', documentation.length)
