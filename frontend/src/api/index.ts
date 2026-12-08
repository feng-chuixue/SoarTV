import http from './http'
import type {
  AdminStats,
  AgentChatResult,
  ModelCatalogResult,
  ModelOptions,
  EstimateResult,
  AssetView,
  CanvasDetail,
  CanvasEdgeDto,
  CanvasNodeDto,
  CanvasView,
  ChannelTestResult,
  ChannelView,
  CloudBinding,
  CloudConfig,
  CloudCollabState,
  CloudJoinInvite,
  CloudJoinRequest,
  CloudRemoteProject,
  CloudStartInvite,
  CanvasVersionBrief,
  CollabTicket,
  DesktopInfo,
  DesktopRelayState,
  DesktopShareState,
  UpdateApply,
  UpdateCheck,
  UpdateCurrent,
  Diagnostics,
  JobView,
  ModelView,
  MySkillView,
  PageResult,
  PluginDetail,
  PluginInterfaceItem,
  PluginModelItem,
  PluginProtocolView,
  PluginPresetView,
  PluginTryResult,
  PluginView,
  ProjectMemberView,
  ProjectView,
  SkillDetail,
  SkillView,
  SessionView,
  StorageCleanupApply,
  StorageCleanupPreview,
  StorageDirChange,
  UserView
} from './types'

const unwrap = <T>(promise: Promise<{ data: { data: T } }>) => promise.then((res) => res.data.data)

export const authApi = {
  login: (username: string, password: string) =>
    unwrap<SessionView>(http.post('/auth/login', { username, password })),
  register: (username: string, password: string, nickname?: string) =>
    unwrap<SessionView>(http.post('/auth/register', { username, password, nickname })),
  refresh: () => unwrap<SessionView>(http.post('/auth/refresh')),
  logout: () => http.post('/auth/logout'),
  me: () => unwrap<UserView>(http.get('/auth/me')),
  /** 个人中心：改昵称。留空传空串表示恢复成用户名。 */
  updateProfile: (nickname: string) => unwrap<UserView>(http.put('/auth/profile', { nickname }))
}

export const projectApi = {
  list: (params: { keyword?: string; folder?: string; page?: number; size?: number }) =>
    unwrap<PageResult<ProjectView>>(http.get('/projects', { params })),
  create: (payload: { name: string; description?: string; folder?: string }) =>
    unwrap<ProjectView>(http.post('/projects', payload)),
  update: (id: number, payload: Partial<{ name: string; description: string; folder: string; status: string }>) =>
    unwrap<ProjectView>(http.patch(`/projects/${id}`, payload)),
  remove: (id: number) => http.delete(`/projects/${id}`),
  canvases: (id: number) => unwrap<CanvasView[]>(http.get(`/projects/${id}/canvases`)),
  /** 项目下所有画布的媒体节点（@ 引用用）。 */
  /** 记录项目最后打开的画布（后端持久化，App 重启不丢）。 */
  setLastCanvas: (id: number, canvasId: number) =>
    unwrap<void>(http.put(`/projects/${id}/last-canvas`, { canvasId })),
  media: (id: number) =>
    unwrap<Array<{ id: string; canvasId: number; canvasName: string; type: string; url: string; title: string }>>(
      http.get(`/projects/${id}/media`)
    ),
  createCanvas: (id: number, name?: string) => unwrap<CanvasView>(http.post(`/projects/${id}/canvases`, { name })),
  members: (id: number) => unwrap<ProjectMemberView[]>(http.get(`/projects/${id}/members`)),
  addMember: (id: number, username: string, role: string) =>
    unwrap<ProjectMemberView>(http.post(`/projects/${id}/members`, { username, role })),
  updateMemberRole: (id: number, userId: number, role: string) =>
    unwrap<ProjectMemberView>(http.patch(`/projects/${id}/members/${userId}`, { role })),
  removeMember: (id: number, userId: number) => http.delete(`/projects/${id}/members/${userId}`)
}

