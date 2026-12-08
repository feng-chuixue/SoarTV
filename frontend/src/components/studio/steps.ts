/**
 * 剧集工作台七步：进度从节点推断，不建新表（docs/studio-workbench-plan.md §6）。
 * 工作台与纯画布共用同一份节点数据，所以在画布上手动做出的产物同样推进步骤。
 */
export interface StudioStep {
  id: 'script' | 'assets' | 'images' | 'storyboard' | 'stage' | 'whitemodel' | 'finals'
  title: string
  /** 一句话说明，不超过 30 字 */
  hint: string
  /** 该步唯一的主按钮文案 */
  primary: string
  /** 能否跳过：前四步是整条流程的输入，跳过会让后面的产物不可用 */
  skippable: boolean
}

export const STUDIO_STEPS: StudioStep[] = [
  { id: 'script', title: '贴剧本', hint: '把这一集剧本整段贴进来，不用排版。', primary: '提交并拆场', skippable: false },
  { id: 'assets', title: '拆场资产', hint: '点一下从剧本里自动提取人物、场景、道具。', primary: '自动拆场', skippable: false },
  { id: 'images', title: '出图', hint: '拆场出的每张资产图都会按提示词生成。', primary: '生成资产图', skippable: false },
  { id: 'storyboard', title: '分镜', hint: '自动挂官方分镜技能，一次产出镜头表与摆位。', primary: '批量分镜', skippable: false },
  { id: 'stage', title: '摆位', hint: '导演台已按分镜摆好人物和机位，可在此调整。', primary: '打开导演台调整', skippable: true },
  { id: 'whitemodel', title: '录白膜', hint: '在导演台录一段灰模动画，让视频模型知道镜头怎么动。', primary: '录制白膜', skippable: true },
  { id: 'finals', title: '出片', hint: '确认后开始生成视频，单条失败不阻塞其他。', primary: '全部生成', skippable: true }
]

/** 前面还有没做完的必做步骤时，不允许往后跳（第 1–4 步不可跳过）。 */
export function firstUnfinishedRequired(done: boolean[], target: number): number {
  for (let index = 0; index < target && index < STUDIO_STEPS.length; index += 1) {
    if (!STUDIO_STEPS[index].skippable && !done[index]) {
      return index
    }
  }
  return -1
}

type NodeLike = { data?: Record<string, unknown> }

/** 每步完成条件（顺序与 STUDIO_STEPS 一致）。 */
export function inferStudioDone(nodes: NodeLike[]): boolean[] {
  const rows = nodes.map((node) => node.data ?? {})
  const role = (d: Record<string, unknown>) => String(d.studioRole ?? '')
  const text = (d: Record<string, unknown>) => String(d.text ?? '').trim()
  const url = (d: Record<string, unknown>) => String(d.url ?? '').trim()
  return [
    // 工作流的剧本节点是绑定了官方技能的 SKILL；手写 TEXT 也认，别逼用户重开。
    // 拆场结果节点（studioRole=assets）虽然也是 TEXT，但它装的是产物，不算剧本。
    rows.some(
      (d) => (role(d) === 'script' || (d.type === 'TEXT' && !role(d))) && text(d) !== ''
    ),
    rows.some((d) => ['scene', 'char', 'prop'].includes(role(d))),
    (() => {
      // 拆场出来的资产卡本身就是待生成图片的节点：出图（或明确跳过）才算这一步完成
      const shots = rows.filter((d) => ['char', 'scene', 'prop', 'image'].includes(role(d)))
      return shots.length > 0 && shots.every((d) => url(d) !== '' || d.studioSkipped === true)
    })(),
    (() => {
      // 工作流按场铺分镜：每一场都有镜头表才算这一步完成（总分镜节点只做总汇，不算组）
      const boards = rows.filter(
        (d) => role(d) === 'storyboard' && d.storyboardContainer !== true
      )
      if (boards.length) {
        return boards.every((d) => Array.isArray(d.shots) && d.shots.length > 0)
      }
      return rows.some((d) => d.type === 'SCRIPT' && Array.isArray(d.shots) && d.shots.length > 0)
    })(),
    rows.some((d) => d.type === 'STAGE3D' && Array.isArray((d.stage3d as { objects?: unknown[] } | undefined)?.objects)
      && ((d.stage3d as { objects: unknown[] }).objects.length > 0)),
    (() => {
      // v3：总分镜节点用 whiteModels 记录要不要录；空数组 = 本场不录，直接算完成
      const boards = rows.filter(
        (d) => role(d) === 'storyboard' && Array.isArray(d.shots) && d.shots.length > 0
      )
      if (!boards.length) {
        return false
      }
      const rootBoard = rows.find(
        (d) => role(d) === 'storyboard' && Array.isArray(d.whiteModels)
      )
      if (rootBoard) {
        if (!(rootBoard.whiteModels as unknown[]).length) {
          return true
        }
        const recorded = rootBoard.whiteModel as { videoUrl?: string } | undefined
        return !!recorded?.videoUrl
      }
      // 旧结构：每组一条白膜，全部有地址才算完成
      const plans = rows.filter((d) => role(d) === 'whitemodel')
      if (!plans.length) {
        return true
      }
      return plans.every((d) => url(d) !== '' || d.skip === true)
    })(),
    rows.some((d) => d.type === 'VIDEO' && role(d) !== 'whitemodel')
  ]
}

