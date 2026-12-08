import type { InjectionKey, Ref } from 'vue'
import type { ModelView, MySkillView } from '@/api/types'
import type { CanvasToolMode } from './toolMode'

/** 3D 导演台场景：摆在节点上、随画布保存的数据。 */
export interface Stage3DObjectData {
  kind: 'person' | 'box' | 'cylinder' | 'sphere' | 'prop' | 'model' | 'group'
  /** 组内对象（kind=group 时使用） */
  children?: Stage3DObjectData[]
  gender?: 'male' | 'female'
  /** 场景体块：wall / door / window / desk / bed / car */
  prop?: string
  /** 上传的 3D 模型地址（glb/gltf） */
  url?: string
  /** 对象显示名（清单里用） */
  name?: string
  /** 人体姿势预设 id */
  pose?: string
  /** 体型：standard/strong/slim/teen/child/broad/chibi */
  build?: string
  /** 人物相对调节（度）：身体、躯干、头部 */
  rot?: {
    body: { x: number; y: number; z: number }
    torso: { x: number; y: number; z: number }
    head: { x: number; y: number; z: number }
  }
  hidden?: boolean
  color: string
  position: [number, number, number]
  rotation: [number, number, number]
  scale: [number, number, number]
}

export interface Stage3DShot {
  id: string
  name: string
  position: [number, number, number]
  target: [number, number, number]
  fov: number
}

/** 导演台站位：整场走位里的一帧。人物位置/朝向/姿态 + 视线/手部接触（后三项给提示词用）。 */
export interface Stage3DStatePerson {
  name: string
  position: [number, number, number]
  rotation: [number, number, number]
  pose?: string
  /** 视线看谁 / 看哪里 */
  gaze?: string
  /** 手在哪、做什么 */
  hands?: string
  /** 接触什么：桌沿、门把、对方手腕 */
  contact?: string
}

export interface Stage3DState {
  id: string
  name?: string
  /** 该站位用哪台站位机位（全景/中景）展示 */
  cameraId?: string
  /** 站位参考图提示词（模型输出，前端直接建成 IMAGE 节点去生成） */
  imagePrompt?: string
  people: Stage3DStatePerson[]
  props?: Array<{ name: string; holder?: string; contact?: string }>
}

export interface Stage3DData {
  objects: Stage3DObjectData[]
  shots: Stage3DShot[]
  /** 整场走位状态池（v3）：每组用 stateId 引用入点/出点 */
  states?: Stage3DState[]
  camera: { position: [number, number, number]; target: [number, number, number]; fov: number }
}

/** 一台机位（白膜脚本里的起止画面）：导演台相机参数的机器可读形态。 */
export interface RenderCamera {
  position: [number, number, number]
  target: [number, number, number]
  fov: number
}

/** 白膜录制脚本：分镜模型一次产出的「每镜起止机位 + 停留时长」。 */
export interface RenderScript {
  fps?: number
  aspect?: string
  width?: number
  height?: number
  showGround?: boolean
  showBones?: boolean
  shots: RenderShot[]
}

export interface RenderShot {
  no: number
  /** 组号-镜号（v3 白膜跨组录制时用来把首帧分回各组）：如 "1-2" */
  label?: string
  /** v3：这一镜开始时人物处在哪个走位状态（录白膜前先摆好） */
  stateId?: string
  holdMs: number
  from: RenderCamera
  to: RenderCamera
  /** 白膜轨迹：本镜人物的起止位置，录制时插值移动 */
  people?: Array<{
    name: string
    fromPosition: [number, number, number]
    toPosition: [number, number, number]
    pose?: string
  }>
}

export interface ShotRow {
  id: string
  no: number
  /** 展示编号（新契约：分镜号-分镜头号，如 2-3）；缺省用 no */
  label?: string
  duration: number
  shotSize: string
  description: string
  dialogue: string
  camera: string
  imagePrompt: string
  videoPrompt: string
  /** 构图 / 画面位置（v2：主体偏左三分 · 中景偏上） */
  frame?: string
  /** 人物状态与动作（v2） */
  action?: string
  /** 环境声音（v2） */
  sound?: string
  /** 镜头运动原文（v2，camera 为旧字段别名） */
  cameraMove?: string
  /** 该镜用到的资产 id（v2） */
  refs?: number[]
  /** 该镜机位（v2）：缺省时退回按景别关键词估算 */
  stage?: RenderCamera
  /** v3：本镜开头的走位状态编号（S1…），缺省沿用组的 from */
  stateId?: string
  /** v3：本镜的机位编号（C1…），缺省沿用组的 from */
  cameraId?: string
}