export const canvasApi = {
  detail: (id: number) => unwrap<CanvasDetail>(http.get(`/canvases/${id}`)),
  /** baseVersion 为空表示不校验（导入）；带上则服务端做乐观锁比对，被他人改过返回 409。 */
  saveGraph: (id: number, payload: { nodes: CanvasNodeDto[]; edges: CanvasEdgeDto[]; viewport?: string; baseVersion?: number }) =>
    unwrap<{ version: number }>(http.put(`/canvases/${id}/graph`, payload)),
  /** 只保存视口位置：不产生版本、不推云端快照。 */
  updateViewport: (id: number, viewport: string) =>
    http.patch(`/canvases/${id}/viewport`, { viewport }),
  rename: (id: number, name: string) => unwrap<CanvasView>(http.patch(`/canvases/${id}`, { name })),
  /** 导出画布压缩包（canvas.json + assets），素材一起打包。大文件不给超时。 */
  exportZip: (id: number) =>
    http.get<Blob>(`/canvases/${id}/export`, { responseType: 'blob', timeout: 0 }),
  /** 发起导出任务（异步打包 + 进度），types 只选 image / video / audio。 */
  exportStart: (id: number, types: string[]) =>
    unwrap<{ taskId: string; filename: string }>(http.post(`/canvases/${id}/export/task`, { types })),
  /** 轮询导出进度。 */
  exportProgress: (taskId: string) =>
    unwrap<{
      state: 'RUNNING' | 'DONE' | 'FAILED'
      phase: string
      done: number
      total: number
      filename: string
      error: string | null
    }>(http.get(`/export/tasks/${taskId}`)),
  /** 下载已完成的导出包；带下载进度（服务端给了 Content-Length 才有总大小）。 */
  exportTaskFile: (taskId: string, onProgress?: (loaded: number, total: number) => void) =>
    http.get<Blob>(`/export/tasks/${taskId}/file`, {
      responseType: 'blob',
      timeout: 0,
      onDownloadProgress: (event) => onProgress?.(event.loaded, event.total ?? 0)
    }),
  remove: (id: number) => http.delete(`/canvases/${id}`),
  /** 换一张协同票据：WebSocket 握手带不了 Bearer 头，先换票再用 query 带上。 */
  collabTicket: (id: number) => unwrap<CollabTicket>(http.post(`/canvases/${id}/collab-ticket`))
}

export const assetApi = {
  list: (params: { type?: string; projectId?: number; page?: number; size?: number }) =>
    unwrap<PageResult<AssetView>>(http.get('/assets', { params })),
  importFromUrl: (url: string, name?: string) =>
    unwrap<AssetView>(http.post('/assets/from-url', { url, name })),
  /** 云端素材对应的本地副本（/files/...），没有时 data 为空对象。 */
  localCopy: (url: string) => unwrap<{ url?: string }>(http.get('/assets/local-copy', { params: { url } })),
  extractAudio: (url: string, name?: string) =>
    unwrap<AssetView>(http.post('/assets/extract-audio', { url, name })),
  extractFrame: (url: string, name?: string, mode: 'CURRENT' | 'FIRST' | 'LAST' = 'CURRENT', time?: number) =>
    unwrap<AssetView>(http.post('/assets/extract-frame', { url, name, mode, time })),
  /** 按时间区间截取音视频，type 传 VIDEO / AUDIO 决定输出类型。 */
  trim: (url: string, start: number, end: number, type?: string, name?: string) =>
    unwrap<AssetView>(http.post('/assets/trim', { url, start, end, type, name })),
  upload: (file: File, projectId?: number) => {
    const form = new FormData()
    form.append('file', file)
    if (projectId) {
      form.append('projectId', String(projectId))
    }
    // 大视频要写本地 + 转传云存储，60 秒默认超时必然不够（100MB 视频往往几分钟）
    return unwrap<AssetView>(
      http.post('/assets', form, { headers: { 'Content-Type': 'multipart/form-data' }, timeout: 600000 })
    )
  },
  /** 手动把单个素材转传七牛云并回写公开 URL。 */
  publishCloud: (id: number) =>
    unwrap<AssetView>(http.post(`/assets/${id}/cloud`)),
  /** 清空公用资产库：只删登记记录，画布节点与素材文件保留 */
  clearAll: () => unwrap<{ removed: number }>(http.post('/assets/clear')),
  /** 批量上云：自己名下（可按项目过滤）仍是本地地址的素材全部转传七牛。 */
  publishAllCloud: (projectId?: number) =>
    unwrap<{
      published: number
      failed: number
      skipped: number
      nodesUpdated: number
      /** 旧本地地址 → 云端地址，用于同步改写画布内存里的节点 */
      rewrites: Record<string, string>
      errors: string[]
    }>(http.post('/assets/cloud-publish', { projectId })),
  remove: (id: number) => http.delete(`/assets/${id}`)
}

