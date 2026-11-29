<template>
  <aside v-if="open" class="members" @pointerdown.stop>
    <header>
      <strong>协作成员</strong>
      <span class="count">{{ members.length }} 人</span>
      <button type="button" class="icon" title="刷新" @click="load">
        <el-icon :size="13"><Refresh /></el-icon>
      </button>
      <button type="button" class="icon" title="关闭" @click="open = false">
        <el-icon :size="13"><Close /></el-icon>
      </button>
    </header>

    <div v-if="isOwner" class="add">
      <input
        v-model="draftName"
        type="text"
        placeholder="输入同事的用户名"
        @keydown.enter.prevent="add"
      />
      <select v-model="draftRole">
        <option value="EDITOR">可编辑</option>
        <option value="VIEWER">只读</option>
      </select>
      <button type="button" class="primary" :disabled="busy || !draftName.trim()" @click="add">添加</button>
    </div>

    <div class="list">
      <article v-for="member in members" :key="member.userId" class="row">
        <span class="avatar">
          <img v-if="member.avatarUrl" :src="member.avatarUrl" alt="" />
          <template v-else>{{ initial(member) }}</template>
        </span>
        <div class="who">
          <p class="name">{{ member.nickname || member.username }}</p>
          <p class="sub">@{{ member.username }}</p>
        </div>

        <span v-if="member.role === 'OWNER'" class="tag owner">所有者</span>
        <select
          v-else-if="isOwner"
          class="role"
          :value="member.role"
          :disabled="busy"
          @change="changeRole(member, ($event.target as HTMLSelectElement).value)"
        >
          <option value="EDITOR">可编辑</option>
          <option value="VIEWER">只读</option>
        </select>
        <span v-else class="tag">{{ roleLabel(member.role) }}</span>

        <button
          v-if="isOwner && member.role !== 'OWNER'"
          type="button"
          class="remove"
          title="移除成员"
          :disabled="busy"
          @click="removeMember(member)"
        >
          <el-icon :size="12"><Close /></el-icon>
        </button>
      </article>

      <p v-if="!loading && members.length === 0" class="empty">还没有共享给任何人</p>
    </div>

    <p class="hint">
      <template v-if="isOwner">只有你能邀请或移除成员。编辑者改画布，只读成员只能看。</template>
      <template v-else>你当前的权限是「{{ roleLabel(role) }}」，只有项目所有者能调整成员。</template>
    </p>
  </aside>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Close, Refresh } from '@element-plus/icons-vue'
import { projectApi } from '@/api'
import { apiErrorMessage } from '@/api/http'
import type { ProjectMemberView } from '@/api/types'

const props = defineProps<{
  projectId: number | null
  role: string
}>()

const open = defineModel<boolean>({ default: false })

const members = ref<ProjectMemberView[]>([])
const loading = ref(false)
const busy = ref(false)
const draftName = ref('')
const draftRole = ref('EDITOR')

const isOwner = computed(() => props.role === 'OWNER')

const ROLE_LABEL: Record<string, string> = {
  OWNER: '所有者',
  EDITOR: '可编辑',
  VIEWER: '只读'
}

function roleLabel(role: string) {
  return ROLE_LABEL[role] ?? role
}

function initial(member: ProjectMemberView) {
  return (member.nickname || member.username || '?').slice(0, 1).toUpperCase()
}

async function load() {
  if (!props.projectId) {
    return
  }
  loading.value = true
  try {
    members.value = await projectApi.members(props.projectId)
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    loading.value = false
  }
}

watch(
  () => [open.value, props.projectId] as const,
  ([visible]) => {
    if (visible) {
      void load()
    }
  },
  { immediate: true }
)

async function add() {
  if (!props.projectId || !draftName.value.trim() || busy.value) {
    return
  }
  busy.value = true
  try {
    await projectApi.addMember(props.projectId, draftName.value.trim(), draftRole.value)
    draftName.value = ''
    ElMessage.success('已添加到项目')
    await load()
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    busy.value = false
  }
}

async function changeRole(member: ProjectMemberView, role: string) {
  if (!props.projectId || member.role === role) {
    return
  }
  busy.value = true
  try {
    await projectApi.updateMemberRole(props.projectId, member.userId, role)
    member.role = role
    ElMessage.success(`已改为${roleLabel(role)}`)
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
    await load()
  } finally {
    busy.value = false
  }
}

async function removeMember(member: ProjectMemberView) {
  if (!props.projectId) {
    return
  }
  try {
    await ElMessageBox.confirm(
      `移除「${member.nickname || member.username}」后，对方将看不到这个项目。`,
      '移除成员',
      { type: 'warning', confirmButtonText: '移除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  busy.value = true
  try {
    await projectApi.removeMember(props.projectId, member.userId)
    members.value = members.value.filter((item) => item.userId !== member.userId)
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    busy.value = false
  }
}
</script>

<style scoped>
.members {
  position: absolute;
  top: 104px;
  right: 14px;
  z-index: 15;
  display: flex;
  width: 348px;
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

.add {
  display: flex;
  gap: 6px;
  padding: 10px;
  border-bottom: 1px solid var(--cv-divider);
}

.add input {
  flex: 1;
  min-width: 0;
  height: 28px;
  padding: 0 8px;
  border: 1px solid var(--cv-node-border);
  border-radius: 7px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font-size: 12px;
  outline: none;
}

.add input:focus {
  border-color: var(--cv-accent-line);
}

.add select,
.role {
  height: 28px;
  padding: 0 4px;
  border: 1px solid var(--cv-node-border);
  border-radius: 7px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font-size: 11.5px;
  outline: none;
  cursor: pointer;
}

.role {
  height: 24px;
}

.add button.primary {
  height: 28px;
  padding: 0 10px;
  border: 1px solid transparent;
  border-radius: 7px;
  background: var(--cv-primary);
  color: var(--cv-primary-text);
  font-size: 12px;
  cursor: pointer;
}

.add button.primary:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.list {
  max-height: 300px;
  overflow: auto;
  padding: 4px;
}

.row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 6px;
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
  min-width: 0;
  flex: 1;
}

.name {
  overflow: hidden;
  margin: 0;
  font-size: 12px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sub {
  margin: 1px 0 0;
  color: var(--cv-faint);
  font-size: 10.5px;
}

.tag {
  padding: 2px 7px;
  border: 1px solid var(--cv-node-border);
  border-radius: 999px;
  color: var(--cv-muted);
  font-size: 10px;
}

.tag.owner {
  border-color: var(--cv-accent-line);
  color: var(--cv-accent);
}

.remove {
  display: grid;
  width: 20px;
  height: 20px;
  place-items: center;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--cv-faint);
  cursor: pointer;
}

.remove:hover {
  background: rgba(255, 107, 87, 0.18);
  color: #ff8b78;
}

.empty {
  margin: 18px 0;
  color: var(--cv-faint);
  font-size: 11.5px;
  text-align: center;
}

.hint {
  margin: 0;
  padding: 8px 10px 10px;
  border-top: 1px solid var(--cv-divider);
  color: var(--cv-faint);
  font-size: 10.5px;
  line-height: 1.5;
}
</style>
