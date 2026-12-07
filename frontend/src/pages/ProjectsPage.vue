<template>
  <div class="page">
    <header class="page-head">
      <div>
        <h1>项目库</h1>
        <p class="muted">每个项目是一个创作现场，包含若干张画板。</p>
      </div>
      <div class="head-actions">
        <el-input
          v-model="keyword"
          placeholder="搜索项目…"
          clearable
          style="width: 220px"
          @keyup.enter="reload"
          @clear="reload"
        >
          <template #prefix><el-icon><Search /></el-icon></template>
        </el-input>
        <button class="btn-ghost" :disabled="importing" @click="pickImportFile">
          <el-icon><Upload /></el-icon>
          {{ importing ? '导入中…' : '导入画布' }}
        </button>
        <button class="btn-ghost" :disabled="importing" @click="pickImportBundle">
          <el-icon><FolderOpened /></el-icon>
          {{ importing ? '导入中…' : '导入画布包' }}
        </button>
        <button class="btn-ghost" :disabled="joining" @click="openJoinDialog">
          <el-icon><Link /></el-icon>
          {{ joining ? '加入中…' : '加入协作' }}
        </button>
        <button class="btn-primary" :disabled="creating" @click="createProject">
          <el-icon><Plus /></el-icon>
          {{ creating ? '创建中…' : '新建项目' }}
        </button>
        <input
          ref="importInput"
          type="file"
          accept=".json,.zip,application/json,application/zip"
          class="hidden-file"
          @change="onImportFile"
        />
        <input
          ref="bundleInput"
          type="file"
          webkitdirectory
          directory
          class="hidden-file"
          @change="onImportBundle"
        />
      </div>
    </header>

    <div v-if="pendingJoin" class="pending-join surface">
      <el-icon :size="15"><Clock /></el-icon>
      <span>
        「{{ pendingJoin.cloudProjectName || '协作项目' }}」的加入申请已提交，等待对方批准。
        批准后这里会自动出现项目。
      </span>
      <button class="btn-ghost small" :disabled="checkingJoin" @click="checkPendingJoin(true)">
        {{ checkingJoin ? '检查中…' : '检查状态' }}
      </button>
    </div>

    <div v-if="loading" class="grid">
      <div v-for="i in 6" :key="i" class="skeleton-card" />
    </div>

    <div v-else-if="projects.length === 0" class="empty-state surface">
      <el-icon :size="34"><FolderOpened /></el-icon>
      <p>还没有项目。新建一个，或从 JSON 备份恢复一张画布。</p>
      <div class="empty-actions">
        <button class="btn-ghost" :disabled="importing" @click="pickImportFile">
          {{ importing ? '导入中…' : '导入画布' }}
        </button>
        <button class="btn-ghost" :disabled="importing" @click="pickImportBundle">
          {{ importing ? '导入中…' : '导入画布包' }}
        </button>
        <button class="btn-ghost" :disabled="joining" @click="openJoinDialog">
          {{ joining ? '加入中…' : '加入协作' }}
        </button>
        <button class="btn-primary" :disabled="creating" @click="createProject">
          {{ creating ? '创建中…' : '新建项目' }}
        </button>
      </div>
    </div>

    <div v-else class="grid">
      <article
        v-for="project in projects"
        :key="project.id"
        class="project-card"
        @click="openProject(project)"
      >
        <div class="cover" :style="coverStyle(project)">
          <span v-if="isCloudProject(project)" class="share cloud" title="已绑定云端项目，改动会实时同步">
            {{ project.role === 'VIEWER' ? '云端 · 只读' : '云端协同' }}
          </span>
          <span v-else-if="isShared(project)" class="share">
            {{ project.role === 'VIEWER' ? '只读共享' : '协作中' }}
          </span>
          <span class="badge">{{ project.canvasCount }} 张画板</span>
        </div>
        <div class="body">
          <h3>{{ project.name }}</h3>
          <p class="muted">{{ project.description || '暂无描述' }}</p>
          <div class="foot">
            <span>{{ project.folder }}</span>
            <span>{{ fromNow(project.updatedAt) }}</span>
          </div>
        </div>
        <button v-if="isOwner(project)" class="delete" title="删除项目" @click.stop="removeProject(project)">
          <el-icon><Delete /></el-icon>
        </button>
      </article>
    </div>

    <el-dialog
      v-model="joinOpen"
      title="加入协作"
      width="min(92vw, 460px)"
      :close-on-click-modal="!joining"
      class="join-collab-dialog"
    >
      <p class="join-tip">输入同事发给你的邀请码，加入后会自动把对方的项目内容同步到本机。</p>
      <el-input
        v-model="joinCode"
        placeholder="例如 7K3M9QXZ"
        maxlength="32"
        size="large"
        :disabled="joining"
        @keyup.enter="doJoin"
      />
      <p v-if="joinError" class="join-error">{{ joinError }}</p>
      <template #footer>
        <div class="join-foot">
          <button class="btn-ghost" :disabled="joining" @click="joinOpen = false">取消</button>
          <button class="btn-primary" :disabled="joining || !joinCode.trim()" @click="doJoin">
            {{ joining ? '加入中…' : '加入' }}
          </button>
        </div>
      </template>
    </el-dialog>

    <div v-if="total > size" class="pager">
      <el-pagination
        layout="prev, pager, next"
        :total="total"
        :page-size="size"
        :current-page="page"
        background
        @current-change="onPageChange"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElLoading, ElMessage, ElMessageBox } from 'element-plus'