export const modelApi = {
  channels: () => unwrap<ChannelView[]>(http.get('/model-channels')),
  createChannel: (payload: Record<string, unknown>) => unwrap<ChannelView>(http.post('/model-channels', payload)),
  updateChannel: (id: number, payload: Record<string, unknown>) =>
    unwrap<ChannelView>(http.patch(`/model-channels/${id}`, payload)),
  removeChannel: (id: number) => http.delete(`/model-channels/${id}`),
  sync: (id: number) => unwrap<{ added: number; total: number }>(http.post(`/model-channels/${id}/sync-models`)),
  /** 向导第二步：只读取服务商 /models 目录，不落库。 */
  catalog: (payload: { baseUrl: string; apiKey?: string; protocol?: string; channelId?: number }) =>
    unwrap<ModelCatalogResult>(http.post('/model-channels/catalog', payload)),
  models: (capability?: string) => unwrap<ModelView[]>(http.get('/models', { params: { capability } })),
  /** 按所选模型从官方目录返回画幅 / 清晰度 / 时长可选项。 */
  options: (modelKey: string, capability?: string) =>
    unwrap<ModelOptions>(http.get('/models/options', { params: { modelKey, capability } })),
  /** 按当前模型与配置估价（不落库、不扣费）。 */
  estimate: (payload: {
    channelId?: number
    modelKey: string
    capability: string
    params: Record<string, unknown>
  }) => unwrap<EstimateResult>(http.post('/models/estimate', payload)),
  addModel: (payload: { channelId: number; modelKey: string; displayName?: string; capability: string }) =>
    unwrap<ModelView>(http.post('/models', payload)),
  removeModel: (id: number) => http.delete(`/models/${id}`),
  /** 编辑已挂模型：只改展示名称/能力，模型标识（原名）不动 */
  updateModel: (id: number, payload: { displayName?: string; capability?: string }) =>
    unwrap<ModelView>(http.patch(`/models/${id}`, payload)),
  testChannel: (id: number) => unwrap<ChannelTestResult>(http.post(`/model-channels/${id}/test`)),
  setModelDefault: (id: number, isDefault: boolean) =>
    unwrap<ModelView>(http.patch(`/models/${id}/default`, { isDefault }))
}

