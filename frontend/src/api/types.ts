export interface ApiEnvelope<T> {
  code: number
  message: string
  data: T
}

export interface PageResult<T> {
  records: T[]
  total: number
  page: number
  size: number
  pages: number
}

export interface UserView {
  id: number
  username: string
  nickname: string
  avatarUrl?: string | null
  roles: string[]
}

export interface SessionView {
  accessToken: string
  expiresIn: number
  user: UserView
}

export interface ProjectView {
  /** 最后打开的画布 id：项目库再次进入时回到这张 */
  lastCanvasId?: number | null;
  id: number
  name: string
  description?: string | null
  coverUrl?: string | null
  folder: string
  status: string
  canvasCount: number
  /** 当前登录用户在该项目里的角色：OWNER/EDITOR/VIEWER */
  role?: string
  createdAt: string
  updatedAt: string
  /** 绑定的云端项目 id：非空表示这是协同项目 */
  cloudProjectId?: number | null
}

export interface CanvasView {
  id: number
  projectId: number
  name: string
  viewport?: string | null
  sort: number
  /** 乐观锁版本号，保存时回传 baseVersion，被他人改过会 409 */
  version: number
  /** 绑定的云端画布 id（协同画布才有）：实时 op 带上它，云端据此拒绝跨画布串房间 */
  cloudCanvasId?: number | null
}

export type NodeType =
  | 'TEXT'
  | 'IMAGE'
  | 'VIDEO'
  | 'AUDIO'
  | 'SCRIPT'
  | 'SKILL'
  | 'CONFIG'
  | 'FRAME'
  | 'FOLDER'

export interface CanvasNodeDto {
  key: string
  type: NodeType
  title?: string | null
  x: number
  y: number
  width?: number | null
  height?: number | null
  zIndex: number
  status: string
  data: Record<string, any> | null
}

export interface CanvasEdgeDto {
  key: string
  source: string
  target: string
  sourceHandle?: string | null
  targetHandle?: string | null
  label?: string | null
  data: Record<string, any> | null
}

export interface CanvasDetail {
  canvas: CanvasView
  nodes: CanvasNodeDto[]
  edges: CanvasEdgeDto[]
  /** 当前用户在该画布所属项目里的角色 */
  role?: string
}

export interface ProjectMemberView {
  userId: number
  username: string
  nickname?: string | null
  avatarUrl?: string | null
  role: string
  joinedAt?: string | null
}

/** 画布协同票据：握手时塞进 ws query，服务端按票据里绑定的画布校验权限。 */
export interface CollabTicket {
  ticket: string
  ttlSeconds: number
  role: string
  self: {
    userId: number
    username: string
    nickname: string
    color: string
  }
}

/** 画布助手的动作：action 决定前端怎么执行，其余字段随动作变化。 */
export interface AgentActionDto {
  action: string
  [key: string]: unknown
}

export interface AgentChatResult {
  reply: string
  actions: AgentActionDto[]
  model: string
  mode: string
}

export interface AssetView {
  id: number
  type: string
  name: string
  url: string
  thumbUrl?: string | null
  mime?: string | null
  sizeBytes: number
  width?: number | null
  height?: number | null
  durationSeconds?: number | null
  source: string
  createdAt: string
}

export interface ModelView {
  id: number
  channelId: number
  /** 所属渠道名，模型下拉按「渠道 · 模型」展示，避免同名模型分不清来源 */
  channelName?: string | null
  modelKey: string
  displayName: string
  capability: string
  enabled: boolean
  isDefault: boolean
}

export interface ModelCatalogItem {
  id: string
  capability: string
}

export interface ModelCatalogResult {
  models: ModelCatalogItem[]
}

/** 官方目录里模型的单个可选项。 */
export interface ModelOptionItem {
  value: string
  label: string
  isDefault: boolean
  description: string
}

/** 按所选模型从官方目录返回的画幅 / 清晰度 / 时长可选项。 */
export interface ModelOptions {
  modelKey: string
  source: 'provider' | 'unavailable'
  ratios: ModelOptionItem[]
  qualities: ModelOptionItem[]
  durations: ModelOptionItem[]
  /** 该模型支持的生成模式（来自服务商目录的 mode 枚举） */
  modes: ModelOptionItem[]
  /** 参考素材上限（目录里的 images.max_items） */
  maxImages?: number | null
  /** 模型能力标签（目录里的 capabilities，如「参考生视频」「1080P」） */
  capabilities: string[]
}

/** 生成前估价：1 ⚡ = ¥1，source=provider 表示服务商实时价。 */
export interface EstimateResult {
  amount: number
  label: string
  source: 'provider' | 'local'
  detail: string
}

export interface ChannelTestResult {
  reachable: boolean
  statusCode: number
  latencyMs: number
  message: string
  modelCount: number
}

export interface StorageDirChange {
  path: string
  filesCopied: number
  bytesCopied: number
}