import { Clock, Delete, FolderOpened, Link, Plus, Search, Upload } from '@element-plus/icons-vue'
import dayjs from 'dayjs'
import relativeTime from 'dayjs/plugin/relativeTime'
import 'dayjs/locale/zh-cn'
import { desktopApi, projectApi } from '@/api'
import { apiErrorMessage } from '@/api/http'
import type { ProjectView } from '@/api/types'
import { importCanvasFromFile, importInfiniteCanvasBundle } from '@/utils/canvasFile'

dayjs.extend(relativeTime)
dayjs.locale('zh-cn')

const router = useRouter()
const projects = ref<ProjectView[]>([])
const loading = ref(true)
const keyword = ref('')
const page = ref(1)
const size = ref(12)
const total = ref(0)

const creating = ref(false)
const joinOpen = ref(false)
const joinCode = ref('')
const joinError = ref('')
const joining = ref(false)
const importing = ref(false)
const importInput = ref<HTMLInputElement | null>(null)
const bundleInput = ref<HTMLInputElement | null>(null)

onMounted(() => {
  void reload().then(() => checkPendingJoin())
  pendingJoinTimer = setInterval(() => {
    if (!document.hidden) {
      void checkPendingJoin()
    }
  }, 60_000)
})

onBeforeUnmount(() => {
  if (pendingJoinTimer) {
    clearInterval(pendingJoinTimer)
    pendingJoinTimer = null
  }
})

async function reload() {
  loading.value = true
  try {
    const result = await projectApi.list({ keyword: keyword.value || undefined, page: page.value, size: size.value })
    projects.value = result.records
    total.value = result.total
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    loading.value = false
  }
}

function onPageChange(next: number) {
  page.value = next
  reload()
}

function coverStyle(project: ProjectView) {
  if (project.coverUrl) {
    return { backgroundImage: `url(${project.coverUrl})` }
  }
  const hue = (project.id * 47) % 360
  return {
    backgroundImage: `linear-gradient(135deg, hsl(${hue} 60% 26%), hsl(${(hue + 40) % 360} 55% 14%))`
  }
}

function fromNow(value: string) {
  return dayjs(value).fromNow()
}

/** 别人的项目通过 project_member 共享过来，角色不是 OWNER 就是共享入口。 */
function isOwner(project: ProjectView) {
  return !project.role || project.role === 'OWNER'
}

function isShared(project: ProjectView) {
  return !!project.role && project.role !== 'OWNER'
}