/** 用户级设置：storage（云存储）/ reference-transport（参考素材传输）/ channel-plugins（接口插件）。 */
/** 桌面端能力：局域网共享开关、公网中继开关、改密码（浏览器访问普通服务端时这些接口不存在）。 */
export const desktopApi = {
  info: () => unwrap<DesktopInfo>(http.get('/public/desktop')),
  share: () => unwrap<DesktopShareState>(http.get('/desktop/share')),
  setShare: (payload: { enabled: boolean; port?: number }) =>
    unwrap<DesktopShareState>(http.post('/desktop/share', payload)),
  relay: () => unwrap<DesktopRelayState>(http.get('/desktop/relay')),
  setRelay: (payload: { enabled?: boolean; url?: string; room?: string; token?: string; publicPort?: number | null }) =>
    unwrap<DesktopRelayState>(http.post('/desktop/relay', payload)),
  changePassword: (payload: { oldPassword: string; newPassword: string }) =>
    http.post('/auth/password', payload),
  cloudBindings: () => unwrap<CloudBinding[]>(http.get('/cloud/bindings')),
  cloudConfig: () => unwrap<CloudConfig>(http.get('/cloud/config')),
  saveCloudConfig: (payload: { url: string; username: string; password: string }) =>
    unwrap<CloudConfig>(http.post('/cloud/config', payload)),
  cloudRemoteProjects: () =>
    unwrap<{ records: CloudRemoteProject[] }>(http.get('/cloud/remote-projects')),
  cloudBind: (payload: { projectId: number; cloudProjectId?: number | null }) =>
    unwrap<Record<string, unknown>>(http.post('/cloud/bind', payload)),
  cloudUnbind: (payload: { projectId: number }) => http.post('/cloud/unbind', payload),
  /** 创建云端协作：静默注册独立云端账号、同步当前项目并生成邀请码。 */
  cloudStartInvite: (payload: { projectId: number | null; url?: string }) =>
    unwrap<CloudStartInvite>(http.post('/cloud/start-invite', payload)),
  /** 加入云端协作：用自己的云端账号凭邀请码加入对方项目并绑定。 */
  cloudJoinInvite: (payload: { code: string; projectId: number | null; url?: string }) =>
    unwrap<CloudJoinInvite>(http.post('/cloud/join-invite', payload)),
  /** 协作面板：成员 + 邀请码 + 待审申请（所有者）。 */
  cloudCollab: (projectId: number) => unwrap<CloudCollabState>(http.get('/cloud/collab', { params: { projectId } })),
  /** 批准 / 拒绝一条加入申请。 */
  cloudDecideJoinRequest: (requestId: number, approve: boolean) =>
    unwrap<CloudJoinRequest>(http.post(`/cloud/join-requests/${requestId}/decide`, { approve })),
  /** 踢出协作成员（云端项目成员表删除）。 */
  cloudRemoveMember: (projectId: number, userId: number) =>
    http.delete(`/cloud/members/${userId}`, { params: { projectId } }),
  /** 申请人轮询自己的加入状态。 */
  cloudJoinStatus: (code: string) => unwrap<CloudJoinInvite>(http.get('/cloud/join-status', { params: { code } })),
  /** 协同画布：把云端最新快照与本地按节点 key 合并（取并集）。 */
  cloudMergeSnapshot: (canvasId: number) =>
    unwrap<{
      addedNodes: number
      addedEdges: number
      /** 云端这一版与本地相比少掉的节点数（云端删过的内容，拉取后会从本地移除） */
      removedNodes?: number
      fixedNodes: number
      localNodes: number
      localVersion: number
      cloudVersion: number
      /** 对齐后后台补下载的云端素材数量（本地素材库没有的） */
      assetsQueued?: number
      /** 被删除墓碑挡掉的节点/连线数（云端还留着、本地删过的不会补回来） */
      skippedDeleted?: number
      /** 本地仍是对方本机路径、云端也没有公网地址的节点数（需要对方点「素材上云」） */
      needsPublisher?: number
    }>(
      http.post(`/cloud/canvases/${canvasId}/merge-snapshot`)
    ),
  /** 协同画布：云端历史版本（最近 20 版，按新到旧）。 */
  cloudAutoBind: (canvasId: number) =>
    unwrap<{ bound: boolean; cloudCanvasId?: number; reason?: string }>(
      http.post(`/cloud/canvases/${canvasId}/auto-bind`)
    ),
  cloudSyncStatus: (canvasId: number) =>
    unwrap<{
      cloudCanvasId?: number | null
      localBase?: number
      localNodeCount?: number
      cloudLatest?: number | null
      cloudLatestAt?: string | null
      cloudNodeCount?: number
      cloudOnly?: number
      localOnly?: number
      diverged?: boolean
      /** 云端相对上次同步基线改过的节点 key，409 时判断「两边改的是不是同一批节点」 */
      cloudChangedNodeKeys?: string[]
      cloudError?: string | null
    }>(http.get(`/cloud/canvases/${canvasId}/sync-status`)),
  cloudPush: (canvasId: number) =>
    unwrap<{ pushed: boolean; localBase?: number }>(http.post(`/cloud/canvases/${canvasId}/push`)),
  /** 离开画布时调用：只有本地有未推改动才真正推云（后端按内容指纹判断）。 */
  cloudSyncIfChanged: (canvasId: number) =>
    unwrap<{ synced: boolean }>(http.post(`/cloud/canvases/${canvasId}/sync-if-changed`)),
  cloudCanvasVersions: (canvasId: number) =>
    unwrap<CanvasVersionBrief[]>(http.get(`/cloud/canvases/${canvasId}/versions`)),
  /** 协同画布：云端历史版本分页（第 1 页最新，按版本号倒序）。 */
  cloudCanvasVersionsPage: (canvasId: number, page: number, size: number) =>
    unwrap<{ records: CanvasVersionBrief[]; total: number; page: number; size: number }>(
      http.get(`/cloud/canvases/${canvasId}/versions/page`, { params: { page, size } })
    ),
  /** 协同画布：把云端某一版写回本地画布（覆盖当前内容）。 */
  cloudRestoreCanvas: (canvasId: number, version: number) =>
    unwrap<{ version: number; restoredVersion: number; nodeCount: number }>(
      http.post(`/cloud/canvases/${canvasId}/restore`, { version })
    ),
  /** 当前生效的前端版本（热更新用）。 */
  updateCurrent: () => unwrap<UpdateCurrent>(http.get('/desktop/update/current')),
  /** 拉取更新清单并比较版本；远端不可达会抛错。 */
  updateCheck: () => unwrap<UpdateCheck>(http.get('/desktop/update/check', { timeout: 30000 })),
  /** 下载并应用更新（后端解压+切换目录），成功后前端刷新页面即可。 */
  updateApply: () => unwrap<UpdateApply>(http.post('/desktop/update/apply', null, { timeout: 300000 })),
  /** 重启应用：后端返回后以退出码 75 结束，Tauri 外壳会重新拉起 App（更新靠这次重启生效）。 */
  updateRestart: () => http.post('/desktop/update/restart', null, { timeout: 8000 }),
  /** 修改本地素材目录：后端会先复制旧素材到新目录，旧目录保留。 */
  setStorageDir: (path: string) =>
    unwrap<StorageDirChange>(http.put('/desktop/storage/dir', { path }, { timeout: 300000 }))
}

