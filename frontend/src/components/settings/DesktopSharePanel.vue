<template>
  <div class="share-panel">
    <section class="surface card">
      <header class="card-head">
        <div>
          <h3>局域网共享</h3>
          <p class="hint sm">
            开启后，同一网络里的同事用下面的地址打开就能登录，进你共享过的项目一起改同一张画布。
            关掉即刻把端口从网卡上撤掉，不是「靠界面挡住」的假关闭。
          </p>
        </div>
        <el-switch
          :model-value="share.enabled"
          :loading="busyShare"
          @change="(value: any) => toggleShare(Boolean(value))"
        />
      </header>

      <div v-if="share.passwordIsDefault" class="warn">
        <div>
          <strong>管理员密码还是默认值</strong>
          <p>默认密码随安装包一起公开，开着共享等于把整台机器的素材和项目交出去。先改掉密码，共享才会解锁。</p>
        </div>
        <el-button size="small" @click="showPassword = !showPassword">
          {{ showPassword ? '收起' : '修改密码' }}
        </el-button>
      </div>

      <form v-if="showPassword" class="pw-form" @submit.prevent="submitPassword">
        <el-input v-model="password.old" type="password" show-password placeholder="当前密码" autocomplete="current-password" />
        <el-input v-model="password.next" type="password" show-password placeholder="新密码（8-64 位）" autocomplete="new-password" />
        <el-input v-model="password.confirm" type="password" show-password placeholder="再输一次新密码" autocomplete="new-password" />
        <el-button type="primary" :loading="busyPassword" native-type="submit">保存新密码</el-button>
        <p class="hint sm pw-note">改完密码会退出其它设备上的长期登录，本机当前会话不受影响。</p>
      </form>

      <div v-if="share.enabled" class="addresses">
        <p class="label">同事在浏览器里打开（需先把他们加进项目成员）</p>
        <div v-for="url in share.urls" :key="url" class="addr">
          <code>{{ url }}</code>
          <el-button link type="primary" @click="copy(url)">复制</el-button>
        </div>
        <p v-if="!share.urls.length" class="hint sm">
          没检测到局域网地址，确认这台机器已经连上 Wi-Fi 或网线；如果同事还是连不上，检查系统防火墙是否放行了本应用。
        </p>
      </div>
      <p v-else class="hint sm">
        本机地址：{{ share.urls.join('、') || '未检测到' }}。开启后会在这里给出带端口的完整地址。
      </p>
    </section>

    <!-- 公网中继入口暂不展示：异地协同统一走下方云端连接 -->
    <section v-if="false" class="surface card">
      <header class="card-head">
        <div>
          <h3>公网中继</h3>
          <p class="hint sm">
            不在同一个网络时，让中继替你开一个公网入口：本机主动连出到中继，访客的流量经隧道回到这台机器，
            数据仍然只存在本地。
          </p>
        </div>
        <span class="state" :class="relay.connected ? 'on' : relay.enabled ? 'wait' : 'off'">
          {{ relay.connected ? '已连通' : relay.enabled ? '连接中' : '未开启' }}
        </span>
      </header>

      <div class="relay-form">
        <label>
          <span>中继地址</span>
          <el-input v-model="relayForm.url" placeholder="wss://relay.example.com/agent" />
        </label>
        <label>
          <span>房间号</span>
          <el-input v-model="relayForm.room" placeholder="3-32 位字母、数字、下划线" />
        </label>
        <label>
          <span>访问令牌</span>
          <el-input v-model="relayForm.token" type="password" show-password placeholder="留空表示沿用已保存的令牌" />
        </label>
        <label>
          <span>公网端口</span>
          <el-input v-model="relayForm.publicPort" placeholder="留空由中继分配" />
        </label>
      </div>

      <div class="relay-actions">
        <el-button type="primary" :loading="busyRelay" @click="connectRelay">
          {{ relay.enabled ? '保存并重连' : '保存并开启' }}
        </el-button>
        <el-button v-if="relay.enabled" :disabled="busyRelay" @click="disconnectRelay">关闭中继</el-button>
      </div>

      <div v-if="relay.connected && relay.publicUrl" class="addresses">
        <p class="label">公网地址</p>
        <div class="addr">
          <code>{{ relay.publicUrl }}</code>
          <el-button link type="primary" @click="copy(relay.publicUrl || '')">复制</el-button>
        </div>
      </div>
      <p v-if="relay.lastError" class="err">{{ relay.lastError }}</p>
      <p v-if="!relay.url" class="hint sm">
        还没有中继可用？仓库里的 <code>relay/</code> 就是一个可自托管的中继服务（Node，单文件），
        部署到一台有公网 IP 的机器后把地址填到这里即可。
      </p>
    </section>

    <!-- 云端连接入口暂不展示：改由协作流程自动配置 -->
    <section v-if="false" class="surface card">
      <header class="card-head">
        <div>
          <h3>云端连接</h3>
          <p class="hint sm">
            填云端服务地址和账号（账号在云端服务的注册页创建，与本地账号互不相干）。
            连接后画布快照自动备份到云端，下方即可绑定项目开启跨网络协同。
          </p>
        </div>
        <span class="state" :class="cloudConnected ? 'on' : 'off'">
          {{ cloudConnected ? '已连接' : '未连接' }}
        </span>
      </header>
      <div class="cloud-cfg-row">
        <el-input
          v-model="cloudUrl"
          placeholder="云端地址，如 https://soarapi.nmhmt.com"
          :disabled="savingCloud"
        />
        <el-input v-model="cloudUsername" placeholder="云端账号" style="width: 200px" :disabled="savingCloud" />
        <el-input
          v-model="cloudPassword"
          type="password"
          show-password
          :placeholder="cloudConnected ? '密码已保存，重填可修改' : '云端密码'"
          style="width: 190px"
          :disabled="savingCloud"
        />
        <el-button type="primary" :loading="savingCloud" @click="doSaveCloudConfig">
          {{ cloudConnected ? '更新连接' : '保存并测试' }}
        </el-button>
      </div>
    </section>

    <!-- 云端协同入口暂不展示：改由协作流程自动绑定 -->
    <section v-if="false" class="surface card">
      <header class="card-head">
        <div>
          <h3>云端协同</h3>
          <p class="hint sm">
            把本地项目绑到云端项目后，两台桌面机（都要绑定同名画布）就能跨网络实时同屏改同一张画布；
            画布快照同时备份到云端。先在上方「云端连接」里保存云端地址和账号。
          </p>
        </div>
        <span class="state" :class="bindings.some((b) => b.canvases.some((c) => c.bridging)) ? 'on' : 'off'">
          {{ bindings.some((b) => b.canvases.some((c) => c.bridging)) ? '桥接在线' : '未启用' }}
        </span>
      </header>

      <p class="hint sm storage-note">
        素材默认只存本机。桥接在线时新素材会自动上传云存储（设置 → 存储）供协作者拉取；
        也可以在下面手动把项目已有素材批量上云；模型要求公网地址时会自动转传。
      </p>

      <p v-if="!cloudConfigured" class="hint sm storage-note">
        尚未连接云端——先在上方「云端连接」里保存云端地址和账号，这里才能选择要绑定的项目。
      </p>

      <div class="cloud-bind-row">
        <el-select
          v-model="bindProjectId"
          placeholder="选择要绑定的本地项目"
          style="flex: 1"
          :loading="loadingCloud"
        >
          <el-option v-for="p in localProjects" :key="p.id" :value="p.id" :label="p.name" />
        </el-select>
        <el-select
          v-model="bindRemoteId"
          placeholder="绑定到云端项目"
          style="flex: 1"
          :loading="loadingCloud"
        >
          <el-option
            v-for="p in remoteProjects"
            :key="p.id"
            :value="p.id"
            :label="`${p.name}（云端 #${p.id}）`"
          />
        </el-select>
        <el-button
          type="primary"
          :loading="busyBind"
          :disabled="!bindProjectId || !bindRemoteId"
          @click="doBind"
        >
          绑定
        </el-button>
      </div>

      <p v-if="cloudUnavailable" class="err">
        云端协同不可用：{{ cloudUnavailable }}（检查云端地址与账号，或网络是否可达）
      </p>

      <div v-if="bindings.length" class="bindings">
        <div v-for="b in bindings" :key="b.projectId" class="binding">
          <div class="binding-head">
            <strong>{{ b.name }}</strong>
            <span class="hint sm">云端项目 #{{ b.cloudProjectId }}</span>
            <el-button
              link
              size="small"
              :loading="busyPublishId === b.projectId"
              :disabled="busyBind"
              @click="publishAssets(b)"
            >
              素材上云
            </el-button>
            <el-button link type="danger" size="small" :disabled="busyBind" @click="doUnbind(b)">
              解绑
            </el-button>
          </div>
          <div v-for="c in b.canvases" :key="c.canvasId" class="binding-canvas">
            <span>{{ c.name }}</span>
            <span class="state" :class="c.bridging ? 'on' : 'wait'">
              {{ c.bridging ? '实时桥接中' : '仅快照' }}
            </span>
            <span v-if="c.bridgeError" class="err-inline">{{ c.bridgeError }}</span>
          </div>
        </div>
      </div>
      <p v-else-if="!cloudUnavailable" class="hint sm" style="margin-top: 12px">
        还没有绑定项目。注意：另一台机器也要绑到同一个云端项目、且画布同名，桥接才会把它们接起来。
      </p>
    </section>
  </div>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { desktopApi, assetApi, projectApi } from '@/api'
