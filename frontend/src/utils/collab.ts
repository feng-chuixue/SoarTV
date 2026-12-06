import { canvasApi } from '@/api'
import type { CollabTicket } from '@/api/types'

export type CollabStatus = 'connecting' | 'online' | 'offline'

/** 远端成员。cursor 是画布坐标（flow 坐标），渲染时再按本地缩放换算成屏幕位置。 */
export interface CollabPeer {
  clientId: string
  userId: number
  username: string
  nickname: string
  color: string
  role: string
  cursor?: { x: number; y: number } | null
  selection: string[]
}

/** 服务端广播的节点状态：生成开始 / 进度 / 完成 / 失败 / 取消。 */
export interface CollabNodeState {
  nodeKey: string
  status?: string
  progress?: number
  data?: Record<string, unknown>
  by?: number
}

export interface CollabHandlers {
  onStatus?: (status: CollabStatus) => void
  onPeers?: (peers: CollabPeer[], self: CollabPeer | null) => void
  onOp?: (op: CollabOp, from: string) => void
  onNodeState?: (state: CollabNodeState) => void
  onSaved?: (version: number, by: number, nodeCount: number) => void
  /** 每次进房成功（首次连接 / 断线重连）都会调一次：用于补发断线期间的本地改动 */
  onJoined?: () => void
  /** 别的成员进房：用于在线端先把本地未保存改动落库推云，别让对方拉到旧数据 */
  onPeerJoined?: (peer: CollabPeer) => void
  /** 服务端没能补发（离线太久），本地要么重新拉整图，要么继续用当前内存里的图 */
  onResync?: () => void
  onEvicted?: (message: string) => void
}

/** 节点级增量：只带变了的字段，避免“拖一下就把整张图发一遍”。 */
export type CollabOp =
  | { k: 'node.add'; id: string; node: unknown }
  | { k: 'node.remove'; id: string }
  | { k: 'node.patch'; id: string; pos?: { x: number; y: number }; size?: { w: number; h: number }; data?: Record<string, unknown> }
  | { k: 'edge.add'; id: string; edge: unknown }
  | { k: 'edge.remove'; id: string }
  /** 协作者播放失败时请求素材方上云（素材方收到后自动上传并回写 URL） */
  | { k: 'need-publish'; id: string }

const PING_INTERVAL = 20000
const SILENCE_LIMIT = 55000
const RETRY_STEPS = [800, 1600, 3200, 6000, 10000, 15000]

function newClientId() {
  const key = 'soartv.collab.client'
  const cached = sessionStorage.getItem(key)
  if (cached) {
    return cached
  }
  const id = `c-${Math.random().toString(36).slice(2, 10)}${Date.now().toString(36)}`
  sessionStorage.setItem(key, id)
  return id
}

/**
 * 画布实时协同客户端：一条同源 WebSocket，负责在线状态、光标、节点级增量。
 *
 * 刻意做得“哑”一点——它不维护文档、不管冲突，只把本地算出来的 op 发出去、
 * 把远端的 op 交给页面应用。真正的真相仍由 REST 快照（带 version）保存，
 * 所以中继挂了最坏情况只是“不同步”，不会丢数据。
 */
export class CanvasCollab {
  readonly clientId = newClientId()

  private ws: WebSocket | null = null
  private stopped = true
  private attempt = 0
  private retryTimer: ReturnType<typeof setTimeout> | null = null
  private pingTimer: ReturnType<typeof setInterval> | null = null
  private lastSeenAt = 0
  private lastPresenceAt = 0
  /** 已应用到的服务端 seq：既用于重连 since，也用于丢弃重复/乱序的旧 op。 */
  private appliedSeq = 0
  /** seq 有缺口时先暂存的 op，等补齐或超时后再按序应用。 */
  private pendingOps = new Map<number, { op: CollabOp; from: string }>()
  private pendingTimer: ReturnType<typeof setTimeout> | null = null
  private self: CollabPeer | null = null
  private peers = new Map<string, CollabPeer>()
  private statusValue: CollabStatus = 'offline'
  private roleValue = 'EDITOR'