export interface Diagnostics {
  appName: string
  javaVersion: string
  database: string
  databaseVersion: string
  jdbcUrl: string
  storagePath: string
  storageFiles: number
  storageBytes: number
  maxFileMb: number
  jobsRunning: number
  jobsSucceeded: number
  jobsFailed: number
  channels: number
  channelsEnabled: number
  skills: number
}

export interface ChannelView {
  id: number
  name: string
  protocol: string
  baseUrl: string
  enabled: boolean
  isDefault: boolean
  hasApiKey: boolean
  keyPreview?: string | null
  models: ModelView[]
}

export interface JobView {
  id: number
  capability: string
  status: 'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'CANCELED'
  progress: number
  prompt?: string | null
  modelKey: string
  channelId: number
  resultAssetId?: number | null
  resultAssetUrl?: string | null
  resultText?: string | null
  errorMessage?: string | null
  nodeKey?: string | null
  projectId?: number | null
  canvasId?: number | null
  createdAt: string
  finishedAt?: string | null
  /** true = 协作者在对方机器发起，本机只镜像展示（不可取消） */
  remote?: boolean
  /** true = 保存了上游任务号，任务中断后可以「查询结果」续上 */
  hasRemoteTaskId?: boolean
  /** 所属项目 / 画布 / 节点标题（任务中心展示来源） */
  projectName?: string | null
  canvasName?: string | null
  nodeTitle?: string | null
}

export interface AdminStats {
  users: number
  projects: number
  assets: number
  jobs: number
  jobsSucceeded: number
  jobsFailed: number
  jobsRunning: number
  storageBytes: number
  recent: Array<Record<string, any>>
}

/** 插件中心：内置接口、用户安装的接口插件、应用插件。 */
export interface PluginView {
  id: number
  pluginId: string
  name: string
  version: string
  author: string
  description: string
  source: string
  origin: string
  enabled: boolean
  builtin: boolean
  /** 内置插件被同 id 覆盖过：manifest 存在库里，可「还原官方」。 */
  overridden: boolean
  group: 'builtin' | 'interface' | 'app'
  capabilities: string[]
  providerIds: string[]
  presetCount: number
  hasConfig: boolean
  installedAt: string
  updatedAt: string
  loadError?: string | null
}

/** 接口格式目录里的一条协议，模型向导的「接口格式」下拉消费它。 */
export interface PluginProtocolView {
  value: string
  pluginId: string
  label: string
  capabilities: string[]
  capability: string
  request: string
  path: string
  contentType: string
  authType: string
  baseUrl: string
  presets: PluginPresetView[]
  aliases: string[]
  module: boolean
  builtin: boolean
  source: string
}

export interface PluginPresetView {
  id: string
  label: string
  baseUrl: string
  protocol: string
  pluginId: string
}

/** 插件自带模型目录：模型 ID、能力与该模型推荐使用的接口类型。 */
export interface PluginModelItem {
  id: string
  name: string
  displayName: string
  provider: string
  providerName: string
  capability: string
  interfaceType: string
  alternates: string[]
  params: string[]
  featured: boolean
  /** 实时/快照价格：单价、中文说明、计费方式（per_call/per_second）、区间 */
  price?: string
  priceText?: string
  billing?: string
  priceRange?: string
}

/** 插件自带接口类型目录：文档里的调用方式与对应 provider。 */
export interface PluginInterfaceItem {
  id: string
  providerId: string
  name: string
  format: string
  method: string
  path: string
  appliesTo: string
  pollPath: string
}

export interface PluginConfigField {
  name: string
  type: string
  label: string
  required: boolean
  secret: boolean
  defaultValue?: unknown
  options: string[]
}

export interface PluginDetail {
  plugin: PluginView
  manifest: Record<string, any>
  documentation: string
  configFields: PluginConfigField[]
  config: Record<string, any>
  permissions: string[]
  requestAddresses: string[]
}

export interface PluginTryResult {
  method: string
  url: string
  contentType: string
  headers: Record<string, string>
  body: unknown
  protocol: string
  pluginId: string
  notes: string[]
}

export interface SkillView {
  id: number
  slug: string
  name: string
  summary?: string | null
  category: string
  author: string
  official: boolean
  latestVersion: string
  requiredCapabilities: string[]
  installCount: number
  installed: boolean
  installedVersion?: string | null
  enabled: boolean
}

export interface SkillVersionView {
  version: string
  changelog?: string | null
  createdAt: string
}

export interface SkillDetail {
  skill: SkillView
  contentMd: string
  versions: SkillVersionView[]
}

export interface MySkillView {
  userSkillId: number
  skillId: number
  slug: string
  name: string
  summary?: string | null
  category: string
  author: string
  official: boolean
  version: string
  latestVersion: string
  hasUpdate: boolean
  enabled: boolean
  contentMd: string
  installedAt: string
}

