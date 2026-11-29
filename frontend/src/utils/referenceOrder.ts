/**
 * 参考素材顺序对齐提示词里的 @ 引用顺序。
 *
 * 上游（MiniMax H3 等）只按 content[] 的数组顺序理解参考图，不认名字：
 * 提示词里先说「@赵宏山」、参考数组却先给「魏总」，模型就会把两个人对调——
 * 实测出现过角色图串位。所以提交前按 @ 在提示词里首次出现的顺序排一遍。
 *
 * 规则：
 * - 没被 @ 引用的素材保持原有相对顺序，排在最后（场景图、尾帧视频等）；
 * - 同名素材（比如「魏总」的图片和音频）按原数组顺序依次消费；
 * - 提示词里没有任何 @ 时原样返回。
 */
export interface OrderedReference {
  url: string
  type?: string
  name?: string
}

export function orderReferencesByPrompt<T extends OrderedReference>(
  promptText: string,
  references: T[]
): T[] {
  if (!promptText || !Array.isArray(references) || references.length < 2) {
    return references
  }
  const titles = [...new Set(
    references.map((item) => String(item?.name ?? '').trim()).filter(Boolean)
  )].sort((a, b) => b.length - a.length)
  if (!titles.length) {
    return references
  }

  // 从提示词里按出现顺序抽出 @ 引用（跳过 @ 与标题之间的空白）
  const found: string[] = []
  let cursor = 0
  while (cursor < promptText.length) {
    const at = promptText.indexOf('@', cursor)
    if (at < 0) {
      break
    }
    const rest = promptText.slice(at + 1)
    const gap = /^[ \t\u00a0]*/.exec(rest)?.[0] ?? ''
    const afterGap = rest.slice(gap.length)
    const hit = titles.find((title) => afterGap.startsWith(title))
    if (!hit) {
      cursor = at + 1
      continue
    }
    found.push(hit)
    cursor = at + 1 + gap.length + hit.length
  }
  if (!found.length) {
    return references
  }

  const buckets = new Map<string, T[]>()
  for (const item of references) {
    const name = String(item?.name ?? '').trim()
    const list = buckets.get(name) ?? []
    list.push(item)
    buckets.set(name, list)
  }
  const ordered: T[] = []
  for (const title of found) {
    const bucket = buckets.get(title)
    if (bucket && bucket.length) {
      ordered.push(bucket.shift() as T)
    }
  }
  for (const item of references) {
    if (!ordered.includes(item)) {
      ordered.push(item)
    }
  }
  return ordered
}