  constructor(private readonly canvasId: number, private readonly handlers: CollabHandlers = {}) {}

  get status() {
    return this.statusValue
  }

  get role() {
    return this.roleValue
  }

  get canSendOps() {
    return this.roleValue !== 'VIEWER'
  }

  /** 连接是否真的可用：断线期间产生的差异要留着，不能当成已同步。 */
  get isOpen() {
    return !!this.ws && this.ws.readyState === WebSocket.OPEN
  }

  start() {
    if (!this.stopped) {
      return
    }
    this.stopped = false
    this.attempt = 0
    void this.open()
  }

  stop() {
    this.stopped = true
    this.clearTimers()
    const ws = this.ws
    this.ws = null
    if (ws) {
      try {
        ws.close(1000, 'leave')
      } catch {
        // 已经关了
      }
    }
    this.peers.clear()
    this.self = null
    this.appliedSeq = 0
    this.clearPendingOps()
    this.emitPeers()
    this.setStatus('offline')
  }

  /** 发送一次编辑操作；连不上就直接丢，反正 900ms 后还有整图快照兜底。 */
  send(op: CollabOp) {
    const ws = this.ws
    if (!ws || ws.readyState !== WebSocket.OPEN) {
      return false
    }
    ws.send(JSON.stringify({ t: 'op', op }))
    return true
  }

  /** 光标 / 选区。80ms 节流，比鼠标移动频率低一个量级；force 用于选区变化这种必须立刻可见的场景。 */
  presence(cursor: { x: number; y: number } | null, selection: string[], force = false) {
    const ws = this.ws
    if (!ws || ws.readyState !== WebSocket.OPEN) {
      return
    }
    const now = Date.now()
    if (!force && now - this.lastPresenceAt < 80) {
      return
    }
    this.lastPresenceAt = now
    ws.send(JSON.stringify({ t: 'presence', cursor, selection }))
  }

  private async open() {
    if (this.stopped) {
      return
    }
    this.setStatus('connecting')
    let ticket: CollabTicket
    try {
      ticket = await canvasApi.collabTicket(this.canvasId)
    } catch {
      this.scheduleRetry()
      return
    }
    if (this.stopped) {
      return
    }
    this.roleValue = ticket.role
    this.self = {
      clientId: this.clientId,
      userId: ticket.self.userId,
      username: ticket.self.username,
      nickname: ticket.self.nickname,
      color: ticket.self.color,
      role: ticket.role,
      cursor: null,
      selection: []
    }
    const scheme = location.protocol === 'https:' ? 'wss' : 'ws'
    const url =
      `${scheme}://${location.host}/ws/canvas/${this.canvasId}` +
      `?ticket=${encodeURIComponent(ticket.ticket)}&client=${encodeURIComponent(this.clientId)}&since=${this.appliedSeq}`
    const ws = new WebSocket(url)
    this.ws = ws
    ws.onmessage = (event) => this.onMessage(event)
    ws.onopen = () => {
      this.attempt = 0
      this.lastSeenAt = Date.now()
      this.startHeartbeat()
      this.setStatus('online')
    }
    ws.onclose = () => {
      if (this.ws === ws) {
        this.ws = null
      }
      this.clearTimers()
      if (!this.stopped) {
        this.setStatus('offline')
        this.scheduleRetry()
      }
    }
    ws.onerror = () => {
      // onclose 会紧跟着来，这里不用重复处理
    }
  }