export const settingApi = {
  read: <T>(scope: string) => unwrap<T>(http.get(`/settings/${scope}`)),
  save: <T>(scope: string, payload: unknown) => unwrap<T>(http.put(`/settings/${scope}`, payload))
}

/** 画布助手：把一句话交给已连接的文本模型，拿回一组待执行的画布动作。 */
export const agentApi = {
  chat: (payload: {
    canvasId: number
    message: string
    history: Array<{ role: string; content: string }>
    snapshot: { nodes: unknown[]; edges: unknown[]; selection: string[] }
  }) => unwrap<AgentChatResult>(http.post('/agent/chat', payload, { timeout: 120000 })),
  /** 通用文本补全（3D 导演台「AI 搭场景」等）：system + message → 文本 */
  complete: (payload: { system: string; message: string; modelKey?: string }) =>
    unwrap<{ reply: string; model: string }>(http.post('/agent/complete', payload, { timeout: 120000 }))
}

/** 插件中心：接口插件的安装、启停、配置、协议目录与离线试跑。 */
export const pluginApi = {
  list: () => unwrap<PluginView[]>(http.get('/plugins')),
  catalog: (capability?: string) =>
    unwrap<PluginProtocolView[]>(http.get('/plugins/catalog', { params: { capability } })),
  presets: () => unwrap<PluginPresetView[]>(http.get('/plugins/presets')),
  /** 插件自带的模型目录快照（聚创等服务商的公开模型清单）。 */
  models: (pluginId = 'tokengo-engine', capability?: string, refresh = false) =>
    unwrap<PluginModelItem[]>(http.get(`/plugins/${pluginId}/models`, { params: { capability, refresh } })),
  interfaces: (pluginId = 'tokengo-engine') =>
    unwrap<PluginInterfaceItem[]>(http.get(`/plugins/${pluginId}/interfaces`)),
  detail: (pluginId: string) => unwrap<PluginDetail>(http.get(`/plugins/${pluginId}`)),
  install: (payload: { manifest?: unknown; manifestText?: string; source?: string; origin?: string }) =>
    unwrap<PluginView>(http.post('/plugins/install', payload)),
  upload: (file: File) => {
    const form = new FormData()
    form.append('file', file)
    return unwrap<PluginView>(http.post('/plugins/upload', form, {
      headers: { 'Content-Type': 'multipart/form-data' }
    }))
  },
  activation: (pluginId: string, enabled: boolean) =>
    unwrap<PluginView>(http.put(`/plugins/${pluginId}/activation`, { enabled })),
  saveConfig: (pluginId: string, config: Record<string, unknown>) =>
    unwrap<PluginView>(http.put(`/plugins/${pluginId}/config`, { config })),
  remove: (pluginId: string) => http.delete(`/plugins/${pluginId}`),
  tryProtocol: (payload: {
    protocol: string
    baseUrl: string
    apiKey?: string
    model: string
    prompt: string
    capability?: string
    options?: Record<string, unknown>
  }) => unwrap<PluginTryResult>(http.post('/plugins/try', payload)),
  downloadPackage: (pluginId: string) =>
    http.get(`/plugins/${pluginId}/package`, { responseType: 'blob' })
}