/** 当前步骤 = 第一个未完成的步骤；全部完成时停在最后一步。 */
export function currentStudioStep(done: boolean[]): number {
  const at = done.findIndex((item) => !item)
  return at < 0 ? Math.max(0, done.length - 1) : at
}

export interface ScriptVersion {
  text: string
  at: string
}

/**
 * 剧本改版：把被替换掉的旧稿留在版本记录里（最多 20 版）。
 * 原剧本永不删除——改稿产生的是「最新版」，旧版随时可查、可载回。
 */
export function nextScriptHistory(
  history: ScriptVersion[],
  prev: string,
  next: string,
  at: string
): ScriptVersion[] {
  const before = prev.trim()
  if (!before || before === next.trim()) {
    return history
  }
  return [...history, { text: before, at }].slice(-20)
}

/** 从模型输出里取出那段 JSON 对象（技能契约要求「一个代码块」，但裸 JSON 也收）。 */
function readStudioJson(text: string): Record<string, unknown> | null {
  const fenced = /```(?:json|jsonc)?\s*([\s\S]*?)```/i.exec(text)
  const raw = (fenced ? fenced[1] : text).replace(/^\s*\/\/.*$/gm, '').trim()
  const start = raw.indexOf('{')
  const end = raw.lastIndexOf('}')
  if (start < 0 || end <= start) {
    return null
  }
  try {
    return JSON.parse(raw.slice(start, end + 1)) as Record<string, unknown>
  } catch {
    return null
  }
}

/**
 * 模型按技能规则停下问话时的说明（例如「同一镖箱的黑色/朱红冲突」）。
 * 这种输出 assets 为空，建不出卡，需要人先给一句决定再重拆。
 */
export function parseStudioNotes(text: string): string {
  const data = readStudioJson(text)
  const notes = data?.notes
  return typeof notes === 'string' ? notes.trim() : ''
}

export interface StudioAssetView {
  name: string
  prompt: string
}

export interface StudioAsset {
  kind: string
  name: string
  prompt: string
  /** 场景是一组图：四个机位各一条提示词；人物/道具没有这个字段 */
  views?: StudioAssetView[]
}

/** 技能输出契约是「一个 JSON 代码块」，assets[] 里 kind 只用 role/scene/prop。 */
export function parseStudioAssets(text: string): StudioAsset[] {
  const data = readStudioJson(text)
  if (!data) {
    return []
  }
  const rows = Array.isArray(data.assets) ? data.assets : []
  return rows
    .map((item) => {
      const row = item as {
        kind?: string
        name?: string
        prompt?: string
        views?: Array<{ name?: string; prompt?: string }>
      }
      const views = (Array.isArray(row.views) ? row.views : [])
        .map((view) => ({
          name: String(view.name ?? '').trim(),
          prompt: String(view.prompt ?? '').trim()
        }))
        .filter((view) => view.name && view.prompt)
      return {
        kind: String(row.kind ?? ''),
        name: String(row.name ?? '').trim(),
        prompt: String(row.prompt ?? '').trim(),
        views: views.length ? views : undefined
      }
    })
    .filter(
      (item) =>
        ['role', 'scene', 'prop'].includes(item.kind) &&
        item.name &&
        (item.prompt || (item.views?.length ?? 0) > 0)
    )
}

/** 节点属于工作流第几步（0 起）；-1 = 不是工作流节点（纯画布随便删）。 */
export function studioStageOf(data: Record<string, unknown> | undefined): number {
  if (!data) {
    return -1
  }
  const role = String(data.studioRole ?? '')
  if (role === 'script') {
    return 0
  }
  if (role === 'assets') {
    return 1
  }
  if (['char', 'scene', 'prop', 'image'].includes(role)) {
    return 2
  }
  if (role === 'storyboard' || role === 'storyboardSkill' || data.type === 'SCRIPT') {
    return 3
  }
  if (data.type === 'STAGE3D') {
    return 4
  }
  if (role === 'whitemodel') {
    return 5
  }
  if (data.type === 'VIDEO' && role !== 'whitemodel') {
    return 6
  }
  return -1
}

