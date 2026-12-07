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
  { id: 'images', title: '出图', hint: '场景图定空间和机位，人物图保证长相一致。', primary: '生成场景图', skippable: false },
  { id: 'storyboard', title: '分镜', hint: '按场景图摆人物和机位，可以进导演台微调。', primary: '打开分镜节点', skippable: false },
  { id: 'stage', title: '摆位', hint: '角色站哪、机位从哪拍，已经按分镜摆好了。', primary: '自动摆位并录白膜', skippable: true },
  { id: 'whitemodel', title: '录白膜', hint: '录一段灰模动画，让视频模型知道镜头怎么动。', primary: '录制白膜', skippable: true },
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
    rows.some((d) => d.type === 'IMAGE' && role(d) === 'image' && url(d) !== ''),
    rows.some((d) => d.type === 'SCRIPT' && Array.isArray(d.shots) && d.shots.length > 0),
    rows.some((d) => d.type === 'STAGE3D' && Array.isArray((d.stage3d as { objects?: unknown[] } | undefined)?.objects)
      && ((d.stage3d as { objects: unknown[] }).objects.length > 0)),
    rows.some((d) => d.type === 'VIDEO' && role(d) === 'whitemodel'),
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

/** 技能输出契约是「一个 JSON 代码块」，assets[] 里 kind 只用 role/scene/prop。 */
export function parseStudioAssets(text: string): Array<{ kind: string; name: string; prompt: string }> {
  const data = readStudioJson(text)
  if (!data) {
    return []
  }
  const rows = Array.isArray(data.assets) ? data.assets : []
  return rows
    .map((item) => {
      const row = item as { kind?: string; name?: string; prompt?: string }
      return {
        kind: String(row.kind ?? ''),
        name: String(row.name ?? '').trim(),
        prompt: String(row.prompt ?? '').trim()
      }
    })
    .filter((item) => ['role', 'scene', 'prop'].includes(item.kind) && item.name && item.prompt)
}
