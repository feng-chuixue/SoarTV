export interface AppearanceState {
  theme: 'dark' | 'light'
  background: 'dots' | 'lines' | 'blank'
  snapToGrid: boolean
  showConnections: boolean
  wheelZoom: boolean
}

export const DEFAULT_APPEARANCE: AppearanceState = {
  theme: 'dark',
  background: 'lines',
  snapToGrid: false,
  showConnections: true,
  wheelZoom: true
}

const STORAGE_KEY = 'soartv.canvas.appearance'

export function readAppearance(): AppearanceState {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    if (!raw) {
      return { ...DEFAULT_APPEARANCE }
    }
    return { ...DEFAULT_APPEARANCE, ...(JSON.parse(raw) as Partial<AppearanceState>) }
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
