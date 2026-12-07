import { assetApi, canvasApi, projectApi } from '@/api'
import type { AssetView, CanvasEdgeDto, CanvasNodeDto, NodeType } from '@/api/types'
import { unzip } from './zip'

/** 画布备份文件的当前格式版本，future-proof：老版本也能按结构兼容导入。 */
export const CANVAS_FILE_VERSION = 1

export interface CanvasFilePayload {
  format: 'soartv-canvas'
  version: number
  /** 原项目名，导入时作为新项目名 */
  projectName: string
  /** 原画布名，导入时作为新画布名 */
  canvasName: string
  exportedAt: string
  viewport?: string | null
  nodes: CanvasNodeDto[]
  edges: CanvasEdgeDto[]
}

function safeFileName(name: string): string {
  return (name || '画布')
    .trim()
    .replace(/[\\/:*?"<>|]/g, '_')
    .slice(0, 80) || '画布'
}

function downloadBlob(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  document.body.appendChild(link)
  link.click()
  link.remove()
  URL.revokeObjectURL(url)
}

/**
 * 导出画布压缩包：服务端把 canvas.json 和它用到的所有素材打成 zip。
 * 素材（图片/视频/音频）随包一起走，换台机器导入后画面不会缺。
 *
 * @param types 只要这些类别（image / video / audio）；不传＝全部
 * @param onProgress 进度回调，用于显示进度条
 */
export async function exportCanvasZip(
  canvasId: number,
  canvasName: string,
  types: string[] = [],
  onProgress?: (done: number, total: number, phase: string) => void
): Promise<void> {
  const { taskId } = await canvasApi.exportStart(canvasId, types)
  // 轮询到打包结束：状态接口很轻，500ms 一次足够，也不会把后端压住
  let last: Awaited<ReturnType<typeof canvasApi.exportProgress>> | null = null
  for (let i = 0; i < 1800; i += 1) {
    last = await canvasApi.exportProgress(taskId)
    onProgress?.(last.done, last.total, last.phase)
    if (last.state === 'DONE') {
      break
    }
    if (last.state === 'FAILED') {
      throw new Error(last.error || '导出失败')
    }
    await new Promise((resolve) => setTimeout(resolve, 500))
  }
  if (!last || last.state !== 'DONE') {
    throw new Error('导出超时，请稍后重试')
  }
  let res
  try {
    res = await canvasApi.exportTaskFile(taskId, (loaded, total) => {
      onProgress?.(loaded, total, '下载中')
    })
  } catch (error) {
    // 下载失败时后端返回的是 JSON 错误体（被当成 blob），要读出来给用户看，
    // 否则只会显示 "Request failed with status code 500" 这种没用的信息
    throw new Error(await readBlobError(error))
  }
  const blob = res.data
  if (!(blob instanceof Blob) || blob.size === 0) {
    throw new Error('导出失败：压缩包为空')
  }
  // 文件名直接用画布（节点）名，不再拼日期：用户按名字找包，日期只会让名字变长
  downloadBlob(blob, `${safeFileName(canvasName)}.soartv.zip`)
}

/** 把 axios 错误里被当成 blob 的 JSON 错误体读成一句话。 */
async function readBlobError(error: unknown): Promise<string> {
  const data = (error as { response?: { data?: unknown } })?.response?.data
  if (data instanceof Blob) {
    try {
      const text = await data.text()
      const parsed = JSON.parse(text) as { message?: string }
      if (parsed?.message) {
        return parsed.message
      }
      if (text.trim()) {
        return text.slice(0, 200)
      }
    } catch {
      // 不是 JSON，走下面的通用错误
    }
  }
  const message = (error as { message?: string })?.message
  return message || '下载导出包失败'
}

/** 读取并校验 SoarTV 自家画布 JSON，返回干净的图数据；格式不对时抛出可直接展示的中文错误。 */
function parseSoarTvCanvas(data: Partial<CanvasFilePayload>): CanvasFilePayload {
  if (data.format !== 'soartv-canvas' || !Array.isArray(data.nodes) || !Array.isArray(data.edges)) {
    throw new Error('不是 SoarTV 画布文件（缺少 format / nodes / edges）')
  }
  // 只保留结构完整的节点：必须有 key 和合法类型，坐标用数字。
  const nodes: CanvasNodeDto[] = data.nodes
    .filter((node): node is CanvasNodeDto =>
      !!node && typeof node.key === 'string' && typeof node.type === 'string' && Number.isFinite(Number(node.x)) && Number.isFinite(Number(node.y))
    )
    .map((node) => ({
      key: node.key,
      type: node.type,
      title: node.title ?? null,
      x: Number(node.x),
      y: Number(node.y),
      width: node.width == null ? null : Number(node.width),
      height: node.height == null ? null : Number(node.height),
      zIndex: Number(node.zIndex) || 0,
      status: node.status || 'IDLE',
      data: node.data && typeof node.data === 'object' ? node.data : null
    }))
  const keys = new Set(nodes.map((node) => node.key))
  // 丢掉端点不存在的悬空边，避免导入后报错。
  const edges: CanvasEdgeDto[] = data.edges
    .filter((edge): edge is CanvasEdgeDto =>
      !!edge && typeof edge.key === 'string' && typeof edge.source === 'string' && typeof edge.target === 'string' &&
      keys.has(edge.source) && keys.has(edge.target)
    )
    .map((edge) => ({
      key: edge.key,
      source: edge.source,
      target: edge.target,
      sourceHandle: edge.sourceHandle ?? null,
      targetHandle: edge.targetHandle ?? null,
      label: edge.label ?? null,
      data: edge.data && typeof edge.data === 'object' ? edge.data : null
    }))
  return {
    format: 'soartv-canvas',
    version: Number(data.version) || CANVAS_FILE_VERSION,
    projectName: typeof data.projectName === 'string' && data.projectName.trim() ? data.projectName : '导入的项目',
    canvasName: typeof data.canvasName === 'string' && data.canvasName.trim() ? data.canvasName : '导入的画布',
    exportedAt: typeof data.exportedAt === 'string' ? data.exportedAt : '',
    viewport: typeof data.viewport === 'string' ? data.viewport : null,
    nodes,
    edges
  }
}

/** 读取单个画布 JSON 文件（仅 SoarTV 自家格式）。 */
export async function parseCanvasFile(file: File): Promise<CanvasFilePayload> {
  let raw: unknown
  try {
    raw = JSON.parse(await file.text())
  } catch {
    throw new Error('文件不是有效的 JSON')
  }
  if (!raw || typeof raw !== 'object') {
    throw new Error('画布文件内容为空或格式错误')
  }
  return parseSoarTvCanvas(raw as Partial<CanvasFilePayload>)
}

/**
 * 把画布文件落成一套全新的项目 + 画布，并写入节点/连线。
 * 返回新画布 id，调用方据此跳转到 /canvas/:id。
 */
async function saveGraphAsProject(graph: CanvasFilePayload) {
  const project = await projectApi.create({ name: graph.projectName })
  const canvas = await projectApi.createCanvas(project.id, graph.canvasName)
  await canvasApi.saveGraph(canvas.id, {
    nodes: graph.nodes,
    edges: graph.edges,
    viewport: graph.viewport ?? undefined
  })
  return {
    canvasId: canvas.id,
    projectId: project.id,
    projectName: graph.projectName,
    canvasName: graph.canvasName
  }
}

export async function importCanvasFile(file: File): Promise<{ canvasId: number; projectName: string; canvasName: string }> {
  const graph = await parseCanvasFile(file)
  return saveGraphAsProject(graph)
}

// =============================================================================
// 画布压缩包：canvas.json + assets/*（后端导出格式）
// 导入时先把 assets 逐张上传拿回本机 URL，再把节点里的 assets/xxx 换掉。
// =============================================================================

export interface CanvasImportResult {
  canvasId: number
  projectId?: number
  projectName: string
  canvasName: string
  /** 压缩包里成功入库的素材数 */
  assetCount?: number
  /** 包内缺失/上传失败的素材数（对应节点会留空） */
  missingAssets?: number
}

export interface CanvasImportProgress {
  done: number
  total: number
  detail: string
}

type UploadedAsset = { url: string; assetId: number | null }

/** 按扩展名猜 MIME，压缩包里没写 mime 时兜底。 */
function mimeOfFile(name: string): string {
  const ext = name.slice(name.lastIndexOf('.') + 1).toLowerCase()
  return (
    {
      png: 'image/png',
      jpg: 'image/jpeg',
      jpeg: 'image/jpeg',
      webp: 'image/webp',
      gif: 'image/gif',
      mp4: 'video/mp4',
      webm: 'video/webm',
      mov: 'video/quicktime',
      mp3: 'audio/mpeg',
      wav: 'audio/wav',
      m4a: 'audio/mp4',
      aac: 'audio/aac'
    } as Record<string, string>
  )[ext] || 'application/octet-stream'
}

export function isCanvasZipFile(file: File): boolean {
  return /\.zip$/i.test(file.name) || file.type === 'application/zip' || file.type === 'application/x-zip-compressed'
}

/** 递归把数据里的 assets/xxx 换成上传后的真实地址；顺带回填 assetId。 */
function rewriteMediaUrls(
  value: unknown,
  assets: Map<string, UploadedAsset>,
  onMissing: () => void
): unknown {
  if (Array.isArray(value)) {
    return value.map((item) => rewriteMediaUrls(item, assets, onMissing))
  }
  if (value && typeof value === 'object') {
    const obj = value as Record<string, unknown>
    let matched: UploadedAsset | undefined
    if (typeof obj.url === 'string') {
      matched = assets.get(obj.url)
      if (matched) {
        obj.url = matched.url
      }
    }
    for (const key of Object.keys(obj)) {
      if (key === 'url') {
        continue
      }
      obj[key] = rewriteMediaUrls(obj[key], assets, onMissing)
    }
    if ('assetId' in obj) {
      if (matched) {
        obj.assetId = matched.assetId
      } else if (obj.url === '') {
        // 素材缺失时不能留着上一台机器的资产 id，否则界面会显示“已入库”
        obj.assetId = null
      }
    }
    return obj
  }
  if (typeof value === 'string') {
    const hit = assets.get(value)
    if (hit) {
      return hit.url
    }
    if (value.startsWith('assets/')) {
      onMissing()
      return ''
    }
  }
  return value
}

/**
 * 导入画布压缩包：解析 canvas.json → 上传 assets → 回填地址 → 建项目/画布。
 */
export async function importCanvasZip(
  file: File,
  onProgress?: (p: CanvasImportProgress) => void
): Promise<CanvasImportResult> {
  const entries = await unzip(await file.arrayBuffer())
  let manifestName = ''
  for (const name of entries.keys()) {
    if (name === 'canvas.json' || name.endsWith('/canvas.json')) {
      manifestName = name
      break
    }
  }
  if (!manifestName) {
    throw new Error('压缩包里找不到 canvas.json（请选择「导出画布」生成的 zip）')
  }
  const root = manifestName.slice(0, manifestName.length - 'canvas.json'.length)

  let raw: unknown
  try {
    raw = JSON.parse(new TextDecoder().decode(entries.get(manifestName)))
  } catch {
    throw new Error('压缩包里的 canvas.json 不是有效的 JSON')
  }
  const graph = parseSoarTvCanvas(raw as Partial<CanvasFilePayload>)

  // 清单里带了每个素材的 mime，上传时按它标类型，避免 .bin 这类无后缀文件被拒。
  const mimeByPath = new Map<string, string>()
  for (const item of ((raw as { assets?: Array<{ path?: string; mime?: string }> }).assets ?? [])) {
    if (item?.path && item.mime) {
      mimeByPath.set(item.path, item.mime)
    }
  }

  const assetEntries = [...entries.keys()].filter((name) => name.startsWith(`${root}assets/`))
  const uploaded = new Map<string, UploadedAsset>()
  let done = 0
  onProgress?.({ done: 0, total: assetEntries.length, detail: '准备上传素材' })
  for (const fullName of assetEntries) {
    const relative = fullName.slice(root.length)
    const fileName = relative.split('/').pop() || 'asset'
    const bytes = entries.get(fullName)
    if (!bytes) {
      continue
    }
    const type = mimeByPath.get(relative) || mimeOfFile(fileName)
    try {
      const buffer = bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength) as ArrayBuffer
      const asset: AssetView = await assetApi.upload(new File([buffer], fileName, { type }))
      uploaded.set(relative, { url: asset.url, assetId: asset.id })
    } catch {
      // 单张素材失败不阻断整个导入，最后统计为缺失
    }
    done += 1
    onProgress?.({ done, total: assetEntries.length, detail: `上传素材 ${done}/${assetEntries.length}` })
  }

  let missing = 0
  graph.nodes = graph.nodes.map((node) => ({
    ...node,
    data: node.data
      ? (rewriteMediaUrls(node.data, uploaded, () => {
          missing += 1
        }) as Record<string, any>)
      : null
  }))

  onProgress?.({ done: assetEntries.length, total: assetEntries.length, detail: '写入画布' })
  const saved = await saveGraphAsProject(graph)
  return { ...saved, assetCount: uploaded.size, missingAssets: missing }
}

/** 统一入口：按后缀分派 zip 压缩包 / 单个 JSON。 */
export async function importCanvasFromFile(
  file: File,
  onProgress?: (p: CanvasImportProgress) => void
): Promise<CanvasImportResult> {
  if (isCanvasZipFile(file)) {
    return importCanvasZip(file, onProgress)
  }
  return importCanvasFile(file)
}

// =============================================================================
// 外部画布适配：infinite-canvas v4 导出包（projects.json + projects 目录下的 files）
// 只做导入。把外部节点/连线/图片映射成 SoarTV 的图结构，再走同一套落库流程。
// =============================================================================

/** infinite-canvas 单个节点（只用得到的字段，其余原样保留在 data 里）。 */
interface ICNamespace {
  id?: string
  key?: string
  type?: string
  title?: string
  position?: { x?: number; y?: number } | [number, number]
  width?: number
  height?: number
  metadata?: Record<string, any>
  data?: Record<string, any>
}

interface ICConnection {
  id?: string
  fromNodeId?: string
  toNodeId?: string
  source?: string
  target?: string
}

interface ICFile {
  storageKey?: string
  path?: string
  mimeType?: string
}

interface ICProjectEntry {
  project?: {
    id?: string
    title?: string
    /** 同一 workspace 下多个画布共享这个 id，用来归到 SoarTV 的同一个项目 */
    workspaceProjectId?: string
    nodes?: ICNamespace[]
    connections?: ICConnection[]
    viewport?: { x?: number; y?: number; k?: number }
  }
  files?: ICFile[]
}

interface ICBundle {
  app?: string
  version?: number
  projects?: ICProjectEntry[]
}

/** 一个外部画布解析后的中间结果：节点/连线 + 需要上传的图片引用。 */
export interface ImportedCanvas {
  name: string
  nodes: CanvasNodeDto[]
  edges: CanvasEdgeDto[]
  /** 该画布用到的图片 hash 列表（去重） */
  imageHashes: string[]
}

export interface ImportedBundle {
  format: 'infinite-canvas'
  /** 按 workspace 归组后的项目：一个项目可含多张画布 */
  projects: Array<{ name: string; canvases: ImportedCanvas[] }>
}

/** 目录里的一张图片：hash 来自文件名 resource%3A<hash>.png。 */
interface BundleImage {
  hash: string
  file: File
  /** 归属的 infinite-canvas 项目 id，用于按画布分组 */
  projectId: string
}

/** 从 /api/resources/<hash>/file 或 resource:<hash> 里抠出资源 hash。 */
function resourceHash(value: unknown): string | null {
  if (typeof value !== 'string' || !value) {
    return null
  }
  const api = /\/api\/resources\/([0-9a-f]+)/i.exec(value)
  if (api) {
    return api[1]
  }
  const sk = /^resource:([0-9a-f]+)/i.exec(value)
  return sk ? sk[1] : null
}

function nodeKey(node: ICNamespace, index: number): string {
  const raw = node.id ?? node.key
  return typeof raw === 'string' && raw ? raw : `ic-node-${index}`
}

function nodePos(node: ICNamespace): { x: number; y: number } {
  const p = node.position
  if (Array.isArray(p)) {
    return { x: Number(p[0]) || 0, y: Number(p[1]) || 0 }
  }
  return { x: Number(p?.x) || 0, y: Number(p?.y) || 0 }
}

/** infinite-canvas 节点类型 → SoarTV 节点类型。目前导出以 image 为主，其余按关键词兜底。 */
function mapNodeType(raw: string | undefined): NodeType {
  const t = String(raw ?? '').toLowerCase()
  if (t.includes('video') || t === 'video') return 'VIDEO'
  if (t.includes('audio') || t === 'audio') return 'AUDIO'
  if (t.includes('text') || t === 'note') return 'TEXT'
  if (t.includes('script') || t.includes('story')) return 'SCRIPT'
  return 'IMAGE'
}

/**
 * 判断单个 JSON 是不是 infinite-canvas 导出包。
 */
export function isInfiniteCanvasBundle(raw: unknown): raw is ICBundle {
  if (!raw || typeof raw !== 'object') return false
  const data = raw as ICBundle
  return (
    (data.app === 'infinite-canvas' || data.app === 'infinite-canvas-studio') &&
    Array.isArray(data.projects) &&
    data.projects.length > 0 &&
    data.projects.every((p) => !!p && typeof p === 'object' && !!p.project && Array.isArray(p.project.nodes))
  )
}

/**
 * 解析 infinite-canvas 导出包：节点、连线、元数据映射成 SoarTV 图结构。
 * 图片此时只登记 hash，URL 在上传阶段回填。
 */
export function parseInfiniteCanvasBundle(raw: unknown): ImportedBundle {
  if (!isInfiniteCanvasBundle(raw)) {
    throw new Error('不是可识别的无限画布导出包（app=infinite-canvas / projects）')
  }
  const bundle = raw
  // 同一个 workspace 下的多个画布归到一个 SoarTV 项目；每个 project 条目是一张画布。
  // infinite-canvas 用 workspaceProjectId 表示归属，缺失时退回到自身 id（即各自独立成项目）。
  const groups = new Map<string, { name: string; entries: ICProjectEntry[] }>()
  for (const entry of bundle.projects ?? []) {
    const project = entry.project ?? {}
    const workspaceId = String(project.workspaceProjectId ?? project.id ?? '导入的项目')
    const group = groups.get(workspaceId) ?? {
      // 项目名取第一张画布的 title（通常是 workspace 名），去掉「画布」等字样后作为项目名。
      name: String(project.title ?? '导入的项目'),
      entries: []
    }
    group.entries.push(entry)
    groups.set(workspaceId, group)
  }

  const projects: Array<{ name: string; canvases: ImportedCanvas[] }> = []
  for (const [, group] of groups) {
    const canvases: ImportedCanvas[] = []
    for (const entry of group.entries) {
      const project = entry.project ?? {}
      const hashSet = new Set<string>()
      const nodes: CanvasNodeDto[] = []
      const nodeList = project.nodes ?? []
      nodeList.forEach((node, index) => {
        const meta = node.metadata ?? node.data ?? {}
        const type = mapNodeType(node.type)
        const pos = nodePos(node)
        const prompt = String(meta.prompt ?? meta.composerContent ?? '')
        const currentHash = resourceHash(meta.content ?? meta.storageKey ?? (meta as any).url)
        const naturalW = Number(meta.naturalWidth) || 0
        const naturalH = Number(meta.naturalHeight) || 0
        const mediaSize = naturalW > 0 && naturalH > 0 ? `${naturalW}x${naturalH}` : null
        const model = typeof meta.model === 'string' ? meta.model : ''

        // imageHistory 里每个版本都登记为待上传图片；当前 content 版本放最后并作为选中项。
        type VersionRef = { hash: string }
        const versions: VersionRef[] = []
        for (const item of (Array.isArray(meta.imageHistory) ? meta.imageHistory : []) as any[]) {
          const h = resourceHash(item?.content ?? item?.storageKey ?? item?.url)
          if (h && !versions.some((v) => v.hash === h)) {
            versions.push({ hash: h })
          }
        }
        if (currentHash && !versions.some((v) => v.hash === currentHash)) {
          versions.push({ hash: currentHash })
        }
        for (const v of versions) {
          hashSet.add(v.hash)
        }

        const data: Record<string, any> = {
          type,
          title: String(node.title ?? ''),
          status: 'DONE',
          prompt,
          negativePrompt: '',
          modelKey: model,
          size: String(meta.size ?? mediaSize ?? '1024x1024'),
          mediaSize: mediaSize ?? undefined,
          duration: '5',
          skillId: null,
          voice: '',
          format: '',
          text: '',
          url: '',
          assetId: null,
          jobId: null,
          progress: 100,
          error: '',
          promptOpen: false,
          quality: String(meta.quality ?? ''),
          count: meta.count ? String(meta.count) : '1',
          referenceMode: 'all',
          references: [],
          // 导入来源标记 + 版本引用，上传阶段据此回填 url/assetId。
          importedFrom: 'infinite-canvas',
          importVersions: versions
        }
        if (versions.length > 0) {
          data.versionIndex = versions.length - 1
        }
        nodes.push({
          key: nodeKey(node, index),
          type,
          title: String(node.title ?? ''),
          x: pos.x,
          y: pos.y,
          width: Number(node.width) || null,
          height: Number(node.height) || null,
          zIndex: 0,
          status: 'DONE',
          data
        })
      })

      const keys = new Set(nodes.map((n) => n.key))
      const edges: CanvasEdgeDto[] = []
      for (const [index, conn] of (project.connections ?? []).entries()) {
        const source = String(conn.fromNodeId ?? conn.source ?? '')
        const target = String(conn.toNodeId ?? conn.target ?? '')
        if (!keys.has(source) || !keys.has(target)) continue
        edges.push({
          key: String(conn.id ?? `ic-edge-${index}`),
          source,
          target,
          sourceHandle: null,
          targetHandle: null,
          label: null,
          data: null
        })
      }

      canvases.push({
        name: String(project.title ?? '导入的画布'),
        nodes,
        edges,
        imageHashes: [...hashSet]
      })
    }
    if (canvases.length > 0) {
      projects.push({ name: group.name || '导入的项目', canvases })
    }
  }
  if (projects.length === 0) {
    throw new Error('导出包里没有可导入的画布')
  }
  return { format: 'infinite-canvas', projects }
}

/** 从目录里挑出 projects.json 的主包（可能带一层导出目录名）。 */
async function findBundleFile(files: File[]): Promise<File | null> {
  const matches = files.filter((f) => f.name === 'projects.json' && !f.webkitRelativePath.includes('/files/'))
  if (matches.length === 0) return null
  // 优先选路径最浅的（真正的导出根），避免嵌套重复包。
  matches.sort((a, b) => a.webkitRelativePath.split('/').length - b.webkitRelativePath.split('/').length)
  return matches[0]
}

/** 建立 hash → 图片 File 的映射；文件名形如 resource%3A<hash>.png。 */
function indexBundleImages(files: File[]): Map<string, BundleImage> {
  const map = new Map<string, BundleImage>()
  for (const file of files) {
    if (!/\.(png|jpe?g|webp|gif|bmp)$/i.test(file.name)) continue
    const hash = resourceHash(decodeURIComponent(file.name))
    if (!hash) continue
    // 从相对路径里取 projects/<id>/files/ 的 id，用于按画布分组（当前不强制分组，仅记录）。
    const m = /projects\/([^/]+)\/files\//.exec(file.webkitRelativePath.replace(/^\/?/, ''))
    map.set(hash, { hash, file, projectId: m?.[1] ?? '' })
  }
  return map
}

export interface BundleImportProgress {
  phase: 'parse' | 'upload' | 'graph' | 'done'
  done: number
  total: number
  detail: string
}

export interface BundleImportResult {
  projectId: number
  canvasId: number
  projectName: string
  canvasName: string
  canvasCount: number
  imageCount: number
  failedImages: number
}

/**
 * 完整导入一个 infinite-canvas 导出目录：解析结构 → 批量上传图片 → 回填 URL → 落库。
 * onProgress 用于把批量上传进度反馈到界面。
 */
export async function importInfiniteCanvasBundle(
  files: File[],
  onProgress?: (p: BundleImportProgress) => void
): Promise<BundleImportResult> {
  const manifest = await findBundleFile(files)
  if (!manifest) {
    throw new Error('目录里找不到 projects.json（请选择 infinite-canvas 导出的整个文件夹）')
  }
  let raw: unknown
  try {
    raw = JSON.parse(await manifest.text())
  } catch {
    throw new Error('projects.json 不是有效的 JSON')
  }
  const bundle = parseInfiniteCanvasBundle(raw)
  const images = indexBundleImages(files)

  // 汇总所有画布用到的 hash，统一上传一次（多个节点/版本可能复用同一张图）。
  const allHashes = new Set<string>()
  for (const project of bundle.projects) {
    for (const canvas of project.canvases) {
      for (const h of canvas.imageHashes) allHashes.add(h)
    }
  }
  const urlByHash = new Map<string, { url: string; assetId: number }>()
  const failedHashes: string[] = []
  let done = 0
  onProgress?.({ phase: 'upload', done: 0, total: allHashes.size, detail: '准备上传图片' })
  for (const hash of allHashes) {
    const image = images.get(hash)
    if (image) {
      try {
        const asset: AssetView = await assetApi.upload(image.file)
        urlByHash.set(hash, { url: asset.url, assetId: asset.id })
      } catch {
        failedHashes.push(hash)
      }
    } else {
      failedHashes.push(hash)
    }
    done += 1
    onProgress?.({ phase: 'upload', done, total: allHashes.size, detail: `上传图片 ${done}/${allHashes.size}` })
  }

  // 按项目落库：一个项目 + 其下每张画布。
  let firstProjectId = 0
  let firstCanvasId = 0
  let firstCanvasName = ''
  let firstProjectName = ''
  let canvasCount = 0
  const totalCanvas = bundle.projects.reduce((sum, p) => sum + p.canvases.length, 0)
  let graphsDone = 0
  for (const project of bundle.projects) {
    const created = await projectApi.create({ name: project.name || '导入的项目' })
    if (!firstProjectId) {
      firstProjectId = created.id
      firstProjectName = project.name
    }
    for (const canvas of project.canvases) {
      // 回填每个节点的当前 url/assetId 与版本列表；找不到图片的版本保留空 url。
      const nodes = canvas.nodes.map((node) => {
        const data = { ...(node.data ?? {}) } as Record<string, any>
        const refs = (data.importVersions ?? []) as Array<{ hash: string }>
        const versions = refs.map((v) => {
          const asset = urlByHash.get(v.hash)
          return { url: asset?.url ?? '', assetId: asset?.assetId ?? null }
        })
        const currentIndex = versions.length > 0 ? versions.length - 1 : 0
        const current = versions[currentIndex]
        data.versions = versions
        data.versionIndex = currentIndex
        data.url = current?.url ?? ''
        data.assetId = current?.assetId ?? null
        delete data.importVersions
        return { ...node, data }
      })
      const createdCanvas = await projectApi.createCanvas(created.id, canvas.name)
      await canvasApi.saveGraph(createdCanvas.id, {
        nodes,
        edges: canvas.edges,
        // 不照搬原平台 k=0.1 的微缩比例，交给 CanvasPage 的 fitView 自动铺开。
        viewport: JSON.stringify({ x: 0, y: 0, zoom: 1 })
      })
      canvasCount += 1
      graphsDone += 1
      onProgress?.({ phase: 'graph', done: graphsDone, total: totalCanvas, detail: `写入画布 ${graphsDone}/${totalCanvas}` })
      if (!firstCanvasId) {
        firstCanvasId = createdCanvas.id
        firstCanvasName = canvas.name
      }
    }
  }
  onProgress?.({ phase: 'done', done: 1, total: 1, detail: '导入完成' })
  return {
    projectId: firstProjectId,
    canvasId: firstCanvasId,
    projectName: firstProjectName || '导入的项目',
    canvasName: firstCanvasName || '导入的画布',
    canvasCount,
    imageCount: urlByHash.size,
    failedImages: failedHashes.length
  }
}
