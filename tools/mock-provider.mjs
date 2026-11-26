#!/usr/bin/env node
/**
 * 本地模拟模型渠道，用于端到端验证生成链路（不依赖任何真实厂商 Key）。
 *
 * 覆盖四套协议：
 *   1. OpenAI 兼容：POST /v1/videos + 轮询 + /content 下载、POST /v1/audio/speech、/chat/completions、/images/generations
 *   2. 火山方舟：/volc/api/v3/contents/generations/tasks
 *   3. 可灵：/kling/v1/videos/text2video
 *
 * 触发器：
 *   - 模型名含 fail  → 返回失败状态，用于验证错误回传
 *   - 模型名含 stuck → 永远进行中，用于验证取消能跳出轮询
 * 所有 /v1 与 /kling 接口都要求 Bearer 鉴权，缺失即 401，以此确认后端确实带上了密钥。
 */
import http from 'node:http'
import { readFileSync } from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const PORT = Number(process.env.MOCK_PORT || 9099)
const here = path.dirname(fileURLToPath(import.meta.url))
const fixture = (name) => readFileSync(path.join(here, 'fixtures', name))

const MP4 = fixture('sample.mp4')
const MP3 = fixture('sample.mp3')
const PNG = fixture('sample.png')

const tasks = new Map()
const log = []

function nextId(prefix) {
  return `${prefix}_${Math.random().toString(36).slice(2, 10)}`
}

function readBody(req) {
  return new Promise((resolve) => {
    const chunks = []
    req.on('data', (c) => chunks.push(c))
    req.on('end', () => {
      const raw = Buffer.concat(chunks).toString('utf8')
      try {
        resolve(raw ? JSON.parse(raw) : {})
      } catch {
        resolve({})
      }
    })
  })
}

function json(res, code, payload) {
  const body = JSON.stringify(payload)
  res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8' })
  res.end(body)
}

function binary(res, buffer, mime) {
  res.writeHead(200, { 'Content-Type': mime, 'Content-Length': buffer.length })
  res.end(buffer)
}

function requireAuth(req, res) {
  const auth = req.headers.authorization || ''
  if (!auth.startsWith('Bearer ')) {
    json(res, 401, { error: { message: '缺少 Bearer 鉴权头' } })
    return false
  }
  return true
}

/** 每个任务第 1 次轮询返回进行中，第 2 次完成——既验证轮询，又不把测试拖长。 */
function advance(id) {
  const count = (tasks.get(id) || 0) + 1
  tasks.set(id, count)
  return count
}

/**
 * 画布助手的离线替身：读前端传来的画布快照，按关键词产出一组工具调用。
 * 只用于本地联调，真实能力请连真模型；这里不假装理解长句，命中什么就做什么。
 */