/** 绑定过云端项目的（自己发起或加入别人）都算协同项目。 */
function isCloudProject(project: ProjectView) {
  return Number(project.cloudProjectId || 0) > 0
}

async function openProject(project: ProjectView) {
  try {
    const canvases = await projectApi.canvases(project.id)
    if (canvases.length === 0) {
      const created = await projectApi.createCanvas(project.id)
      router.push(`/studio/${created.id}`)
      return
    }
    // 优先回到这个项目上次打开的画布；后端记录优先（换端口/重启不丢），
    // 本机 localStorage 记录兜底，都没有或画布已删就用第一张。
    let lastCanvasId = Number(project.lastCanvasId || 0)
    if (!lastCanvasId) {
      try {
        lastCanvasId = Number(localStorage.getItem(`soartv.lastCanvas.${project.id}`) || 0)
      } catch {
        lastCanvasId = 0
      }
    }
    const target = canvases.find((item) => item.id === lastCanvasId) ?? canvases[0]
    // 继续制作进工作台：步骤从节点推断，自动停在上次没做完的那一步；要纯画布在工作台里一键切
    router.push(`/studio/${target.id}`)
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

async function createProject() {
  if (creating.value) {
    return
  }
  creating.value = true
  try {
    // 不弹框：用带时间的默认名直接建项目 + 一张画布。新建项目默认进工作台（七步引导），
    // 老手可以在工作台里一键切回纯画布。
    const name = `新建项目 ${dayjs().format('MM-DD HH:mm')}`
    const created = await projectApi.create({ name })
    const target = await projectApi.createCanvas(created.id)
    router.push(`/studio/${target.id}`)
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    creating.value = false
  }
}

function openJoinDialog() {
  joinCode.value = ''
  joinError.value = ''
  joinOpen.value = true
}

/** 待审批的加入申请：存在本地，批准后项目库自动完成承接。 */
const PENDING_JOIN_KEY = 'soartv.pending-join'
interface PendingJoin {
  code: string
  cloudProjectId?: number
  cloudProjectName?: string
  at: number
}
function readPendingJoin(): PendingJoin | null {
  try {
    const raw = localStorage.getItem(PENDING_JOIN_KEY)
    return raw ? (JSON.parse(raw) as PendingJoin) : null
  } catch {
    return null
  }
}
const pendingJoin = ref<PendingJoin | null>(readPendingJoin())
const checkingJoin = ref(false)
let pendingJoinTimer: ReturnType<typeof setInterval> | null = null

function savePendingJoin(value: PendingJoin) {
  pendingJoin.value = value
  try {
    localStorage.setItem(PENDING_JOIN_KEY, JSON.stringify(value))
  } catch {
    // 存不进去也不影响本次会话的提示
  }
}

function clearPendingJoin() {
  pendingJoin.value = null
  try {
    localStorage.removeItem(PENDING_JOIN_KEY)
  } catch {
    // 忽略
  }
}

/**
 * 检查待审批的加入申请：对方批准后自动走一次完整加入（建承接项目 + 拉画布）。
 * 这样「同意后找不到入口」不用再让用户重新输入邀请码。
 */
async function checkPendingJoin(manual = false) {
  const pending = pendingJoin.value
  if (!pending?.code || checkingJoin.value) {
    return
  }
  checkingJoin.value = true
  try {
    const status = await desktopApi.cloudJoinStatus(pending.code)
    if (status?.status === 'JOINED') {
      const result = await desktopApi.cloudJoinInvite({ code: pending.code, projectId: null })
      if (result.status === 'PENDING') {
        if (manual) {
          ElMessage.info('对方还没有批准，稍后再看看')
        }
        return
      }
      clearPendingJoin()
      ElMessage.success(`已加入「${result.cloudProjectName || result.projectName || pending.cloudProjectName || '协作项目'}」`)
      keyword.value = ''
      page.value = 1
      await reload()
      return
    }
    if (status?.status === 'REJECTED' || status?.status === 'NONE') {
      clearPendingJoin()
      ElMessage.warning(status.status === 'REJECTED' ? '加入申请被拒绝，请联系项目创建者' : '找不到这条加入申请，请重新输入邀请码')
      return
    }
    if (manual) {
      ElMessage.info('对方还没有批准，稍后再看看')
    }
  } catch (e) {
    if (manual) {
      ElMessage.error(apiErrorMessage(e))
    }
  } finally {
    checkingJoin.value = false
  }
}

async function doJoin() {
  const code = joinCode.value.trim()
  if (!code || joining.value) {
    return
  }
  joining.value = true
  joinError.value = ''
  try {
    // projectId 传 null：后端凭码拉取云端项目，并自动建一个本地承接项目
    const result = await desktopApi.cloudJoinInvite({ code, projectId: null })
    joinOpen.value = false
    // 邀请码只提交申请：创建者批准后才会出现协同项目
    if (result.status === 'PENDING') {
      savePendingJoin({
        code,
        cloudProjectId: result.cloudProjectId,
        cloudProjectName: result.cloudProjectName,
        at: Date.now()
      })
      ElMessage.info('已提交加入申请；对方批准后这里会自动出现项目，也可以点「检查状态」')
      return
    }
    ElMessage.success(`已加入「${result.cloudProjectName || result.projectName || '协作项目'}」`)
    // 清掉搜索与分页：新项目必须能在列表里立刻看到，而不是藏在搜索结果或第二页
    keyword.value = ''
    page.value = 1
    await reload()
    // 列表接口若还没反映（分页/缓存），把后端刚建好的项目补到最前面，避免「加入成功却看不到」
    if (result.projectId != null && !projects.value.some((item) => item.id === result.projectId)) {
      const now = dayjs().toISOString()
      projects.value = [
        {
          id: result.projectId,
          name: result.projectName || result.cloudProjectName || '协作项目',
          description: '通过邀请码加入的协作项目',
          folder: '默认',
          status: 'ACTIVE',
          canvasCount: result.canvases?.length ?? 0,
          role: 'OWNER',
          createdAt: now,
          updatedAt: now,
          cloudProjectId: result.cloudProjectId
        },
        ...projects.value
      ]
      total.value += 1
    }
    if (result.projectId != null) {
      const canvases = await projectApi.canvases(result.projectId)
      if (canvases.length > 0) {
        router.push(`/canvas/${canvases[0].id}`)
      }
    }
  } catch (e) {
    joinError.value = apiErrorMessage(e)
  } finally {
    joining.value = false
  }
}

function pickImportFile() {
  importInput.value?.click()
}

async function onImportFile(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file || importing.value) {
    return
  }
  importing.value = true
  const loading = ElLoading.service({ text: '正在导入画布…', background: 'rgba(10,10,20,0.72)' })
  try {
    const result = await importCanvasFromFile(file, (p) => {
      loading.setText(p.detail || '正在导入…')
    })
    const extra = result.assetCount ? ` · ${result.assetCount} 个素材` : ''
    const missing = result.missingAssets ? `（${result.missingAssets} 个素材缺失，已留空）` : ''
    ElMessage.success(`已导入「${result.canvasName}」${extra}${missing}`)
    router.push(`/canvas/${result.canvasId}`)
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    loading.close()
    importing.value = false
  }
}

function pickImportBundle() {
  bundleInput.value?.click()
}

async function onImportBundle(event: Event) {
  const input = event.target as HTMLInputElement
  const files = Array.from(input.files ?? [])
  input.value = ''
  if (files.length === 0 || importing.value) {
    return
  }
  importing.value = true
  const loading = ElLoading.service({ text: '正在读取画布包…', background: 'rgba(10,10,20,0.72)' })
  try {
    const result = await importInfiniteCanvasBundle(files, (p) => {
      loading.setText(p.detail || '正在导入…')
    })
    ElMessage.success(
      `已导入「${result.projectName}」· ${result.canvasCount} 张画布 · ${result.imageCount} 张图片` +
        (result.failedImages ? `（${result.failedImages} 张未找到，已留空）` : '')
    )
    router.push(`/canvas/${result.canvasId}`)
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    loading.close()
    importing.value = false
  }
}

async function removeProject(project: ProjectView) {
  try {
    await ElMessageBox.confirm(`删除项目「${project.name}」及其全部画板与节点？此操作不可恢复。`, '删除确认', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await projectApi.remove(project.id)
    ElMessage.success('已删除')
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

.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  margin-bottom: 26px;
}

.page-head h1 {
  font-size: 24px;
  letter-spacing: -0.01em;
}

.page-head p {
  margin-top: 6px;
  font-size: 13px;
}

.head-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.hidden-file {
  display: none;
}

.empty-actions {
  display: flex;
  gap: 10px;
}

.pending-join {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 14px;
  margin-bottom: 16px;
  font-size: 13px;
  color: var(--muted, #9aa0aa);
}

.pending-join span {
  flex: 1;
}

.grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(260px, 1fr));
  gap: 18px;
}

.project-card {
  position: relative;
  overflow: hidden;
  border: 1px solid var(--border);
  border-radius: 16px;
  background: var(--surface);
  cursor: pointer;
  transition: transform 0.18s ease, border-color 0.18s ease, box-shadow 0.18s ease;
}

.project-card:hover {
  transform: translateY(-3px);
  border-color: var(--border-strong);
  box-shadow: 0 18px 40px rgba(0, 0, 0, 0.35);
}

.cover {
  position: relative;
  height: 138px;
  background-size: cover;
  background-position: center;
}

.share.cloud {
  border-color: rgba(56, 189, 248, 0.55);
  background: rgba(56, 189, 248, 0.16);
  color: #7dd3fc;
}

.share {
  position: absolute;
  top: 10px;
  left: 10px;
  padding: 3px 8px;
  border: 1px solid rgba(167, 139, 250, 0.5);
  border-radius: 6px;
  background: rgba(8, 9, 11, 0.7);
  color: #cbb9ff;
  font-size: 11px;
  backdrop-filter: blur(6px);
}

.badge {
  position: absolute;
  right: 10px;
  bottom: 10px;
  padding: 3px 8px;
  border-radius: 6px;
  background: rgba(8, 9, 11, 0.7);
  color: #d8dce4;
  font-size: 11.5px;
  backdrop-filter: blur(6px);
}

.body {
  padding: 14px 16px 16px;
}

.body h3 {
  overflow: hidden;
  font-size: 15px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.body p {
  display: -webkit-box;
  overflow: hidden;
  height: 36px;
  margin-top: 6px;
  font-size: 12.5px;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
}

.foot {
  display: flex;
  justify-content: space-between;
  margin-top: 12px;
  color: #6d7380;
  font-size: 11.5px;
}

.delete {
  position: absolute;
  top: 10px;
  right: 10px;
  display: grid;
  width: 28px;
  height: 28px;
  place-items: center;
  border: none;
  border-radius: 8px;
  background: rgba(8, 9, 11, 0.65);
  color: #b9bfca;
  cursor: pointer;
  opacity: 0;
  transition: opacity 0.15s ease, background 0.15s ease;
}

.project-card:hover .delete {
  opacity: 1;
}

.delete:hover {
  background: rgba(255, 107, 107, 0.85);
  color: #fff;
}

.skeleton-card {
  height: 226px;
  border-radius: 16px;
  background: linear-gradient(100deg, #14161b 30%, #1c1f26 50%, #14161b 70%);
  background-size: 300% 100%;
  animation: shimmer 1.4s infinite;
}

@keyframes shimmer {
  0% {
    background-position: 100% 0;
  }
  100% {
    background-position: 0 0;
  }
}

.pager {
  display: flex;
  justify-content: center;
  margin-top: 28px;
}
</style>

<style>
.join-collab-dialog .join-tip {
  margin: 0 0 14px;
  font-size: 13px;
  color: var(--muted, #8a8f9c);
}

.join-collab-dialog .join-error {
  margin: 10px 0 0;
  font-size: 12.5px;
  color: var(--danger, #e5484d);
}

.join-collab-dialog .join-foot {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
}
</style>
