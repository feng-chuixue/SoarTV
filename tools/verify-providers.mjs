#!/usr/bin/env node
/**
 * 端到端验证视频/音频生成链路。
 * 依赖：tools/mock-provider.mjs 已启动（默认 9099）、后端已启动（默认 8081）。
 *
 *   node tools/mock-provider.mjs
 *   node tools/verify-providers.mjs
 */
const BASE = process.env.API_BASE || 'http://127.0.0.1:8081'
const MOCK = process.env.MOCK_BASE || 'http://127.0.0.1:9099'
const USER = process.env.ADMIN_USERNAME || 'admin'
const PASS = process.env.ADMIN_PASSWORD || 'Admin@123456'

let token = ''
let passed = 0
let failed = 0

function ok(name, extra = '') {
  passed++
  console.log(`  ✅ ${name}${extra ? ' — ' + extra : ''}`)
}

function bad(name, detail) {
  failed++
  console.log(`  ❌ ${name} — ${detail}`)
}

async function api(method, path, body) {
  const res = await fetch(BASE + path, {
    method,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {})
    },
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  const text = await res.text()
  let json = null
  try {
    json = text ? JSON.parse(text) : null
  } catch {
    json = { raw: text }
  }
  return { status: res.status, body: json }
}

async function login() {
  const res = await api('POST', '/api/auth/login', { username: USER, password: PASS })
  if (res.status !== 200 || !res.body?.data?.accessToken) {
    throw new Error(`登录失败: ${res.status} ${JSON.stringify(res.body)}`)
  }
  token = res.body.data.accessToken
  ok('登录', `token 长度 ${token.length}`)
}

async function createChannel(name, protocol, baseUrl) {
  const res = await api('POST', '/api/model-channels', {
    name,
    protocol,
    baseUrl,
    apiKey: 'sk-mock-key-for-provider-test',
    enabled: true,
    isDefault: false
  })
  if (res.status !== 200) throw new Error(`建渠道失败 ${name}: ${JSON.stringify(res.body)}`)
  return res.body.data.id
}

async function addModel(channelId, modelKey, capability) {
  const res = await api('POST', '/api/models', {
    channelId,
    modelKey,
    displayName: modelKey,
    capability
  })
  if (res.status !== 200 && res.status !== 201) {
    // 已存在时忽略
    if (!JSON.stringify(res.body).includes('重复')) {
      throw new Error(`加模型失败 ${modelKey}: ${JSON.stringify(res.body)}`)
    }
  }
}

async function waitJob(jobId, timeoutMs = 60000) {
  const deadline = Date.now() + timeoutMs
  let last = null
  while (Date.now() < deadline) {
    const res = await api('GET', `/api/jobs/${jobId}`)
    last = res.body?.data
    if (last && ['SUCCEEDED', 'FAILED', 'CANCELED'].includes(last.status)) {
      return last
    }
    await new Promise((r) => setTimeout(r, 700))
  }
  return last
}

async function submitNodeJob(canvasId, nodeKey, capability, channelId, modelKey, prompt, params) {
  const res = await api('POST', '/api/jobs', {
    capability,
    channelId,
    modelKey,
    prompt,
    canvasId,
    nodeKey,
    params
  })
  if (res.status !== 200) throw new Error(`提交任务失败: ${JSON.stringify(res.body)}`)
  return res.body.data.id
}

async function checkStoredFile(url) {
  const res = await fetch(BASE + url)
  const buf = Buffer.from(await res.arrayBuffer())
  return { status: res.status, type: res.headers.get('content-type'), size: buf.length, head: buf.subarray(4, 8).toString() }
}

