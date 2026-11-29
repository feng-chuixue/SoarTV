<template>
  <aside v-if="open" class="collab-panel" @pointerdown.stop>
    <header>
      <strong>协作成员</strong>
      <span class="count">
        {{ state.members.length }} 人
        <template v-if="state.isOwner && state.pending.length">· {{ state.pending.length }} 条待审</template>
      </span>
      <button type="button" class="icon" title="刷新" @click="load(true)">
        <el-icon :size="13"><Refresh /></el-icon>
      </button>
      <button type="button" class="icon" title="关闭" @click="open = false">
        <el-icon :size="13"><Close /></el-icon>
      </button>
    </header>

    <p v-if="error" class="error">{{ error }}</p>

    <div v-if="state.isOwner" class="invite">
      <div class="invite-head">
        <span>邀请码</span>
        <button v-if="state.inviteCode" type="button" class="link" @click="copyCode">复制</button>
      </div>
      <code class="code">{{ state.inviteCode || '还没有邀请码' }}</code>
      <p class="tip">同事凭邀请码提交申请，你在下面点「批准」后才会进入协作。</p>
    </div>

    <div v-if="state.isOwner && state.pending.length" class="pending">
      <p class="sec">加入申请<em>{{ state.pending.length }}</em></p>
      <article v-for="req in state.pending" :key="req.id" class="row">
        <span class="avatar">
          <img v-if="req.avatarUrl" :src="req.avatarUrl" alt="" />
          <template v-else>{{ initial(req.nickname || req.username) }}</template>
        </span>
        <div class="who">
          <p class="name">{{ req.nickname || req.username }}</p>
          <p class="sub">@{{ req.username }} · 申请{{ roleLabel(req.role) }}</p>
        </div>
        <button type="button" class="ok" :disabled="busy" @click="decide(req, true)">批准</button>
        <button type="button" class="no" :disabled="busy" @click="decide(req, false)">拒绝</button>
      </article>
    </div>

    <div class="list">
      <p class="sec">成员</p>
      <article v-for="member in state.members" :key="member.userId" class="row">
        <span class="avatar">
          <img v-if="member.avatarUrl" :src="member.avatarUrl" alt="" />
          <template v-else>{{ initial(member.nickname || member.username) }}</template>
        </span>
        <div class="who">
          <p class="name">{{ member.nickname || member.username }}</p>
          <p class="sub">@{{ member.username }}</p>
        </div>
        <span v-if="member.role === 'OWNER'" class="tag owner">所有者</span>
        <span v-else class="tag">{{ roleLabel(member.role) }}</span>
        <button
          v-if="state.isOwner && member.role !== 'OWNER'"
          type="button"
          class="remove"
          title="移出协作"
          :disabled="busy"
          @click="kick(member)"
        >
          <el-icon :size="12"><Close /></el-icon>
        </button>
      </article>
      <p v-if="!loading && state.members.length === 0" class="empty">还没有成员</p>
    </div>

    <div class="sync-box">
      <div class="sync-head">
        <span>画布同步</span>
        <div class="sync-actions">
          <button type="button" class="sync-btn" :disabled="syncActive" @click="resync">
            {{ syncActive ? '同步中…' : '重新同步' }}
          </button>
          <button type="button" class="sync-btn" :disabled="syncActive" @click="emit('merge-cloud')">
            云端对齐
          </button>
          <button type="button" class="sync-btn" :disabled="publishing" @click="emit('publish-assets')">
            {{ publishing ? '上云中…' : '素材上云' }}
          </button>
        </div>
      </div>
      <div v-if="syncActive" class="sync-progress">
        <div class="sync-bar"><i :style="{ width: `${Math.max(4, syncPercent ?? 0)}%` }" /></div>
        <p class="sync-phase">{{ syncPhase || '处理中' }} · {{ syncPercent ?? 0 }}%</p>
      </div>
      <p v-else class="sync-tip">「素材上云」把本地文件传到云存储并替换节点里的本机地址；「重新同步」对齐本机服务端；「云端对齐」把云端快照与本地按节点取并集：缺失的节点补进来，已上云的新产物会把旧媒体地址换成云端地址（位置、标题、提示词保持本地），本地没有的云端素材会在后台补下载。</p>
    </div>

    <p class="hint">
      <template v-if="state.isOwner">只有你能审批加入申请、移除成员；编辑者改画布，只读成员只能看。</template>
      <template v-else>你当前的云端权限是「{{ roleLabel(myRole) }}」，成员与权限由项目所有者管理。</template>
    </p>
  </aside>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Close, Refresh } from '@element-plus/icons-vue'
import { desktopApi } from '@/api'
import { apiErrorMessage } from '@/api/http'
import type { CloudCollabMember, CloudCollabState, CloudJoinRequest } from '@/api/types'

