<template>
  <Transition name="agent">
    <aside v-if="open" class="agent-panel" @contextmenu.stop>
      <header class="ag-head">
        <span class="ag-orb"><el-icon :size="13"><MagicStick /></el-icon></span>
        <div class="ag-title">
          <strong>Agent</strong>
          <small>{{ modelLabel }} · 直接操作节点</small>
        </div>
        <button type="button" class="ag-icon" title="新建对话" @click="newSession">
          <el-icon :size="13"><Plus /></el-icon>
        </button>
        <button
          type="button"
          class="ag-icon"
          :class="{ on: historyOpen }"
          title="对话记录"
          @click="historyOpen = !historyOpen"
        >
          <el-icon :size="13"><Clock /></el-icon>
        </button>
        <button type="button" class="ag-x" title="关闭" @click="$emit('close')">
          <el-icon :size="13"><Close /></el-icon>
        </button>
      </header>

      <div v-if="historyOpen" class="ag-history">
        <header class="ag-hist-head">
          <span>对话记录</span>
          <button type="button" class="ag-hist-close" @click="historyOpen = false">
            <el-icon :size="11"><Close /></el-icon>
          </button>
        </header>
        <div class="ag-hist-list">
          <div
            v-for="item in sessions"
            :key="item.id"
            class="ag-hist-row"
            :class="{ on: item.id === activeId }"
            @click="switchSession(item.id)"
          >
            <span class="ag-hist-title">{{ item.title || '新对话' }}</span>
            <span class="ag-hist-time">{{ timeLabel(item.updatedAt) }}</span>
            <button type="button" class="ag-hist-del" title="删除这条记录" @click.stop="removeSession(item.id)">
              <el-icon :size="11"><Delete /></el-icon>
            </button>
          </div>
        </div>
        <p v-if="sessions.length === 0" class="ag-hist-empty">还没有对话记录</p>
      </div>

      <div ref="logRef" class="ag-log">
        <div v-if="turns.length === 0" class="ag-empty">
          <p class="ag-hello">我可以直接改这张画布。</p>
          <p class="ag-sub">新建节点、连线、写提示词、发起生成、把画面收进资产库——说一句就行，改错可以 ⌘Z 撤销。</p>
          <div class="ag-starters">
            <button v-for="item in starters" :key="item" type="button" @click="send(item)">{{ item }}</button>
          </div>
          <p v-if="selection.length" class="ag-sel">
            已选中 {{ selection.length }} 个节点，我会优先处理它们。
          </p>
        </div>

        <div v-for="turn in turns" :key="turn.id" class="ag-turn" :class="turn.role">
          <div class="ag-bubble">
            <p v-if="turn.text" class="ag-text">{{ turn.text }}</p>
            <div v-if="turn.actions && turn.actions.length" class="ag-acts">
              <div v-for="(act, index) in turn.actions" :key="index" class="ag-act">
                <span class="ag-act-name">{{ labelOf(act) }}</span>
                <span class="ag-act-detail">{{ detailOf(act) }}</span>
              </div>
            </div>
            <p v-if="turn.status === 'loading'" class="ag-run"><i />思考中…</p>
            <p v-else-if="turn.status === 'running'" class="ag-run"><i />正在改画布…</p>
            <p v-if="turn.status === 'done' && !turn.actions?.length" class="ag-noop">本轮没有产生画布修改</p>
            <p v-if="turn.result" class="ag-result">{{ turn.result }}</p>
            <p v-if="turn.error" class="ag-error">{{ turn.error }}</p>
          </div>
        </div>
      </div>

      <footer class="ag-foot">
        <div class="ag-input" :class="{ busy }">
          <textarea
            v-model="draft"
            rows="2"
            placeholder="让 Agent 改画布，例如：把选中的图片做成 5 秒镜头"
            @keydown.enter.meta.prevent="send()"
            @keydown.enter.ctrl.prevent="send()"
            @keydown.stop
          />
          <button v-if="!busy" type="button" class="ag-send" :disabled="!draft.trim()" @click="send()">
            <el-icon :size="14"><Promotion /></el-icon>
          </button>
          <button v-else type="button" class="ag-send stop" title="停止" @click="stop()">
            <el-icon :size="14"><VideoPause /></el-icon>
          </button>
        </div>
        <p class="ag-tip">⌘↵ 发送 · 每次改动只记一步撤销</p>
      </footer>
    </aside>
  </Transition>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { Clock, Close, Delete, MagicStick, Plus, Promotion, VideoPause } from '@element-plus/icons-vue'
