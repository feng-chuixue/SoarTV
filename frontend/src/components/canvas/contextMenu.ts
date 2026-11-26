import type { Component } from 'vue'

/** 徽标色调：Beta 灰、NEW / 模型青，跟随 libTV 的胶囊样式。 */
export type BadgeTone = 'muted' | 'new' | 'model'

export interface ContextItem {
  id?: string
  label?: string
  icon?: Component
  shortcut?: string
  /** 分组标题，出现时独占一行，后续条目归属该组。 */
  section?: string
  /** 右侧小徽标，如「开发中」。 */
  badge?: string
  /** 徽标配色，缺省为灰。 */
  badgeTone?: BadgeTone
  /** 条目标题（用于「引用该节点生成」这类弹层标题）。 */
  heading?: boolean
  /** 右侧显示箭头，表示还有下一级。 */
  chevron?: boolean
  danger?: boolean
  disabled?: boolean
  divider?: boolean
}
