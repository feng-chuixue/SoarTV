/**
 * 画布内容指纹（前端侧）：判断「这次操作到底有没有改到画布内容」。
 *
 * 规则与后端 `SnapshotFingerprint` 对齐：
 * - 算：结构（key/type/title/位置/尺寸/层级）+ 内容（data 里的提示词、URL、参考素材、参数）；
 * - 不算：过程量与 UI 状态（生成状态/进度/任务号/时间戳/面板展开…），也不算视口（滚动/缩放）。
 *
 * 用途：云端拉取期间判断用户有没有在中途编辑，避免 load() 把正在编辑的内容冲掉。
 * 这里不做哈希，直接返回规范化后的 JSON 字符串——只用于内存比较，不需要跨端一致。
 */
const IGNORED_DATA_KEYS = new Set([
  'updatedAt', 'updatedBy',
  'status', 'progress', 'error', 'jobId', 'genStage',
  'promptOpen', 'selected', 'collapsed', 'uploaded'
])

/** 规范化：对象键递归排序、null/undefined 视为缺失、数组保序（顺序是内容语义）。 */
function canonical(value: unknown): unknown {
  if (value === null || value === undefined) {
    return undefined
  }
  if (Array.isArray(value)) {
    return value.map((item) => canonical(item) ?? null)
  }
  if (typeof value === 'object') {
    const source = value as Record<string, unknown>
    const out: Record<string, unknown> = {}
    for (const key of Object.keys(source).sort()) {
      const normalized = canonical(source[key])
      if (normalized !== undefined) {
        out[key] = normalized
      }
    }
    return out
  }
  return value
}

function cleanData(data: unknown): unknown {
  if (data === null || data === undefined) {
    return {}
  }
  if (typeof data !== 'object' || Array.isArray(data)) {
    return canonical(data) ?? {}
  }
  const cleaned = canonical(data) as Record<string, unknown>
  // 只剔顶层：references[] / params{} 里的同名字段是内容，不能跟着剔
  for (const key of IGNORED_DATA_KEYS) {
    delete cleaned[key]
  }
  return cleaned
}

function byKey(a: { key: string }, b: { key: string }): number {
  return a.key < b.key ? -1 : a.key > b.key ? 1 : 0
}

/** 单个节点的内容指纹（与后端 nodeFingerprint 同规则）。 */
export function nodeFingerprint(node: any): string {
  const x = Number(node?.x ?? node?.position?.x ?? 0)
  const y = Number(node?.y ?? node?.position?.y ?? 0)
  return JSON.stringify({
    key: String(node?.key ?? node?.id ?? ''),
    type: String(node?.type ?? ''),
    title: node?.title == null ? '' : String(node.title),
    x: Math.round((Number.isFinite(x) ? x : 0) * 10),
    y: Math.round((Number.isFinite(y) ? y : 0) * 10),
    w: Math.round(Number(node?.width ?? 0)),
    h: Math.round(Number(node?.height ?? 0)),
    z: Math.round(Number(node?.zIndex ?? 0)),
    data: cleanData(node?.data)
  })
}

/** 整图内容指纹：节点/连线按 key 排序，位置四舍五入到 0.1，data 剔除过程量。 */
export function graphFingerprint(nodes: readonly any[], edges: readonly any[] = []): string {
  const nodeItems = (nodes ?? []).map((node) => JSON.parse(nodeFingerprint(node)) as { key: string })
    .sort(byKey)
  const edgeItems = (edges ?? []).map((edge) => ({
    key: String(edge?.key ?? edge?.id ?? ''),
    source: String(edge?.source ?? ''),
    target: String(edge?.target ?? ''),
    sh: edge?.sourceHandle == null ? '' : String(edge.sourceHandle),
    th: edge?.targetHandle == null ? '' : String(edge.targetHandle),
    label: edge?.label == null ? '' : String(edge.label),
    data: cleanData(edge?.data)
  })).sort(byKey)
  // 视口不参与：滚动/缩放/平移从来不算内容改动
  return JSON.stringify({ nodes: nodeItems, edges: edgeItems })
}
