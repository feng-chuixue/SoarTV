<template>
  <div class="shell">
    <aside class="sidebar">
      <router-link to="/" class="logo">
        <svg viewBox="0 0 64 64" width="26" height="26">
          <path d="M14 44 L32 16 L50 44 Z" fill="none" stroke="#8b5cf6" stroke-width="4" stroke-linejoin="round" />
          <circle cx="32" cy="48" r="4" fill="#d6ff3f" />
        </svg>
        <span>SoarTV</span>
      </router-link>

      <nav class="nav">
        <router-link
          v-for="item in navItems"
          :key="item.to"
          :to="item.to"
          class="nav-item"
          :class="{ active: isActive(item.to) }"
        >
          <el-icon :size="17"><component :is="item.icon" /></el-icon>
          <span>{{ item.label }}</span>
        </router-link>
      </nav>

      <div class="sidebar-footer">
        <div class="user">
          <div class="avatar">{{ initials }}</div>
          <div class="meta">
            <strong>{{ auth.user?.nickname || auth.user?.username }}</strong>
            <span>{{ auth.isAdmin() ? '@' + auth.user?.username : '创作者' }}</span>
          </div>
          <el-dropdown trigger="click" @command="handleCommand" @visible-change="onMenuVisible">
            <button class="more">
              <el-icon><MoreFilled /></el-icon>
              <span v-if="updateAvailable" class="dot" />
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item v-if="isDesktop" command="update">
                  <el-icon style="margin-right: 6px"><Download /></el-icon>
                  {{ updateAvailable ? '重启更新' : '检查更新' }}
                  <span v-if="updateAvailable" class="dot" />
                </el-dropdown-item>
                <el-dropdown-item divided command="profile">个人中心</el-dropdown-item>
                <el-dropdown-item command="logout">退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </div>
    </aside>

    <main class="main">
      <router-view />
    </main>

    <!-- 热更新对话框：检查 → 确认 → 下载应用 → 刷新 -->
    <el-dialog v-model="updateDialog" title="重启更新" width="420px" :close-on-click-modal="updateState !== 'downloading' && updateState !== 'restarting'">
      <div v-if="updateState === 'checking'" class="update-body">
        <el-icon class="is-loading" :size="22"><Loading /></el-icon>
        <span>正在检查更新…</span>
      </div>
      <div v-else-if="updateState === 'ready' && updateInfo" class="update-body">
        <div class="ver"><span>当前版本</span><strong>{{ updateInfo.current }}</strong></div>
        <div class="ver"><span>最新版本</span><strong class="new">{{ updateInfo.latest }}</strong></div>
        <p v-if="updateInfo.notes" class="notes">{{ updateInfo.notes }}</p>
      </div>
      <div v-else-if="updateState === 'downloading'" class="update-body">
        <el-icon class="is-loading" :size="22"><Loading /></el-icon>
        <span>正在下载并应用更新，请稍候…</span>
      </div>
      <div v-else-if="updateState === 'restarting'" class="update-body">
        <el-icon class="is-loading" :size="22"><Loading /></el-icon>
        <span>更新已就绪，正在重启 SoarTV…</span>
      </div>
      <template #footer>
        <el-button v-if="updateState === 'ready'" @click="cancelUpdate">取消</el-button>
        <el-button v-if="updateState === 'ready'" type="primary" @click="applyUpdate">重启更新</el-button>
        <el-button v-else-if="updateState === 'downloading'" disabled>更新中…</el-button>
        <el-button v-else-if="updateState === 'restarting'" disabled>重启中…</el-button>
        <el-button v-else @click="updateDialog = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Collection, Connection, Download, Folder, HomeFilled, List, Loading, MoreFilled, Picture, Setting } from '@element-plus/icons-vue'
import { useAuthStore } from '@/stores/auth'
import { desktopApi, settingApi } from '@/api'
import { apiErrorMessage } from '@/api/http'
import type { UpdateCheck } from '@/api/types'

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()

