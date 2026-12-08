/**
 * 参考素材编译：把提示词里的 @ 引用换成「图片1 / 视频1 / 音频1」编号，
 * 并把编号与素材的对照段落拼进提交给模型的 prompt（对齐 BeefTV 的做法）。
 *
 * 背景：上游只按 references 数组顺序看素材、也不认识画布里的标题，
 * 提示词里写「@赵宏山」时模型只能靠猜。编号化之后：
 * - @ 引用在提交前一律变成 @图片1、@音频2 这种编号，编号就是最终数组下标；
 * - 提示词开头补一段【参考素材对照】，把「图片1 = 赵宏山体面董事长装」写给模型；
 * - 引用的素材找不到（被删、被换）时直接报错，不再带着错误的引用去生成。
 *
 * 兼容两种引用写法：
 * - 新：`@[ref:<素材id>]`（编辑器 chip 里保存的 token）；
 * - 旧：`@标题` 文本（历史画布），按标题匹配后一并编号。
 *
 * 排序和替换共用同一次扫描：同名素材（「魏总」的图与音频）按文本里出现的先后
 * 依次对应，编号顺序就是提示词顺序，不会出现「图给错人」的错位。
 */

export interface ReferenceItemFull {
  id?: string
  url: string
  type?: string
  name?: string
  /** 这张素材只准用于什么（用途说明会写进对照段，避免人物/场景串用） */
  usage?: string
}

export interface CompileResult {
  prompt: string
  references: ReferenceItemFull[]
  legend: string
  errors: string[]
  /** 失效的引用：已从提示词里移除，不阻断生成 */
  warnings: string[]
}

interface MentionEvent {
  start: number
  end: number
  ref?: ReferenceItemFull
  /** token 形式但对应素材已不在参考里 */
  missingToken?: string
}

function keyOf(item: ReferenceItemFull): string {
  return item.id ? `id:${item.id}` : `url:${item.url}`
}

function kindLabel(type?: string): string {
  if (type === 'VIDEO') {
    return '视频'
  }
  if (type === 'AUDIO') {
    return '音频'
  }
  return '图片'
}

/** 扫描提示词里的所有 @ 引用（token 与旧 @标题），记录位置与对应素材。 */
function scanMentions(text: string, references: ReferenceItemFull[]): MentionEvent[] {
  const byName = new Map<string, ReferenceItemFull[]>()
  for (const item of references) {
    const name = String(item.name ?? '').trim()
    if (!name) {
      continue
    }
    const list = byName.get(name) ?? []
    list.push(item)
    byName.set(name, list)
  }
  const names = [...byName.keys()].sort((a, b) => b.length - a.length)
  const used = new Set<ReferenceItemFull>()
  const events: MentionEvent[] = []
  let cursor = 0
  while (cursor < text.length) {
    const at = text.indexOf('@', cursor)
    if (at < 0) {
      break
    }
    if (text.startsWith('@[ref:', at)) {
      const close = text.indexOf(']', at)
      const hasClose = close > at
      const id = hasClose ? text.slice(at + 6, close) : ''
      const end = hasClose ? close + 1 : at + 1
      // token 现在存素材 url（改名/同名都稳定）；旧数据存标题或 id，三种都认。
      const ref = id
        ? (references.find((item) => item.url === id)
          ?? references.find((item) => item.id === id)
          ?? byName.get(id)?.find((item) => !used.has(item))
          ?? byName.get(id)?.[0])
        : undefined
      if (ref) {
        used.add(ref)
      }
      events.push(
        ref
          ? { start: at, end, ref }
          : { start: at, end, missingToken: hasClose ? text.slice(at, end) : id || '@[ref:]' }
      )
      cursor = end
      continue
    }
    const rest = text.slice(at + 1)
    const gap = /^[ \t\u00a0]*/.exec(rest)?.[0] ?? ''
    const afterGap = rest.slice(gap.length)
    const name = names.find((item) => afterGap.startsWith(item))
    if (!name) {
      cursor = at + 1
      continue
    }
    const bucket = byName.get(name) ?? []
    const ref = bucket.find((item) => !used.has(item))
    if (ref) {
      used.add(ref)
    }
    events.push({ start: at, end: at + 1 + gap.length + name.length, ref })
    cursor = at + 1 + gap.length + name.length
  }
  return events
}

/**
 * 编译提示词：
 * 1. 按 @ 出现顺序排素材（同名素材依次对应），再按类型编号（图片1、视频1、音频1…）；
 * 2. 把 token 与旧 `@标题` 全部替换成编号；
 * 3. 生成【参考素材对照】段落；
 * 4. token 找不到素材、或旧标题指向的素材已不在参考里时记进 errors。
 */
export function compilePromptReferences(
  prompt: string,
  references: ReferenceItemFull[]
): CompileResult {
  const text = prompt ?? ''
  const events = scanMentions(text, references)

  const ordered: ReferenceItemFull[] = []
  for (const event of events) {
    if (event.ref && !ordered.includes(event.ref)) {
      ordered.push(event.ref)
    }
  }
  // 没被 @ 到的素材（场景图、尾帧视频等）保持原相对顺序排在后面
  for (const item of references) {
    if (!ordered.includes(item)) {
      ordered.push(item)
    }
  }

  const labels = new Map<string, string>()
  const counters: Record<string, number> = {}
  for (const item of ordered) {
    const kind = kindLabel(item.type)
    counters[kind] = (counters[kind] ?? 0) + 1
    labels.set(keyOf(item), `${kind}${counters[kind]}`)
  }

  const errors: string[] = []
  const warnings: string[] = []
  let out = text
  // 从后往前替换，前面的位置不受影响
  for (const event of [...events].reverse()) {
    if (event.ref) {
      out = `${out.slice(0, event.start)}@${labels.get(keyOf(event.ref))}${out.slice(event.end)}`
    } else if (event.missingToken) {
      // 引用对不上（素材被移出参考 / 旧 token）：把这段 token 从提示词里删掉，
      // 只给提示，不阻断生成——素材本身还在，需要时重新 @ 一次即可。
      out = `${out.slice(0, event.start)}${out.slice(event.end)}`
      // 硬性要求：引用对不上素材时不允许继续提交给模型——模型只会拿到缺素材的提示词。
      errors.push(`提示词里的引用「${event.missingToken}」已失效（素材不在本次参考里，或云存储取不到）：已阻止生成，请重新 @ 一次该素材`)
    }
  }

  const legendLines = ordered.map((item) => {
    const name = String(item.name ?? '').trim()
    const usage = String(item.usage ?? '').trim()
    return `${labels.get(keyOf(item))} = ${name || '未命名素材'}${usage ? `（${usage}）` : ''}`
  })
  const legend = legendLines.length ? `【参考素材对照】\n${legendLines.join('\n')}` : ''

  return { prompt: out, references: ordered, legend, errors, warnings }
}
