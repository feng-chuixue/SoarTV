<template>
  <div class="page">
    <header class="page-head">
      <div>
        <h1>技能</h1>
        <p class="muted">把创作方法装进工作台：分镜、提纲、素材整理与镜头提示词都按固定步骤产出。</p>
      </div>
      <div class="head-actions">
        <el-input
          v-model="keyword"
          placeholder="搜索技能…"
          clearable
          style="width: 210px"
          @keyup.enter="loadMarket"
          @clear="loadMarket"
        >
          <template #prefix><el-icon><Search /></el-icon></template>
        </el-input>
        <el-select v-model="category" style="width: 128px" @change="loadMarket">
          <el-option label="全部类别" value="ALL" />
          <el-option label="分镜" value="STORYBOARD" />
          <el-option label="故事" value="STORY" />
          <el-option label="采访" value="INTERVIEW" />
          <el-option label="素材" value="ASSET" />
          <el-option label="通用" value="GENERAL" />
        </el-select>
        <button class="btn-primary" @click="importVisible = true">导入技能</button>
      </div>
    </header>

    <el-tabs v-model="tab" class="tabs">
      <el-tab-pane label="技能市场" name="market">
        <div v-if="marketLoading" class="grid">
          <div v-for="i in 4" :key="i" class="skeleton" />
        </div>
        <div v-else-if="market.length === 0" class="empty-state surface">
          <el-icon :size="30"><Collection /></el-icon>
          <p>没有匹配的技能。换个关键词或类别试试。</p>
        </div>
        <div v-else class="grid">
          <article v-for="skill in market" :key="skill.id" class="skill-card" @click="openDetail(skill)">
            <div class="card-top">
              <span class="cat" :class="skill.category.toLowerCase()">{{ categoryLabel(skill.category) }}</span>
              <span v-if="skill.official" class="official">官方</span>
              <span v-else class="private">私有</span>
            </div>
            <h3>{{ skill.name }}</h3>
            <p class="summary">{{ skill.summary }}</p>
            <div class="caps">
              <span v-for="cap in skill.requiredCapabilities" :key="cap" class="cap-tag">{{ capLabel(cap) }}</span>
              <span v-if="skill.requiredCapabilities.length === 0" class="cap-tag">无需模型</span>
            </div>
            <div class="card-foot">
              <span class="meta">v{{ skill.latestVersion }} · {{ skill.installCount }} 人安装</span>
              <button
                class="btn-ghost sm"
                :class="{ installed: skill.installed }"
                @click.stop="toggleInstall(skill)"
              >
                {{ skill.installed ? '已安装' : '安装' }}
              </button>
            </div>
          </article>
        </div>
      </el-tab-pane>

      <el-tab-pane :label="`我的技能 ${mine.length ? '(' + mine.length + ')' : ''}`" name="mine">
        <div v-if="mine.length === 0" class="empty-state surface">
          <el-icon :size="30"><Collection /></el-icon>
          <p>还没装技能。去市场里挑一个，再回到画布右侧调用。</p>
          <button class="btn-primary" @click="tab = 'market'">去技能市场</button>
        </div>
        <div v-else class="mine-list">
          <article v-for="skill in mine" :key="skill.userSkillId" class="mine-row surface">
            <div class="row-main">
              <div class="row-title">
                <strong>{{ skill.name }}</strong>
                <span v-if="skill.official" class="official sm">官方</span>
                <span v-else class="private sm">我的</span>
                <span v-if="skill.hasUpdate" class="update-tag">可更新到 v{{ skill.latestVersion }}</span>
              </div>
              <p class="summary">{{ skill.summary }}</p>
              <div class="row-meta">
                <span>当前 v{{ skill.version }}</span>
                <span>{{ categoryLabel(skill.category) }}</span>
                <span>{{ skill.enabled ? '已启用' : '已停用' }}</span>
              </div>
            </div>
            <div class="row-actions">
              <el-switch
                :model-value="skill.enabled"
                @change="(val: any) => switchStatus(skill, val)"
              />
              <button class="btn-ghost sm" @click="openMineDetail(skill)">查看</button>
              <button v-if="skill.hasUpdate" class="btn-ghost sm" @click="upgrade(skill)">
                升级
              </button>
              <button v-if="!skill.official" class="btn-ghost sm" @click="editSkill(skill)">编辑</button>
              <button v-if="!skill.official" class="btn-ghost sm danger" @click="uninstall(skill)">卸载</button>
              <span v-else class="official sm" title="官方技能不可删除、不可改，可停用；要改就复制为我的版本">不可卸载</span>
            </div>
          </article>
        </div>
      </el-tab-pane>
    </el-tabs>

    <el-drawer v-model="drawerVisible" :size="560" :with-header="false">
      <div v-if="detail" class="drawer">
        <header class="drawer-head">
          <div>
            <div class="card-top">
              <span class="cat" :class="detail.skill.category.toLowerCase()">
                {{ categoryLabel(detail.skill.category) }}
              </span>
              <span v-if="detail.skill.official" class="official">官方</span>
              <span v-else class="private">私有</span>
            </div>
            <h2>{{ detail.skill.name }}</h2>
            <p class="summary">{{ detail.skill.summary }}</p>
          </div>
          <button class="close" @click="drawerVisible = false">
            <el-icon><Close /></el-icon>
          </button>
        </header>

        <div class="drawer-actions">
          <button v-if="!detail.skill.installed" class="btn-primary" @click="install(detail.skill)">
            安装 v{{ detail.skill.latestVersion }}
          </button>
          <span v-else class="installed-flag">已安装 v{{ detail.skill.installedVersion }}</span>
          <button class="btn-ghost" @click="fork(detail.skill)">复制为我的版本</button>
        </div>

        <section class="versions">
          <h4>版本</h4>
          <div class="version-list">
            <button
              v-for="v in detail.versions"
              :key="v.version"
              class="version-chip"
              :class="{ active: v.version === (detail.skill.installedVersion || detail.skill.latestVersion) }"
              :title="v.changelog || ''"
              @click="viewVersion(v.version)"
            >
              v{{ v.version }}
            </button>
          </div>
          <p v-if="activeChangelog" class="changelog">{{ activeChangelog }}</p>
        </section>

        <section class="content">
          <h4>{{ editing ? '编辑内容' : '技能内容' }}</h4>
          <el-input
            v-if="editing"
            v-model="editContent"
            type="textarea"
            :rows="18"
            class="editor"
          />
          <div v-else class="markdown" v-html="rendered" />
          <div v-if="editing" class="edit-actions">
            <button class="btn-ghost" @click="editing = false">取消</button>
            <button class="btn-primary" @click="saveContent">保存为新版本</button>
          </div>
        </section>
      </div>
    </el-drawer>

    <!-- 导入本地技能：选一份 Markdown，直接建成当前用户的私有技能并自动安装 -->
    <el-dialog v-model="importVisible" title="导入本地技能" width="560px">
      <div class="import-form">
        <label>技能名称</label>
        <el-input v-model="importForm.name" placeholder="例如：分镜执行 · SoarTV" maxlength="128" />
        <label>一句话简介</label>
        <el-input v-model="importForm.summary" placeholder="读场景图输出 shots + stage3d + render（可留空）" maxlength="512" />
        <label>分类</label>
        <el-select v-model="importForm.category" style="width: 100%">
          <el-option label="分镜" value="STORYBOARD" />
          <el-option label="故事" value="STORY" />
          <el-option label="采访" value="INTERVIEW" />
          <el-option label="素材" value="ASSET" />
          <el-option label="通用" value="GENERAL" />
        </el-select>
        <label>Markdown 文件</label>
        <input class="import-file" type="file" accept=".md,text/markdown" @change="onImportFile" />
        <p class="import-hint">
          {{ importForm.contentMd ? `已读入 ${importForm.contentMd.length} 个字符（上限 60KB）` : '选一份 .md 技能正文' }}
        </p>
        <el-checkbox v-model="importForm.updateIfExists">同名技能已存在时覆盖为新版本</el-checkbox>
      </div>
      <template #footer>
        <button class="btn-ghost" @click="importVisible = false">取消</button>
        <button class="btn-primary" :disabled="importLoading" @click="submitImport">
          {{ importLoading ? '导入中…' : '导入并安装' }}
        </button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Close, Collection, Search } from '@element-plus/icons-vue'