import { agentApi } from '@/api'
import { apiErrorMessage } from '@/api/http'
import { ACTION_LABEL, actionDetail, AGENT_STARTERS, type AgentAction, type AgentTurn } from './agent'

const props = defineProps<{
  open: boolean
  canvasId: number
  selection: string[]
  snapshot: { nodes: unknown[]; edges: unknown[]; selection: string[] }
  model?: string
}>()

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'execute', actions: AgentAction[], done: (summary: string, ok: boolean) => void): void
}>()

const starters = AGENT_STARTERS
const turns = ref<AgentTurn[]>([])
const draft = ref('')
const busy = ref(false)

/* ---------- 多会话与本地记录 ---------- */
interface AgentSession {
  id: string
  title: string
  createdAt: number
  updatedAt: number
  turns: AgentTurn[]
}

const STORAGE_KEY = `soartv.agent.sessions.${props.canvasId}`
const sessions = ref<AgentSession[]>([])
const activeId = ref('')
const historyOpen = ref(false)
let persistTimer: ReturnType<typeof setTimeout> | null = null

function uid() {
  return `s-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 6)}`
}

function loadSessions(): AgentSession[] {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    const list = raw ? JSON.parse(raw) : []
    return Array.isArray(list) ? (list as AgentSession[]) : []
  } catch {
    return []
  }
}

function titleFromTurns(list: AgentTurn[]): string {
  const first = list.find((turn) => turn.role === 'user' && turn.text.trim())
  const text = first?.text.trim() ?? '新对话'
  return text.length > 18 ? `${text.slice(0, 18)}…` : text
}

function persist() {
  const current = sessions.value.find((item) => item.id === activeId.value)
  if (current) {
    current.turns = turns.value
    current.updatedAt = Date.now()
    if (!current.title || current.title === '新对话') {
      current.title = titleFromTurns(turns.value)
    }
  }
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(sessions.value))
  } catch {
    // 隐身模式忽略
  }
}

function schedulePersist() {
  if (persistTimer) {
    clearTimeout(persistTimer)
  }
  persistTimer = setTimeout(persist, 400)
}

function newSession() {
  persist()
  const session: AgentSession = {
    id: uid(),
    title: '新对话',
    createdAt: Date.now(),
    updatedAt: Date.now(),
    turns: []
  }
  sessions.value.unshift(session)
  activeId.value = session.id
  turns.value = []
  historyOpen.value = false
  persist()
}

function switchSession(id: string) {
  if (id === activeId.value) {
    historyOpen.value = false
    return
  }
  persist()
  const session = sessions.value.find((item) => item.id === id)
  if (!session) {
    return
  }
  activeId.value = id
  turns.value = JSON.parse(JSON.stringify(session.turns ?? [])) as AgentTurn[]
  historyOpen.value = false
  nextTick(scrollToBottom)
}

function removeSession(id: string) {
  sessions.value = sessions.value.filter((item) => item.id !== id)
  if (activeId.value === id) {
    const next = sessions.value[0]
    if (next) {
      activeId.value = next.id
      turns.value = JSON.parse(JSON.stringify(next.turns ?? [])) as AgentTurn[]
    } else {
      newSession()
      return
    }
  }
  persist()
}