import { apiErrorMessage } from '@/api/http'
import type {
  CloudBinding,
  CloudConfig,
  CloudRemoteProject,
  DesktopRelayState,
  DesktopShareState,
  ProjectView
} from '@/api/types'

const share = ref<DesktopShareState>({ enabled: false, port: 0, urls: [], passwordIsDefault: false })
const relay = ref<DesktopRelayState>({
  configured: false,
  enabled: false,
  connected: false,
  url: null,
  room: null,
  publicPort: 0,
  publicUrl: null,
  lastError: null
})

const relayForm = reactive({ url: '', room: '', token: '', publicPort: '' })
const password = reactive({ old: '', next: '', confirm: '' })
const showPassword = ref(false)
const busyShare = ref(false)
const busyPassword = ref(false)
const busyRelay = ref(false)

/* ---- 云端连接（机器级配置，设置页运行时可填） ---- */
const cloudConfigured = ref(false)
const cloudConnected = ref(false)
// 云端服务已固定部署，默认预填地址，用户只需填账号密码
const DEFAULT_CLOUD_URL = 'https://soarapi.nmhmt.com'
const cloudUrl = ref(DEFAULT_CLOUD_URL)
const cloudUsername = ref('')
const cloudPassword = ref('')
const savingCloud = ref(false)

