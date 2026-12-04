<template>
  <div class="page">
    <header class="page-head">
      <div>
        <h1>任务中心</h1>
        <p class="muted">所有生成任务都在这里排队与回看，失败原因会原样展示。</p>
      </div>
      <div class="head-actions">
        <el-radio-group v-model="status" @change="reload">
          <el-radio-button value="">全部</el-radio-button>
          <el-radio-button value="RUNNING">进行中</el-radio-button>
          <el-radio-button value="SUCCEEDED">已完成</el-radio-button>
          <el-radio-button value="FAILED">失败</el-radio-button>
        </el-radio-group>
        <button class="btn-ghost" @click="reload()">
          <el-icon><Refresh /></el-icon> 刷新
        </button>
      </div>
    </header>

    <div class="surface table-wrap">
      <el-table :data="jobs" v-loading="loading" style="width: 100%" empty-text="暂无任务">
        <el-table-column prop="id" label="#" width="72" />
        <el-table-column label="类型" width="92">
          <template #default="{ row }">
            <span class="cap" :class="row.capability.toLowerCase()">{{ row.capability }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="modelKey" label="模型" min-width="150" show-overflow-tooltip />
        <el-table-column label="所属" min-width="210">
          <template #default="{ row }">
            <div class="owner-cell">
              <span class="owner-project">{{ row.projectName || '—' }}</span>
              <span class="owner-sub">{{ row.canvasName || '—' }} · {{ row.nodeTitle || '—' }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="提示词" min-width="240">
          <template #default="{ row }">
            <span class="prompt">{{ row.prompt || '（无）' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="150">
          <template #default="{ row }">
            <span class="status" :class="row.status.toLowerCase()">
              <i />{{ statusLabel(row.status) }}
            </span>
            <span v-if="row.remote" class="remote-tag">协作者</span>
          </template>
        </el-table-column>
        <el-table-column label="进度" width="110">
          <template #default="{ row }">
            <div class="bar"><i :style="{ width: `${row.progress}%` }" /></div>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="150">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="200" fixed="right">
          <template #default="{ row }">
            <div class="op-row">
              <button
                v-if="!row.remote && (row.status === 'QUEUED' || row.status === 'RUNNING')"
                class="btn-ghost small"
                @click="cancel(row)"
              >
                取消
              </button>
              <span v-else-if="row.remote && (row.status === 'QUEUED' || row.status === 'RUNNING')" class="muted">
                对方机器执行
              </span>
              <template v-else>
                <button v-if="row.status === 'FAILED'" class="btn-ghost small" @click="showError(row)">原因</button>
                <button
                  v-if="row.status === 'FAILED' && row.capability === 'VIDEO'"
                  class="btn-ghost small"
                  :disabled="requerying === row.id"
                  :title="row.hasRemoteTaskId ? '按保存的上游任务号重新查询结果' : '没有保存上游任务号，只能在画布上重新生成'"
                  @click="row.hasRemoteTaskId ? requery(row) : regenerateHint(row)"
                >
                  {{ requerying === row.id ? '查询中…' : (row.hasRemoteTaskId ? '查询结果' : '重新生成') }}
                </button>
                <button v-if="row.status === 'SUCCEEDED'" class="btn-ghost small" @click="playResult(row)">
                  {{ row.resultAssetUrl ? playLabel(row) : '打开画布' }}
                </button>
                <button
                  v-if="row.status === 'SUCCEEDED' && row.capability === 'VIDEO' && row.resultAssetId"
                  class="btn-ghost small"
                  :disabled="requerying === row.id"
                  title="把产物的地址重新写回画布节点"
                  @click="requery(row)"
                >
                  {{ requerying === row.id ? '补写中…' : '查询结果' }}
                </button>
              </template>
            </div>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <!-- 产物播放：任务中心直接弹框，不跳画布 -->
    <el-dialog
      v-model="player.open"
      :title="player.title"
      :width="playerDialogWidth"
      destroy-on-close
      append-to-body
    >
      <div class="player-wrap">
        <video
          v-if="player.kind === 'video'"
          :src="player.url"
          controls
          autoplay
          playsinline
          class="player-video"
          @loadedmetadata="onPlayerMediaLoaded"
          @error="onPlayerError"
        />
        <audio v-else-if="player.kind === 'audio'" :src="player.url" controls autoplay class="player-audio" @error="onPlayerError" />
        <img v-else :src="player.url" alt="" class="player-image" @load="onPlayerMediaLoaded" @error="onPlayerError" />
      </div>
      <div class="player-foot">
        <a :href="player.url" target="_blank" rel="noopener" class="muted">在新窗口打开</a>
      </div>
    </el-dialog>

    <div v-if="total > size" class="pager">
      <el-pagination
        layout="prev, pager, next"
        :total="total"
        :page-size="size"
        :current-page="page"
        background
        @current-change="(p: number) => { page = p; reload() }"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Refresh } from '@element-plus/icons-vue'
import dayjs from 'dayjs'
import { jobApi } from '@/api'
import { apiErrorMessage } from '@/api/http'
import type { JobView } from '@/api/types'

const jobs = ref<JobView[]>([])
const requerying = ref<number | null>(null)
const router = useRouter()
const loading = ref(true)
const status = ref('')
const page = ref(1)
const size = ref(20)
const total = ref(0)

let timer: ReturnType<typeof setInterval> | null = null

onMounted(() => {
  reload()
  timer = setInterval(() => {
    if (jobs.value.some((j) => j.status === 'RUNNING' || j.status === 'QUEUED')) {
      reload(true)
    }
  }, 5000)
})

onBeforeUnmount(() => {
  if (timer) {
    clearInterval(timer)
  }
})

async function reload(silent = false) {
  if (!silent) {
    loading.value = true
  }
  try {
    const result = await jobApi.list({ status: status.value || undefined, page: page.value, size: size.value })
    jobs.value = result.records
    total.value = result.total
  } catch (e) {
    if (!silent) {
      ElMessage.error(apiErrorMessage(e))
    }
  } finally {
    loading.value = false
  }
}

async function requery(job: JobView) {
  requerying.value = job.id
  try {
    const result = await jobApi.requery(job.id)
    if (result.status === 'SUCCEEDED') {
      ElMessage.success(result.refilled ? '产物已重新写回画布节点' : '已取回生成结果，产物已保存到画布节点')
    } else {
      ElMessage.info('上游仍在生成，请稍后再查询')
    }
    await reload()
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    requerying.value = null
  }
}

/** 产物播放弹窗：视频/音频/图片都在这里直接看，不再跳到画布。 */
const player = reactive({
  open: false,
  url: '',
  kind: 'video' as 'video' | 'audio' | 'image',
  title: '',
  mediaWidth: 0,
  mediaHeight: 0
})

/** 播放弹窗宽度跟随媒体尺寸（受视口约束），避免竖屏视频两侧一大片空白。 */
const playerDialogWidth = computed(() => {
  if (player.kind === 'audio' || !player.mediaWidth) {
    return 'min(92vw, 560px)'
  }
  return `min(92vw, ${Math.max(320, player.mediaWidth + 40)}px)`
})

/** 协作者的产物还在对方机器上（本机路径/对方局域网）：给出明确原因，别让人以为视频坏了。 */
function onPlayerError() {
  ElMessage.warning('这个产物还在协作者机器上，本机取不到；等对方执行「素材上云」后再播')
}

function onPlayerMediaLoaded(event: Event) {
  const el = event.target as HTMLVideoElement | HTMLImageElement
  const width = (el as HTMLVideoElement).videoWidth || (el as HTMLImageElement).naturalWidth || 0
  const height = (el as HTMLVideoElement).videoHeight || (el as HTMLImageElement).naturalHeight || 0
  if (width > 0) {
    player.mediaWidth = width
    player.mediaHeight = height
  }
}

function playLabel(job: JobView) {
  if (job.capability === 'VIDEO') {
    return '播放'
  }
  if (job.capability === 'AUDIO') {
    return '试听'
  }
  return '预览'
}

/** 没有上游任务号的失败任务无法续查：跳回画布让用户重新生成（任务中心没有生成上下文）。 */
function regenerateHint(job: JobView) {
  if (job.canvasId) {
    ElMessage.info('这条任务没有保存上游任务号，无法续查；已回到画布，请重新生成')
    openCanvas(job)
    return
  }
  ElMessage.info('这条任务没有保存上游任务号，请在画布上重新生成')
}

function playResult(job: JobView) {
  const url = job.resultAssetUrl
  if (!url) {
    // 老任务没有产物地址：退回原有的打开画布
    openCanvas(job)
    return
  }
  player.url = url
  player.kind = job.capability === 'VIDEO' ? 'video' : job.capability === 'AUDIO' ? 'audio' : 'image'
  player.title = `任务 #${job.id} · ${job.modelKey}`
  player.mediaWidth = 0
  player.mediaHeight = 0
  player.open = true
}

function openCanvas(job: JobView) {
  if (job.canvasId) {
    router.push(`/canvas/${job.canvasId}`)
  }
}

async function cancel(job: JobView) {
  try {
    await jobApi.cancel(job.id)
    ElMessage.success('已取消')
    reload()
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

function showError(job: JobView) {
  ElMessageBox.alert(job.errorMessage || '无错误详情', `任务 #${job.id} 失败原因`, { type: 'error' })
}

function statusLabel(value: string) {
  return { QUEUED: '排队中', RUNNING: '生成中', SUCCEEDED: '已完成', FAILED: '失败', CANCELED: '已取消' }[value] ?? value
}

function formatTime(value: string) {
  return dayjs(value).format('MM-DD HH:mm:ss')
}
</script>

<style scoped>
.player-wrap {
  display: flex;
  justify-content: center;
}

.player-video {
  width: 100%;
  max-height: 66vh;
  border-radius: 10px;
  background: #000;
}

.player-image {
  max-width: 100%;
  max-height: 66vh;
  border-radius: 10px;
}

.player-audio {
  width: 100%;
}

.player-foot {
  display: flex;
  justify-content: flex-end;
  margin-top: 10px;
  font-size: 12px;
}

.owner-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  line-height: 1.35;
}

.owner-project {
  font-size: 12.5px;
}

.owner-sub {
  font-size: 11.5px;
  color: var(--muted, #9aa0aa);
}

.op-row {
  display: flex;
  align-items: center;
  gap: 6px;
}

.page {
  padding: 30px 34px 40px;
}

.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 22px;
}

.page-head h1 {
  font-size: 24px;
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

.table-wrap {
  overflow: hidden;
  padding: 6px 10px 10px;
}

.cap {
  padding: 2px 7px;
  border-radius: 5px;
  background: rgba(139, 92, 246, 0.16);
  color: #c3b0ff;
  font-size: 10.5px;
}

.cap.image {
  background: rgba(61, 220, 151, 0.14);
  color: #7fe7ba;
}

.cap.video {
  background: rgba(245, 181, 68, 0.15);
  color: #f3c877;
}

.cap.audio {
  background: rgba(90, 170, 255, 0.15);
  color: #8cc4ff;
}

.prompt {
  display: -webkit-box;
  overflow: hidden;
  color: #b9bfca;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
}

.status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
}

.remote-tag {
  margin-left: 7px;
  padding: 1px 6px;
  border-radius: 5px;
  background: rgba(124, 156, 255, 0.15);
  color: #9fb4ff;
  font-size: 10.5px;
  vertical-align: 1px;
}

.status i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #4b5160;
}

.status.succeeded {
  color: var(--ok);
}

.status.succeeded i {
  background: var(--ok);
}

.status.failed {
  color: var(--danger);
}

.status.failed i {
  background: var(--danger);
}

.status.running,
.status.queued {
  color: #b9a3fb;
}

.status.running i,
.status.queued i {
  background: var(--accent);
  animation: pulse 1.1s infinite;
}

@keyframes pulse {
  50% {
    opacity: 0.25;
  }
}

.bar {
  height: 4px;
  overflow: hidden;
  border-radius: 2px;
  background: #22262f;
}

.bar i {
  display: block;
  height: 100%;
  background: linear-gradient(90deg, #8b5cf6, #d6ff3f);
  transition: width 0.4s ease;
}

.small {
  height: 26px;
  padding: 0 9px;
  font-size: 12px;
}

.pager {
  display: flex;
  justify-content: center;
  margin-top: 24px;
}
</style>