/** 导演台自动录制产出的白膜素材：整场视频 + 每镜首帧。 */
export interface WhiteModelData {
  videoAssetId?: number
  videoUrl?: string
  stills?: Array<{ no: number; assetId: number; url: string }>
}

/** 媒体节点的一次产物版本：重新生成 / 上传后累积，供右上角徽章翻页切换。 */
export interface MediaVersion {
  url: string
  assetId: number | null
}

/** 媒体产物类节点：一个节点内可翻页查看历次产物。 */
export const VERSIONED_TYPES = new Set(['IMAGE', 'VIDEO', 'AUDIO'])

/**
 * 登记一次新产物为当前版本。
 * 老节点第一次登记时会把原有主图保留为历史版本，这样重新生成后可翻页对比。
 */
export function recordVersion(data: CanvasNodeData, url: string, assetId: number | null) {
  if (!VERSIONED_TYPES.has(data.type)) {
    return
  }
  const versions: MediaVersion[] = data.versions ?? []
  if (versions.length === 0 && data.url && data.url !== url) {
    versions.push({ url: data.url, assetId: data.assetId ?? null })
  }
  const at = versions.findIndex((item) => item.url === url)
  if (at >= 0) {
    versions[at] = { url, assetId }
    data.versionIndex = at
  } else {
    versions.push({ url, assetId })
    data.versionIndex = versions.length - 1
  }
  data.versions = versions
  data.url = url
  data.assetId = assetId
  delete data.mediaSize
}

/** 在产物版本之间循环切换，并把 url/assetId 同步为当前版本。 */
export function stepVersion(data: CanvasNodeData, offset: -1 | 1) {
  const versions = data.versions ?? []
  if (versions.length < 2) {
    return
  }
  const current = Number.isInteger(data.versionIndex) ? (data.versionIndex as number) : versions.length - 1
  const next = (current + offset + versions.length) % versions.length
  data.versionIndex = next
  data.url = versions[next].url
  data.assetId = versions[next].assetId
  delete data.mediaSize
}

/** 从画幅像素串（如 "1792x1024"）解析宽高比；解析失败返回 null。 */
export function ratioOfSize(size: string | undefined | null): number | null {
  const match = /^(\d+)\s*[xX×]\s*(\d+)$/.exec(String(size ?? '').trim())
  if (!match) {
    return null
  }
  const w = Number(match[1])
  const h = Number(match[2])
  return w > 0 && h > 0 ? w / h : null
}

/**
 * 画幅像素档位 → 比例字符串（"16:9"）。
 * 服务商的接口文档大多把 aspect_ratio 写成比例枚举，像素尺寸另有 size 字段，
 * 所以提交时两个都要带：ratio 给 aspect_ratio，size 给像素字段。
 */
export function ratioForPixels(size: string | undefined | null): string {
  const text = String(size ?? '').trim().toLowerCase()
  if (!text) {
    return ''
  }
  const known: Record<string, string> = {
    '1792x1024': '16:9',
    '1024x1792': '9:16',
    '1024x1024': '1:1',
    '1024x768': '4:3',
    '768x1024': '3:4',
    '1536x1024': '3:2',
    '1024x1536': '2:3',
    '1792x768': '21:9',
    '1280x720': '16:9',
    '720x1280': '9:16',
    '1280x960': '4:3',
    '960x1280': '3:4',
    '1280x854': '3:2',
    '854x1280': '2:3',
    '1680x720': '21:9',
    '1024x1280': '4:5',
    '1280x1024': '5:4'
  }
  if (known[text]) {
    return known[text]
  }
  const ratio = ratioOfSize(text)
  if (!ratio) {
    return ''
  }
  const candidates = ['1:1', '2:3', '3:2', '3:4', '4:3', '4:5', '5:4', '9:16', '16:9', '21:9']
  let best = ''
  let bestDelta = Number.POSITIVE_INFINITY
  for (const candidate of candidates) {
    const [w, h] = candidate.split(':').map(Number)
    const delta = Math.abs(Math.log(ratio / (w / h)))
    if (delta < bestDelta) {
      bestDelta = delta
      best = candidate
    }
  }
  return best
}

/** 媒体节点横屏基准宽度；竖屏固定取它的一半。 */
export const MEDIA_BASE_WIDTH = 352

/**
 * 按画幅直接算出媒体节点的显示宽高：
 * - 横屏 / 方形：宽度取基准宽度；
 * - 竖屏（画面高大于宽）：宽度取基准宽度的一半，明显比横屏窄。
 * 另一条边按画幅比例推算。解决竖屏节点又高又宽、和横屏差不多宽的问题。
 */