async function loadCloudConfig() {
  try {
    const cfg: CloudConfig = await desktopApi.cloudConfig()
    cloudConfigured.value = cfg.configured
    cloudConnected.value = cfg.configured
    cloudUrl.value = cfg.url || DEFAULT_CLOUD_URL
    cloudUsername.value = cfg.username
  } catch {
    // 接口不存在（服务端部署形态）：面板退回「靠启动配置」的旧行为
  }
}

async function doSaveCloudConfig() {
  if (!cloudUrl.value.trim() || !cloudUsername.value.trim() || !cloudPassword.value) {
    ElMessage.warning('请填写云端地址、账号和密码')
    return
  }
  savingCloud.value = true
  try {
    const cfg = await desktopApi.saveCloudConfig({
      url: cloudUrl.value.trim(),
      username: cloudUsername.value.trim(),
      password: cloudPassword.value
    })
    cloudConfigured.value = cfg.configured
    cloudConnected.value = true
    cloudPassword.value = ''
    ElMessage.success('云端连接成功，快照备份与绑定协同已就绪')
    await loadCloud()
  } catch (error) {
    ElMessage.error(apiErrorMessage(error))
  } finally {
    savingCloud.value = false
  }
}

/* ---- 云端协同 ---- */
const bindings = ref<CloudBinding[]>([])
const localProjects = ref<ProjectView[]>([])
const remoteProjects = ref<CloudRemoteProject[]>([])
const bindProjectId = ref<number | null>(null)
const bindRemoteId = ref<number | null>(null)
const loadingCloud = ref(false)
const busyBind = ref(false)
const cloudUnavailable = ref('')

async function loadCloud() {
  loadingCloud.value = true
  try {
    // 云端没连接时不打云端接口（会报「云端连接未配置」），绑定区留空并给引导
    if (!cloudConfigured.value) {
      bindings.value = []
      remoteProjects.value = []
      localProjects.value = []
      cloudUnavailable.value = ''
      return
    }
    const [bindingList, remote, projects] = await Promise.all([
      desktopApi.cloudBindings(),
      desktopApi.cloudRemoteProjects(),
      projectApi.list({ page: 1, size: 100 })
    ])
    bindings.value = bindingList
    remoteProjects.value = remote.records ?? []
    localProjects.value = projects.records.filter((p) => {
      return !bindings.value.some((b) => b.projectId === p.id)
    })
    cloudUnavailable.value = ''
  } catch (error) {
    cloudUnavailable.value = apiErrorMessage(error)
  } finally {
    loadingCloud.value = false
  }
}

async function doBind() {
  if (!bindProjectId.value || !bindRemoteId.value) {
    return
  }
  busyBind.value = true
  try {
    await desktopApi.cloudBind({
      projectId: bindProjectId.value,
      cloudProjectId: bindRemoteId.value
    })
    ElMessage.success('已绑定，正在推快照并建立实时桥接')
    bindProjectId.value = null
    bindRemoteId.value = null
    await loadCloud()
  } catch (error) {
    ElMessage.error(apiErrorMessage(error))
    await loadCloud()
  } finally {
    busyBind.value = false
  }
}

