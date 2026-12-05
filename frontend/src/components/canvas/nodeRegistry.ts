import { markRaw, type Component } from 'vue'
import {
  Collection,
  EditPen,
  Film,
  Folder,
  Headset,
  MagicStick,
  Picture,
  Setting,
  Scissor,
  VideoCamera
} from '@element-plus/icons-vue'

/** 画布节点类型。后端按字符串落库，不再限制枚举。 */
export type NodeKind =
  | 'TEXT'
  | 'IMAGE'
  | 'VIDEO'
  | 'AUDIO'
  | 'SCRIPT'
  | 'STAGE3D'
  | 'SKILL'
  | 'CONFIG'
  | 'FRAME'
  | 'FOLDER'
  | 'UPSCALE'

export type GenerationCapability = 'TEXT' | 'IMAGE' | 'VIDEO' | 'AUDIO'

export interface NodeSpec {
  type: NodeKind
  label: string
  icon: Component
  /** 节点强调色，用于标题图标、缩略图与连线高亮 */
  color: string
  /** 可生成媒体时对应的模型能力；不生成则为 null */
  capability: GenerationCapability | null
  /** 卡片默认尺寸（画布单位），统一 16:9 横版 */
  size: { width: number; height: number }
  /** 卡片最小尺寸 */
  min: { width: number; height: number }
  hint: string
  placeholder?: string
  /** 是否作为容器节点渲染（无生成动作） */
  container?: boolean
}

/** 所有节点默认按 16:9 长宽出图：只需给宽度，高度按比例推算，避免手写数字比例漂移。 */
function frame16x9(width: number): { width: number; height: number } {
  return { width, height: Math.round((width * 9) / 16) }
}

export const NODE_SPECS: Record<NodeKind, NodeSpec> = {
  TEXT: {
    type: 'TEXT',
    label: '文本',
    icon: markRaw(EditPen),
    color: '#a78bfa',
    capability: 'TEXT',
    size: frame16x9(336),
    min: frame16x9(256),
    hint: '让模型写文案、旁白、脚本或提示词',
    placeholder: '写你想要的内容，例如：一段 30 秒短剧开场旁白，冷峻克制'
  },
  IMAGE: {
    type: 'IMAGE',
    label: '图片',
    icon: markRaw(Picture),
    color: '#3ddc97',
    capability: 'IMAGE',
    size: frame16x9(352),
    min: frame16x9(256),
    hint: '按提示词或参考图生成画面',
    placeholder: '描述画面、构图、风格与光线，例如：深海科考队员，冷色调，电影感'
  },
  UPSCALE: {
    type: 'UPSCALE',
    label: '超分',
    icon: markRaw(MagicStick),
    color: '#ff9f45',
    capability: 'VIDEO',
    size: frame16x9(384),
    min: frame16x9(288),
    hint: '把视频超分到更高清（Auto HD）'
  },
  VIDEO: {
    type: 'VIDEO',
    label: '视频',
    icon: markRaw(VideoCamera),
    color: '#f5b544',
    capability: 'VIDEO',
    size: frame16x9(384),
    min: frame16x9(288),
    hint: '文生视频、图生视频或参考视频',
    placeholder: '描述镜头运动与画面，例如：镜头缓慢推进，水面波纹，冷蓝光'
  },
  AUDIO: {
    type: 'AUDIO',
    label: '音频',
    icon: markRaw(Headset),
    color: '#5aaaff',
    capability: 'AUDIO',
    size: frame16x9(336),
    min: frame16x9(256),
    hint: '把文本合成为配音或音效',
    placeholder: '填入要合成的台词，例如：旁白：那一年，我们在深海听见了回声'
  },
  SCRIPT: {
    type: 'SCRIPT',
    label: '分镜脚本',
    icon: markRaw(Film),
    color: '#d6ff3f',
    capability: null,
    size: frame16x9(720),
    min: frame16x9(480),
    hint: '按镜头拆解剧情，直接派生分镜图与视频'
  },
  STAGE3D: {
    type: 'STAGE3D',
    label: '导演台',
    icon: markRaw(Collection),
    color: '#5b5bd6',
    capability: null,
    size: frame16x9(560),
    min: frame16x9(360),
    hint: '3D 摆位、机位与截图；双击打开编辑'
  },
  SKILL: {
    type: 'SKILL',
    label: '技能',
    icon: markRaw(MagicStick),
    color: '#ff7ad2',
    capability: null,
    size: frame16x9(336),
    min: frame16x9(256),
    hint: '把技能方法接到下游生成节点',
    placeholder: '补充本次任务要求，技能指令会排在提示词之前'
  },
  CONFIG: {
    type: 'CONFIG',
    label: '生成配置',
    icon: markRaw(Setting),
    color: '#8fd3ff',
    capability: null,
    size: frame16x9(400),
    min: frame16x9(288),
    hint: '统一约束下游的模型、画幅、时长与负面词'
  },
  FRAME: {
    type: 'FRAME',
    label: '背板',
    icon: markRaw(Collection),
    color: '#9aa3b2',
    capability: null,
    size: frame16x9(560),
    min: frame16x9(240),
    hint: '把一组镜头框在一起，便于整体移动',
    container: true
  },
  FOLDER: {
    type: 'FOLDER',
    label: '文件夹',
    icon: markRaw(Folder),
    color: '#9aa3b2',
    capability: null,
    size: frame16x9(256),
    min: frame16x9(192),
    hint: '收纳同一条故事线的节点',
    container: true
  }
}

export interface UpcomingNode {
  label: string
  icon: Component
  reason: string
}

/** 与 BeefTV 一致：尚未交付的能力在菜单里带「开发中」徽标并禁用，而不是给出假入口。 */
export const UPCOMING_NODES: UpcomingNode[] = [
  { label: '智能剪辑', icon: markRaw(Scissor), reason: '时间线剪辑与导出按你的要求暂不实现' },
  { label: '逐帧拉片', icon: markRaw(Film), reason: '逐帧拆解依赖本地视频解码' },
  { label: '批量创作表', icon: markRaw(Collection), reason: '批量生成编排尚未接入' },
  { label: 'AI 超分', icon: markRaw(MagicStick), reason: '超分模型通道尚未接入' }
]

export const CREATE_GROUPS: Array<{ title: string; items: NodeKind[] }> = [
  { title: '创作节点', items: ['TEXT', 'IMAGE', 'VIDEO', 'AUDIO', 'SCRIPT', 'STAGE3D'] },
  { title: '编排', items: ['SKILL', 'CONFIG'] }
]

export const NODE_KINDS = Object.keys(NODE_SPECS) as NodeKind[]

export function specOf(type: string): NodeSpec {
  return NODE_SPECS[type as NodeKind] ?? NODE_SPECS.TEXT
}

export function isNodeKind(value: string): value is NodeKind {
  return NODE_KINDS.includes(value as NodeKind)
}

/** 节点类型到模型能力的映射：脚本走文本模型，其余直接用自身能力。 */
export function capabilityOf(type: string): GenerationCapability | null {
  if (type === 'SCRIPT') {
    return 'TEXT'
  }
  return specOf(type).capability
}

export const COLOR_FOR_TYPE: Record<string, string> = Object.fromEntries(
  NODE_KINDS.map((kind) => [kind, NODE_SPECS[kind].color])
)