const navItems = computed(() => {
  const items = [
    { to: '/', label: '首页', icon: HomeFilled },
    { to: '/projects', label: '项目库', icon: Folder },
    { to: '/assets', label: '资产', icon: Picture },
    { to: '/skills', label: '技能', icon: Collection },
    { to: '/plugins', label: '插件', icon: Connection },
    { to: '/settings', label: '设置', icon: Setting },
    { to: '/jobs', label: '任务中心', icon: List }
  ]
  if (auth.isAdmin()) {
    items.push({ to: '/admin', label: '管理后台', icon: List })
  }
  return items
})

function isActive(to: string) {
  if (to === '/') {
    return route.path === '/'
  }
  return route.path === to || route.path.startsWith(`${to}/`)
}

const initials = computed(() => (auth.user?.nickname || auth.user?.username || 'U').slice(0, 1).toUpperCase())

async function handleCommand(command: string) {
  if (command === 'logout') {
    await auth.logout()
    router.replace('/login')
  }
  if (command === 'update') {
    await checkUpdate()
  }
  if (command === 'profile') {
    router.push('/profile').catch(() => {})
  }
}

/* ---------- 热更新 ---------- */
const updateAvailable = ref(false)
const updateDialog = ref(false)
const updateState = ref<'checking' | 'ready' | 'downloading' | 'restarting' | 'latest'>('checking')
const updateInfo = ref<UpdateCheck | null>(null)
/** 用户点过「取消」的版本：同一版本在下次打开（含重启软件）时不再弹窗；发新版后重新提示 */
async function loadSkippedVersion(): Promise<string> {
  try {
    const data = await settingApi.read<{ skipVersion?: string }>('update')
    return data?.skipVersion || ''
  } catch {
    return ''
  }
}
async function cancelUpdate() {
  updateDialog.value = false
  if (updateInfo.value?.latest) {
    try {
      await settingApi.save('update', { skipVersion: updateInfo.value.latest })
    } catch {
      // 存储失败只影响“不再提示”，不影响使用
    }
  }
}
/** 只有桌面端（Tauri 壳）才提供 /api/desktop/* 接口，网页访问时隐藏更新入口 */
const isDesktop = ref(false)

onMounted(async () => {
  try {
    const info = await desktopApi.info()
    isDesktop.value = !!info.desktop
  } catch {
    isDesktop.value = false
  }
  if (!isDesktop.value) return
  // 打开 app 时检查更新：有新版本就弹窗提示，由用户确认后再更新。
  // 运行中的会话不受影响（这段只在打开/刷新时执行一次）。
  try {
    const r = await desktopApi.updateCheck()
    updateAvailable.value = r.updatable
    if (r.updatable && r.latest !== (await loadSkippedVersion())) {
      updateInfo.value = r
      updateState.value = 'ready'
      updateDialog.value = true
    }
  } catch {
    // 没网/清单未发布：静默忽略，不影响使用
  }
})

/** 打开用户菜单时顺手静默刷新一次：红点和可点状态始终跟最新清单一致。 */
async function onMenuVisible(visible: boolean) {
  if (!visible || !isDesktop.value) return
  try {
    const r = await desktopApi.updateCheck()
    updateAvailable.value = r.updatable
    if (r.updatable) updateInfo.value = r
  } catch {
    // 没网：保持现状，不打扰
  }
}

async function checkUpdate() {
  updateDialog.value = true
  updateState.value = 'checking'
  try {
    const r = await desktopApi.updateCheck()
    updateInfo.value = r
    if (r.updatable) {
      updateAvailable.value = true
      updateState.value = 'ready'
    } else {
      updateAvailable.value = false
      updateState.value = 'latest'
      ElMessage.success(`已是最新版本（${r.current}）`)
      updateDialog.value = false
    }
  } catch (e) {
    updateDialog.value = false
    ElMessage.error(apiErrorMessage(e) || '检查更新失败，请检查网络')
  }
}