async function doUnbind(binding: CloudBinding) {
  busyBind.value = true
  try {
    await desktopApi.cloudUnbind({ projectId: binding.projectId })
    ElMessage.success('已解绑（云端项目与快照保留）')
    await loadCloud()
  } catch (error) {
    ElMessage.error(apiErrorMessage(error))
  } finally {
    busyBind.value = false
  }
}

/* ---- 手动素材上云 ---- */
const busyPublishId = ref<number | null>(null)

async function publishAssets(binding: CloudBinding) {
  busyPublishId.value = binding.projectId
  try {
    const result = await assetApi.publishAllCloud(binding.projectId)
    const nodes = result.nodesUpdated > 0 ? `，并更新了 ${result.nodesUpdated} 个画布节点` : ''
    if (result.published > 0 && result.failed === 0) {
      ElMessage.success(`已上传 ${result.published} 个素材到云存储${nodes}`)
    } else if (result.published > 0) {
      ElMessage.warning(`上传 ${result.published} 个成功，${result.failed} 个失败${nodes}`)
    } else if (result.failed > 0) {
      ElMessage.error(result.errors[0] || `上传失败（${result.failed} 个）`)
    } else {
      ElMessage.info(result.skipped > 0 ? '素材都已在云端或无需上传' : '这个项目还没有素材')
    }
    result.errors.slice(0, 3).forEach((e) => console.warn('[cloud-publish]', e))
  } catch (error) {
    ElMessage.error(apiErrorMessage(error))
  } finally {
    busyPublishId.value = null
  }
}

let poller: number | undefined

async function loadShare() {
  share.value = await desktopApi.share()
  if (!share.value.passwordIsDefault) {
    showPassword.value = false
  }
}

async function loadRelay() {
  relay.value = await desktopApi.relay()
  if (relay.value.url) {
    relayForm.url = relay.value.url
    relayForm.room = relay.value.room ?? ''
    relayForm.publicPort = relay.value.publicPort ? String(relay.value.publicPort) : ''
  }
}

async function toggleShare(enabled: boolean) {
  if (enabled && share.value.passwordIsDefault) {
    showPassword.value = true
    ElMessage.warning('先把管理员密码从默认值改掉，再开启共享')
    return
  }
  busyShare.value = true
  try {
    share.value = await desktopApi.setShare({ enabled })
    ElMessage.success(enabled ? `共享已开启，端口 ${share.value.port}` : '共享已关闭')
  } catch (error) {
    ElMessage.error(apiErrorMessage(error))
    await loadShare()
  } finally {
    busyShare.value = false
  }
}

async function submitPassword() {
  if (!password.old || !password.next) {
    ElMessage.warning('请填写当前密码与新密码')
    return
  }
  if (password.next !== password.confirm) {
    ElMessage.warning('两次输入的新密码不一致')
    return
  }
  busyPassword.value = true
  try {
    await desktopApi.changePassword({ oldPassword: password.old, newPassword: password.next })
    ElMessage.success('密码已更新，现在可以开启共享了')
    password.old = ''
    password.next = ''
    password.confirm = ''
    await loadShare()
  } catch (error) {
    ElMessage.error(apiErrorMessage(error))
  } finally {
    busyPassword.value = false
  }
}

async function connectRelay() {
  if (!relayForm.url.trim() || !relayForm.room.trim()) {
    ElMessage.warning('中继地址与房间号必填')
    return
  }
  const port = relayForm.publicPort.trim() ? Number(relayForm.publicPort) : null
  if (port !== null && (!Number.isInteger(port) || port <= 0 || port > 65535)) {
    ElMessage.warning('公网端口需在 1-65535 之间，或留空由中继分配')
    return
  }
  busyRelay.value = true
  try {
    relay.value = await desktopApi.setRelay({
      enabled: true,
      url: relayForm.url.trim(),
      room: relayForm.room.trim(),
      token: relayForm.token.trim() || undefined,
      publicPort: port
    })
    relayForm.token = ''
    startPolling()
    ElMessage.success('已提交，正在连接中继…')
  } catch (error) {
    ElMessage.error(apiErrorMessage(error))
  } finally {
    busyRelay.value = false
  }
}

async function disconnectRelay() {
  busyRelay.value = true
  try {
    relay.value = await desktopApi.setRelay({ enabled: false })
    stopPolling()
    ElMessage.success('中继已关闭')
  } catch (error) {
    ElMessage.error(apiErrorMessage(error))
  } finally {
    busyRelay.value = false
  }
}