import { skillApi } from '@/api'
import { apiErrorMessage } from '@/api/http'
import type { MySkillView, SkillDetail, SkillView } from '@/api/types'

const tab = ref<'market' | 'mine'>('market')
const keyword = ref('')
const category = ref('ALL')
const market = ref<SkillView[]>([])
const mine = ref<MySkillView[]>([])
const marketLoading = ref(true)

const drawerVisible = ref(false)
const detail = ref<SkillDetail | null>(null)
const previewVersion = ref<string | null>(null)
const editing = ref(false)
const editContent = ref('')

/** 导入本地技能：选一份 Markdown，建成私有技能并自动安装（同名默认覆盖为新版本）。 */
const importVisible = ref(false)
const importLoading = ref(false)
const importForm = ref({
  name: '',
  summary: '',
  category: 'STORYBOARD',
  updateIfExists: true,
  contentMd: ''
})

function resetImportForm() {
  importForm.value = { name: '', summary: '', category: 'STORYBOARD', updateIfExists: true, contentMd: '' }
}

async function onImportFile(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) {
    return
  }
  try {
    importForm.value.contentMd = await file.text()
    if (!importForm.value.name.trim()) {
      importForm.value.name = file.name.replace(/\.md$/i, '')
    }
  } catch (e) {
    ElMessage.error(apiErrorMessage(e) || '读取文件失败')
  }
}