const props = defineProps<{
  projectId: number | null
  syncActive?: boolean
  syncPhase?: string
  syncPercent?: number
  /** 素材上云进行中 */
  publishing?: boolean
}>()
const open = defineModel<boolean>({ default: false })
const emit = defineEmits<{
  (e: 'update:pending-count', count: number): void
  (e: 'resync'): void
  (e: 'merge-cloud'): void
  (e: 'publish-assets'): void
}>()

function resync() {
  if (props.syncActive) {
    return
  }
  emit('resync')
}

/** 面板数据；接口没返回时保持空壳，避免模板里到处判空。 */
const state = reactive<CloudCollabState>({
  configured: false,
  cloudProjectId: null,
  isOwner: false,
  myRole: null,
  inviteCode: null,
  inviteRole: null,
  members: [],
  pending: []
})

const loading = ref(false)
const busy = ref(false)
const error = ref('')

const ROLE_LABEL: Record<string, string> = {
  OWNER: '所有者',
  EDITOR: '可编辑',
  VIEWER: '只读',
  MEMBER: '成员'
}

function roleLabel(role: string) {
  return ROLE_LABEL[role] ?? role
}

function initial(text?: string | null) {
  return (text || '?').slice(0, 1).toUpperCase()
}

/** 自己在云端项目里的角色（后端按云端账号在成员表里匹配回填）。 */
const myRole = computed(() => state.myRole || 'MEMBER')

function apply(next: CloudCollabState) {
  state.configured = next.configured
  state.cloudProjectId = next.cloudProjectId
  state.isOwner = next.isOwner
  state.myRole = next.myRole ?? null
  state.inviteCode = next.inviteCode
  state.inviteRole = next.inviteRole
  state.members = next.members ?? []
  state.pending = next.pending ?? []
  emit('update:pending-count', state.pending.length)
}

async function load(showToast = false) {
  if (!props.projectId) {
    return
  }
  if (showToast) {
    loading.value = true
  }
  try {
    apply(await desktopApi.cloudCollab(props.projectId))
    error.value = ''
  } catch (e) {
    const message = apiErrorMessage(e)
    // 被移出后云端会 403：换成能看懂的提示，而不是一条原始接口错误
    error.value = /403|无权访问/.test(message) ? '你已被移出这个协作项目，如需继续协作请让创建者重新批准' : message
  } finally {
    loading.value = false
  }
}

let timer: ReturnType<typeof setInterval> | null = null
function startPolling() {
  stopPolling()
  // 面板开着时轮询：别人提交的申请 / 成员变化能很快反映出来
  timer = setInterval(() => void load(false), 5000)
}
function stopPolling() {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
}

watch(
  () => [open.value, props.projectId] as const,
  ([visible]) => {
    if (visible) {
      void load(true)
      startPolling()
    } else {
      stopPolling()
    }
  },
  { immediate: true }
)

onBeforeUnmount(stopPolling)

async function copyCode() {
  if (!state.inviteCode) {
    return
  }
  try {
    await navigator.clipboard.writeText(state.inviteCode)
    ElMessage.success('邀请码已复制')
  } catch {
    ElMessage.info(`邀请码：${state.inviteCode}`)
  }
}

async function decide(req: CloudJoinRequest, approve: boolean) {
  if (busy.value) {
    return
  }
  busy.value = true
  try {
    await desktopApi.cloudDecideJoinRequest(req.id, approve)
    ElMessage.success(approve ? `已让「${req.nickname || req.username}」加入协作` : '已拒绝申请')
    await load(false)
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    busy.value = false
  }
}