export const diagnosticsApi = {
  get: () => unwrap<Diagnostics>(http.get('/diagnostics'))
}

export const storageApi = {
  /** 扫描素材目录，找出没有任何地方引用的孤儿文件（含云端）。 */
  cleanupPreview: () => unwrap<StorageCleanupPreview>(http.get('/storage/cleanup')),
  /** 执行清理：本地孤儿进回收站，云端无引用对象直接删。 */
  cleanupApply: (payload: { local: boolean; cloud: boolean; graceDays?: number }) =>
    unwrap<StorageCleanupApply>(http.post('/storage/cleanup', payload)),
  emptyTrash: () => unwrap<{ freedBytes: number }>(http.post('/storage/cleanup/trash')),
  clearThumbs: () => unwrap<{ freedBytes: number }>(http.post('/storage/cleanup/thumbs'))
}

export const jobApi = {
  create: (payload: Record<string, unknown>) => unwrap<JobView>(http.post('/jobs', payload)),
  get: (id: number) => unwrap<JobView>(http.get(`/jobs/${id}`)),
  list: (params: { status?: string; canvasId?: number; page?: number; size?: number }) =>
    unwrap<PageResult<JobView>>(http.get('/jobs', { params })),
  cancel: (id: number) => http.post(`/jobs/${id}/cancel`),
  /** 失败/中断任务：按上游任务号重新查询结果，成功则落盘并回填节点 */
  requery: (id: number) =>
    unwrap<{ status: string; assetId?: number; refilled?: boolean }>(http.post(`/jobs/${id}/requery`)),
  /** 清除已完成（成功/失败/取消）的任务记录，返回删除条数。 */
  clearFinished: (canvasId: number) => unwrap<{ removed: number }>(http.post('/jobs/clear', { canvasId }))
}

export const adminApi = {
  stats: () => unwrap<AdminStats>(http.get('/admin/stats')),
  users: (params: { keyword?: string; page?: number; size?: number }) =>
    unwrap<PageResult<Record<string, any>>>(http.get('/admin/users', { params })),
  setUserStatus: (id: number, status: number) => http.patch(`/admin/users/${id}/status`, { status }),
  jobs: (params: { status?: string; page?: number; size?: number }) =>
    unwrap<PageResult<Record<string, any>>>(http.get('/admin/jobs', { params }))
}

/** 上传文档后由后端抽出的正文：只回文本，不在服务器留文件。 */
export interface ExtractedText {
  name: string
  text: string
  chars: number
  truncated: boolean
  format: string
}

export const fileApi = {
  /** 剧本文档（txt / md / docx / doc / pdf）→ 纯文本 */
  extractText: (file: File) => {
    const form = new FormData()
    form.append('file', file)
    return unwrap<ExtractedText>(
      http.post('/files/extract-text', form, {
        headers: { 'Content-Type': 'multipart/form-data' },
        timeout: 300000
      })
    )
  }
}

export const skillApi = {
  market: (params: { keyword?: string; category?: string }) =>
    unwrap<SkillView[]>(http.get('/skills', { params })),
  mine: () => unwrap<MySkillView[]>(http.get('/skills/mine')),
  detail: (id: number, version?: string) =>
    unwrap<SkillDetail>(http.get(`/skills/${id}`, { params: { version } })),
  install: (id: number, version?: string) =>
    unwrap<SkillView>(http.post(`/skills/${id}/install`, { version })),
  setStatus: (id: number, status: number) => http.patch(`/skills/${id}/status`, { status }),
  rollback: (id: number, version: string) =>
    unwrap<MySkillView>(http.post(`/skills/${id}/rollback`, { version })),
  fork: (id: number) => unwrap<SkillView>(http.post(`/skills/${id}/fork`)),
  saveContent: (id: number, contentMd: string, changelog?: string) =>
    unwrap<SkillDetail>(http.put(`/skills/${id}/content`, { contentMd, changelog })),
  /** 导入本地 Markdown 技能：建成当前用户的私有技能并自动安装（默认同名覆盖为新版本）。 */
  importSkill: (payload: {
    name: string
    summary?: string
    category?: string
    version?: string
    contentMd: string
    updateIfExists?: boolean
  }) => unwrap<SkillView>(http.post('/skills/import', payload)),
  uninstall: (id: number) => http.delete(`/skills/${id}/install`)
}