async function submitImport() {
  const name = importForm.value.name.trim()
  const contentMd = importForm.value.contentMd
  if (!name) {
    ElMessage.warning('先填技能名称')
    return
  }
  if (!contentMd.trim()) {
    ElMessage.warning('先选一份 .md 技能正文')
    return
  }
  if (contentMd.length > 60 * 1024) {
    ElMessage.warning('技能正文超过 60KB：生成任务提示词上限 64KB，请先精简')
    return
  }
  importLoading.value = true
  try {
    const view = await skillApi.importSkill({
      name,
      summary: importForm.value.summary.trim() || undefined,
      category: importForm.value.category,
      contentMd,
      updateIfExists: importForm.value.updateIfExists
    })
    ElMessage.success(`已导入「${view.name}」v${view.latestVersion}，已安装到我的技能`)
    importVisible.value = false
    resetImportForm()
    await Promise.all([loadMarket(), loadMine()])
    tab.value = 'mine'
  } catch (e) {
    ElMessage.error(apiErrorMessage(e) || '导入失败')
  } finally {
    importLoading.value = false
  }
}

const categoryLabel = (value: string) =>
  ({ STORYBOARD: '分镜', STORY: '故事', INTERVIEW: '采访', ASSET: '素材', GENERAL: '通用' } as Record<string, string>)[value] || value

const capLabel = (cap: string) =>
  ({ TEXT: '文本', IMAGE: '图片', VIDEO: '视频', AUDIO: '音频' } as Record<string, string>)[cap] || cap

const rendered = computed(() => renderMarkdown(detail.value?.contentMd || ''))

const activeChangelog = computed(() => {
  if (!detail.value) {
    return ''
  }
  const target = previewVersion.value
  const version = detail.value.versions.find((v) => v.version === target)
  return version?.changelog || ''
})

onMounted(() => {
  loadMarket()
  loadMine()
})

async function loadMarket() {
  marketLoading.value = true
  try {
    market.value = await skillApi.market({
      keyword: keyword.value || undefined,
      category: category.value === 'ALL' ? undefined : category.value
    })
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    marketLoading.value = false
  }
}