function timeLabel(time: number) {
  if (!time) {
    return ''
  }
  const date = new Date(time)
  const today = new Date()
  const sameDay = date.toDateString() === today.toDateString()
  return sameDay
    ? `${String(date.getHours()).padStart(2, '0')}:${String(date.getMinutes()).padStart(2, '0')}`
    : `${date.getMonth() + 1}/${date.getDate()}`
}

onMounted(() => {
  sessions.value = loadSessions()
  const first = sessions.value[0]
  if (first) {
    activeId.value = first.id
    turns.value = JSON.parse(JSON.stringify(first.turns ?? [])) as AgentTurn[]
    nextTick(scrollToBottom)
  } else {
    newSession()
  }
})

onBeforeUnmount(() => {
  if (persistTimer) {
    clearTimeout(persistTimer)
  }
  persist()
})
const logRef = ref<HTMLElement | null>(null)
const modelLabel = computed(() => props.model || '画布助手')
let seq = 0
let runToken = 0

watch(turns, schedulePersist, { deep: true })

watch(
  () => props.open,
  (open) => {
    if (open) {
      nextTick(scrollToBottom)
    }
  }
)

async function scrollToBottom() {
  await nextTick()
  const el = logRef.value
  if (el) {
    el.scrollTop = el.scrollHeight
  }
}

function labelOf(act: AgentAction) {
  return ACTION_LABEL[act.action] ?? act.action
}

function detailOf(act: AgentAction) {
  return actionDetail(act)
}

/** 单轮动作上限（与后端 AgentService.MAX_ACTIONS 对齐）：打满说明还有剩余，自动续轮。 */
const ACTIONS_PER_ROUND = 20
const MAX_AUTO_ROUNDS = 4
let autoRounds = 0

async function send(preset?: string, silent = false) {
  const text = (preset ?? draft.value).trim()
  if (!text || busy.value) {
    return
  }
  if (!silent) {
    autoRounds = 0
  }
  const history = turns.value
    .filter((turn) => turn.text)
    .slice(-12)
    .map((turn) => ({ role: turn.role, content: turn.text }))

  draft.value = ''
  if (!silent) {
    turns.value.push({ id: `t${++seq}`, role: 'user', text })
  }
  // 用 reactive 包一层：父组件执行完动作后还要回写结果，原始对象改了不会触发重渲染。
  const pending = reactive<AgentTurn>({ id: `t${++seq}`, role: 'assistant', text: '', status: 'loading' })
  turns.value.push(pending)
  busy.value = true
  const token = ++runToken
  scrollToBottom()

  try {
    const result = await agentApi.chat({
      canvasId: props.canvasId,
      message: text,
      history,
      snapshot: props.snapshot
    })
    if (token !== runToken) {
      return
    }
    pending.text = result.reply
    pending.actions = result.actions ?? []
    if (pending.actions.length > 0) {
      pending.status = 'running'
      emit('execute', pending.actions, (summary, ok) => {
        pending.status = ok ? 'done' : 'error'
        pending.result = summary
        // 打满单轮上限 = 还有活没干完：自动接着做，不用用户再说「继续」
        const count = pending.actions?.length ?? 0
        const truncated = ok && count >= ACTIONS_PER_ROUND
        if (truncated && autoRounds < MAX_AUTO_ROUNDS) {
          autoRounds += 1
          setTimeout(() => {
            void send('继续刚才剩下的改动，不要重复已完成的部分', true)
          }, 450)
        } else {
          autoRounds = 0
        }
      })
    } else {
      pending.status = 'done'
      autoRounds = 0
    }
  } catch (e) {
    if (token !== runToken) {
      return
    }
    pending.status = 'error'
    pending.error = apiErrorMessage(e)
  } finally {
    if (token === runToken) {
      busy.value = false
    }
    scrollToBottom()
  }
}