  private onMessage(event: MessageEvent) {
    this.lastSeenAt = Date.now()
    let payload: any
    try {
      payload = JSON.parse(String(event.data))
    } catch {
      return
    }
    switch (payload?.t) {
      case 'welcome': {
        this.peers.clear()
        for (const peer of payload.peers ?? []) {
          this.peers.set(peer.clientId, normalizePeer(peer))
        }
        const serverSeq = Number(payload.seq) || 0
        // 服务端 seq 回退＝服务端重启或房间被回收后重建：旧 seq 空间作废，
        // 不能再 Math.max 留住大值（那样重连永远带超大 since，既不补发也不 resync）。
        const regressed = serverSeq < this.appliedSeq
        // 只有「首次进房」和「整图对齐」才把游标直接推到服务端 seq。
        // 断线重连（带 since 进来、服务端会紧接着补发 since+1..serverSeq）绝对不能提前推：
        // 一旦推上去，补发的 op 会被当成「已应用」丢掉，断线期间别人的编辑就永久缺失。
        if (this.appliedSeq === 0 || regressed || payload.resync) {
          this.appliedSeq = serverSeq
        }
        this.clearPendingOps()
        this.roleValue = payload.role || this.roleValue
        this.emitPeers()
        // 每次进房（首次连接 / 断线重连）都通知一次：页面据此补发断线期间的本地差异
        this.handlers.onJoined?.()
        if (payload.resync || regressed) {
          this.handlers.onResync?.()
        }
        break
      }
      case 'join':
        if (payload.user?.clientId) {
          const peer = normalizePeer(payload.user)
          this.peers.set(peer.clientId, peer)
          this.emitPeers()
          if (peer.clientId !== this.clientId) {
            this.handlers.onPeerJoined?.(peer)
          }
        }
        break
      case 'leave':
        if (payload.clientId && this.peers.delete(payload.clientId)) {
          this.emitPeers()
        }
        break
      case 'presence': {
        let peer: CollabPeer | undefined = this.peers.get(payload.clientId)
        if (!peer) {
          // 没收到过 join（重连/加入顺序）也要能画远端光标：按 presence 里的成员信息补一个
          const user = payload.user && typeof payload.user === 'object' ? payload.user as Record<string, unknown> : {}
          peer = {
            clientId: payload.clientId,
            userId: Number(payload.userId ?? user.userId ?? 0),
            username: String(user.username ?? ''),
            nickname: String(user.nickname ?? user.username ?? '协同成员'),
            color: String(user.color ?? '#7cc98d'),
            role: String(user.role ?? ''),
            cursor: null,
            selection: []
          }
          this.peers.set(payload.clientId, peer)
        }
        if (peer) {
          peer.cursor = payload.cursor ?? null
          peer.selection = Array.isArray(payload.selection) ? payload.selection : []
          this.emitPeers()
        }
        break
      }
      case 'op': {
        const seq = Number(payload.seq) || 0
        const from = String(payload.from ?? '')
        if (!payload.op) {
          break
        }
        // 重复投递（replay 与实时广播交错）或已经应用过：丢弃，避免旧值覆盖新值
        if (seq > 0 && seq <= this.appliedSeq) {
          break
        }
        // 有缺口：先暂存，等缺失的 op 补到；超时仍未补齐就直接应用并请求整图对齐
        if (seq > 0 && this.appliedSeq > 0 && seq > this.appliedSeq + 1) {
          this.pendingOps.set(seq, { op: payload.op as CollabOp, from })
          this.schedulePendingFlush()
          break
        }
        this.applyOp(seq, payload.op as CollabOp, from)
        break
      }
      case 'node': {
        const nodeKey = String(payload.nodeKey ?? '')
        if (!nodeKey) {
          return
        }
        this.handlers.onNodeState?.({
          nodeKey,
          status: payload.status ? String(payload.status) : undefined,
          progress: typeof payload.progress === 'number' ? payload.progress : undefined,
          data: payload.data && typeof payload.data === 'object' ? payload.data : undefined,
          by: Number(payload.by) || undefined
        })
        break
      }
      case 'saved':
        this.handlers.onSaved?.(Number(payload.version) || 0, Number(payload.by) || 0,
          Number(payload.nodeCount) || 0)
        break
      case 'evicted':
        this.handlers.onEvicted?.(String(payload.message ?? '你已不在这个项目里'))
        this.stop()
        break
      default:
        break
    }
  }