async function main() {
  console.log(`\n== 目标：${BASE} 模拟渠道：${MOCK} ==\n`)
  await login()

  const openai = await createChannel('模拟 · OpenAI 兼容', 'OPENAI', `${MOCK}/v1`)
  await addModel(openai, 'sora-mock', 'VIDEO')
  await addModel(openai, 'tts-mock', 'AUDIO')
  await addModel(openai, 'gpt-mock', 'TEXT')
  await addModel(openai, 'img-mock', 'IMAGE')
  await addModel(openai, 'fail-video', 'VIDEO')
  ok('建渠道：OpenAI 兼容（视频/音频/文本/图片模型）')

  const volc = await createChannel('模拟 · 火山方舟', 'VOLC', `${MOCK}/volc/api/v3`)
  await addModel(volc, 'doubao-seedance-mock', 'VIDEO')
  ok('建渠道：火山方舟')

  const kling = await createChannel('模拟 · 可灵', 'KLING', `${MOCK}/kling/v1`)
  await addModel(kling, 'kling-mock', 'VIDEO')
  await addModel(kling, 'stuck-video', 'VIDEO')
  ok('建渠道：可灵')

  // 画布与三个待生成节点
  const proj = await api('POST', '/api/projects', { name: '生成链路验证', description: 'provider 端到端', folder: '默认' })
  if (proj.status !== 200) throw new Error(`建项目失败: ${JSON.stringify(proj.body)}`)
  const projectId = proj.body.data.id
  const canvases = await api('GET', `/api/projects/${projectId}/canvases`)
  const canvasId = canvases.body.data[0].id
  await api('PUT', `/api/canvases/${canvasId}/graph`, {
    nodes: [
      { key: 'video-openai', type: 'VIDEO', title: 'OpenAI 视频', x: 100, y: 100, zIndex: 0, status: 'IDLE', data: { prompt: '深海镜头推进', size: '1280x720', duration: '8' } },
      { key: 'video-volc', type: 'VIDEO', title: '方舟视频', x: 420, y: 100, zIndex: 0, status: 'IDLE', data: { prompt: '雨夜街道', size: '720x1280', duration: '5' } },
      { key: 'video-kling', type: 'VIDEO', title: '可灵视频', x: 740, y: 100, zIndex: 0, status: 'IDLE', data: { prompt: '雪山日出', size: '1280x720', duration: '5' } },
      { key: 'audio-openai', type: 'AUDIO', title: '旁白配音', x: 100, y: 360, zIndex: 0, status: 'IDLE', data: { prompt: '那一年，我们在深海听见了回声。', voice: 'nova', format: 'mp3' } },
      { key: 'video-fail', type: 'VIDEO', title: '失败用例', x: 420, y: 360, zIndex: 0, status: 'IDLE', data: { prompt: '触发失败' } },
      { key: 'video-cancel', type: 'VIDEO', title: '取消用例', x: 740, y: 360, zIndex: 0, status: 'IDLE', data: { prompt: '永不完成' } },
      { key: 'text-openai', type: 'TEXT', title: '回归用例', x: 100, y: 560, zIndex: 0, status: 'IDLE', data: { prompt: '写一句旁白' } },
      { key: 'img-openai', type: 'IMAGE', title: '回归用例', x: 420, y: 560, zIndex: 0, status: 'IDLE', data: { prompt: '海底画面', size: '1024x1024' } }
    ],
    edges: [],
    viewport: '{"x":0,"y":0,"zoom":1}'
  })
  ok('准备画布与节点')

  // 1. OpenAI 视频
  console.log('\n-- OpenAI 兼容视频协议 --')
  const openaiJobId = await submitNodeJob(canvasId, 'video-openai', 'VIDEO', openai, 'sora-mock', '深海镜头推进，冷蓝光', {
    size: '1280x720',
    duration: '8',
    ratio: '16:9'
  })
  const openaiJob = await waitJob(openaiJobId)
  if (openaiJob.status === 'SUCCEEDED') {
    ok('任务成功', `progress=${openaiJob.progress}`)
    const file = await checkStoredFile(openaiJob.resultAssetUrl)
    if (file.status === 200 && file.size > 1000) ok('产物已落盘', `${file.size} bytes, ${file.type}`)
    else bad('产物落盘', JSON.stringify(file))
  } else {
    bad('任务成功', `${openaiJob.status} ${openaiJob.errorMessage}`)
  }

  // 2. 火山方舟
  console.log('\n-- 火山方舟视频协议 --')
  const volcJobId = await submitNodeJob(canvasId, 'video-volc', 'VIDEO', volc, 'doubao-seedance-mock', '雨夜街道，霓虹反光', {
    size: '720x1280',
    duration: '5',
    ratio: '9:16'
  })
  const volcJob = await waitJob(volcJobId)
  if (volcJob.status === 'SUCCEEDED') ok('任务成功', `progress=${volcJob.progress}`)
  else bad('任务成功', `${volcJob.status} ${volcJob.errorMessage}`)

  // 3. 可灵
  console.log('\n-- 可灵视频协议 --')
  const klingJobId = await submitNodeJob(canvasId, 'video-kling', 'VIDEO', kling, 'kling-mock', '雪山日出，镜头缓慢上摇', {
    size: '1280x720',
    duration: '5',
    ratio: '16:9'
  })
  const klingJob = await waitJob(klingJobId)
  if (klingJob.status === 'SUCCEEDED') ok('任务成功', `progress=${klingJob.progress}`)
  else bad('任务成功', `${klingJob.status} ${klingJob.errorMessage}`)

  // 4. TTS
  console.log('\n-- 语音合成 --')
  const audioJobId = await submitNodeJob(canvasId, 'audio-openai', 'AUDIO', openai, 'tts-mock', '那一年，我们在深海听见了回声。', {
    voice: 'nova',
    format: 'mp3'
  })
  const audioJob = await waitJob(audioJobId)
  if (audioJob.status === 'SUCCEEDED') {
    const file = await checkStoredFile(audioJob.resultAssetUrl)
    if (file.type?.includes('audio') && file.size > 1000) ok('音频落盘', `${file.size} bytes, ${file.type}`)
    else bad('音频落盘', JSON.stringify(file))
  } else {
    bad('语音合成', `${audioJob.status} ${audioJob.errorMessage}`)
  }

  // 5. 文本与图片回归（ProviderHttp 重构后必须仍然可用）
  console.log('\n-- 文本 / 图片回归 --')
  const textJobId = await submitNodeJob(canvasId, 'text-openai', 'TEXT', openai, 'gpt-mock', '写一句旁白', {})
  const textJob = await waitJob(textJobId)
  if (textJob.status === 'SUCCEEDED' && textJob.resultText) ok('文本生成', textJob.resultText.slice(0, 18))
  else bad('文本生成', `${textJob.status} ${textJob.errorMessage}`)

  const imgJobId = await submitNodeJob(canvasId, 'img-openai', 'IMAGE', openai, 'img-mock', '海底画面', { size: '1024x1024' })
  const imgJob = await waitJob(imgJobId)
  if (imgJob.status === 'SUCCEEDED' && imgJob.resultAssetUrl) {
    const file = await checkStoredFile(imgJob.resultAssetUrl)
    if (file.type?.includes('image') && file.size > 500) ok('图片生成落盘', `${file.size} bytes, ${file.type}`)
    else bad('图片生成落盘', JSON.stringify(file))
  } else {
    bad('图片生成', `${imgJob.status} ${imgJob.errorMessage}`)
  }

  // 6. 失败透传
  console.log('\n-- 失败原因回传 --')
  const failId = await submitNodeJob(canvasId, 'video-fail', 'VIDEO', openai, 'fail-video', '触发失败', {})
  const failJob = await waitJob(failId)
  if (failJob.status === 'FAILED' && /模拟失败/.test(failJob.errorMessage || '')) {
    ok('渠道错误已透传', failJob.errorMessage)
  } else {
    bad('渠道错误已透传', `${failJob.status} ${failJob.errorMessage}`)
  }

  // 6. 取消能跳出轮询
  console.log('\n-- 取消长任务 --')
  const stuckId = await submitNodeJob(canvasId, 'video-cancel', 'VIDEO', kling, 'stuck-video', '永不完成的任务', {})
  await new Promise((r) => setTimeout(r, 1500))
  const cancelRes = await api('POST', `/api/jobs/${stuckId}/cancel`)
  if (cancelRes.status === 200) ok('取消请求已受理')
  else bad('取消请求', JSON.stringify(cancelRes.body))
  await new Promise((r) => setTimeout(r, 5000))
  const afterCancel = await api('GET', `/api/jobs/${stuckId}`)
  if (afterCancel.body?.data?.status === 'CANCELED') ok('取消后任务保持 CANCELED', '未被回写成 FAILED')
  else bad('取消后状态', afterCancel.body?.data?.status)

  // 7. 节点回写
  console.log('\n-- 画布节点回写 --')
  const canvas = await api('GET', `/api/canvases/${canvasId}`)
  const nodes = canvas.body?.data?.nodes ?? []
  for (const [key, label] of [['video-openai', 'OpenAI 视频'], ['video-volc', '方舟视频'], ['video-kling', '可灵视频'], ['audio-openai', '旁白配音']]) {
    const node = nodes.find((n) => n.key === key)
    const url = node?.data?.url
    if (node?.status === 'DONE' && typeof url === 'string' && url.startsWith('/files/')) {
      ok(`${label} 节点已回写产物地址`, url.slice(-24))
    } else {
      bad(`${label} 节点回写`, `status=${node?.status} url=${url}`)
    }
  }

  // 8. 资产品类
  const assets = await api('GET', '/api/assets?page=1&size=20')
  const list = assets.body?.data?.items ?? assets.body?.data?.records ?? []
  const videoCount = list.filter((a) => a.type === 'VIDEO').length
  const audioCount = list.filter((a) => a.type === 'AUDIO').length
  if (videoCount >= 3) ok('素材库含视频资产', `${videoCount} 个`)
  else bad('素材库视频资产', String(videoCount))
  if (audioCount >= 1) ok('素材库含音频资产', `${audioCount} 个`)
  else bad('素材库音频资产', String(audioCount))

  // 清理验证用的渠道与项目，避免污染真实配置
  for (const id of [openai, volc, kling]) {
    await api('DELETE', `/api/model-channels/${id}`)
  }
  await api('DELETE', `/api/projects/${projectId}`)
  console.log('\n  （已清理验证用渠道与项目）')

  console.log(`\n== 结果：通过 ${passed}，失败 ${failed} ==\n`)
  process.exit(failed === 0 ? 0 : 1)
}

main().catch((e) => {
  console.error('验证脚本异常：', e.message)
  process.exit(1)
})