/** 请求没法真正中断，就让回来的结果作废，避免它再改画布。 */
function stop() {
  if (!busy.value) {
    return
  }
  runToken++
  busy.value = false
  const last = [...turns.value].reverse().find((turn) => turn.role === 'assistant')
  if (last && (last.status === 'loading' || last.status === 'running')) {
    last.status = 'error'
    last.error = '已取消，这条回复不会再改动画布。'
  }
}

defineExpose({ send })
</script>

<style scoped>
/* 标题栏的系统按钮（新建 / 记录） */
.ag-icon {
  display: grid;
  width: 24px;
  height: 24px;
  place-items: center;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--muted);
  cursor: pointer;
}

.ag-icon:hover,
.ag-icon.on {
  background: rgba(127, 127, 127, 0.14);
  color: var(--text);
}

/* 对话记录 */
.ag-history {
  max-height: 46%;
  overflow: auto;
  padding: 8px 10px 10px;
  border-bottom: 1px solid var(--line);
  background: var(--surface-2, rgba(127, 127, 127, 0.06));
}

.ag-hist-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 2px 2px 8px;
  color: var(--muted);
  font-size: 11.5px;
}

.ag-hist-close {
  display: grid;
  width: 20px;
  height: 20px;
  place-items: center;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: inherit;
  cursor: pointer;
}

.ag-hist-close:hover {
  background: rgba(127, 127, 127, 0.14);
}

.ag-hist-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.ag-hist-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 8px;
  border-radius: 7px;
  cursor: pointer;
}

.ag-hist-row:hover,
.ag-hist-row.on {
  background: var(--surface-3, rgba(127, 127, 127, 0.12));
}

.ag-hist-title {
  flex: 1;
  overflow: hidden;
  font-size: 12px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ag-hist-time {
  color: var(--faint, var(--muted));
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
}

.ag-hist-del {
  display: grid;
  width: 18px;
  height: 18px;
  place-items: center;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--muted);
  cursor: pointer;
  opacity: 0;
}

.ag-hist-row:hover .ag-hist-del {
  opacity: 1;
}

.ag-hist-del:hover {
  color: #f87171;
}

.ag-hist-empty {
  padding: 14px 4px;
  color: var(--muted);
  font-size: 11.5px;
  text-align: center;
}

.agent-panel {
  position: absolute;
  z-index: 42;
  top: 58px;
  right: 14px;
  bottom: 78px;
  display: flex;
  width: 384px;
  flex-direction: column;
  border: 1px solid var(--cv-node-border);
  border-radius: 14px;
  background: var(--cv-panel, var(--cv-popover));
  box-shadow: 0 22px 60px rgba(0, 0, 0, 0.42);
  backdrop-filter: blur(20px);
  color: var(--cv-text);
}

.ag-head {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 11px 12px;
  border-bottom: 1px solid var(--cv-divider);
}