export interface StudioDeletePlan {
  /** 允许删除时要一起删掉的下游节点（删剧本连拆场结果一起清） */
  cascade: string[]
  /** 不允许删除时给用户的说明；null 表示放行 */
  blocked: string | null
}

/**
 * 工作流模式的删除策略：前面步骤的节点在「后面已经有产物」时不能单独删。
 * 先删后面的，才能回头删前面——否则链路会断在半空。
 */
export function planStudioDelete(
  nodes: Array<{ id: string; data?: Record<string, unknown> }>,
  ids: string[]
): StudioDeletePlan {
  const selected = nodes.filter((node) => ids.includes(node.id))
  const stages = selected.map((node) => studioStageOf(node.data)).filter((stage) => stage >= 0)
  if (!stages.length) {
    return { cascade: [], blocked: null }
  }
  // 剧本走了，它的拆场结果就没有依据：允许一起删
  const cascade = nodes.filter(
    (node) => !ids.includes(node.id) && node.data?.studioRole === 'assets'
      && selected.some((item) => item.data?.studioRole === 'script')
  ).map((node) => node.id)
  const removing = new Set([...ids, ...cascade])
  const target = Math.max(...stages)
  const behind = nodes.find((node) => !removing.has(node.id) && studioStageOf(node.data) > target)
  if (behind) {
    const stage = studioStageOf(behind.data)
    const name = STUDIO_STEPS[stage]?.title ?? '后续'
    return {
      cascade: [],
      blocked: `第 ${stage + 1} 步「${name}」的节点还在画布上：先把后面的删掉，再回头删这里`
    }
  }
  return { cascade, blocked: null }
}

export interface ScriptScene {
  no: number
  title: string
  text: string
}

/**
 * 按「第 N 场」切分剧本。
 * 分镜必须逐场做：整本连一次会把一集的场景图全塞给模型，超出参考图上限。
 */
export function splitScriptScenes(text: string): ScriptScene[] {
  const out: ScriptScene[] = []
  let current: ScriptScene | null = null
  for (const line of text.split('\n')) {
    const heading = unitHeading(line, '场')
    if (heading) {
      if (current) {
        out.push(current)
      }
      current = { no: heading.no, title: heading.title, text: `${line.trim()}\n` }
      continue
    }
    if (current) {
      current.text += `${line}\n`
    }
  }
  if (current) {
    out.push(current)
  }
  return out
}

/** 场次/集标题：「第1场」「第 1 场」「场1」「场 1：夜京雨巷」都认。 */
function unitHeading(line: string, unit: string): { no: number; title: string } | null {
  const re = new RegExp(`^\\s*(?:第\\s*(\\d+)\\s*${unit}|${unit}\\s*(\\d+))\\s*[：:、.．\\-—]?\\s*(.*)$`)
  const hit = re.exec(line)
  if (!hit) {
    return null
  }
  const no = Number(hit[1] ?? hit[2])
  return Number.isFinite(no) ? { no, title: (hit[3] ?? '').trim() } : null
}

export interface ScriptChunk {
  no: number
  title: string
  text: string
  /** 剧本按「集」切的用 episode，按「场」切的用 scene */
  kind: 'episode' | 'scene'
}

/** 按「第 N 集 / 第 N 场」切剧本。有集标记先按集，否则按场，都没有返回空。 */
export function splitScriptChunks(text: string): ScriptChunk[] {
  const episodes = splitByUnit(text, '集')
  if (episodes.length >= 1) {
    return episodes.map((row) => ({ ...row, kind: 'episode' as const }))
  }
  const scenes = splitByUnit(text, '场')
  return scenes.map((row) => ({ ...row, kind: 'scene' as const }))
}

function splitByUnit(text: string, unit: '集' | '场'): Array<{ no: number; title: string; text: string }> {
  const out: Array<{ no: number; title: string; text: string }> = []
  let current: { no: number; title: string; text: string } | null = null
  for (const line of text.split('\n')) {
    const heading = unitHeading(line, unit)
    if (heading) {
      if (current) {
        out.push(current)
      }
      current = { no: heading.no, title: heading.title, text: `${line.trim()}\n` }
      continue
    }
    if (current) {
      current.text += `${line}\n`
    }
  }
  if (current) {
    out.push(current)
  }
  return out
}
