export interface AppearanceState {
  theme: 'dark' | 'light'
  background: 'dots' | 'lines' | 'blank'
  snapToGrid: boolean
  showConnections: boolean
  wheelZoom: boolean
}

export const DEFAULT_APPEARANCE: AppearanceState = {
  theme: 'dark',
  // 默认空白画布：不铺点阵/网格，让节点和连线自己成为视觉主体。
  background: 'blank',
  snapToGrid: false,
  showConnections: true,
  // libTV 式交互：普通滚轮平移画布，⌘+滚轮缩放。缩放每帧触发全图重算，
  // 资产多时明显卡顿，所以不再作为默认。
  wheelZoom: false
}

const STORAGE_KEY = 'soartv.canvas.appearance'
// 一次性迁移标记：老版本默认滚轮缩放，升级后统一改成 libTV 式交互。
// 标记写入后即尊重用户后续在外观面板里的主动选择。
const INTERACTION_MIGRATED_KEY = 'soartv.canvas.appearance.interaction.v2'

export function readAppearance(): AppearanceState {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    if (!raw) {
      return { ...DEFAULT_APPEARANCE }
    }
    const result = { ...DEFAULT_APPEARANCE, ...(JSON.parse(raw) as Partial<AppearanceState>) }
    if (!localStorage.getItem(INTERACTION_MIGRATED_KEY)) {
      result.wheelZoom = false
      localStorage.setItem(INTERACTION_MIGRATED_KEY, '1')
    }
    return result
  } catch {
    return { ...DEFAULT_APPEARANCE }
  }
}

export function writeAppearance(state: AppearanceState) {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(state))
  } catch {
    // 隐身模式下 localStorage 不可写，忽略即可
  }
}