/** 桌面端「共享」设置：局域网监听状态与公网中继状态（仅 app.desktop.enabled 时存在）。 */
export interface DesktopShareState {
  enabled: boolean
  port: number
  urls: string[]
  passwordIsDefault: boolean
}

export interface DesktopRelayState {
  configured: boolean
  enabled: boolean
  connected: boolean
  url: string | null
  room: string | null
  publicPort: number
  publicUrl: string | null
  lastError: string | null
}

export interface DesktopInfo {
  desktop: boolean
  lanShare: boolean
  relay: boolean
}

/* ---- 桌面热更新 ---- */

export interface UpdateCurrent {
  version: string
  uiDir: string | null
}

export interface UpdateCheck {
  updatable: boolean
  current: string
  latest: string
  notes: string
  url: string
}

export interface UpdateApply {
  applied: boolean
  version: string
  /** 本次更新包是否带了后端 jar（重启后由桌面外壳替换安装目录里的后端） */
  backendUpdated?: boolean
}

/* ---- 桌面 ↔ 云协同桥接 ---- */

/** 云端项目（绑定选择用，来自云端 /api/projects）。 */
export interface CloudRemoteProject {
  id: number
  name: string
  canvases?: number
}

/** 云端连接配置（密码不回传）。 */
export interface CloudConfig {
  configured: boolean
  url: string
  username: string
}

/** 创建云端协作结果：含邀请码，发给别人即可加入同一项目。 */
export interface CloudStartInvite {
  code: string
  cloudProjectId: number
  cloudUsername: string
  projectId: number
}

/** 加入云端协作结果：status=PENDING 表示只提交了加入申请，等创建者批准。 */
export interface CloudJoinInvite {
  configured: boolean
  status?: 'JOINED' | 'PENDING' | 'REJECTED' | 'NONE'
  cloudUsername: string
  cloudProjectName: string
  role: string
  cloudProjectId: number
  projectId?: number
  /** 本地承接项目名（= 云端项目名；后端新建时返回） */
  projectName?: string
  canvases?: CloudBoundCanvas[]
}

/** 一条待审批的加入申请。 */
export interface CloudJoinRequest {
  id: number
  projectId: number
  userId: number
  username: string
  nickname?: string | null
  avatarUrl?: string | null
  role: string
  status: string
  createdAt?: string | null
}

/** 协作面板里的成员（来自云端项目成员表）。 */
export interface CloudCollabMember {
  userId: number
  username: string
  nickname?: string | null
  avatarUrl?: string | null
  role: string
  joinedAt?: string | null
}

/** 协作面板一次拉齐的数据：成员 + 邀请码 + 待审申请（邀请码/待审只有所有者能取到）。 */
export interface CloudCollabState {
  configured: boolean
  cloudProjectId: number | null
  isOwner: boolean
  /** 自己在这个云端项目里的角色（EDITOR/VIEWER/OWNER） */
  myRole?: string | null
  inviteCode?: string | null
  inviteRole?: string | null
  members: CloudCollabMember[]
  pending: CloudJoinRequest[]
}

/** 已绑定项目：本地项目 ↔ 云端项目，画布按名称对齐到云端同一张。 */
export interface CloudBinding {
  projectId: number
  name: string
  cloudProjectId: number
  canvases: CloudBoundCanvas[]
}

export interface CloudBoundCanvas {
  canvasId: number
  name: string
  cloudCanvasId: number
  bridging: boolean
  bridgeError: string
}

/** 协同画布的云端历史版本（列表项，不含快照正文）。 */
export interface CanvasVersionBrief {
  version: number
  nodeCount: number
  byteSize: number
  uploadedBy?: number | null
  /** 操作人显示名（云端成员昵称/用户名；拿不到时后端回退成「协作者 #id」） */
  uploadedByName?: string | null
  createdAt?: string | null
}

/** 存储清理：孤儿文件（无任何引用）预览与执行结果。 */
export interface StorageCleanupOrphan {
  relative: string
  url: string
  bytes: number
  modified: string
  /** 是否已过宽限期（false 表示刚删不久，这次不会被回收） */
  eligible: boolean
}

export interface StorageCleanupCloudOrphan {
  key: string
  bytes: number
}

export interface StorageCleanupPreview {
  totalFiles: number
  totalBytes: number
  orphanFiles: number
  orphanBytes: number
  eligibleFiles: number
  eligibleBytes: number
  trashFiles: number
  trashBytes: number
  thumbFiles: number
  thumbBytes: number
  graceDays: number
  cloudReady: boolean
  cloudNote: string
  orphans: StorageCleanupOrphan[]
  cloudOrphans: StorageCleanupCloudOrphan[]
}

export interface StorageCleanupApply {
  localMoved: number
  localBytes: number
  cloudDeleted: number
  cloudSkipped: number
}