function agentTurn(body) {
  const messages = Array.isArray(body.messages) ? body.messages : []
  const lastUser = [...messages].reverse().find((m) => m.role === 'user')
  const text = String(lastUser?.content || '')
  const snap = readSnapshot(messages)
  const nodes = Array.isArray(snap.nodes) ? snap.nodes : []
  const selection = (Array.isArray(snap.selection) ? snap.selection : []).filter((id) =>
    nodes.some((n) => n.id === id)
  )
  const calls = []
  const call = (name, args) =>
    calls.push({
      id: `call_${calls.length + 1}`,
      type: 'function',
      function: { name: `canvas_${name}`, arguments: JSON.stringify(args) }
    })
  const quoted = text.match(/[「“"]([^」”"]+)[」”"]/)
  const prompt = (quoted ? quoted[1] : text).trim().slice(0, 400)
  const count = /三|3/.test(text) ? 3 : /两|二|2/.test(text) ? 2 : 1
  const kind = (() => {
    if (/分镜图|画面|图/.test(text)) return 'IMAGE'
    if (/分镜脚本|脚本/.test(text)) return 'SCRIPT'
    if (/视频|镜头/.test(text)) return 'VIDEO'
    if (/音频|配音|旁白/.test(text)) return 'AUDIO'
    if (/文本|文案/.test(text)) return 'TEXT'
    return 'IMAGE'
  })()
  const anchor = selection[0] || nodes.find((n) => n.type === 'SCRIPT')?.id || nodes[0]?.id || null
  const targetIds = selection.length
    ? selection
    : nodes.filter((n) => ['IMAGE', 'VIDEO', 'AUDIO', 'TEXT'].includes(n.type) && String(n.prompt || '').trim())
        .slice(0, 3)
        .map((n) => n.id)
  let reply = ''

  const wantsAdd = /新建|添加|加一|加个|创建|拆|来[一两二三3]|做[一两二三3]/.test(text)
  const wantsDelete = /删除|删掉|移除/.test(text)
  const wantsLink = /连线|连起来|连接|接上/.test(text)
  const wantsRename = /改名|重命名|改标题/.test(text)
  const wantsAssets = /资产|入库|存到/.test(text)
  const wantsGenerate = /生成|出图|跑一下|渲染/.test(text)

  if (wantsDelete) {
    const ids = selection.length ? selection : nodes.slice(-1).map((n) => n.id)
    if (ids.length) {
      call('delete_nodes', { ids })
      reply = `已删除 ${ids.length} 个节点。`
    } else {
      reply = '画布上还没有节点可以删除。'
    }
  } else if (wantsLink) {
    const source = selection[0] || nodes[0]?.id
    const target = selection[1] || nodes.find((n) => n.id !== source)?.id
    if (source && target) {
      call('connect_nodes', { sourceId: source, targetId: target })
      reply = '已把两个节点连起来。'
    } else {
      reply = '至少要有两个节点才能连线。'
    }
  } else if (wantsRename) {
    const id = selection[0] || nodes[0]?.id
    if (id) {
      call('update_node', { id, title: quoted ? quoted[1] : '新标题' })
      reply = '标题已更新。'
    } else {
      reply = '先选中一个节点，我才能帮你改名。'
    }
  } else if (wantsAssets) {
    if (targetIds.length) {
      call('save_to_assets', { ids: targetIds })
      reply = `已把 ${targetIds.length} 个节点的产物收进资产库。`
    } else {
      reply = '没有带画面的节点可以入库。'
    }
  } else if (wantsAdd) {
    const total = Math.min(count, 4)
    const names = { IMAGE: '分镜图', VIDEO: '镜头', AUDIO: '旁白', TEXT: '文案', SCRIPT: '分镜脚本' }
    const label = names[kind] || '节点'
    for (let i = 0; i < total; i++) {
      const args = { type: kind, title: `${label} ${i + 1}`, prompt }
      if (i === 0 && anchor) args.connectFrom = anchor
      call('add_node', args)
    }
    reply = `已经在画布上新建 ${total} 个${label}节点${anchor ? '，并接在选中的节点后面' : ''}。`
  } else if (wantsGenerate && targetIds.length) {
    call('generate', { ids: targetIds })
    reply = `已发起 ${targetIds.length} 个节点的生成。`
  } else {
    reply = '我可以新建节点、连线、改提示词、发起生成，或者把产物存进资产库。说一句你想要的结果就行，比如「把这段脚本拆成三张分镜图」。'
  }

  return {
    id: 'chatcmpl-mock-agent',
    choices: [
      {
        index: 0,
        message: { role: 'assistant', content: reply, ...(calls.length ? { tool_calls: calls } : {}) },
        finish_reason: calls.length ? 'tool_calls' : 'stop'
      }
    ]
  }
}

function readSnapshot(messages) {
  const system = messages.find(
    (m) => m.role === 'system' && typeof m.content === 'string' && m.content.startsWith('当前画布：')
  )
  if (!system) return {}
  const raw = system.content.replace(/^当前画布：\s*/, '')
  try {
    return JSON.parse(raw)
  } catch {
    return {}
  }
}

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, `http://127.0.0.1:${PORT}`)
  const p = url.pathname
  log.push(`${req.method} ${p}`)
  console.log(`[mock] ${req.method} ${p}`)

  // ---- 夹具下载 ----
  if (req.method === 'GET' && p.startsWith('/files/')) {
    if (p.endsWith('.mp4')) return binary(res, MP4, 'video/mp4')
    if (p.endsWith('.mp3')) return binary(res, MP3, 'audio/mpeg')
    if (p.endsWith('.png')) return binary(res, PNG, 'image/png')
    return json(res, 404, { error: 'not found' })
  }

  // ---- OpenAI 兼容 ----
  if (p.startsWith('/v1/')) {
    if (!requireAuth(req, res)) return
    const body = req.method === 'POST' ? await readBody(req) : {}

    if (p === '/v1/models') {
      return json(res, 200, {
        object: 'list',
        data: [
          { id: 'gpt-mock', object: 'model' },
          { id: 'img-mock', object: 'model' },
          { id: 'sora-mock', object: 'model' },
          { id: 'tts-mock', object: 'model' }
        ]
      })
    }

    if (p === '/v1/chat/completions') {
      // 带 tools 的是画布助手：按关键词走一遍「工具调用」，方便离线验证前端动作执行。
      if (Array.isArray(body.tools) && body.tools.length > 0) {
        return json(res, 200, agentTurn(body))
      }
      return json(res, 200, {
        id: 'chatcmpl-mock',
        choices: [{ index: 0, message: { role: 'assistant', content: '这是模拟渠道返回的文本。' } }]
      })
    }

    if (p === '/v1/images/generations') {
      return json(res, 200, { data: [{ url: `http://127.0.0.1:${PORT}/files/sample.png` }] })
    }

    if (p === '/v1/videos') {
      const id = nextId('video')
      tasks.set(`model:${id}`, body.model || '')
      tasks.set(id, 0)
      return json(res, 200, { id, object: 'video', status: 'queued', progress: 0 })
    }

    const videoMatch = p.match(/^\/v1\/videos\/([^/]+)(\/content)?$/)
    if (videoMatch) {
      const id = videoMatch[1]
      if (videoMatch[2]) {
        return binary(res, MP4, 'video/mp4')
      }
      const model = tasks.get(`model:${id}`) || ''
      if (model.includes('stuck')) {
        return json(res, 200, { id, status: 'in_progress', progress: 35 })
      }
      if (model.includes('fail')) {
        return json(res, 200, { id, status: 'failed', error: { message: '模拟失败：内容审核未通过' } })
      }
      const count = advance(id)
      if (count < 2) {
        return json(res, 200, { id, status: 'in_progress', progress: 40 })
      }
      return json(res, 200, { id, status: 'completed', progress: 100 })
    }

    if (p === '/v1/audio/speech') {
      if (!body.input) {
        return json(res, 400, { error: { message: 'input 不能为空' } })
      }
      return binary(res, MP3, 'audio/mpeg')
    }

    return json(res, 404, { error: { message: `mock 未实现 ${p}` } })
  }

  // ---- 火山方舟 ----
  if (p.startsWith('/volc/api/v3/contents/generations/tasks')) {
    if (!requireAuth(req, res)) return
    if (req.method === 'POST') {
      const body = await readBody(req)
      const id = nextId('cgt')
      tasks.set(`model:${id}`, body.model || '')
      tasks.set(id, 0)
      return json(res, 200, { id })
    }
    const id = p.split('/').pop()
    const model = tasks.get(`model:${id}`) || ''
    if (model.includes('stuck')) return json(res, 200, { id, status: 'running' })
    if (model.includes('fail')) {
      return json(res, 200, { id, status: 'failed', error: { code: 'OutputAuditFailed', message: '模拟失败：输出审核未通过' } })
    }
    const count = advance(id)
    if (count < 2) return json(res, 200, { id, status: 'running' })
    return json(res, 200, {
      id,
      status: 'succeeded',
      content: { video_url: `http://127.0.0.1:${PORT}/files/sample.mp4` }
    })
  }

  // ---- 可灵 ----
  if (p.startsWith('/kling/v1/videos/text2video')) {
    if (!requireAuth(req, res)) return
    if (req.method === 'POST') {
      const body = await readBody(req)
      const id = nextId('kl')
      tasks.set(`model:${id}`, body.model_name || '')
      tasks.set(id, 0)
      return json(res, 200, { code: 0, message: 'SUCCEED', data: { task_id: id, task_status: 'submitted' } })
    }
    const id = p.split('/').pop()
    const model = tasks.get(`model:${id}`) || ''
    if (model.includes('stuck')) {
      return json(res, 200, { code: 0, data: { task_id: id, task_status: 'processing' } })
    }
    if (model.includes('fail')) {
      return json(res, 200, { code: 0, data: { task_id: id, task_status: 'failed', task_status_msg: '模拟失败：额度不足' } })
    }
    const count = advance(id)
    if (count < 2) return json(res, 200, { code: 0, data: { task_id: id, task_status: 'processing' } })
    return json(res, 200, {
      code: 0,
      data: {
        task_id: id,
        task_status: 'succeed',
        task_result: { videos: [{ id, url: `http://127.0.0.1:${PORT}/files/sample.mp4` }] }
      }
    })
  }

  if (p === '/__log') return json(res, 200, log.slice(-200))
  return json(res, 404, { error: { message: `mock 未实现 ${req.method} ${p}` } })
})

server.listen(PORT, '127.0.0.1', () => {
  console.log(`[mock] listening on http://127.0.0.1:${PORT}`)
  console.log(`[mock]   OpenAI 兼容 base: http://127.0.0.1:${PORT}/v1`)
  console.log(`[mock]   火山方舟  base: http://127.0.0.1:${PORT}/volc/api/v3`)
  console.log(`[mock]   可灵      base: http://127.0.0.1:${PORT}/kling/v1`)
})