  private startHeartbeat() {
    this.clearHeartbeat()
    this.pingTimer = setInterval(() => {
      const ws = this.ws
      if (!ws || ws.readyState !== WebSocket.OPEN) {
        return
      }
      if (Date.now() - this.lastSeenAt > SILENCE_LIMIT) {
        // 半开连接：主动关掉走重连，比等 TCP 超时快得多
        try {
          ws.close()
        } catch {
          // 忽略
        }
        return
      }
      ws.send(JSON.stringify({ t: 'ping' }))
    }, PING_INTERVAL)
  }

  private scheduleRetry() {
    if (this.stopped || this.retryTimer) {
      return
    }
    const delay = RETRY_STEPS[Math.min(this.attempt, RETRY_STEPS.length - 1)]
    this.attempt += 1
    this.retryTimer = setTimeout(() => {
      this.retryTimer = null
      void this.open()
    }, delay)
  }

  private clearHeartbeat() {
    if (this.pingTimer) {
      clearInterval(this.pingTimer)
      this.pingTimer = null
    }
  }

  private clearTimers() {
    this.clearHeartbeat()
    if (this.retryTimer) {
      clearTimeout(this.retryTimer)
      this.retryTimer = null
    }
  }

  /** 应用一条 op，并按 seq 把暂存区里已经接上的依次放出来。 */
  private applyOp(seq: number, op: CollabOp, from: string) {
    if (seq > 0) {
      this.appliedSeq = seq
    }
    this.handlers.onOp?.(op, from)
    while (true) {
      const next = this.pendingOps.get(this.appliedSeq + 1)
      if (!next) {
        break
      }
      this.pendingOps.delete(this.appliedSeq + 1)
      this.appliedSeq += 1
      this.handlers.onOp?.(next.op, next.from)
    }
  }

  /** 缺口等待窗口：服务端补发通常几十毫秒内到；400ms 还不够就不等了。 */
  private schedulePendingFlush() {
    if (this.pendingTimer) {
      return
    }
    this.pendingTimer = setTimeout(() => {
      this.pendingTimer = null
      if (!this.pendingOps.size) {
        return
      }
      // 缺口一直补不上（服务端历史被裁 / 真丢包）：把最小的先应用，避免整个房间卡住，
      // 同时请求一次整图对齐把缺口补齐。
      const smallest = Math.min(...this.pendingOps.keys())
      const entry = this.pendingOps.get(smallest)
      this.pendingOps.delete(smallest)
      if (entry) {
        this.applyOp(smallest, entry.op, entry.from)
      }
      this.handlers.onResync?.()
    }, 400)
  }

  private clearPendingOps() {
    this.pendingOps.clear()
    if (this.pendingTimer) {
      clearTimeout(this.pendingTimer)
      this.pendingTimer = null
    }
  }

  private emitPeers() {
    this.handlers.onPeers?.([...this.peers.values()], this.self)
  }

  private setStatus(status: CollabStatus) {
    if (this.statusValue === status) {
      return
    }
    this.statusValue = status
    this.handlers.onStatus?.(status)
  }
}

function normalizePeer(raw: any): CollabPeer {
  return {
    clientId: String(raw.clientId ?? ''),
    userId: Number(raw.userId) || 0,
    username: String(raw.username ?? ''),
    nickname: String(raw.nickname || raw.username || '同伴'),
    color: String(raw.color || '#7c9cff'),
    role: String(raw.role || 'EDITOR'),
    cursor: raw.cursor ?? null,
    selection: Array.isArray(raw.selection) ? raw.selection : []
  }
}