export function mediaDisplaySize(
  size: string | undefined | null,
  baseWidth = MEDIA_BASE_WIDTH
): { width: number; height: number } | null {
  const ratio = ratioOfSize(size)
  if (!ratio) {
    return null
  }
  const width = ratio < 1 ? Math.round(baseWidth / 2) : baseWidth
  const height = Math.max(96, Math.round(width / ratio))
  return { width, height }
}

export interface CanvasNodeData {
  type: string
  title: string
  status: 'IDLE' | 'RUNNING' | 'DONE' | 'ERROR'
  prompt: string
  negativePrompt: string
  modelKey: string
  /** 生成参数里的画幅（提交给接口用） */
  size: string
  /** 当前产物的真实像素尺寸，仅用于节点显示比例；覆盖 size 的视觉比例 */
  mediaSize?: string
  duration: string
  skillId: number | null
  voice: string
  format: string
  text: string
  url: string
  assetId: number | null
  /** 本地上传/素材库插入的媒体：选中时不出提示词条（没有要生成的提示词） */
  uploaded?: boolean
  /** 加工产物（音视频分离出的音频等）：选中时不出提示词条（已经是成品） */
  extracted?: boolean
  /** 截取产生的片段：成品素材，选中时不弹提示词条 */
  trimmed?: boolean
  /** 复制出来的副本：带着旧产物，但生成成功后要把旧产物清掉 */
  duplicated?: boolean
  jobId: number | null
  progress: number
  error: string
  /** 生成流程所处阶段：节点遮罩里按「提取资产 → 核对字段 → 提交模型 → 等待结果」展示 */
  genStage?: 'assets' | 'fields' | 'submit' | 'waiting' | ''
  /** 产物正在转传云存储（后端置位）：遮罩显示「上传素材」 */
  uploading?: boolean
  /** 提示词编辑区是否展开 */
  promptOpen?: boolean
  /** libTV 式提示词条：清晰度、数量、参考模式、负面词与参考素材 */
  quality?: string
  count?: string
  /** 视频生成时是否连带生成音轨（libTV 的「生成音频」开关） */
  generateAudio?: string
  referenceMode?: string
  references?: Array<{ id: string; type: string; url: string; name: string }>
  /** 图片/视频/音频节点的全部历史产物，url/assetId 始终指向 versionIndex 对应的当前版本 */
  versions?: MediaVersion[]
  versionIndex?: number
  /** 分镜脚本节点：镜头表 */
  shots?: ShotRow[]
  /** 分镜脚本节点 v2：场次标识与场景名 */
  sceneId?: string
  sceneName?: string
  /** 分镜脚本节点 v2：空间骨架（地面尺寸 / 锚点 / 人物 / 默认机位），原样 JSON */
  layout?: Record<string, unknown>
  /** 分镜脚本节点 v2：白膜录制脚本 */
  render?: RenderScript
  /** 分镜脚本节点 v2：白膜产物（整场视频 + 每镜首帧） */
  whiteModel?: WhiteModelData
  /** 分镜脚本节点 v2：模型对空间/输入的说明，例如「缺少场景图，空间为推断」 */
  notes?: string
  /** 上传剧本文档的登记：名称与字数；正文写在 text / prompt 里，点击可查看全文 */
  file?: { name: string; chars: number; truncated?: boolean; format?: string }
  /** 导演台节点的 3D 场景（人物/几何/机位/机位库） */
  stage3d?: Stage3DData
  /** 生成配置节点：下游参数 */
  config?: { size: string; negativePrompt: string; suffix: string; prefix?: string }
  /** 创建者标记：协同画布上用来区分节点是谁建的（随画布数据保存并同步给协作者） */
  createdBy?: { id: number; name: string; color: string } | null
  [key: string]: unknown
}

