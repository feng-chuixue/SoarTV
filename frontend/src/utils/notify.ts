import { ElMessage } from 'element-plus'

/** 相同错误在窗口期内只弹一次：自动保存/任务轮询超时会连续抛同一条 60s 超时提示。 */
const DEDUPE_MS = 10000
const lastShown = new Map<string, number>()

export function notifyError(message: string) {
  let text = (message || '操作失败').trim()
  // axios 的原始超时文案对用户没有意义，换成能看懂的话
  if (/timeout of \d+ms exceeded/i.test(text)) {
    text = '请求超时：后端暂时没有响应，请稍后重试'
  }
  const now = Date.now()
  const last = lastShown.get(text) ?? 0
  if (now - last < DEDUPE_MS) {
    return
  }
  lastShown.set(text, now)
  ElMessage.error(text)
}