async function kick(member: CloudCollabMember) {
  if (!props.projectId || busy.value) {
    return
  }
  try {
    await ElMessageBox.confirm(
      `把「${member.nickname || member.username}」移出协作后，对方会立刻断开，看不到这个项目。`,
      '移出协作',
      { type: 'warning', confirmButtonText: '移出', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  busy.value = true
  try {
    await desktopApi.cloudRemoveMember(props.projectId, member.userId)
    ElMessage.success('已移出协作')
    await load(false)
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    busy.value = false
  }
}
</script>

<style scoped>
.collab-panel {
  position: absolute;
  top: 104px;
  right: 14px;
  z-index: 15;
  display: flex;
  width: 352px;
  flex-direction: column;
  border: 1px solid var(--cv-node-border);
  border-radius: 14px;
  background: var(--cv-popover);
  box-shadow: 0 18px 44px rgba(0, 0, 0, 0.44);
  backdrop-filter: blur(18px);
  color: var(--cv-text);
}

header {
  display: flex;
  align-items: center;
  gap: 7px;
  height: 38px;
  padding: 0 10px;
  border-bottom: 1px solid var(--cv-divider);
}

header strong {
  font-size: 12px;
}

.count {
  flex: 1;
  color: var(--cv-faint);
  font-size: 10.5px;
}

.icon {
  display: grid;
  width: 22px;
  height: 22px;
  place-items: center;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--cv-muted);
  cursor: pointer;
}

.icon:hover {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.error {
  margin: 8px 10px 0;
  padding: 6px 8px;
  border-radius: 7px;
  background: rgba(248, 113, 113, 0.12);
  color: #ff9b9b;
  font-size: 11.5px;
}

.invite {
  padding: 10px;
  border-bottom: 1px solid var(--cv-divider);
}

.invite-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  color: var(--cv-muted);
  font-size: 11px;
}

.invite-head .link {
  border: 0;
  background: transparent;
  color: var(--cv-accent, #4fd1d6);
  font-size: 11px;
  cursor: pointer;
}

.code {
  display: block;
  margin: 6px 0 4px;
  padding: 8px 10px;
  border: 1px dashed var(--cv-node-border);
  border-radius: 8px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font-family: inherit;
  font-size: 15px;
  letter-spacing: 0.16em;
  text-align: center;
}

.tip {
  margin: 4px 0 0;
  color: var(--cv-faint);
  font-size: 10.5px;
  line-height: 1.5;
}

.pending {
  padding: 8px 6px 4px;
  border-bottom: 1px solid var(--cv-divider);
  background: rgba(79, 209, 214, 0.05);
}

.sec {
  margin: 0 0 2px;
  padding: 4px 6px;
  color: var(--cv-faint);
  font-size: 10.5px;
  font-weight: 600;
}

.sec em {
  margin-left: 6px;
  padding: 0 5px;
  border-radius: 8px;
  background: rgba(248, 113, 113, 0.18);
  color: #ff9b9b;
  font-size: 10px;
  font-style: normal;
}

.list {
  max-height: 280px;
  overflow: auto;
  padding: 4px;
}

.row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px;
  border-radius: 9px;
}

.row:hover {
  background: var(--cv-surface-2);
}

.avatar {
  display: grid;
  width: 26px;
  height: 26px;
  flex: none;
  place-items: center;
  overflow: hidden;
  border-radius: 50%;
  background: var(--cv-accent-soft);
  color: var(--cv-text);
  font-size: 11px;
  font-weight: 600;
}

.avatar img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.who {
  flex: 1;
  min-width: 0;
}

.name {
  margin: 0;
  overflow: hidden;
  color: var(--cv-text);
  font-size: 12px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sub {
  margin: 1px 0 0;
  overflow: hidden;
  color: var(--cv-faint);
  font-size: 10px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tag {
  flex: none;
  padding: 1px 6px;
  border-radius: 5px;
  background: var(--cv-surface-3);
  color: var(--cv-muted);
  font-size: 10px;
}

.tag.owner {
  background: var(--cv-accent-soft);
  color: var(--cv-text);
}

.ok,
.no {
  flex: none;
  height: 24px;
  padding: 0 8px;
  border: 1px solid transparent;
  border-radius: 6px;
  font-size: 11px;
  cursor: pointer;
}

.ok {
  background: var(--cv-primary);
  color: var(--cv-primary-text);
}

.no {
  border-color: var(--cv-node-border);
  background: transparent;
  color: var(--cv-muted);
}

.no:hover {
  color: var(--cv-text);
}

.ok:disabled,
.no:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.remove {
  display: grid;
  width: 22px;
  height: 22px;
  flex: none;
  place-items: center;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--cv-faint);
  cursor: pointer;
}

.remove:hover {
  background: rgba(248, 113, 113, 0.14);
  color: #ff9b9b;
}

.empty {
  margin: 6px;
  color: var(--cv-faint);
  font-size: 11px;
}

.hint {
  margin: 0;
  padding: 8px 10px 10px;
  border-top: 1px solid var(--cv-divider);
  color: var(--cv-faint);
  font-size: 10.5px;
  line-height: 1.5;
}

/* 画布同步：怀疑 op 丢失时的手动兜底 */
.sync-box {
  margin: 0 10px 10px;
  padding: 9px 10px;
  border: 1px solid var(--cv-divider);
  border-radius: 9px;
  background: var(--cv-surface);
}

.sync-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  color: var(--cv-text);
  font-size: 11.5px;
}

.sync-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.sync-btn {
  height: 24px;
  padding: 0 10px;
  border: 1px solid var(--cv-node-border-hover);
  border-radius: 6px;
  background: transparent;
  color: var(--cv-text);
  font-size: 11px;
  cursor: pointer;
}

.sync-btn:hover:not(:disabled) {
  background: var(--cv-surface-3);
}

.sync-btn:disabled {
  opacity: 0.55;
  cursor: default;
}

.sync-tip {
  margin: 6px 0 0;
  color: var(--cv-faint);
  font-size: 10.5px;
  line-height: 1.5;
}

.sync-progress {
  margin-top: 7px;
}

.sync-bar {
  height: 4px;
  overflow: hidden;
  border-radius: 999px;
  background: var(--cv-surface-3);
}

.sync-bar i {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: var(--cv-accent);
  transition: width 0.18s ease;
}

.sync-phase {
  margin: 5px 0 0;
  color: var(--cv-faint);
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
}
</style>