export interface CanvasActions {
  generate: (nodeId: string) => void
  /** 协作者播放失败：请求素材所在机器把素材上云（自动触发） */
  requestPublish: (nodeId: string) => void
  cancel: (nodeId: string) => void
  duplicate: (nodeId: string) => void
  remove: (nodeId: string) => void
  upload: (nodeId: string) => void
  download: (nodeId: string) => void
  saveToAssets: (nodeId: string) => void
  /** 放大预览节点产物（图片/视频/音频） */
  preview: (nodeId: string) => void
  /** 查看节点信息（类型/尺寸/提示词/生成参数） */
  info: (nodeId: string) => void
  /** 打开 3D 导演台，并以该节点的分镜作为机位参考 */
  openStage3D: (nodeId: string) => void
  /** 从视频节点提取音轨，生成一个音频节点放到画布 */
  extractAudio: (nodeId: string) => void
  /** 从视频节点截取关键帧，生成一个图片节点放到画布 */
  extractFrame: (nodeId: string, mode: 'CURRENT' | 'FIRST' | 'LAST') => void
  /** 打开截取浮条：按时间区间裁剪音视频 */
  openTrim: (nodeId: string) => void
  /** 从视频节点派生一个超分节点（尺寸跟随源视频、自动连线） */
  upscale: (nodeId: string) => void
  /** 对超分节点执行超分（上游视频作为输入） */
  startUpscale: (nodeId: string) => void
  /** 可用的超分模型（按名称识别，后续新增超分模型会自动出现在这里） */
  upscaleModels: () => Array<{ id: number; modelKey: string; displayName?: string | null }>
  /** 按当前产物真实像素比例校正节点显示比例 */
  fitMedia: (nodeId: string) => void
  focus: (nodeId: string) => void
  /** 用某个节点的输出作为另一个节点的参考素材 */
  useAsReference: (sourceId: string, targetId: string) => void
  /** 确保两个节点之间有一条连线（参考素材在画布上要能看到关联线） */
  ensureLink: (sourceId: string, targetId: string) => void
  /** 断开两个节点之间的连线，并把该资产从目标节点参考里移除（删 @ 时用） */
  cutLink: (sourceId: string, targetId: string) => void
  spawnFromShot: (nodeId: string, shotIndex: number, kind: 'IMAGE' | 'VIDEO') => void
  /** 批量派生：一场的所有镜头各建一个视频节点，参考/参数/连线一次挂好（建完不自动提交） */
  spawnBatch: (nodeId: string) => void
  /** 批量生成：把该分镜节点下游的视频节点按并发 2 串行提交 */
  batchGenerate: (nodeId: string) => void
  /** 工作流：分镜 → 导演台 → 自动录白膜 → 批量派生（中途可随时手动接手） */
  runWorkflow: (nodeId: string) => void
  /** 上传剧本文档（txt/md/docx/doc/pdf）：抽取正文写进节点，并登记文件名 */
  importTextFile: (nodeId: string) => void
  /** 打开节点的文档全文预览 */
  viewNodeFile: (nodeId: string) => void
  addShot: (nodeId: string) => void
  removeShot: (nodeId: string, shotIndex: number) => void
  commit: () => void
  resize: (nodeId: string, width: number, height: number) => void
  /** 节点改名后，同步所有引用它的参考素材名称与 @ 引用 token */
  renameReferences: (nodeId: string, from: string, to: string) => void
  /** 按画幅比例同步媒体节点高度（保持当前宽度）；画幅无法解析时不改动。 */
  syncNodeRatio: (nodeId: string, size: string) => void
  zoom: () => number
  ensureModels: (type: string) => void
  modelsFor: (type: string) => ModelView[]
  skills: MySkillView[]
  /** 重新拉取「我的技能」：技能节点刚导入/上传了技能，下拉要立刻能看到 */
  reloadSkills: () => Promise<void>
  theme: 'dark' | 'light'
  toolMode: CanvasToolMode
  /** 画布当前选中的节点数：胶囊工具条只在单选时浮出，框选一堆时不铺满屏 */
  selectionCount: number
  /** 只读成员（VIEWER）不浮出工具条：点了也不会落库，干脆不显示 */
  canEdit: boolean
  notify: (message: string, kind?: 'success' | 'error' | 'info') => void
  selectOnly: (nodeId: string) => void
  /**
   * 视口正在变化（滚轮缩放/平移中）。
   * 缩放时几百个节点如果每帧重算媒体可见性、还会成批挂载/卸载 <video>，
   * 会造成明显迟滞。媒体判定在变化期间冻结，停手后再统一更新。
   */
  viewportBusy: Ref<boolean>
}

export const CANVAS_ACTIONS: InjectionKey<CanvasActions> = Symbol('canvas-actions')

/** 截帧 / 提取音频 / 截取这类本地处理任务的进度：nodeId → { label, percent }。 */
export interface CanvasBusyState {
  label: string
  percent: number
}

/**
 * 本地处理进度。刻意不写进节点 data：这些是过程量，进快照/指纹会平白产生改动。
 * 节点卡片据此在底部画一条进度条。
 */
export const CANVAS_BUSY: InjectionKey<Record<string, CanvasBusyState>> = Symbol('canvas-busy')