.ag-orb {
  display: grid;
  width: 26px;
  height: 26px;
  place-items: center;
  border-radius: 8px;
  background: linear-gradient(135deg, #7c5cff, #38bdc1);
  color: #fff;
}

.ag-title {
  display: flex;
  min-width: 0;
  flex: 1;
  flex-direction: column;
  gap: 2px;
}

.ag-title strong {
  font-size: 13px;
  font-weight: 600;
}

.ag-title small {
  overflow: hidden;
  color: var(--cv-muted);
  font-size: 10.5px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ag-x {
  display: grid;
  width: 24px;
  height: 24px;
  place-items: center;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--cv-muted);
  cursor: pointer;
}

.ag-x:hover {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.ag-log {
  display: flex;
  overflow-y: auto;
  flex: 1;
  flex-direction: column;
  gap: 10px;
  padding: 12px;
}

.ag-empty {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 6px 2px;
}

.ag-hello {
  font-size: 13px;
  font-weight: 600;
}

.ag-sub {
  color: var(--cv-muted);
  font-size: 11.5px;
  line-height: 1.75;
}

.ag-starters {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-top: 4px;
}

.ag-starters button {
  padding: 8px 10px;
  border: 1px solid var(--cv-node-border);
  border-radius: 9px;
  background: var(--cv-surface-2, transparent);
  color: var(--cv-text);
  font-family: inherit;
  font-size: 12px;
  text-align: left;
  cursor: pointer;
}

.ag-starters button:hover {
  border-color: var(--cv-accent-line);
  color: var(--cv-accent, #a78bfa);
}

.ag-sel {
  margin-top: 2px;
  color: var(--cv-faint);
  font-size: 11px;
}

.ag-turn {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.ag-turn.user {
  align-items: flex-end;
}

.ag-bubble {
  max-width: 100%;
  padding: 9px 11px;
  border-radius: 11px;
  background: var(--cv-surface-3, rgba(255, 255, 255, 0.06));
}

.ag-turn.user .ag-bubble {
  background: linear-gradient(135deg, rgba(124, 92, 255, 0.28), rgba(56, 189, 193, 0.22));
}

.ag-text {
  font-size: 12.5px;
  line-height: 1.72;
  white-space: pre-wrap;
}

.ag-acts {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin-top: 8px;
  padding-top: 7px;
  border-top: 1px dashed var(--cv-divider);
}

.ag-act {
  display: flex;
  align-items: baseline;
  gap: 7px;
  font-size: 11px;
}

.ag-act-name {
  flex: 0 0 auto;
  padding: 0 6px;
  border-radius: 4px;
  background: rgba(127, 127, 127, 0.16);
  color: var(--cv-text, inherit);
  line-height: 17px;
}

.ag-act-detail {
  overflow: hidden;
  color: var(--cv-muted);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ag-run {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-top: 6px;
  color: var(--cv-muted);
  font-size: 11px;
}

.ag-run i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #4fd1d6;
  animation: ag-pulse 1.1s ease-in-out infinite;
}

@keyframes ag-pulse {
  0%, 100% { opacity: 0.25; }
  50% { opacity: 1; }
}

.ag-result {
  margin-top: 6px;
  color: var(--cv-muted);
  font-size: 11px;
}

.ag-noop {
  margin-top: 6px;
  color: #e0a03a;
  font-size: 11px;
}

.ag-error {
  margin-top: 6px;
  color: #ff9b9b;
  font-size: 11px;
  line-height: 1.6;
}

.ag-foot {
  padding: 10px 12px 11px;
  border-top: 1px solid var(--cv-divider);
}

.ag-input {
  display: flex;
  align-items: flex-end;
  gap: 8px;
  padding: 8px 8px 8px 10px;
  border: 1px solid var(--cv-node-border);
  border-radius: 11px;
  background: var(--cv-surface, rgba(255, 255, 255, 0.04));
}

.ag-input:focus-within {
  border-color: var(--cv-accent-line);
}

.ag-input textarea {
  min-height: 34px;
  max-height: 96px;
  flex: 1;
  border: 0;
  background: transparent;
  color: var(--cv-text);
  font-family: inherit;
  font-size: 12.5px;
  line-height: 1.65;
  outline: none;
  resize: none;
}

.ag-send {
  display: grid;
  width: 28px;
  height: 28px;
  flex: 0 0 auto;
  place-items: center;
  border: 0;
  border-radius: 9px;
  background: linear-gradient(135deg, #7c5cff, #38bdc1);
  color: #fff;
  cursor: pointer;
}

.ag-send:disabled {
  opacity: 0.4;
  cursor: default;
}

.ag-send.stop {
  background: rgba(248, 113, 113, 0.85);
}

.ag-tip {
  margin-top: 7px;
  color: var(--cv-faint);
  font-size: 10px;
}

.agent-enter-active,
.agent-leave-active {
  transition: opacity 0.16s ease, transform 0.16s ease;
}

.agent-enter-from,
.agent-leave-to {
  opacity: 0;
  transform: translateX(12px);
}
</style>