async function applyUpdate() {
  if (!updateInfo.value) return
  updateState.value = 'downloading'
  try {
    const r = await desktopApi.updateApply()
    if (!r.applied) {
      updateState.value = 'ready'
      ElMessage.warning('更新未生效，请重试')
      return
    }
    updateAvailable.value = false
    if (r.backendUpdated) {
      ElMessage.success('前端与后端已更新，正在重启生效…')
    }
    // 等后端把生效目录切到新版本：重启后 Tauri 拉起的就是这份产物。
    for (let i = 0; i < 20; i++) {
      await new Promise((resolve) => setTimeout(resolve, 250))
      try {
        const current = await desktopApi.updateCurrent()
        if (current.version === r.version) {
          break
        }
      } catch {
        // 切换过程中偶发失败，继续等
      }
    }
    updateState.value = 'restarting'
    try {
      await desktopApi.updateRestart()
    } catch {
      // 旧版 App 没有重启接口：退回刷新，至少前端更新能生效
      ElMessage.warning('这版 App 不支持自动重启，正在刷新界面…')
      const url = new URL(window.location.href)
      url.searchParams.set('_v', String(Date.now()))
      window.location.replace(url.toString())
      return
    }
    // 后端已收到重启请求：300ms 后进程退出，Tauri 外壳重新拉起 App，页面会随之关闭。
    // 万一外壳没重启（旧包），兜底提示用户手动重开。
    window.setTimeout(() => {
      if (document.visibilityState === 'visible') {
        ElMessage.warning('如果窗口没有自动恢复，请手动重新打开 SoarTV')
      }
    }, 12000)
  } catch (e) {
    updateState.value = 'ready'
    ElMessage.error(apiErrorMessage(e) || '更新失败，请重试')
  }
}
</script>

<style scoped>
.shell {
  display: grid;
  grid-template-columns: 232px 1fr;
  height: 100%;
}

.sidebar {
  display: flex;
  flex-direction: column;
  padding: 20px 14px 14px;
  border-right: 1px solid var(--border);
  background: #0d0f13;
}

.logo {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 8px 22px;
  font-size: 17px;
  font-weight: 700;
  letter-spacing: 0.04em;
}

.nav {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 4px;
}

.nav-item {
  display: flex;
  align-items: center;
  gap: 11px;
  height: 40px;
  padding: 0 12px;
  border-radius: 10px;
  color: var(--muted);
  font-size: 14px;
  transition: background 0.15s ease, color 0.15s ease;
}

.nav-item:hover {
  background: var(--surface);
  color: var(--text);
}

.nav-item.active {
  background: var(--accent-soft);
  color: #cbb9ff;
  font-weight: 600;
}

.sidebar-footer {
  padding-top: 12px;
  border-top: 1px solid var(--border);
}

.user {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px;
  border-radius: 10px;
}

.avatar {
  display: grid;
  width: 34px;
  height: 34px;
  place-items: center;
  border-radius: 10px;
  background: linear-gradient(135deg, #8b5cf6, #5b3bb8);
  font-weight: 700;
}

.meta {
  display: flex;
  flex: 1;
  flex-direction: column;
  overflow: hidden;
}

.meta strong {
  overflow: hidden;
  font-size: 13.5px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.meta span {
  color: var(--muted);
  font-size: 11.5px;
}

.more {
  position: relative;
  border: none;
  background: transparent;
  color: var(--muted);
  cursor: pointer;
}

.more .dot {
  position: absolute;
  top: -1px;
  right: -3px;
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #f56c6c;
}

/* 「检查更新」菜单项里的同款红点，贴在这一项的右边 */
.el-dropdown-menu__item .dot {
  flex-shrink: 0;
  width: 7px;
  height: 7px;
  margin-left: auto;
  border-radius: 50%;
  background: #f56c6c;
}

/* 更新对话框 */
.update-body {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  padding: 6px 0 2px;
}

.update-body .ver {
  display: flex;
  justify-content: space-between;
  width: 100%;
  font-size: 14px;
}

.update-body .ver span {
  color: var(--muted);
}

.update-body .ver .new {
  color: #8b5cf6;
}

.update-body .notes {
  width: 100%;
  margin: 0;
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--surface, rgba(139, 92, 246, 0.06));
  font-size: 12.5px;
  line-height: 1.6;
  white-space: pre-wrap;
}

.main {
  overflow: auto;
  background: radial-gradient(circle at 80% 0%, rgba(139, 92, 246, 0.07), transparent 45%), var(--bg);
}
</style>