async function loadMine() {
  try {
    mine.value = await skillApi.mine()
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

async function openDetail(skill: SkillView) {
  previewVersion.value = null
  editing.value = false
  try {
    detail.value = await skillApi.detail(skill.id)
    drawerVisible.value = true
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

async function openMineDetail(skill: MySkillView) {
  previewVersion.value = null
  editing.value = false
  try {
    detail.value = await skillApi.detail(skill.skillId)
    drawerVisible.value = true
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

async function install(skill: SkillView) {
  try {
    await skillApi.install(skill.id)
    ElMessage.success(`已安装「${skill.name}」`)
    await Promise.all([loadMarket(), loadMine()])
    if (detail.value && detail.value.skill.id === skill.id) {
      detail.value = await skillApi.detail(skill.id)
    }
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

async function toggleInstall(skill: SkillView) {
  if (skill.installed) {
    await openDetail(skill)
    return
  }
  await install(skill)
}

async function upgrade(skill: MySkillView) {
  try {
    await skillApi.install(skill.skillId, skill.latestVersion)
    ElMessage.success(`「${skill.name}」已升级到 v${skill.latestVersion}`)
    await Promise.all([loadMarket(), loadMine()])
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

async function switchStatus(skill: MySkillView, enabled: string | number | boolean) {
  try {
    await skillApi.setStatus(skill.skillId, enabled ? 1 : 0)
    await loadMine()
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

async function uninstall(skill: MySkillView) {
  try {
    await ElMessageBox.confirm(`卸载「${skill.name}」？已安装的方法说明会被移除。`, '卸载技能', {
      type: 'warning',
      confirmButtonText: '卸载',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await skillApi.uninstall(skill.skillId)
    ElMessage.success('已卸载')
    await Promise.all([loadMarket(), loadMine()])
    drawerVisible.value = false
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

async function fork(skill: SkillView) {
  try {
    const copy = await skillApi.fork(skill.id)
    ElMessage.success(`已复制为「${copy.name}」，可以随意改写`)
    await Promise.all([loadMarket(), loadMine()])
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

async function editSkill(skill: MySkillView) {
  await openMineDetail(skill)
  editContent.value = detail.value?.contentMd || skill.contentMd
  editing.value = true
}

async function saveContent() {
  if (!detail.value) {
    return
  }
  try {
    detail.value = await skillApi.saveContent(detail.value.skill.id, editContent.value)
    editing.value = false
    ElMessage.success(`已保存为 v${detail.value.skill.latestVersion}`)
    await Promise.all([loadMarket(), loadMine()])
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

async function viewVersion(version: string) {
  if (!detail.value) {
    return
  }
  previewVersion.value = version
  try {
    const fetched = await skillApi.detail(detail.value.skill.id, version)
    detail.value = { ...detail.value, contentMd: fetched.contentMd }
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

function renderMarkdown(source: string) {
  if (!source) {
    return ''
  }
  const escaped = source.replace(/[&<>]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;' })[c] as string)
  const lines = escaped.split('\n')
  const out: string[] = []
  let inList = false
  for (const line of lines) {
    const heading = /^(#{1,4})\s+(.*)$/.exec(line)
    if (heading) {
      if (inList) {
        out.push('</ul>')
        inList = false
      }
      const level = Math.min(heading[1].length + 3, 6)
      out.push(`<h${level}>${heading[2]}</h${level}>`)
      continue
    }
    if (/^\s*[-*]\s+/.test(line)) {
      if (!inList) {
        out.push('<ul>')
        inList = true
      }
      out.push(`<li>${line.replace(/^\s*[-*]\s+/, '')}</li>`)
      continue
    }
    if (inList) {
      out.push('</ul>')
      inList = false
    }
    if (/^\s*\|/.test(line)) {
      out.push(`<div class="md-table">${line}</div>`)
      continue
    }
    if (!line.trim()) {
      continue
    }
    out.push(`<p>${line}</p>`)
  }
  if (inList) {
    out.push('</ul>')
  }
  return out.join('').replace(/\*\*(.+?)\*\*/g, '<strong>$1</strong>')
}
</script>

<style scoped>
.page {
  padding: 30px 34px 44px;
}

.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  margin-bottom: 8px;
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
  gap: 10px;
}

.tabs :deep(.el-tabs__header) {
  margin-bottom: 18px;
}

.grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(272px, 1fr));
  gap: 14px;
}

.skill-card {
  display: flex;
  flex-direction: column;
  min-height: 190px;
  padding: 16px 17px 14px;
  border: 1px solid var(--border);
  border-radius: 14px;
  background: var(--surface);
  cursor: pointer;
  transition: transform 0.16s ease, border-color 0.16s ease;
}

.skill-card:hover {
  transform: translateY(-2px);
  border-color: var(--border-strong);
}

.card-top {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 9px;
}

.cat {
  padding: 2px 7px;
  border-radius: 5px;
  background: rgba(139, 92, 246, 0.16);
  color: #cbb9ff;
  font-size: 10.5px;
}

.cat.storyboard {
  background: rgba(214, 255, 63, 0.14);
  color: var(--lime);
}

.cat.story {
  background: rgba(245, 181, 68, 0.16);
  color: var(--warn);
}

.cat.interview {
  background: rgba(90, 170, 255, 0.16);
  color: #8ac0ff;
}

.cat.asset {
  background: rgba(61, 220, 151, 0.16);
  color: var(--ok);
}

.official,
.private {
  padding: 2px 6px;
  border-radius: 5px;
  background: rgba(255, 255, 255, 0.06);
  color: var(--muted);
  font-size: 10px;
}

.official {
  background: rgba(214, 255, 63, 0.1);
  color: #cbdf7d;
}

.skill-card h3 {
  font-size: 14.5px;
  font-weight: 600;
}

.summary {
  display: -webkit-box;
  overflow: hidden;
  margin-top: 6px;
  color: var(--muted);
  font-size: 12px;
  line-height: 1.62;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
}

.caps {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  margin-top: 10px;
}

.cap-tag {
  padding: 1px 6px;
  border: 1px solid var(--border);
  border-radius: 4px;
  color: #9aa1ae;
  font-size: 10px;
}

.card-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: auto;
  padding-top: 13px;
  padding-top: 11px;
  border-top: 1px solid var(--border);
}

.meta {
  color: #6d7380;
  font-size: 11px;
}

.btn-ghost.sm {
  height: 26px;
  padding: 0 10px;
  font-size: 11.5px;
}

.btn-ghost.installed {
  border-color: rgba(61, 220, 151, 0.32);
  color: var(--ok);
}

.btn-ghost.danger:hover {
  border-color: rgba(255, 107, 107, 0.5);
  color: var(--danger);
}

.skeleton {
  height: 168px;
  border-radius: 14px;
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

.mine-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.mine-row {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 15px 17px;
  border-radius: 13px;
}

.row-main {
  min-width: 0;
  flex: 1;
}

.row-title {
  display: flex;
  align-items: center;
  gap: 7px;
}

.row-title strong {
  font-size: 14px;
  font-weight: 600;
}

.update-tag {
  padding: 2px 6px;
  border-radius: 5px;
  background: rgba(245, 181, 68, 0.16);
  color: var(--warn);
  font-size: 10px;
}

.row-meta {
  display: flex;
  gap: 12px;
  margin-top: 8px;
  color: #6d7380;
  font-size: 11px;
}

.row-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: none;
}

.drawer {
  display: flex;
  flex-direction: column;
  height: 100%;
  padding: 22px 24px 24px;
}

.drawer-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.drawer-head h2 {
  margin-top: 8px;
  font-size: 19px;
}

.close {
  display: grid;
  width: 30px;
  height: 30px;
  flex: none;
  place-items: center;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: transparent;
  color: var(--muted);
  cursor: pointer;
}

.drawer-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 16px;
  padding-bottom: 16px;
  border-bottom: 1px solid var(--border);
}

.installed-flag {
  color: var(--ok);
  font-size: 12.5px;
}

.versions {
  padding: 14px 0;
  border-bottom: 1px solid var(--border);
}

.versions h4,
.content h4 {
  margin-bottom: 9px;
  color: var(--muted);
  font-size: 11.5px;
  font-weight: 600;
  letter-spacing: 0.04em;
}

.version-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.version-chip {
  padding: 3px 9px;
  border: 1px solid var(--border);
  border-radius: 6px;
  background: transparent;
  color: var(--muted);
  font-size: 11.5px;
  cursor: pointer;
}

.version-chip.active {
  border-color: rgba(139, 92, 246, 0.5);
  background: var(--accent-soft);
  color: #cbb9ff;
}

.changelog {
  margin-top: 8px;
  color: #6d7380;
  font-size: 11.5px;
}

.content {
  overflow: auto;
  flex: 1;
  padding-top: 16px;
}

.editor :deep(textarea) {
  font-family: 'SFMono-Regular', Consolas, monospace;
  font-size: 12.5px;
  line-height: 1.7;
}

.edit-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  margin-top: 12px;
}

.markdown {
  color: #c3c8d2;
  font-size: 13px;
  line-height: 1.78;
}

.markdown :deep(h4),
.markdown :deep(h5),
.markdown :deep(h6) {
  margin: 16px 0 7px;
  color: var(--text);
  font-size: 13.5px;
  font-weight: 600;
}

.markdown :deep(h4:first-child) {
  margin-top: 0;
}

.markdown :deep(p) {
  margin: 5px 0;
}

.markdown :deep(ul) {
  margin: 6px 0;
  padding-left: 18px;
}

.markdown :deep(li) {
  margin: 3px 0;
  list-style: disc;
}

.markdown :deep(strong) {
  color: var(--text);
}

.markdown :deep(.md-table) {
  padding: 4px 0;
  color: #9aa1ae;
  font-family: 'SFMono-Regular', Consolas, monospace;
  font-size: 11.5px;
}

/* 导入技能对话框 */
.import-form {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.import-form label {
  margin-top: 4px;
  color: var(--muted);
  font-size: 12px;
}

.import-file {
  padding: 8px;
  border: 1px dashed var(--border);
  border-radius: 8px;
  background: var(--surface-2);
  color: var(--text);
  font-size: 12px;
}

.import-hint {
  margin: 0;
  color: var(--muted);
  font-size: 11.5px;
}
</style>