/** 连接是异步的（要握手 + 中继分配端口），开着中继时轻量轮询状态即可。 */
function startPolling() {
  stopPolling()
  poller = window.setInterval(async () => {
    if (!relay.value.enabled) {
      return
    }
    try {
      relay.value = await desktopApi.relay()
      if (relay.value.connected) {
        stopPolling()
      }
    } catch {
      // 网络抖动忽略，下个周期再来
    }
  }, 2500)
}

function stopPolling() {
  if (poller) {
    window.clearInterval(poller)
    poller = undefined
  }
}

async function copy(text: string) {
  if (!text) {
    return
  }
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success('已复制')
  } catch {
    ElMessage.warning(`复制失败，请手动选中：${text}`)
  }
}

onMounted(async () => {
  try {
    await loadCloudConfig()
    await Promise.all([loadShare(), loadRelay(), loadCloud()])
    if (relay.value.enabled && !relay.value.connected) {
      startPolling()
    }
  } catch (error) {
    ElMessage.error(apiErrorMessage(error))
  }
})

onBeforeUnmount(stopPolling)
</script>

<style scoped>
.share-panel {
  display: flex;
  flex-direction: column;
  gap: 16px;
  max-width: 760px;
}

.card {
  padding: 18px 20px;
  border-radius: 14px;
}

.card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 18px;
}

.card-head h3 {
  margin: 0 0 4px;
  font-size: 14.5px;
}

.hint {
  color: var(--muted);
  font-size: 12.5px;
  line-height: 1.7;
}

.hint.sm {
  margin-top: 4px;
  font-size: 11.5px;
}

.hint code {
  padding: 1px 5px;
  border-radius: 4px;
  background: var(--surface-2);
  font-size: 11.5px;
}

.warn {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-top: 14px;
  padding: 12px 14px;
  border: 1px solid color-mix(in srgb, var(--warn, #d98b2b) 45%, transparent);
  border-radius: 11px;
  background: color-mix(in srgb, var(--warn, #d98b2b) 10%, transparent);
}

.warn strong {
  font-size: 12.5px;
}

.warn p {
  margin: 3px 0 0;
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.6;
}

.pw-form {
  display: grid;
  gap: 10px;
  margin-top: 14px;
  padding: 14px;
  border: 1px dashed var(--border);
  border-radius: 11px;
}

.pw-form .el-button {
  justify-self: start;
}

.pw-note {
  margin: 0;
}

.addresses {
  margin-top: 16px;
}

.label {
  margin: 0 0 6px;
  color: var(--muted);
  font-size: 11.5px;
}

.addr {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 6px 0;
}

.addr code {
  padding: 4px 8px;
  border: 1px solid var(--border);
  border-radius: 7px;
  background: var(--surface-2);
  font-size: 12px;
}

.relay-form {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  margin-top: 16px;
}

.relay-form label {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.relay-form span {
  color: var(--muted);
  font-size: 11.5px;
}

.relay-actions {
  display: flex;
  gap: 10px;
  margin-top: 14px;
}

.state {
  flex: none;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 11.5px;
}

.state.on {
  background: color-mix(in srgb, #34a853 16%, transparent);
  color: #2e8b47;
}

.state.wait {
  background: color-mix(in srgb, #d98b2b 16%, transparent);
  color: #b4761f;
}

.state.off {
  background: var(--surface-2);
  color: var(--muted);
}

.err {
  margin: 12px 0 0;
  color: #d9534f;
  font-size: 11.5px;
  line-height: 1.6;
}

.cloud-cfg-row {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  align-items: center;
  margin-top: 4px;
}

.cloud-cfg-row .el-input:first-child {
  flex: 1;
  min-width: 240px;
}

.cloud-bind-row {
  display: flex;
  gap: 10px;
  margin-top: 16px;
}

.bindings {
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin-top: 16px;
}

.binding {
  padding: 10px 12px;
  border: 1px solid var(--border);
  border-radius: 10px;
  background: var(--surface-2);
}

.binding-head {
  display: flex;
  align-items: center;
  gap: 10px;
}

.binding-head strong {
  font-size: 12.5px;
}

.binding-head .hint {
  flex: 1;
}

.binding-canvas {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 8px;
  font-size: 12px;
}

.binding-canvas > span:first-child {
  flex: 1;
}

.err-inline {
  color: #d9534f;
  font-size: 11px;
}

@media (max-width: 720px) {
  .relay-form {
    grid-template-columns: 1fr;
  }
}
</style>
